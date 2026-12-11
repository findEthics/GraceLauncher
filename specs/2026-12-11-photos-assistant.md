# Spec: Grace Photo Search via Lumen — V1

**Module id:** `grace-photo-search` | **Status:** USER APPROVED — consumer implemented; device/security acceptance pending | **Date:** 2026-12-11

The user approved this spec and capability map. The frozen contract and later RAM-only decision below supersede the original provisional boundary/open approval questions at the end of this document.

## Approved implementation contract (supersedes provisional questions)
- Persistent session-only `/photos` source and removable chip; discoverable even without Lumen or a Grace model. The existing assistant enable gate remains. Typed follow-ups go literally to Lumen; no rewriting, automatic retry, Web or inference fallback.
- Authority `content://app.lumen.photos`, owner `app.lumen`; `ContentResolver.call(search|status|cancel, null, extras)`. `v` is Int 1; search `request_id` Long >0, `q` trimmed 1–200 characters, `limit` Int 1–12. Grace uses a 12-second consumer timeout without retry; best-effort cancellation is owner/request-scoped.
- Reply `v:Int`, `status:String`, optional `request_id:Long`; successful `ok` requires matching id and `results:ArrayList<Bundle>` containing only `handle:String` (32 lowercase hex) and `jpeg:ByteArray`. At most 12 JPEGs, each ≤24 KiB and ≤160px per edge; total Parcel ≤300 KiB. Reject malformed types/keys/images. Provider statuses: `ready`, `busy`, `denied`, `invalid_request`, `unsupported_version`, `missing_permissions`, `missing_model`, `indexing`, `failure`, `cancelled`, `ok`.
- Before IPC or explicit open, resolve authority owner and require a single current signer. Release pin `192a6647c62baae90a5b47eec3aa22d2ffc84ff956e935ebcafb8a2beedae945`; only debug builds additionally allow `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`.
- Explicit result tap uses action `app.lumen.action.OPEN_PHOTO`, component `app.lumen/app.lumen.MainActivity`, String extra `handle`. Handles are random bearer capabilities (not authenticated activity caller identity), RAM-only, provider TTL 10 minutes/cap 64, minted after authenticated search.
- Queries/results/thumbnails are RAM-only, outside ChatTurn/inference/Web/memory/source-N/history serialization. Clear/remove/model-switch/dispose invalidate work/results. No new dependency, media permission, schema, index or embedding model. Provider uses only existing Lumen semantic/person/pet tag search read-only.
- Runtime evidence: `TDD/2026-12-11-debug-smoke-5590.md`. Original tester observed real IPC thumbnails, explicit viewer opening, source persistence/removal and completed `/clear`. Later personal-user-0 fixtures verified busy clear/chip invalidation and synthetic late-result rejection. Existing slash semantics remain: first Enter completes `/clear`, second submits. Real Binder cancellation delivery/forced late IPC and independent security review remain unchecked; no full release/physical acceptance claim.

## 1. Objective

Let a Grace chat user search their Lumen-managed photo gallery with a natural-language query using a removable `/photos` source, similar to `/web`. Grace displays bounded result thumbnails in the chat UI; tapping a result explicitly opens that item in Lumen. Lumen owns gallery access, indexing and search. Existing person/pet tags are read-only: this feature neither edits tags nor adds a second gallery/index in Grace.

The query is sent to Lumen only. It must not be sent to Web, the local assistant model, or memory. The direct provider path should not require a ready local assistant model just to search; if the current submit flow makes that impractical, stop and resolve the design before implementation rather than silently adding a model dependency.

## 2. Commands

Repository prerequisites: JDK 21, Android SDK Platform 37, Build Tools 36.1.0. Use the checked-in Gradle wrapper and the repository's signing-home setting:

```sh
export ANDROID_USER_HOME=/Users/susuresh/.android

# Existing focused source/state baseline tests
bash ./gradlew :app:testDebugUnitTest \
  --tests 'com.galaxyrio.gracelauncher.assistant.AssistantChatStateTest' \
  --tests 'com.galaxyrio.gracelauncher.assistant.SlashCommandsTest'

# Full JVM suite
bash ./gradlew :app:testDebugUnitTest

# Static checks and debug build
bash ./gradlew :app:lintDebug
bash ./gradlew :app:assembleDebug
```

