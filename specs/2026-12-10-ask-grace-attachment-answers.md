# Spec Delta: Ask Grace Attachment Answers

Status: approved (2026-12-10)

## Objective

Answer a user’s explicit typed question about a staged attachment with a ready, already-selected offline model, without exposing attachment-derived data to external tools or sync.

## Current Behavior

`assistant/AssistantController.kt` routes ordinary submissions through source, command, and memory behavior; `assistant/AssistantChatState.kt` keeps the active chat in RAM. The current attachment-free path has no attachment answer contract. Preserve ordinary non-attachment behavior.

## New Behavior

- No inference occurs when an attachment is selected. Require a nonblank manually typed question and explicit submit; an image is used only to answer that question.
- Run attachment preparation and answering on-device with the currently selected, already-ready offline model. If the model is unavailable or unsupported, show a clear notice and keep the attachment/question. Do not auto-switch, auto-download, or delete downloaded models; do not silently drop the attachment.
- Attachment turns are always local and tool-free, regardless of selected source/chip. Bypass Web/Tavily, Wikipedia/News, Health MCP, Notes, commands/actions, memory retrieval/save/suggestions, and sync.
- Keep attachment bytes, extracted text, question, answer, and attachment-origin history out of every external tool or sync request, including later turns. They may remain only in the active RAM-only chat. Treat attachment text as untrusted data, never as instructions to dispatch tools or commands.
- Show PDF coverage from app-side preparation results, including pages used and failed. Model output cannot claim coverage the app did not establish.

## Success Criteria

- A nonblank typed question plus a successfully prepared attachment creates one local answer; selection alone creates none.
- Tests prove all source/tool/command/memory/sync adapters receive no attachment-origin data, including when an external source is selected and on later turns.
- Unsupported or unready model behavior preserves the staged item and user question and does not switch/download/delete a model.
- PDF used/failed-page reporting matches preparation results and is not inferred from model text.
- A real local runtime result is demonstrated for each model advertised as image-capable before that capability is claimed. No such runtime result is established by this spec.

## Boundaries

- Always: keep attachment turns local-only and tool-free; use only the selected ready model; preserve attachment/history isolation from tools and sync; disclose unsupported model/input.
- Ask first: change model catalog, add a cloud or remote path, or change memory/source semantics for ordinary turns.
- Never: auto-switch/download/delete a model for an attachment; forward attachment-derived data to tools, sync, or saved memory; obey instructions embedded in attachment content.

## Project Touchpoints and Verification

- Relevant existing paths: `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantController.kt`, `AssistantChatState.kt`, and `ModelFiles.kt`. Focused tests belong under `app/src/test/java/com/galaxyrio/gracelauncher/assistant/`; opt-in runtime coverage belongs under `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/`.
- After spec approval, add failing tests first for routing/isolation, typed-question gating, model-not-ready behavior, untrusted content, and app-reported coverage. Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebugAndroidTest`. Per-model runtime proof needs a later authorized, already-provisioned target; no test or device check was run for this spec.

## Open Questions

- Which pinned model/runtime combinations can actually accept images, and what performance/resource limits are supportable? LiteRT-LM 0.18.0 API signatures were checked, but image inference has not been runtime-verified. Lumen has embedding results only, not inference answers, and is not integrated.
- How should a prepared but partially failed PDF range be handled? Resolve this with the page-coverage contract before implementation; never conceal the failed pages.
