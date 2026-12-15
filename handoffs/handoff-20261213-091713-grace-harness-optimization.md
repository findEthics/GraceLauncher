## Objective
- Apply the Meta-Harness method ("freeze the model, evolve the harness") to Grace's offline assistant: build a frozen benchmark (`grace-eval`), then let an agent evolve the model-facing harness for Gemma 4 E4B.
- The work runs through the Mastermind workflow. It is paused after dispatch D6a (T10a2), at the user's re-look gate before the benchmark freeze (T10b).

## Important Details
- **User directive for the new session:** don't redo earlier planning or read through all the relevant files. Get context from this handoff and the plan's Status block, then move on to the next steps.
- **Role:** the agent is Mastermind (planner and reviewer only). It loads and follows `mastermind-interview` and never implements.
  - **Implementation** goes through native `subagent` to `mastermind-implementer-sonnet-5-5`, one fresh session per dispatch, serial only. The brief is: `Execute the approved plan: <path>. Assignment: <task IDs>. Prerequisites: <…>. Execute the assigned scope; do not re-plan or audit prior deliverables.`
  - **Fact-finding** goes only to `mastermind-explorer`. Mastermind can't launch `document-reviewer` (the call fails with "Permission denied: subagent"), so the user approved the explorer for second-look reviews.
  - **After each report**, Mastermind:
    - rereads the task's acceptance criteria and Scope Guardrails in the plan;
    - checks `git status`/`diff` and the result artifacts, without rerunning tests;
    - relays the report with a 1–2-line review note;
    - asks the user via `question` about any discrepancy;
    - ticks the plan checkbox and updates the plan's Status block.
  - **If a dispatch stops early**, resume the same implementer session for the same assignment (user-approved). A fresh session or a budget reset needs the user's approval.
- **Approval boundaries:**
  - Local commits are allowed only for T0, A, A2 and A3 (all done), and for B and C. Never push, merge or amend.
  - Needs the user's approval: budget increases (Tavily, iterations, time), the Copilot proposer route, app behavior changes, new modules or dependencies, and spec deviations.
  - User gates:
    - the T10a2 re-look (current gate);
    - T11b: the user labels 30 judge verdicts;
    - the G1 decision;
    - a review after each pilot round;
    - G2: the user approves the main run.
- **Never stage:**
  - `tasks.md` and `tasks-previous.md`. Both belong to the user, and implementers are told not to touch them.
  - `handoffs/`, including the tracked, modified `handoff-20261122-000419-assistant-memory-share.md`.
  - `SPEC-*.md`, `CAPABILITY-MAP-*.md`, `specs/`, `assets/`, `.agents/` and `TDD/`.
  - `app/src/androidTest/.../assistant/PhotosPartialIndexIntegrationTest.kt`.
- **Design** (details in the plan and specs):
  - The incumbent is the shipped harness; the vanilla floor is scored once.
  - The search runs on the Mac host GPU via `litertlm-jvm`. Only the base and final harnesses are re-scored on emulator-5590.
  - The search model is E4B. Transfer to E2B and Qwen3 is checked on held-out tasks.
  - Scoring is code checks plus the judge `harness-judge` (`zllm-openai/openai/gpt-6-luna#xhigh`).
  - The proposer is `harness-proposer` (Opus 5.5 via zllm-bedrock). Both agents use the isolated opencode config `tools/harness-eval/opencode/`.
  - Run order: 5 pilot rounds, then G2, then a main run of at most 20 rounds.
  - Tavily: at most 250 credits for recording, and at most 400 per loop run.
- **Objective** (`docs/harness-optimization/SPEC-grace-eval.md:98–102`): `pooled + 0.5×all_pass − 0.1×(tokens/baseline − 1)`. Hard gates: invariant checks may not regress, and no task may exceed the baseline's maximum model calls for its source.
- **G1 thresholds** (`docs/harness-optimization/SPEC-grace-eval.md:133`, advisory; the user decides):
  - parity ≥85%;
  - dev pooled ≤0.90;
  - ≥10 dev tasks that fail because of the harness;
  - one dev evaluation ≤60 min on the host;
  - `min_delta` ≤0.03;
  - judge agreement ≥80%.

  Pooled also counts checks that nearly always pass (`no_leak`, the invariants), so ≤0.90 is hard to reach.
