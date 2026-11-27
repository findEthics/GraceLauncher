# Audit fixes — Group C: agenda / calendar (findings 12, 13, 14)

## Overview
A read-only ponytail audit (2026-11-27) found 15 issues; the user approved fixing all of them in parallel. This plan is **Group C**. Groups A and B run at the same time in other worktrees on disjoint files. Findings are from static reading, not reproduced; for each, write a test that proves it (RED), then fix (GREEN). If a test shows a finding is **not real**, don't change code for it; report "not reproduced" with the test as evidence.

**Work only in the worktree `/Users/susuresh/genie/grace-launcher/GraceLauncher-audit-c`** (branch `fix/audit-c`, based on commit `02d203d` = release 1.2.19). `.env` and `local.properties` are symlinks to the main repo's ignored files — never print, log, or commit them. Read that worktree's `AGENTS.md` first. Do not touch the main repo directory or other worktrees.

## Business & UX Decisions
- Agenda must show every event on every displayed date, in the current time zone. No visual/layout changes.

## Findings and required fixes
Paths relative to `app/src/main/java/com/galaxyrio/gracelauncher/`.

12. **DST truncates the agenda's last day** (`data/CalendarRepository.kt:13–14,25–30`). Query spans 14 × 24 h but the agenda shows 14 local dates. Berlin, query at 2026-10-20 00:15 → end 2026-11-02 23:15 (clocks go back on 2026-10-25) → a 23:30 event on 2 Nov is missed.
   - Fix: compute the query end as local midnight after the last displayed date (`ZonedDateTime` in the system zone), keeping the existing padding for UTC all-day events. Extract the range computation as a small pure function taking `now` + `ZoneId` if needed for testing.
   - Test: Europe/Berlin at 2026-10-20T00:15 → range end ≥ 2026-11-03T00:00 local; a spring-forward case too (2026-03-29).
13. **Zero-length midnight events vanish** (`data/ScheduleEvent.kt:42–47`). start == end == 2026-11-28T00:00 → `lastDay` = 27 Nov (end − 1 ns) → loop skips. Home's `visibleScheduleEvents` supports instant events, so views disagree.
   - Fix: when end ≤ start, last day = start date; subtract 1 ns only for positive-duration events.
   - Test: midnight instant event appears on 28 Nov; a normal 00:00–00:00-next-day event still covers only its start date; all-day events unchanged.
14. **Agenda formatter keeps the old time zone** (`ui/overlays/AgendaSheet.kt:190–193,209–210`). `remember` keyed on locale + 12/24 h but not zone.
   - Fix: include the current `ZoneId` (as read wherever date grouping reads it, e.g. `ZoneId.systemDefault()` per composition, or the existing zone source if there is one) in the `remember` keys, and pass that zone to the formatter.
   - Test: if a pure helper builds the formatter from (locale, is24h, zone), unit-test that the same instant formats differently for Europe/Berlin vs Europe/London. A Compose UI test is not required. Keep the change one or two lines.

## Technical Decisions
- `java.time` (minSdk 28). Tests use fixed `ZoneId.of("Europe/Berlin")`; never depend on the machine's default zone.
- Existing schedule tests: extend them (find `ScheduleEvent*Test` / calendar tests under `app/src/test/`).

## Relevant Files
`data/CalendarRepository.kt`, `data/ScheduleEvent.kt`, `ui/overlays/AgendaSheet.kt`, `ui/home/HomeScreen.kt` (read-only reference for `visibleScheduleEvents`), tests under `app/src/test/java/com/galaxyrio/gracelauncher/`.

## Acceptance Criteria
- C1. Each of 12, 13, 14: RED seen first, then GREEN; or "not reproduced" with evidence.
- C2. Full `bash ./gradlew :app:testDebugUnitTest` and `:app:lintDebug` PASS in the worktree.
- C3. Local commit(s) on `fix/audit-c` (clean message, no tool attribution, existing git identity). No push. Worktree clean afterwards.

## Tests to Add/Run
As listed + full JVM suite + lint. No device/emulator (no adb). No visual checks.

## Scope Guardrails
- Only these three files (plus tests and a minimal pure helper). **Do not touch** `assistant/**`, `server/**`, `tasks.md`, `AGENTS.md`, version, other UI.
- Never: adb, push, commit `.env`/`local.properties`, add dependencies, DB changes, change agenda preferences/behavior beyond the fixes (14-date window, empty-agenda rules in `HomeScreen.kt` stay).

## Implementation Task List
- [ ] Read worktree AGENTS.md + this plan; find existing schedule/calendar tests.
- [ ] 13 RED→GREEN.
- [ ] 12 RED→GREEN.
- [ ] 14 RED→GREEN.
- [ ] Full JVM + lint; commit on `fix/audit-c`; report RED→GREEN per finding, commands + results, SHA(s), files touched.
