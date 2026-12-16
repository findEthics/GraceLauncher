# Grace 1.3.3/37 Qwen-Family Harness Optimizations & Signed Release

## Overview
Land the approved Qwen-family prompt and Wikipedia final-turn optimizations from harness runs `20261216-qwen3` (host GPU held-out `+0.0683`) and `20261216-qwen25-transfer` (host GPU held-out `+0.0541`), then build, verify, sign, and smoke-test **Grace 1.3.3 (`versionCode 37`)** on `emulator-5558`.

- **Specification coverage:** Target-model scoping and Gemma-preservation boundaries are governed by `docs/harness-optimization/SPEC-harness-target-model.md`. No new spec or delta spec is needed.
- **Required executor skills:** `mastermind-implement` and `test-driven-development` (RED unit tests applied and verified failing before production code changes).
- **Core invariant:** When the user's selected chat model is Qwen (`Qwen3_1_7B` or `Qwen2_5_1_5B`), the approved Qwen optimizations apply (with `QWEN3_NEWS_RELEVANCE_RULE` restricted to `Qwen3_1_7B`). When the selected model is `Gemma4` (E2B) or `Gemma4E4B`, prompts and turn behavior remain byte-identical to Grace 1.3.2 (`9612d1b`).

## Business & UX Decisions
1. **Preserve all three Dec-16 patches outside `app/build/` first:** Before running any Gradle command, copy `20261216-qwen3/frontier.patch` and `20261216-qwen25-transfer/{qwen-family.patch,qwen25-extension.patch}` from `app/build/reports/harness-loop/` into `docs/harness-optimization/runs/20261216-{qwen3,qwen25-transfer}/` and update `.patch` path references in the 5 referencing documents so a future `gradle clean` cannot destroy the harness artifacts.
2. **Drop `Qwen3FigureNote`:** Do not ship `Qwen3FigureNote.kt`, `Qwen3FigureNoteTest.kt`, or the `WebTurn.kt` `onResponse` wrapper. `Qwen3FigureNote` appended an app-written conflict claim (`" The sources give differing figures; [N] also gives FIGURE."`) based purely on regex matching English length/area units within `0.5×–2×`, without checking whether the two numbers describe the same entity or attribute (e.g., bridge main span vs. total length including ramps, or city proper vs. metro area). Dropping it prevents Grace itself from injecting false factual conflict statements into user-visible Web replies, accepting the loss of candidate 8's `+0.0267` dev gain on figure-disagreement tasks.
3. **Restrict `QWEN3_NEWS_RELEVANCE_RULE` to `Qwen3_1_7B` only; keep Wikipedia additions for both Qwens:** On the 209-task `Qwen2_5_1_5B` held-out run, stacking `QWEN3_NEWS_RELEVANCE_RULE` onto Qwen2.5's existing News abstention instruction regressed the 12 News tasks (`−0.0667` pooled, `−0.0833` all-pass, `+390` weighted tokens). Because `modelNewsInstructions` is isolated to `ChatSource.NEWS`, excluding `Qwen2_5_1_5B` leaves Qwen2.5 on its proven 1.3.2 News rule while keeping `QWEN3_NEWS_RELEVANCE_RULE` on `Qwen3_1_7B`. Keep the Wikipedia additions (`QWEN_WIKI_TOPIC_RULE` and `QwenWikiFinalNote`) for both `Qwen3_1_7B` and `Qwen2_5_1_5B` because Qwen2.5 Wikipedia all-pass rose `+0.0192` and mean weighted tokens dropped by `−232.83`.
4. **Qwen-family naming + `isQwen(model)` helper:** Introduce `internal fun isQwen(model: AssistantModel)` and rename the four family-wide symbols/files (`QwenWikiFinalNote`, `qwenRetrievalInstructions`, `QWEN_CITATION_RULE`, `QWEN_SAVED_LEAD_CITATION_RULE`, `QWEN_WIKI_TOPIC_RULE` and their 4 test classes) from `Qwen3*` to `Qwen*` / `QWEN_*`. Keep `QWEN3_NEWS_RELEVANCE_RULE` and `Qwen3NewsRelevanceRuleTest` named `QWEN3_*` / `Qwen3*` because that rule now genuinely applies only to `Qwen3_1_7B`.
5. **Signed-release smoke on `emulator-5558` with pre-authorized temporary threshold guard:** `emulator-5558` runs signed 1.3.2/36 (`7c928de3…` release cert, `Qwen3_1_7B` ready) and is the only running emulator compatible with a same-cert `install -r` of the signed 1.3.3 APK (`5590` uses debug cert `f1849f41…`). Because `5558` `/data` has ~443 MiB free (93% used), if `install -r` fails with `INSUFFICIENT_STORAGE` after `pm trim-caches 4G`, temporarily set `settings put global sys_storage_threshold_percentage 1` during `install -r` and immediately restore `null` (`settings delete global sys_storage_threshold_percentage`), matching the validated 1.3.2 procedure with no uninstall, data wipe, or AVD resize.
6. **Two local commits on `work/from-7587164`, no push:**
   - **Commit 1 (Source commit, before `assembleRelease`):** 1.3.3 `app/` production + test files, `app/build.gradle.kts` (`1.3.3`/`37`), `CHANGELOG.md`, and this plan file—so `GraceLauncher-1.3.3-signed.apk` is built from a clean, recorded `app/` source commit.
   - **Commit 2 (Docs & evidence commit, after `5558` smoke):** `AGENTS.md`, `tasks.md`, the relocated Dec-16 patches, and the uncommitted Dec-16 harness docs/specs/plans, leaving older unrelated dirty/untracked files unstaged. Do not push.