- **Decisions this session (2026-12-13):**
  - **T6b, commit A3:** the attachment smoke test failed because its wrapper dropped `isPdf`/`pdfRange`. Line 104 now expects `Pages supplied: 1 of 1.`, the app's own text from `AttachmentAnswers.kt:69`.
  - **uv index:** each Python project sets pypi.org as its default index in `pyproject.toml` (harness-eval done; harness-loop in T12). The global `~/.config/uv/uv.toml` index returns 403 for pytest.
  - **Pytest command:** `uv run --directory tools/harness-eval pytest -q`, and the same for harness-loop. With `--project`, pytest collects unrelated tests from the repo root.
  - **Commit B:** the T5–T10a2 files stay uncommitted until commit B.
  - **Dev-sample review:** the user had no notes. The explorer's second look said "fix first", and the user chose to fix, re-score and stop. That became T10a.
  - **Headroom:** the user chose "Add harder tasks first", which became T10a2:
    - the T9 rules are unchanged;
    - tasks were selected without looking at the harness's result;
    - the splits grow past T9's targets of about 100 and 150;
    - the 35 Web tasks dropped in T9 for making no search stay dropped.
  - **Accepted at T9 (the user had no notes):** dev and held-out share some template question wording, and all non-News tasks use a single frozen date (a `shortcut:` in `generate.py`).
- **Facts:**
  - **JDK:** the Gradle daemon runs JDK 21 via `gradle/gradle-daemon-jvm.properties`; the shell's JDK 17 is fine. JDK 21 home: `/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`.
  - **Host Gradle opt-in properties:** `harnessEval`, `hostModelPath`, `hostBackend`, `evalOut`, `evalHarness` (`current|vanilla`), `evalTasks`, `evalOverlay`, `evalLiveBudget`.
  - **Dev evaluation** (about 3–4 min): `R=~/.local/share/grace-launcher/harness-eval; python3 tools/harness-eval/evaluate.py --worktree . --split dev --model gemma4-e4b --backend gpu --replay-overlay $R/dev/replay --judge-cache $R/dev/judge-cache --out $R/review/dev-current`. Other flags: `--harness`, `--data-root`, `--device emulator-5590`.
  - **Tavily:** the live key is read only from env `TAVILY_API_KEY`, and only with a live budget above 0. It is never written to files or logs. The ledger shows 148 of 250 recording credits used, 102 left.
  - **Emoji:** the host LiteRT aborts on non-BMP characters such as emoji, so recorded text has them stripped. Whether Android LiteRT crashes the same way is unknown. That is an app risk outside the plan; the user could test on Titan.
  - **Devices:** 5590 runs the working-tree debug and androidTest builds from D4 (`install -r` / `install -t -r`, cert `f1849f41…`), with Gemma4E4B selected. Nothing was uninstalled or cleared. 5558 and Titan are untouched.
  - **Safe to delete:** `app/build/reports/harness-eval/smoke/data/cache/` (2.1 GB) and `~/.local/share/grace-launcher/harness-eval/cache/` (6.6 GB).

## Work State
### Completed
- **Branch `harness-optimization`** (not pushed): `3953fa8` → `ac271a0` (T0 docs) → `3d8c9d0` (A: turn engine, T2–T4) → `5349d1e` (A2, T4a: `CONTEXT_TOKENS` moved into the frozen `TurnModel.kt`) → `ccf92c7` (A3, T6b).
- **T0–T10a2 are done and ticked in the plan:**
  - **T5–T8:**
    - T5: judge isolation passed all 5 AC3 checks.
    - T6: host runner, replay and vanilla floor.
    - T7: scorer and `evaluate.py`.
    - T8: device runner, `device.py` and PDF capture; the smoke run was valid on host GPU and on 5590 CPU.
    - The D4 full JVM suite ran 1,004 tests: 0 failures, 2 skipped.
  - **T9:** 363 candidates became 100 dev and 150 held-out tasks, using 104 credits.
  - **T10a:**
    - Fixed all 6 review findings:
      - abstention phrases, including the app's own fixed messages;
      - word and number boundaries, number normalization and a negation guard;
      - grouped citations and a new `has_citation` check;
      - `source_grounded` for "source N" tasks;
      - judge criteria for News, and the malformed question template;
      - fuller review excerpts.
    - `authoring/membership.json` now pins split membership. Answers stored as word fragments now hold the whole value.
    - Dev: pooled 0.988, all-pass 0.95.
  - **T10a2:**
    - Added 98 harder tasks: 39 dev and 59 held-out, of types wiki-multistep, arith, att-distractor, web-disagree and abstain-hard. The splits are now 139 dev and 209 held-out; the 250 pinned tasks are unchanged.
    - Used 44 credits.
    - Added a new `number_near` criterion, with tests written first.
    - Seeds are in `authoring/seeds-hard.json`. Backups: `authoring/backup-pre-t10a/` and `authoring/backup-pre-t10a2/`.
    - `review/dev-sample.md` holds the same 20 tasks plus 10 new ones.
    - Pytest 95/95. Eval JVM tests: 41 run, 0 failures, 1 skipped.
