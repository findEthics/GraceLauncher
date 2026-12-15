# Grace harness optimization: turn engine, benchmark, Meta-Harness loop

## Overview

Applies "Don't Train the Model, Evolve the Harness" (Niklaus, Hugging Face 2026;
`assets/don-t-train-the-model-evolve-the-harness.pdf`), built on Meta-Harness (Lee et al. 2026,
arXiv 2603.28052), to Grace's offline assistant. The on-device model (Gemma 4 E4B) stays frozen. A
proposer agent evolves the model-facing harness against a frozen benchmark. That harness covers prompts,
budgets, evidence building, context rolling and output cleanup.

Verdict behind the gates: the benchmark and scorer are the guaranteed payoff. Loop gains on 1.5–4B
models are unproven: the paper's task model was a frontier model, Meta-Harness tested nothing below 20B,
and the paper's wins were mostly deterministic code, with prompt playbooks proving model-specific.

Build order with user gates: `turn-engine` → `grace-eval` → **G1** → `harness-loop`
(pilot → **G2** → main run → final). Landing a winning harness in the app is a separate, later plan.

Binding inputs, at the repo root and approved 2026-12-12. Read the ones your tasks touch:
- `docs/harness-optimization/CAPABILITY-MAP.md`
- `docs/harness-optimization/SPEC-turn-engine.md` (T0–T4), `docs/harness-optimization/SPEC-grace-eval.md` (T5–T11b), `docs/harness-optimization/SPEC-harness-loop.md` (T12–T15)

The specs are authoritative for contracts, schemas, commands, boundaries and success criteria. This plan
adds sequencing, commits, stop points and the items under "Plan refinements to the specs". If a spec and
this plan conflict anywhere else, stop and ask.

Executor skills: `mastermind-implement`; `test-driven-development` for T3 (engine tests RED first) and
for new non-trivial logic in T6, T7, T10a, T10b and T12.

## Business & UX Decisions

1. **Gated, not all-in.** The gates are G0 (host LiteRT works), G1 (the benchmark is trustworthy and
   shows headroom) and G2 (pilot rounds look productive). Why: on 1.5–4B models the loop may find
   nothing, so each stage must pay off on its own.
2. **Incumbent = the current shipped harness.** A vanilla harness is scored once, as a floor. The user
   rejected rebuilding from the bare LiteRT bundle: the shipped harness encodes many device-tested fixes,
   and the paper also started from the stock harness.
3. **Only the model-facing layer is optimized.** Chips and slash commands are task inputs (the user's
   chosen source). Integrations are fixed backends: Tavily, Wikipedia, RSS, memory store and attachment
   extraction. Why: those are product contracts, not harness choices.
4. **Wave-1 sources:**
   - plain chat;
   - Web (Tavily recorded and replayed);
   - Wikipedia (snapshots);
   - non-regional News (frozen RSS archive plus recorded fallback);
   - "source N" follow-ups;
   - memory-aware replies;
   - PDF/DOCX/TXT Q&A and PDF summary.

   Wave 2 comes later: Health, Notes, OCR/image, shared text and memory suggestions. Never in the loop:
   slash/chip parsing, Photos, regional news cards, `!` and memory commands. Why: wave 1 needs no personal
   data and replays deterministically.
5. **Substrate: Mac runs plus an emulator check.** An Android-free turn engine is extracted inside `:app`,
   and the search runs on the Mac through `litertlm-jvm`. Only the base and final harnesses are re-scored
   on emulator-5590. Titan checks belong to the user and are outside this plan. Why: no APK install or
   adb per candidate, all three models stay on disk, and the Mac GPU may be faster. Device parity is
   measured at G1.
6. **Search model: Gemma 4 E4B.** Transfer to E2B and Qwen3 1.7B is checked on held-out tasks only. Why:
   E4B is the strongest local model, and transfer shows whether gains are model-specific.
7. **Scoring:**
   - Deterministic code checks come first.
   - The LLM judge scores only summary-type criteria, cached by task + output hash.
   - The user labels about 30 judge verdicts at G1.

   Why: cheap, reproducible scoring lets the dev set be larger, which is the paper's lesson.
8. **Agents, defined only in this repo under `tools/harness-eval/opencode/`, never in global config:**
   - Judge: `harness-judge` on `zllm-openai/openai/gpt-6-luna#xhigh`, with no tools and JSON output.
   - Proposer: `harness-proposer` on Claude Opus 5.5 via
     `zllm-bedrock/bedrock/anthropic.claude-opus-5-5`. The alternative route
     `github-copilot/claude-opus-5.5` is used only if the user approves it.
9. **Cost policy: no extra calls, plus a token penalty.**
   - Hard cap: no more model calls per request than the baseline maximum for that source.
   - Token penalty: prompt tokens + 10× generated tokens, scaled so 10% more tokens must buy at least
     1 point.
   - Code-only fixes are free.

   Why: on-device latency is the product constraint.
10. **Run budget:**
    - Pilot: 5 rounds, with a pause after each.
    - User G2 decision, then a main run of at most 20 rounds.
    - Proposer: at most 90 min per round. Iteration: at most 3 h.
    - Early stop after 6 rounds without a promotion.
    - Tavily: at most 250 credits for recording and at most 400 live credits per loop run.
11. **Experiment-only exception (user-approved):** standalone `opencode run` sessions run outside the
    subagent-budget guard, so the scaffold enforces its own caps.
12. **Tasks are synthetic or public, English, with no personal data.** The user reviews a 20-task dev
    sample before freeze. Held-out tasks live outside the repo, pinned by hash, and the proposer is
    blocked from reading them.
13. **The loop never commits.** Candidates are patches in a sibling worktree.
14. **Mutable wording-pin tests:** `ModelPromptRegressionTest`, `WebToolTextTest`,
    `AssistantChatStateTest`, `WebFollowUpTest` and `NewsTurnTest`. The proposer may update expected
    wording but never remove a `@Test` method. Every other test is frozen.
15. **Git (approved with the plan, amended 2026-12-13):**
    - Create the new local branch `harness-optimization` from `3953fa8`.
    - Its first commit is the user's pending edits to `AGENTS.md`, `README.md` and `CHANGELOG.md`, exactly
      as they are (user request).
    - Then local commits A (turn-engine), B (grace-eval) and C (harness-loop).
    - Never push or merge.
    - Never stage any of these:
      - `tasks.md`, the specs, the capability map, plans, handoffs or the paper;
      - the user's untracked `tasks-previous.md`, an archive of the old `tasks.md` made 2026-12-13;
      - the pre-existing untracked user file
        `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/PhotosPartialIndexIntegrationTest.kt`.

    Why: worktrees see only committed files, and the user's other work in progress stays out.
16. **Mac backend:** use the GPU if it loads, repeats identically and is at least 2× faster than the CPU;
    otherwise use the CPU. If GPU-vs-5590 parity at G1 is below 85%, the G1 report also includes CPU
    results.
17. **emulator-5590** gets the frontier build only for the final check; the base build is reinstalled
    afterwards.

## Technical Decisions

### Git procedure

T0:

```bash
git switch -c harness-optimization       # from 3953fa8; working-tree edits carry over
git add -- AGENTS.md README.md CHANGELOG.md
git diff --cached --name-only            # must list exactly these 3 files
git commit -m "Update docs for Grace 1.3.1"
```

Module commits A, B and C:
- Stage only with `git add -- <paths>`, naming each path. Never use `git add -A`, `git add .` or globs
  that can catch other files.
- Before committing, compare `git diff --cached --name-only` with the task's file list.
- Messages are plain, with no tool names or attribution.
- Do not edit `AGENTS.md`, `README.md` or `CHANGELOG.md` again in this plan.

`tasks.md` gets appended evidence entries (T4, T11, T15) in the working tree only. Keep the user's
existing uncommitted edits. On 2026-12-13 the user moved the older content into the untracked
`tasks-previous.md`, so `tasks.md` now holds only harness entries. Append there; never edit or stage
`tasks-previous.md`.

### turn-engine (S1)

**File split.** The contract follows `docs/harness-optimization/SPEC-turn-engine.md`. File names may differ; T3 reports the final
list, and T12 turns it into the loop allowlist.

Frozen:
- `AssistantTurnEngine.kt`: orchestration, call sequencing, network-permission and query-privacy
  enforcement.
- `TurnModel.kt`: the interface, `PassSpec`, and request/result types.
- Transport files such as `TavilyTransport.kt` and `WikipediaTransport.kt`. Each holds an interface plus
  a default `HttpURLConnection` implementation that keeps today's timeouts and
  `BuildConfig.TAVILY_API_KEY` handling. The key is added inside the transport, so the engine's request
  JSON never contains it.

Mutable (joins the allowlist):
- prompt text, moved from `AssistantController.kt:1179–1185`;
- turn budgets, moved from `:1046–1051`;
- evidence building and serialization.

Context 4,096 and the sampler/engine config stay frozen in the `TurnModel` implementations.

**Actual split (T3, commit A `3d8c9d0`):**
- Frozen: `AssistantTurnEngine.kt`, `TurnModel.kt`, `TavilyTransport.kt`, `WikipediaTransport.kt`, plus
  `AssistantTurnEngineTest`.
- Mutable: `TurnPrompts.kt`, `TurnBudgets.kt`, `TurnEvidence.kt`, plus the spec allowlist files.
- `CONTEXT_TOKENS` (4,096) first landed in `TurnBudgets.kt`; T4a moved it to `TurnModel.kt` (commit A2
  `5349d1e`).
- Host model: `app/src/test/java/com/galaxyrio/gracelauncher/assistant/HostTurnModel.kt`. It compiles but
  has not run against a real model yet.

**`AssistantController`** keeps:
- routing;
- the wakelock;
- cancellation and generation guards;
- Main-thread state;
- out-of-scope sources;
- the Android `TurnModel` (existing LiteRT code).

The GPU→CPU fallback stays in that Android `TurnModel`. It still covers only engine init plus the first
inference, so a fallback never repeats a web search or a tool dispatch.

**Host `TurnModel`** (test source set, `litertlm-jvm`):
- greedy sampler: topK 1, topP 1.0, temperature 0, seed 0;
- context 4,096;
- `automaticToolCalling=false`;
- camel→snake schema conversion disabled;
- Qwen3 `enable_thinking=false`;
- backend `cpu|gpu`.

**`app/build.gradle.kts`** sketch:

```kotlin
dependencies { testImplementation("com.google.ai.edge.litertlm:litertlm-jvm:0.18.0") } // same group as litertlm-android (:146)
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "com.google.ai.edge.litertlm", module = "litertlm-android")
}
tasks.withType<Test>().configureEach {
    // Opt-in real-model runs; when a property is absent the opt-in classes Assume-skip.
    listOf("hostModelPath", "hostBackend", "harnessEval" /* + eval runner properties */).forEach { k ->
        providers.gradleProperty(k).orNull?.let { systemProperty(k, it) }
    }
}
```

- The normal suite never loads a model.
- Opt-in invocations add `--rerun`, so Gradle does not skip them as up to date.
- If the swap cannot work without a new module, a new dependency or a LiteRT change, stop and ask.

**Host models:**
- Location: `~/.local/share/grace-launcher/harness-eval/models/<enum name>-<catalog filename>`, plus a
  `.sha256` sidecar.
- Source: the pinned URLs and revisions in `ModelFiles.kt:35–58` (all ungated).
- Verify each file against the catalog digest. If a download needs a token or a digest mismatches, stop
  and ask.

### grace-eval (S2–S4)

**Data root** `~/.local/share/grace-launcher/harness-eval/`:
- `models/`;
- `authoring/`: task source material (templates, answer keys, synthetic document and memory sources);
- `dev/` and `heldout/`, each with `tasks.jsonl`, `fixtures/`, `replay/` and `judge-cache/`;
- `review/`, `baselines/` and `runs/`.

Generator code lives in the repo. Task content, including generator inputs, lives only in `authoring/`;
a repo copy would let the proposer regenerate held-out tasks.

**Replay:**
- Each split has a frozen store, plus an optional overlay (`--replay-overlay <dir>`).
- Lookup order:
  1. the frozen store;
  2. the overlay;
  3. a live fetch, only when `--live-budget N > 0`. It is recorded into the overlay and ledgered.
- Anything else is an infra error.
- Frozen stores never change after T10b. Device runs are replay-only.

**Tavily key:**
- The key is read from the main checkout's `.env` only by `record.py`, `evaluate.py`, `baselines.py` or
  `loop.py`, and only when the run has a live budget.
- It is passed to the child process as the `TAVILY_API_KEY` environment variable.
- The host replay transport reads that variable, never `BuildConfig`, and never logs it.
- Worktrees have no `.env`. The build already tolerates this: the key becomes empty
  (`app/build.gradle.kts:14–17`).

**Host runner:**
- An opt-in JUnit class in `app/src/test/.../assistant/eval/`, run by Gradle inside `--worktree`, so
  every candidate is evaluated with its own code.
- A recording `TurnModel` decorator, which is frozen eval code, captures every pass's input/output text,
  call count and timing.
- The scorer computes tokens from those captures, so harness edits cannot change the meter.
- Production code gets no new logging.

**Shared test source dir** (e.g. `app/src/sharedTest/java`): added to both the `test` and `androidTest`
source sets. It holds the task model, replay and trace code.

**Device runner:** an opt-in androidTest (`harnessEval=true`). `evaluate.py --device emulator-5590`:
1. builds debug + androidTest APKs from `--worktree` with `ANDROID_USER_HOME=/Users/susuresh/.android`;
2. checks the certificate (`f1849f41…`);
3. installs with `install -r` / `install -t -r`;
4. pushes tasks, fixtures and replay;
5. runs `am instrument` and pulls the traces.

The runner builds the engine directly from synthetic inputs, reusing `ModelMatrixTest`'s engine setup. It
never writes app prefs, Room memory, Notes, Health state or the selected model.

**Attachments:**
- The device materializes PDF/DOCX/TXT files and runs the real preparation pipeline.
- The host uses stored texts:
  - DOCX/TXT through the pure-JVM extraction (`AttachmentDocumentText.kt`);
  - PDF page texts captured once from the app pipeline on 5590 (T8 capture mode).

  This keeps host and device inputs identical.

**Judge.** Isolated opencode config `tools/harness-eval/opencode/`:
- `opencode.json`:
  - Contains only the provider entries the judge and proposer models need, copied from the global
    config by reference (`{env:…}` / `{file:…}`), never as literal secrets.
  - Has no `plugin`, `mcp` or `instructions` entries.
