package com.ashraf.novelstudio

import android.content.Context
import android.graphics.Bitmap
import android.util.Log

/*
 * OCR routing for Scan/Live. Exactly two choices exist, decided in
 * Engine2Bridge: Engine v2 PP-OCR (default, reads slices in
 * WebModeExtractor.readSlice) and ML Kit (only when the user explicitly
 * chose it in the menu). Google Lens is NOT part of Scan/Live any more:
 * there is no Lens branch here, no Lens fallback, and no silent switch to
 * ML Kit when Engine v2 models are missing (scanning stops with a message
 * instead — see Engine2Bridge.missingMessage).
 *
 * This router therefore only ever runs ML Kit, and WebModeExtractor guards
 * every entry so it is reached only in MLKIT_EXPLICIT mode.
 */

/** Short, user-visible name of the engine that produced the LAST OCR result (shown in the activity chip). */
internal object OcrEngineStatus {
    @Volatile var label: String = ""
    /** Kept for the diagnostic row; Scan/Live no longer makes Lens requests. */
    @Volatile var lastLensDiagnostic: String = "Google Lens is not used in Scan/Live (Engine v2 PP-OCR only)"
    private val threadLensDiagnostic = ThreadLocal<String>()
    private val threadRouteTicket = ThreadLocal<Long>()
    private val threadRouteForeground = ThreadLocal<Boolean>()
    private var nextRouteTicket = 0L
    @Volatile private var latestForegroundRouteTicket = 0L

    /** Tag every concurrent OCR call so background read-ahead cannot overwrite foreground status. */
    @Synchronized
    fun beginRoute(foreground: Boolean): Long {
        val ticket = ++nextRouteTicket
        threadRouteTicket.set(ticket)
        threadRouteForeground.set(foreground)
        if (foreground) latestForegroundRouteTicket = ticket
        return ticket
    }

    @Synchronized
    fun setLensDiagnostic(message: String) {
        OcrDiag.log("LENS", message)
        threadLensDiagnostic.set(message)
        val ticket = threadRouteTicket.get()
        if (threadRouteForeground.get() == true && ticket != null && ticket == latestForegroundRouteTicket) {
            lastLensDiagnostic = message
        }
    }

    fun currentLensDiagnostic(): String = threadLensDiagnostic.get() ?: lastLensDiagnostic

    fun threadLensDiagnosticOrNull(): String? = threadLensDiagnostic.get()

    @Synchronized
    fun finishRoute(ticket: Long, foreground: Boolean, actual: String) {
        // Use the most recently started visible scan, not whichever request happened to finish last.
        if (foreground && ticket == latestForegroundRouteTicket) label = actual
        threadLensDiagnostic.remove()
        threadRouteTicket.remove()
        threadRouteForeground.remove()
    }

    /** Last OCR failure worth showing in the OCR engine dialog. */
    @Volatile var lastError: String = ""
    @Volatile private var lastToast: String = ""
    @Volatile private var lastCopied: String = ""
    @Volatile private var lastRouteToast: String = ""

    /** Announces only when the real engine changes, not on every real-time OCR frame. */
    @Synchronized
    fun announceRoute(context: Context?, selected: String, actual: String) {
        val name = describe(selected, actual, false).ifBlank { return }
        if (context == null || lastRouteToast == name) return
        lastRouteToast = name
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                android.widget.Toast.makeText(
                    context,
                    "OCR engine: $name",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            } catch (_: Throwable) {}
        }
    }

    /** Copies the error to the clipboard once per distinct message, so it can be pasted into a bug report. */
    fun copyOnce(context: Context?, message: String) {
        if (context == null || message == lastCopied) return
        lastCopied = message
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("NovelStudio OCR error", message))
        } catch (_: Throwable) {}
    }

    /** Shows a long toast once per distinct message (so a failing scan loop does not spam the screen). */
    fun toastOnce(context: Context?, message: String) {
        if (context == null || message == lastToast) return
        lastToast = message
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {}
        }
    }

    /** The real name of the engine that read — never a preference guess. */
    fun describe(selected: String, used: String, fellBack: Boolean): String = when {
        used == "engine2" || selected == "engine2" -> "Engine v2 PP-OCR"
        used.startsWith("mlkit") || selected == "mlkit" -> "ML Kit (chosen in menu)"
        else -> ""
    }
}

internal class RoutingOcrEngine : OcrEngine {
    @Volatile private var appContext: Context? = null
    private val mlKit: OcrEngine = MlKitOcrEngine()
    /** "engine2" (default) or "mlkit" (explicit menu choice). Nothing else exists. */
    @Volatile private var selectedMode: String = "engine2"

    /** Scan/Live never uses remote text detection any more. */
    fun usesRemoteTextDetection(): Boolean = false

    /** Kept for callers; there is no concurrent Lens client to prepare. */
    fun prepareForConcurrentLens(script: OcrScript) {}