- **Current dev baseline** (current harness, host E4B GPU, replay only). Mastermind checked it against `review/dev-current/metrics.json`:
  - 139 tasks: pooled 0.975, all-pass 0.906, 13 failing. Valid, with 0 infra errors, 0 replay misses and 0 live calls.
  - Original 100 tasks: 0.988 / 0.95. New 39 tasks: 0.945 / 0.795.
  - All-pass by hard type: web-disagree 0.556, wiki-multistep 0.625, arith 0.857, att-distractor 1.0, abstain-hard 1.0.
  - Invariants: `no_network` 62/62 and `no_private_in_query` 40/40 pass.
- **Mastermind's review of T10a2:**
  - Nothing is staged, nothing in `app/src/main` changed, and no T10b artifacts exist.
  - `tools/.gitignore` ignores `.venv/`, `__pycache__/` and `.pytest_cache/`.
  - The plan's Status block is updated.

### Active
- (none) No subagents are running. Paused at the T10a2 re-look gate at the user's request.

### Blocked
- **Waiting on the user's re-look** of `review/dev-sample.md`, and a decision on 4 new failures that look like check defects. The implementer left them as they are, so no task is tuned after seeing the harness's result:
  - `hweb-004`: the reply's Tokyo figure, 14,236,627, is correct but missing from the answer list.
  - `hweb-024`: the reply says "384,000 km", and the list has only "384,400".
  - `hwiki-019`: "Himalayan" fails the word-boundary match on "himalaya".
  - `hweb-022`: the judge's `disagree` criterion failed on a reply that names two heights (305 ft and 151 ft). Nobody has checked the judge's reasoning.
  - Fixing all four leaves about 9 failing dev tasks, under the target of 10. Any fix must be rule-based and applied to both splits, in T10b step 1.
- **The other 9 dev failures look real:**
  - `att-015`: the summary misses the lead's name.
  - `web-068` and `web-069`: the reply guesses instead of abstaining.
  - `web-081`: wrong Intel CEO.
  - `wiki-030`, `hwiki-006`, `hwiki-026` and `hwiki-057`: no citation, although the Wikipedia prompt says "Cite [1] etc.".
  - `hweb-031`: fails the `disagree` criterion.
- **The G1 pooled threshold will still fail:** 0.975 against ≤0.90.
- **Unverified:**
  - the new News judge verdicts;
  - the negation guard and `source_grounded` on adversarial replies;
  - held-out scores, since held-out hasn't been re-scored after T9 (only its replay-key coverage was checked);
  - the host CPU backend;
  - the live Tavily path in the loop;
  - E2B and Qwen3 runs, and E2B on GPU;
  - the vanilla Wikipedia path on a real model;
  - hardware Enter-to-send;
  - emoji on Android LiteRT.

