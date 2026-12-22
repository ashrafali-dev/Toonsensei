package com.ashraf.novelstudio.engine2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

/**
 * Webtoon Engine v2 facade.
 *
 * Architecture (Ashraf's design): bubble detector + text detector find the
 * writing, crop it, and hand the crop to OCR. OCR only has to read the crop
 * accurately — it never has to understand a whole page.
 *
 *   page Bitmap
 *     -> BubbleTextDetector (bubble / text_bubble / text_free)
 *     -> pair text with bubble, dedupe
 *     -> LineOcr per crop (language-routed PP-OCR recognizer)
 *     -> BubbleCleaner (mode-colour solid fill / diffusion, sanity-checked)
 *     -> regions with OCR text, bg/fg colours, safe write rect
 *   translation itself stays with the chatbot website, as before.
 *
 * Output fields deliberately mirror WmBubble (fractions of the image, bg/fg,
 * soft, write rect) so the existing writer/layout store can consume them.
 */
class WebtoonEngine2(context: Context) {

    private val detector = BubbleTextDetector(context)
    private val ocr = LineOcr(context)

    data class Engine2Region(
        /** Cover box as fractions of image width/height (centre + size). */
        val cx: Float, val cy: Float, val w: Float, val h: Float,
        /** Safe write rect as fractions (centre + size); w=0 means use cover box. */
        val tcx: Float, val tcy: Float, val tbw: Float, val tbh: Float,
        val bg: Int,
        val fg: Int,
        /** True when the text sat on artwork (no flat bubble). */
        val soft: Boolean,
        val sourceText: String,
        val cleanMethod: String,
        val score: Float,
    )

    data class PageResult(
        val regions: List<Engine2Region>,
        val cleaned: Bitmap,
        /** False when cleaning was deferred: [cleaned] is the original page, do not store it as cleaned. */
        val cleanedReady: Boolean = true,
    )

    /**
     * [clean]=false defers BubbleCleaner diffusion inpaint out of the
     * scan/extract path (it ran per slice and dominated screen time);
     * background colours are still sampled for the placement cover boxes.
     */
    fun processPage(page: Bitmap, lang: String, clean: Boolean = true): PageResult {
        val dets = detector.detect(page)
        val regions = Engine2Core.pairRegions(dets)
        val (cleaned, cleanResults) = if (clean) BubbleCleaner.cleanPage(page, regions)
            else page to BubbleCleaner.sampleOnly(page, regions)
        val out = regions.mapIndexed { i, region ->
            // Proportional expand (12% of box size, min 8px): a fixed 8px
            // clipped edge glyphs on large bubbles.
            val pad = maxOf(8f, maxOf(region.textBox.w, region.textBox.h) * 0.12f)
            val cropBox = region.textBox.expand(pad)
                .clamp(page.width.toFloat(), page.height.toFloat())
            val rawCrop = Bitmap.createBitmap(
                page,
                cropBox.x1.toInt(), cropBox.y1.toInt(),
                maxOf(1, (cropBox.x2 - cropBox.x1).toInt()),
                maxOf(1, (cropBox.y2 - cropBox.y1).toInt()),
            )
            // White border + alpha flatten: recognisers read edge glyphs
            // poorly when text touches the crop edge or alpha is transparent.
            val border = 12
            val crop = Bitmap.createBitmap(
                rawCrop.width + border * 2, rawCrop.height + border * 2,
                Bitmap.Config.ARGB_8888
            )
            android.graphics.Canvas(crop).apply {
                drawColor(0xFFFFFFFF.toInt())
                drawBitmap(rawCrop, border.toFloat(), border.toFloat(), null)
            }
            val text = ocr.readCrop(crop, lang)
            val bgSample = cleanResults[i].bg
            val bg = if (bgSample != null) {
                (0xFF shl 24) or (bgSample.r shl 16) or (bgSample.g shl 8) or bgSample.b
            } else 0xFFFFFFFF.toInt()
            val fg = if (bgSample != null) Engine2Core.textColors(bgSample).first
            else 0xFF141414.toInt()
            val cover = region.bubbleBox ?: region.textBox
            val safe = Engine2Core.safeRect(region)
            Engine2Region(
                cx = cover.cx / page.width, cy = cover.cy / page.height,
                w = cover.w / page.width, h = cover.h / page.height,
                tcx = safe.cx / page.width, tcy = safe.cy / page.height,
                tbw = safe.w / page.width, tbh = safe.h / page.height,
                bg = bg, fg = fg,
                soft = region.bubbleBox == null || (bgSample != null && !bgSample.isSolid),
                sourceText = text,
                cleanMethod = cleanResults[i].method,
                score = region.score,
            )
        }
        return PageResult(out, cleaned, cleanedReady = clean)
    }

    /**
     * Draw translated text into a region's safe rect on [target] (the cleaned
     * page), binary-searching the largest font size that fits. StaticLayout
     * gives correct Bengali shaping (conjuncts, matra).
     */
    fun drawTranslation(
        target: Bitmap,
        region: Engine2Region,
        text: String,
        typeface: Typeface,
    ): Bitmap {
        val out = target.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val rectW = (if (region.tbw > 0) region.tbw else region.w) * target.width
        val rectH = (if (region.tbh > 0) region.tbh else region.h) * target.height
        val cx = (if (region.tbw > 0) region.tcx else region.cx) * target.width
        val cy = (if (region.tbh > 0) region.tcy else region.cy) * target.height
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            color = region.fg
        }
        var lo = 10f
        var hi = 120f
        var best: StaticLayout? = null
        while (lo <= hi) {
            val size = (lo + hi) / 2f
            paint.textSize = size
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, rectW.toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.25f)
                .build()
            if (layout.height <= rectH) {
                best = layout
                lo = size + 1f
            } else {
                hi = size - 1f
            }
        }
        val layout = best ?: run {
            paint.textSize = 10f
            StaticLayout.Builder
                .obtain(text, 0, text.length, paint, rectW.toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.25f)
                .build()
        }
        canvas.save()
        canvas.translate(cx - rectW / 2f, cy - layout.height / 2f)
        layout.draw(canvas)
        canvas.restore()
        return out
    }

    fun close() {
        detector.close()
        ocr.close()
    }
}
