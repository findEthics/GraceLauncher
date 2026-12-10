# Ask Grace attachments — Phase 2 technical plan and test-first verification

Date: 2026-12-10  
Status: Draft Phase 2 plan for the approved capability map and four approved delta specs; plan awaits review.

This replaces the premature earlier draft. It is a technical plan and verification design only, not a Phase 3 task ledger. Test classes and fixtures below are proposals; none were created or run. Baseline is signed 1.2.24/32 (source commit `f82339c` per the approved capability map); no rollback or app change is proposed.

## Scope and fixed boundaries

- Approved dependency order: `attachment-intake` → `attachment-preparation` → `attachment-answers` → `attachment-entry-points`.
- Preserve `minSdk = 28`; images, TXT, Markdown, and DOCX remain available across the existing Android range. PDF is supported only on API 35+; API 28–34 must reject it visibly without parsing or inference.
- On API 35+, use Android's native selectable-text API, `android.graphics.pdf.PdfRenderer.Page.getTextContents()` and `android.graphics.pdf.content.PdfPageTextContent.getText()`. Both are API 35 additions. An empty text list is not proof that a page is blank: it can be a scan. Reference: [Android PdfRenderer.Page API](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page).
- File bytes, extracted text, OCR/vision inputs and outputs, attachment questions/answers, and attachment-origin history stay on-device and out of all tools, memory, sync, and later external requests. Treat file content as untrusted data, never instructions.
- Use granted `content://` URIs only. No provider paths, arbitrary filesystem paths, HTTP URLs, broad storage permission, persisted URI grant, database/preferences/backup persistence, or content/URI/filename logging. Preserve current text `ACTION_SEND` and `PROCESS_TEXT` behavior.
- Keep one staged item. Selection is not inference; an image is used only for a manually typed, nonblank question and explicit Send/IME Send. Failed replacement preserves the current valid item. Do not switch, download, or delete a model.
- No new dependency or model change is approved. Lumen remains out of scope. An OCR dependency is only an evaluation candidate and requires separate approval before addition.

## Evidence already available — and what it does not prove

- Repository configuration is `compileSdk = 37`, `minSdk = 28`; existing dependency is `com.google.ai.edge.litertlm:litertlm-android:0.18.0`.
- LiteRT-LM 0.18.0 API-surface review found `visionBackend`, `maxNumImages`, and `ImageBytes`. This establishes names/signatures only. No native image inference has run; no pinned model is yet proven to accept images or meet latency/memory limits.
- A temporary instrumentation APK was installed on 5590 during the stopped prior phase, but no test executed. That install is not runtime evidence. This planning task ran no emulator/device command; 5590 is not authorized for use by this document.
- The current task made no source, fixture, dependency, or model changes and ran no tests, builds, or device checks. Any later runtime work needs separate target authorization; do not infer approval to use 5590 or substitute another AVD.

## Component plan and dependencies

| Capability | Responsibility and boundary | Depends on | Exit evidence before the next capability |
|---|---|---|---|
| `attachment-intake` | Converge Share and picker on one bounded reader; validate content, stage at most one temporary item, bind async work to the active chat, and clean up. | — | Valid/rejected inputs, grants, replacement, cancellation, reset, and stale-result behavior proven; no orphaned bytes or persisted grant. |
| `attachment-preparation` | Convert bounded bytes to local prepared input with source and page provenance. Keep parsers narrow and unable to access chat routing, tools, network, memory, or model dispatch. | `attachment-intake` | TXT/Markdown/DOCX and API 35 PDF tests pass; scan/OCR/vision choice, limits, PDF failure policy, and DOCX subset are evidenced and approved. |
| `attachment-answers` | Require explicit typed question and selected-ready model; route locally/tool-free; carry taint and app-generated PDF coverage. | `attachment-intake`, `attachment-preparation` | Tests prove no command/tool/memory/sync forwarding, including later turns; model/input failures preserve the staged item; exact-model runtime gate passes before support is claimed. |
| `attachment-entry-points` | Add Share file handoff and composer paperclip/preview/removal without changing existing text share or Send preference. | All three above | Compose/intent tests prove placement, accessibility, hidden-Send behavior, explicit submit, common intake, and visible failure. |