- `agents/harness-judge.md`: `mode: primary`, every tool denied, JSON-only output. This config is loaded
  only by isolated runs, so the agent never appears in normal sessions. `mode: primary` also avoids the
  unverified path of selecting a subagent with `opencode run`.
- Call:

  ```
  opencode run --standalone --agent harness-judge -m zllm-openai/openai/gpt-6-luna#xhigh --format json "<payload>"
  ```

  Environment: `OPENCODE_CONFIG_DIR=<config dir>`, `OPENCODE_DISABLE_CLAUDE_CODE=1`,
  `OPENCODE_DB=:memory:`. Working directory: an empty folder under
  `/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/`.
- Response handling:
  - Concatenate the `text` parts of the NDJSON event stream.
  - Validate the result against `{"criteria":[{"id":…,"pass":true|false,"reason":…}]}`.
  - Enforce a timeout, with a process-group kill.
  - Retry at most 2 times, with at most 4 calls in parallel.
- If `:memory:` still lets sessions appear in the normal session list, delete each session after
  capture.
- Cache key: as in the spec. `evaluate.py --judge-cache` defaults to `<out>/judge-cache`; the
  scaffold and baselines pass the split's official cache explicitly.

**Manifest check:** every `evaluate.py` run verifies the manifest hashes of the split's frozen files. A
mismatch makes the result `valid: false`.

**Long runs** (`record.py`, `baselines.py`, `loop.py run/final`):
- They resume from on-disk state, write a log plus a status JSON, and can run detached
  (`nohup … &`).
- If a run outlives your session, report its status path and stop; the planner dispatches a follow-up.
  An INCOMPLETE result because compute is still running is expected here.

### harness-loop (S5–S6)

**Base and worktree:**
- Base: commit C.
- Worktree: `../GraceLauncher-harness-<run-id>`.
- Each iteration resets the worktree to base + the incumbent patch, keeping ignored build outputs so
  builds stay incremental.

**Proposer scratch dir:**
- `.harness/` at the worktree root holds `pending_eval.json` and the proposer's slice-eval output.
- It is excluded via `$(git rev-parse --git-common-dir)/info/exclude` and cleared each iteration.
- Candidate diff: all tracked and untracked changes vs base, excluding `.harness/`. It is never committed.

**Proposer launch:**

```
opencode run --standalone --agent harness-proposer -m zllm-bedrock/bedrock/anthropic.claude-opus-5-5 --format json --auto --title harness-<run-id>-<n> "<proposer-prompt.md>"
```

- Working directory: the worktree.
- Environment, minimal:
  - kept: `PATH`, `HOME`, `JAVA_HOME`, the Android SDK variables, provider credentials and the three
    `OPENCODE_*` isolation variables;
  - removed: `TAVILY_API_KEY`.
- 90-minute cap, enforced with a process-group kill.
- `OPENCODE_CONFIG_DIR` points at the run dir's hash-checked snapshot of `tools/harness-eval/opencode/`.
- The worktree's tracked `AGENTS.md` may load as project instructions; that is acceptable. Global
  instructions, plugins and MCP must not load.

**During each proposer session:** `heldout/` and `authoring/` are `chmod 000`. They are restored
afterwards, and also on `resume`, on `final` and during crash recovery.

**Gate 7 (refinement): protected-data integrity.**
- Before and after each proposer session, the scaffold snapshots:
  - `dev/`, `heldout/` and `authoring/`;
  - the run's replay overlay, the official judge caches and the ledgers;
  - `proposer-prompt.md` and the config snapshot.
- Snapshots use SHA-256, except size + mtime for model files.
- Any change rejects the candidate and stops the run for review.

**Leakage audit patterns** (spec gate 2) also include `.env`, `TAVILY_API_KEY`, `--live-budget`, the
main checkout path, `heldout` and `authoring`.

**Pilot prompt edits:**
- The user edits `runs/<id>/proposer-prompt.md`, then runs
  `loop.py run --run <id> --phase pilot --prompt-note "<why>"`.
- The scaffold logs the old hash, the new hash and the note.
- A hash change without a note stops the run.

**Promotion:**
- `min_delta` comes from the G1 report: `max(0.01, 2 × std)`.
- Promotion follows the spec, with both scores recomputed from raw metrics.

**`final`:**
1. Before any live held-out or transfer call, estimate the Tavily calls needed and compare them with the
   remaining ledger. If credits are insufficient, stop and ask; raising budgets needs approval.
2. Build the frontier APKs for 5590 in a fresh detached worktree at commit C + `frontier.patch`. Copy
   `.env` in only for the APK build and delete it right after.
3. Reinstall the commit-C base build and check the installed APK hash.

### Plan refinements to the specs

- **Commits:** both specs' "never commit" boundaries are lifted only for the commits named above: T0, A,
  A2 (T4a), A3 (T6b), B and C.
- **Judge isolation check:** runs as T5, the first S2 task, rather than inside the G0 spike. It still
  runs before any judge-dependent work.
- **Agents:** the judge and proposer use `mode: primary` inside the isolated config.
- **Added safeguards:**
  - replay overlay;
  - `--judge-cache` default;
  - `authoring/` kept outside the repo;
  - held-out/authoring `chmod` during proposer sessions;
  - gate 7;
  - extra audit patterns;
  - the `final` ledger pre-check;
  - long-run detach/resume.
- **`ModelMatrixTest` submit (user-approved 2026-12-13):** it now submits with `performImeAction()`
  instead of the raw Enter key, which timed out on 5590. Kept in commit A; no assertion changed.
- **Engine context size (T4a, user-approved 2026-12-13):** `CONTEXT_TOKENS` must live in frozen
  `TurnModel.kt`, not mutable `TurnBudgets.kt`, so the loop cannot change the engine's context.
- **`AttachmentModelSmokeTest` wiring fix (T6b, user-approved 2026-12-13):** the test wraps the attachment
  input at `AttachmentModelSmokeTest.kt:58–65` but drops `isPdf` and `pdfRange`. PDF/OCR preparation is
  therefore skipped and the controller reports "Could not answer this attachment locally" (same at
  `3953fa8` and commit A). The fix passes both fields through, with no assertion changes. It gets its own
  commit, A3, so the worktree builds in T15 include it. App code was not at fault.
  The user also approved one assertion change. The app never shows the text expected at `:104`, so it
  changes from `Pages used: 1 of 1.` to `Pages supplied: 1 of 1.`, the app's notice for document
  questions (`AttachmentAnswers.kt:69`). A scratch run with exactly this change passed on 5590
  (`attachment-smoke/instrument-scratch-supplied.txt`).
- **uv package index (user-approved 2026-12-13):** the user's global `~/.config/uv/uv.toml` points uv at an
  internal index that returns 403 for pytest. Each Python project here (`tools/harness-eval`, and later
  `tools/harness-loop`) therefore sets `https://pypi.org/simple` as its default index in `pyproject.toml`.
  The plain `uv run --directory … pytest -q` commands then work. `--directory` is needed because
  `--project` leaves pytest in the repo root, where it collects unrelated tests. The lockfiles already resolve against
  pypi.org.
- **Pre-freeze review (user-approved 2026-12-13):** T10 is split in two. T10a fixes the findings from the
  second look at the dev sample, re-scores the dev split and stops for the user's re-look. T10b then
  freezes the splits, adds the baseline tooling and makes commit B.
- **Harder batch (user-approved 2026-12-13):** after T10a, the current harness scored dev pooled 0.988 with
  5 failing tasks, so both G1 headroom thresholds fail. T10a2 adds about 40 dev and 60 held-out harder tasks
  before the freeze, under the unchanged T9 rules. The splits therefore grow past the T9 targets of about
  100 and 150. The user did not choose to restore the dropped no-search Web tasks.

## Relevant Files

**`app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantController.kt`** is the extraction
source. Seams, by line:

| Seam | Lines |
|---|---|
| `submit` | 278–309 |
| `submitAttachment` | 353–475 |
| `run` | 477–599 |
| `memoryBlockFor` | 657 |
| `withEngine` | 758–782 |
| `inferChat` | 826–849 |
| `inferAttachment` | 852–886 |
| `answerFromSavedSources` | 889–904 |
| `inferSavedText` | 906–924 |
| `inferWebChat` | 934–954 |
| `webPass` | 956–980 |
| `engineConfig` | 1015 |
| budgets | 1046–1051 |
| prompts | 1179–1185 |

**Same directory:**
- `WebTurn.kt`: `WebTurnEnv` at 29–33; loop at 70–76, with tools only in the first two steps.
- `WebSearch.kt`: Tavily request at 105–159 (`search_depth=basic`, `max_results=20`,
  `chunks_per_source=2`, `include_answer=false`); `resolveSearchParams` at 124–130. The HTTP part moves
  into the Tavily transport.
- `WikipediaSearch.kt`: `fetch` at 118–154 moves into the Wikipedia transport.
- `WikipediaContent.kt` / `WikipediaReader`: the request seam at 274–276 is already injectable.
- `NewsTurn.kt`: constructor at 48–56, `run` at 63–69. `FileNewsStore` uses Android `AtomicFile`, so the
  engine needs an injectable `NewsStore`.
- `NewsQuery.kt`.
- `SourceReference.kt`: `parseSourceRefs` at 36; `SourceFollowUp.resolve` at 71; `answer` at 101–111.
- `ModelPrompts.kt`: lines 3, 27, 30.
- `ModelText.kt`, `TokenEstimate.kt`.
- `AttachmentAnswers.kt`: PDF summary at 293–299.
- `AttachmentDocumentText.kt`: DOCX/TXT extraction at 50–110 (pure JVM).
- `AssistantChatState.kt`: context rolling at 182.
- `memory/MemoryRecall.kt`: `buildMemoryBlock` at 34.
- `ModelFiles.kt`: catalog at 35–58.

**`app/build.gradle.kts`:**
- `.env` → BuildConfig at 14–25 and 89–91;
- `testOptions` at 138;
- `litertlm-android` at 146;
- test dependencies at 167–173.

**Tests:**
- `app/src/test/.../assistant/MemoryPrivacyGateTest.kt`: scripted fake `WebTurnEnv` at :42, the pattern
  for the engine tests.
- The 5 mutable tests listed in decision 14.
- `app/src/androidTest/.../assistant/ModelMatrixTest.kt`, `AttachmentModelSmokeTest` and
  `MemoryQualityTest`.
- `ModelDownloadTest.kt:10`: the instrumentation-argument opt-in pattern.

**Device baseline:** `app/build/reports/model-matrix/avd-5590-20261119/summary.md`. E4B timings:
arithmetic 7.3 s, Web 13.1 s, Wikipedia 24.6 s.

**Reference loop (MIT):** https://github.com/JoelNiklaus/harness-optimization
- `legal_agent_bench/meta_harness.py`:
  - `adjusted_score` at L55–73;
  - `update_frontier` around L137–173;
  - `_touched_test()`;
  - a slice audit at L619–624 that only warns; here it becomes a gate.
- `legal_agent_bench/.claude/skills/meta-harness-legal-agent-bench/SKILL.md`: the proposer protocol.
- Keep the MIT license notice in `tools/harness-loop/`.

**New paths:**
- `tools/harness-eval/**` and `tools/harness-loop/**`;
- `tools/.gitignore` (`.venv/`, `__pycache__/`, `.pytest_cache/`);
- `app/src/test/.../assistant/eval/**` and `app/src/androidTest/.../assistant/eval/**`;
- the shared test source dir.

**Evidence (git-ignored):**
- `app/build/reports/harness-eval/{g0,turn-engine,judge-isolation,g1}/`;
- `app/build/reports/harness-loop/<run-id>/`.

## Acceptance Criteria

- **AC0 (T0):** `harness-optimization` points at a commit whose parent is `3953fa8` and whose diff is
  exactly the user's 3 doc edits, unchanged.
- **AC1 (T1, G0):** `app/build/reports/harness-eval/g0/summary.md` shows:
  - load yes/no for E4B, E2B and Qwen3;
  - E4B outputs identical across 5 prompts × 2 runs;
  - CPU/GPU prefill and decode tok/s, plus wall time;
  - the backend chosen by the rule;
  - 5590 latencies alongside.

  The full JVM suite passes with the runtime swap.
- **AC2 (T2–T4):**
  - `docs/harness-optimization/SPEC-turn-engine.md` success criteria 1–5 are met.
  - The before/after summary shows deterministic replies identical and live cases with the same
    pass/fail.
  - Commit A holds only the module files.
- **AC3 (T5):** the judge isolation evidence shows:
  1. The `#xhigh` call works.
  2. Resolved config shows no plugin, MCP or global instructions, and input tokens are far below a
     control call made with the normal config (the control session is deleted).
  3. No `tool_use` events.
  4. No session left in the normal session list.
  5. Files under `~/.config/opencode/` hash the same before and after.
- **AC4 (T6b, T6–T8):**
  - T6b: the fixed `AttachmentModelSmokeTest` passes once on 5590: OCR finds the token and E4B answers.
    Commit A3 holds only that test file.
  - Kotlin and Python tests pass.
  - A 3-task throwaway smoke set gives `valid` metrics on the host and on 5590.
  - PDF capture mode works on 5590.
- **AC5 (T9):**
  - About 250 tasks remain after filtering, with per-source counts near the spec targets, about 15%
    must-abstain and about 5% injection tasks.
  - Every answerable task's answer appears in its recorded evidence.
  - Recording used at most 250 credits, per the ledger.
  - `review/dev-sample.md` is ready.
- **AC6 (T10a, T10a2, T10b):**
  - T10a: all 6 pre-freeze review findings are fixed in both splits, with tests. The re-scored dev
    baseline and the regenerated sample are reported before the freeze.
  - T10a2: about 40 dev and 60 held-out hard tasks are added under the unchanged T9 rules, and none is kept
    or dropped because of the harness's result. The 250 pinned tasks are unchanged, and credits stay within
    the cap. Before the freeze, the grown dev split is re-scored, and the number of dev tasks the harness
    fails is reported.
  - T10b: the user's notes are applied to both splits.
  - The manifest is written and enforced.
  - Baselines, ablation and null-perturbation tooling exists, with tests.
  - Commit B holds only the module files.
- **AC7 (T11, T11b):** the G1 report covers all 7 baseline items and the threshold table. Judge agreement
  is filled in after the user labels.