The new focused tests and their commands are listed in [`../TDD/2026-12-11-photos-assistant.md`](../TDD/2026-12-11-photos-assistant.md). These are planned checks, not checks run for this documentation-only task. A cross-app runtime smoke requires both authorized builds and an explicitly approved device target; the repository's default `emulator-5584` is unavailable and must not be silently replaced.

## 3. Project Structure

Grace-side work is expected to follow the existing single-module Android layout:

- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantChatState.kt` — in-memory `ChatSource` state.
- `.../assistant/SlashCommands.kt` and `AssistantUi.kt` — slash-command parsing, source control and chat presentation.
- `.../assistant/AssistantController.kt` — submission, cancellation, clear/model-switch and disposal lifecycle.
- `.../assistant/` — a narrowly scoped photo-search client/turn implementation; exact class split is deferred until the provider contract is approved.
- `app/src/main/res/values/strings.xml` and existing locale resource files — user-visible labels and fixed status messages.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/` — parser, state, privacy, response-validation and lifecycle tests; the existing suite includes `AssistantChatStateTest` and `SlashCommandsTest`.
- `app/src/androidTest/java/com/galaxyrio/gracelauncher/` — only if a focused UI/cross-app launch test cannot be expressed at JVM level.

The Lumen-side provider is a separate module/repository and is not modified by this Grace feature spec.

## 4. Code Style

Follow the existing Kotlin helpers, explicit source enum, Compose UI and resource-string conventions. Keep the provider boundary narrow, make validation and cancellation visible in code, and do not log private photo queries, metadata or image bytes. Existing `SlashCommands.kt` style:

```kotlin
internal fun isClearCommand(input: String): Boolean = input.trim().equals("/clear", ignoreCase = true)
```

Use the existing chat source/reset path rather than a saved preference or new persistence layer. Put user-visible status text in resources, not inline in production UI code.

## 5. Testing Strategy

- JVM unit tests first for `/photos` parsing/selection, direct query routing, source lifecycle, cancellation/late-result invalidation, fixed unavailable/error states, bounded response validation, and isolation from Web/local inference/memory.
- Boundary tests must reject an untrusted provider identity and malformed/oversized response data. Use the existing Notes capture/trust testing pattern where applicable; do not treat a fake response as proof of cross-app authorization.
- Focused UI/instrumentation coverage should assert that Grace renders thumbnails and a result tap targets Lumen explicitly, with missing/not-ready/denied states visible and no automatic external launch.
- A future cross-app smoke must use verified release/debug signer identities and both apps. It should cover one successful search, provider-unavailable/denied behavior, cancellation, and an untrusted caller/provider case where the platform setup permits it. Do not use a substitute emulator without authorization.
- Run the focused JVM tests, then the full JVM suite, lint and debug build using the commands above. No tests, builds or device checks were run as part of this doc-only task.

## 6. Boundaries

**Always**

- Route photo queries only to the verified Lumen provider. Lumen validates the actual Grace caller package and signer; Grace validates the actual Lumen package and signer. The exact identities must come from verified artifacts, never guessed hashes.
- Keep search/status/cancel versioned and bounded. Use opaque expiring result handles and small inline thumbnail bytes; never expose raw media URIs to Grace.
- Validate provider identity, protocol version, field sizes, result counts and thumbnail sizes before rendering. Fail closed with fixed, non-sensitive status text.
- Keep query/result/thumbnail state in RAM only. Do not persist or log it, and do not add it to local-model context, Web requests, memory suggestions/sync, or saved chat history. Clear/invalidate it on source removal, `/clear`, Back/close, model switch, disable/dispose, and cancellation; discard late results. A HOME/minimize must retain source state consistently with `/web`.
- Provide an optional explicit user action to open Lumen when relevant; never launch Lumen or another handler automatically.

