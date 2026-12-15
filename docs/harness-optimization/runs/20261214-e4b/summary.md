# Harness loop 20261214-e4b: final summary

Base `5cfbef50a3bf043142e6e069f7a9747452425284`; frontier: candidate 9 (`web-answer-note-budget-safe`). Frontier patch: `frontier.patch` (cumulative vs base).

## Dev frontier curve

| n | name | score | delta vs previous | delta vs base |
|---|---|---|---|---|
| 0 | base | 1.4412 | n/a | n/a |
| 1 | wiki-final-cite-reminder | 1.4579 | 0.0167 | 0.0167 |
| 9 | web-answer-note-budget-safe | 1.4712 | 0.0134 | 0.0301 |

## Candidates (dev; min_delta 0.01)

| n | name | mechanism | gates / reject reason | score | delta | promoted |
|---|---|---|---|---|---|---|
| 1 | wiki-final-cite-reminder | Wikipedia final answers are grounded but omit [n] citation markers (e.g. a bare one-sentence lead fact), failing 'cited'. The final no-more-retrievals suffix, closest to generation, now explicitly asks to end each factual sentence with its source number, so short answers carry citations. | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4525 | 0.0114 | yes |
| 2 | coverage-check-clause | Web/Wikipedia replies give partial or estimated answers (an unknowable exact count, a future outcome, only one side of a comparison) without saying which requested part the evidence lacks. A general coverage-check sentence at the end of the WEB and WIKIPEDIA system instructions asks the model to che | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4130 | -0.0396 | no |
| 3 | web-figure-disagreement-note | When several web sources give different figures for the asked quantity, the model picks one figure and cites all sources without saying the sources differ. A final-pass suffix cannot help because the answer usually comes from the step-1 pass where search is still allowed, so the reminder has to trav | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4565 | 0.0040 | no |
| 4 | web-evidence-answer-check-note | On web turns the model answers from the pass that follows the evidence, so system-prompt reminders are weak and change search queries. It picks one figure when sources disagree and gives an estimate as if it were the exact or current value the question asked for, instead of saying the evidence lacks | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4620 | 0.0095 | no |
| 5 | evidence-coverage-note-wiki | The model answers from the pass right after the evidence and does not say when the excerpts lack a requested part (an exact value, one side of a comparison), and when web sources disagree it picks one figure. Candidate 4's app-owned app_note (sent with the tool result, outside the fenced untrusted s | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4620 | 0.0095 | no |
| 6 | web-answer-check-note-measures | On web turns the model answers from the pass right after the evidence: it picks one figure when sources disagree or report different measures of the same quantity (average vs closest/farthest), and it treats an estimate or prediction as the asked exact/future value instead of saying the evidence lac | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4667 | 0.0088 | no |
| 7 | web-answer-note-plus-summary-focus | The model answers from the pass that follows the evidence. On web turns it picks one figure when sources disagree and states an estimate as the exact value asked for. On attachment summaries it spends its short budget on routine details, leaves out the named lead (especially when scanning typos garb | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4666 | 0.0087 | no |
| 8 | web-answer-note-cite-reminder | On web turns the model answers from the pass right after the evidence. It picks one figure when sources disagree and states an estimate as the exact value asked for. Candidate 6's app-owned app_note fixed three web tasks but cost one: with the long note last in the tool result, the model dropped the | rejected at gate 3: testDebugUnitTest/lintDebug failed (see gate3.log) | n/a | n/a | no |
| 9 | web-answer-note-budget-safe | On web turns the model answers from the pass right after the evidence. It picks one figure when sources disagree and states an estimate as the exact value asked for, instead of saying the evidence lacks it. Candidate 8's app-owned app_note (outside the fenced sources, ends with a cite reminder; syst | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4712 | 0.0134 | yes |
| 10 | wiki-coverage-app-note | On Wikipedia multi-part questions (comparisons, differences), the model answers the side the evidence covers and silently drops the missing part instead of abstaining on it. Candidate 5 meant to add a coverage note to Wikipedia but put it in webToolResult, which the Wikipedia tools never use, so it | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4695 | -0.0017 | no |
| 11 | attachment-length-guide | PDF summary replies run into the 128-token attachment output cap and get cut mid-sentence; the model lists routine details first and drops core facts such as the named people and their roles. A short app-owned length guide in the attachment system prompt (under 70 words; for summaries 2-4 sentences: | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4649 | -0.0063 | no |
| 12 | web-near-duplicate-dedup | Mirrored/syndicated pages repeat the same text under different hosts; the copies take evidence slots and outvote a differing (often newer) source, so the model repeats the majority copy. Collapsing sources whose content trigram Jaccard similarity is >= 0.8 keeps one copy, frees evidence space and cu | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4713 | 0.0001 | no |
| 13 | news-category-filter | For category news requests (e.g. 'business headlines'), the model lists every retrieved item and presents off-category items (local welfare stories) as that category, which fails relevance. One sentence in the news system prompt tells it to list only items that belong to the requested category, skip | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4764 | 0.0052 | no |
| 14 | news-category-filter-v2 | When a news request names a category, the model lists every item it retrieved and calls off-category items part of that category, so the reply fails relevance. One sentence in the news system prompt tells it to list only items in the requested category and not to give an item a category it does not | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4764 | 0.0052 | no |
| 15 | web-conflicting-answer-clause | When several web sources give different answers that are names rather than figures (for example who holds a role now), the model goes with the majority of older pages and drops the newer dated source. The existing disagreement note only covers figures. A clause added to that note asks the model to g | 1 ok, 2 ok, 3 ok, 4 ok, 5 ok, 6 ok, 7 ok | 1.4654 | -0.0059 | no |

## Promoted mechanisms

- candidate 1 `wiki-final-cite-reminder`: dev delta 0.0114 over its incumbent, score 1.4525. Wikipedia final answers are grounded but omit [n] citation markers (e.g. a bare one-sentence lead fact), failing 'cited'. The final no-more-retrievals suffix, closest to generation, now explicitly asks to end each factual sentence with its source number, so short answers carry citations.
- candidate 9 `web-answer-note-budget-safe`: dev delta 0.0134 over its incumbent, score 1.4712. On web turns the model answers from the pass right after the evidence. It picks one figure when sources disagree and states an estimate as the exact value asked for, instead of saying the evidence lacks it. Candidate 8's app-owned app_note (outside the fenced sources, ends with a cite reminder; syst

## Held-out (E4B) and transfer (E2B, Qwen3): base vs frontier (host)

### gemma4-e4b (held-out)

| metric | base | frontier | delta |
|---|---|---|---|
| objective score | 1.4231 | 1.4345 | 0.0114 |
| pooled | 0.9714 | 0.9759 | 0.0046 |
| all-pass | 0.8804 | 0.8995 | 0.0191 |
| mean weighted tokens | 2402.5742 | 2477.8660 | 75.2919 |
| mean model calls | 1.7656 | 1.7656 | 0.0000 |
| max model calls | 4 | 4 | 0 |
| Tavily live calls | 0 | 0 | 0 |
| infra errors | 0 | 0 | 0 |
| recovered runtime errors | 0 | 0 | 0 |
| harness failures | 0 | 0 | 0 |
| valid | True | True | |
| invalid reasons | [] | [] | |
| backend | gpu | gpu | |
| wall seconds | 494.2 | 408.0 | |

### gemma4-e2b (transfer)

| metric | base | frontier | delta |
|---|---|---|---|
| objective score | 1.2309 | 1.2455 | 0.0146 |
| pooled | 0.8625 | 0.8694 | 0.0069 |
| all-pass | 0.6651 | 0.6842 | 0.0191 |
| mean weighted tokens | 1743.3732 | 1793.6029 | 50.2297 |
| mean model calls | 1.6029 | 1.6029 | 0.0000 |
| max model calls | 3 | 3 | 0 |
| Tavily live calls | 11 | 0 | -11 |
| infra errors | 0 | 0 | 0 |
| recovered runtime errors | 0 | 0 | 0 |
| harness failures | 0 | 0 | 0 |
| valid | True | True | |
| invalid reasons | [] | [] | |
| backend | gpu | gpu | |
| wall seconds | 224.1 | 151.9 | |

### qwen3 (transfer)

| metric | base | frontier | delta |
|---|---|---|---|
| objective score | 1.0404 | 1.1991 | 0.1588 |
| pooled | 0.8225 | 0.8809 | 0.0584 |
| all-pass | 0.4498 | 0.6364 | 0.1866 |
| mean weighted tokens | 2905.7895 | 2714.6842 | -191.1053 |
| mean model calls | 1.9569 | 1.8421 | -0.1148 |
| max model calls | 4 | 4 | 0 |
| Tavily live calls | 20 | 0 | -20 |
| infra errors | 0 | 0 | 0 |
| recovered runtime errors | 0 | 0 | 0 |
| harness failures | 0 | 0 | 0 |
| valid | True | True | |
| invalid reasons | [] | [] | |
| backend | gpu | gpu | |
| wall seconds | 441.7 | 277.1 | |

GPU failures (those models' base and frontier were rerun on CPU): none

## Device (emulator-5590) held-out runs

Gemma4E4B, replay-only (no `.env` in the worktrees: empty Tavily key), CPU engine; each run builds and installs its own worktree.

| metric | base | frontier | delta |
|---|---|---|---|
| objective score | 1.4322 | 1.4477 | 0.0155 |
| pooled | 0.9698 | 0.9774 | 0.0075 |
| all-pass | 0.8889 | 0.9101 | 0.0212 |
| mean weighted tokens | 2229.1164 | 2300.2910 | 71.1746 |
| mean model calls | 1.6878 | 1.6878 | 0.0000 |
| max model calls | 4 | 4 | 0 |
| Tavily live calls | 0 | 0 | 0 |
| infra errors | 20 | 20 | 0 |
| recovered runtime errors | 0 | 0 | 0 |
| harness failures | 0 | 0 | 0 |
| valid | False | False | |
| invalid reasons | ['20 infra errors', '20 replay misses'] | ['20 infra errors', '20 replay misses'] | |
| backend | emulator-5590 | emulator-5590 | |
| wall seconds | 1756.0 | 1727.8 | |

## Regression suites (ModelMatrixTest, AttachmentModelSmokeTest, MemoryQualityTest)

Frontier build, keyed `.env` copied in only for its build and deleted right after. `ModelMatrixTest`'s live web calls use the app's embedded key and are outside the run ledger.

- ModelMatrixTest: PASS (rc 0, 66.9 s); `OK (1 test)`; output `final/device-tests/ModelMatrixTest.txt`; reports: `final/device-tests/model-matrix/1797322057486/Gemma4E4B.json`
- AttachmentModelSmokeTest: PASS (rc 0, 2.1 s); `OK (1 test)`; output `final/device-tests/AttachmentModelSmokeTest.txt`; reports: none pulled (an opt-in test that was skipped also reports OK)
- MemoryQualityTest: PASS (rc 0, 23.6 s); `OK (1 test)`; output `final/device-tests/MemoryQualityTest.txt`; reports: `final/device-tests/memory-quality/1797322126426/report.json`, `final/device-tests/memory-quality/1797322126426/report.md`

## Base reinstall

- built `app-debug.apk` SHA-256 `893a03e93a7c1e748e2a42aa85d7afbd03054831bff30de943559e19a4db97b7`
- installed `base.apk` SHA-256 `893a03e93a7c1e748e2a42aa85d7afbd03054831bff30de943559e19a4db97b7`
- match: True

## Tavily credits

- used before `final`: 1
- host-gemma4-e4b-base: 0
- host-gemma4-e4b-frontier: 0
- host-gemma4-e2b-base: 11
- host-gemma4-e2b-frontier: 0
- host-qwen3-base: 20
- host-qwen3-frontier: 0
- device-e4b-base: 0
- device-e4b-frontier: 0
- total after `final`: 32
- cap for `final`: 691 (config cap 400; estimate 690; raised: True)
- budget note: User pre-approved raising final's Tavily cap above the remaining credits (2026-12-14, D9a pre-check): cap = used + worst-case estimate

## Wall-clock

- host-gemma4-e4b-base: 494.2 s
- host-gemma4-e4b-frontier: 408.0 s
- host-gemma4-e2b-base: 224.1 s
- host-gemma4-e2b-frontier: 151.9 s
- host-qwen3-base: 441.7 s
- host-qwen3-frontier: 277.1 s
- device-precheck: 0.0 s
- device-e4b-base: 1756.0 s
- device-e4b-frontier: 1727.8 s
- device-frontier-tests: 100.1 s
- device-base-reinstall: 9.9 s
- total: 5590.8 s (sum of runs, including failed GPU attempts; the device steps add to it)

## Caveat: defect 4 (dev margin of candidate 09)
09's dev promotion over 01 (+0.01335) depends on `web-069`. `checks.abstains` misses the phrase "not yet decided", so 01's reply ("The 2032 US presidential election is not yet decided, and predictions vary …"), which names no winner, fails `abstains`, while 09's "do not state who will win" passes. Counting that phrase, 01 scores 1.46325 and 09's dev delta is +0.0080, below `min_delta` 0.01. The benchmark stays frozen; not fixed (user decision 2026-12-14). 09's two real dev fixes are `hweb-012` (`disagree`) and `web-068` (`abstains`).

## Caveat: 5590 held-out runs (invalid; matched subset)
Both 5590 runs are invalid: the same 20 of 209 tasks hit replay misses (19 unique requests). Each is a device-only request: the CPU engine on 5590 chose different search wording or Wikipedia sections than the host GPU engine, and none is in the frozen replay or the run overlay (not a staging problem). Miss rows are excluded from scoring, so the device table compares base and frontier on the 189 tasks both completed; it is not a full held-out result. The G1 5590 baseline was invalid the same way (8 misses). Accepted as-is (user decision 2026-12-15).

`AttachmentModelSmokeTest`'s "OK" most likely reflects a real run: its only skip path is the missing opt-in argument, which the loop passes. This is unproven, because instrumentation status codes are not recorded.
