# Fix: LiteRT conversation deleted while native generation still running

## Overview
`app/build/reports/notes-access-20261122/crash-diagnosis/summary.md` documents a native crash:
- memory suggestions ON: **5/5** native SIGSEGV crashes in `liblitertlm_jni.so` (PC `0x68efa0`); OFF: 0/5;
- trigger: Back-close starts the opt-in memory-suggestion inference, then the user's next submit cancels it;
- mechanism: cancellation unwinds the async collector in `AssistantController.inferChat`, and its `finally { conversation = null; current.close() }` calls `nativeDeleteConversation` while LiteRT's native worker is still generating.

The foreground Stop path (`AssistantController.kt:665–669`) calls `cancelProcess()` *before* cancelling. The coroutine-cancellation path doesn't: `inferOnce` (`:385–393`) calls `cancelProcess()` only after the inner close, on an already-nulled reference.

Fix it at the root, in the shared inference cleanup. On cancellation: signal native stop, wait (bounded) for LiteRT to confirm generation ended, and only then close.

## Business & UX Decisions
- **Fix in the shared cleanup, not just in suggestions.** Every cancelled inference (suggestions, chat, Web/Wikipedia/Health/Notes passes) has the same hazard. Fixing it once in the shared code avoids patching individual callers.
- **Bounded wait of 3 s.** The next reply may wait up to ~3 s after preempting a running pass. That's acceptable latency compared with a crash.
- **If LiteRT never confirms within 3 s, abandon the conversation without closing it.** That leaks one native conversation instead of crashing. Record it as a known limit; the engine-level unload/dispose path still frees resources later.
- **Gate:** first verify that LiteRT-LM 0.18.0 provides a reliable "generation ended" signal after `cancelProcess()` (e.g. the `sendMessageAsync` flow completing or erroring, or an onDone/onError callback firing). If there's no reliable signal, **stop before changing production code** and report back (findings with evidence); the user will decide again, likely on "don't preempt; queue reply".
- The memory-suggestion feature and its toggle stay as they are. The normal Stop button keeps working.

## Technical Decisions
- **Step 0, the API check (no code changes yet).** Inspect the LiteRT-LM 0.18.0 Kotlin API in the Gradle cache (sources jar if present, otherwise decompile class signatures via `javap`). Also check how `sendMessageAsync` and `cancelProcess` are used today. Determine:
  - what `sendMessageAsync` returns (Flow? callback?);
  - whether, after `cancelProcess()`, the flow or callback reliably terminates (completion or a specific cancellation error) once native generation has stopped;
  - whether `Conversation.close()` is documented or implemented as safe only after that.

  Write the findings into the report. If they're inconclusive or negative, stop and report.
- **Shape of the fix,** if the signal exists. Adapt it to the real API:
  ```kotlin
  // inside inferChat, replacing the unconditional finally-close
  val current = /* the concrete conversation for this call; never read the shared field during cleanup */
  try { /* collect as today */ }
  catch (e: CancellationException) {
      withContext(NonCancellable) {
          runCatching { current.cancelProcess() }
          val drained = withTimeoutOrNull(3_000) { awaitNativeDone(current) } != null // real signal from step 0
          if (drained) runCatching { current.close() } // else: abandon (leak) instead of deleting mid-generation
          // shortcut: abandoned conversation leaks until engine unload, upgrade if LiteRT adds a safe force-close
      }
      throw e
  } finally {
      /* normal (non-cancelled) completion path closes as today */
  }
  ```
  - Cleanup must run under `NonCancellable` and stay inside the existing `engineLock.withLock` scope (`:482–506`), so the next inference can't start before the conversation is drained or abandoned.
  - Keep a concrete local reference for cleanup. Clearing the shared `conversation` field must not prevent cleanup.
  - Don't add a second mutex.
  - Reconcile `inferOnce`'s outer `cancelProcess()` (`:385–393`) and the foreground `cancel()` (`:665–669`) with the new inner logic so that `cancelProcess()` is idempotent and never called on a closed conversation. Remove whichever call became redundant only if that's clearly safe.
  - To unit-test the ordering and timeout without native code, extract the cleanup into a small function over an interface/lambdas (cancel, awaitDone, close).
