package com.ashraf.novelstudio.engine2

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure logic for Webtoon Engine v2 — no Android types, unit-tested on the JVM.
 * Mirrors the Python prototype that was validated on real manga/webtoon pages
 * (see docs/webtoon-engine-v2.md).
 */

data class BoxF(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val w get() = x2 - x1
    val h get() = y2 - y1
    val area get() = max(0f, w) * max(0f, h)
    val cx get() = (x1 + x2) / 2f
    val cy get() = (y1 + y2) / 2f
    fun iou(o: BoxF): Float {
        val ix = max(0f, min(x2, o.x2) - max(x1, o.x1))
        val iy = max(0f, min(y2, o.y2) - max(y1, o.y1))
        val inter = ix * iy
        val union = area + o.area - inter
        return if (union > 0f) inter / union else 0f
    }
    /** Fraction of this box covered by [o]. */
    fun coveredBy(o: BoxF): Float {
        val ix = max(0f, min(x2, o.x2) - max(x1, o.x1))
        val iy = max(0f, min(y2, o.y2) - max(y1, o.y1))
        return if (area > 0f) (ix * iy) / area else 0f
    }
    fun inset(fx: Float, fy: Float) = BoxF(x1 + w * fx, y1 + h * fy, x2 - w * fx, y2 - h * fy)
    fun expand(p: Float) = BoxF(x1 - p, y1 - p, x2 + p, y2 + p)
    fun clamp(maxW: Float, maxH: Float) =
        BoxF(max(0f, x1), max(0f, y1), min(maxW, x2), min(maxH, y2))
}

/** Detector classes from the ogkalu RT-DETR model. */
object DetClass {
    const val BUBBLE = 0
    const val TEXT_BUBBLE = 1
    const val TEXT_FREE = 2
}

data class Detection(val cls: Int, val score: Float, val box: BoxF)

data class Region(
    val textBox: BoxF,
    val bubbleBox: BoxF?,
    val label: Int,
    val score: Float,
)

object Engine2Core {

    /** Per-class NMS. */
    fun nms(dets: List<Detection>, iouThr: Float = 0.5f): List<Detection> {
        val out = ArrayList<Detection>()
        for (cls in dets.map { it.cls }.distinct()) {
            val sub = dets.filter { it.cls == cls }.sortedByDescending { it.score }
            val kept = ArrayList<Detection>()
            for (d in sub) {
                if (kept.none { it.box.iou(d.box) > iouThr }) kept.add(d)
            }
            out.addAll(kept)
        }
        return out
    }

    /**
     * Pair each text region with its bubble. Duplicate text boxes (the same text
     * detected as both text_bubble and text_free) are removed first — this was a
     * real double-placement bug in the prototype.
     */
    fun pairRegions(dets: List<Detection>): List<Region> {
        val bubbles = dets.filter { it.cls == DetClass.BUBBLE }
        val texts = dets.filter { it.cls == DetClass.TEXT_BUBBLE || it.cls == DetClass.TEXT_FREE }
            .sortedByDescending { it.score }
        val deduped = ArrayList<Detection>()
        for (d in texts) {
            if (deduped.none { it.box.iou(d.box) > 0.6f }) deduped.add(d)
        }
        val usedBubbles = HashSet<Int>()
        return deduped.map { t ->
            var best = -1
            var bestCover = 0f
            bubbles.forEachIndexed { i, b ->
                val cover = t.box.coveredBy(b.box)
                if (cover > bestCover) {
                    bestCover = cover
                    best = i
                }
            }
            val bubbleBox = if (best >= 0 && bestCover > 0.5f && best !in usedBubbles) {
                usedBubbles.add(best)
                bubbles[best].box
            } else null
            Region(t.box, bubbleBox, t.cls, t.score)
        }
    }

    data class BgSample(val r: Int, val g: Int, val b: Int, val coverage: Float, val std: Float) {
        val luminance get() = (r + g + b) / 3f
        val isSolid get() = coverage >= 0.45f && std <= 16f
    }