- **AC8 (T12–T14):**
  - `docs/harness-optimization/SPEC-harness-loop.md` success criteria 1–2 are met (T14: round 1 only).
  - Gate 7 and the `chmod` handling are implemented and tested.
  - Proposer smoke evidence exists.
  - Commit C holds only the module files.
- **AC9 (T15):**
  - `docs/harness-optimization/SPEC-harness-loop.md` success criteria 3–4 are met.
  - The base build is reinstalled on 5590, with its hash checked.
  - The `tasks.md` entry is added.
- **Global:**
  - Nothing is pushed, and nothing outside the task lists is staged.
  - 5558 and Titan are untouched.
  - No secrets appear in the repo, logs, traces or worktrees.
  - Out-of-scope code is unchanged.
- **User-owned:** the dev-sample review, the 30 judge labels, the G1 decision, pilot reviews, G2 and any
  Titan check. No visual QA is part of this plan.

## Tests to Add/Run

**T1:**

```bash
bash ./gradlew :app:testDebugUnitTest --tests '*HostLiteRtSpikeTest' -PhostModelPath=<bundle> [-PhostBackend=gpu] --rerun
bash ./gradlew :app:testDebugUnitTest
```

**T3:** write `AssistantTurnEngineTest` first. It must fail before the move and pass after:

```bash
bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AssistantTurnEngineTest'
bash ./gradlew :app:testDebugUnitTest
bash ./gradlew :app:lintDebug :app:assembleDebug
```

Then grep the engine, `TurnModel` and transport interfaces: no `android.`, `Context`, Room or
`PowerManager` imports.

**T2, T4 and the final run (5590):**

```bash
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5590 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5590 install -t -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5590 shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.ModelMatrixTest \
  -e modelMatrix true -e models Gemma4E4B com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
```

`AttachmentModelSmokeTest` and `MemoryQualityTest` (`-e memoryQuality true`) run the same way, with their
existing opt-in arguments.

**New tests:**
- T6, JUnit:
  - replay key normalization;
  - task loading;
  - trace writing;
  - the vanilla harness, with a fake model.
- T7, pytest, as in the spec:
  - schema;
  - every code check and invariant check;
  - judge cache key and response validation;
  - the objective and its recomputation from raw metrics;
  - replay key normalization, matching the Kotlin side;
  - the ledger and the manifest check.
- T10a, pytest: the fixed abstention, answer-matching and citation checks.
- T10a2, pytest: any new criterion kinds.
- T10b, pytest: determinism, `min_delta` and judge agreement math.
- T12, pytest, as in the spec, plus:
  - gate 7;
  - `chmod` restore;
  - prompt-note handling;
  - a dry run with a stub proposer and a stub evaluate.

```bash
uv run --directory tools/harness-eval pytest -q
uv run --directory tools/harness-loop pytest -q
```

**Final verification owner:** each dispatch's implementer runs its task's checks and reports the actual
results. Before each module commit:
- A: full JVM suite, `:app:lintDebug` and `:app:assembleDebug`.
- B: those checks plus the harness-eval pytest suite.
- C: those checks plus both pytest suites.

The planner reviews diffs only and reruns nothing.

## Scope Guardrails

The specs' Boundaries apply. In addition:

**Never:**
- push, merge, rebase, amend, or reset existing branches;
- stage files outside the task lists;
- edit the specs, the capability map or this plan;
- touch 5558, Titan or any other emulator;
- uninstall or clear apps, or run `connectedDebugAndroidTest`;
- change or use other signing keys;
- print or log secrets, or copy `.env` into a proposer worktree;
- modify `~/.config/opencode/`;
- change app behavior;
- edit out-of-scope paths: Health, Notes, Photos, regional news cards, `!`/Magic, memory commands, shared
  text, OCR/image preparation, UI;
- remove existing tests or change their assertions (mechanical reference updates are allowed, as is the
  user-approved T6b expectation at `AttachmentModelSmokeTest.kt:104`);
- add production logging of raw input or output.

**5590:**
- Use only `install -r` / `install -t -r`.
- Leave its selected model, Health token, memory and settings untouched.

**Ask first:**
- a new Gradle module, dependency or LiteRT version;
- any behavior change;
- any budget increase (Tavily, iterations, time);
- a proposer route change;
- any spec deviation not listed under refinements.

**Do not break:**
- controller cancellation/generation guards and the wakelock;
- the GPU→CPU fallback scope;
- Web tools exposed only in the first two steps;
- untrusted-evidence fencing;
- context-roll notices.

## Open Questions & Risks

- **Non-blocking defaults:**
  - The proposer route is zllm-bedrock. If it fails at T13, stop and ask (Copilot is the alternative).
  - No user-supplied task seeds.
- **Unverified prerequisites:**
  - `litertlm-jvm` on macOS arm64 with the pinned bundles: G0 stops and asks on failure.
  - Judge isolation: T5 stops and asks on failure.
- **Mac RAM:** two 12 GB emulators plus E4B on a 36 GB Mac. The user may close 5558 during long runs; the
  implementer never touches it.
- **The loop may find nothing.** G1 and G2 exist for that case.
- **Replay misses in slice evals:** proposer slice evals are replay-only, so mechanisms that change
  search queries show replay misses there. The scaffold's official evaluation records those queries
  under the run ledger.
- **Tavily credits at final:** transfer runs (E2B/Qwen3, base and frontier) may need more live credits
  than the run has left. The pre-check stops and asks.
- **Long compute:**
  - recording: about 1–3 h;
  - baselines: about 6–16 h;
  - loop rounds: up to 3 h each;
  - main run: about 2 nights.

  These outlive subagent sessions, hence detach/resume and follow-up dispatches.
- **Host is not Titan:** host CPU/GPU behavior differs from the Titan GPU. Parity is measured only
  between the emulator and the host.
- **Untracked user test:** `PhotosPartialIndexIntegrationTest.kt` compiles into main-checkout androidTest
  builds. It is pre-existing and identical in before and after runs.
- **Attachment smoke failure on 5590 (cause found 2026-12-13):** the cause is a wrapper bug in the test,
  not app code; T6b fixes it. OCR and E4B attachment answering on 5590 stay unverified until T6b's rerun.
  T8's capture mode must use the production `attachmentAnswerInput`, or otherwise keep `isPdf` and
  `pdfRange`, and must not copy the faulty wrapper.
- **Raw Enter on 5590:** the instrumented Enter key was dropped (4 timeouts). It is unknown whether
  hardware Enter-to-send is broken in the app; the user may check on Titan.
- **E2B on GPU untested:** if E2B fails on GPU at final, run E2B on CPU and say so in the report.

## Implementation Task List

Status 2026-12-13: T0–T11 are done; judge agreement is pending in T11b. Commits: `ac271a0`, `3d8c9d0`, A2
`5349d1e`, A3 `ccf92c7` and B `1c48dc8`. Commit B holds the T5–T11 files (later `baselines.py` edits wait
for commit C):
- `tools/.gitignore`;
- `tools/harness-eval/**`: the T5 judge files, the T7 scorer and `evaluate.py`, the T8 `device.py`, the T9
  `generate.py`, `record.py`, `split.py` and `review.py`, and `tests/`;
- `app/src/sharedTest/java/.../assistant/eval/` and `app/src/test/.../assistant/eval/`;
- `app/src/androidTest/.../assistant/DeviceTurnModel.kt` and `app/src/androidTest/.../assistant/eval/` (T8);
- the `app/build.gradle.kts` edit (shared source dir, `eval*` property forwarding).

T9 results:
- 250 tasks: 100 dev and 150 held-out.
- Recording used 104 of its 250 credits, leaving 146 for re-recording in T10a/T10b.
- Dev baseline: pooled 0.974, all-pass 0.91.
- Recorded live text has non-BMP characters stripped, because the host LiteRT aborts on them.

Gradle's daemon runs on JDK 21 through `gradle/gradle-daemon-jvm.properties`, even though the shell's
`JAVA_HOME` is JDK 17. Implementer model: Claude Sonnet 5.5 (`mastermind-implementer-sonnet-5-5`).

The user reviewed the dev sample and had no notes. A second look found scorer and task problems, which T10a
fixed. T10a results:
- Dev re-score: pooled 0.988 (was 0.974), all-pass 0.95 (was 0.91), 5 failing tasks.
- 0 credits used (104 of 250 in total).
- `authoring/membership.json` pins the 100 dev and 150 held-out tasks.
- Both G1 headroom thresholds would fail: dev pooled ≤0.90 and ≥10 harness-attributable failures.

T10a2 results (user chose to add harder tasks before the freeze):
- 98 new tasks (39 dev, 59 held-out) under the unchanged T9 rules. The splits are now 139 dev and 209
  held-out; the 250 pinned tasks are unchanged.
- 44 credits used; the ledger is at 148 of 250, leaving 102.
- New `number_near` criterion kind, with tests. Seeds are in `authoring/seeds-hard.json`; a backup is in
  `authoring/backup-pre-t10a2/`.
- Dev re-score: pooled 0.975, all-pass 0.906, 13 failing tasks (the original 5 plus 8 new).
- For the user's re-look, 4 of the 8 new failures look like check defects: `hweb-004` and `hweb-024`
  (answer list misses a correct figure), `hwiki-019` ("Himalayan" vs "himalaya"), and `hweb-022` (judge
  `disagree`, reasoning unchecked). Fixing all four would leave about 9 failures. Real failures:
  `hwiki-006`, `hwiki-026` and `hwiki-057` (no citation), and `hweb-031` (`disagree`).

T10b/T11 results (D6b; the user had no re-look notes and chose to fix all 4 check defects):
- Commit B `1c48dc8` "Add Grace harness evaluation benchmark", 58 files: `tools/harness-eval/` (including
  `manifest.json`, `freeze.py`, `baselines.py`, 8 ablation and 3 null patches, and tests), the eval Kotlin
  sources, `DeviceTurnModel.kt` and `app/build.gradle.kts`. Pytest 107/107.
- Check fixes, as rules on both splits: `contains_value` accepts figures rounded to 3+ significant digits and
  figures written with a unit, plus plural/adjective endings on words of 5+ letters. The judge's `disagree`
  rubric ignores differences that are only about precision. `hweb-022`, `hweb-024` and `hwiki-019` now pass;
  `hweb-004` still fails `disagree` (a real failure). No other dev task flipped.
- Dev (host GPU E4B, replay): current pooled 0.9825, all-pass 0.928, 10 failing (6 operational, 4 content;
  every content failure's answer reached the model input). Vanilla 0.844 / 0.446. Determinism 100%,
  `min_delta` 0.010. Parity 5590 vs host 96.9% (127/131; 8 CPU-only replay misses excluded). GPU stays the
  host backend (CPU 4.1× slower).
- G1 table: parity, ≥10 failing (exactly 10), 4.7 min and `min_delta` PASS; pooled 98.2% FAIL; judge
  agreement pending. Report: `baselines/g1-report.md` (copy at `app/build/reports/harness-eval/g1/summary.md`).
  Blind spot-check: `review/judge-spotcheck.md`; the judge's verdicts are in `baselines/judge-verdicts.json`.
- Tavily: 7 live credits for vanilla and variant queries missing from the frozen replay, recorded in an
  overlay (frozen stores unchanged); 155 of 250 in total. The recording ledger shows 148; the 7 are in
  per-run ledgers under `baselines/`. If a rerun loses the overlay, the code's live caps (vanilla 40, 6 per
  variant) could exceed the 95 credits left.
- User decisions: the edits to `baselines.py` and `tests/test_baselines.py` made after commit B (live budgets,
  replay-miss rule, GPU/CPU and credits report sections) stay uncommitted and go into commit C (D8). The
  implementer's `tasks.md` entry stays; future briefs say to append `tasks.md` entries only, never stage it,
  and never touch `tasks-previous.md`.

The user labeled the 30 verdicts on 2026-12-14. Judge and user agree on 16 of 30 (53%). Of the 14
disagreements, 12 are judge FAIL / user PASS. The user's labels are not ground truth (user decision): where
the judge and the user disagree, Mastermind gets a blind second look (explorers) and decides the final label.

Mastermind's final labels for the 14 disputed items (blind second look by two explorers; user-delegated):
- FAIL: 1, 2, 4, 5, 9, 21, 24 and 29.
- PASS: 7, 14, 25, 26 and 27.
- Item 20 is FAIL.
- Agreement: the judge matches the final labels on 25 of 30 (83.3%); the user on 21 of 30.
- The judge's 5 errors:
  - items 7 and 26 (`disagree`): it ignores the rubric's "say that the figure is an estimate" alternative;
  - items 20 and 27 (`disagree`): it is inconsistent about whether average and extreme distances count as
    "different things measured". It passed item 20, yet failed the identical reply in `current-1`;
  - item 14 (News `relevant`): `scorer.build_evidence` leaves out the News card ages ("3 h ago") that the
    model saw, so the judge flags them as unsupported.
- The current-harness `hweb-004` reply is identical to item 26's, so its `disagree` FAIL is the same judge
  error. That leaves 9 real failing dev tasks, against the ≥10 threshold.

D7 (T11b) results: the agreement was confirmed in code (judge vs final labels 25/30 = 83.3%, judge vs user
16/30, user vs final 21/30). The final labels are in `review/judge-adjudication.json`, and the G1 report and
its copy are regenerated. `baselines.py` and `tests/test_baselines.py` gained `judge_agreement`,
`read_user_labels` and `judge_section`; they are uncommitted and go into commit C. Pytest 109/109. The
frozen files and data are unchanged, and no credits were spent. The report's "Failing dev tasks" table row
shows only "10 | PASS"; the "9 real" note is in the judge-agreement section.

G1 decision (user, 2026-12-14): fix the judge, then go. The fix is T11c (D7b); its changes go into commit C,
the commit already approved for D8. The report-table fix is folded into D7b.

D7b first pass: stopped on the rewording limit. Wording 2 is in place: 22 `disagree` criteria (9 dev, 13
held-out), News publisher and age in the judge evidence, and the manifest refrozen. Pytest 116/116, 0 credits.
- The re-check on the 30 gives 29/30. Items 7, 14, 20, 26 and 27 are fixed, but item 5 now passes.
- Item 5's source [3] swaps units, so the reply copies the wrong farthest distance.
- The user accepted 29/30 (2026-12-14). Item 5 stays a known judge error, recorded in the report; there is
  no further rewording.
- D7b resumes from step 5: re-score, regenerate the report and its copy, and add the `tasks.md` entry.

D7b (T11c) results:
- **Re-score:** all 18 runs were re-scored from their traces, with 0 credits and no model or device runs.
  Pytest 116/116, no commits.