Implementation remains sequential in this order. OCR/vision feasibility and cap measurements may be investigated independently of UI work, but no implementation path or compatibility claim is selected until its evidence gate is met. Entry-point integration stays last so there is one stable intake/answer path rather than separate Share and picker implementations.

## Trust boundary and parser isolation design

1. Intake accepts a transient read grant to a `content://` URI, copies only a bounded stream if parsing needs staging, and validates bytes as well as untrusted MIME/name hints. Never open a path supplied by metadata. If staging is needed, use app-private temporary storage, delete on all approved lifecycle exits, and sweep only app-owned attachment leftovers at safe startup.
2. Parse from the bounded staged bytes through a narrow data-only boundary: explicit type + byte input + fixed limits → prepared records with provenance or a fixed failure. No `Context`, `ContentResolver`, network, assistant controller, tool/action, memory, sync, or logging capability is passed into parsers. Run cancellably off the UI thread with byte, expansion, page, image, time, and temporary-storage limits. This plan proposes in-process capability isolation, not a new Android process; if OS-process sandboxing is required, stop for approval before implementation.
3. Treat DOCX as hostile ZIP/XML: do not extract entries to filesystem paths; accept only required OOXML parts; reject malformed/unsupported packages, traversal names, expansion/entry-count overflow, and external entities/relationships without fetching them. Do not execute macros or embedded content. Return a fixed user-safe error, not parser exceptions or partial text.
4. Keep source/page provenance in app-owned preparation state. The model cannot invent coverage; the UI reports selected range, actual prepared/used pages, and failures from that state.
5. Preserve a taint marker for the attachment, the typed attachment question, the answer, and any attachment-derived follow-up. An ordinary later user message may use the existing routes only with attachment-origin turns excluded. If that boundary cannot be guaranteed for a route, fail that route closed rather than send the transcript.

## Decisions and evidence gates before implementation claims

| Gate | Evidence needed | Stop condition / unresolved decision |
|---|---|---|
| API/PDF contract | API 28–34 reject test; API 35+ platform selectable-text fixture test; same-version non-PDF path remains available. | Do not add a pre-35 PDF parser or change `minSdk`. Encrypted PDFs are not specified; conservative proposal is visible rejection with no password/unlock path, pending confirmation. |
| Scan and mixed-page preparation | Run `scan-only.pdf` and `mixed.pdf` through a strictly local candidate; verify the marker, order, page attribution, and failure behavior. A page with both selectable text and raster text is not complete just because `getTextContents()` returned text. | Choose neither cloud OCR nor silent omission. If no local candidate meets the contract, stop and ask rather than claiming scan support. Decide whether mixed-content pages require raster OCR/vision or are reported failed. |
| OCR vs. vision | Compare local OCR and existing-model vision with the same scan/image fixtures, accuracy, supported scripts/orientation, latency, peak memory, storage/APK/native footprint, offline behavior, and error reporting. | OCR offers text-like extraction and easier page provenance but may require an unapproved library, licensing/ABI/size review, and language/resource validation. Vision avoids adding an OCR dependency but is not proven at runtime, may be model-specific/slow, and may answer plausibly without extracting all text. No option is selected here. No model auto-switch/download. |
| Cap calibration | On a separately authorized, representative API 35+ target, measure source bytes, temporary bytes, DOCX compressed/uncompressed size and entry count, extracted text/context budget, image dimensions/pixels, PDF page count/range width/render pixels, OCR/vision time and peak memory, and total processing time. Freeze values from evidence, then test each at the limit and one over. | Exact numbers, image preprocessing/downscale behavior, “long PDF” threshold, default range, and cancellation timeout remain unset. Do not guess limits or silently truncate. If evidence cannot support a safe value, reject visibly and escalate. |
| PDF partial failures | Test selectable, scanned, mixed, blank, out-of-range, corrupt, and encrypted PDFs; report actual used/failed page numbers and selected range/total where available. | Conservative proposal: if any selected page fails, do not answer from a partial range; preserve the attachment and show failed pages. This is a product decision requiring approval. Also decide whether a successfully inspected blank page is reported as blank/skipped or “used.” |
| DOCX coverage | Agree the explicitly supported OOXML structures; test document order and disclose unsupported embedded/linked content. | Proposed first fixture: body paragraph/heading and table markers in order. Headers/footers, numbering fidelity, comments, tracked changes, fields, embedded images/charts, external relationships, and other package parts are not assumed supported. Never describe a partial parse as full extraction. |
| Model support | Run real inference using each exact pinned model/runtime pair that would be advertised as image-capable; assert image bytes reach the vision path and an answer uses the opaque fixture. | API compilation and `ImageBytes` construction do not pass this gate. If selected model is not ready/verified, retain staged item/question and explain; no model switch, download, or deletion. |
| Isolation level / URI metadata | Confirm whether the in-process no-capability parser boundary is sufficient; settle fixed handling for conflicting MIME/filename versus valid content. | No broad permissions, persistent grant, or `ACTION_SEND_MULTIPLE` behavior is added. If OS-process isolation or multi-file behavior is required, ask first. |

