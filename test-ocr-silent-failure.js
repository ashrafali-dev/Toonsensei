// OCR silent-failure regression checks (source-level; phone verification still required).
const fs = require('fs');
const path = require('path');
const root = path.join(__dirname, 'app/src/main/java/com/ashraf/novelstudio');
const read = f => fs.readFileSync(path.join(root, f), 'utf8');
let fail = 0;
const check = (name, cond) => { console.log((cond ? 'PASS' : 'FAIL') + ' ' + name); if (!cond) fail++; };

const routing = read('OcrRouting.kt');
// Engine2-only: Lens is gone from Scan/Live; ML Kit only if chosen in menu.
check('no Lens branch in routing', !routing.includes('LensOcrEngine('));
check('no silent Lens-empty fallback', !routing.includes('Google Lens returned no usable text'));
check('ML Kit unavailable is announced', routing.includes('ML Kit OCR model unavailable'));

const bridge = read('Engine2Bridge.kt');
check('Engine2 selected unless ML Kit chosen', bridge.includes('Prefs.get(context, "ocrEngine", "engine2") != "mlkit"'));
check('missing-model message names the menu path', bridge.includes('Menu → ADVANCED → WEBTOON TOOLS'));
check('missing models: no substitute engine', bridge.includes('Google Lens / ML Kit will NOT be used instead'));

const ext = read('WebModeExtractor.kt');
check('chip shows detector boxes + OCR lines', ext.includes('Detector: ${retry.second} boxes · OCR'));
check('chip shows Engine v2 bubbles', ext.includes('Engine v2 PP-OCR'));
check('detector crop retry exists', ext.includes('detectorCropRetry'));

const lens = read('LensOcrEngine.kt');
check('negative cache shortened to 3s', lens.includes('EMPTY_CACHE_TTL_MS = 3_000L'));
check('fast deadline 6s', lens.includes('FAST_TOTAL_DEADLINE_MS = 6_000L'));
check('NO_TEXT quality-70 retry', lens.includes('jpegQuality = 70'));
check('manual/rescan bypass prefilter', lens.includes('bypassCache = true, skipBubblePrefilter = true'));

// Non-square slice box scaling: model space 640x640 -> slice 720x1152.
const sx = 720 / 640, sy = 1152 / 640;
const box = [64, 64, 576, 576].map((v, i) => v * (i % 2 === 0 ? sx : sy));
check('non-square scaling x', Math.abs(box[0] - 72) < 0.001 && Math.abs(box[2] - 648) < 0.001);
check('non-square scaling y', Math.abs(box[1] - 115.2) < 0.001 && Math.abs(box[3] - 1036.8) < 0.001);
const det = read('engine2/BubbleTextDetector.kt');
check('detector passes (640,640) and self-scales', det.includes('longArrayOf(640L, 640L)') && det.includes('slice.width / 640f'));

for (const f of ['OcrRouting.kt', 'WebModeExtractor.kt', 'LensOcrEngine.kt', 'Engine2Bridge.kt', 'Prefs.kt',
  'engine2/BubbleTextDetector.kt', 'engine2/WebtoonEngine2.kt', 'engine2/LineOcr.kt', 'engine2/Engine2Core.kt']) {
  const src = read(f);
  const bal = [...src].reduce((a, c) => a + (c === '{' ? 1 : c === '}' ? -1 : 0), 0);
  check('brace balance ' + f, bal === 0);
  check('no animation ' + f, !/ValueAnimator|ObjectAnimator|\.animate\(|TransitionManager/.test(src));
}
process.exit(fail ? 1 : 0);
