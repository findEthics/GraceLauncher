# Spec + Plan: News chat source (RSS archive, Tavily fallback) — V1

## Overview
Web answers on Titan 2 Elite are much slower than on the emulator. Code inspection shows a Web reply is **model-driven**: pass 1 = model writes a `search_web` tool call, app calls Tavily, pass 2 (sometimes 3) = model answers; all Web output is **buffered**, not streamed. On a phone each extra pass costs seconds; the network (~0.3–1 s) is minor.

Build a new, separate **News** chat source (`+` popup row "News" and `/news`) that is **app-driven like Health**: the app picks items from a local RSS archive (refreshed from 16 English publisher feeds when stale), then runs **one tool-free, streamed** model pass. If the archive has <2 matches for a topic question, the app calls the existing Tavily client directly with the question (still no model query pass). The existing Web chip stays exactly as is.

Methodology decided with the user: desk research → build → prove on emulator 5590 with an opt-in latency benchmark (target below). This file is both the spec (spec-driven-development) and the plan; implementation is test-first (test-driven-development).

## Objective & Success Criteria (spec)
- User: Grace owner asking "what's the news", "latest tech news", "news from Germany", "latest on <topic>".
- Success = News reply is correct-from-sources, cited with cards, and **News median total latency < 80% of Web median** on emulator-5590 for the benchmark set (warm archive).
- If the target is missed: stop, report numbers, no tuning loop; leave code uncommitted for the user's decision.

## Business & UX Decisions
- **New chip, Web untouched.** User wants an alternative only if it's better; Web remains the general tool. Brave/DuckDuckGo not built: DuckDuckGo has no official news/web results API (only Instant Answer; scraping = ToS/breakage risk); Brave News API needs a paid key (~1k free req/mo) and Tavily (existing key) already covers fallback.
- **No Google News / Bing News RSS** (user decision). Publisher feeds only; keyword search is done **on device** over the archive.
- **English feeds only**, but Germany coverage via English sources (DW Germany, The Local DE). No German-language news.
- **Both headline and topic questions** supported. Category words filter feeds (tech/sports/germany).
- **Feeds (hard-coded, no settings UI), 16 total, all verified 2026-11-27 HTTP 200, no redirects:**
  | Category | Name | URL | Format |
  |---|---|---|---|
  | general | BBC Top | https://feeds.bbci.co.uk/news/rss.xml | RSS 2.0 |
  | general | BBC World | https://feeds.bbci.co.uk/news/world/rss.xml | RSS 2.0 |
  | general | BBC Business | https://feeds.bbci.co.uk/news/business/rss.xml | RSS 2.0 |
  | general | Guardian World | https://www.theguardian.com/world/rss | RSS 2.0 |
  | general | DW English | https://rss.dw.com/xml/rss-en-all | RSS 2.0 |
  | germany | DW Germany | https://rss.dw.com/xml/rss-en-ger | RSS 2.0 |
  | germany | The Local Germany | https://feeds.thelocal.com/rss/de | RSS 2.0 |
  | tech | BBC Technology | https://feeds.bbci.co.uk/news/technology/rss.xml | RSS 2.0 |
  | tech | The Verge | https://www.theverge.com/rss/index.xml | **Atom** |
  | tech | Ars Technica | https://feeds.arstechnica.com/arstechnica/index | RSS 2.0 |
  | tech | Engadget | https://www.engadget.com/rss.xml | RSS 2.0 |
  | tech | NYT Technology | https://rss.nytimes.com/services/xml/rss/nyt/Technology.xml | RSS 2.0 |
  | sports | BBC Sport | https://feeds.bbci.co.uk/sport/rss.xml | RSS 2.0 |
  | sports | Guardian Sport | https://www.theguardian.com/uk/sport/rss | RSS 2.0 |
  | sports | ESPN | https://www.espn.com/espn/rss/news | RSS 2.0 |
  | sports | Yahoo Sports | https://sports.yahoo.com/rss/ | RSS 2.0 |
  Tech/sports picks come from whisper_feed's `tech.opml`/`sports.opml` (whisper_feed is GPL-3: reuse the idea/URLs only, **copy no code**).
