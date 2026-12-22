// Engine2-only Scan/Live + Live trigger + scan speed guards (source-level;
// compile is CI, phone verification is Ashraf's).
const fs = require('fs');
const path = require('path');
const root = path.join(__dirname, 'app/src/main/java/com/ashraf/novelstudio');
const read = f => fs.readFileSync(path.join(root, f), 'utf8');
let fail = 0;
const check = (name, cond) => { console.log((cond ? 'PASS' : 'FAIL') + ' ' + name); if (!cond) fail++; };

const bridge = read('Engine2Bridge.kt');
check('single Mode decision', bridge.includes('enum class Mode { ENGINE2, MLKIT_EXPLICIT, MODELS_MISSING }'));
check('SliceOutcome', bridge.includes('enum class SliceOutcome { HANDLED, FAILED, MODELS_MISSING, NOT_ENGINE2_MODE }'));
check('lastSliceNote', bridge.includes('lastSliceNote'));
check('one-time migration pref', bridge.includes('"ocrEngineEngine2Only"') && bridge.includes('Prefs.put(context, "ocrEngine", "engine2")'));
check('engine2Selected = not mlkit', bridge.includes('Prefs.get(context, "ocrEngine", "engine2") != "mlkit"'));
check('missing message download path + no substitute',
  bridge.includes('Menu → ADVANCED → WEBTOON TOOLS') &&
  bridge.includes('Scan stopped. Google Lens / ML Kit will NOT be used instead.'));
check('partial read kept with note', bridge.includes('"partial: $unread of ${result.regions.size} regions unread"'));
check('zero bubbles HANDLED', bridge.includes('bubbles=0') && bridge.includes('return SliceOutcome.HANDLED'));
check('exception FAILED no fallback', bridge.includes('SliceOutcome.FAILED') && !bridge.includes('old engine fallback'));
check('cleaning deferred in scan path', bridge.includes('processPage(bmp, lang, clean = false)'));
check('cleaned stored only when ready', bridge.includes('result.cleanedReady'));

const routing = read('OcrRouting.kt');
check('routing: no Lens engine construction', !routing.includes('LensOcrEngine('));
check('routing: usesRemoteTextDetection=false', routing.includes('fun usesRemoteTextDetection(): Boolean = false'));
check('routing: configure only engine2/mlkit',
  routing.includes('requested != "engine2" && requested != "mlkit"'));
check('routing: active always ML Kit', routing.includes('private fun active(@Suppress("UNUSED_PARAMETER") script: OcrScript): OcrEngine = mlKit'));
check('routing: no Lens empty fallback text', !routing.includes('Google Lens returned no usable text'));
check('routing: real names', routing.includes('"Engine v2 PP-OCR"') && routing.includes('"ML Kit (chosen in menu)"'));
check('routing: no paddle name', !/paddle/i.test(routing.replace('paddle_*', '')));

const ext = read('WebModeExtractor.kt');
check('model gate in begin', ext.includes('if (modelsMissingFor(newScript("", startUrl).current)) { failModelsMissing(); return }'));
check('model gate beginAhead/processAhead/processInner/processForce',
  (ext.match(/modelsMissingFor\(script\.current\)/g) || []).length >= 3);
check('gate fails OCR_MODEL_UNAVAILABLE', ext.includes('fail(WebModeError.OCR_MODEL_UNAVAILABLE, msg)'));
check('lensParallel=false', ext.includes('val lensParallel = false'));
check('lensParallelSlices=false', ext.includes('val lensParallelSlices = false'));
check('useParallelLens=false', ext.includes('val useParallelLens = false'));
check('prefilter only MLKIT_EXPLICIT',
  ext.includes('if (Engine2Bridge.mode(wv.context, langOf(st.current)) != Engine2Bridge.Mode.MLKIT_EXPLICIT) return false'));
check('readSlice outcome: old chain only NOT_ENGINE2_MODE',
  ext.includes('Engine2Bridge.SliceOutcome.NOT_ENGINE2_MODE -> Unit'));
