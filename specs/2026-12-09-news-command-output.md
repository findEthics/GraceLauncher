# Spec: News command output (`news-command-output`)

Status: approved.

## Objective

Show news cards without assistant-generated summaries for the four regional slash commands, while preserving `/news` as the News source selector.

## Behaviour and success criteria

- `/world-news`, `/usa-news`, `/eu-news`, and `/india-news` show the existing News cards without an assistant-generated summary or other model-generated response.
- Cards-only behavior applies whether or not extra text follows a regional command. Preserve any existing non-model use of that text if it affects news retrieval; do not send it to inference for a summary.
- `/news` remains a source-selection command. A subsequent user message using the News source continues to receive the existing assistant-summary behavior.
- Existing News cards, source references, and failure/status notices remain usable; completed cards-only turns do not leave a permanent “processing” state.
- Do not broaden or alter existing feed/query, fallback, or citation safeguards beyond what is necessary for cards-only regional responses.

## Tech stack, structure, and style

- Kotlin/Compose in `:app`; reuse the existing slash registry and News turn/rendering path.
- Relevant paths: `assistant/SlashCommands.kt`, `NewsTurn.kt`, `AssistantController.kt`, `AssistantChatState.kt`, `AssistantUi.kt`.
- Tests: `SlashCommandsTest.kt`, `NewsTurnTest.kt`, `AssistantChatStateTest.kt`; existing Android UI tests are reference only for the 5590 plan.
- Keep strings in existing localized `strings.xml` files. Do not add a dependency or network host.

## Testing strategy (TDD)

- First add failing tests for each regional command, cards-only completion with no model inference, extra-text handling, and unchanged `/news` source selection/summary behavior.
- Verify cards-only completion and empty/error states do not leave a processing placeholder.
- Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.
- On 5590, smoke-test a regional cards-only command and a message sent after selecting `/news`; avoid `connectedDebugAndroidTest` and preserve retained model data.

## Boundaries

- Always: preserve current news data sources, safety/fallback behavior, and `/news` source-selection semantics.
- Ask first: adding feeds, hosts, or changing API-key handling.
- Never: invoke the model for regional-command summaries, add a WebView, or commit secrets.

## Out of scope

- New news regions, feeds, providers, or changes to News-source message summarization.

## Open questions

- None for behavior. Planning should verify existing regional retrieval and cards-only completion behavior before implementation.