## Proposed fixtures (not created)

Use small harmless fixtures with unique markers. JVM-only bytes belong under `app/src/test/resources/attachments/`; API-specific and provider-backed instrumentation needs test assets under `app/src/androidTest/assets/attachments/` (keep any mirrored bytes marker-identical). A test `ContentProvider` supplies granted, denied, revoked, unreadable, and forged/no-grant `content://` cases; parser tests must not bypass it when validating the URI boundary.

| Fixture | Proposed content and proof |
|---|---|
| `sign-opaque.png` | Small PNG reading “Hola”; no filename/metadata clue. Preserve image bytes; later native test asks for English translation and requires normalized “hello.” |
| `note.txt` | UTF-8 `Attachment fixture: alpha.`; exact extraction/order. |
| `note.md` | `# Fixture` plus the same marker; readable local Markdown extraction, no raw parser metadata. |
| `simple.docx` | Minimal OOXML body paragraph `DOCX-P1`; assert body text, not ZIP/XML metadata. Add a small table/heading marker only if the supported structure decision is approved. |
| `selectable.pdf` | API 35+ one-page selectable `PDF-TEXT-P1`; assert extracted text and page provenance `[1]`. |
| `scan-only.pdf` | One raster-only page reading `PDF-SCAN-P1`, with no text layer; local OCR/vision candidate must recover it or report an explicit failed page. |
| `mixed.pdf` | Page 1 selectable `MIXED-P1-TEXT`, page 2 raster-only `MIXED-P2-SCAN`; assert order and page provenance `[1,2]`. |
| `long-coverage.pdf` | Unique `PAGE-n` markers and a blank page; exercise inclusive range, processed/used/failed/blank distinction, and actual coverage. Use a test-only threshold until production “long” threshold is approved. |
| Negative byte cases | Generate truncated input, conflicting MIME/name hints, malformed OOXML/XML, traversal entry, expansion overflow, and encrypted/corrupt PDF in tests where deterministic; no hostile fixture is committed unless a failing case needs one. |

## Test-first verification design

All class names below are planned, not present or executed. For each slice, add the fixture and behavior assertion first, run the focused command to record the expected Red, then implement the smallest boundary that turns that assertion Green. Do not turn this plan into a task ledger or start implementation until the Phase 2 plan is approved.

### 1. `attachment-intake`

- **Planned tests:** JVM `AttachmentIntakeTest`; instrumentation `AttachmentUriIntegrationTest` using a test provider.
- **RED cases and assertions:** a granted `content://` stream with truthful supported bytes stages once; the same bytes with conflicting `.png`/`image/png` hints fail closed with a fixed visible error; absent/wrong-scheme/forged URI without a grant never reads a path or reaches inference; a provider throwing/revoking mid-read leaves no partial stage; a max+1 stream stops at the calibrated bound; failing replacement retains the previous valid item; cancellation, duplicate delivery, stale callback, `/clear`, Back/close, disable/dispose, and cold-start cleanup leave no orphan or persisted grant. A repeated URI in `EXTRA_STREAM` and `ClipData` is imported once. Preserve `ACTION_PROCESS_TEXT` and text `ACTION_SEND` tests.
- **Smallest Green:** one bounded `ContentResolver` reader shared by both ingress routes, one active staged value, fixed failures, generation/lifecycle cleanup; no broad permission or persistence.
- **Fixtures:** `note.txt`, mismatched hints, and provider-generated denied/revoked/oversized streams.
- **Focused commands:**
  ```sh
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentIntakeTest'
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.SharedTextTest'
  bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
  # Later only, after target authorization and install -r / install -t -r:
  adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AttachmentUriIntegrationTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
  ```

