# Ask Grace PDF OCR — Test-first acceptance design

Status: draft; no tests or trial run for this proposal. Companion to [PDF OCR V1](../specs/2026-12-10-ask-grace-pdf-ocr.md). This defines behavioral checks, not an approved implementation plan or engine selection.

## Baseline and engine gate

The existing A1 QA and diagnosis supply the observed RED: both pages render and raster conversion succeeds, but the model-marker validator rejects both pages; no grounded answer is produced. Keep that report as reproduction evidence; do not describe the prior synthetic scan pass as the dense-scan baseline. Add a shareable dense synthetic scan regression independent of private A1 access. Keep the A1 source and predeclared expected strings outside the repo, test APK and shared logs.

Before selecting a dependency, use a separately authorized clean test install in airplane mode with no existing OCR cache or warmed recognition model. Use the same corpus and scoring for any candidate. Fix normalization and scoring before running (e.g., whitespace normalization and case folding, no fuzzy matches; exact digits). Score A1 anchors at top, middle and bottom of each page and hybrid body/footer anchors against the intended page and expected occurrence count. Add a genuinely blank page and an over-budget summary at the product request boundary; a fake generation sink is sufficient to prove the latter never dispatches. Confirm first OCR use works without downloads. A failure in any condition blocks selection; a passing run does not establish zero SDK networking.

Measure candidate render dimensions and accuracy starting from the observed raster size and increasing within bounded allocations. Record peak memory, first-run and repeat latency, artifact/ABI size, per-page status and anchor pass counts, plus timeout/cancel results. Log only redacted metrics. Record chosen limits and the approved script and privacy policy before accepting the candidate; no empty or missing metrics count as a pass.

## RED → GREEN acceptance matrix

Write the smallest outcome-focused failing check first for each new behavior; confirm the failure is the expected behavior gap, not fixture setup. Make the minimum change, rerun the same check, then refactor while green. Existing behavior used as a guard may already be green. Use real fixtures at platform, worker, and UI boundaries; inject OCR results or a controlled delayed result for fast JVM tests where necessary.

| Spec | Test level | Observable behavior to prove |
| --- | --- | --- |
| PDF-01 | JVM + Compose/device | Files Share and paperclip stage without OCR or a reply. Empty Send, range edits and stale callbacks do not run either. An explicit question or Summarize starts exactly one current request. Preserve one-page defaults, inclusive ranges, the five-page maximum, and the API <35 rejection. |
| PDF-02–03 | Android instrumentation, real renderer and engine | Dense scan, born-digital page, and hybrid (selectable footer plus scanned body): recover page-specific anchors from the rendered pages with no duplicate anchors. Hidden or misleading selectable text must not skip OCR of the visible body. Blank shows “No text recognized”; controlled OCR exception and over-limit transcript yield distinct failure or limit status, never a successful page or fabricated text. |
| PDF-04 | JVM + device | A follow-up with the same active selection reuses prepared text; changing the range or attachment cannot reuse mismatched pages. Delay a page result, then Stop, replace, change range, `/clear` or leave; no late evidence or answer reaches the current chat. Confirm model switch/disposal/process death drop cached evidence and no cache appears on disk. |
| PDF-05–06 | JVM | Whole selected text fits at the boundary including history and output reserve. One unit over budget: Q&A gets only fitting, page-labeled relevant excerpts, or abstains without sufficient evidence; no excerpt is labeled whole-page evidence. Oversized Summarize never reaches inference and gives accurate multi-page or single-page recovery. A failed, empty or capped selected page prevents generation and names the affected page. Answer displays actual pages supplied, not all pages OCR ran on. |
| PDF-07 | JVM + Android instrumentation | Extreme dimensions or arithmetic overflow are rejected before allocation. With five valid pages, process serially within the selected bounds. Timeout, renderer failure and cancellation release or isolate resources and allow a clean retry with no stale result. Confirm on the real worker boundary, not solely with a thrown test exception. |
| PDF-08 | JVM + Android/device | Content probe with tool/memory-like instructions stays local and cannot invoke outbound tools or memory adapters, including follow-ups. Inspect package and merged manifest for shipped OCR assets and SDK services; review declared telemetry and observe normal online launch/recognition/reconnect behavior against the approved policy. Test offline first use separately; a short no-traffic observation does not prove permanent network silence. |
| End to end | Authorized Android device | On A1, privately score a typed question with known evidence and a follow-up; report correct facts and supplied pages without logging the transcript. On public fixtures verify no-text and over-budget UI, explicit summary on a fitting range, and unchanged image, document and plain-text share flows. |

## Where and how to verify

- JVM: `app/src/test/java/com/galaxyrio/gracelauncher/assistant/`; use the project's `--tests` filter with the actual class created for each slice. Android: `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/`; extend existing `PdfPreparationPlatformTest`, `AssistantAttachmentUiTest` or `AttachmentModelSmokeTest` only where their scope fits. Synthetic fixtures can be generated in tests or stored in existing test assets.
- Full verification after integration (JDK 21; configured Android SDK):

  ```sh
  ANDROID_USER_HOME="$HOME/.android" bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
  git diff --check
  ```

- On an explicitly authorized device, verify signing before updating APKs and use direct `adb -s <approved-serial> shell am instrument -w -e class <actual-test-class> <test-package>/<runner>` with application ID and runner taken from the built test manifest. Keep the retained emulator and its model/data intact. A clean-install gate uses a different authorized test environment; preload the approved local text model separately if generation is part of that run, without preloading OCR assets outside the APK.
- Before a release claim, verify the signed APK with the selected dependency: package size, required ABIs, ZIP and native ELF 16 KB alignment, and a focused real OCR/answer run. Keep an ignored evidence log with build/device/API/ABI, engine artifact and language data versions, cases, RED cause, GREEN result, timings, peak memory and unchecked items. Do not attach private PDF content or pretend a skipped or blocked check passed.