- Keep all existing error handling, the GPU→CPU fallback, timeout semantics (the suggestion 20 s timeout still applies), and logging rules: never log prompts or outputs.

## Relevant Files
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantController.kt`:
  - `inferChat` (~539–562);
  - `inferOnce` (~385–393);
  - engine lock (~482–506);
  - foreground `cancel()` (~665–669);
  - unload/dispose (~677–681).
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/memory/MemorySuggest.kt`: suggestion job cancel (~143–146), 20 s timeout (~120–134).
- `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/NativeCrashDiagnosisTest.kt`: opt-in reproduction (`-e crashDiagnosis true`), with pref restoration.
- `app/build/reports/notes-access-20261122/crash-diagnosis/`: diagnosis evidence and runner `run_diagnosis.py`.

## Acceptance Criteria
1. The step-0 API findings are recorded. Either a reliable stop signal is confirmed and the fix implemented, or the implementer stopped with no production change and reported.
2. When the fix is implemented:
   - on cancellation, `cancelProcess()` precedes any `close()`;
   - `close()` happens only after the native-done signal, within 3 s;
   - on timeout there's no `close()` (abandoned).
   - All of this happens under `NonCancellable` inside the existing engine lock.
3. With suggestions ON, the Back-close → immediate submit sequence crashes 0/5 on 5590, and the next reply completes.
4. The normal Stop button still stops a streaming reply, and the next message works.
5. No change to suggestion semantics, prompts, sources, version (1.2.15/23), or the Notes work.

## Tests to Add/Run
- JVM, RED → GREEN, on the extracted cleanup function:
  - on cancel, the order is cancel → awaitDone → close;
  - when awaitDone exceeds 3 s, close is not called;
  - normal completion closes once;
  - double cancel is idempotent;
  - a cancel/close exception doesn't swallow the original CancellationException.
- Full `bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` (JDK 21, `ANDROID_USER_HOME=/Users/susuresh/.android`). Check both certs are H `f1849f41…`, then `adb -s emulator-5590 install -r` / `install -t -r`.
- Device, 5590 only, direct `am instrument` (never `connectedDebugAndroidTest`):
  - rerun `NativeCrashDiagnosisTest` with suggestions ON ×5 (reuse `run_diagnosis.py`) and record crashes and next-reply completion and latency;
  - one Stop-button flow: start a long reply, press Stop, send another message, confirm it completes.
- Crash-buffer scan. Restore the original prefs (suggestions value, model Gemma4E4B).
- No suggestion Save taps, no Notes writes.
- Report: `app/build/reports/notes-access-20261122/crash-fix/summary.md`.
- No visual QA.

## Scope Guardrails
- Only the inference cancellation/cleanup path. No changes to suggestion logic, Notes, sources, prompts, budgets, the model catalog or the engine backend selection.
- No new dependencies, no LiteRT version change.
- No commits/pushes, release builds, or Titan/5558/other emulators. No uninstall, clear data or model switch.
- Never log chat content or model output.

## Open Questions & Risks
- LiteRT's stop-signal contract is unknown until step 0 (gate above).
- An abandoned conversation on timeout leaks native memory until engine unload. That's acceptable but should be measured or logged, by count only.
- A 3 s worst-case wait delays the next reply in rare cases.
- The fix also affects foreground Stop and other cancel paths, so the Stop regression check matters.

## Implementation Task List
- [ ] Step 0: inspect the LiteRT 0.18.0 API for a stop-confirmation signal; record the findings. If there's no reliable signal, stop and report.
- [ ] RED JVM tests for the extracted cleanup ordering, timeout and abandon behavior.
- [ ] Implement the cancellation-safe cleanup in `inferChat`; reconcile `inferOnce` and `cancel()` calls. GREEN.
- [ ] Full checks; cert check; install on 5590.
- [ ] Device: diagnosis rerun ON ×5, Stop-button regression, crash scan, pref restore.
- [ ] Write the crash-fix summary and update `tasks.md`.
