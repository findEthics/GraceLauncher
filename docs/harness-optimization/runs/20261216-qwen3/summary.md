# Harness run 20261216-qwen3 — final COMPLETE

T4 completed (`state.status=final_complete`). Qwen3 host held-out improves **+0.06827308**; E4B/E2B objectives are unchanged. Harness landability flag: **true**. Device full runs are invalid from replay misses; the common successful subset improves **+0.08385163**. Final regression suites pass with raw codes recorded. No commit or push; landing remains a separate decision.

T4 initially stopped at the required Tavily budget gate. On 2026-12-16 the user approved cap 707 and accepted the preparation matrix's known Qwen3 Wikipedia limitation without a rerun. Final then ran once with that approval.

## Frontier and upstream results

- Base/tooling T: `72e6bac17f04ac80d813671ad412781e822b1087` (app main code unchanged from Grace 1.3.2).
- Target: Qwen3 1.7B (`qwen3`, `Qwen3_1_7B`); host backend GPU.
- Baseline dev objective: **1.234896496113092**.
- Frontier: **19, qwen3-wiki-topic-anchor**, dev objective **1.35736726670333** (delta **+0.122470770590238**).
- Promotions: 1, 6, 8, 11, 17, 19. T2/T3 results reused, not rerun or audited.
- Frontier patch: `~/.local/share/grace-launcher/harness-eval/runs/20261216-qwen3/candidates/19-qwen3-wiki-topic-anchor/patch.diff`.

## 5590 preparation

Fresh detached build checkout: `../GraceLauncher-harness-20261216-qwen3-prepare`, at T. Original loop worktree/candidate files were preserved.

- JDK 21; `ANDROID_USER_HOME=/Users/susuresh/.android`.
- `:app:assembleDebug :app:assembleDebugAndroidTest`: **PASS**, exit 0.
- Both built and previously installed app/test certificates matched `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`.
- App `install -r` and test `install -t -r`: **PASS**; no clear/uninstall.
- Free `/data` before install: **8,801,548 KiB**.
- Ignored keyed `.env` was copied only for the build and removed afterward; contents were not printed.
- Only `emulator-5590` contacted. No 5558/Titan contact.

### Preparation ModelMatrixTest

Clean T, `-e modelMatrix true -e models Qwen3_1_7B`: **FAIL**, one JUnit test / one failure. Model switch/readiness **PASS**; **4/6 cases PASS**.

| Case | Result |
| --- | --- |
| Arithmetic | PASS |
| Conversational recall | PASS |
| Live Web / Nobel Literature | PASS |
| Wikipedia | FAIL — universal reply check (nonempty, no thinking/tool markers or token) |
| Saved Wikipedia source follow-up | FAIL — previous Wikipedia source required |
| Health | PASS — Live |

Raw report: `t4/prepare-matrix-report.json`, device run `1797379072869`. Failure reason is reported as observed; its root cause was not investigated. The user accepted these as the known Qwen3 Wikipedia limitation. No preparation retries or prompt changes; the later matrix is final's separately scheduled frontier regression suite.

## Final budget gate

`loop.py final --run 20261216-qwen3` exited **2**, before creating final state/worktrees or running evaluations:

| Preflight field | Value |
| --- | ---: |
| Search tasks / turns | 69 / 69 |
| Worst-case estimated final credits | 690 |
| Whole-run ledger credits used | 17 |
| Remaining under cap 400 | 383 |
| Estimate shortfall | 307 |

**Approved 2026-12-16:** whole-run Tavily cap **707** (=17+690). Resumed using `--budget-note "User approved Tavily cap raise to 707 (used 17 + estimate 690), 2026-12-16"`. Initial exit-2 evidence is retained. Actual final spend: **31 additional**, **48 total**.

Resume execution captured raw codes by adding `-r` to scheduled `adb ... am instrument` calls, without extra test runs or harness/judge edits. A run-local wrapper rejected non-5590 targets. The initial supervisor timed out after 120 seconds; the already-running final survived. Monitoring was reattached to that process without relaunching evaluation. The reattached monitor conservatively stops at 960 new judge files, leaving headroom within the 1,000-call allowance; it observed **222** and did not stop the run. Helpers/log: `t4/resume-final.py`, `t4/attach-final.py`, `t4/bin/adb`, `t4/final-resume.log`.

## Held-out results and landability

| Evaluation | Base objective | Frontier objective | Delta |
| --- | --- | --- | --- |
| Host Qwen3 | 1.219965118607245 | 1.288238198558182 | +0.068273079950937 |
| Host Gemma4 E4B transfer | 1.436414702163157 | 1.436414702163157 | 0 |
| Host Gemma4 E2B transfer | 1.250240380765167 | 1.250240380765167 | 0 |
| Device Qwen3 common subset (184 tasks) | 1.238687108908565 | 1.322538738961201 | +0.083851630052636 |

All six host evaluations are valid, **209 tasks each**, GPU; no GPU failures or CPU fallback. Qwen3 pooled pass rate: **0.8877 → 0.9187**; all-pass **0.6603 → 0.7368**; mean weighted tokens **2717.3732 → 2743.2440**.

**Landability: true**, reasons `[]`, per final state. Neither transfer objective regressed beyond `min_delta=0.01`; “not landable as-is” is not triggered. This is the approved transfer gate, not authorization to land or a claim of full device acceptance.

### Device replay limitation

