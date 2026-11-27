# Audit fixes — Group B: assistant sources (findings 3, 4, 5, 6, 7, 8, 15)

## Overview
A read-only ponytail audit (2026-11-27) found 15 issues; the user approved fixing all of them in parallel. This plan is **Group B**. Groups A (memory/server/model download) and C (agenda) run at the same time in other worktrees on disjoint files. All findings are from static reading, not reproduced; for each, write a test that proves it (RED), then fix (GREEN). If a test shows a finding is **not real**, don't change code for it; report "not reproduced" with the test as evidence.

**Work only in the worktree `/Users/susuresh/genie/grace-launcher/GraceLauncher-audit-b`** (branch `fix/audit-b`, based on commit `02d203d` = release 1.2.19). `.env` and `local.properties` there are symlinks to the main repo's ignored files — never print, log, or commit them. Read that worktree's `AGENTS.md` first. Do not touch the main repo directory or other worktrees.

## Business & UX Decisions
- Privacy first: memory-derived content must never reach network tools (finding 3, Must fix); removing Health access must stop all use of that token's data (finding 4, Must fix).
- News (new in 1.2.19) must not answer with old or broken data (6, 7, 8).
- Smallest fixes; no UX changes beyond what each fix requires; no new strings unless needed.

## Findings and required fixes
Paths relative to `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`.

