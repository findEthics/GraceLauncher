# Capability Map: Ask Grace Attachments

Status: capability map and four linked capability delta specs approved (2026-12-10); Phase 2 plan pending approval.

Baseline decision: retain signed 1.2.24/32 application source `f82339c`; current HEAD differs only by release-record changes. No code rollback.

Objective: let a user ask a typed question about one attachment in the shipped Ask Grace flow, with all file processing and answering local to the phone.

| Module id | Responsibility | Depends on |
|---|---|---|
| [attachment-intake](2026-12-10-ask-grace-attachment-intake.md) | One bounded temporary intake/staging path shared by all file sources | — |
| [attachment-preparation](2026-12-10-ask-grace-attachment-preparation.md) | Local preparation of images, TXT, Markdown, DOCX, and Android 15+ PDFs, including scans and ranges | attachment-intake |
| [attachment-answers](2026-12-10-ask-grace-attachment-answers.md) | Typed-question local responses, PDF coverage, and isolation from tools/sync | attachment-intake, attachment-preparation |
| [attachment-entry-points](2026-12-10-ask-grace-attachment-entry-points.md) | Android Share and composer paperclip, visible preview/removal, typed question | attachment-intake, attachment-preparation, attachment-answers |

Build order: attachment-intake → attachment-preparation → attachment-answers → attachment-entry-points.

## Shared approved contract

- File selection only stages; it never triggers inference. Require a nonblank, manually typed question and explicit submit. An image is interpreted only to answer that question, not automatically captioned, translated, or summarized.
- Keep one bounded temporary attachment path and one staged item at a time. Unsupported or failed input must receive a visible explanation; never silently discard it. Do not automatically switch/delete downloaded models. If the selected model cannot handle an input, keep the staged item and explain the limitation.
- Support images, `.txt`, `.md`, and `.docx` on the existing Android-version range. Support PDF only on Android 15+ (API 35+); do not raise the app `minSdk` or gate non-PDF formats on the PDF API.
- Long PDFs require a user-selected page range. Report the pages actually used and failed from app-side processing state; never claim unprocessed pages were covered. The “long” threshold and behavior after page failures remain open.
- Hard boundary: read, prepare, and answer attachments locally. Do not send attachment bytes, derived text, attachment-origin questions/answers, or their chat history to external tools or sync, including later turns.
- Do not auto-download, switch, or delete models to enable an attachment. Lumen is evaluation-only: its embedding path produces vectors, not inference answers; no Lumen integration is in scope.
- Known evidence: LiteRT-LM 0.18.0 SDK signatures were checked; image-inference runtime behavior is not yet verified. Do not claim model compatibility or performance without per-model proof.

## Existing Ask Grace reference

- `app/src/main/java/com/galaxyrio/gracelauncher/ShareToGraceActivity.kt`, `assistant/SharedText.kt`, and `MainActivity.receiveShared()` currently hand text `ACTION_SEND` / `PROCESS_TEXT` into `AssistantController.receiveShared()`. Preserve that text behavior.
- `assistant/AssistantChatState.kt` keeps chat state in RAM: Back closes/clears, `/clear` clears while open, and HOME minimizes without clearing. Temporary attachment state must follow those lifecycle semantics.
- `assistant/AssistantUi.kt` owns the Compose composer; the `+` tools control is leading and Send/Stop is trailing. Send is optional. The requested paperclip must remain visible when Send is hidden.

## Project conventions and future verification

- Single `:app` module; Kotlin and Jetpack Compose. Follow existing Material theme/wallpaper colors, accessibility semantics, and localized strings in `app/src/main/res/values*/strings.xml`. Do not assume a new dependency, database migration, broad permission, or `minSdk` change.
- Main implementation surfaces: `ShareToGraceActivity.kt`, `MainActivity.kt`, `assistant/SharedText.kt`, `assistant/AssistantUi.kt`, `assistant/AssistantChatState.kt`, `assistant/AssistantController.kt`, and `assistant/ModelFiles.kt`.
- Add focused JVM tests under `app/src/test/java/com/galaxyrio/gracelauncher/assistant/`; Compose/device tests under `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/`. Follow nearby JUnit and Compose test conventions.
- After spec approval, use TDD: write the focused failing test before implementation. Applicable repo commands (not run in this Specify phase):

  ```sh
  bash ./gradlew :app:testDebugUnitTest
  bash ./gradlew :app:lintDebug
  bash ./gradlew :app:assembleDebug
  bash ./gradlew :app:assembleDebugAndroidTest
  ```

- Runtime/per-model proof is a later acceptance gate requiring an explicitly authorized, already-provisioned target. Do not download/switch models, recreate/substitute an AVD, or use a device-test path that risks retained model data without approval.
- Planning must set evidence-based byte, expansion, page, image, context, temporary-storage, and processing-time limits; choose OCR/model paths and the long-PDF threshold; settle failed-page behavior; and prove compatibility/performance per advertised model. No numeric limits or compatibility claims are set by these specs.