    /**
     * Background colour of a bubble from its interior pixels (text area excluded
     * by the caller). Mode colour via 4-bit-per-channel quantization, then median
     * of the winning bucket. This replaces the old ring-median that sampled the
     * dark panel outside the bubble and caused the black-background bug: the
     * sample here can only come from inside the bubble.
     *
     * @param pixels ARGB ints of interior sample pixels.
     */
    fun sampleBackground(pixels: IntArray): BgSample? {
        if (pixels.isEmpty()) return null
        val counts = HashMap<Int, Int>()
        for (p in pixels) {
            val key = (((p shr 16) and 0xFF) shr 4 shl 8) or
                (((p shr 8) and 0xFF) shr 4 shl 4) or
                ((p and 0xFF) shr 4)
            counts[key] = (counts[key] ?: 0) + 1
        }
        val (modeKey, modeCount) = counts.maxByOrNull { it.value } ?: return null
        val rs = ArrayList<Int>(); val gs = ArrayList<Int>(); val bs = ArrayList<Int>()
        for (p in pixels) {
            val key = (((p shr 16) and 0xFF) shr 4 shl 8) or
                (((p shr 8) and 0xFF) shr 4 shl 4) or
                ((p and 0xFF) shr 4)
            if (key == modeKey) {
                rs.add((p shr 16) and 0xFF); gs.add((p shr 8) and 0xFF); bs.add(p and 0xFF)
            }
        }
        fun median(v: List<Int>): Int {
            val s = v.sorted()
            return s[s.size / 2]
        }
        val r = median(rs); val g = median(gs); val b = median(bs)
        // std of pixels near the mode colour (flatness of the bubble)
        var n = 0; var sum = 0.0; var sum2 = 0.0
        for (p in pixels) {
            val dr = ((p shr 16) and 0xFF) - r
            val dg = ((p shr 8) and 0xFF) - g
            val db = (p and 0xFF) - b
            if (sqrt((dr * dr + dg * dg + db * db).toDouble()) < 28.0) {
                val lum = (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3.0
                n++; sum += lum; sum2 += lum * lum
            }
        }
        val std = if (n > 10) {
            val mean = sum / n
            sqrt(max(0.0, sum2 / n - mean * mean)).toFloat()
        } else 99f
        return BgSample(r, g, b, modeCount.toFloat() / pixels.size, std)
    }

    /**
     * Sanity check after cleaning: the cleaned stroke area must not end up far
     * from the sampled background luminance. A white bubble cleaned to black
     * (the old bug) fails this and the caller falls back to solid fill.
     */
    fun cleanLooksRight(cleanedMeanLuminance: Float, bg: BgSample): Boolean =
        kotlin.math.abs(cleanedMeanLuminance - bg.luminance) <= 70f

    /** Text colour + halo decision from background luminance. */
    fun textColors(bg: BgSample): Pair<Int, Int> {
        val dark = 0xFF141414.toInt()
        val light = 0xFFF5F5F5.toInt()
        return if (bg.luminance > 140f) dark to light else light to dark
    }

    /**
     * Safe rectangle for the translation: bubble inset by 10%, but never smaller
     * than the original text box.
     */
    fun safeRect(region: Region): BoxF {
        val bb = region.bubbleBox ?: return region.textBox
        val inset = bb.inset(0.10f, 0.10f)
        val t = region.textBox
        return BoxF(
            min(inset.x1, t.x1), min(inset.y1, t.y1),
            max(inset.x2, t.x2), max(inset.y2, t.y2),
        )
    }

    /**
     * CTC greedy decode for PP-OCR recognizers.
     * @param logits [time][classes], class 0 = blank, charset[i] for class i+1,
     *               last class = space (PaddleOCR convention).
     */
    fun ctcDecode(logits: Array<FloatArray>, charset: List<String>): String {
        val sb = StringBuilder()
        var prev = -1
        for (row in logits) {
            var best = 0
            var bestV = row[0]
            for (i in 1 until row.size) {
                if (row[i] > bestV) {
                    bestV = row[i]
                    best = i
                }
            }
            if (best != prev && best != 0) {
                when {
                    best - 1 < charset.size -> sb.append(charset[best - 1])
                    best == charset.size + 1 -> sb.append(' ')
                }
            }
            prev = best
        }
        return sb.toString()
    }

    /**
     * Vertical text columns must be rotated counter-clockwise before OCR
     * (measured on raw Japanese pages 2026-12-21: clockwise rotation gave
     * garbage, counter-clockwise read correctly). Japanese dialogue is
     * vertical even in multi-column bubbles whose box is only slightly
     * taller than wide, so for "ja" rotate unless the crop is clearly
     * horizontal. Chinese manhua text is usually horizontal; rotate only
     * clearly vertical crops.
     */
    fun shouldRotateForOcr(box: BoxF, lang: String): Boolean = when (lang) {
        // Stricter: near-square ja crops are often multi-column vertical, but
        // clearly-wide ones are horizontal; 1.5x rotated readable horizontal
        // text into garbage. Rotate only when not clearly horizontal.
        "ja" -> box.w <= box.h * 1.15f
        "zh" -> box.h > box.w * 1.4f
        else -> false
    }
}