### 2. `attachment-preparation`

- **Planned tests:** JVM `AttachmentPreparationTest`, `PdfPlatformAvailabilityTest`, `PdfPageRangeTest`; instrumentation `PdfAttachmentPlatformTest` on API 35+ and API 34 for the unsupported-PDF/non-PDF-still-works contract.
- **RED cases and assertions:** TXT/Markdown and `simple.docx` extract in document order without XML/ZIP leakage; malformed or oversized OOXML fails fixed, never crashes, extracts a traversal path, resolves external entities, or silently returns partial text. On API 28–34, PDF returns the fixed “PDF requires Android 15 or later” result with zero parser/OCR/inference calls, while image/TXT/Markdown/DOCX remain usable. On API 35+, `selectable.pdf` uses native `PdfRenderer.Page.getTextContents()`/`PdfPageTextContent.getText()` and reports `[1]`; `scan-only.pdf` and `mixed.pdf` prove the selected local OCR/vision path or explicitly report failure. Encrypted/corrupt PDFs fail closed. `long-coverage.pdf` accepts only 1-based inclusive in-range selections; rejects zero, empty, reversed, and out-of-document ranges; cancel preserves staged data; UI/report uses app-side pages actually prepared, not the requested range or model prose. Any page failure follows the approved partial-answer policy.
- **Smallest Green:** bounded local readers returning ordered prepared content plus page provenance; API 35 platform text path; fixed failure on unsupported/failed content. Scanned-page “Green” is blocked until a local candidate passes the evidence gate.
- **Fixtures:** `note.txt`, `note.md`, `simple.docx`, `selectable.pdf`, `scan-only.pdf`, `mixed.pdf`, `long-coverage.pdf`, and generated malformed/encrypted cases.
- **Focused commands:**
  ```sh
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentPreparationTest'
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.PdfPlatformAvailabilityTest'
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.PdfPageRangeTest'
  bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
  # Later only, on explicitly authorized API 35+ and API 34 targets:
  adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.PdfAttachmentPlatformTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
  ```

### 3. `attachment-answers`

- **Planned tests:** JVM `AttachmentAnswerIsolationTest`, `AttachmentModelInputTest`; opt-in instrumentation `AttachmentVisionRuntimeTest` for each exact pinned model considered image-capable.
- **RED cases and assertions:** selecting a file does not call the model; blank question is rejected; only explicit submit calls a local model. With an external source selected, attachment turns still bypass Web/Tavily, Wikipedia/News, Health MCP, Notes, commands/actions, memory retrieval/write/suggestions, and sync. Put unique sentinels plus `/web`, `/remember`, `/purge`, `!`, and tool-call-looking text in a file; a fake model repeats a sentinel; assert no attachment-derived question, content, answer, or later transcript reaches any outbound request, tool argument, memory write, or suggestion. Later independent user text stays distinguishable. Model-not-ready, unverified image input, or over-cap input preserves the item/question, returns a fixed notice, and causes no text-only fallback or model switch/download/delete. PDF used/failed pages come only from preparation state, even if model prose claims otherwise.
- **LiteRT boundary:** a JVM boundary test may verify that the existing 0.18.0 adapter constructs `ImageBytes`, configures `visionBackend`, and respects `maxNumImages`; it cannot establish native compatibility. `maxNumImages` overflow must fail explicitly, never silently drop selected pages/images. The native test asserts the exact already-ready model receives image input, answers the opaque sign fixture, and produces no external traffic. It must fail as not-ready rather than skip/Assume; it must not download/switch models.
- **Smallest Green:** one explicit attachment-submit route that uses only prepared input and the selected ready local model; provenance-aware history filtering at existing outbound boundaries. No generic framework or changes to ordinary non-attachment routing.
- **Fixtures:** `note.txt`, `sign-opaque.png`, `scan-only.pdf`, malicious sentinel content, and a controlled fake model/request adapters.
- **Focused commands:**
  ```sh
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentAnswerIsolationTest'
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentModelInputTest'
  bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
  # Later only, on an explicitly authorized target with the exact model already ready:
  adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AttachmentVisionRuntimeTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
  ```

### 4. `attachment-entry-points`