3. **Memory leaks into Web search via history** (`AssistantController.kt:659–683,801–825`; `WebTurn.kt:56–76`). Tool-enabled Web passes exclude the current memory block but keep earlier assistant answers. An earlier reply that repeated a saved home address can flow into the generated Tavily query ("pharmacies near there"). Only Notes turns are filtered today.
   - Fix: mark a `ChatTurn` whose inference received a non-empty memory block (e.g. `usedMemory: Boolean`, RAM-only like the rest of chat state); when building history for any **network-tool** pass (Web, Wikipedia tool passes), exclude those turns' answers (follow the existing Notes-turn filtering mechanism — reuse it, don't add a second one). Tool-free final passes may keep them (they don't leave the device). Also make sure News/Tavily fallback query never includes history (verify; it uses the question only).
   - Test: two-turn JVM test — turn 1 answered with memory containing an address; turn 2 Web → history given to the tool pass excludes turn 1's answer; a no-memory turn's answer is still included.
4. **Removed Health token still used** (`HealthTurn.kt:30–46`; `HealthVault.kt:62–83`). Request captures token A; user removes/replaces A mid-request; A's response is still cached and used.
   - Fix: after fetch, before caching/using results, re-check the current credential (token fingerprint/generation) under the same lock that remove/replace uses; if changed or removed, discard results and finish with the existing Unavailable path (no cache write).
   - Test: fake slow fetch; remove (and separately replace) token during it → no cache write, no inference with A's data.
5. **Health evidence budget not enforced for anomalies** (`HealthEvidence.kt:216–239`). 1,000 small anomaly records (fits HTTP cap) → ~9,300 estimated tokens → local inference rejects context.
   - Fix: append complete anomaly entries only while within the evidence budget; append a short omission marker (e.g. "+N more anomalies omitted").
   - Test: oversized anomaly fixture → evidence ≤ budget, marker present, first entries intact.
6. **News titles uncapped** (`NewsParser.kt:25–31`; `NewsArchive.kt:25–31`). Descriptions capped at 800 B, titles not.
   - Fix: cap title during parsing (300 UTF-8 bytes, cut on a character boundary, same helper as the description cap if one exists).
   - Test: 400 KB title → stored title ≤300 B, valid UTF-8.
7. **Offline News serves items older than 72 h** (`NewsRepository.kt:52–55,63–69`; `NewsQuery.kt:46–50`). Prune runs only on successful refresh.
   - Fix: apply the 72 h cutoff when selecting/returning archive items (relative to `now`), independent of refresh success. If nothing remains, the existing empty/Tavily-fallback/fixed-message path runs.
   - Test: archive of 10-day-old items + failing refresh → no stale items selected; fallback path taken.
8. **Future-dated items stay on top** (`NewsParser.kt:29–31`; `NewsArchive.kt:25`; `NewsTurn.kt:18–20`).
   - Fix: when parsing, if `publishedAt > fetchedAt + 1 h`, use `fetchedAt`.
   - Test: item dated 2099 → timestamp = fetch time; item 30 min in future → kept as is.
15. **Dead Wikipedia code** (`WikipediaSearch.kt:83–88,125–185`). `search`/`parse` have no callers; `requestUrl` only test callers; live path is `WikipediaReader` + `WikipediaSearch.fetch`.
   - Fix: grep the whole tree again (incl. tests, androidTest, reflection, proguard rules); delete unused methods; move any still-valuable URL/validation assertions to tests of the live code; delete obsolete tests. Keep R8 keep rules for `WikipediaTools` untouched.
   - Not a TDD item (deletion): evidence = grep output + suite still green.

Also, if small and isolated, fix the cosmetic issue seen in the 1.2.19 smoke: a tech-news reply showed a literal `&#10;` (likely an un-decoded HTML entity in a News description or Tavily excerpt passed to evidence). Write a test with a description containing `&#10;`/`&amp;` → evidence text decoded/whitespace-normalized. If the cause isn't in News/Web evidence code, report it and skip.

## Technical Decisions
- Reuse existing helpers (UTF-8 byte truncation, TokenEstimate, Notes history filter). No new dependencies.
- Keep Web Tavily params and Web prompts unchanged.

## Relevant Files
`AssistantController.kt`, `AssistantChatState.kt`, `WebTurn.kt`, `HealthTurn.kt`, `HealthVault.kt`, `HealthEvidence.kt`, `NewsParser.kt`, `NewsArchive.kt`, `NewsRepository.kt`, `NewsQuery.kt`, `NewsTurn.kt`, `WikipediaSearch.kt`; tests in `app/src/test/java/com/galaxyrio/gracelauncher/assistant/` (`HealthTurnTest`, `HealthEvidenceTest`, `HealthVaultTest`, `News*Test`, `WebFollowUpTest`, Wikipedia tests), fixtures `app/src/test/resources/news/`, `HealthFixtures.kt`.

## Acceptance Criteria
- B1. Each of 3, 4, 5, 6, 7, 8: RED test seen failing first, then GREEN; or "not reproduced" with evidence. 15: deleted with grep evidence. Cosmetic `&#10;`: fixed with test, or reported as out of scope.
- B2. Full `bash ./gradlew :app:testDebugUnitTest` and `:app:lintDebug` PASS in the worktree; `ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug` PASS.
- B3. Local commit(s) on `fix/audit-b` (clean message, no tool attribution, existing git identity). No push. Worktree clean afterwards.

## Tests to Add/Run
As listed per finding + full JVM suite, lint, debug build. No device/emulator work (no adb). No visual checks.

## Scope Guardrails
- Only files needed for these findings. **Do not touch** `assistant/memory/**`, `ModelFiles.kt`, `server/**` (Group A), `data/**`, `ui/**` (Group C), `tasks.md`, `AGENTS.md`, version in `app/build.gradle.kts`, `app/proguard-rules.pro`.
- Never: adb/emulators, push, commit `.env`/`local.properties`, add dependencies, DB schema changes, change Tavily params/Web prompts.

## Open Questions & Risks
- Finding 3 may also apply to Wikipedia tool passes; apply the same filter to every network-tool history builder, and list them in the report.

## Implementation Task List
- [ ] Read worktree AGENTS.md + this plan.
- [ ] 3 RED→GREEN. 
- [ ] 4 RED→GREEN. 
- [ ] 5 RED→GREEN.
- [ ] 6, 7, 8 RED→GREEN.
- [ ] `&#10;` cosmetic (if in scope).
- [ ] 15 deletion with grep evidence.
- [ ] Full JVM, lint, debug build; commit on `fix/audit-b`; report RED→GREEN per finding, commands + results, SHA(s), files touched.
