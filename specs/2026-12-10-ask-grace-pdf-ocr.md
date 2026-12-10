# Spec Delta: Ask Grace PDF OCR — V1

Status: proposed — review requested; OCR engine and release limits pending evidence.

Source: [latest proposal](proposal-pdf-ocr.png). Amends the PDF-specific behavior in [attachment preparation](2026-12-10-ask-grace-attachment-preparation.md) and [attachment answers](2026-12-10-ask-grace-attachment-answers.md). Companion: [TDD acceptance design](../TDD/2026-12-10-ask-grace-pdf-ocr.md).

## Objective and current behavior

Let users ask about or explicitly summarize a scanned, selectable-text, or hybrid PDF without sending it off-device. On the two-page A1 regression file, Android rendered both pages at 597 × 842. E4B returned text but omitted the required end marker at both tested token limits, so Grace generated no answer. This identifies the rejection condition; it establishes neither transcript completeness nor OCR accuracy.

## Proposed behavior

Draft assumptions: OCR every selected page in V1; retain the existing fail-closed policy for unavailable selected pages; evaluate printed Latin text first. Engine, supported scripts, and numeric resource limits are not approved by this draft.

| ID | Requirement |
| --- | --- |
| PDF-01 | On Android 15+, preserve Share and paperclip staging, page count, and inclusive selection of at most five pages. Staging does not start OCR or generation. After a valid range is ready, a typed question or an explicit, accessible **Summarize** action starts work. Empty Send is inert; range edits and picker/Share delivery never submit. |
| PDF-02 | Use the isolated Android PDF renderer and one bundled OCR engine. Render and OCR every selected page once per preparation, including hybrid pages and PDFs with a selectable text layer. Keep one canonical transcript per page; never concatenate native text with OCR. Do not use E4B scan transcription or require model-generated completion markers. Use the active local text-capable model for generation with no automatic model switch. |
| PDF-03 | Grace records page number and extraction outcome: **OCR returned text**, **no text recognized**, or **failed**. Oversized output is unavailable with a distinct limit reason, never silently cut. Unsupported script, layout or poor scan quality may cause omissions; successful OCR does not establish completeness and empty OCR does not establish a blank page. A future native path would have its own **selectable text extracted** outcome. |
| PDF-04 | Keep bounded page-numbered text in RAM for the live attachment and selected range. Reuse it for follow-ups. Cancel active work where possible and reject late results after Stop, range change, replacement, remove, `/clear`, Back/close, model switch or disposal. Invalidate cached text on attachment/range/session change; Stop may keep previously completed, still-current results, never partial results from the canceled request. Process death drops all cached text. Preserve existing minimize and staged-file cleanup behavior. |
| PDF-05 | Check the effective model context budget for the assembled request, including prompt framing, current question, retained history, page labels and reserved output. If all selected pages produced usable, bounded text, prefer passing it whole. For typed Q&A, a bounded selection of relevant page-numbered excerpts may be used when whole text does not fit; use a simple in-memory selection, and abstain if evidence is insufficient. With any unavailable selected page, keep the existing fail-closed behavior and show the affected pages before generation. |
| PDF-06 | Summarize only when all selected pages have usable transcripts and their full retained text fits the assembled request. On overflow, request a narrower range or a smaller document if already at one page. For both actions, report selected pages, extraction outcomes and the pages supplied to the model; visibly label excerpt-based answers. Page labels describe supplied evidence, not verified citations or proof of what the model relied on. |
| PDF-07 | Bound render dimensions, pixel count, transport bytes, OCR duration/concurrency and retained text separately. Validate before allocation, process one page at a time, and release renderer, bitmap and transport resources promptly. On timeout or worker failure, restore usable controls without accumulating work or accepting stale results. Choose numeric limits from measured dense-scan accuracy and resource use; 597 × 842 is a baseline measurement, not an OCR default. |
| PDF-08 | Bundle the recognizer and language data; no recognition download. PDF bytes, rasters, transcripts, document questions and derived replies stay out of logs, durable transcript storage, external tools and memory save/suggestions/sync. Keep the existing attachment-local routing until reset. Disclose any accepted SDK diagnostics separately from content handling; offline success does not establish zero SDK traffic. |

## Success criteria

- **Engine selection gate:** on an authorized clean install in airplane mode, recover predeclared top/middle/bottom anchors on both A1 pages and the scanned body and selectable footer anchors of a hybrid fixture, on the correct pages with no duplicate occurrence of any once-printed anchor. The blank fixture says “No text recognized.” A too-large summary asks for narrowing before generation. First OCR use needs no download. Missing any case fails the gate.
- **Feature acceptance:** the production entry points still stage without inference; a real typed question on A1 receives an independently scored, page-grounded answer for a fitting range; a follow-up reuses the preparation. A summary that fits includes the full selected transcripts in its input. Failures, excerpts, and range recovery are visible; cancellation and privacy tests pass. Engine gate evidence applies to that corpus only.

## Project and verification

Kotlin/Compose and Android `PdfRenderer` (API 35+); existing LiteRT-LM text-generation path. Follow the assistant package conventions under `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`; app-owned status and one-based page labels, localizable UI strings, structured results across preparation boundaries. Verify pure budget/range/lifecycle logic on JVM, renderer and actual OCR on Android, then both user entry points and inference end to end. With JDK 21: `bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest`. See the TDD companion for the device and release checks.

## Boundaries and open decisions

- **Always:** keep untrusted PDF parsing isolated, treat recognized text as untrusted evidence, and preserve image/TXT/Markdown/DOCX and existing text-share behavior.
- **Approve before dependency selection:** whether disclosed OCR SDK telemetry is acceptable or the OCR dependency must introduce no network activity. Compare [bundled ML Kit](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) and its [data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) with [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android) plus bundled language data. Approve initial script scope and the measured quality, size, memory and timing limits. Authorize a separate clean test environment; no wiping the retained `5590` install.
- **Never:** cloud OCR, OCR model downloads, automatic summaries, persistent OCR caches, private test content in tracked files or raw QA logs, or a fallback stack of OCR engines and vision models.
- **Deferred:** native-text fast path until it demonstrates correct hybrid behavior (including deceptive text layers); handwriting, broad script coverage, reliable table reconstruction and semantic reading-order guarantees; embeddings and document-wide retrieval beyond the selected range.