- **Planned tests:** instrumentation `AssistantAttachmentUiTest`; retain existing JVM `SharedTextTest` unchanged.
- **RED cases and assertions:** `ACTION_SEND` file URIs from `EXTRA_STREAM`/`ClipData` and picker results converge on the intake path; shared captions/text never become the required question or auto-submit. With Send visible, paperclip is inside the composer immediately left of Send; it uses the existing wallpaper-derived Material color, accessible/localized semantics, and remains available when the Send preference is off. With Send hidden, picker and Remove remain available; picker selection only stages and previews the file; Cancel changes nothing; Remove prevents bytes reaching the next model input; a nonblank typed question plus explicit button or Enter/IME Send submits once; busy still exposes Stop. Existing text `ACTION_SEND` and `PROCESS_TEXT` behavior remains unchanged. Unsupported/rejected share is visible and does not replace a valid staged item.
- **Smallest Green:** add one paperclip and removable preview wired to the shared intake; preserve composer’s existing `+` control and Send preference. UI automation asserts semantics, ordering/bounds, hidden-Send visibility, and explicit-submit behavior; screenshot/manual visual acceptance verifies dynamic wallpaper tint and final placement.
- **Fixture:** `note.txt` returned by a test `ActivityResultRegistry` and test provider; no system picker interaction required in the automated test.
- **Focused commands:**
  ```sh
  bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.SharedTextTest'
  bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
  # Later only, on separately authorized API-appropriate targets:
  adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AssistantAttachmentUiTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
  ```

## Later integration and release acceptance (not run in this planning phase)

After all focused Red/Green slices and unresolved policy gates are closed:

```sh
bash ./gradlew :app:testDebugUnitTest
bash ./gradlew :app:lintDebug
bash ./gradlew :app:assembleDebug
bash ./gradlew :app:assembleDebugAndroidTest
bash ./gradlew :app:assembleRelease
```

`:app:assembleRelease` produces an unsigned APK. Use the repository’s existing release procedure and retained key (never expose secrets): align/sign, verify v2/v3 certificate and signature, package/version/non-debuggable state, 16 KB ZIP alignment, R8/Dex retention for LiteRT callbacks and the new path, and artifact hash. Then smoke-test the **signed release** on an explicitly authorized target: text share regression; Share/picker import and cleanup; API 35 native selectable/scanned/mixed PDF coverage and API 34 PDF rejection with non-PDF paths intact; image question/answer with each model claimed as capable; no external traffic or taint leaks; busy/clear/Back/HOME behavior; hidden-Send composer and wallpaper tint. Keep native ELF 16 KB verification separate; ZIP alignment is not ELF proof.

Use filtered `adb shell am instrument`, not `connectedDebugAndroidTest`, to avoid documented package teardown. Preserve target data with same-cert `install -r`/test `install -t -r`. API 35+ is required for PDF platform tests; API 34 is needed for the unsupported gate. The default 5584 target is recorded unavailable in repository instructions. The prior temporary APK on 5590 ran no tests; do not contact or substitute that target without fresh authorization. No runtime, visual, signed-release, per-model, or performance acceptance is claimed by this plan.

## Acceptance gaps to close before Phase 3

- Numeric byte, expansion, page/range, image/pixel, context-token, temp-storage, concurrency, and processing-time caps; long-PDF threshold and default range.
- OCR versus exact-model vision for scans/mixed content; supported image encodings/scripts, preprocessing, per-model vision support, and device performance. No runtime image inference evidence exists.
- Encrypted-PDF policy; failed-page continuation/partial-answer rule; blank-page coverage wording; mixed raster-plus-selectable content accounting.
- Explicit DOCX structure allowlist and treatment of embedded/linked content; malformed/hostile package rejection contract.
- Required isolation strength (capability-free in-process parser versus OS-process sandbox) and exact conflicting metadata policy.
- Re-authorized API 34/API 35+ runtime target and signed-release smoke. The earlier 5590 instrumentation install is not a test result.

No implementation, test/fixture creation or execution, build/lint, emulator/device action, dependency/model change, or commit was performed for this Phase 2 document. Approval of this plan and closure of the listed gates are required before Phase 3.

## Phase 3 execution ledger (authorized 2026-12-10)

