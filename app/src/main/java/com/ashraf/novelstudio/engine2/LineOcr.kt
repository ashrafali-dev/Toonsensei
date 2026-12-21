package com.ashraf.novelstudio.engine2

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Crop OCR: the detector cuts the text region, this reads only that crop.
 * Inside the crop, PP-OCRv6 det (DBNet) finds text lines; each line goes to a
 * PP-OCR recognizer chosen by language:
 *  - ko      -> PP-OCRv5 korean mobile rec (measured ~98% char accuracy on real
 *               Korean webtoon bubble crops; PP-OCRv6 has no Korean)
 *  - ja/zh/en-> PP-OCRv6 rec small (measured on raw JP/ZH pages 2026-12-21;
 *               see docs/webtoon-engine-v2.md)
 *
 * Vertical Japanese/Chinese columns are rotated 90 degrees counter-clockwise
 * before line detection so lines become horizontal for the recognizer
 * (direction measured on raw Japanese pages: clockwise reads as garbage).
 */
class LineOcr(context: Context) {

    private val env = OrtEnvironment.getEnvironment()
    private val detSession: OrtSession
    private val recKo: OrtSession
    private val recCjk: OrtSession
    private val charsetKo: List<String>
    private val charsetCjk: List<String>

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        detSession = env.createSession(
            Engine2Models.file(context, Engine2Models.LINE_DET).absolutePath, opts
        )
        recKo = env.createSession(
            Engine2Models.file(context, Engine2Models.REC_KOREAN).absolutePath, opts
        )
        recCjk = env.createSession(
            Engine2Models.file(context, Engine2Models.REC_CJK).absolutePath, opts
        )
        // Charsets ship as asset text files next to the models (dict.txt from the
        // model repos; v6 dict extracted from the ONNX metadata "character").
        charsetKo = loadDict(context, "engine2/ppocr_v5_korean_dict.txt")
        charsetCjk = loadDict(context, "engine2/ppocr_v6_dict.txt")
    }

    private fun loadDict(context: Context, asset: String): List<String> =
        context.assets.open(asset).bufferedReader(Charsets.UTF_8).readLines()

    /** Read one detector crop. [lang]: "ko", "ja", "zh", "en". */
    fun readCrop(cropIn: Bitmap, lang: String): String {
        // Flatten alpha onto white first: transparent pixels read as black
        // in the recogniser and can swallow dark lettering.
        var crop = if (cropIn.hasAlpha()) {
            val flat = Bitmap.createBitmap(cropIn.width, cropIn.height, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(flat).apply {
                drawColor(0xFFFFFFFF.toInt())
                drawBitmap(cropIn, 0f, 0f, null)
            }
            flat
        } else cropIn
        if (Engine2Core.shouldRotateForOcr(
                BoxF(0f, 0f, crop.width.toFloat(), crop.height.toFloat()), lang
            )
        ) {
            val m = Matrix().apply { postRotate(-90f) } // counter-clockwise: vertical columns read top-to-bottom
            crop = Bitmap.createBitmap(crop, 0, 0, crop.width, crop.height, m, true)
        }
        val lines = detectLines(crop)
        val session = if (lang == "ko") recKo else recCjk
        val charset = if (lang == "ko") charsetKo else charsetCjk
        return lines.joinToString(" ") { recognize(session, charset, it) }.trim()
    }

    /** DBNet line detection inside the crop; returns line bitmaps top-to-bottom. */
    private fun detectLines(crop: Bitmap): List<Bitmap> {
        val limit = 960
        // Upscale small bubble crops (DBNet misses tiny lettering at native
        // size), cap the long side at the detector limit.
        val longest = max(crop.width, crop.height)
        val scale = when {
            longest > limit -> limit.toFloat() / longest
            longest < 480 -> min(2f, 480f / longest)
            else -> 1f
        }
        val w = max(32, (crop.width * scale).toInt() / 32 * 32)
        val h = max(32, (crop.height * scale).toInt() / 32 * 32)
        val resized = Bitmap.createScaledBitmap(crop, w, h, true)
        val pixels = IntArray(w * h)
        resized.getPixels(pixels, 0, w, 0, 0, w, h)
        val chw = FloatArray(3 * w * h)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (i in pixels.indices) {
            val p = pixels[i]
            chw[i] = (((p shr 16) and 0xFF) / 255f - mean[0]) / std[0]
            chw[w * h + i] = (((p shr 8) and 0xFF) / 255f - mean[1]) / std[1]
            chw[2 * w * h + i] = ((p and 0xFF) / 255f - mean[2]) / std[2]
        }
        val tensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(chw), longArrayOf(1, 3, h.toLong(), w.toLong())
        )
        val prob: Array<Array<FloatArray>>
        detSession.run(mapOf("x" to tensor)).use { result ->
            @Suppress("UNCHECKED_CAST")
            prob = (result[0].value as Array<Array<Array<FloatArray>>>)[0]
        }
        tensor.close()
        // Threshold + connected components -> line boxes (DBNet post-processing,
        // simplified: no polygon unclip; boxes are expanded by padding instead).
        val mask = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            mask[y * w + x] = prob[0][y][x] > 0.3f
        }
        val boxes = componentsToBoxes(mask, w, h)
        if (boxes.isEmpty()) {
            // DBNet found no line: only a clearly single-line crop may go to
            // the recogniser whole. A multi-line bubble sent as one line
            // reads as garbage/empty and hides the real failure.
            return if (crop.height <= crop.width * 0.45f) listOf(crop) else emptyList()
        }
        val sx = crop.width.toFloat() / w
        val sy = crop.height.toFloat() / h
        return boxes.sortedBy { it.cy }.map { b ->
            // Padding around the line box: recogniser needs breathing room
            // or edge glyphs get clipped.
            val padX = max(4, ((b.x2 - b.x1) * sx * 0.04f).toInt())
            val padY = max(4, ((b.y2 - b.y1) * sy * 0.18f).toInt())
            val x1 = max(0, (b.x1 * sx).toInt() - padX)
            val y1 = max(0, (b.y1 * sy).toInt() - padY)
            val x2 = min(crop.width, (b.x2 * sx).toInt() + padX)
            val y2 = min(crop.height, (b.y2 * sy).toInt() + padY)
            Bitmap.createBitmap(crop, x1, y1, max(1, x2 - x1), max(1, y2 - y1))
        }
    }

    private fun componentsToBoxes(mask: BooleanArray, w: Int, h: Int): List<BoxF> {
        val seen = BooleanArray(w * h)
        val boxes = ArrayList<BoxF>()
        val stack = ArrayDeque<Int>()
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var minX = w; var minY = h; var maxX = 0; var maxY = 0; var count = 0
            stack.addLast(start)
            seen[start] = true
            while (stack.isNotEmpty()) {
                val i = stack.removeLast()
                val x = i % w; val y = i / w
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until w && ny in 0 until h) {
                        val ni = ny * w + nx
                        if (mask[ni] && !seen[ni]) {
                            seen[ni] = true
                            stack.addLast(ni)
                        }
                    }
                }
            }
            if (count >= 12 && maxX - minX >= 6 && maxY - minY >= 5) {
                boxes.add(BoxF(minX.toFloat(), minY.toFloat(), (maxX + 1).toFloat(), (maxY + 1).toFloat()))
            }
        }
        // Merge boxes on the same text row.
        val merged = ArrayList<BoxF>()
        for (b in boxes.sortedBy { it.cy }) {
            val last = merged.lastOrNull()
            if (last != null &&
                min(b.y2, last.y2) - max(b.y1, last.y1) > 0.5f * min(b.h, last.h)
            ) {
                merged[merged.lastIndex] = BoxF(
                    min(last.x1, b.x1), min(last.y1, b.y1),
                    max(last.x2, b.x2), max(last.y2, b.y2),
                )
            } else merged.add(b)
        }
        return merged
    }

    private fun recognize(session: OrtSession, charset: List<String>, line: Bitmap): String {
        val targetH = 48
        val targetW = max(16, line.width * targetH / max(1, line.height))
        val resized = Bitmap.createScaledBitmap(line, targetW, targetH, true)
        val pixels = IntArray(targetW * targetH)
        resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        val chw = FloatArray(3 * targetW * targetH)
        for (i in pixels.indices) {
            val p = pixels[i]
            chw[i] = (((p shr 16) and 0xFF) / 255f - 0.5f) / 0.5f
            chw[targetW * targetH + i] = (((p shr 8) and 0xFF) / 255f - 0.5f) / 0.5f
            chw[2 * targetW * targetH + i] = ((p and 0xFF) / 255f - 0.5f) / 0.5f
        }
        val tensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(chw), longArrayOf(1, 3, targetH.toLong(), targetW.toLong())
        )
        val logits: Array<FloatArray>
        session.run(mapOf("x" to tensor)).use { result ->
            @Suppress("UNCHECKED_CAST")
            logits = (result[0].value as Array<Array<FloatArray>>)[0]
        }
        tensor.close()
        return Engine2Core.ctcDecode(logits, charset)
    }

    fun close() {
        detSession.close(); recKo.close(); recCjk.close()
    }
}