check('readSlice partial note on chip', ext.includes('Engine2Bridge.lastSliceNote'));
check('preRecognized not re-read by Engine2', ext.includes('if (preRecognized == null) {'));
check('readWholeViewport Engine2', ext.includes('engine2 whole-viewport outcome='));
check('manual hard OCR only MLKIT_EXPLICIT',
  ext.includes('Engine2Bridge.Mode.MLKIT_EXPLICIT) {\n                        // Manual hard OCR'));
check('recognizeInner hard guard', ext.includes('Engine v2 PP-OCR mode: ML Kit/Lens path must not run in Scan/Live'));
check('detectorCropRetry off in whole-chapter scan',
  ext.includes('skipped in whole-chapter scan (speed guard)'));
check('detector wait 9s all modes', ext.includes('earlyDet.get(9, java.util.concurrent.TimeUnit.SECONDS)') &&
  !ext.includes('else earlyDet.get()'));
check('no lens pref check in extractor', !ext.includes('"ocrEngine", "mlkit") == "lens"'));

const cleaner = read('engine2/BubbleCleaner.kt');
const engine2 = read('engine2/WebtoonEngine2.kt');
check('BubbleCleaner sampleOnly (no diffusion in scan)', cleaner.includes('fun sampleOnly'));
check('WebtoonEngine2 clean flag + cleanedReady',
  engine2.includes('clean: Boolean = true') && engine2.includes('cleanedReady'));

const main = read('MainActivity.kt');
check('signature has quantized position',
  main.includes('Math.round(r.top/(vh/3))') && main.includes('Math.round(r.left/(vw/3))'));
check('CSS background signature has position',
  main.includes("Math.round(br.left/(vw/3))") && main.includes("Math.round(br.top/(vh/3))"));
check('enableRealtimeMode resets auto+poll+signature',
  main.includes('Prefs.putBool(this, "rtAutoOcrEnabled", true)') &&
  main.includes('deepSeekPollBusy = false') && main.includes('updateProgressUi()'));
check('Live re-tap self-heals',
  main.includes('if (target == ReadMode.REALTIME) enableRealtimeMode()'));
check('schedule always re-arms (no busy gate)',
  !main.includes('if (deepSeekPollBusy) return') &&
  main.includes('handler.removeCallbacks(deepSeekVisiblePoll)'));
check('signature reset only on URL change', main.includes('if (urlChanged) {'));
check('poll watchdog armed', main.includes('deepSeekPollWatchdog') &&
  main.includes('Live poll watchdog: poll stale'));
check('chip truth: web mode off / manual / not watching',
  main.includes('Live: Web Mode off') && main.includes('Live: manual') &&
  main.includes('Live: not watching'));
check('450ms ticker self-heal', main.includes('Self-heal: Live on + auto on + poll dead'));
check('scroll wakes dead poll', main.includes('wake it now instead of waiting for the watchdog'));
check('lensRealtimeFastPath=false', main.includes('private fun lensRealtimeFastPath(): Boolean = false'));
check('menu only engine2/mlkit', main.includes('val keys = arrayOf("engine2", "mlkit")'));
check('chip real OCR name', main.includes('private fun shortOcrEngineName(): String = Engine2Bridge.displayName(this)'));
check('Engine2 menu label truthful', main.includes('models missing, tap to download'));
check('no paddle name in MainActivity', !/paddle/i.test(main));

// Signature behaviour: same long image, scrolled => signature changes.
function sig(top, left, vh, vw) {
  return 'IMG:x@720x4000#' + Math.round(left / (vw / 3)) + ',' + Math.round(top / (vh / 3));
}
check('signature changes on scroll inside long image', sig(-100, 0, 900, 400) !== sig(-700, 0, 900, 400));
check('signature stable on tiny jitter', sig(-100, 0, 900, 400) === sig(-130, 0, 900, 400));

for (const f of ['OcrRouting.kt', 'WebModeExtractor.kt', 'Engine2Bridge.kt', 'MainActivity.kt',
  'engine2/WebtoonEngine2.kt', 'engine2/BubbleCleaner.kt']) {
  const src = read(f);
  const bal = [...src].reduce((a, c) => a + (c === '{' ? 1 : c === '}' ? -1 : 0), 0);
  check('brace balance ' + f, bal === 0);
  check('no animation ' + f, !/ValueAnimator|ObjectAnimator|\.animate\(|TransitionManager/.test(src));
}
process.exit(fail ? 1 : 0);
