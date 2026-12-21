package com.ashraf.novelstudio

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.ashraf.novelstudio.engine2.Engine2Models
import com.ashraf.novelstudio.engine2.WebtoonEngine2
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Bridge between Webtoon Engine v2 (engine2 package) and the existing
 * Scan/Live pipeline.
 *
 * Engine v2 is the PRIMARY OCR once its models are downloaded: with no
 * explicit user choice (pref "wmEngine2" never saved) it is ON whenever the
 * models are on the phone. An explicit menu OFF is respected. When the
 * models are missing the caller must say so plainly (see statusFor) instead
 * of silently running the old Lens/ML Kit path. WebModeExtractor.readSlice hands
 * each panel slice to engine2 instead of the old OCR/grouping/style chain:
 * detector finds bubble+text, crops go to PP-OCR, cleaning uses the bubble's
 * own interior colour (the black-background bug cannot recur). The output is
 * the same WmBubble list the writer/layout store already consume, so
 * translation (chatbot website) and placement are untouched. Any failure
 * returns false and the old engine handles the slice — it stays the fallback.
 */
internal object Engine2Bridge {

    const val PREF = "wmEngine2"

    /**
     * Explicit menu choice wins. With no saved choice, Engine v2 is ON as
     * soon as a usable model set is downloaded — it is the primary OCR,
     * not a hidden test switch.
     */
    fun enabled(context: Context): Boolean =
        if (Prefs.has(context, PREF)) Prefs.bool(context, PREF, false)
        else anyModelsReady(context)

    /** True when the user never touched the switch (so missing models must be announced, not hidden). */
    fun noExplicitChoice(context: Context): Boolean = !Prefs.has(context, PREF)

    /** Detector + line detector + at least one recognizer on the phone. */
    fun anyModelsReady(context: Context): Boolean =
        Engine2Models.isReady(context, Engine2Models.DETECTOR) &&
            Engine2Models.isReady(context, Engine2Models.LINE_DET) &&
            (Engine2Models.isReady(context, Engine2Models.REC_KOREAN) ||
                Engine2Models.isReady(context, Engine2Models.REC_CJK))

    /** One plain line for the step chip: which OCR will read, or exactly what to download and where. */
    fun statusFor(context: Context, lang: String): String = when {
        !enabled(context) && Prefs.has(context, PREF) ->
            "Engine v2 OFF in menu — old OCR"
        modelsReady(context, lang) -> "Engine v2 PP-OCR"
        else -> "Engine v2 models missing — download in Menu → ADVANCED → WEBTOON TOOLS → Webtoon Engine v2"
    }

    fun setEnabled(context: Context, on: Boolean) = Prefs.putBool(context, PREF, on)

    /** Models needed for a language: detector + line detector + recognizer. */
    fun neededModels(lang: String): List<Engine2Models.ModelFile> = listOf(
        Engine2Models.DETECTOR,
        Engine2Models.LINE_DET,
        if (lang == "ko") Engine2Models.REC_KOREAN else Engine2Models.REC_CJK,
    )

    fun modelsReady(context: Context, lang: String): Boolean =
        neededModels(lang).all { Engine2Models.isReady(context, it) }

    fun allModelsReady(context: Context): Boolean =
        Engine2Models.ALL.all { Engine2Models.isReady(context, it) }

    fun statusLine(context: Context): String {
        val ready = Engine2Models.ALL.count { Engine2Models.isReady(context, it) }
        return "models $ready/${Engine2Models.ALL.size} downloaded"
    }

    @Volatile private var downloading = false
    fun isDownloading(): Boolean = downloading