**Ask first**

- Any new permission, database/schema, dependency, model/index/download, photo-provider fallback, or expanded media type.
- Any change to the cross-app protocol, app identity, signer allow-list, result/thumbnail caps, or privacy boundary.
- Any behavior that sends photo queries or images to the local model, a web service, analytics, persistent history or memory.

**Never**

- Read/query Grace's MediaStore or request gallery/photo permissions for this feature.
- Accept an implicit/unverified handler, raw URI, unbounded provider response, or untrusted certificate.
- Fall back to Web, local inference, a different provider, or a permission prompt when Lumen is missing, not ready, denied, malformed or unauthorized.
- Store photo queries, results, metadata or thumbnails on disk, in logs, preferences, saved state, or memory.

## Success Criteria

1. `/photos` can select a removable session-scoped source; `/photos <query>` searches in that submission. Selection survives subsequent turns and HOME/minimize, and removal or the documented reset events cancel work and clear source/results.
2. A nonblank user-authored query goes directly to the verified Lumen provider without local-model readiness or inference. No transcript, memory, tool output or model-generated query is appended to the provider request.
3. Lumen's provider contract is versioned and specifies bounded search/status/cancel operations, expiring opaque result handles, and inline small thumbnails. The approved contract defines exact caps and timeouts before implementation; Grace rejects over-limit or malformed payloads.
4. Valid results render in Grace with thumbnails; tapping a result uses an explicit Lumen target. There is no automatic open, raw media-URI handoff, or generic implicit intent.
5. Missing, not-ready, denied, mismatched-identity, unsupported-version, malformed and oversized cases fail closed with fixed non-sensitive status. An optional “Open Lumen” action is explicit and only shown when launchable.
6. Tests prove photo query/result/thumbnail data never enters local-model input, Web requests, memory or persistence/logging, and that reset/cancel prevents late results from being displayed.
7. Existing assistant source, clear, model-switch, HOME/minimize and Back behavior remains intact. Focused/full JVM tests, lint and debug build pass; a later authorized cross-app smoke verifies the real provider boundary.

## Non-goals (Deferred)

- Implementing or editing the Lumen provider, gallery index, permission flow, tag editor, or photo-management UI.
- Adding photo permissions, a Grace-side media index/database, embedding/model downloads, dependencies or schema changes.
- Sending images or photo queries through Web, local-model inference, memory, analytics, or other cloud services.
- Automatic app launch, share/export behavior, or provider fallback.
- Changes to notification modules or the paperclip control.

## Historical Provisional Provider Boundary (superseded above)

The cross-app IPC is not finalized. The current candidate action is `app.lumen.photos`; treat it only as a proposal, not a frozen contract. The provider is expected to verify Grace's actual caller package/signer; Grace is expected to pin Lumen's actual signer, with debug signers trusted only by debug variants. The operations are bounded/versioned search, status and cancel; results use opaque expiring handles and small inline thumbnails, not raw media URIs. The existing Lumen search is expected to use existing person/pet tags read-only. Do not guess package names, certificates, protocol fields, bounds or expiry values.

## Historical Open Questions / Approval Gates (resolved by approved contract above)

- What exact Lumen package/action/IPC contract and protocol version will the provider spec freeze? Is the candidate action `app.lumen.photos` retained?
- What are the verified Lumen release and debug signing certificates, and which debug variants are explicitly trusted? What exact Grace caller identities does Lumen allow?
- What are the maximum query bytes, result count, thumbnail dimensions/bytes, total response size, timeouts and handle expiry? These are blocking contract values.
- Should `/photos` remain discoverable when Lumen is absent/denied so Grace can show the fixed unavailable status, or should selection be disabled while typed `/photos` still reports status?
- Which fixed status strings and optional explicit launch action are appropriate for absent, not-ready and denied states?
- Does the existing submit flow allow the provider route before any local-model readiness check? The intended behavior is that it does; confirm before implementation.
- Which explicit user-approved device can run the later cross-app smoke? The default `emulator-5584` is currently unavailable; do not substitute another target without authorization.
