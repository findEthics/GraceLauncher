# Spec Delta: Ask Grace Attachment Entry Points

Status: approved (2026-12-10)

## Objective

Expose the shared attachment flow through Android Share and a wallpaper-tinted paperclip in the existing Ask Grace composer.

## Current Behavior

`ShareToGraceActivity.kt` currently handles shared text and text selection, then hands it to `MainActivity`; preserve that behavior. `assistant/AssistantUi.kt` owns the Compose composer: the `+` tools action is leading and the optional Send/Stop action is trailing. There is no file picker or attachment preview.

## New Behavior

- Extend Android Share for one supported file content URI while retaining existing text `ACTION_SEND` and `PROCESS_TEXT` behavior. Shared text/captions are not the required question and must not auto-fill or submit it.
- Add a paperclip inside the text box immediately left of Send. It stays visible when the configurable Send button is hidden and remains reachable while the composer is active. Tint it from the existing wallpaper-derived Material theme; do not hard-code a color.
- The paperclip opens the system file picker. Share and picker feed the same intake path. Neither selection path triggers inference or submission.
- Show the staged item in the composer with a clear accessible Remove action. Require the user to type a nonblank question and explicitly submit it. Unsupported/rejected shares receive a visible explanation rather than disappearing silently.
- Keep current Send/IME behavior, localization, accessibility, and composer layout conventions. Do not add a permanent command bar or broad storage permission.

## Success Criteria

- Existing text share and `PROCESS_TEXT` tests continue to pass unchanged; file Share and picker use the same pipeline.
- The paperclip is inside the text box immediately left of Send, wallpaper-tinted, accessible/localized, and still visible when Send is hidden.
- A staged item is visibly previewed and removable; selection/share alone does not infer or submit; only a typed question plus explicit submit reaches the answer flow.
- Unsupported input produces a visible notice and does not silently replace/drop a staged attachment.

## Boundaries

- Always: preserve text-share behavior; use the common intake pipeline; require a typed question; keep the paperclip visible/accessibly named and theme-tinted.
- Ask first: change the existing Send preference, add broad permissions, persistent URI grants, or a new permanent composer control.
- Never: auto-submit shared captions/content, silently discard unsupported input, or create a second file-processing path.

## Project Touchpoints and Verification

- Relevant paths: `app/src/main/java/com/galaxyrio/gracelauncher/ShareToGraceActivity.kt`, `MainActivity.kt`, `assistant/SharedText.kt`, and `assistant/AssistantUi.kt`; localized strings stay in existing `app/src/main/res/values*/strings.xml`. Preserve `app/src/test/java/com/galaxyrio/gracelauncher/assistant/SharedTextTest.kt`; add focused Compose/device tests under `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/`.
- After spec approval, test text-share regressions, file handoff, preview/removal, typed-question gating, accessibility, and paperclip visibility with Send hidden before UI implementation. Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebugAndroidTest`. These checks were not run for this spec.

## Open Questions

- Define the attachment preview representation and precise disabled/busy composer interaction in planning without changing the approved placement, visibility, tint, or typed-question requirements.
