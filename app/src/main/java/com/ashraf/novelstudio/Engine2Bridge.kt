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
 * ONE decision lives here (Ashraf's rule): Scan/Live OCR is Engine v2 PP-OCR
 * only. ML Kit runs only when the user explicitly chose it in the menu
 * (ocrEngine="mlkit"). Google Lens is never called from Scan/Live. If the
 * Engine v2 models are missing, scanning stops BEFORE it starts with a
 * message naming the download path — it never silently falls back.
 * WebModeExtractor.readSlice hands each panel slice to engine2: detector
 * finds bubble+text, crops go to PP-OCR. The output is the same WmBubble
 * list the writer/layout store already consume, so translation (chatbot
 * website) and placement are untouched. A partial read keeps the bubbles
 * that were read; a failure is reported, never re-read by an old engine.
 */
internal object Engine2Bridge {

    const val PREF = "wmEngine2"
    private const val MIGRATED_PREF = "ocrEngineEngine2Only"

    /** The single OCR decision for Scan/Live. */
    enum class Mode { ENGINE2, MLKIT_EXPLICIT, MODELS_MISSING }

    /** What processSlice did with one slice; callers must not guess. */
    enum class SliceOutcome { HANDLED, FAILED, MODELS_MISSING, NOT_ENGINE2_MODE }

    /** Plain note about the last slice (partial counts, failure reason) for the step chip. */
    @Volatile var lastSliceNote: String = ""
        private set

    /**
     * One-time migration: old saved choices (ocrEngine="lens", the wmEngine2
     * on/off switch) are discarded so they cannot fight each other. After
     * this, ocrEngine is "engine2" unless the user explicitly picks ML Kit
     * in the menu from now on.
     */
    fun migrateOnce(context: Context) {
        if (Prefs.bool(context, MIGRATED_PREF, false)) return
        Prefs.put(context, "ocrEngine", "engine2")
        Prefs.putBool(context, PREF, true)
        Prefs.putBool(context, MIGRATED_PREF, true)
    }

    /** Engine v2 is selected unless ML Kit was explicitly chosen in the menu. */
    fun engine2Selected(context: Context): Boolean {
        migrateOnce(context)
        return Prefs.get(context, "ocrEngine", "engine2") != "mlkit"
    }

    fun mode(context: Context, lang: String): Mode = when {
        !engine2Selected(context) -> Mode.MLKIT_EXPLICIT
        modelsReady(context, lang) -> Mode.ENGINE2
        else -> Mode.MODELS_MISSING
    }

    /** Mode when the language is not known yet (menu/chip): any recognizer counts. */
    fun modeAnyLang(context: Context): Mode = when {
        !engine2Selected(context) -> Mode.MLKIT_EXPLICIT
        anyModelsReady(context) -> Mode.ENGINE2
        else -> Mode.MODELS_MISSING
    }

    /** True only when Engine v2 will actually read (selected AND models present). */
    fun enabled(context: Context): Boolean = modeAnyLang(context) == Mode.ENGINE2

    fun missingMessage(): String =
        "Engine v2 PP-OCR models missing — download in Menu → ADVANCED → WEBTOON TOOLS → " +
            "Webtoon Engine v2 (about 55 MB). Scan stopped. Google Lens / ML Kit will NOT be used instead."

    /** Short real name of the OCR that will read, for menu and chip. */
    fun displayName(context: Context): String = when (modeAnyLang(context)) {
        Mode.ENGINE2 -> "Engine v2 PP-OCR"
        Mode.MLKIT_EXPLICIT -> "ML Kit (chosen in menu)"
        Mode.MODELS_MISSING -> "Engine v2 PP-OCR (models missing)"
    }

    /** Detector + line detector + at least one recognizer on the phone. */
    fun anyModelsReady(context: Context): Boolean =
        Engine2Models.isReady(context, Engine2Models.DETECTOR) &&
            Engine2Models.isReady(context, Engine2Models.LINE_DET) &&
            (Engine2Models.isReady(context, Engine2Models.REC_KOREAN) ||
                Engine2Models.isReady(context, Engine2Models.REC_CJK))

    /** One plain line for the step chip: which OCR will read, or exactly what to download and where. */
    fun statusFor(context: Context, lang: String): String = when (mode(context, lang)) {
        Mode.ENGINE2 -> "Engine v2 PP-OCR"
        Mode.MLKIT_EXPLICIT -> "ML Kit (chosen in menu)"
        Mode.MODELS_MISSING -> missingMessage()
    }

    /** Menu choice: Engine v2 (default) or ML Kit explicitly. There is no Lens choice. */
    fun setEnabled(context: Context, on: Boolean) {
        migrateOnce(context)
        Prefs.put(context, "ocrEngine", if (on) "engine2" else "mlkit")
        Prefs.putBool(context, PREF, on)
    }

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
     * and [out] index-aligned. HANDLED covers a full read, a partial read
     * (read bubbles are kept, [lastSliceNote] says how many regions were
     * unread) and an empty slice (0 bubbles is a real answer, not a failure).
     * FAILED / MODELS_MISSING never fall back to an old engine.
     * NOT_ENGINE2_MODE is the only outcome where the caller may run ML Kit,
     * because the user explicitly chose it in the menu.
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
    ): SliceOutcome {
        val lang = when (script) {
            OcrScript.KOREAN -> "ko"
            OcrScript.JAPANESE -> "ja"
            OcrScript.CHINESE -> "zh"
            OcrScript.LATIN -> "en"
        }
        when (mode(context, lang)) {
            Mode.MLKIT_EXPLICIT -> return SliceOutcome.NOT_ENGINE2_MODE
            Mode.MODELS_MISSING -> {
                lastSliceNote = missingMessage()
                return SliceOutcome.MODELS_MISSING
            }
            Mode.ENGINE2 -> Unit
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        return try {
            // Cleaning is deferred out of the scan path: diffusion inpaint per
            // slice was a large part of the 10 s+ per screen. Bubble cover
            // boxes (correct sampled bg) hide the old lettering at placement.
            val result = synchronized(this) { engine(context).processPage(bmp, lang, clean = false) }
            val unread = result.regions.count { it.sourceText.isBlank() }
            lastSliceNote = if (unread > 0)
                "partial: $unread of ${result.regions.size} regions unread"
            else ""
            if (unread > 0) {
                OcrDiag.log("ENGINE2", "partial read kept: $unread of ${result.regions.size} regions unread")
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
            // 0 bubbles (empty slice, or every region unread) is HANDLED:
            // the slice was read by Engine v2; no old engine re-reads it.
            if (added.isEmpty()) {
                OcrDiag.log("ENGINE2", "lang=$lang bubbles=0 regions=${result.regions.size} ms=${android.os.SystemClock.elapsedRealtime() - t0}")
                return SliceOutcome.HANDLED
            }
            for ((text, bubble) in added) {
                texts.add(text)
                out.add(bubble)
            }
            // Whole-image slice: hand the cleaned picture to the same cache the
            // writer already draws from, and mark every bubble erased. For tall
            // sliced panels the cover boxes (correct bg now) do the hiding.
            val wholeImage = x0 == 0 && y0 == 0 && sample == 1 &&
                bmp.width == fullW && bmp.height == fullH
            if (wholeImage && result.cleanedReady && Prefs.bool(context, "wmTextRemoval2", true)) {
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
            SliceOutcome.HANDLED
        } catch (e: Throwable) {
            // Reported, never re-read by Lens/ML Kit behind the user's back.
            lastSliceNote = "Engine v2 PP-OCR failed on this slice (${e.javaClass.simpleName})"
            OcrDiag.log("ENGINE2", "failed, no fallback: ${e.javaClass.simpleName} ${e.message}")
            SliceOutcome.FAILED
        }
    }
}
