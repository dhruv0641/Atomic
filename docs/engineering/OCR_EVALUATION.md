# OCR and barcode backend evaluation (2026-12-19)

## Available ML Kit models

Google documents bundled Latin and Devanagari Text Recognition v2 artifacts at
16.0.1 and bundled barcode scanning at 17.3.0. Bundled models avoid first-use model
downloads. Gujarati script is outside the documented recognizer script set;
Devanagari must not be advertised as Gujarati support.

Sources:
- https://developers.google.com/ml-kit/vision/text-recognition/v2/android
- https://developers.google.com/ml-kit/vision/text-recognition/v2/languages
- https://developers.google.com/ml-kit/vision/barcode-scanning/android

## Private Mode integration constraint

ML Kit processes input/output locally, but its terms describe SDK metrics and
occasional server contact. Its data disclosure includes installation identifiers,
device/application information, configuration and performance events, including
bundled features. These calls are outside Friday's provider/MCP OkHttp client.
Bundling alone does not establish the zero-network Private Mode invariant.

No production ML Kit dependency has been added during this evaluation. Before
integration, validate a supported telemetry control or a backend isolated from
network access across initialization, inference, shutdown and deferred jobs.
Reject OCR while that constraint cannot be met rather than silently weakening
Private Mode. A separately evaluated offline engine is also an option.

Sources:
- https://developers.google.com/ml-kit/terms
- https://developers.google.com/ml-kit/android-data-disclosure
- https://developers.google.com/android/reference/com/google/mlkit/common/MlKit

## Current status and independent work

P6-1 now uses Tesseract4Android 4.9.0 with bundled tessdata_fast 4.1.0
English, Hindi and Gujarati models. ML Kit was evaluated but not integrated
because of its telemetry boundary. Tesseract's Java/JNI image recognition path
uses no runtime model downloads or network client. Model weights and their
Apache-2.0 license are generated into build assets from the official release;
SHA-256 pins in tools/ocr-models.gradle.kts are checked during model preparation.
At first use only model weights are copied into noBackupFilesDir; image pixels,
recognized text and hOCR are kept in memory and released after the request.

The read_image_text tool shares the local-source/16 MiB/2048-pixel input policy.
Native instances are serialized, recycled per request, and recognition checks
cancellation/deadline progress through getHOCRText before returning plain text.
Results are labeled untrusted; raw text is not spoken or automatically executed.

OnePlus 12 clean printed-fixture evaluation in Private Mode (2026-12-19):

| Language | Character error rate (whitespace excluded) | Engine confidence | Recognition time |
|---|---:|---:|---:|
| English | 0% | 96/100 | 152 ms |
| Hindi | 4.76% | 92/100 | 96 ms |
| Gujarati | 0% | 96/100 | 85 ms |

These are three synthetic upright, high-contrast lines, not a general accuracy
benchmark. First-use model installation and image decode are outside recognition
time. Real photos, handwriting, skew, mixed-script layouts and degraded images
are unmeasured by this smoke corpus. Workflow/lifecycle verification does not establish real-world corpus accuracy. No broad accuracy guarantee is made.

Sources:
- https://github.com/adaptech-cz/Tesseract4Android/tree/4.9.0
- https://github.com/tesseract-ocr/tessdata_fast/tree/4.1.0

Debug builds, tools unit tests and app lint passed. Combined targeted OCR/PDF/
barcode/production Private Mode instrumentation passed 4/4 in 3.315 s. PDF parser
is an exported=false isolated service with no network permission; it receives
only a read-only FD. Main Application injection/plugins are skipped for isolated
processes via Hilt CustomInject. Full combined regression, including this Application change and all vision workflows, passed 55/55 in 192.748 s. All-module unit/lint and release Kotlin checks passed. Imported JPEGs now apply all eight EXIF orientations before OCR/redaction; their pixel mappings and decode bounds passed device tests.

The barcode portion is now implemented with ZXing core 3.5.3, a pure Java
in-memory image decoder (https://github.com/zxing/zxing). `read_barcode` is bound
through Hilt into ToolRegistry and CapabilityRegistry. It accepts an explicit
content URI from local MediaStore/SAF authorities or Friday FileProvider;
network URLs, file paths and cloud document providers are rejected before reads.
The reader caps encoded images at 16 MiB, downsamples to at most 2048 pixels per
edge, and reads one code per image with rotation and inverted-image retries.
Payloads above 4096 characters fail closed. It returns labeled untrusted data;
it never opens a URL, runs an encoded action, speaks the raw payload, or writes
image/payload records. Image buffers are released after decoding.

Verification: four new decoder unit tests (QR with instruction-like payload,
rotated/inverted Code 128, blank image, dimension/array limits), tools unit suite
and lint, debug app/test APK builds, and app lint passed. OnePlus 12 targeted
instrumentation passed 2/2 in 1.062 s: production Hilt barcode decode through
FileProvider while Private Mode is enabled, malformed/remote-source rejection,
and the existing Private Mode network/persistence boundary test. Full combined
instrumentation was not repeated for this isolated addition.

Image-attachment and camera UI are still P6-6/P6-3 work. Current barcode access
is the registered tool API; this does not advertise a camera scanning screen.

PDF text extraction is independent of OCR: Android API 35 adds
PdfRenderer.Page.getTextContents(), compatible with the project's minSdk 35.
Use a worker thread and an isolated process for untrusted PDFs, with bounded
page/output budgets and page citations. Scanned documents without embedded text
must explicitly report that OCR is required.

Source:
- https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page
- https://developer.android.com/reference/android/graphics/pdf/PdfRenderer