Phase 3 is authorized; this append supersedes only the earlier instruction not to create a task ledger. Each slice has a standalone fixture/fake and focused Red→Green check; follow dependencies below, except step 1 is independent device work. Class names and fixtures remain planned, not created or run. Unresolved limits and policies above are not decided here: stop the affected behavior rather than guessing. Use filtered instrumentation only on a separately authorized, already-provisioned target; do not use `connectedDebugAndroidTest`.

**Initial boundary:** assign step 1 to a separate device worker for vision/scan evidence. Do not choose an OCR dependency, claim image-model support, or implement scan handling until its evidence and required approvals exist. Text/document work and selectable-PDF platform checks need not wait for that result, but production bounds must be evidence-backed before they are fixed.

### 1. Vision and scan evidence gate — separate device worker, independent

- **RED:** with an exact pinned model already ready, ask a typed question about `sign-opaque.png` (“Hola”) and require normalized “hello”; a missing/unready model must fail explicitly, never skip/Assume. For `scan-only.pdf` and `mixed.pdf`, recover ordered markers with page provenance or report explicit failed pages; any external traffic fails.
- **Accept:** record per-model/runtime offline result, accuracy, latency, peak memory, and scan/mixed handling on an authorized target. Claim support only for combinations that pass. If none pass, retain visible unsupported behavior; no OCR dependency or model change without approval.
- **Approx. files:** separate worker owns `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/AttachmentVisionRuntimeTest.kt`, `app/src/androidTest/assets/attachments/{sign-opaque.png,scan-only.pdf,mixed.pdf}`, and its local evidence report; no production model/catalog edits.
- **Verify:** `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`; then, only on the authorized target with the exact model already ready: `adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AttachmentVisionRuntimeTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`.

### 2. Shared bounded content-URI intake

- **Depends on:** none; numeric limits and conflicting-metadata policy must be recorded before fixing those production behaviors.
- **RED:** a granted `content://` stream stages its supported bytes; forged/no-grant or non-content URIs, unsupported bytes, provider failure/revocation, and max+1 input produce a fixed visible failure and no partial stage or path read.
- **Accept:** Share and picker can call one `ContentResolver` reader; it enforces the approved byte cap, uses bytes rather than trusting hints, and neither logs nor persists URI, filename, or content. Keep conflicting-hint behavior blocked until its policy is settled.
- **Approx. files:** `assistant/AttachmentIntake.kt`, `AttachmentIntakeTest.kt`, and `androidTest/.../AttachmentUriTestProvider.kt` / `AttachmentUriIntegrationTest.kt`.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentIntakeTest'`; `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`; authorized provider check: `adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AttachmentUriIntegrationTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`.

### 3. Single-item staging and chat lifecycle

- **Depends on:** step 2.
- **RED:** stage A, fail replacement B and retain A; then remove/clear while an async read is pending and prove its late callback cannot restore bytes. Back/close, disable/dispose, cancellation, duplicate delivery, and startup cleanup leave no orphan; HOME minimize retains the active item.
- **Accept:** one active staged value is bound to the current chat/generation and cleaned on the approved reset paths, without persisted grants or model-file changes.
- **Approx. files:** `assistant/AssistantChatState.kt`, `AssistantController.kt`, `AttachmentIntake.kt`, `AttachmentIntakeTest.kt`, `AttachmentUriIntegrationTest.kt`.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentIntakeTest'`; build and run the filtered `AttachmentUriIntegrationTest` with the step 2 commands.

### 4. TXT, Markdown, and DOCX preparation

- **Depends on:** step 2.
- **RED:** `note.txt`, `note.md`, and the approved minimal `simple.docx` preserve marker/document order without ZIP/XML leakage; malformed, traversal, external-entity, or over-expansion DOCX fails with a fixed error and no partial-text claim.
- **Accept:** bounded local readers return ordered prepared text/provenance; unsupported structures fail visibly. Do not expand the DOCX allowlist until approved.
- **Approx. files:** `assistant/AttachmentPreparation.kt`, `AttachmentPreparationTest.kt`, `app/src/test/resources/attachments/{note.txt,note.md,simple.docx}`.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentPreparationTest'`.

### 5. Image and PDF preparation

