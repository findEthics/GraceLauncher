# Spec: turn-engine — V1

Status: approved 2026-12-12. Module `turn-engine` of `CAPABILITY-MAP.md` (no dependencies).

## Objective

Make one in-scope assistant turn runnable in a plain JVM process with the real model, so `grace-eval`
can score harness variants on the Mac, with **zero app behavior change**.

- In-scope turns: NONE chat (multi-turn, context rolling), WEB (≤2 retrieval calls + final pass),
  WIKIPEDIA (query + section read), NEWS non-regional (archive evidence + Tavily fallback), "source N"
  follow-ups, memory-aware replies (recall block), text attachments (PDF/DOCX/TXT Q&A; PDF summary).
- Consumers: `AssistantController` (app) and the `grace-eval` host/device runners.
- Why: today the one-turn path (`AssistantController.submit/run/submitAttachment`) needs Context, Room,
  PowerManager, `Dispatchers.Main` and Android LiteRT, so it only runs on a device/emulator. A host
  runner scores each candidate from its own git worktree with no APK install, shared emulator state or
  adb access for an unattended agent; keeps E4B, E2B and Qwen3 side by side (the app keeps one model on
  disk, so transfer runs on 5590 mean re-downloads); and can use the Mac GPU if `litertlm-jvm` supports
  it. Host CPU is not expected to beat 5590 (its arm64 guest runs near-native on the M4 Max; 3–36 s per
  case); G0 measures it.

## Tech Stack

Kotlin in `:app` (Java 11 source, JDK 21 Gradle). LiteRT-LM `litertlm-android:0.18.0` (app, unchanged)
and `litertlm-jvm:0.18.0` (JVM unit-test runtime only; same Engine/Conversation/@Tool API, documented
for macOS). JUnit 4.13.2 + `org.json` (existing). No other new dependencies.

## Contract (consumed by `grace-eval`)

Names may differ; shapes, injection points and Android-freedom are binding.

- `AssistantTurnEngine`: no `android.*`, `Context`, Room, PowerManager, `Dispatchers.Main`, Keystore or
  resource imports. Constructor injects: `TurnModel`, Tavily transport, Wikipedia transport, a `NewsTurn`
  built on an injectable `NewsStore`, string resolver `(Int) -> String`, clock `() -> Long`, `ZoneId`,
  selected `AssistantModel`.
- `suspend fun run(request, sink): result`. Request = source, user text, `List<ChatTurn>` history,
  memory entries (the engine calls `buildMemoryBlock`), optional `AttachmentAnswerInput`. Sink receives
  streamed text, sources/cards and notices. Result = final reply, sources, status.
- `TurnModel` covers today's inference shapes: tool-free chat (`inferChat`), Web/Wikipedia pass with
  tools (`PassSpec -> Message`, as `WebTurnEnv`), saved-text (`inferSavedText`), attachment
  `List<Content>` (`inferAttachment`). Implementations must keep: topK 1, topP 1.0, temperature 0,
  seed 0; context 4,096; `automaticToolCalling=false`; camel→snake schema conversion disabled;
  Qwen3 `enable_thinking=false`; Gemma4E4B vision flag unchanged.
- Transports: Tavily `suspend (requestJson: String) -> String`; Wikipedia
  `suspend (url: String, maxDecodedBytes: Int) -> String` for discovery and reader (reader already has
  this seam). Default implementations keep today's `HttpURLConnection` behavior, timeouts and
  `BuildConfig.TAVILY_API_KEY` handling, in separate transport files.
- `AssistantController` keeps routing, wakelock, cancellation/generation guards, Main-thread UI state,
  out-of-scope sources and the Android `TurnModel` implementation (existing LiteRT code).
- Prompt, budget and evidence-building code lives in different files from the code that enforces network
  permission and query privacy, so `harness-loop` can allowlist by file.

## Commands

```
bash ./gradlew :app:testDebugUnitTest
bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AssistantTurnEngineTest'
bash ./gradlew :app:testDebugUnitTest --tests '*HostLiteRtSpikeTest' -PhostModelPath=<bundle>   # opt-in G0 spike
bash ./gradlew :app:lintDebug :app:assembleDebug
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5590 install -r <debug apk>; adb -s emulator-5590 install -t -r <androidTest apk>
adb -s emulator-5590 shell am instrument -w -e class <TestClass> -e <flag> true <test-pkg>/<runner>
```

## Project Structure

- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`: new engine + `TurnModel` + transport
  files; `AssistantController.kt` delegates. Existing helpers stay where they are.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/`: `AssistantTurnEngineTest` (new); host LiteRT
  `TurnModel` + opt-in `HostLiteRtSpikeTest` (new).
- `app/build.gradle.kts`: unit-test runtime swap (`litertlm-android` → `litertlm-jvm`) and forwarding of
  opt-in `-P` properties to test JVM system properties (no such pattern exists today).
- Host model files (outside git): `~/.local/share/grace-launcher/harness-eval/models/`, pinned catalog
  URLs/revisions, SHA-256 verified.

## Code Style

Match the pure helpers, e.g. `TokenEstimate.kt`: `internal` top-level functions, explicit loops, terse
names, no new abstractions beyond the contract.

```kotlin
internal fun tokenPrefix(text: String, maxTokens: Int): String {
    var ascii = 0
    var other = 0
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        ...
    }
    return text.substring(0, index)
}
```

## Testing Strategy

- TDD: write `AssistantTurnEngineTest` against the new API first (RED), then move code (GREEN).
  It uses a scripted fake `TurnModel` and fake transports (pattern: `MemoryPrivacyGateTest`'s scripted
  `Message` sequence), asserting per source: model-pass counts (Web/Wikipedia ≤3, others as today);
  NONE/memory/attachment turns make no transport calls; history, memory and attachment text never enter
  network queries; tool-call text in tool-free output fails closed. Invariants only, no wording pins
  (existing tests pin wording), so `harness-loop` can keep it frozen.
- Move-only discipline: logic is moved verbatim; only platform calls become injected ports.
- Existing tests: assertions unchanged; only mechanical reference updates where a moved symbol requires
  it (JVM and androidTest).
- G0 spike, first, before any code moves (opt-in, evidence not CI): the pinned E4B bundle loads via
  `litertlm-jvm` on CPU; 5 fixed prompts × 2 runs give identical outputs; record prefill/decode tok/s on
  host CPU and on host GPU if it loads, next to the 5590 E4B latencies in
  `app/build/reports/model-matrix/avd-5590-20261119/summary.md`; the full JVM suite still passes with the
  runtime swap. Stop and ask if E4B will not load on host or repeat outputs differ.
- Device before/after on emulator-5590 (E4B ready): `ModelMatrixTest` (`modelMatrix=true`,
  `models=Gemma4E4B`), `AttachmentModelSmokeTest`, `MemoryQualityTest` (report). Replies of
  deterministic cases identical before vs after; live-data cases keep pass/fail.

## Boundaries

- Always: keep `:app` the only Gradle module; preserve every assistant invariant (network only for an
  explicitly selected source; history/memory excluded from network passes; untrusted-evidence fencing;
  fail-closed citations/tool-call text; greedy sampler; manual tool dispatch; no logging of raw
  input/output); on 5590 use only `install -r` / `install -t -r` with
  `ANDROID_USER_HOME=/Users/susuresh/.android`.
- Ask first: new Gradle module or any fallback if the `litertlm-jvm` swap fails; LiteRT version change;
  any new dependency; any intentional behavior change.
- Never: change out-of-scope paths (Health, Notes, Photos, regional news cards, `!`/Magic, memory
  commands, shared text, OCR/image preparation, UI); change existing test assertions; use
  `connectedDebugAndroidTest`; uninstall/clear apps; touch 5558 or Titan; print/log secrets;
  commit/push.

## Success Criteria

1. Engine, `TurnModel` and transports match the contract; `AssistantController` delegates all in-scope
   turns; out-of-scope code paths untouched.
2. No `android.`/`Context`/Room/PowerManager imports in engine, `TurnModel` interface or transport
   interfaces (grep).
3. New engine tests and the full existing JVM suite pass; `:app:lintDebug` and `:app:assembleDebug` pass.
4. G0 evidence file: E4B loads on host; repeat outputs identical; timings; GPU yes/no.
5. 5590 before/after evidence: deterministic replies identical, no new failures.

## Out of Scope (Deferred)

- Extracting Health, Notes, OCR/image, shared-text and memory-suggestion turns (wave 2).
- A separate Gradle module (only if the swap fails and you approve).
- Host GPU tuning, LiteRT upgrades.

## Open Questions

- None blocking. If `litertlm-jvm` cannot replace the AAR on the unit-test runtime, implementation stops
  and asks (options then: a dedicated test task/classpath, or a new pure module).