Both Qwen3 CPU runs are **invalid**, exit 1: base has **20 replay misses / infra errors** (189 successful tasks), frontier **19** (190 successful tasks). No live budget was used. Historical output directory names `device-e4b-*` are retained by tooling; state records `model=qwen3`.

The generated summary's raw device objectives (1.2386 → 1.3110) compare different successful task sets. The table above instead recomputes the objective on the **184 tasks successful in both runs**, using existing stored rows and the frozen scorer/formula, with no new inference or judging. Common-subset pooled **0.89175258 → 0.92268041**; all-pass **0.66304348 → 0.76630435**; mean weighted tokens **2347.3315 → 2311.4402**. The union of 25 excluded task IDs and exact metrics are in `t4/final-comparisons.json`. This is not a full device held-out pass; no retry was performed.

## Instrumentation status accounting

| Suite | Execution | Shell exit | Raw instrumentation status/result codes |
| --- | --- | ---: | --- |
| Preparation ModelMatrixTest (T) | FAIL, 1 test / 1 failure | 0 | Not emitted by prescribed `am instrument -w`; unavailable, not inferred |
| Final frontier ModelMatrixTest | PASS, 1 test; all 6 cases + switch pass | 0 | STATUS 1 → 0; RESULT -1 |
| Final AttachmentModelSmokeTest | PASS, 1 test, not skipped | 0 | STATUS 1 → 0; RESULT -1 |
| Final MemoryQualityTest | PASS, 1 test, not skipped | 0 | STATUS 1 → 0; RESULT -1 |

Full transcripts are retained under `final/device-tests/`. Each scheduled final suite emitted `OK (1 test)`, `INSTRUMENTATION_STATUS_CODE: 1`, then `0`, and `INSTRUMENTATION_CODE: -1`; no ignored/skipped status code. ModelMatrix report: `model-matrix/1797413719079/Qwen3_1_7B.json`; memory reports: `memory-quality/1797413801996/`. Preparation's shell exit 0 is **not** a test pass. No extra instrumentation run was performed merely to obtain raw codes.

## Credits and judge calls

- Tavily ledger total: **48/707** (baseline 17; loop 0 additional; final 31). Final credits: E2B base **11**, Qwen3 base **20**, all other host/device evaluations **0**. Frontier host requests replayed the overlay. **659** ledger credits remain under the approved cap.
- Preparation and final matrices executed **two successful live Web turns total**, outside the ledger (one each). Exact combined Tavily API-call/credit total is **not observable** from their reports (source-card count is not request count); do not equate two turns with two API calls. The ledger total excludes these calls.
- Judge calls: baseline **66** + loop **434** + final **222** = **722/1,500**; **778 remain**. Final addition is below the allowed 1,000.
- Held-out `judge-cache*`: **540 files before, 762 after; 222 new files**. Existing entries untouched. Snapshots retained in `t4/judge-cache-{before,after}.json`.
- `heldout/` and `authoring/` permissions remain **0755**.

## Timing (UTC)

| T4 operation | Start | End | Wall time |
| --- | --- | --- | ---: |
| Clean-T build | 2026-12-15 23:57:04 | 23:57:45 | 41 s |
| Preparation matrix | 2026-12-15 23:58:13 | 2026-12-16 00:00:06 | 113 s |
| Final preflight | 2026-12-16 00:00:35 | 00:00:36 | 1 s |
| Approved final + monitor | 2026-12-16 07:40:20.943 | 09:37:45.551 | 7,044.6 s |

T3 recorded iteration wall-time sum: pilot 1,862.7 s + main 7,414.2 s = **9,276.9 s**; excludes waiting/review overhead. T4 operation sum above: **155 s**, excluding install/inspection overhead.

Approved final step wall-time sum: **7,041.6 s**. Host E4B base/frontier 434.7/410.8 s; E2B 163.3/122.3 s; Qwen3 378.7/352.3 s; device base/frontier 2494.5/2551.8 s; frontier tests 122.3 s; base reinstall 10.9 s. The earlier 155 s is preparation plus blocked preflight only.

## Final device state and evidence

5590 ends on the keyed **base T debug build**, **Qwen3 selected and ready**, with only its model and SHA-256 sidecar in `no_backup/assistant-models`. Final frontier suites ran before the planned base reinstall. Built/installed base APK SHA-256 matches: `4f12b89952d7d74eeb303ac449a904a6e8173bb8b325f1a96d78b0b9a8857b35`; `device_dirty=false`. E4B was not restored. No 5558/Titan contact.

T4 evidence directory: `~/.local/share/grace-launcher/harness-eval/runs/20261216-qwen3/t4/` (build, cert/install, matrix, final preflight, timestamps, exit codes and judge snapshots). T3 accounting: sibling `t3/notes.md`.

Full generated final report: `app/build/reports/harness-loop/20261216-qwen3/summary.md`; preserved cumulative frontier patch: `docs/harness-optimization/runs/20261216-qwen3/frontier.patch`. External run state/metrics: sibling `state.json`, `final/`. Fresh final worktrees retained: `../GraceLauncher-harness-20261216-qwen3-final-{base,frontier}`. Temporary build `.env` copies were removed by tooling.

Limits: full device held-out validity is not established because of replay misses; reported subset is explicitly matched. Exact unledgered matrix API-call count is unavailable. No visual QA performed or required by this plan. Benchmark/defect 4 unchanged; summary intentionally uncommitted. Landing/push requires a separate decision.
