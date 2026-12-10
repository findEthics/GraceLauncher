# Spec Delta: Ask Grace Attachment Preparation

Status: approved (2026-12-10)

## Objective

Prepare supported attachment content locally and truthfully report what content/pages were available to the answer flow.

## Current Behavior

The shipped Ask Grace path accepts text, not images or documents. No scanned-PDF OCR/vision or attachment-image runtime result is established. See the [capability map](2026-12-10-ask-grace-attachments.md) for the shipped-path references and shared boundaries.

## New Behavior

- Prepare images, `.txt`, `.md`, and `.docx` locally on the app’s existing supported Android versions. Preserve the existing `minSdk`; do not gate these formats on PDF support.
- Support PDFs only on Android 15+ (API 35+). Handle selectable-text PDFs locally; scanned and mixed pages require a bounded local OCR or model-vision path selected only after evidence.
- Require a user-selected page range for long PDFs. Report the actual used and failed page numbers from the app, along with the selected range and total page count when available. Do not silently omit failed/unsupported content or claim full coverage when a page failed.
- Images are prepared only as context for the user’s typed question. Staging alone must not infer, caption, translate, or summarize them.
- Reject or visibly disclose content that cannot be faithfully prepared. Never silently truncate text or misrepresent unsupported DOCX content as fully extracted.

## Success Criteria

- Format and Android-version behavior matches the contract above, with the current `minSdk` unchanged and non-PDF formats still available on that range.
- Fixture tests demonstrate local preparation and truthful coverage for TXT/Markdown, DOCX, selectable/scanned/mixed PDFs, and supported/mislabeled images.
- Long-PDF range selection and app-reported used/failed pages are deterministic. Unprocessed or failed pages are never described as covered; policy for answering after a page failure is resolved before implementation.
- Limits are evidence-based and tested at and beyond their chosen boundaries; overflow fails visibly rather than truncating or silently dropping content.
- No preparation step requires remote processing, an automatic model download, or network fallback.

## Boundaries

- Always: keep reads, parsing, OCR/vision preparation, and coverage accounting local; retain Android 15+ as the PDF-only platform gate; report unsupported or failed content.
- Ask first: add a parser/OCR/runtime dependency, expand supported formats, change model catalog, or change the app `minSdk`.
- Never: remote OCR/processing, silent page omission/truncation, or a compatibility claim based only on API symbols/model cards.

## Project Touchpoints and Verification

- Relevant existing paths: `app/build.gradle.kts`, `app/src/main/java/com/galaxyrio/gracelauncher/assistant/ModelFiles.kt`, and the assistant package. Add focused fixtures/tests under `app/src/test/java/com/galaxyrio/gracelauncher/assistant/`; authorized runtime checks belong under the existing assistant instrumentation-test path.
- After spec approval, test format detection, text/DOCX boundaries, PDF range/coverage, and failure behavior before implementing preparation. Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebugAndroidTest`. Device/runtime checks require separate target approval and were not run for this spec.

## Open Questions

- Choose and validate local OCR/vision for scans; supported image formats and preprocessing; DOCX structures/embedded content; encrypted-PDF behavior; “long PDF” threshold and range UI; failed-page continuation policy; and byte, expansion, page, image, context, storage, and time limits.
- Per-model vision compatibility and performance are unproven. Approved-context evidence says LiteRT-LM 0.18.0 SDK signatures were checked, but runtime image inference has not been verified. Lumen’s embedding model produces no inference result; no Lumen integration is allowed.
