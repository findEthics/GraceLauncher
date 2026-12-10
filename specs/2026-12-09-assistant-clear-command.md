# Spec: Assistant `/clear` command (`assistant-clear-command`)

Status: approved.

## Objective

Add `/clear` to the assistant so the user can start a blank chat without leaving the assistant screen.

## Behaviour and success criteria

- `/clear` is discoverable in the slash-command UI and works when entered in chat.
- It leaves the assistant open with a fresh blank chat, equivalent to the existing Back-then-reopen reset behavior.
- It clears the visible transcript, draft, conversational context, and selected source; source returns to NONE.
- Any in-flight reply is cancelled/invalidated so a late result cannot repopulate the cleared chat.
- It does not invoke model inference or a network request.
- It does not clear persistent memory, Notes, settings, or downloaded model files.

## Tech stack, structure, and style

- Kotlin/Compose in `:app`; reuse the existing slash-command and chat reset paths.
- Relevant paths: `assistant/SlashCommands.kt`, `AssistantController.kt`, `AssistantChatState.kt`, `AssistantUi.kt`; tests in `SlashCommandsTest.kt` and `AssistantChatStateTest.kt`.
- Keep strings in the existing localized `strings.xml` files; no new dependency.

## Testing strategy (TDD)

- First add failing tests for command discovery/dispatch, fresh-state equivalence, source reset, and dropping a stale in-flight reply.
- Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.
- On 5590, select a source, create chat content, invoke `/clear`, and verify the blank chat remains open with no source selected.

## Boundaries

- Always: reuse the existing reset/cancellation semantics; preserve the assistant screen.
- Never: change Back behavior or erase persisted user data as part of chat clearing.

## Out of scope

- Clearing memory entries, Notes content, preferences, or model data.

## Open questions

- None for the requested behavior. Command parsing should follow the existing slash-command convention; do not add argument semantics beyond the request.
