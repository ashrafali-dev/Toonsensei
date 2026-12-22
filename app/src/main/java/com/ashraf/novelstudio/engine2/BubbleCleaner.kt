package com.ashraf.novelstudio.engine2

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Bubble cleaning with the black-background bug made structurally impossible:
 *  1. Background colour is sampled ONLY from inside the bubble (mode colour of
 *     interior pixels, text area excluded) — never from a ring outside it,
 *     never a default. No sample -> no fill, original untouched.
 *  2. Writes are mask-restricted: only stroke pixels change; every other pixel
 *     of the page is copied verbatim, so a whole bubble can never turn black.
 *  3. Alpha is forced opaque on output.
 *  4. After cleaning, a luminance sanity check compares the cleaned stroke area
 *     against the sampled background; failure falls back to solid fill.
 *
 * Tiered method: solid/near-solid bubble -> mode-colour solid fill (instant);
 * artwork/gradient under text -> diffusion inpaint over the stroke mask
 * (pure Kotlin, no OpenCV dependency; small masks only).
 */
object BubbleCleaner {

    data class CleanResult(
        val bitmap: Bitmap,
        val method: String,
        val bg: Engine2Core.BgSample?,
    )

    /**
     * Background sampling ONLY (no inpaint, no whole-page copy per region):
     * the scan/extract path uses this so OCR speed is not spent on diffusion
     * inpainting. The sampled bg still drives the bubble cover box at
     * placement, which hides the old lettering. Full cleaning stays
     * available via [cleanPage] for placement-time use.
     */
    fun sampleOnly(page: Bitmap, regions: List<Region>): List<CleanResult> =
        regions.map { CleanResult(page, "deferred(sample-only)", sampleBackground(page, it)) }

    fun cleanPage(page: Bitmap, regions: List<Region>): Pair<Bitmap, List<CleanResult>> {
        var current = page
        val results = ArrayList<CleanResult>()
        for (region in regions) {
            val r = cleanRegion(current, region)
            current = r.bitmap
            results.add(r)
        }
        return current to results
    }

    fun cleanRegion(page: Bitmap, region: Region): CleanResult {
        val bg = sampleBackground(page, region)
            ?: return CleanResult(page, "none(no-sample)", null)
        val tb = region.textBox.expand(6f).clamp(page.width.toFloat(), page.height.toFloat())
        val x1 = tb.x1.toInt(); val y1 = tb.y1.toInt()
        val x2 = tb.x2.toInt(); val y2 = tb.y2.toInt()
        val w = x2 - x1; val h = y2 - y1
        if (w <= 0 || h <= 0) return CleanResult(page, "none(empty)", bg)
        val pixels = IntArray(w * h)
        page.getPixels(pixels, 0, w, x1, y1, w, h)
        // Stroke mask: pixels far from the background colour, dilated twice.
        var mask = BooleanArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val dr = ((p shr 16) and 0xFF) - bg.r
            val dg = ((p shr 8) and 0xFF) - bg.g
            val db = (p and 0xFF) - bg.b
            mask[i] = sqrt((dr * dr + dg * dg + db * db).toDouble()) > 42.0
        }
        mask = dilate(mask, w, h)
        mask = dilate(mask, w, h)
        val cleaned = pixels.copyOf()
        var method: String
        if (bg.isSolid) {
            solidFill(cleaned, mask, bg)
            method = "solid-fill"
        } else {
            diffusionInpaint(cleaned, mask, w, h)
            method = "diffusion-inpaint"
        }
        // Sanity check on the cleaned stroke area.
        var sum = 0.0; var n = 0
        for (i in cleaned.indices) {
            if (mask[i]) {
                val p = cleaned[i]
                sum += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3.0
                n++
            }
        }
        if (n > 20 && method != "solid-fill" &&
            !Engine2Core.cleanLooksRight((sum / n).toFloat(), bg)
        ) {
            solidFill(cleaned, mask, bg)
            method = "solid-fill(fallback)"
        }
        // Force opaque alpha.
        for (i in cleaned.indices) cleaned[i] = cleaned[i] or 0xFF000000.toInt()
        val out = page.copy(Bitmap.Config.ARGB_8888, true)
        out.setPixels(cleaned, 0, w, x1, y1, w, h)
        return CleanResult(out, method, bg)
    }

    private fun sampleBackground(page: Bitmap, region: Region): Engine2Core.BgSample? {
        val bb = (region.bubbleBox ?: region.textBox)
            .clamp(page.width.toFloat(), page.height.toFloat())
        val x1 = bb.x1.toInt(); val y1 = bb.y1.toInt()
        val w = (bb.x2 - bb.x1).toInt(); val h = (bb.y2 - bb.y1).toInt()
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        page.getPixels(pixels, 0, w, x1, y1, w, h)
        val tb = region.textBox.expand(4f)
        val sample = ArrayList<Int>()
        val step = max(1, (w * h) / 20000)
        var i = 0
        while (i < pixels.size) {
            val px = x1 + (i % w)
            val py = y1 + (i / w)
            if (px < tb.x1 || px > tb.x2 || py < tb.y1 || py > tb.y2) {
                sample.add(pixels[i])
            }
            i += step
        }
        if (sample.size < 50) return Engine2Core.sampleBackground(pixels)
        return Engine2Core.sampleBackground(sample.toIntArray())
    }

    private fun solidFill(pixels: IntArray, mask: BooleanArray, bg: Engine2Core.BgSample) {
        val fill = (0xFF shl 24) or (bg.r shl 16) or (bg.g shl 8) or bg.b
        for (i in pixels.indices) if (mask[i]) pixels[i] = fill
    }

    private fun dilate(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = mask.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            if (!mask[y * w + x]) continue
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx; val ny = y + dy
                if (nx in 0 until w && ny in 0 until h) out[ny * w + nx] = true
            }
        }
        return out
    }

    /**
     * Simple multi-pass diffusion inpaint (Telea-like spirit, no OpenCV):
     * repeatedly fill mask boundary pixels with the average of known neighbours.
     * Fine for thin text strokes; large SFX areas stay approximate by design —
     * the sanity check + solid fallback guard the result.
     */
    private fun diffusionInpaint(pixels: IntArray, mask: BooleanArray, w: Int, h: Int) {
        val known = BooleanArray(w * h) { !mask[it] }
        var remaining = mask.count { it }
        var guard = 0
        while (remaining > 0 && guard < max(w, h) * 2) {
            guard++
            val filledNow = ArrayList<Int>()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                if (known[i]) continue
                var sr = 0; var sg = 0; var sb = 0; var n = 0
                for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until w && ny in 0 until h && known[ny * w + nx]) {
                        val p = pixels[ny * w + nx]
                        sr += (p shr 16) and 0xFF
                        sg += (p shr 8) and 0xFF
                        sb += p and 0xFF
                        n++
                    }
                }
                if (n > 0) {
                    pixels[i] = (0xFF shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
                    filledNow.add(i)
                }
            }
            if (filledNow.isEmpty()) break
            for (i in filledNow) known[i] = true
            remaining -= filledNow.size
        }
        // Any still-unknown pixels (mask touches every border) get neighbour average of whole patch.
        if (remaining > 0) {
            var sr = 0L; var sg = 0L; var sb = 0L; var n = 0L
            for (i in pixels.indices) if (known[i]) {
                val p = pixels[i]
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF; n++
            }
            if (n > 0) {
                val fill = (0xFF shl 24) or ((sr / n).toInt() shl 16) or
                    ((sg / n).toInt() shl 8) or (sb / n).toInt()
                for (i in pixels.indices) if (!known[i]) pixels[i] = fill
            }
        }
    }
}