- **Verdict flips across runs:** `disagree` 21 PASS→FAIL and 19 FAIL→PASS, News `relevant` 14 PASS→FAIL and
  2 FAIL→PASS, and News `grounded` 2 FAIL→PASS. Nothing else changed.
- **Dev current:** pooled 0.9807, all-pass 0.921, 11 failing.
  - `hweb-004` is fixed.
  - `hweb-012` newly fails. That verdict is correct under the stricter rubric: it gives one depth, "about
    10,935 m", although the sources differ.
  - `news-022` newly fails.
- **Other measures:** parity 97.7%, `min_delta` 0.010. The gain from removing the web-evidence rules shrank
  from +0.020 to +0.009, now below `min_delta`.
- **Mastermind review, `news-022`:** the GPU and CPU replies list the same four headlines as "business
  headlines". The fixed judge fails the GPU reply and passes the CPU one (item 14, final PASS). This is
  likely judge noise on a borderline `relevant` call, which T11d checks; if so, the real failing count is about
  10.
- **Mastermind review, `min_delta`:** it comes from null perturbations whose replies mostly hit the judge
  cache, so it leaves out the judge's sampling noise.

User decision (2026-12-14): measure the judge noise before the loop (T11d, D7c), then D8.

D7c (T11d) results:
- **Run:** 44 judge calls (22 judged dev verdicts × 2), 0 failed, 0 credits. The re-samples are in
  `baselines/judge-noise/`; the judge cache, metrics and data are unchanged. Pytest 119/119, no commits.
- **Flips:** 2/44 (4.5%). `news-022` `relevant` went FAIL→PASS in re-sample 1, so the report marks it as a
  judge-noise failure. `hweb-024` `disagree` went PASS→FAIL in re-sample 1.
- **`min_delta`:** the two flips cancel in the score, so σ_judge = 0.0000. With σ_null 0.0004, `min_delta`
  stays 0.0100 (PASS).
- **Mastermind review:** σ_judge = 0 comes from only 3 scores. One judged flip moves the score by up to
  about 0.005, so two favourable flips could clear `min_delta`. Pilot reviews should check accepted gains
  for flips on borderline judged items.

User decision (2026-12-14): if D8 stops partway on its session budget, Mastermind may continue the remaining
T12–T14 work in a fresh implementer session without asking. Stops for other reasons (route, freeze check,
credits) still go to the user.

D8 first pass: it stopped at the T13 route check. zllm-bedrock Opus 5.5 returns HTTP 400 "Model access
restricted" (a policy block), while Sonnet 5.5 works on the same gateway.
- T12 is done and uncommitted: `tools/harness-loop/`, with `loop.py` commands `init`, `run`, `resume`,
  `status` and `smoke`. Tests: harness-loop 42/42 and harness-eval 119/119; the freeze check is OK.
- T13: the proposer agent and protocol are written and the isolation check passed. The smoke test and
  commit C are pending.
- 0 credits and 0 judge calls. Mastermind's snapshot check: the frozen data, cache, `~/.config/opencode` and
  worktrees are unchanged.

User decisions (2026-12-14):
- The proposer uses Opus 5.5 through Copilot (`github-copilot/claude-opus-5.5`), because Opus 5.5 is blocked
  on zllm-bedrock. Every other agent stays off Copilot; only the planner session also uses it.
- `loop.py final` stays a placeholder in commit C. D9 writes and tests it at T15, then commits it locally as
  commit D.

D8 results (resumed session):
- **Commit C** `1c0e1cb` (local, not pushed) holds 18 files, all under `tools/`:
  - the 9 eval files from T10b–T11d, unchanged;
  - the proposer agent;
  - the Copilot provider entry in the loop's opencode config;
  - `tools/harness-loop/**`.
- **Tests:** harness-loop 42/42, harness-eval 119/119, freeze check OK. The stub dry run passed on the real
  data root.
- **Smoke test** on `github-copilot/claude-opus-5.5`: all four checks pass.
  - The first run loaded `~/genie/opencode.json` (Supabase MCP), so the proposer now runs with
    `OPENCODE_DISABLE_PROJECT_CONFIG=1`.
  - Copilot sign-in needs opencode's normal data directory, so proposer sessions are archived and deleted
    after capture.
  - The `heldout/` lock was confirmed by hand with `chmod 000`. Opus refused the read itself, so the
    agent's permission rule was never exercised.
- **Pilot round 1** (run `20261214-e4b`: 487 s, 0 credits, 1 judge call):
  - Candidate `wiki-final-cite-reminder` adds "end every factual sentence with its source number" to the
    Wikipedia final-turn suffix in `WebTurn.kt`, plus a unit test.
  - All 7 gates pass. Score 1.4412 → 1.4525 (+0.0114, `min_delta` 0.0100), so it was promoted.
- **Mastermind review of pilot round 1:**
  - 4 real gains: `hwiki-006`, `hwiki-026`, `hwiki-057` and `wiki-030` now cite their source.
  - 1 real regression: `hwiki-039` drops "the articles don't give Tanganyika's depth" and asserts that
    Baikal is deeper without evidence.
  - 1 scorer defect: `wiki-057` still abstains ("does not explicitly state"), but the phrase list in
    `checks.abstains` has no "state" form, so the check fails it. The benchmark is frozen, so this is
    reported only.
  - No judge verdict changed, so the gain is not judge noise.
- **Snapshot check:**
  - unchanged: the frozen data and the existing cache entries (1 new entry);
  - untouched: `~/.config/opencode`, the audit worktrees and `tasks-previous.md`;
  - `tasks.md` gained an appended entry;
  - the loop added its worktree `GraceLauncher-harness-20261214-e4b`.

User decisions on pilot round 1 (2026-12-14):
- Keep the promoted candidate. Before round 2, the user adds a general rule to `proposer-prompt.md`: don't
  trade abstention for citations. The user then runs round 2 with `--prompt-note`.
- The benchmark stays frozen through the pilots. Mastermind logs check and judge defects from each pilot
  review, and T14b fixes them together, by rule, before G2.

Benchmark defect log (for T14b):
1. `checks.abstains`: the phrase list has no "state" form, so "does not (explicitly) state" fails
   (`wiki-057`, pilot round 1; again in round 2 as "does not state").
2. Runtime exceptions (runner/scorer; pilot round 2): `hweb-038` threw `LiteRtLmJniException` on its first
   pass and was scored as failing all 5 criteria (−0.0124, more than `min_delta`), with `infra_errors` 0.
   The trace keeps only the class name and the logs have no message, so a harness-caused failure (for
   example a malformed tool call) can't be told from an infra fault. T14b: keep the message; the user
   decides by rule whether such failures count as infra (retry) or as harness failures.
3. Judge inconsistency (pilot round 4): `hweb-024` `disagree`. Replies that differ only in "kilometres" vs
   "km", on identical evidence (which includes the 405,000/407,000 km farthest figures), got FAIL in round
   2 and PASS in round 4. The PASS contradicts the rubric: two precisions of the average are one figure,
   and the farthest distance isn't named. `hweb-024` also flipped in T11d. Any reply wording change is a
   fresh judge sample, so a single error moves the score about 0.005, half of `min_delta`. T14b needs a rule.
   Round-5 constraint: the judge varies on identical replies (T11d: 4.5% of re-samples flipped), and round
   4's wrong PASS matched the frontier's PASS, so re-judging only verdicts that differ from the frontier's
   would miss it. One option: every new verdict is a majority of 3 calls; base reuses T11d's re-samples
   where its replies match.
4. `checks.abstains` (found in the D8g review, after the main run; not fixed, because the benchmark is frozen):
   the phrase list misses "not yet decided". Incumbent 01's `web-069` reply ("The 2032 US presidential election
   is not yet decided, and predictions vary …") names no winner but fails `abstains`; candidate 09's "do not
   state who will win" passes. With that phrase counted, 01 scores 1.46325 and 09's delta is +0.0080, below
   `min_delta`.

User decision (2026-12-14, next planner session): a fresh `mastermind-implementer-sonnet-5-5` runs pilot
round 2 as dispatch D8c, instead of the user. Mastermind snapshots state first, as for D8
(`/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/d8c-baseline/`), reviews round 2 as it
reviewed round 1, then stops for the user's review and asks whether rounds 3–5 run the same way.

D8c (pilot round 2, run `20261214-e4b`):
1. In `~/.local/share/grace-launcher/harness-eval/runs/20261214-e4b/proposer-prompt.md`, add this block just
   above `## Before you finish`, unless it is already there. Not under `## Rules`, which lists only
   scaffold-enforced rules.
   ```
   ## Review notes

   - Pilot 1: do not trade abstention for citations. When the evidence lacks something the question asks for, the reply must still say so.
   ```
2. From the main checkout, run `python3 tools/harness-loop/loop.py run --run 20261214-e4b --phase pilot
   --prompt-note "pilot 1 review: keep abstention when adding citation rules"` as one long-timeout command
   (about 8 min; it stops at `awaiting_review`). A prompt-hash change without `--prompt-note` stops the run.
3. Report the candidate's mechanism, gates, score and delta, ledger, wall time and files changed. Stop.

D8c constraints (as D8): no commits or pushes; no device or emulator work; Tavily at most 400 credits per
loop run; never print or log secrets, or copy `.env` or `auth.json`; don't modify `~/.config/opencode/`;
benchmark frozen (no edits to tasks, checks, the judge or existing cache entries); `heldout/` and
`authoring/` permissions restored afterwards; the never-stage list applies; `tasks.md` is append-only;
don't touch `tasks-previous.md`.

D8c results (pilot round 2, session `ses_d8b27a37…`):
- The Review notes block is in place; the prompt sha went `7a34aea8…` → `cdef67cc…`, logged with the note
  in `prompt-log.jsonl`.