    fun lensReadyForParallelScan(): Boolean = false

    /** No routed read is answered by Lens in Scan/Live. */
    fun lastRouteUsedLens(): Boolean = false

    /** Called by WebMode before the first OCR pass so the chosen engine follows the Settings value. */
    @Synchronized
    fun configure(context: Context) {
        appContext = context.applicationContext
        Engine2Bridge.migrateOnce(context)
        // Only Engine v2 and ML Kit exist. Any older saved value (lens,
        // paddle_*, rapid_onnx, manga) is migrated to Engine v2 once, so
        // nothing keeps pointing at a removed engine.
        var requested = Prefs.get(context, "ocrEngine", "engine2")
        if (requested != "engine2" && requested != "mlkit") {
            Prefs.put(context, "ocrEngine", "engine2")
            requested = "engine2"
        }
        selectedMode = requested
    }

    /** The only engine this router can run. Engine v2 reads slices itself, upstream. */
    private fun active(@Suppress("UNUSED_PARAMETER") script: OcrScript): OcrEngine = mlKit

    private fun route(bitmap: Bitmap, script: OcrScript, run: (OcrEngine) -> OcrResult): OcrResult {
        val waited = OcrGate.Waited()
        val t0 = android.os.SystemClock.elapsedRealtime()
        val foregroundRoute = !OcrGate.isBackgroundThread()
        val statusTicket = OcrEngineStatus.beginRoute(foregroundRoute)
        var used = "?"
        try {
            val result = OcrGate.run(waited) {
                used = "mlkit"
                run(active(script))
            }
            result.engineLabel = OcrEngineStatus.describe(selectedMode, used, false)
            return result
        } catch (e: OcrUnavailableException) {
            // ML Kit model missing/failed must be said out loud, never a silent empty panel.
            OcrEngineStatus.lastError = e.message ?: "ML Kit OCR unavailable"
            OcrEngineStatus.toastOnce(appContext,
                "ML Kit OCR model unavailable (${e.message ?: "unknown"}). " +
                    "Download Engine v2 models in Menu → ADVANCED → WEBTOON TOOLS, or reinstall the app.")
            throw e
        } finally {
            val actualLabel = OcrEngineStatus.describe(selectedMode, used, false)
            OcrEngineStatus.finishRoute(statusTicket, foregroundRoute, actualLabel)
            OcrEngineStatus.announceRoute(appContext, selectedMode, actualLabel)
            val routeLine = "requestedEngine=$selectedMode language=${script.name} " +
                "activeEngine=$used fallbackUsed=false " +
                "job=${Thread.currentThread().name} " +
                "gateWaitMs=${waited.ms} totalMs=${android.os.SystemClock.elapsedRealtime() - t0} " +
                "image=${bitmap.width}x${bitmap.height}" +
                (if (OcrEngineStatus.lastError.isNotBlank()) " lastRouterError=${OcrEngineStatus.lastError.take(120)}" else "")
            Log.i("NovelStudioOCR", routeLine)
            OcrDiag.log("ROUTE", routeLine)
        }
    }

    override fun recognize(bitmap: Bitmap, script: OcrScript): OcrResult =
        route(bitmap, script) { it.recognize(bitmap, script) }

    /** Fresh read (no cache exists on the ML Kit path; kept for manual-extract callers). */
    fun recognizeFresh(bitmap: Bitmap, script: OcrScript, fastMode: Boolean = false): OcrResult =
        route(bitmap, script) {
            if (fastMode) it.recognizeFast(bitmap, script) else it.recognize(bitmap, script)
        }

    override fun recognizeFast(bitmap: Bitmap, script: OcrScript): OcrResult =
        route(bitmap, script) { it.recognizeFast(bitmap, script) }

    override fun recognizeFallback(bitmap: Bitmap, script: OcrScript): OcrResult =
        route(bitmap, script) { it.recognizeFallback(bitmap, script) }

    override fun recognizeRegion(bitmap: Bitmap, script: OcrScript): OcrResult =
        route(bitmap, script) { it.recognizeRegion(bitmap, script) }

    /**
     * Local-only fast read, never routed: ML Kit pre-filter, used ONLY when
     * ML Kit was explicitly chosen in the menu (callers guard on the mode).
     * The result only decides "definitely no text"; nothing it returns is
     * placed on the page.
     */
    fun recognizeLocalFast(bitmap: Bitmap, script: OcrScript): OcrResult =
        OcrGate.run { mlKit.recognizeFast(bitmap, script) }

    /** Never frees an engine while it is reading: the release runs on its own thread, behind OcrGate. */
    override fun close() {
        Thread({
            try { OcrGate.run { mlKit.close() } } catch (_: Throwable) {}
        }, "ns-ocr-close").apply { isDaemon = true }.start()
    }
}