- **Licensing:** BBC/Guardian/NYT allow personal, non-commercial feed use with attribution/links. Fine for personal sideload; flagged as a risk if Grace is ever distributed commercially. Always show publisher + link on cards; never fetch/store full article text.
- **Freshness strategy (critiqued user's 3 h background job):** a 3 h-stale store gives stale "latest" answers, and parallel refresh costs ~0.4 s vs seconds per model pass; a background job needs a new WorkManager dependency and runs even when unused. Chosen: rolling **72 h archive on disk** (gives topic search more depth than one feed snapshot) + **refresh-if-stale (30 min)** at query time + **prefetch when News is selected** (chip or `/news`), so refresh usually finishes while the user types. Not on chat open (would hit 16 feeds every chat session).
- **Reply look:** streamed answer like plain chat; Web-style rich source cards (so "source N" follow-ups work); one app-rendered status line:
  - `News · updated 12 min ago` (fresh/just refreshed)
  - `News · cached 3 h ago (offline)` (refresh failed, archive used)
  - `News · web fallback` (Tavily used)
  - Offline and empty archive (and Tavily fails) → fixed message, no model pass.
- **Memory:** included like Health (`systemWithMemory`), never sent to RSS/Tavily.
- **German UI strings** for chip/slash/status added; German-language questions won't keyword-match English feeds and simply fall back to Tavily.
- **Delivery:** debug build + JVM tests + lint + 5590 benchmark only. No version bump, no signed APK, no commit, no Titan/5558 install.

## Technical Decisions
### Data flow
```
select News (chip or /news) ──► NewsRepository.prefetchIfStale()   (fire-and-forget, single-flight)
submit question ──► NewsTurn.run():
   1. archive = repo.ensureFresh(maxWait = 5 s)        // awaits in-flight refresh or starts one if >30 min old
   2. q = NewsQuery.parse(question)                     // categories + keywords
   3. items = NewsMatcher.select(archive, q, now)       // headline or topic mode
   4. if q.hasKeywords && items.size < 2 -> sources = TavilySearch.search(fallbackQuery); status = WebFallback
   5. if no sources at all -> fixed message, finish (no inference)
   6. chat.searchDetails(turn, sources, warning); turn.newsStatus = status
   7. evidence = NewsEvidence.build(sources, budget)    // reuse Web caps/budget
   8. inferChat(..., systemWithMemory(newsSystemPrompt, memoryBlock))  // ONE tool-free pass, streamed
```
Copy the **Health** pattern: controller calls `NewsTurn.run()` directly (like `HealthTurn.run()` at `AssistantController.kt:306–316`), inference via ordinary `inferChat()` (`:576–596`, streams, registers no tools, rejects tool calls). Reuse the shared memory prefetch/budget path (`:295–301`, `memoryBlockFor`). **Routing must be explicit**: the current predicate treats every non-NONE/non-HEALTH source as Web-like (`:268–269`) — add a NEWS branch before it.

### Feed fetching (`assistant/NewsFeeds.kt` or similar)
- `HttpURLConnection`, HTTPS only, `instanceFollowRedirects = false`, non-200 = failure, connect/read timeout **4 s** each, response cap **512 KB** per feed (read and stop; treat over-cap as failure or truncated-parse failure, not partial XML), User-Agent `GraceLauncher/<versionName>`. Android handles gzip transparently.
- All 16 in parallel on `Dispatchers.IO` (coroutines `async`/`awaitAll`, optional `limitedParallelism(8)`); each feed independent — failures skipped and counted.
- **Single-flight**: a `Mutex`/shared `Deferred` so prefetch and query never refresh twice concurrently. `ensureFresh(maxWait=5s)`: if last successful refresh < 30 min → return archive; else join/start refresh, wait ≤5 s total, then use whatever archive exists.
- Cancellation: cancelling the reply cancels the wait, not necessarily the shared refresh (refresh may finish and persist).

### Parsing (`NewsParser`)
- Use **Jsoup's XML parser** (`Jsoup.parse(xml, "", Parser.xmlParser())`) — Jsoup is already a dependency, works identically in JVM tests (android `XmlPullParser` is a stub under `unitTests.isReturnDefaultValues = true`), handles CDATA, no external-entity resolution. No new dependency.
- RSS 2.0: `item > title, link, description, pubDate, guid`. Atom: `entry > title, link[rel=alternate or no rel]@href, summary|content, updated|published, id`.
- Description: HTML → text via `Jsoup.parse(desc).text()`, whitespace-collapsed.
- Dates: `java.time` (minSdk 28) — RSS `DateTimeFormatter.RFC_1123_DATE_TIME` (tolerate single-digit day / named zones like GMT/EST, fallback lenient), Atom ISO-8601 `OffsetDateTime.parse`. Item without parseable date → keep, timestamp = fetch time.
- Drop items with blank title or non-http(s) link.

### Archive (`NewsArchive`)
- Model: `NewsItem(feedId, category, publisher, title, link, description, publishedAtMs, fetchedAtMs)`.
- Merge: dedupe by normalized link (lowercase scheme/host, strip fragment and `utm_*` params, trailing slash); newer fetch overwrites description/title. Prune items with `publishedAtMs` older than **72 h**; hard cap **3,000** items (drop oldest).
- Persist JSON (Android `org.json`, test-only real org.json already present) at `noBackupFilesDir/news/archive.json` via `android.util.AtomicFile` under IO + mutex, following `data/PrivateAppCache.kt:24,45–56`. Store `lastRefreshMs`. Corrupt file → start empty (no crash). Keep serialize/deserialize as pure string functions for JVM tests; file IO thin.
- Load lazily on first use; keep in RAM after.

### Query parsing & matching (`NewsQuery`, `NewsMatcher`)
- Lowercase, strip punctuation; tokens.
- Category words (whole-token): tech = {tech, technology, gadget(s), ai, apple, google, android, iphone, software}, sports = {sport, sports, football, soccer, nba, nfl, tennis, f1, cricket, rugby, golf}, germany = {germany, german, berlin, bundestag, merz?}. **Note**: brand words (ai/apple/google…) should also remain keywords so they score within tech feeds; generic category words (tech, technology, sport(s), germany, german) are consumed. Implementer: keep the two sets explicit in code with a one-line comment.
- Stopwords: small English list + news words {news, latest, today, todays, headline(s), breaking, update(s), happening, current, recent, what, whats, tell, me, about, on, the, …} + a few German news words {nachrichten, neueste, heute} so `/news` in German still reaches headline mode.
- Mode: no keywords left → **headline mode**: newest items within selected categories (all categories if none), ≤**8**, feed-balanced (round-robin across feeds by recency, max 2 per feed), deduped.
- Keywords left → **topic mode** within selected categories (all if none): score = 2×(keyword hits in title) + 1×(hits in description), token-prefix match allowed for len≥4 (e.g. "ukraine" ~ "ukrainian"), recency boost (e.g. +1 if <12 h), require score ≥2; top ≤**6**, max 2 per feed. `<2` matches → Tavily fallback.
- Fallback query to Tavily: the original question if it passes `TavilySearch` validation (nonblank, ≤256 UTF-8 bytes, no control chars — `WebSearch.kt:166–168`), else keywords joined by space (truncated to 256 bytes). Call `TavilySearch.search(query)` unchanged (it already applies `resolveSearchParams`, news/day routing). Max **one** call.

### Evidence, prompt, cards, status
- Cards: map items to existing `WebSource(title, url, content=description, publishedDate=ISO string, provider=ChatSource.NEWS)`; Tavily fallback sources keep `provider=WEB`. Attach via `chat.searchDetails(turn, sources, warning)` (`AssistantChatState.kt:115–119`). Broaden the UI's WEB-only rich-card condition (`AssistantUi.kt:287–294`) to WEB **or** NEWS turns. `SourceReference.kt` picks the latest turn with sources — no change expected; verify by test.
- Evidence text: reuse Web caps (headline 96 B, excerpt 320 B, `AssistantController.kt:828–854`) and token budget (`TokenEstimate`). Numbered `[n] Title — Publisher, 3 h ago` + excerpt. Since there is one search, the News evidence may use the full Web evidence budget (not halved).
- System prompt: add a News prompt alongside Web's in `ModelPrompts.kt` (per model family, following existing pattern): answer only from numbered items, cite `[n]`, say when items are, say plainly if items don't answer, keep it brief. Do not change Web prompts.
- Status line: add `newsStatus` (sealed: `Fresh(updatedAtMs)`, `Cached(updatedAtMs)`, `WebFallback`) on `ChatTurn` (next to `healthCard`, `AssistantChatState.kt:19,99–100`); render a small app-owned line like the Health card styling; relative time formatted at render ("12 min ago", "3 h ago"). Strings en + de.
- Reply label for NEWS turns (`AssistantUi.kt:260–262`): "News".

### Wiring
- `ChatSource.NEWS` (`AssistantChatState.kt:9`); grep **every** `ChatSource` `when`/`if` — several use `else` fallbacks that would silently inherit Web behavior (`ModelPrompts.kt:9–12`, controller history `:769–802`, UI labels).
- `SlashCommands.kt:6–33`: add `/news` (always available), description strings en+de; exhaustive description switch in `AssistantUi.kt:121–158`.
- `+` popup (`AssistantUi.kt:403–417`): add "News" row after Web; exclusive selection; selecting again clears. Chip removal/accessibility/test tag (`:321–325`).
- Reset rules (`AssistantChatState.kt:65–88`): NEWS behaves like WEB (RAM-only selection, reset on clear/model switch/dispose).
- Prefetch hook: when chat source becomes NEWS (slash or popup), call `newsRepository.prefetchIfStale()` (controller-owned scope, IO).

### Latency benchmark (opt-in instrumentation)
- New `androidTest` class, e.g. `assistant/NewsLatencyTest.kt`, guarded by instrumentation arg `newsLatency=true` (skip/return otherwise, like `ModelMatrixTest` requires `modelMatrix=true`). Drive turns the same way `ModelMatrixTest.kt:78–99` does (uses live model + network).
- Questions (4): `What are the top news headlines today?` · `What's the latest tech news?` · `What's the latest news about Ukraine?` · `Any news from Germany today?`
- Procedure: warm the News archive once (refresh, not timed). Then 2 rounds; in each round, for each question run Web then News (fresh chat each run). Measure submit → turn finished (ms), plus News first-streamed-token ms, News mode (headline/topic/fallback), feeds ok/failed. Also one **cold** News run (archive TTL forced stale) reported separately, no target.
- Pass: median(News total, 8 samples) < 0.8 × median(Web total, 8 samples). Write results to the test report output / logcat and copy into `app/build/reports/news/latency-5590-20261127/summary.md` (no question text needed beyond the fixed list; no answer text).
- Target: **emulator-5590** (Gemma4E4B selected/ready, debug cert `f1849f41…`). Build with `ANDROID_USER_HOME=/Users/susuresh/.android`. Install with `adb -s emulator-5590 install -r` (app) and `install -t -r` (test APK), run filtered `adb -s emulator-5590 shell am instrument -w -e class …NewsLatencyTest -e newsLatency true …`. **Never `connectedDebugAndroidTest`** (removes packages/models). If 5590 isn't running or Gemma4E4B isn't ready: stop and report, do not create/wipe emulators or download models.

## Relevant Files
(`A/` = `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`)
- `A/AssistantController.kt` — routing (`:268–269, 306–336`), Health call pattern (`:306–316`), `inferChat` streaming (`:576–596`), memory budget (`:295–301, 409–411`), Web evidence caps (`:747–759, 828–854`), history (`:769–802`), clear callers.
- `A/HealthTurn.kt`, `A/HealthEvidence.kt` — pattern to copy (app fetch → card → one tool-free pass).
- `A/WebSearch.kt` — `WebSource` (`:14–15`), `TavilySearch.search()` (`:60, 105–153`), validation (`:166–168`).
- `A/WebTurn.kt` — Web loop (do not change).
- `A/AssistantChatState.kt` — `ChatSource` (`:9`), `ChatTurn`, `searchDetails` (`:115–119`), resets (`:65–88`).
- `A/AssistantUi.kt` — slash mapping (`:121–158`), chip (`:321–325`), + popup (`:403–417`), reply label (`:260–262`), cards (`:287–294, 777–817`), Health card render (`:483–500`).
- `A/SlashCommands.kt`, `A/SourceReference.kt`, `A/ModelPrompts.kt`, `A/TokenEstimate.kt`, `A/memory/MemoryGate.kt`.
- `data/PrivateAppCache.kt` — AtomicFile JSON pattern.
- `app/src/main/res/values/strings.xml` (`:530, 553, 722`), `values-de/strings.xml` (`:468`).
- Tests: `app/src/test/java/com/galaxyrio/gracelauncher/assistant/` (`HealthTurnTest.kt`, `SlashCommandsTest.kt`, `SourceReferenceTest.kt`, `WebFreshnessTest.kt`), `app/src/androidTest/.../assistant/ModelMatrixTest.kt`.
- `tasks.md` — add Pending/implemented entry.

## Commands (spec)
| What | Command |
|---|---|
| JVM tests (focused) | `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.News*'` |
| JVM tests (full) | `bash ./gradlew :app:testDebugUnitTest` |
| Lint | `bash ./gradlew :app:lintDebug` |
| Debug + test APKs | `ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest` |
| Install (5590) | `adb -s emulator-5590 install -r <debug.apk>` ; `adb -s emulator-5590 install -t -r <androidTest.apk>` |
| Benchmark | `adb -s emulator-5590 shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.NewsLatencyTest -e newsLatency true com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner` (confirm runner/package from existing setup) |
Run from the directory containing `settings.gradle.kts`, JDK 21.

## Acceptance Criteria
1. `ChatSource.NEWS` exists; `/news` and a "News" row in the `+` popup select it; exclusive with Web/Wikipedia/Health/Notes; selecting again or removing the chip clears it; reset rules match Web.
2. Web chip behavior and code path (`WebTurn`, Tavily params, Web prompts) unchanged; existing Web/Wikipedia/Health tests still pass.
3. Selecting News triggers a single-flight prefetch only if archive is >30 min old; submitting waits ≤5 s for refresh then proceeds.
4. Parser handles RSS 2.0 and Atom fixtures (real snapshots) incl. CDATA/HTML descriptions and dates; drops invalid items.
5. Archive dedupes by normalized link, prunes >72 h, caps 3,000, round-trips JSON, survives corrupt file, persisted atomically in `noBackupFilesDir/news/`.
6. Headline mode returns ≤8 newest, ≤2 per feed, category-filtered; topic mode ≤6 scored items; <2 topic hits → exactly one direct `TavilySearch.search` call with a valid ≤256-byte query.
7. A News reply uses **exactly one** tool-free `inferChat` pass, streams text, includes memory via `systemWithMemory`, and never sends memory to RSS/Tavily.
8. Reply shows rich cards (publisher/link/date) and one status line (Fresh / Cached offline / Web fallback); "source N" resolves against News cards.
9. Offline + empty archive + Tavily failure → fixed message, no inference.
10. Strings exist in `values/` and `values-de/` (one strings.xml per language, section comments).
11. No new Gradle dependency; no Room/DB change; no version bump.
12. JVM suite + `lintDebug` + debug/androidTest builds PASS; 5590 benchmark run and reported with medians and pass/fail vs the <80% target.

## Tests to Add/Run (TDD: write each test first, see it fail, then implement; record RED→GREEN per unit in the report)
JVM (`app/src/test/java/com/galaxyrio/gracelauncher/assistant/`), fixtures in `app/src/test/resources/news/` (save real snapshots once of: BBC World RSS, The Verge Atom, DW Germany RSS, one sports feed; trim to ≤50 KB each, keep structure):
- `NewsParserTest` — RSS 2.0 items/fields; Atom entries/alternate link; CDATA+HTML description → text; RFC-1123 + ISO dates; invalid link/blank title dropped; garbage XML → empty list (no throw).
- `NewsArchiveTest` — link normalization dedupe; newer overwrite; 72 h prune; 3,000 cap; JSON round-trip; corrupt JSON → empty.
- `NewsQueryTest` — "What are the top news headlines today?" → headline mode, no category; "latest tech news" → tech, headline; "news from Germany" → germany, headline; "latest on Ukraine" → keyword `ukraine`; German "Nachrichten heute" → headline mode.
- `NewsMatcherTest` — headline ≤8 & ≤2/feed & newest-first; category filter; topic scoring (title>description, prefix match, recency boost); <2 hits flag fallback.
- `NewsTurnTest` (fake fetcher, fake Tavily, fake inference recorder, like `HealthTurnTest`) — one inference call; fallback calls Tavily once with valid query; offline+empty+Tavily fail → fixed message, zero inference; status values; memory block passed to inference but absent from fetch/Tavily inputs; stale/fresh TTL and single-flight (two concurrent ensureFresh → one fetch).
- `SlashCommandsTest` — add `/news` cases (selection + typed `/news text`).
- `SourceReferenceTest` — "source 2" resolves against a News turn's cards.
- Full `testDebugUnitTest`, `lintDebug`, both debug builds.
Device:
- `NewsLatencyTest` (opt-in, 5590) as specified; report medians, ratio, per-run modes, feed ok/failed counts, cold run.
No visual/screenshot verification — the user does visual QA.

## Scope Guardrails / Boundaries (spec)
- **Always:** test-first; keep Web/Wikipedia/Health/Notes behavior unchanged; use `install -r`/`-t -r` on 5590; set `ANDROID_USER_HOME`; record evidence + implemented-vs-verified in `tasks.md`.
- **Ask first (stop and report):** adding any Gradle dependency; DB/Room changes; changing Web/Tavily params or Web prompts; touching any emulator other than 5590; benchmark target missed (report, don't tune).
- **Never:** `connectedDebugAndroidTest`; uninstall/clear app or delete models on 5590; install on 5558/Titan; build/sign release; bump version; commit/push; log or persist question/answer text, memory, or the Tavily key; copy whisper_feed (GPL) code; fetch full article bodies; add Google/Bing/Brave/DDG endpoints; add WorkManager/background jobs.

## Out of Scope (Deferred)
- Background periodic refresh (WorkManager) — refresh-if-stale + prefetch chosen.
- User-editable feed list / OPML import — hard-coded V1.
- Conditional GET (ETag/If-Modified-Since) — payloads small; add if data use matters.
- Brave News API fallback — needs paid key; revisit if Tavily fallback quality/latency is poor.
- Speeding up the Web chip itself (e.g. streaming, Tavily `fast` depth) — Web kept as is per user.
- Full-article extraction for detailed answers.
- Titan GPU latency measurement — user-run later.

## Open Questions & Risks
- Live-network benchmark variance; questions' match mode depends on current feeds (Ukraine may hit RSS or fall back). Report modes.
- 5590 runs Gemma4E4B on CPU; Titan likely differs (GPU, possibly E2B). The pass-count reduction should transfer, magnitude unverified.
- Feed URLs are unversioned publisher endpoints; failures degrade to fewer feeds/archive.
- Licensing for non-personal distribution (BBC/Guardian/NYT/ESPN terms).
- RSS descriptions are short; answers will be headline-level, not deep.
- Category word lists are heuristic; misroutes fall back to all-feeds topic scoring or Tavily.

## Implementation Task List
- [ ] 0. Read this file, `AGENTS.md`, `tasks.md` Pending; grep all `ChatSource` uses; confirm 5590 state (running, Gemma4E4B ready) without changing it.
- [ ] 1. Save trimmed feed fixtures to `app/src/test/resources/news/`.
- [ ] 2. RED→GREEN `NewsParserTest` → `NewsParser` (Jsoup XML).
- [ ] 3. RED→GREEN `NewsArchiveTest` → `NewsArchive` (merge/prune/JSON) + AtomicFile store.
- [ ] 4. RED→GREEN `NewsQueryTest` + `NewsMatcherTest` → query parsing, categories, headline/topic selection.
- [ ] 5. Feed list constant + `NewsRepository` (parallel fetch, caps, timeouts, single-flight, TTL, ensureFresh/prefetch).
- [ ] 6. RED→GREEN `NewsTurnTest` → `NewsTurn` (fallback, status, evidence, one inference, memory).
- [ ] 7. Wire `ChatSource.NEWS`: controller routing branch, prompts, history handling, slash `/news`, + popup row, chip, reset rules, prefetch hook; `SlashCommandsTest`/`SourceReferenceTest` additions first.
- [ ] 8. UI: rich cards for NEWS turns, status line, reply label; strings en+de.
- [ ] 9. Full JVM suite, `lintDebug`, debug + androidTest builds.
- [ ] 10. `NewsLatencyTest` (opt-in) → install on 5590 → run → write `app/build/reports/news/latency-5590-20261127/summary.md`.
- [ ] 11. Update `tasks.md` (implemented vs verified, benchmark numbers, open items). Report: RED→GREEN log, test/lint/build results, benchmark medians + verdict, files touched.

---

## Follow-up 1 (2026-11-27): cold-refresh fix + 5590 app smoke

### Status before this follow-up
V1 implemented (uncommitted). Benchmark on 5590 PASS: News median 11.6 s vs Web 17.2 s (0.674×, target < 0.80). Evidence `app/build/reports/news/latency-5590-20261127/`. Gaps: the single cold run showed status **Cached** instead of Fresh; 2 of 16 feeds failed and were not identified.

### Diagnosis (from code, not telemetry)
`NewsRepository` refresh runs feeds concurrently but `.awaitAll()` waits for every feed before merging (`NewsRepository.kt:52–59`). Per-feed limits are 4 s connect + 4 s read (`NewsFeeds.kt:43–44`) with no total deadline, so one slow feed can push the refresh past `NewsTurn`'s 5 s `ensureFresh` wait (`NewsTurn.kt:63,92`); the turn then uses the old archive and captures `Cached` before inference (`NewsTurn.kt:67,75–76`). One successful feed is already enough to mark a refresh fresh (`NewsRepository.kt:60–63`); that rule stays.

### Decisions (user-approved)
- **Per-feed hard deadline 3.5 s total** (connect + read + parse) via a coroutine timeout around each feed fetch; on timeout cancel/disconnect the connection; late feeds count as failed for that refresh. The whole refresh therefore finishes in ~3.5 s, inside the unchanged 5 s wait. Keep the 4 s connect/read socket timeouts as inner limits (or lower to ≤3.5 s; your call), keep the 512 KB cap, redirects off, and the "≥1 feed succeeded → fresh" rule.
- **Failing-feed stats:** repository exposes the latest refresh's per-feed outcomes: feed id + reason (`TIMEOUT`, `HTTP_<code>`, `REDIRECT`, `TOO_LARGE`, `PARSE`, `EMPTY`, `NETWORK`) + duration ms. In-memory only, no persistence. Feed ids/reasons may be written to the benchmark/smoke report; never log question/answer text, memory or keys. No new production logcat logging is required; if added, feed id/reason/duration only.
- **No other behavior changes.** No version bump, no signed APK, no commit/push. Web chip untouched.

### Tests (TDD: write first, see RED, then implement)
- `NewsRepositoryTest`: a fake feed fetcher where one feed hangs (e.g. `delay(10_000)` under virtual time) and others succeed → refresh completes by ~3.5 s, archive merged, refresh marked fresh, hung feed reported `TIMEOUT`.
- `NewsRepositoryTest`: failure reasons recorded per feed (HTTP error, parse error, empty) and the stats replace the previous refresh's stats.
- `NewsTurnTest`: cold archive + one hung feed + others OK → status `Fresh`, exactly one inference.
- Full `:app:testDebugUnitTest`, `:app:lintDebug`, `ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`.

### 5590 testing (debug build, `install -r` / `install -t -r` only; verify debug cert `f1849f41…` before installing; never `connectedDebugAndroidTest`, never uninstall/clear, no other emulator)
1. **Benchmark rerun:** `NewsLatencyTest` with `-e newsLatency true` (extend it to record per-feed outcomes from the new stats for warm and cold refreshes). Pass = News median < 0.80 × Web median **and** the cold run status is `Fresh`. Write `app/build/reports/news/latency-5590-followup1-20261127/summary.md` + `runs.json` (feed ids/reasons/durations, no answer text). If either condition fails: stop, report, don't tune.
2. **adb functional smoke of the real app UI** (drive with `adb -s emulator-5590 shell input …` and inspect with `uiautomator dump`; screenshots may be saved as evidence for the user but are not judged by the agent):
   - Home → open chat (Space or chat button); `+` popup lists a **News** row; selecting it shows the News chip.
   - Clear; type `/` → slash popup lists `/news`; select it → News chip.
   - Ask a headline question ("What are the top news headlines today?") → reply finishes non-blank; UI tree shows ≥1 source card and the News status line (`updated …`).
   - Tech ("What's the latest tech news?") and Germany ("Any news from Germany today?") questions → replies finish with cards.
   - A topic unlikely to be in feeds (e.g. "latest news about the Eurovision 2027 host city") → reply shows the web-fallback status (or record the actual mode if it matched RSS).
   - Follow-up "source 2" after a News reply → answered from the News card (no new network turn required).
   - Remove the News chip → source cleared; select **Web** and ask one question → Web reply still works with Web cards.
   - Back closes the chat.
   - `adb logcat` for the package since install: **0** `FATAL EXCEPTION` / `SIGABRT` / ANR markers.
   - Write `app/build/reports/news/smoke-5590-followup1-20261127/summary.md` with each step PASS/FAIL, UI-tree evidence lines, crash-marker count, installed APK SHA-256 vs built APK.
   - If 5590 is not running or Gemma4E4B is not ready: stop and report; don't create/wipe emulators or download models.
3. Update `tasks.md` (implemented vs verified, numbers, failing feeds) and the News line in `AGENTS.md` current state only if such a line exists or is clearly needed (brief).

### Follow-up acceptance criteria
- F1. Per-feed 3.5 s total deadline implemented; hung feed cannot delay the merge; RED→GREEN recorded.
- F2. Per-feed outcome stats exposed and present in the benchmark report (the previously unknown failing feeds are named).
- F3. JVM, lint, both debug builds PASS.
- F4. Benchmark rerun: News median < 0.80× Web, cold run `Fresh`.
- F5. Every smoke step reported PASS/FAIL with evidence; 0 crash markers; installed hash = built hash.
- F6. No version bump, signed APK, commit, Web/Tavily/prompt change, or new dependency.