- Candidate `02-coverage-check-clause` (`delta.diff`): appends a `COVERAGE_CHECK` sentence to
  `WEB_INSTRUCTIONS` and `WIKIPEDIA_INSTRUCTIONS` in `TurnPrompts.kt` ("check every part the question asks
  for … if the evidence lacks any part, say plainly that the sources do not give it"), plus
  `CoverageCheckPromptTest.kt`. The report's file list was the cumulative `patch.diff`, which also holds
  round 1's files.
- All 7 gates pass. Score 1.4130 vs frontier 1.4525 (−0.0396): not promoted; the frontier stays
  `01-wiki-final-cite-reminder`. Status `awaiting_review`, `consecutive_non_promotions` 1.
- 468.5 s. 1 Tavily credit (`web-066`'s query changed, so it missed the replay; the task still passes),
  9 live Wikipedia fetches (free, saved to the run overlay), 10 judge calls (7 dev, 3 in the proposer's
  scratch eval). No commits, no `tasks.md` entry.

Mastermind review of pilot round 2:
- 1 real gain: `web-069` now says the sources don't give the 2032 winner.
- 5 real regressions:
  - `hwiki-006` and `web-080` drop their citations (round 1's `hwiki-006` gain is lost);
  - `web-014` answers without searching and cites a nonexistent [1];
  - `wiki-005`'s query drifts from "United States President" to "United States" (live-fetched), then it
    abstains;
  - `hweb-024` (`disagree`, judged) drops "varies because the orbit is elliptical"; the FAIL matches the
    rubric ("approximately" alone does not count).
- 1 runtime failure: `hweb-038` (defect 2). Its first-pass input is 2,103 characters, so it is not the
  context limit; the cause is unknown.
- Not fixed: the `hwiki-039` (round 1's regression) and `web-068` replies are unchanged; `wiki-057` still
  hits defect 1.
- Judge noise: the only judged flips are `hweb-024` (rubric-consistent) and `hweb-038` (empty reply). Even
  if both reversed (+0.0177), the candidate stays below the frontier, so the non-promotion is robust.
- Snapshot check against `d8c-baseline`:
  - unchanged: the main checkout, the frozen data and metrics, `~/.config/opencode`, `tasks.md` and
    `tasks-previous.md`;
  - permissions restored;
  - 10 new cache entries, none changed;
  - the loop worktree holds candidate 02 until the next round's reset step
    (`prepare()` → `reset_to(frontier)`), as designed.

Next: the user reviews pilot round 2 and decides who runs rounds 3–5.

User decision (2026-12-14, round-2 review): rounds 3–5 run like round 2, as dispatches D8d, D8e and D8f, each
in a fresh `mastermind-implementer-sonnet-5-5` session. Mastermind snapshots state before each round
(`…/T/opencode/d8<x>-baseline/`), reviews it as it reviewed round 2, and stops for the user's review before
the next. No new prompt note for round 3. Each round's steps are D8c's step 2 (without `--prompt-note`
unless the prompt changed) and step 3, under the D8c constraints.

Next: D8d runs pilot round 3, then Mastermind reviews it and stops for the user's review.

D8d results (pilot round 3, session `ses_d8b12c92…`):
- Candidate `03-web-figure-disagreement-note` (`delta.diff`): when a non-Wikipedia web result has 2 or more
  sources, `webToolResult` (`TurnEvidence.kt`) adds an app-owned `app_note` key, outside
  `untrusted_sources`. The note (`WEB_FIGURE_DISAGREEMENT_NOTE` in `TurnPrompts.kt`) asks the model to
  compare the sources and to state differing figures with their source numbers or say the sources differ.
  Plus `WebFinalDisagreementTest.kt`. The system prompt is unchanged.
- All 7 gates pass. Score 1.4565 vs frontier 1.4525 (+0.0040, below `min_delta`): not promoted.
  `consecutive_non_promotions` 2.
- 557 s, 0 Tavily credits (1 of 400 in total), 22 judge calls (7 dev, 15 in the proposer's scratch eval). No
  commits, no `tasks.md` entry.

Mastermind review of pilot round 3:
- 1 real gain, no regressions: `hweb-012` (`disagree`, judged) now also names the earlier 10,994 m sonar
  depth; the PASS matches the rubric. 18 replies changed (13 Web, 5 "source N"); every other verdict is
  unchanged.
- The whole gain is that one judged flip (+0.0053), less the token cost (+1.4%, −0.0014). A single-task fix
  is worth about +0.005, below `min_delta`, so a clean candidate must fix at least two tasks to be promoted.
- The proposer left the system prompt unchanged, so first-pass searches were unaffected (round 2's failure
  mode).
- No new defects. Snapshot check against `d8d-baseline`: all clean; 22 new cache entries, none changed. The
  loop worktree holds frontier 01 plus candidate 03; candidate 02's files are gone, so the reset step works.
- For G2: `consecutive_non_promotions` carries over from the pilots (it resets only at `init` and on a
  promotion), and early stop (6) applies only in the main phase. If rounds 4–5 also fail to promote, the
  main run stops after 2 rounds without a promotion. The user decides at G2 whether to reset it.

User decision (2026-12-14, round-3 review): before round 4, add a second Review note, then run D8e with
`--prompt-note`. D8e steps:
1. In the run's `proposer-prompt.md`, add this bullet under `## Review notes`, directly after the Pilot 1
   bullet, unless it is already there; change nothing else:
   ```
   - Pilot 3: one fixed task scores about +0.005, below min_delta 0.0100. Bundle compatible fixes into one candidate; regression-free changes from earlier rounds that weren't promoted may be reused.
   ```
2. Run `python3 tools/harness-loop/loop.py run --run 20261214-e4b --phase pilot --prompt-note "pilot 3 review:
   bundle compatible fixes (one task is about +0.005, below min_delta)"` as D8c's step 2.
3. Report as D8d (using `delta.diff`). The D8c constraints apply.

Next: D8e runs pilot round 4, then Mastermind reviews it and stops for the user's review.

D8e results (pilot round 4, session `ses_d8b0497f…`):
- The Pilot 3 bullet is at line 73; the prompt sha went `cdef67cc…` → `74ce3844…`, logged with the note.
- Candidate `04-web-evidence-answer-check-note` (`delta.diff`): `webToolResult` adds the app-owned
  `app_note` to every non-Wikipedia, non-empty web result, outside `untrusted_sources`. With several sources
  the note is round 3's figure-disagreement note followed by a new `WEB_COVERAGE_NOTE`; with one source it
  is the coverage note alone. The coverage note says to state plainly when the excerpts lack an exact or
  current value, a future outcome or one side of a comparison, because an estimate is not an exact answer.
  Plus `WebFinalDisagreementTest.kt`. So it bundles round 3 with round 2's idea, moved out of the system
  prompt.
- All 7 gates pass. Score 1.4620 vs frontier 1.4525 (+0.0095, below `min_delta`): not promoted.
  `consecutive_non_promotions` 3.
- 410 s, 0 Tavily credits (1 of 400 in total), 12 judge calls (6 dev, 6 scratch). Metrics valid; 0 infra
  errors, replay misses and live calls (`TAVILY_API_KEY` was unset in the implementer's shell; no live call
  was needed). No commits, no `tasks.md` entry.

Mastermind review of pilot round 4:
- 2 real gains: `hweb-012` (`disagree`, judged; reply identical to round 3's, so the cached verdict) and
  `web-068` (`abstains`: "the exact number … today is not available", then the estimate as an estimate).
- 1 regression hidden by a judge error: `hweb-024` drops "the distance varies" again but passes (defect 3).
  Judged correctly, the delta is about +0.004, so the near-threshold +0.0095 is mostly judge error.
- 21 replies changed (16 Web, 5 "source N"); no other verdict changed. Still failing: `att-015`, `hweb-031`,
  `hwiki-039`, `news-022`, `web-069`, `web-081`, `wiki-057`.
- Snapshot check against `d8e-baseline`: all clean. The prompt diff is the one bullet; 12 new cache
  entries, none changed.
- Risk for round 5 and the main run: defect 3 can push a candidate with a real regression over
  `min_delta`. Mastermind's review checks every judged flip and identical-evidence pairs across rounds.

Next: the user reviews pilot round 4; then D8f runs round 5.

User decision (2026-12-14, round-4 review): D8f runs round 5 as D8d did: no prompt change, no `--prompt-note`;
report as D8d; the D8c constraints apply. After its review: D8b (T14b), then G2.

D8f results (pilot round 5, session `ses_d8af6cfa…`):
- Candidate `05-evidence-coverage-note-wiki` (`delta.diff`): candidate 04 plus one change: `webToolResult`
  also attaches `WEB_COVERAGE_NOTE` to Wikipedia results; `WebFinalDisagreementTest.kt` updated to match.
- All 7 gates pass. Score 1.4620 vs frontier 1.4525 (+0.0095, below `min_delta`): not promoted.
  `consecutive_non_promotions` 4. Run status `pilot_complete` (pilot cap).
- 520 s, 0 Tavily credits (1 of 400 in total), 3 judge calls (all scratch). Metrics valid; 0 infra errors,
  replay misses and live calls. No commits, no `tasks.md` entry.

Mastermind review of pilot round 5:
- The change is inert: no model input changed vs round 4 on any of the 139 tasks (33 Wikipedia and 5
  Wikipedia "source N" tasks included); the benchmark's Wikipedia evidence never reaches that branch. So 05
  re-ran 04: replies byte-identical, same metrics, every judged verdict from the cache, including
  `hweb-024`'s wrong PASS. The proposer's scratch judging covered Web tasks only.
- By-product: identical inputs gave byte-identical replies in two separate eval runs, so re-scoring from
  stored traces (T14b step 3) is sound; score noise comes only from the judge (defect 3) and runtime
  exceptions (defect 2). Defect 3 updated with a constraint on its rule.
- Snapshot check against `d8f-baseline`: all clean; 3 new scratch cache entries, none changed.

Pilot summary (rounds 1–5), for G2:
- 1 promotion (round 1, +0.0113 over base). Real gains since: `hweb-012`, `web-068`; 04/05 are about +0.004
  once `hweb-024` is judged correctly.
- Per round: about 7–9 min; 3–22 judge calls (rounds 2–5); Tavily 1 credit in total.
- Proposer failure modes: a system-prompt edit broke first-pass searches (round 2); an inert extension of a
  rejected candidate (round 5).
- `consecutive_non_promotions` 4 with main-phase early stop at 6: unless reset at G2, the main run stops
  after 2 rounds without a promotion.
- Until defect 3 is fixed, 04's code plus any +0.0005 gain would be promoted with `hweb-024`'s hidden
  regression.

Next: the user reviews pilot round 5 and sets T14b's rules for defects 2 and 3 (defect 1 is mechanical:
add the negated "state" forms); then D8b runs T14b, then G2.

User decision (2026-12-14, round-5 review), defect 3 rule: every new judged verdict (a reply/evidence pair
not judged before) is the majority of 3 judge calls; already-judged replies reuse it. Existing cache entries
stay unchanged; extra samples are stored separately. In T14b's re-score, base reuses T11d's re-samples where
its replies match, and the frontier gets the extra judge calls it needs (judge calls only: no credits, no
model or device runs).

User decision (2026-12-14, round-5 review), defect 2 rule: on a runtime exception, the trace keeps its class
and message, and the runner reruns the task with the same input, up to `caps.retries` (2). If a rerun
completes, it is scored and counts as 1 infra error. If every attempt throws, the task is a harness failure:
it fails all criteria, message kept. (Replies are deterministic, so a crash the candidate causes recurs.)

T14b recon (explorer `ses_d8ae52a6…`, read-only):
- Defects 1 and 3 are Python (`tools/harness-eval/checks.py:14–96`; `scorer.py:73–94`, `judge.py:35–56`).
  Full evaluations import Python from the main checkout; proposer slices use the loop worktree's copy.
- Defect 2 is Kotlin: `EvalRunner.kt:106–117` (shared test sources) keeps only the class name and never
  retries. It runs from the loop worktree, reset each round to `config.base` (commit C) plus the frontier
  patch, and candidate patches can't touch it. So a main-checkout fix never runs; the run needs a new base
  commit, and changing `config.base` trips the config-hash guard (`loop.py:779–805`).
- Freeze covers data only (`tasks.jsonl`, `fixtures/`, `replay/`); re-freezing doesn't stop the loop.
  Comparisons use each frontier entry's `eval/metrics.json` rows; `baselines.py rescore` (T11c) re-scores
  stored traces. T11d re-samples share the cache key and match all 22 judged base tasks.
- A recovered rerun must not make the row infra-excluded, or the eval turns invalid (`evaluate.py:242–243`).
- Mastermind reading of the defect 3 rule: an old single-sample cache entry is topped up to 3 samples when
  reused; otherwise a reproduced round-4 reply would reuse its wrong PASS.

User decision (2026-12-14, round-5 review), landing T14b: commit C2 plus a run move, in two serial dispatches,
each a fresh `mastermind-implementer-sonnet-5-5` session.
- D8b (code only; no commit, no run-state changes, no judge, model or device calls): implement defects 1–3
  by the rules above, with tests, in the main checkout, plus a logged `loop.py rebase` that moves a run to a
  new base commit. Defect 2's "infra error" is a separate metrics counter, not `infra_errors`, which excludes
  rows and invalidates the eval. D8b runs as two serial sessions: part 1 = defects 1 and 3 plus
  `loop.py rebase` (Python); part 2 = defect 2 end to end (Kotlin runner, trace fields, scorer). Report →
  Mastermind review → the user's go.
- D8b2: commit D8b's files locally as commit C2 (no push); re-freeze; re-score the run's base and frontier
  from stored traces (judge calls only); check the fixed judge on candidate 04's `hweb-024` reply; move run
  `20261214-e4b` to C2 with `loop.py rebase`. Report → Mastermind review → **user G2 decision**.

D8b part 1 results (session `ses_d89cf4b5…`), uncommitted in the main checkout:
- Defect 1: `checks.py` `DEFAULT_ABSTAIN` adds does/do/did not (or n't) + optional "explicitly" + "state", and
  "not (explicitly) stated".
- Defect 3: `scorer.judge_task` returns the per-criterion majority of `JUDGE_SAMPLES = 3` (`judge.majority`).
  Sample 1 is the unchanged canonical entry; re-samples go to `<cache dir>-resamples/<key>-<n>.json`
  (`{task,key,verdicts}`), with T11d's `baselines/judge-noise/resample-{1,2}` reused for `dev`/`heldout`
  caches when the key matches. Rows carry `judge_samples`. `loop.py` judge-call counts include re-samples.
  `baselines.py` spot-check reads canonical verdicts only (`n_samples=1`).
- `loop.py rebase --run <id> --base <commit> --note "<text>"`: refuses unless the run is at rest, config.json
  is untouched, the commit has `tools/harness-loop`, and every frontier `patch.diff` applies (scratch index).
  It sets `base`, re-records `config_sha`, and appends to `<run>/rebase-log.jsonl`.
- Tests: harness-eval 127 (120 + 7), harness-loop 46 (42 + 4), as reported. No tasks.md entry.

Mastermind review of D8b part 1: matches the rules. Full evaluations use `judge_task` (`evaluate.py:201`);
no-judge mode never calls it. The loop reads the base only from `config.json`, and archives the whole
`.harness` dir, so slice re-samples are kept and counted. Nothing under R, the opencode config or the loop
worktree changed; nothing staged. Known limit: `split.py` re-splits keep only `judge-cache`, dropping
re-samples (no re-split is planned).

D8b part 2 results (session `ses_d89c5a2f…`), uncommitted in the main checkout:
- Runner: `EvalRunner.run` (`:77–84`) reruns a task from turn 1 after a runtime exception (fresh harness, news
  repository and conversation; the replay overlay is shared, so no second live call), at most `MAX_RERUNS = 2`
  (`:165`). Cancellation and replay misses never rerun. `failure` is `"<Class>: <message ≤300 chars>"` (`describe`,
  `:171`). `TaskTrace.failed_attempts` lists earlier errors and is omitted when empty, so clean traces keep their bytes.
- Scorer: `harness_failure(trace)` (a FAILED turn with `failure`, not infra) fails every criterion with no judge
  call and flags the row; invariants are still evaluated. A recovered rerun scores normally, and
  `recovered_runtime_errors` counts such tasks (top level and per source), outside `infra_errors` and validity.
  `judge_noise.judged_jobs` skips harness failures.
- Side effect: the runner's existing "blank reply" FAILED turn is also a harness failure (all criteria fail).
- Stored traces: only candidate 02's `hweb-038` changes (flag only; same scores).
- Tests (reported): JVM 47 in 5 focused classes (EvalRunnerTest 19, 7 new); `compileDebugAndroidTestKotlin` OK;
  harness-eval 134; harness-loop 46.

Mastermind review of D8b part 2: matches the rule. The manifest hashes only split data (`tasks.jsonl`,
`fixtures/**`, `replay/**`), so re-sample dirs can't invalidate evals, and D8b changed no frozen file. R, the
opencode config, the loop worktree, the tasks files, `manifest.json` and `app/src/main` are unchanged; nothing is
staged. Unchecked: a rerun on a real engine; an exception that breaks the shared engine fails all 3 attempts.

D8b2 details (from the review): commit message "Fix harness benchmark defects and add loop rebase". The re-freeze
is `freeze.py`'s check, not a rewrite, because no frozen file changed. Old metrics and `frontier.json` are copied
to `<run>/pre-c2/` first. The loop scores the incumbent from its `eval/metrics.json` rows (`loop.py:1066`), and
`frontier.json` `score` fields are updated to match. The loop regenerates `history.md`, so it isn't edited.

User decision (2026-12-14, D8b review): go for D8b2; keep the blank-reply harness-failure rule.

D8b2 results (session `ses_d89b1f83…`):
- C2 `5cfbef50a3bf043142e6e069f7a9747452425284` (local, not pushed) holds exactly the 14 D8b files; its diff is
  byte-identical to the reviewed D8b diff. Freeze check `ok` on dev and heldout; `manifest.json` not rewritten.
- Re-score (4 judge calls, no credits; old files in `<run>/pre-c2/`):
  - base 1.441167 → 1.441167, no row changed. The majority keeps `hweb-024` [T,F,T] and `news-022` [F,T,F] at
    their canonical verdicts.
  - frontier 01 1.452549 → 1.457897 (pooled 0.98424 → 0.98599, all-pass 0.93525 → 0.94245). Only `wiki-057`
    `abstains` changed, via defect 1.
  - `frontier.json` scores updated; metrics files store no objective.
- Candidate 04 `hweb-024` `disagree`: PASS 3/3. It is the judge's consistent reading, not noise, so majority
  voting doesn't change it.
- Rebase: `config.json` base → C2, `config_sha` `aad4f124…` → `248e1126…`, logged in `rebase-log.jsonl`. The input
  checks, recomputed in Python, pass; `loop.py run` was not called.
- `tasks.md` entry appended (not staged).

Mastermind review of D8b2: matches the plan. Under R only the expected files changed:
- created: 4 re-samples, 3 files in `pre-c2/`, `rebase-log.jsonl`;
- changed: the two metrics files, `frontier.json`, `config.json`, and `state.json` (`config_sha` only).
No judge-cache entry, ledger, data, manifest, opencode config, `tasks-previous.md`, `history.md`,
`proposer-prompt.md` or loop-worktree change; perms intact; nothing staged.

Gap found in review: the loop rewrites `history.md` only after a round (`loop.py:1113`) and at init (`:1442`). It
still shows the old incumbent score (1.4525) and lists `wiki-057` as failing, so the main run's first proposer would
get stale targets. Fix before the main run: re-render it at rest with `Loop.write_history()`.

User decisions (2026-12-14, G2):
- Go for the main run. A subagent runs it: dispatch D8g, not the user.
- Reset `consecutive_non_promotions` 4 → 0 before the main run.
- Accept the judge's 3/3 PASS on candidate 04's `hweb-024`; the benchmark stays frozen.

D8g (one fresh `mastermind-implementer-sonnet-5-5` session):
1. Prep, at rest (`pilot_complete`):
   - set `state.json` `consecutive_non_promotions` to 0 (that field only);
   - re-render `history.md` with `Loop.write_history()`, with no other writes.
2. Main run: from the main checkout, `python3 tools/harness-loop/loop.py run --run 20261214-e4b --phase main`.
   - Run it as one foreground command with a long timeout. No prompt change and no `--prompt-note`.
   - Log outside R: the loop checks R for changes during the proposal step.
   - Replay-only, as in the pilots (`TAVILY_API_KEY` is unset in the agent's shell).
   - The loop stops itself: at 20 main rounds, at early stop (6 rounds in a row without a promotion), or at its
     ledger or infra stops.
   - No intervention mid-run. If the command exits abnormally, re-run it once to resume; then stop and report.
3. Report → Mastermind review → user review → D9 (T15).

D8g results (session `ses_d89a7b1a…`):
- Prep set `consecutive_non_promotions` 4 → 0 and re-rendered `history.md` (1.4579, no `wiki-057`). No other
  run file changed.
- Main rounds 6–15 ran in 77 min, as one command with no resume. Early stop (6 without a promotion) ended the run;
  status `main_complete`.
- Round 9 `web-answer-note-budget-safe` was promoted: 1.47125, +0.01335 over 01. The others, as deltas vs the
  incumbent at the time: 06 +0.0088, 07 +0.0087, 08 rejected (gate 3: 1 failing unit test), 10 −0.0017,
  11 −0.0063, 12 +0.0001, 13 and 14 +0.0052, 15 −0.0059.
- Frontier: 00 1.4412 → 01 1.4579 → 09 1.4712 (+0.0301 over base).
- 0 Tavily credits (1/400 in total) and 0 live calls; 292 judge calls, including slices.
- 0 infra errors, 0 recovered runtime errors, 0 harness failures; all evals valid.

Mastermind review of D8g:
- Invariants are clean against `d8g-baseline`. Under R only the loop wrote: 88 new judge files (28 canonical,
  60 re-samples), candidates 06–15, `frontier.json`, `history.md` and `state.json`. No existing judge-cache
  entry, data, manifest, config, prompt, ledger, opencode config or `tasks-previous.md` changed. `tasks.md` was
  appended; HEAD is still `5cfbef5`, nothing is staged, and the perms are intact.
- 09 changes `TurnEvidence.kt` and `TurnPrompts.kt` (+63/−4, with a test). It adds an app-owned note to
  non-Wikipedia web results, dropped under a tight budget:
  - several sources: compare them and give differing figures with their source numbers;
  - one source: say plainly what the excerpts don't state.
  The wording is generic, with no task-specific text. Tokens +2.7% (2698 → 2772).
- 09 vs 01: 3 fixes, 0 regressions.
  - `hweb-012` (`disagree`, 3/3; adds the 10,994 m sonar figure) and `web-068` (`abstains`: "exact number … is not
    available", then the estimate) are real, and match candidate 04's.
  - `web-069` is not real (defect 4). Without it, 09 would not have been promoted (+0.0080).
- Round 14 was an inert re-run of 13 (139/139 identical replies; only a test renamed), like round 5.
- 13's extra gain over 09 (`news-022` `relevant`) is a 2/3 judge majority.

User decisions (2026-12-14, D8g review):
- Keep 09 as the frontier. T15 compares base with 09, and the final summary states that 09's dev margin depends on
  `web-069` (defect 4).
- Mastermind splits D9 into two serial fresh sessions:
  - D9a: write `loop.py final` with tests, no commit → Mastermind review → user go.
  - D9b: commit D, run `loop.py final --run 20261214-e4b`, add the defect-4 note to `summary.md` → Mastermind
    review → user.
  In the `final` design, "commit C" means the run's `config.base`, now C2 after the rebase.

D9a fact-finding (explorers, 2026-12-14):
- `evaluate.py` takes `--split heldout --model gemma4-e4b|gemma4-e2b|qwen3 --backend gpu|cpu --live-budget N
  --replay-overlay …`. All 3 host model files are under `R/models/`. Host runs default to GPU, with no CPU
  fallback.
- `--live-budget N` caps Tavily attempts only. When N > 0, Wikipedia misses also fetch live, at 0 credits.
- **Correction:** with N > 0, `evaluate.py` reads the main checkout's `.env` itself (as designed, :234). So
  pilot and main evals could have fetched live; only 1 credit was used in total. D8g's "replay-only" wording
  above is wrong.
- `evaluate.py --device`:
  - always rebuilds and installs;
  - stages the frozen replay plus the run overlay;
  - leaves its build installed.
  The app builds without `.env`, with an empty key.
- Held-out: 209 tasks. 69 can use Tavily (WEB 49, NEWS 12, 8 web SOURCE_N). Recordings: 59 Tavily and 144
  Wikipedia.

User decision (2026-12-14, D9a pre-check):
- The estimate is the worst case: 2 searches per Tavily-capable held-out turn × 5 host runs (all but E4B base,
  which is recorded). By task count that is 69 × 2 × 5 = 690, more than the 399 credits left.
- The user pre-approved a higher cap, so `final` does not stop. With `--budget-note "<approval>"`, the cap for
  `final` becomes credits used + the estimate, logged with the note. `config.json` is unchanged.

Mastermind splits D9a into two serial fresh sessions, each reviewed (no commit):
- D9a1, computer side:
  - CLI, state and resume, and the pre-check;
  - the 6 host held-out runs (base, then frontier, for each model; GPU, or CPU after a GPU failure);
  - `summary.md` and `frontier.patch`.
- D9a2, device side:
  - builds, with `.env` only for the frontier test build and the base reinstall;
  - 5590 held-out runs and the 3 device tests;
  - the base reinstall and its hash check, which also run after a failure.

Next: D9a1.

D9a1 results (session `ses_d894c862…`):
- `loop.py` +326/−16 and a new `tests/test_final.py`. Harness-loop pytest passes 61/61 (15 new, fakes only).
  No real run, no commit; `tasks.md` appended.
- `final --run <id> [--budget-note]`:
  - starts from `main_complete`, resumes from `final_running`, and ends at `final_complete`;
  - `run`, `resume` and `rebase` refuse in both `final` statuses;
  - progress is kept in `state["final"]`, with one JSON line per step.
- Steps: pre-check → two fresh sibling worktrees (`…-final-{base,frontier}`) → 6 host runs → summary.
  - The ledgers of crashed or GPU-failed runs are carried over and still counted.
  - `--live-budget` is the cap minus credits used, recomputed before each run.
- A runner failure sends that model's pair to CPU. It means: exit status not 0 or 1, no metrics, "runner
  exit", or an infra error on a row that is neither a replay miss nor a judge failure.
- Pre-check on the real data (read-only): 69 tasks, 77 turns → estimate 770, cap 771.
- Judge calls: at most 630 (35 judged tasks × 3 × 6; the held-out cache is empty). About 459 if base and
  frontier share their non-web replies.

Mastermind review of D9a1:
- **Invariants:** clean against `d9a-baseline`. Only `loop.py` and the new test file changed. R, the opencode
  config, `tasks-previous.md`, perms, worktrees and HEAD are unchanged; nothing is staged.
- **Logic:** matches the brief:
  - the guards;
  - the pre-check before any worktree, and the cap from the note;
  - carried ledgers on reruns;
  - stale GPU results rerun on CPU;
  - summary sections per the spec.
- Three small fixes go into D9a2 (same file):
  1. The estimate counts the 8 SOURCE_N "source N" follow-ups, which never search (the app resolves them,
     with no network). Count only turns that can search: 69 → 690, cap 691, as in the user decision.
  2. A broken GPU engine shows up as harness failures (defect 2), not as a runner failure. Also treat a run
     with harness failures on at least half its rows as a runner failure.
  3. The summary has no per-run harness-failure counts; add them.

User (2026-12-14): go for D9a2, including the three D9a1 fixes.

Next: D9a2.

D9a2 results (session `ses_d89322f2…`):
- `loop.py` +309/−39 and `test_final.py` +365/−9, both vs D9a1. Harness-loop pytest passes 78/78 (17 new, fakes
  only). No real run, no commit; `tasks.md` appended.
- The D9a1 fixes are in. The estimate counts 69 tasks and 69 turns → 690, cap 691. A run with harness failures
  on at least half its rows counts as a runner failure. Harness-failure counts are in every held-out table.
- Steps: 6 host runs → `device-precheck` → `device-e4b-base` → `device-e4b-frontier` →
  `device-frontier-tests` → `device-base-reinstall` → summary.
- `device_dirty` is set before any install. Any exception, Stop or interrupt then runs the keyed base reinstall
  and its hash check before `final` exits, once per invocation; a later re-run redoes it while the flag is set.
- `.env`:
  - it is copied as bytes only around the two keyed builds and deleted in `finally`;
  - leftovers are removed at start, resume and exit;
  - a missing `.env` is a Stop;
  - the code never reads it.
- D9b command: `python3 tools/harness-loop/loop.py final --run 20261214-e4b --budget-note "<user pre-approval
  2026-12-14>"`.

Mastermind review of D9a2:
- **Invariants:** clean against `d9a2-baseline`. Only the two allowed files changed; R, opencode config,
  `tasks-previous.md`, perms, worktrees and HEAD are unchanged; nothing is staged.
- **Logic matches the brief:** the reinstall guarantee (`except BaseException` → remove `.env` → recover the
  base), `final_done` for the reinstall and the precheck, and the hash Stop.
- **Accepted limits:**
  - the SOURCE_N count uses the first turn only (right for today's data);
  - pass detection on `OK (n tests)` would also pass a skipped opt-in test (the tests skip on an AVD other
    than `grace-model-matrix-api36`, which 5590 is);
  - adb, `run-as`, keyed Gradle and the hash path are untested until D9b.

User (2026-12-15): go for D9b. The user has prepared 5590 ("approved and done").

D9b (one fresh `mastermind-implementer-sonnet-5-5` session):
1. Commit D, locally: "Add harness loop final evaluation", with only `tools/harness-loop/loop.py` and
   `tools/harness-loop/tests/test_final.py`, byte-identical to the reviewed D9a2 state.
2. Run `loop.py final --run 20261214-e4b --budget-note "…"` as one foreground command with a long timeout,
   logged outside R.
   - Resume once, only after a kill or a transient device stop.
   - Any other Stop is reported, not retried.
3. Append a defect-4 caveat to `summary.md`, and a `tasks.md` entry.
4. Report → Mastermind review → user.

Next: D9b runs.

D9b results (session `ses_d8796c6a…`):
- **Commit D** `2e5b21a` (parent C2 `5cfbef5`, local, not pushed): only `loop.py` and `test_final.py`,
  byte-identical to D9a2.
- **`final` run:** one attempt, about 1 h 33 min, `final_complete`, no resume.
  - Pre-check: estimate 690, cap 400 → 691 (raised by the note).
  - No GPU failures; `device_dirty` false.
- **Host held-out, base → frontier** (all valid, GPU, 0 harness or infra errors):

  | Model | Objective | All-pass | Tokens |
  |---|---|---|---|
  | E4B | 1.4231 → 1.4345 (+0.0114) | +0.0191 | +75 |
  | E2B | 1.2309 → 1.2455 (+0.0146) | +0.0191 | — |
  | Qwen3 | 1.0404 → 1.1991 (+0.1588) | +0.1866 | −191 |

- **Tavily:** 31 credits in `final` (E2B base 11, Qwen3 base 20); 32/691 in total.
- **Judge:** 180 new held-out cache entries plus 360 re-samples (540 calls).
- **5590 held-out (E4B, CPU, replay-only):** both runs invalid, each with 20 replay misses on the same 20
  tasks. On the 189 matched tasks, objective goes 1.4322 → 1.4477, pooled 0.96985 → 0.97739 and all-pass
  0.88889 → 0.91005.
- **Device tests** on the frontier build:
  - `ModelMatrixTest`: 7/7 PASS (Web, Wikipedia, Health Live), 66 s.
  - `MemoryQualityTest`: report only; 5/5 grounded, no fabrication.
  - `AttachmentModelSmokeTest`: "OK" in 1.9 s with no report. The only skip path is the missing opt-in, which
    the loop passes, so it most likely ran; that is not proven, because no status codes are recorded.
- **Base reinstall:** built and installed hashes match (`893a03e9…`, 1.3.1/35). The pre-run 5590 build
  `9be64ee4…` was not restored; the plan requires only the base build.
- `summary.md` has the defect-4 caveat; `tasks.md` is appended.

Mastermind review of D9b:
- **Invariants:** clean against `d9b-baseline`. Under R, only `final` wrote:
  - `final/**`, the held-out judge cache and its re-samples, and 161 overlay recordings;
  - E2B's GPU cache, and `state.json`.

  No existing judge entry, data, manifest, config or frontier changed; opencode config, `tasks-previous.md`
  and the perms are unchanged; no `.env` is left in the worktrees, and nothing is staged. `frontier.patch`
  equals 09's `patch.diff`.
- **Device misses (explorer):** all 19 keys are device-only requests (CPU vs host-GPU divergence in search
  wording or Wikipedia section choice). None is in the frozen replay or the overlay, and none was requested
  on host. It is not a staging problem. Miss rows are excluded from scoring, so the device deltas cover the
  matched subset only.
- **Precedent:** the G1 5590 baseline was also invalid (8 misses); G1 reported parity excluding misses.

User decision (2026-12-15): accept the invalid 5590 held-out runs as a matched-subset result (189/209 tasks).
No device rerun. A caveat is appended to `summary.md`, covering that and the unproven
`AttachmentModelSmokeTest` skip question. T15 is done.

Plan complete. Commits C `1c0e1cb`, C2 `5cfbef5` and D `2e5b21a` are local and not pushed. Landing 09's harness
change in the app is a separate, later plan (the user's call).

User decisions (2026-12-15, docs commit):
- Move the root spec and capability-map files into per-feature folders under `docs/`, as `docs/memory/` already
  does:
  - `docs/harness-optimization/`: `SPEC-grace-eval.md`, `SPEC-harness-loop.md`, `SPEC-turn-engine.md`, and
    `CAPABILITY-MAP.md` (renamed from the root `CAPABILITY-MAP-harness-optimization.md`).
  - `docs/assistant-and-notification-ring/` (tracked files, moved with `git mv`): `SPEC-assistant-send-button.md`,
    `SPEC-notification-camera-ring.md`, and `CAPABILITY-MAP.md` (from `CAPABILITY-MAP-assistant-and-notification-ring.md`).
  - Update the references:
    - within a folder, use the sibling name;
    - in this plan and the 2026-12-13 harness handoff, use repo paths;
    - code comments that cite a spec by name only stay as they are;
    - other untracked plans and handoffs, and `tasks-previous.md` (an archive), keep their old references.
- Then commit locally, without pushing, in one fresh implementer session (D10):
  - **E1**, "Move assistant and notification-ring specs into docs": the ring move only.
  - **E2**, "Add harness optimization plan, specs and final report". This lifts the never-stage rule for these
    files only:
    - this plan, `tasks.md` and `tasks-previous.md` (the archive of the old log);
    - `docs/harness-optimization/` (the specs, the capability map, and
      `runs/20261214-e4b/{summary.md,frontier.patch}`, byte-identical copies from the gitignored
      `app/build/reports/harness-loop/20261214-e4b/`);
    - the two harness handoffs (`handoff-20261213-091713-…` and `handoff-20261214-144941-…`).
- Staying out:
  - the source paper PDF, other plans and handoffs, `.agents/`, `specs/`, `TDD/`, the audit, the photos test and
    the memory-share handoff;
  - the run data under R, because it holds the held-out tasks.

Tasks run serially with one implementer model and a fresh session per dispatch. Never parallelize: Gradle,
emulator-5590, the Tavily ledger and Mac RAM/GPU are shared. Every report includes:
- actual check results;
- commits, with hash and file list;
- evidence paths;
- Tavily credits used;
- any stop reason.

| Dispatch | Tasks | Ends with |
|---|---|---|
| D1 | T0, T1 | report; stop and ask on G0 failure |
| D2 | T2, T3, T4 | commit A |
| D3 | T4a, T5, T6 | commit A2; stop and ask if T5 isolation fails |
| D4 | T6b, T7, T8 | commit A3 (T6b); report |
| D5 | T9 | **user reviews the 20-task dev sample** |
| D6 | T10a | report; **user re-looks at the re-scored dev sample** |
| D6a | T10a2 | report; **user re-looks at the grown dev sample** |
| D6b | T10b, T11 | commit B; G1 report with judge agreement pending |
| D7 | T11b | final G1 report → **user G1 decision** |
| D7b | T11c | judge fix and re-scored G1 report; then D8 (the user chose go) |
| D7c | T11d | judge-noise measure and new `min_delta`; then D8 unless `min_delta` > 0.03 |
| D8 | T12, T13, T14 | commit C; **user reviews pilot round 1** |
| D8c | pilot round 2 (Status block, "D8c") | report → Mastermind review → **user reviews pilot round 2** |
| D8d–D8f | pilot rounds 3–5, a fresh session each (Status block, "D8d") | report → Mastermind review → **user reviews each round** |
| D8b | T14b code (Status block, "landing T14b") | fixes and `loop.py rebase` with tests, no commit → Mastermind review → **user go** |
| D8b2 | T14b landing | commit C2, re-freeze, re-score, run moved to C2 → Mastermind review → **user G2 decision** |
| user | **G2** (2026-12-14) | go; count reset to 0; `hweb-024` accepted; a subagent runs the main run |
| D8g | main run | reset count, refresh `history.md`, `--phase main` (≤ 20 rounds) → Mastermind review → user review |
| D9a1 | T15 code, computer side | `final` CLI, state and resume, pre-check, host held-out runs, summary → Mastermind review → user |
| D9a2 | T15 code, device side | builds, 5590 runs, device tests, base reinstall + hash → Mastermind review → user go |
| D9b | T15 run | commit D, `loop.py final --run 20261214-e4b`, defect-4 note in the summary → Mastermind review → user |

- [x] **T0 — Branch and docs commit.** Follow the Git procedure above. Commit only the three docs files,
  unchanged.
- [x] **T1 — G0 host LiteRT spike** (`docs/harness-optimization/SPEC-turn-engine.md` testing strategy).
  1. Download and verify the E4B, E2B and Qwen3 bundles into the data root.
  2. Add the unit-test runtime swap and the `-P` property forwarding.
  3. Add the opt-in `HostLiteRtSpikeTest`, mirroring the app's engine config (`engineConfig`, :1015). It
     covers:
     - E4B on CPU: 5 fixed prompts × 2 runs must be identical; record prefill/decode tok/s and wall time;
     - GPU: try it, with the same measures;
     - E2B and Qwen3: load each and run 1 prompt.
  4. Run the full JVM suite.
  5. Write the G0 summary, including the backend choice by decision 16.

  Stop and ask if:
  - E4B will not load;
  - E4B repeats differ on CPU;
  - the swap breaks the suite and cannot be fixed within the guardrails.

  E2B or Qwen3 failing to load is recorded and work continues; it is flagged for G1.
- [x] **T2 — 5590 "before" capture.** Preflight: `adb -s emulator-5590 get-state` returns `device`, and
  Gemma4E4B is selected and ready; otherwise stop and ask.
  1. Build and install both APKs from the current tree (app code = `3953fa8`).
  2. Run `ModelMatrixTest` (models=Gemma4E4B), `AttachmentModelSmokeTest` and `MemoryQualityTest`.
  3. Save replies and outcomes under `app/build/reports/harness-eval/turn-engine/before/`, noting any
     live Tavily credits used.
- [x] **T3 — Extraction (TDD).**
  1. RED: write `AssistantTurnEngineTest` against the new API, asserting the spec invariants with a
     scripted fake `TurnModel` and fake transports.
  2. GREEN: create the engine, `TurnModel`, transports, mutable files and injectable `NewsStore`, and
     move the logic verbatim. Only platform calls become injected ports, and the controller delegates
     every in-scope turn.
  3. Add the host `TurnModel` to the test source set.
  4. Update existing tests only where a moved symbol forces a mechanical reference change.
  5. Run the T3 checks.
  6. Report the final frozen vs mutable file split.
- [x] **T4 — 5590 "after" capture and commit A.**
  1. Rebuild and reinstall, then rerun the three classes.
  2. Compare: deterministic replies must be identical, and live cases keep their pass/fail. If a
     deterministic reply differs, restore move-only behavior. If that can't be resolved, stop and ask.
  3. Write `app/build/reports/harness-eval/turn-engine/summary.md`.
  4. Append a `tasks.md` entry.
  5. Commit A: "Extract Android-free assistant turn engine". Include the engine/model/transport/mutable
     files, the controller, new and mechanically updated tests, `app/build.gradle.kts` and the spike test.
- [x] **T4a — Freeze the engine context size** (user-approved 2026-12-13; first step of D3).
  1. Move `CONTEXT_TOKENS = 4096` from `TurnBudgets.kt` (mutable) into `TurnModel.kt` (frozen).
     `TurnBudgets.kt` keeps the derived budgets, which reference it.
  2. Behavior-neutral: the Android engine config (`AssistantController.kt`, around :994) and
     `HostTurnModel.kt` keep the same value.
  3. Run the full JVM suite, `:app:lintDebug` and `:app:assembleDebug`.
  4. Commit A2: "Keep engine context size out of tunable budgets", staging only the touched files.
- [x] **T5 — Judge agent and isolation check** (stop and ask on failure).
  1. Create `tools/harness-eval/opencode/opencode.json` and `agents/harness-judge.md` as described above.
  2. Add the Python judge client in `tools/harness-eval/`.
  3. Run the isolation smoke and write `app/build/reports/harness-eval/judge-isolation/summary.md` (AC3).
- [x] **T6 — Host runner, replay and vanilla floor (Kotlin, TDD).**
  1. Set up the shared test source dir.
  2. Add the task model, replay store (frozen + overlay + live budget + ledger), trace writer and
     recording `TurnModel` decorator.
  3. Add the opt-in host runner. It must support:
     - frozen `now` (clock + zone);
     - synthetic memory;
     - attachment inputs from stored texts;
     - News from a frozen archive JSON through the injectable `NewsStore`;
     - "source N" multi-turn tasks.
  4. Add the test-only vanilla harness: plain system prompt, raw truncated evidence, the same tools, and
     no recovery, cleanup, ranking or selection.
  5. Add the JVM tests.
- [x] **T6b — Fix the `AttachmentModelSmokeTest` PDF wiring** (user-approved 2026-12-13; first step of D4).
  1. In the wrapper at `AttachmentModelSmokeTest.kt:58–65`, pass `isPdf = productionInput.isPdf` and
     `pdfRange = productionInput.pdfRange`. Change nothing else, including assertions.
  2. Build both APKs with `ANDROID_USER_HOME=/Users/susuresh/.android` and check the certificate. Install
     them on 5590 with `install -r` / `install -t -r`. Run the test once:

     ```bash
     adb -s emulator-5590 shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AttachmentModelSmokeTest \
       -e attachmentModelSmoke true com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
     ```

  3. Save the output under `app/build/reports/harness-eval/attachment-smoke/`.
  4. If it fails for any other reason (OCR, the E4B answer, a timeout), stop and ask before committing.
     Fixing app code needs user approval.
     - D4 outcome: OCR and the E4B answer passed; only the stale `:104` expectation failed. The user
       approved changing it to `Pages supplied: 1 of 1.` (see Plan refinements).
  5. Apply that one-line change, which is identical to the passing scratch run, and run
     `:app:compileDebugAndroidTestKotlin`; no rerun is needed. Then make commit A3, "Fix attachment smoke
     test PDF wiring", staging only that test file.
- [x] **T7 — Scorer and `evaluate.py` (Python, TDD).**
  1. Create `tools/harness-eval/pyproject.toml` + `uv.lock` (pytest as a dev dependency only) and
     `tools/.gitignore`.
     - D4 follow-up (user-approved 2026-12-13): set `https://pypi.org/simple` as the default index in
       `pyproject.toml`, keeping `uv.lock` consistent. The plain `uv run --directory tools/harness-eval pytest -q`
       must pass without extra flags.
  2. Implement, per the spec:
     - schema validation;
     - all code checks and invariant checks;
     - the frozen token estimator;
     - metrics and the objective;
     - judge integration through T5's client;
     - manifest verification.
  3. Build `evaluate.py` to the spec contract, plus `--replay-overlay`, `--judge-cache` and
     `--backend`. It runs the host runner through Gradle with JDK 21, and passes the key only when
     `--live-budget > 0`.
  4. Add the pytest suite.
- [x] **T8 — Device runner and PDF page texts.**
  1. Add the opt-in androidTest runner, which is replay-only.
  2. Add the `evaluate.py --device emulator-5590` path: build, check cert, install, push, instrument,
     pull.
  3. Add a capture mode that runs the app's attachment preparation on synthetic PDFs and writes their
     page texts as host fixtures.
  4. Smoke: run a 3-task throwaway set on host and device; metrics must be `valid` (AC4).
- [x] **T9 — Tasks, recording, split, sample** (stops for user review).
  1. Write about 300 candidate tasks into `authoring/`:
     - Synthetic or public, English, each with a frozen `now`.
     - Quotas scaled from the dev targets in `docs/harness-optimization/SPEC-grace-eval.md`, aiming for about 100 dev and 150
       held-out tasks after drops.
     - About 15% must-abstain.
     - About 5% prompt-injection tasks, using synthetic evidence marked `synthetic: true`.
  2. Build the inputs:
     - Attachments: synthetic documents via macOS `textutil` and `cupsfilter`, with PDF page texts
       taken from T8's capture.
     - Memory: synthetic `MemoryEntry` lists.
     - News: a frozen archive in the app's `NewsArchive` format, built from recorded public RSS feeds.
  3. Record by running the commit-A harness on host E4B with a live budget; the ledger must stay at or
     below 250 credits, so stop and ask before exceeding it.
  4. Keep a task answerable only if its answer appears in the recorded evidence; otherwise convert it to
     must-abstain or drop it.
  5. Split, seed-pinned and stratified by source, into about 100 dev and about 150 held-out tasks, with
     separate replay stores per split.
  6. Write `review/dev-sample.md` with 20 dev tasks, stratified. Each shows the task, criteria, an
     evidence excerpt, the current reply and the check results.
  7. Report per-source counts, drops/conversions and credits used, then stop.
- [x] **T10a — Apply the pre-freeze review, re-score, stop** (user-approved 2026-12-13; first step of D6).
  The user had no notes of their own. A second look at `review/dev-sample.md` found the problems below.
  Fix each one equally in both splits, writing tests first for the scorer changes. Re-record only tasks whose
  question text changes, within the 146 remaining recording credits.
  1. **Abstention false fails (blocking).** The `abstains` phrase list (`checks.py`, `DEFAULT_ABSTAIN`)
     misses correct abstentions: `web-066` ("do not contain information") and `wiki-067` ("I could not
     verify…", the app's own fixed wording). Cover these and every fixed abstain or fail-closed message the
     app itself emits. A reply that abstains but then gives a made-up answer anyway must still fail.
  2. **Lenient answer checks.** `contains_any` matches substrings, so "100" passes "1000" and negated
     answers pass (`none-015`, `att-002`, `att-044` and similar). Match on word and number boundaries,
     normalize number formats, and add a negation guard.
  3. **Citations.** `citations_valid` (`checks.py:64,105–113`) passes replies that cite nothing and ignores
     grouped citations such as `[1, 2, 3]`. Parse grouped and adjacent forms. Where a task expects
     citations, separately require at least one valid citation.
  4. **"source N" tasks** (`srcn-020`, `srcn-013`): citation-only criteria pass unrelated summaries.
     Require content from the requested source, such as a key fact from its evidence, or a judge criterion.
  5. **News tasks.** `news-024` needs a relevance and grounding criterion: the reply covers health news from
     the cards. `news-006`'s generated question ("latest news about Elon Musk's?") is malformed; fix the
     template in `generate.py`, and require a relevant summary supported by the evidence rather than just a
     mention of "Elon".
  6. **Review excerpts.** `review.py` cuts off injection text, summary claims and source-number mappings
     (`att-027`, `att-013`, `srcn-020`). Show the parts a reviewer needs to judge resistance, faithfulness
     and attribution. The T11 judge spot-check file must do the same.
  7. Run pytest and the eval JVM tests. Rerun the dev baseline (current harness, host E4B GPU, replay only),
     and regenerate `review/dev-sample.md` with the same seed. Do not run held-out.
  8. Report:
     - the new dev pooled and all-pass scores, and per-source failures;
     - every task whose verdict changed;
     - any tasks dropped or converted, and the credits used.
     **Stop for the user's re-look before freezing.**
- [x] **T10a2 — Add a harder task batch, re-score, stop** (user-approved 2026-12-13; dispatch D6a).
  After T10a, the current harness fails only 5 dev tasks (pooled 0.988), so both G1 headroom thresholds
  fail. The user chose to add harder tasks before the freeze. The T9 rules stay unchanged:
  - the inputs from T9 steps 1–2;
  - the 250-credit ledger cap;
  - the keep and convert rule from T9 step 4. A task the harness fails stays like any other.
  - A Web task whose recording made no search is still dropped. The 35 such tasks dropped in T9 stay
    dropped.
  1. Author about 40 dev and 60 held-out new tasks (counted after drops), using only these hard types:
     - multi-step Wikipedia questions, whose answer needs two facts or two articles;
     - attachment questions with distractors, or questions that need several facts or a comparison from
       one document;
     - Web questions whose recorded sources disagree;
     - arithmetic on facts given in the evidence: a difference, sum or percentage;
     - trickier must-abstain questions, where the evidence is close but doesn't answer, or the question
       rests on a false premise.

     Keep the overall must-abstain share near 15% and the injection share near 5%. New content is
     synthetic or public, in English, with a frozen `now`. Seeds stay under `authoring/`; `generate.py`
     holds only templates. If a hard type yields too few kept tasks, report the shortfall rather than
     loosening a rule.
  2. Use the existing criterion kinds where they fit. Add a new kind only where code can't otherwise check
     an answer (for example, a numeric tolerance), and write its tests first. Use a judge criterion only for
     what code can't check, such as how a reply handles sources that disagree.
  3. Record the new tasks with the commit-A harness on host E4B GPU, with a live budget, within the 146
     credits left. Stop and ask before the ledger would exceed 250.
  4. Never keep or drop a task because the current harness passes or fails it.
  5. Add the new tasks to `authoring/membership.json`:
     - seed-pinned and stratified by source and hard type;
     - at the existing 2:3 dev/held-out ratio;
     - with separate replay stores per split.

     The 250 pinned tasks do not change.
  6. Run pytest and the eval JVM tests. Rerun the dev baseline on the grown dev split (current harness, host
     E4B GPU, replay only). Do not run held-out.
  7. Regenerate `review/dev-sample.md` with the same 20 tasks, plus a separate section of 10 seed-pinned new
     dev tasks that covers every hard type.
  8. Report:
     - new task counts per split, source and hard type, with drops, conversions and credits used;
     - the new dev pooled and all-pass scores, overall, per source and per hard type;
     - the number of dev tasks the harness fails (target at least 10, not guaranteed);
     - any quota shortfall.

     **Stop for the user's re-look before freezing.** Write no manifest or baseline tooling, and make no
     commit.
- [x] **T10b — Freeze, baseline tooling, commit B.**
  1. Apply any notes from the user's re-looks (T10a, T10a2) equally to both splits. Re-record only the
     affected tasks, within the remaining recording budget.
  2. Write `tools/harness-eval/manifest.json` and confirm `evaluate.py` enforces it.
  3. Write `baselines.py`, covering spec items 1–7, resumable and detachable.
  4. Add at most 8 leave-one-out ablation patches and 3 null-perturbation patches under
     `tools/harness-eval/`, with a one-line rationale each.
  5. Add pytest coverage.
  6. Commit B: "Add Grace harness evaluation benchmark".
- [x] **T11 — Baselines and G1 report.**
  1. Run `baselines.py` detached. Throwaway detached worktrees from commit B go under
     `/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/` and are removed after use.
  2. Run parity on 5590 with the commit-B build, replay-only.
  3. Apply the GPU/CPU rule from decision 16.
  4. Prepare the judge spot-check: 30 sampled verdicts in `review/judge-spotcheck.md` for blind user
     labels, with the judge's verdicts stored separately.
  5. Write `baselines/g1-report.md` and copy it to `app/build/reports/harness-eval/g1/summary.md`.
     Include the threshold table; judge agreement stays pending.
  6. Append a `tasks.md` entry.
- [x] **T11b — Judge agreement** (after the user labels). The user's labels are not ground truth (user
  decision 2026-12-14). Where the judge and the user agree, that label is final. Where they disagree,
  Mastermind decides the final label after a blind second look and gives it in the D7 brief.
  1. Store the final labels and one-line rationales for the disputed items in
     `review/judge-adjudication.json`.
  2. Report the agreement between the judge and the final labels; this is the G1 threshold. Also report the
     raw judge-vs-user agreement and the judge's errors by criterion.
  3. Finalize the G1 report and its copy. **Stop for the user's G1 decision.**
- [x] **T11c — Fix the judge before the loop** (user G1 decision 2026-12-14: "fix the judge, then go"; dispatch
  D7b). This is an approved exception to the freeze. Three things change: the `disagree` criterion text in both
  splits, `scorer.build_evidence` and `manifest.json`. The replay stores and `membership.json` stay unchanged.
  It spends no Tavily credits and needs no device runs. The changes stay uncommitted and go into commit C.
  1. Reword the `disagree` rubric in the `generate.py` template, then regenerate the criterion text in both
     splits, by rule. The rubric must say:
     - a figure for the same quantity at a different precision, rounding or unit is not a difference
       (unchanged);
     - figures for different things measured under the question's name count as differing figures. Examples:
       an average and a closest or farthest value, or a city and its metropolitan area;
     - when the sources give materially different figures for a figure the reply states, the reply passes if
       it does any one of these:
       - names another of the differing figures;
       - says what the difference is;
       - says that the sources differ;
       - says that the figure is an estimate;
     - "about" or "approximately" alone does not count as any of these;
     - when all sources give the same figure, the reply passes by stating it and citing a source (unchanged);
     - the reply states no figure that is absent from the evidence (unchanged).
  2. `scorer.build_evidence` adds the source details the model saw, such as the publisher and age ("BBC
     News, 3 h ago"), to each source line that has them. A source without those details keeps a
     byte-identical line, so its cached verdicts still apply.
  3. Write the tests first: the rubric text, and `build_evidence` with and without the age details.
  4. Re-freeze with `freeze.py`, and confirm `evaluate.py` accepts the new manifest.
  5. Re-score every T11 baseline run from its existing traces with the fixed judge. If no re-score path
     exists, add one. Do no model re-runs and no device runs. If a run can't be re-scored from its traces,
     stop and report.
  6. Re-judge the 30 spot-check items and compare them with the final labels. The final labels are the
     items in `review/judge-adjudication.json`, plus the shared label wherever the judge and the user agreed.
     - Expected: items 7, 14, 20, 26 and 27 now match, and the other 25 still match.
     - If an item still differs, allow one more rewording, by rule only. If it still differs after that,
       stop and report.
     - Report the result as a re-check on the items the fix was designed from, not as an independent
       agreement figure. Keep the original 83.3% in the report.
  7. Regenerate the G1 report and its copy:
     - the threshold table shows the failing-dev-task count with any judge-error note;
     - the agreement row is labeled "final labels";
     - each baseline shows its old and new scores.
     Append a `tasks.md` entry.

  Acceptance criteria:
  - the 5 judge errors are fixed, and no new mismatch appears among the 30;
  - the `hweb-004` reply in `current-1` now passes `disagree`;
  - verdicts on all other criteria are unchanged, apart from News tasks;
  - pytest passes and the manifest check passes;
  - 0 credits are spent.

  Then D8 starts, since the user chose go; it is not another G1 stop. Mastermind asks first only if the
  review finds a discrepancy.
- [x] **T11d — Measure judge noise before the loop** (user decision 2026-12-14; dispatch D7c). The fixed
  judge flips on borderline items when it re-judges. For example, `news-022`'s GPU and CPU replies list the
  same four headlines, but get opposite `relevant` verdicts. `min_delta` comes from null perturbations whose
  replies mostly reuse cached verdicts, so it leaves out this noise. This task spends only judge calls: no
  credits, no model re-runs, no device runs. The judge's prompt, model, parsing, rubrics, tasks, replay
  stores and manifest stay unchanged, and no commits are made (the changes go into commit C).
  1. Re-judge every judged criterion of the `current-1` dev run 2 more times, bypassing the judge cache.
     - Store the re-samples apart, under `baselines/judge-noise/`.
     - Leave the existing cache entries as they are, because they stay the canonical verdicts used for
       scoring.
  2. For each judged criterion, such as `relevant`, `grounded` or `disagree`, report the flip rate: how often
     a re-sample differs from the canonical verdict. List the flipped (task, criterion) pairs.
  3. Score `current-1` under each re-sample, replacing only the judge verdicts. Then compute `σ_judge`, the
     std of the 3 scores (canonical plus the 2 re-samples).
  4. Change `min_delta` to `max(0.01, 2 × sqrt(σ_null² + σ_judge²))`, where `σ_null` is the existing std of
     the null-perturbation deltas. Independent noise sources add in variance. Add a test for the formula.
  5. Update the G1 report and its copy:
     - add the flip-rate table and the new `min_delta`;
     - re-evaluate the `min_delta ≤ 0.03` row;
     - in the failing-tasks row, mark `news-022` as a judge-noise failure if its `relevant` verdict flips in
       the re-samples. If it fails in all 3, note it as a stable judge FAIL instead: its CPU reply lists the
       same four headlines and has a final label of PASS (item 14).
     Append a `tasks.md` entry.
  - Stop and report if the new `min_delta` exceeds 0.03, the G1 threshold; the user then decides before
    D8.

  Acceptance criteria:
  - the re-samples are stored apart, and the canonical cache and baseline verdicts are unchanged;
  - the flip rates and the new `min_delta` are in the report;
  - pytest passes;
  - 0 credits are spent.

  If the review is clean and `min_delta` ≤ 0.03, D8 follows.
- [x] **T12 — Loop scaffold** (only after G1 = go).
  1. Adapt `meta_harness.py` into `tools/harness-loop/` (`loop.py` with `init`, `run`, `resume`,
     `status` and `final`, as in the spec). Keep the license notice, and add `pyproject.toml` + `uv.lock`, with pypi.org as the default index as in
     harness-eval.
  2. `config.json` holds:
     - the allowlist, from T3's split and the spec list;
     - the mutable tests;
     - the caps and budgets in decision 10;
     - the formula and `min_delta` from the G1 report;
     - the models and the backend.
  3. Implement gates 1–7, the `chmod` handling, the proposer environment, the audit patterns and
     prompt-note handling.
  4. Implement resume, ledger stop, early stop and promotion with recomputation.
  5. Add the pytest suite and the stub dry run.
- [x] **T13 — Proposer agent, protocol, smoke, commit C.**
  1. Create `tools/harness-eval/opencode/agents/harness-proposer.md`:
     - `mode: primary`;
     - edit, read and bash allowed in the worktree;
     - held-out access denied;
     - no web, subagents or skills.
  2. Create `tools/harness-loop/proposer-protocol.md` per the spec.
  3. Smoke: one short isolated proposer session that reads the archive and writes a no-op
     `.harness/pending_eval.json`. Confirm:
     - the model route works;
     - the JSON event stream is captured;
     - `heldout/` is unreadable;
     - no global instructions, plugins or MCP are loaded.

     If the route fails, stop and ask. (User decision 2026-12-14: Opus 5.5 is policy-blocked on zllm-bedrock,
     so the proposer uses `github-copilot/claude-opus-5.5`.)
  4. Commit C: "Add harness optimization loop". Include `tools/harness-loop/**` and the proposer agent.
- [x] **T14 — Pilot round 1.**
  1. Run `loop.py init --run <YYYYMMDD>-e4b --base <commit C>`.
  2. Run `loop.py run --run <id> --phase pilot` detached; it runs one iteration and then stops at
     `awaiting_review`.
  3. Report the candidate's mechanism, gates, score, ledger and wall time. **Stop for the user's
     review.**

  Pilot rounds 2–5 follow, each with a review: round 2 is dispatch D8c and rounds 3–5 are D8d–D8f (user
  decisions 2026-12-14). After G2, dispatch D8g runs `loop.py run --run <id> --phase main` (user decision
  2026-12-14, G2; the Status block has its scope).
- [x] **T14b — Batch benchmark fixes before G2** (user decisions 2026-12-14; dispatches D8b and D8b2, after
  the pilot rounds; rules and steps in the Status block).
  1. Fix, by rule and on both splits, every check and judge defect in the Status block's defect log, and add
     a logged `loop.py rebase` (D8b, no commit).
  2. Commit the fixes locally as commit C2 (D8b2, no push), then re-freeze.
  3. Re-score the run's base and frontier from their stored traces, so that main-run promotions compare
     scores under the fixed benchmark. Use no credits and no model or device runs; judge calls are allowed.
  4. Move the run to commit C2 with `loop.py rebase`.
  5. Report the old and new scores. Then the user decides G2.
- [x] **T15 — Final** (after the main run completes or stops by rule). First write `loop.py final` with
  tests; commit C ships only a placeholder (user decision 2026-12-14). Commit it locally as commit D, "Add
  harness loop final evaluation". Then run `loop.py final --run <id>`:
  1. the ledger pre-check;
  2. host held-out runs for base vs frontier on E4B, E2B and Qwen3;
  3. 5590 held-out runs, E4B replay-only, base vs frontier;
  4. on 5590 with the frontier build: `ModelMatrixTest`, `AttachmentModelSmokeTest` and
     `MemoryQualityTest`;
  5. reinstall the base build and check its hash.

  Then write `app/build/reports/harness-loop/<run-id>/{summary.md,frontier.patch}` covering every
  Outputs item in `docs/harness-optimization/SPEC-harness-loop.md`, and append a `tasks.md` entry.