    /** Download every missing engine2 model (~55 MB total) on a background thread. */
    fun downloadAll(
        context: Context,
        onProgress: (String) -> Unit,
        onDone: (String?) -> Unit,
    ) {
        if (downloading) return
        downloading = true
        val app = context.applicationContext
        Thread({
            var error: String? = null
            try {
                for (m in Engine2Models.ALL) {
                    if (Engine2Models.isReady(app, m)) continue
                    onProgress("⬇️ Engine v2: downloading ${m.key}…")
                    val ok = Engine2Models.download(app, m) { pct ->
                        if (pct % 25 == 0) onProgress("⬇️ Engine v2 ${m.key}: $pct%")
                    }
                    if (!ok) {
                        error = "download failed: ${m.key}"
                        break
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "download failed"
            } finally {
                downloading = false
            }
            onDone(error)
        }, "ns-engine2-download").start()
    }

    @Volatile private var engine: WebtoonEngine2? = null

    @Synchronized
    private fun engine(context: Context): WebtoonEngine2 =
        engine ?: WebtoonEngine2(context.applicationContext).also { engine = it }

    /**
     * Run engine2 on one panel slice. Coordinates follow readSlice's contract:
     * [bmp] is the slice decoded with [sample] downsampling, its top-left sits
     * at ([x0], [y0]) in the full [fullW]x[fullH] image. Appends to [texts]
     * and [out] index-aligned. Returns false (appending nothing) when engine2
     * is off, models are missing, or anything fails — caller falls back to
     * the old engine for this slice.
     */
    fun processSlice(
        context: Context,
        bmp: Bitmap,
        script: OcrScript,
        y0: Int,
        sample: Int,
        fullW: Int,
        fullH: Int,
        x0: Int,
        src: String,
        texts: MutableList<String>,
        out: MutableList<WmBubble>,
    ): Boolean {
        if (!enabled(context)) return false
        val lang = when (script) {
            OcrScript.KOREAN -> "ko"
            OcrScript.JAPANESE -> "ja"
            OcrScript.CHINESE -> "zh"
            OcrScript.LATIN -> "en"
        }
        if (!modelsReady(context, lang)) return false
        val t0 = android.os.SystemClock.elapsedRealtime()
        return try {
            val result = synchronized(this) { engine(context).processPage(bmp, lang) }
            // Partial read = no claim on the slice: if the detector saw writing
            // that OCR could not read, returning true would silently drop those
            // bubbles. Fall back to the restored Scan/Live engine for the slice.
            val unread = result.regions.count { it.sourceText.isBlank() }
            if (unread > 0) {
                OcrDiag.log("ENGINE2", "partial read: $unread of ${result.regions.size} regions unread, old engine fallback")
                return false
            }
            val added = ArrayList<Pair<String, WmBubble>>()
            for (r in result.regions) {
                val text = r.sourceText.trim()
                if (text.isEmpty()) continue
                val cx = (x0 + r.cx * bmp.width * sample) / fullW
                val cy = (y0 + r.cy * bmp.height * sample) / fullH
                val w = r.w * bmp.width * sample / fullW
                val h = r.h * bmp.height * sample / fullH
                // Overlapping slices see the same bubble twice: keep the first.
                if (out.any { abs(it.cx - cx) < 0.01f && abs(it.cy - cy) < 0.01f }) continue
                if (added.any { abs(it.second.cx - cx) < 0.01f && abs(it.second.cy - cy) < 0.01f }) continue
                added.add(
                    text to WmBubble(
                        src = src,
                        cx = cx, cy = cy, w = w, h = h,
                        angle = 0f,
                        // Glyph size estimate: write-rect height in px over ~2 lines,
                        // as a fraction of image width (writer auto-fits anyway).
                        font = ((if (r.tbh > 0) r.tbh else r.h) * bmp.height * sample / 2f) / fullW,
                        bg = r.bg, fg = r.fg,
                        soft = r.soft,
                        sourceText = text,
                        tcx = if (r.tbw > 0) (x0 + r.tcx * bmp.width * sample) / fullW else 0f,
                        tcy = if (r.tbw > 0) (y0 + r.tcy * bmp.height * sample) / fullH else 0f,
                        tbw = if (r.tbw > 0) r.tbw * bmp.width * sample / fullW else 0f,
                        tbh = if (r.tbw > 0) r.tbh * bmp.height * sample / fullH else 0f,
                        free = r.soft,
                        ocrCx = cx, ocrCy = cy, ocrW = w, ocrH = h,
                    )
                )
            }
            if (added.isEmpty()) return false
            for ((text, bubble) in added) {
                texts.add(text)
                out.add(bubble)
            }
            // Whole-image slice: hand the cleaned picture to the same cache the
            // writer already draws from, and mark every bubble erased. For tall
            // sliced panels the cover boxes (correct bg now) do the hiding.
            val wholeImage = x0 == 0 && y0 == 0 && sample == 1 &&
                bmp.width == fullW && bmp.height == fullH
            if (wholeImage && Prefs.bool(context, "wmTextRemoval2", true)) {
                try {
                    val cleaned = result.cleaned
                    val baos = ByteArrayOutputStream()
                    val mime = if (Build.VERSION.SDK_INT >= 30) {
                        cleaned.compress(Bitmap.CompressFormat.WEBP_LOSSY, 94, baos)
                        "image/webp"
                    } else {
                        cleaned.compress(Bitmap.CompressFormat.PNG, 100, baos)
                        "image/png"
                    }
                    val bytes = baos.toByteArray()
                    val stored = when {
                        src.startsWith("ns-canvas:") -> {
                            val dataUrl = "data:$mime;base64," +
                                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                            WebModeTextRemovalCache.storeCanvasCleaned(src, dataUrl)
                            true
                        }
                        src.startsWith("blob:", true) -> false // cover boxes hide the lettering
                        else -> WebModeTextRemovalCache.store(context, src, bytes, mime)
                    }
                    if (stored) {
                        WebModeTextRemovalCache.setErased(
                            src, added.map { WebModeTextRemovalCache.bubbleKey(it.second) }.toSet()
                        )
                    }
                } catch (_: Throwable) {
                    // Cleaning is optional; cover boxes remain correct without it.
                }
            }
            OcrDiag.log(
                "ENGINE2",
                "lang=$lang bubbles=${added.size} ms=${android.os.SystemClock.elapsedRealtime() - t0} " +
                    "slice=${bmp.width}x${bmp.height} whole=$wholeImage"
            )
            true
        } catch (e: Throwable) {
            OcrDiag.log("ENGINE2", "failed, old engine fallback: ${e.javaClass.simpleName} ${e.message}")
            false
        }
    }
}