## Technical Decisions
### Environment & Tooling
```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export ANDROID_USER_HOME=/Users/susuresh/.android
BT=/opt/homebrew/share/android-commandlinetools/build-tools/36.1.0
ADB=/opt/homebrew/bin/adb
V=1.3.3
OUT=app/build/reports/release-$V
```
*(Verify `BT` against `local.properties` `sdk.dir` if needed; default shell Java is 17, so `JAVA_HOME` must point to JDK 21 for every Gradle invocation.)*

### Patch Relocation Map (T1 — before any Gradle run)
Copy with exact byte preservation (`cp -p` + `cmp -s`), keeping originals in `app/build/` untouched:
- `app/build/reports/harness-loop/20261216-qwen3/frontier.patch` → `docs/harness-optimization/runs/20261216-qwen3/frontier.patch`
- `app/build/reports/harness-loop/20261216-qwen25-transfer/qwen-family.patch` → `docs/harness-optimization/runs/20261216-qwen25-transfer/qwen-family.patch`
- `app/build/reports/harness-loop/20261216-qwen25-transfer/qwen25-extension.patch` → `docs/harness-optimization/runs/20261216-qwen25-transfer/qwen25-extension.patch`

Update `.patch` path references in:
1. `AGENTS.md` (line 3)
2. `tasks.md` (Pending + 2026-12-16 lines referencing the three `.patch` paths)
3. `docs/harness-optimization/runs/20261216-qwen3/summary.md` (split `{summary.md,frontier.patch}` so `summary.md` still points to `app/build/reports/harness-loop/20261216-qwen3/summary.md` while `frontier.patch` points to `docs/harness-optimization/runs/20261216-qwen3/frontier.patch`)
4. `docs/harness-optimization/runs/20261216-qwen25-transfer/summary.md` (update `.patch` paths to `docs/harness-optimization/runs/20261216-qwen25-transfer/...`, keeping report-dir references pointing to `app/build/reports/...`)
5. `assets/plans/2026-12-16-qwen25-transfer-measurement.md` (update `.patch` file references while keeping report-dir output references accurate)

### Exact Qwen-Family Production Code Shape
Inspect `docs/harness-optimization/runs/20261216-qwen25-transfer/qwen-family.patch` first and preserve every prompt string character-for-character, applying ONLY the three approved deltas (no `Qwen3FigureNote`, `QWEN3_NEWS_RELEVANCE_RULE` on `Qwen3_1_7B` only, and `Qwen*`/`isQwen` naming):

