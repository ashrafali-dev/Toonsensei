package com.ashraf.novelstudio.engine2

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Bubble + text detector: ogkalu RT-DETR-v2 int8 (11.1 MB, Apache-2.0).
 * Input 640x640 (training resized, not cropped); tall webtoon strips are sliced
 * vertically with overlap, exactly like its training data, then merged with NMS.
 *
 * Measured on the dev machine (4-core x86, ONNX Runtime CPU): 0.3-1.4 s per page
 * including slicing. Phone speed must be measured on the phone — not claimed here.
 */
class BubbleTextDetector(context: Context) {

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val model = Engine2Models.file(context, Engine2Models.DETECTOR)
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(model.absolutePath, opts)
    }

    fun detect(bitmap: Bitmap, scoreThr: Float = 0.35f): List<Detection> {
        val w = bitmap.width
        val h = bitmap.height
        val dets = ArrayList<Detection>()
        if (h > w * 1.6f) {
            val sliceH = (w * 1.6f).toInt()
            val step = (w * 1.2f).toInt()
            var y = 0
            while (true) {
                val y2 = minOf(h, y + sliceH)
                val slice = Bitmap.createBitmap(bitmap, 0, y, w, y2 - y)
                dets.addAll(detectSlice(slice, y.toFloat(), scoreThr))
                if (y2 >= h) break
                y += step
            }
        } else {
            dets.addAll(detectSlice(bitmap, 0f, scoreThr))
        }
        return Engine2Core.nms(dets)
    }

    private fun detectSlice(slice: Bitmap, yOffset: Float, scoreThr: Float): List<Detection> {
        val resized = Bitmap.createScaledBitmap(slice, 640, 640, true)
        val pixels = IntArray(640 * 640)
        resized.getPixels(pixels, 0, 640, 0, 0, 640, 640)
        val chw = FloatArray(3 * 640 * 640)
        for (i in pixels.indices) {
            val p = pixels[i]
            chw[i] = ((p shr 16) and 0xFF) / 255f
            chw[640 * 640 + i] = ((p shr 8) and 0xFF) / 255f
            chw[2 * 640 * 640 + i] = (p and 0xFF) / 255f
        }
        val imageTensor = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(chw), longArrayOf(1, 3, 640, 640)
        )
        val sizeTensor = OnnxTensor.createTensor(
            env,
            // Pass (640,640) like the main detector: boxes come back in model
            // space and we scale them ourselves below. Passing the slice size
            // depended on the [height,width] vs [width,height] convention and
            // shifted every box on non-square slices — crops then cut empty
            // artwork and OCR returned nothing.
            LongBuffer.wrap(longArrayOf(640L, 640L)),
            longArrayOf(1, 2),
        )
        val out = ArrayList<Detection>()
        session.run(mapOf("images" to imageTensor, "orig_target_sizes" to sizeTensor)).use { result ->
            @Suppress("UNCHECKED_CAST")
            val labels = (result[0].value as Array<LongArray>)[0]
            @Suppress("UNCHECKED_CAST")
            val boxes = (result[1].value as Array<Array<FloatArray>>)[0]
            @Suppress("UNCHECKED_CAST")
            val scores = (result[2].value as Array<FloatArray>)[0]
            for (i in scores.indices) {
                if (scores[i] < scoreThr) continue
                val b = boxes[i]
                val sx = slice.width / 640f
                val sy = slice.height / 640f
                out.add(
                    Detection(
                        labels[i].toInt(), scores[i],
                        BoxF(b[0] * sx, b[1] * sy + yOffset, b[2] * sx, b[3] * sy + yOffset),
                    )
                )
            }
        }
        imageTensor.close()
        sizeTensor.close()
        return out
    }

    fun close() = session.close()
}