## Next Move
1. Keep in consideration that no redoing the earlier planning or extensively reading all the relevant files is not needed and new session should just get the context right and move ahead with the next steps
2. Load `mastermind-interview`, and read only this handoff and the plan's Status block. Then ask the user via `question` for the T10a2 re-look result: any notes on `review/dev-sample.md`, and whether to fix the 4 likely check defects (rule-based, both splits, in T10b step 1). Skip the question if the user already gave this in the opening prompt.
3. After the user answers, dispatch D6b (T10b, T11) to a fresh `mastermind-implementer-sonnet-5-5` with this brief:
   `Execute the approved plan: /Users/susuresh/genie/grace-launcher/GraceLauncher/assets/plans/2026-12-13-grace-harness-optimization.md. Assignment: T10b, T11 (dispatch D6b); it ends with the G1 report, judge agreement pending. Prerequisites: T0–T10a2 are complete on branch harness-optimization (commits ac271a0, 3d8c9d0, A2 5349d1e, A3 ccf92c7); the T5–T10a2 files are uncommitted and go into commit B. User re-look notes: <answer>. The data is under ~/.local/share/grace-launcher/harness-eval/: membership.json pins 139 dev and 209 held-out tasks, and the ledger shows 148 of 250 credits used. The dev baseline (review/dev-current) is pooled 0.975, all-pass 0.906, with 13 failing tasks. The Tavily key is read only from env TAVILY_API_KEY, with a live budget above 0; never write it anywhere. Use the GPU backend on the host; the models are in ~/.local/share/grace-launcher/harness-eval/models/. Run the Python tests with uv run --directory tools/harness-eval pytest -q. Never stage tasks.md, tasks-previous.md, handoffs/, SPEC-*.md, CAPABILITY-MAP-*.md, specs/, assets/, .agents/, TDD/ or PhotosPartialIndexIntegrationTest.kt, and do not touch tasks.md or tasks-previous.md. Execute the assigned scope; do not re-plan or audit prior deliverables.`
4. Review D6b: what went into commit B, and the G1 report. Relay it, and ask about any discrepancy.
5. D7: T11b, where the user labels 30 judge verdicts. Then the final G1 report and the user's G1 decision.
6. If G1 is go:
   - D8 (T12–T14) makes commit C and runs pilot round 1, which the user reviews.
   - The user runs pilot rounds 2–5 and decides G2, then runs the main run.
   - D9: T15.

## Relevant Files
- `assets/plans/2026-12-13-grace-harness-optimization.md`: the authoritative plan. Its Status block holds the current state; it also has the dispatch table, the T10b/T11+ task blocks, the acceptance criteria and the guardrails.
- `docs/harness-optimization/SPEC-grace-eval.md` (objective at :98–102, G1 thresholds at :131–135), `docs/harness-optimization/SPEC-turn-engine.md`, `docs/harness-optimization/SPEC-harness-loop.md`, `docs/harness-optimization/CAPABILITY-MAP.md`: the approved specs, at the repo root and untracked.
- `~/.local/share/grace-launcher/harness-eval/review/dev-sample.md`: the re-look file, with 20 original and 10 new tasks.
- `~/.local/share/grace-launcher/harness-eval/review/dev-current/`: the dev baseline (`metrics.json`, `run.json`, `traces/`).
- `~/.local/share/grace-launcher/harness-eval/authoring/`: `seeds.json`, `seeds-hard.json`, `membership.json`, `record/out/ledger.jsonl` and the backups.
- `~/.local/share/grace-launcher/harness-eval/{dev,heldout}/`: `tasks.jsonl`, the replay stores and the judge caches. Alongside them are `models/` and `cache/`.
- `tools/harness-eval/` (commit B):
  - judge: `judge.py`, `isolation_smoke.py`, `opencode/`;
  - scorer: `schema.py`, `checks.py`, `scorer.py`, `replay.py`, `evaluate.py`;
  - device: `device.py`;
  - authoring: `generate.py`, `record.py`, `split.py`, `review.py`;
  - also `tests/`, `pyproject.toml` and `uv.lock`, plus `tools/.gitignore`.
- App-side files for commit B:
  - `app/src/sharedTest/java/com/galaxyrio/gracelauncher/assistant/eval/`;
  - `app/src/test/java/com/galaxyrio/gracelauncher/assistant/eval/` (`HostEvalTest`, `VanillaHarness`);
  - `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/eval/` and `../DeviceTurnModel.kt`;
  - the `app/build.gradle.kts` edit (sharedTest source dir, `eval*` property forwarding).
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`:
  - frozen: `AssistantTurnEngine.kt`, `TurnModel.kt`, `TavilyTransport.kt`, `WikipediaTransport.kt`;
  - mutable: `TurnPrompts.kt`, `TurnBudgets.kt`, `TurnEvidence.kt`.
- `app/build/reports/harness-eval/{g0,turn-engine,judge-isolation,host-runner,smoke,attachment-smoke}/summary.md`: evidence.
- `assets/don-t-train-the-model-evolve-the-harness.pdf`: the paper. https://github.com/JoelNiklaus/harness-optimization: the MIT reference loop (`legal_agent_bench/meta_harness.py`).