1. **`app/src/main/java/com/galaxyrio/gracelauncher/assistant/ModelPrompts.kt`:**
   - Helper:
     ```kotlin
     internal fun isQwen(model: AssistantModel): Boolean =
         model == AssistantModel.Qwen3_1_7B || model == AssistantModel.Qwen2_5_1_5B
     ```
   - Constants (exact prompt strings from `qwen-family.patch`):
     - `QWEN3_NEWS_RELEVANCE_RULE`:
       `"Before answering, check each numbered item: keep only items that are about the exact topic or category the user asked for, and skip all others. A shared word or place name alone does not make an item relevant. If no item is about the requested topic, reply only that the retrieved news has nothing on it, and list no items."`
     - `QWEN_SAVED_LEAD_CITATION_RULE`:
       `"Begin your reply with the bracketed number of the source you describe, for example \"[3] states that ...\", never \"Source 3\"."`
     - `QWEN_CITATION_RULE`:
       `"When answering from numbered sources, end every factual sentence with the bracketed number of the source that states it, like [1] or [2]. Do not write phrases like 'the first source' or 'the excerpts'; use the bracketed number instead."`
     - `QWEN_WIKI_TOPIC_RULE`:
       `"For query_wikipedia, topic must be the specific named work, place, event or thing that appears in the question, never a person or answer you guess from memory."`
   - Dispatchers (verify exact newline/spacing separators against `qwen-family.patch` before finalizing):
     - `modelRetrievalInstructions(model, system, source, firstReply)`:
       - `AssistantModel.Qwen3_1_7B` → `qwenRetrievalInstructions(system, source, firstReply)`
       - `AssistantModel.Qwen2_5_1_5B` → `qwenRetrievalInstructions(qwen25RetrievalInstructions(system, source, firstReply), source, firstReply)`
       - `else` (`Gemma4`, `Gemma4E4B`) → `system` unchanged
       - Where `qwenRetrievalInstructions` appends `QWEN_WIKI_TOPIC_RULE` when `firstReply && source == ChatSource.WIKIPEDIA`, appends `QWEN_CITATION_RULE` when `!firstReply && source == ChatSource.WEB`, and otherwise returns its input unchanged; and `qwen25RetrievalInstructions` preserves the exact 1.3.2 Qwen2.5 retrieval body.
     - `modelNewsInstructions(model, system)`:
       - `AssistantModel.Qwen3_1_7B` → appends `QWEN3_NEWS_RELEVANCE_RULE` (matching `qwen-family.patch`'s exact separator)
       - `AssistantModel.Qwen2_5_1_5B` → `system + "\nIf no numbered item answers the question, say that; never answer from memory."` (exact 1.3.2 behavior; **no** `QWEN3_NEWS_RELEVANCE_RULE`)
       - `else` (`Gemma4`, `Gemma4E4B`) → `system` unchanged
     - `modelSavedInstructions(model, system)`:
       - `AssistantModel.Gemma4`, `AssistantModel.Gemma4E4B` → `system + "\nRepeat each source's exact Headline in your answer, followed by its summary and numbered citation."` (exact 1.3.2 behavior)
       - `isQwen(model)` → appends `QWEN_SAVED_LEAD_CITATION_RULE` (matching `qwen-family.patch`'s exact separator)
       - `else` → `system`

2. **`app/src/main/java/com/galaxyrio/gracelauncher/assistant/QwenWikiFinalNote.kt` (new):**
   - `internal object QwenWikiFinalNote` with `KEY = "app_note"` and exact `NOTE` string from `qwen-family.patch`:
     `"Retrieval is finished and no tools remain. Do not write any tool call or JSON. Answer the user's question now in plain sentences using only the numbered text above, ending each factual sentence with its source number like [1]. If that text does not answer it, say so."`
   - `apply(model: AssistantModel, wiki: Boolean, nextPassHasTools: Boolean, result: Map<String, String>): Map<String, String>`: adds `KEY to NOTE` only when `isQwen(model) && wiki && !nextPassHasTools && "error" !in result && KEY !in result`; otherwise returns `result` unchanged.

3. **`app/src/main/java/com/galaxyrio/gracelauncher/assistant/WebTurn.kt`:**
   - **Do NOT modify `onResponse(replyText)`** (lines 128–129 stay untouched; no `Qwen3FigureNote`).
   - Immediately before `onDetails(sources.toList(), warning)` / `Message.tool(...)` at the bottom of the tool loop (matching `qwen-family.patch` F:158–165), apply:
     ```kotlin
     toolResult = QwenWikiFinalNote.apply(
         env.selected, wiki, step + 1 < 2 && warning.isBlank(), toolResult
     )
     ```

### Release Signing & Static Verification (`app/build/reports/release-1.3.3/`)
Follow `AGENTS.md` and the 1.3.1/1.3.2 release procedure:
```sh
mkdir -p "$OUT"
bash ./gradlew :app:assembleRelease --console=plain
"$BT/zipalign" -P 16 -f -v 4 app/build/outputs/apk/release/app-release-unsigned.apk "$OUT/GraceLauncher-$V-aligned-unsigned.apk" > "$OUT/zipalign-build.txt"
"$BT/apksigner" sign \
  --ks "$HOME/.local/share/grace-launcher/signing/grace-launcher-current.p12" \
  --ks-key-alias grace-launcher \
  --ks-pass "file:$HOME/.local/share/grace-launcher/signing/grace-launcher-current.password" \
  --out "$OUT/GraceLauncher-$V-signed.apk" \
  "$OUT/GraceLauncher-$V-aligned-unsigned.apk"
"$BT/apksigner" verify --min-sdk-version 24 --verbose --print-certs "$OUT/GraceLauncher-$V-signed.apk" > "$OUT/verify-v2-v3.txt"
"$BT/zipalign" -c -P 16 -v 4 "$OUT/GraceLauncher-$V-signed.apk" > "$OUT/zipalign.txt"
"$BT/aapt" dump badging "$OUT/GraceLauncher-$V-signed.apk" > "$OUT/badging.txt"
shasum -a 256 "$OUT/GraceLauncher-$V-signed.apk" > "$OUT/sha256.txt"
```
- **CRITICAL:** Omit `--key-pass` (reusing the single-line password file for both `--ks-pass` and `--key-pass` fails with EOF). Never read, print, or log `.env`, `auth.json`, or `grace-launcher-current.password`.
- Also verify and log in `$OUT/`:
  - **DEX retention (`dex-keep.txt`):** `MobileActionTools`, `WebSearchTools.search_web`, `WikipediaTools` query/read methods, three `BundledPdfOcr` JNI methods, four LiteRT `onMessage` callbacks, `@Tool` / `@ToolParam` runtime annotations, and `MethodParameters` counts (compare with 1.3.1/1.3.2: 13 `@Tool` methods, ~403 `MethodParameters`; reuse `app/build/reports/release-1.3.2/` or `release-1.2.18/check-dex.py` helper if present).
  - **OCR asset (`ocr-sha256.txt`):** packaged `assets/tessdata/eng.traineddata` is `4,113,088` B, SHA-256 `7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2`.
  - **Static ELF 16 KiB check (`elf-align.txt`):** 14 ELF64 libraries pass 16 KiB `PT_LOAD` alignment/congruence; 4 ELF32 pass; 8 inherited ELF32 OCR libraries remain 4 KiB (static check only, 16 KiB runtime unverified).
  - Write `$OUT/summary.md` recording Commit 1 source SHA, APK bytes, SHA-256, cert SHA-256, JVM/lint results, static checks, and `5558` smoke results.

### `emulator-5558` Update-Install & Storage Guard
1. Confirm `emulator-5558` is running (`$ADB devices -l`). Record pre-install state (do not mutate anything yet):
   - Installed `com.galaxyrio.gracelauncher` `versionName`/`versionCode` (expected `1.3.2`/`36`) and signing cert (`7c928de3824f4c6d91056d5e5615c5cb5414fece82643c0930c0ca600f583a0b`). Stop and report if the cert differs.
   - `/data` free space (`df -k /data`).
   - Presence of `Qwen3_1_7B` model + `.sha256` sidecar in `noBackupFilesDir/assistant-models/` and existence-only check of Health vault files (never print token/vault contents).
   - DNS reachability (`api.tavily.com`, `en.wikipedia.org`, `findethics-health-dashboard.hf.space`).
2. Try `$ADB -s emulator-5558 install -r "$OUT/GraceLauncher-1.3.3-signed.apk"`.
3. If `install -r` fails with `INSTALL_FAILED_INSUFFICIENT_STORAGE`:
   - Run `$ADB -s emulator-5558 shell pm trim-caches 4G` and retry `install -r`.
   - If still rejected by `INSUFFICIENT_STORAGE`, record `$ADB -s emulator-5558 shell settings get global sys_storage_threshold_percentage` (expected `null`), then run inside a shell `trap` that always deletes/restores the setting on exit:
     ```sh
     orig_thresh=$("$ADB" -s emulator-5558 shell settings get global sys_storage_threshold_percentage | tr -d '\r')
     restore_thresh() {
       if [ "$orig_thresh" = "null" ] || [ -z "$orig_thresh" ]; then
         "$ADB" -s emulator-5558 shell settings delete global sys_storage_threshold_percentage >/dev/null
       else
         "$ADB" -s emulator-5558 shell settings put global sys_storage_threshold_percentage "$orig_thresh" >/dev/null
       fi
     }
     trap restore_thresh EXIT
     "$ADB" -s emulator-5558 shell settings put global sys_storage_threshold_percentage 1
     "$ADB" -s emulator-5558 install -r "$OUT/GraceLauncher-1.3.3-signed.apk"
     restore_thresh
     trap - EXIT
     ```
   - Verify `settings get global sys_storage_threshold_percentage` returned to `null` (or `$orig_thresh`).
   - **NEVER** uninstall `com.galaxyrio.gracelauncher`, clear app data, delete model/Health/Notes data, or attempt an AVD disk resize.
4. Verify post-install `versionName=1.3.3`, `versionCode=37`, and device `base.apk` SHA-256 matches `$OUT/GraceLauncher-1.3.3-signed.apk`.

## Relevant Files
### Relocated Patches & Updated Docs (Commit 2)
- `docs/harness-optimization/runs/20261216-qwen3/frontier.patch` (copied from `app/build/reports/harness-loop/20261216-qwen3/frontier.patch`)
- `docs/harness-optimization/runs/20261216-qwen25-transfer/qwen-family.patch` (copied from `app/build/reports/harness-loop/20261216-qwen25-transfer/qwen-family.patch`)
- `docs/harness-optimization/runs/20261216-qwen25-transfer/qwen25-extension.patch` (copied from `app/build/reports/harness-loop/20261216-qwen25-transfer/qwen25-extension.patch`)
- `AGENTS.md` — update Dec-16 `.patch` paths + add 2026-12-16 Grace `1.3.3/37` current-state entry.
- `tasks.md` — update Dec-16 `.patch` paths, resolve landed Qwen pending item, and append Grace `1.3.3/37` release & `5558` smoke evidence.
- `docs/harness-optimization/runs/20261216-qwen3/summary.md` — update `frontier.patch` path reference.
- `docs/harness-optimization/runs/20261216-qwen25-transfer/summary.md` — update `qwen-family.patch` and `qwen25-extension.patch` path references.
- `assets/plans/2026-12-16-qwen25-transfer-measurement.md` — update `.patch` path references; stage alongside `assets/plans/2026-12-15-harness-qwen3-run.md` and `docs/harness-optimization/SPEC-{grace-eval,harness-loop,harness-target-model}.md`.

### App Production, Tests & Release Metadata (Commit 1)
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/ModelPrompts.kt` — `isQwen(model)`, `qwenRetrievalInstructions`, `qwen25RetrievalInstructions`, `QWEN_CITATION_RULE`, `QWEN_WIKI_TOPIC_RULE`, `QWEN_SAVED_LEAD_CITATION_RULE`, and Qwen3-only `QWEN3_NEWS_RELEVANCE_RULE`.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/QwenWikiFinalNote.kt` (new) — Qwen-family final Wikipedia tool-response `app_note`.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/WebTurn.kt` — call `QwenWikiFinalNote.apply(...)` on tool responses; keep `onResponse(replyText)` unchanged.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/ModelPromptRegressionTest.kt` — update saved-instructions check for Qwen3/Qwen2.5 and assert both `Gemma4` and `Gemma4E4B` prompts remain unchanged.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/QwenCitationRuleTest.kt` (new) — Web post-retrieval `[N]` citation rule for Qwen3 & Qwen2.5; `Gemma4` & `Gemma4E4B` unchanged.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/Qwen3NewsRelevanceRuleTest.kt` (new) — `QWEN3_NEWS_RELEVANCE_RULE` applied to `Qwen3_1_7B` only; `Qwen2_5_1_5B`, `Gemma4`, and `Gemma4E4B` unchanged from 1.3.2.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/QwenSavedLeadCitationRuleTest.kt` (new) — `"source N"` `[N]` lead rule for Qwen3 & Qwen2.5; `Gemma4` & `Gemma4E4B` keep their exact-headline rule unchanged.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/QwenWikiFinalNoteTest.kt` (new) — `QwenWikiFinalNote` behavior for Qwen3, Qwen2.5, `Gemma4`, `Gemma4E4B`, error maps, remaining tools, non-wiki turns, and existing `app_note` preservation.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/QwenWikiTopicRuleTest.kt` (new) — first-pass Wikipedia topic anchor rule for Qwen3 & Qwen2.5 (preserving Qwen2.5's retrieval prefix); `Gemma4` & `Gemma4E4B` unchanged.
- `app/build.gradle.kts` — `versionCode = 37`, `versionName = "1.3.3"`.
- `CHANGELOG.md` — add `## 1.3.3` release notes at top.
- `assets/plans/2026-12-16-grace-1-3-3-qwen-release.md` — this plan.

## Acceptance Criteria
### Automated & Implementer-Owned
1. All three Dec-16 `.patch` files exist byte-identically under `docs/harness-optimization/runs/20261216-{qwen3,qwen25-transfer}/` before any Gradle command runs, and `.patch` path references in the 5 docs point to the new `docs/harness-optimization/runs/...` paths.
2. **TDD RED:** With only the 6 test files created/modified (before production edits), the focused unit test run fails (compile or assertion failure recorded).
3. **TDD GREEN:** After editing `ModelPrompts.kt`, `QwenWikiFinalNote.kt`, and `WebTurn.kt`, the focused unit test run passes; `Qwen3FigureNote` is absent from `app/src/`.
4. Unit tests explicitly verify:
   - `isQwen(Qwen3_1_7B) == true`, `isQwen(Qwen2_5_1_5B) == true`, `isQwen(Gemma4) == false`, `isQwen(Gemma4E4B) == false`.
   - `Gemma4` and `Gemma4E4B` outputs from `modelRetrievalInstructions`, `modelNewsInstructions`, `modelSavedInstructions`, and `QwenWikiFinalNote.apply` are completely unchanged from 1.3.2.
   - Both `Qwen3_1_7B` and `Qwen2_5_1_5B` receive `QWEN_WIKI_TOPIC_RULE`, `QWEN_CITATION_RULE`, `QWEN_SAVED_LEAD_CITATION_RULE`, and `QwenWikiFinalNote`, while `Qwen2_5_1_5B` preserves its 1.3.2 date/entity/tool-call retrieval instructions.
   - Only `Qwen3_1_7B` receives `QWEN3_NEWS_RELEVANCE_RULE`; `Qwen2_5_1_5B` retains only its 1.3.2 News abstention sentence.
5. Full `:app:testDebugUnitTest` (0 failures; report total count) and `:app:lintDebug` (0 errors) pass under JDK 21.
6. **Commit 1** on `work/from-7587164` contains only the 11 release-source files + this plan file (`git diff Commit1 -- app/` is empty when `assembleRelease` runs). No tool attribution in commit messages.
7. Signed APK `app/build/reports/release-1.3.3/GraceLauncher-1.3.3-signed.apk` builds cleanly via `:app:assembleRelease` (R8) and passes:
   - `zipalign -c -P 16`
   - `apksigner verify --min-sdk-version 24` (v2 & v3 true, cert SHA-256 `7c928de3824f4c6d91056d5e5615c5cb5414fece82643c0930c0ca600f583a0b`)
   - `aapt dump badging` (`package: name='com.galaxyrio.gracelauncher' versionCode='37' versionName='1.3.3'`, non-debuggable)
   - DEX retention (`MobileActionTools`, `WebSearchTools.search_web`, `WikipediaTools`, `BundledPdfOcr`, LiteRT `onMessage`, `@Tool` & `MethodParameters`)
   - OCR `assets/tessdata/eng.traineddata` SHA-256 `7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2`
   - Static 16 KiB ELF64 pass (14/14 ELF64; 8 inherited 4 KiB ELF32 OCR libs documented).
8. `emulator-5558` update-install (`install -r`) succeeds with installed `base.apk` SHA-256 matching `GraceLauncher-1.3.3-signed.apk`, `sys_storage_threshold_percentage` restored to `null` (if touched), existing Qwen3 model + data preserved, and non-visual `adb`/`uiautomator dump`/`logcat` smoke recorded for:
   - Home load after update
   - Plain chat (`"What is 12 times 7?"`)
   - `/web` sourced query (`"/web How many people live in Tokyo?"`, checking web cards + `[N]` citations)
   - `"source 1"` follow-up on the sourced `/web` reply (checking tool-free reply leading with `[1]`)
   - `/wikipedia` query (`"/wikipedia What is the capital of Australia?"`, PASS with Wikipedia card + `[N]` citations or documented accepted Qwen3 fail-closed limitation)
   - `/news` summarized query (e.g., `"/news"` followed by `"Any technology news?"` or `"/world-news"` cards check + `/news` summary check, exercising Qwen3 News path)
   - Health source check if Health token exists (`"How did I sleep last night?"` → `"Live card shown"` only, no personal metrics or token logged; `SKIPPED` if no token)
   - `/clear` and `Back`, plus `0` crash markers (`FATAL EXCEPTION`, `ANR in com.galaxyrio.gracelauncher`, `SIGABRT`) in `logcat` since install.
9. **Commit 2** on `work/from-7587164` records complete evidence in `tasks.md` and `AGENTS.md` alongside the relocated patches and Dec-16 harness docs/plans, leaving older unrelated dirty/untracked files untouched and `HEAD` unpushed.

### User-Owned Verification
- Visual QA of the UI, typography, cards, and layout (implementer must NOT take screenshots or perform visual QA).
- Physical Unihertz Titan 2 Elite installation, GPU runtime behavior, and manual acceptance.
- Runtime 16 KiB page-size kernel verification.

## Tests to Add/Run
- **Focused TDD command (run at T2 for RED and T3 for GREEN):**
  ```sh
  JAVA_HOME=/opt/homebrew/opt/openjdk@21 ANDROID_USER_HOME=/Users/susuresh/.android \
    bash ./gradlew :app:testDebugUnitTest \
      --tests 'com.galaxyrio.gracelauncher.assistant.ModelPromptRegressionTest' \
      --tests 'com.galaxyrio.gracelauncher.assistant.QwenCitationRuleTest' \
      --tests 'com.galaxyrio.gracelauncher.assistant.Qwen3NewsRelevanceRuleTest' \
      --tests 'com.galaxyrio.gracelauncher.assistant.QwenSavedLeadCitationRuleTest' \
      --tests 'com.galaxyrio.gracelauncher.assistant.QwenWikiFinalNoteTest' \
      --tests 'com.galaxyrio.gracelauncher.assistant.QwenWikiTopicRuleTest'
  ```
- **Full pre-release verification command (run once at T4):**
  ```sh
  JAVA_HOME=/opt/homebrew/opt/openjdk@21 ANDROID_USER_HOME=/Users/susuresh/.android \
    bash ./gradlew :app:testDebugUnitTest :app:lintDebug
  ```
- **Release build command (run once at T5 on clean `app/` after Commit 1):**
  ```sh
  JAVA_HOME=/opt/homebrew/opt/openjdk@21 ANDROID_USER_HOME=/Users/susuresh/.android \
    bash ./gradlew :app:assembleRelease --console=plain
  ```
- **Final verification owner:** the single implementer subagent. Actual counts, hashes, and `uiautomator dump` / `logcat` text outcomes are required. Do **not** perform screenshots, browser checks, or visual verification, and do **not** run `HostEvalTest`, harness-loop suites, or `connectedDebugAndroidTest`.

## Scope Guardrails
- **Secrets & credentials:** Never read, print, copy, or stage `.env`, `auth.json`, `~/.local/share/grace-launcher/signing/grace-launcher-current.password`, or Health MCP token files/values.
- **Frozen harness & worktrees:** Do not modify benchmark tasks/rubrics/judge/`tools/harness-*`, and do not touch, clean, or delete `../GraceLauncher-qwen25-transfer` or any other worktree. Do not run `gradle clean`.
- **Gemma invariance:** Do not alter `TurnPrompts.kt`, `TurnEvidence.kt`, or any `Gemma4` / `Gemma4E4B` prompt or turn-execution path.
- **Emulator safety:** Never touch `emulator-5590`, `RF8N201KN4H` (physical Samsung device attached to `adb`), or any emulator other than `emulator-5558`. Always pass `-s emulator-5558` explicitly to every `adb` command! On `5558`, never uninstall Grace, clear app data, touch Notes, delete models/tokens, or resize the AVD.
- **Git hygiene:** Stage files by explicit path only (`git add <path>...`), never `git add -A` or `git add .`. Leave unrelated untracked/modified files (`handoffs/*`, `.agents/`, `TDD/2026-12-11-grace-1.3.1-release.md`, `PhotosPartialIndexIntegrationTest.kt`, `assets/audits/`, `assets/don-t-train-the-model-evolve-the-harness.pdf`, older `assets/plans/2026-11-*` and `2026-12-11-*`, `specs/*`) untouched. Never `git push`, and never include tool/AI attribution in commit messages.

## Open Questions & Risks
- **Unmeasured delta from dropping `Qwen3FigureNote` and Qwen2.5 News rule:** Because the benchmark and judge are frozen, removing `Qwen3FigureNote` (candidate 8, `+0.0267` dev on Qwen3) and excluding `Qwen2_5_1_5B` from `QWEN3_NEWS_RELEVANCE_RULE` (`−0.0667` News pooled in transfer) are deliberate engineering judgments documented in `tasks.md` and `AGENTS.md`, not re-scored on held-out.
- **Accepted Qwen3 Wikipedia limitation:** Even with `QWEN_WIKI_TOPIC_RULE` and `QwenWikiFinalNote`, 1.7B Qwen3 on CPU can occasionally fail closed on Wikipedia citations; per `AGENTS.md`, a fail-closed Wikipedia reply on Qwen3 is recorded as `KNOWN-LIMITATION`, not a release blocker.
- **Inherited 4 KiB ELF32 OCR libs:** As in 1.3.0–1.3.2, all 14 ELF64 libraries pass 16 KiB static alignment while 8 inherited 32-bit Tesseract/OCR libraries remain 4 KiB; 16 KiB kernel runtime remains unverified.

## Implementation Task List
Serial execution by a single implementer owning all tasks and final verification:

- [ ] **T1 — Backup Dec-16 patches & update doc paths (pre-Gradle):** Copy `20261216-qwen3/frontier.patch` and `20261216-qwen25-transfer/{qwen-family.patch,qwen25-extension.patch}` from `app/build/reports/harness-loop/` into `docs/harness-optimization/runs/20261216-{qwen3,qwen25-transfer}/`, verify `cmp -s`, and update `.patch` references in `AGENTS.md`, `tasks.md`, both Dec-16 `summary.md` files, and `assets/plans/2026-12-16-qwen25-transfer-measurement.md`.
- [ ] **T2 — TDD RED (Qwen-family & Gemma-invariance unit tests):** Inspect the backed-up `qwen-family.patch` for exact prompt strings and test cases. Add `QwenCitationRuleTest.kt`, `Qwen3NewsRelevanceRuleTest.kt`, `QwenSavedLeadCitationRuleTest.kt`, `QwenWikiFinalNoteTest.kt`, `QwenWikiTopicRuleTest.kt`, and update `ModelPromptRegressionTest.kt` (covering `Qwen3_1_7B`, `Qwen2_5_1_5B`, `Gemma4`, and `Gemma4E4B`; omitting `Qwen3FigureNoteTest`). Run the focused Gradle unit test command and verify RED failure.
- [ ] **T3 — TDD GREEN (Production Qwen-family changes):** Implement `isQwen(model)` and Qwen rules in `ModelPrompts.kt` (`QWEN3_NEWS_RELEVANCE_RULE` on `Qwen3_1_7B` only; shared `QWEN_*` rules on `isQwen`), create `QwenWikiFinalNote.kt`, and wire `QwenWikiFinalNote.apply(...)` in `WebTurn.kt` without touching `onResponse(replyText)`. Run the focused Gradle unit test command and verify GREEN.
- [ ] **T4 — Version bump, Changelog, full JVM + Lint, and Commit 1:** Update `app/build.gradle.kts` to `versionCode = 37` / `versionName = "1.3.3"`, add `## 1.3.3` to `CHANGELOG.md`, run `:app:testDebugUnitTest :app:lintDebug` (0 failures, 0 lint errors), stage only the 11 release files + `assets/plans/2026-12-16-grace-1-3-3-qwen-release.md` by explicit path, verify `git diff -- app/` is empty, and commit locally (`Release Grace 1.3.3: Qwen-family retrieval, citation, and Qwen3 News rules`).
- [ ] **T5 — Build, align, sign & verify `GraceLauncher-1.3.3-signed.apk`:** Run `:app:assembleRelease --console=plain`, 16 KiB `zipalign`, `apksigner sign` (omitting `--key-pass`), and log v2/v3 cert (`7c928de3…`), ZIP16, badging (`1.3.3`/`37`, non-debuggable), DEX retention, OCR `eng.traineddata` SHA-256, static ELF alignment, and APK SHA-256 under `app/build/reports/release-1.3.3/`.
- [ ] **T6 — Update-install & smoke signed 1.3.3 on `emulator-5558`:** Always passing `-s emulator-5558` (never touching `RF8N201KN4H` or `emulator-5590`), record pre-install state, run `install -r` (using `pm trim-caches 4G` and the trapped temporary `sys_storage_threshold_percentage=1` → restore `null` guard if `INSUFFICIENT_STORAGE`), verify installed `1.3.3`/`37` + `base.apk` SHA-256, and run non-visual `adb`/`uiautomator dump`/`logcat` smoke across Home, plain chat, `/web`, `"source 1"`, `/wikipedia`, `/news` (plus `/world-news`), Health Live (if token present, no values logged), `/clear`, `Back`, and `0` crash markers.
- [ ] **T7 — Evidence docs & Commit 2 (no push):** Write `app/build/reports/release-1.3.3/summary.md`, update `tasks.md` and `AGENTS.md` (plus task checkboxes in this plan), stage by explicit path (`AGENTS.md`, `tasks.md`, `docs/harness-optimization/runs/20261216-qwen3/`, `docs/harness-optimization/runs/20261216-qwen25-transfer/`, `docs/harness-optimization/SPEC-{grace-eval,harness-loop,harness-target-model}.md`, `assets/plans/2026-12-15-harness-qwen3-run.md`, `assets/plans/2026-12-16-qwen25-transfer-measurement.md`, `assets/plans/2026-12-16-grace-1-3-3-qwen-release.md`), commit locally (`Record Grace 1.3.3/37 release evidence and Dec-16 harness artifacts`), verify unrelated files remain unstaged and `HEAD` is not pushed.
