# Webtoon Engine v2 — design and evidence

Branch: `webtoon-engine-v2`. Status: engine modules added under
`app/src/main/java/com/ashraf/novelstudio/engine2/`; not yet wired into
Scan/Live UI. Existing engine untouched.

## Architecture

Bubble detector + text detector find the writing, crop it, hand the crop to
OCR. OCR only reads the crop accurately; it never has to understand a page.

```
page Bitmap
  -> BubbleTextDetector   ogkalu RT-DETR-v2 int8 (bubble / text_bubble / text_free)
  -> pair + dedupe        Engine2Core.pairRegions
  -> LineOcr per crop     PP-OCRv6 det (lines) + PP-OCR recognizer by language
  -> BubbleCleaner        mode-colour solid fill / diffusion inpaint, sanity-checked
  -> Engine2Region list   fractions, bg/fg, soft, safe write rect, OCR text
translation: chatbot website, as before (no API key)
```

## Models (downloaded on demand, SHA-256 verified, never in the APK)

| Part | Model | Size | License |
|---|---|---|---|
| Bubble+text detector | ogkalu/comic-text-and-bubble-detector `detector-v4-s_int8.onnx` | 11.1 MB | Apache-2.0 |
| Line detector | PP-OCRv6 det small | 9.9 MB | Apache-2.0 |
| Korean OCR | PP-OCRv5 korean mobile rec | 13.4 MB | Apache-2.0 |
| JA/ZH/EN OCR | PP-OCRv6 rec small | 21.2 MB | Apache-2.0 |

PP-OCRv6 has no Korean, so Korean keeps the v5 model. Total for all languages
≈ 56 MB optional download; Korean-only ≈ 35 MB.

Runtime: the app already ships `onnxruntime-android` 1.21.1; its AAR contains
`armeabi-v7a` (verified by inspecting the 1.20.0 and 1.22.0 AARs), so the
32-bit phone needs no new runtime. Pin the ORT version; newer releases have
dropped armv7 before.

TODO before UI wiring: host the two PP-OCRv6 ONNX files (exact SHA-256 in
`Engine2Models.kt`) as a GitHub Release asset or on Hugging Face and fill in
their URLs. The detector and Korean recognizer already have public URLs.

## Evidence (dev machine, real pages; phone numbers still to measure)

Test pages: Japanese manga (B/W), Korean webtoon strips (colour, raw Hangul
from Naver), Chinese manhua (colour). English-translated editions for JP/ZH
pages; Korean strips are raw.

- Detector: bubbles and text boxes found on nearly every test page at
  0.35 threshold, tight boxes, 0.3–1.4 s/page on a 4-core x86 CPU including
  tall-strip slicing. The 43 MB full int8 model gave near-identical counts
  at 3–4× the time, so the 11 MB v4-s int8 is the pick. comic-text-detector
  (90 MB, 2.3–3.6 s/page, noisy mask on screentone) rejected for mobile.
- Korean OCR: PP-OCRv5 korean rec read 15 real Hangul bubble crops at
  roughly 98% character accuracy (a few spacing issues, 1-char errors on
  stylized fonts). Indra OCR was tested as requested: its document pipeline
  garbled bold/large bubble text and emitted table HTML; its raw CJK
  recognizer was worse than PP-OCR Korean and its weights carry a modified
  OpenRAIL-M licence. Not chosen.
- English OCR: PP-OCRv6 rec small read all English test crops perfectly.
  Japanese/Chinese accuracy is vendor-claimed (JP 88.2% in-house) and still
  needs on-device verification with raw pages.
- Cleaning: solid bubbles cleaned by mode-colour fill restricted to the
  stroke mask; white bubbles stayed white in every proof image. The old
  black-background bug came from sampling colour outside the bubble
  (ring median hitting the dark panel); v2 samples only inside the bubble,
  writes only inside the stroke mask, forces opaque alpha, and sanity-checks
  cleaned luminance against the sampled background with solid-fill fallback.
- Placement: safe rect = bubble inset 10% (never smaller than the text box),
  binary-search font fit with StaticLayout (correct Bengali shaping).

## Unit tests

`Engine2CoreTest` (10 tests): NMS, pairing/dedupe, background sampling,
black-on-white sanity rejection, text colour, safe rect, CTC decode,
vertical-crop rotation. Verified passing on the JVM.

## Still to verify on the phone

1. Detector + OCR speed and RAM on the armv7 medium phone (per page/strip).
2. Japanese raw pages (vertical text rotation path) and Chinese raw pages.
3. SFX / text on artwork (diffusion inpaint quality) vs the old MI-GAN path.
4. Wiring into Scan/Live behind a setting, keeping the old engine as fallback
   until v2 proves itself on real chapters.
