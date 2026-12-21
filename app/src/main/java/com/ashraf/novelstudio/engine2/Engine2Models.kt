package com.ashraf.novelstudio.engine2

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Webtoon Engine v2 model registry.
 *
 * Models are downloaded on demand into app-private storage (same pattern as the
 * existing BubbleDetector), never bundled in the APK, so the APK stays small and
 * each language pack is optional. Every file is SHA-256 verified before use.
 *
 * Chosen models (see docs/webtoon-engine-v2.md for the test evidence):
 *  - Bubble + text detector: ogkalu comic-text-and-bubble-detector, RT-DETR-v2
 *    fine-tuned on ~11k manga/webtoon/manhua/comic images, int8 ONNX, 11.1 MB,
 *    Apache-2.0. Classes: bubble / text_bubble / text_free.
 *  - Line detector inside a crop: PP-OCRv6 det small, 9.5 MB, Apache-2.0.
 *  - Korean recognizer: PP-OCRv5 korean mobile rec, 12.8 MB, Apache-2.0.
 *  - Japanese/Chinese/English recognizer: PP-OCRv6 rec small, 20.3 MB, Apache-2.0
 *    (no Korean in v6 — that is why Korean keeps its own model).
 *
 * Runtime: the app already ships onnxruntime-android (1.21.1), whose AAR contains
 * armeabi-v7a (verified for 1.20.0 and 1.22.0), so the 32-bit phone is covered
 * without a new runtime.
 */
object Engine2Models {

    data class ModelFile(
        val key: String,
        val fileName: String,
        val url: String,
        val sizeBytes: Long,
        val sha256: String,
    )

    val DETECTOR = ModelFile(
        key = "detector",
        fileName = "ogkalu_detector_v4s_int8.onnx",
        url = "https://huggingface.co/ogkalu/comic-text-and-bubble-detector/resolve/main/detector-v4-s_int8.onnx",
        sizeBytes = 11_120_765L,
        sha256 = "5fe9e4f576e49d4e7e8b0e029d6d3cdc252abd4694113e1cae120e62c931ea79",
    )

    val LINE_DET = ModelFile(
        key = "line_det",
        fileName = "ppocr_v6_det_small.onnx",
        // Official PaddlePaddle ONNX export on HuggingFace. Downloaded and verified
        // 2026-12-21: on 84 raw JP/ZH bubble crops its OCR output was identical to the
        // RapidOCR-packaged file used in the offline tests.
        url = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det_onnx/resolve/main/inference.onnx",
        sizeBytes = 9_880_512L,
        sha256 = "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
    )

    val REC_KOREAN = ModelFile(
        key = "rec_ko",
        fileName = "ppocr_v5_korean_rec.onnx",
        url = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/korean/rec.onnx",
        sizeBytes = 13_401_252L,
        sha256 = "322f140154c820fcb83c3d24cfe42c9ec70dd1a1834163306a7338136e4f1eaa",
    )

    val REC_CJK = ModelFile(
        key = "rec_cjk",
        fileName = "ppocr_v6_rec_small.onnx",
        // Official PaddlePaddle ONNX export on HuggingFace; verified as LINE_DET above.
        url = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/main/inference.onnx",
        sizeBytes = 21_159_378L,
        sha256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
    )

    val ALL = listOf(DETECTOR, LINE_DET, REC_KOREAN, REC_CJK)

    fun dir(c: Context): File =
        File(c.applicationContext.filesDir, "models/engine2").apply { mkdirs() }

    fun file(c: Context, m: ModelFile): File = File(dir(c), m.fileName)

    // Verified-ready cache: isReady is called per slice, and hashing ~34 MB of
    // models every time stalled OCR. Key = path + length + mtime, so a replaced
    // file is re-verified once.
    private val readyCache = HashMap<String, Boolean>()

    @Synchronized
    fun isReady(c: Context, m: ModelFile): Boolean {
        val f = file(c, m)
        if (!f.exists() || f.length() != m.sizeBytes) return false
        val key = f.absolutePath + "|" + f.length() + "|" + f.lastModified()
        readyCache[key]?.let { return it }
        val ok = sha256(f) == m.sha256
        readyCache[key] = ok
        return ok
    }

    /** Blocking download with progress callback (call from a background thread). */
    fun download(c: Context, m: ModelFile, onProgress: (Int) -> Unit): Boolean {
        if (m.url.isEmpty()) return false
        val target = file(c, m)
        val tmp = File(target.parentFile, m.fileName + ".part")
        return try {
            val conn = URL(m.url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (m.sizeBytes > 0) onProgress((done * 100 / m.sizeBytes).toInt())
                    }
                }
            }
            if (tmp.length() != m.sizeBytes || sha256(tmp) != m.sha256) {
                tmp.delete()
                false
            } else {
                tmp.renameTo(target)
                true
            }
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
