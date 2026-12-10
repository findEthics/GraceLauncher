# Spec: Keep-awake policy (`keep-awake-policy`)

Status: approved.

## Objective

Prevent screen timeout while the assistant is visible, and while a model download is in progress on its download screen.

## Behaviour and success criteria

- Keep the screen on whenever the assistant screen is visible, including idle time.
- On the model-download screen, keep the screen on only while a download is actively progressing.
- Release the keep-awake state when the relevant screen is left, the app is backgrounded, or the download pauses, completes, fails, or is cancelled.
- Do not keep the screen awake on Home or unrelated settings screens.
- Preserve existing reply wakelock behavior; this change concerns screen timeout, not keeping inference alive after screen-off.

## Tech stack, structure, and style

- Kotlin/Compose in `:app`; tie state to existing visible UI and download progress lifecycle.
- Relevant paths: `ui/LauncherScreen.kt`, `assistant/AssistantUi.kt`, and the settings model-download UI/controller (exact file to be identified during planning).
- No new dependency or permission.

## Testing strategy (TDD)

- First add focused tests for assistant-visible/hidden and download-visible/progressing/idle/terminal states, including release on navigation and disposal.
- Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.
- On 5590, verify the assistant stays awake while visible and returns to normal timeout after leaving. Exercise download-screen state only through a non-destructive route that preserves the retained model; otherwise leave that runtime case explicitly unverified.

## Boundaries

- Always: limit screen-on behavior to the two requested visible states and release it on all exit paths.
- Never: add a wakelock, keep Home/settings awake, or switch/delete the retained 5590 model merely to create a download test.

## Out of scope

- Changing background inference, download persistence, or the device's configured screen timeout.

## Open questions

- None on behavior. The implementation plan must identify the download progress source and a safe way to verify it without changing retained model state.