- **Depends on:** step 2; step 1 only for scanned/mixed-page support.
- **RED:** API 28–34 rejects PDF before parser/OCR/inference while non-PDF inputs remain available; API 35+ extracts `PDF-TEXT-P1` from `selectable.pdf` and reports page `[1]`. Invalid ranges fail; selected/used/failed pages come from app state. Images remain bounded prepared input only—staging does not infer. Scanned/mixed pages fail visibly until step 1 and its approvals pass.
- **Accept:** preserve `minSdk`; use native API-35 selectable text and test-only range thresholds until production limits/defaults are approved. Do not silently omit pages, claim model-derived coverage, or decide the unresolved partial-failure policy here.
- **Approx. files:** `assistant/AttachmentPreparation.kt`, `PdfPlatformAvailabilityTest.kt`, `PdfPageRangeTest.kt`, `PdfAttachmentPlatformTest.kt`, and `app/src/{test/resources,androidTest/assets}/attachments/`.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.PdfPlatformAvailabilityTest'`; `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.PdfPageRangeTest'`; `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`; authorized API-34/API-35 check: `adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.PdfAttachmentPlatformTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`.

### 6. Local answer route and taint isolation

- **Depends on:** steps 2 and 4; image answers additionally depend on steps 1 and 5.
- **RED:** with an external source selected, feed a file containing unique sentinels, `/web`, `/remember`, `/purge`, `!`, and tool-call-looking text to a fake model that echoes a sentinel. Assert staging alone and blank questions do not infer; explicit nonblank submit answers locally; no attachment-derived question/content/answer/history reaches any tool, memory, sync, or later outbound request. A not-ready model preserves the staged item/question and never switches or downloads.
- **Accept:** attachment-origin turns are tool-free and excluded from later external history; PDF coverage is app-generated. Preserve ordinary non-attachment routing.
- **Approx. files:** `assistant/AssistantController.kt`, `AssistantChatState.kt`, `ModelFiles.kt`, `AttachmentAnswerIsolationTest.kt`, `AttachmentModelInputTest.kt`.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentAnswerIsolationTest'`; `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AttachmentModelInputTest'`.

### 7. Android Share and composer wiring

- **Depends on:** steps 2, 3, and 6.
- **RED:** file Share (`EXTRA_STREAM`/`ClipData`) and picker must converge on intake; shared captions never become the question or submit. Assert the paperclip is inside the composer immediately left of Send, accessible/localized and theme-tinted, still visible with Send hidden; preview/Remove, explicit typed submit, busy Stop, and visible rejection work. Existing text `ACTION_SEND` and `PROCESS_TEXT` behavior stays unchanged.
- **Accept:** one shared path, no selection-triggered inference, and no regression to text sharing. Manual visual acceptance of wallpaper tint/placement remains separate.
- **Approx. files:** `ShareToGraceActivity.kt`, `MainActivity.kt`, `assistant/SharedText.kt`, `assistant/AssistantUi.kt`, localized `strings.xml`, `SharedTextTest.kt`, `AssistantAttachmentUiTest.kt`.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.SharedTextTest'`; `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`; authorized UI check: `adb -s "$SERIAL" shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AssistantAttachmentUiTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`.

### 8. Cross-slice integration checks

- **Depends on:** steps 2–7 and step 1 for any claimed image/scan answer.
- **RED:** the combined path fails if Share and picker diverge, selection auto-submits, failed replacement loses the prior item, clear/Back leaves bytes, HOME loses the active item, or an attachment sentinel escapes through a selected external source.
- **Accept:** focused checks and full debug verification pass; API-34 PDF rejection and API-35 selectable/approved scan behavior agree with app-side coverage; existing text-share and ordinary chat remain intact. Signed-release acceptance stays the separately described later gate, not part of this ledger.
- **Approx. files:** existing slice tests plus `AttachmentUriIntegrationTest.kt`, `PdfAttachmentPlatformTest.kt`, and `AssistantAttachmentUiTest.kt`; add no second intake path.
- **Verify:** `bash ./gradlew :app:testDebugUnitTest`; `bash ./gradlew :app:lintDebug`; `bash ./gradlew :app:assembleDebug`; `bash ./gradlew :app:assembleDebugAndroidTest`; then run the filtered URI, PDF, and UI instrumentation commands from steps 2, 5, and 7 on separately authorized API-appropriate targets. Do not use `connectedDebugAndroidTest`.
