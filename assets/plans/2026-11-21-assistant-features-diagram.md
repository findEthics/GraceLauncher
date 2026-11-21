# Offline Assistant Feature Diagrams (docs only)

## Overview
User doesn't fully understand slash commands, what memory does in the backend, and how the assistant "learns" about them. Deliver one new markdown doc, `docs/assistant-features.md`, with 4 Mermaid diagrams + short notes describing CURRENT behavior. Docs only — no code changes.

## Business & UX Decisions
- **Docs only** (user choice): explain existing behavior; no new auto-learning feature now.
- **Location `docs/assistant-features.md`** (user choice): next to existing `docs/finetune/`, `docs/memory/`.
- **4 diagrams + notes** (user choice): overview, slash/popup/chip flow, memory write/recall/sync sequence, "learning about you" section. No per-source pipeline diagrams.
- Concise prose; bullets; each diagram followed by 3–8 bullet notes. Plain English for the user, file refs optional in a small "Code map" list at the end.

## Technical Decisions
Use GitHub-renderable Mermaid (` ```mermaid ` fences; `flowchart TD`/`LR`, `sequenceDiagram`). Avoid exotic syntax; quote labels containing `/`, `(`, `!`, `?`, `#`.

Facts to encode (verified by read-only exploration; implementer must re-check against code before writing and correct any drift — code wins). Paths: `A/` = `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`, `M/` = `A/memory/`, `S/` = `server/supabase/grace_memory/`.

### Diagram 1 — Feature overview (flowchart)
- Entry: idle-Home Space opens/focuses chat (no Space inserted); Home chat button (Advanced toggle "Show chat button on Home"). Full-screen overlay; Enter/IME Send submits, Shift+Enter newline, Back closes/clears. Draft/transcript RAM-only; HOME minimizes; process death clears.
- Local model (no cloud inference): Advanced → Offline assistant picks Gemma4 E2B (default), Gemma4E4B, Qwen3 1.7B, Qwen2.5 1.5B; one model on disk; switching clears chat, deletes others, downloads selected.
- Exclusive chat source chip: None (tool-free chat) | Web (Tavily search, model chooses queries, ≤2 searches, top 3 sources) | Wikipedia (article/section retrieval) | Health (read-only MCP, only when `hc_` token saved; Live/Cached/Unavailable card). Web default on, resets on chat clear.
- Memory block injected into every normal answer turn (see diagram 3).
- "source N" follow-ups (EN/DE, ≤3): app resolves from latest sourced reply's RAM cards, tool-free, no network.
- Context: 4,096-token engine context; oldest complete turns rolled off with a notice.
- `!` on idle Home = deterministic Magic alarm/timer, NOT model-driven (`magic/MagicAlarmCommand.kt`). Show as separate branch outside the model.
- `<think>` stripped; raw `<tool_call>` in tool-free replies fails closed.

### Diagram 2 — Slash commands, popup, chips (flowchart)
- Catalog (`A/SlashCommands.kt`): `/web`, `/wikipedia` (`/wiki`), `/health`, `/remember` (`/save`), `/recall`, `/forget` (`/delete`), `/purge` (`/erase`), `/history`.
- Popup appears when composer is exactly `/` + ASCII letters; prefix match. Up/Down clamp, Tab/Shift+Tab wrap, Escape dismisses until edit. Tap/Enter (all Enter paths) APPLIES highlighted row — never executes.
- Applying source row → selects source chip, clears input, no model call. `/health` row only if token saved.
- Typed `/web text` (and wiki/health) → selects source for session, strips prefix, submits `text`. Blank remainder = select only. Unavailable `/health` = ordinary text.
- Memory commands are app-controlled:
  - `/remember text` → editable card (type/subject/body/date + replacement candidates); model only suggests subject/type (rule fallback); persisted only on Save.
  - `/recall [words]` → app list, no model; blank = latest 10 active; words = lexical match ≤10.
  - `/forget [words|n]` → soft delete (invalidated, keeps history); ≤5 candidates or number from latest list.
  - `/purge [words|n]` → extra confirmation; permanently removes whole version chain.
  - `/history n` → version chain of numbered memory; popup inserts `/history `.
- Memory chips Save/Recall/Forget/Purge = one-shot mode for next submit (= remember/recall/forget/purge); separate from source chip; typed memory slash command overrides chip.

### Diagram 3 — Memory write / recall / sync (sequenceDiagram)
Participants: User, Chat UI, App memory (Room `memory_mirror.db`: `entries`, FTS4 `entries_fts`, `outbox`, `sync_state`; backup-excluded), Local model, Supabase (Postgres RPCs), Desktop memory bridge (`tools/memory-bridge`, stdio MCP).
- Write: `/remember` → card → Save → entry (types fact/preference/event/place/note; body verbatim; replacement closes old version) + outbox op.
- Read on every normal answer (chat, Health, Web/Wikipedia answer pass, source-N): ≤8 newest preferences + events now−2d..now+14d + ≤8 lexical matches; ≤400 est. tokens; not stored in history; not given to tool-calling search passes. In-memory token overlap, not embeddings (FTS4 exists but unused for this).
- Sync (optional; needs build-config Supabase URL + anon key + saved Health `hc_` token sent as `x-grace-token`): triggers = chat open, local write, connectivity restored, token saved (process coroutine, no WorkManager). Push outbox (remember/replace/forget/purge) → pull changes since cursor−50; server canonical; failures retried. Purge leaves content-free tombstones that delete mirror rows. "Sync memory now" (Advanced → Memory) = `requeueUnconfirmed` + `syncLocalNow`.
- Server: tables `memory_entries` (versioned, PG full-text) + `purged_ids`; SECURITY DEFINER RPCs (remember/forget/purge/recall/history/changes/export); direct table access revoked; token hashed + checked. No server LLM/embeddings, no transcript upload.
- Bridge: desktop tool calls same `memory_recall` RPC (+ explicit writes/history/export) — that's "bridge recall".
- No token/URL → memory local-only.

### Section 4 — How the assistant learns about you
- Today: NO automatic learning — no fact extraction from chats, no profile/summary, no fine-tuning. Short-term continuity = RAM chat history only.
- "Learning" = you save memories; they're auto-retrieved every reply.
- Tips: save preferences as type `preference` (always included, newest 8); dated things as `event` (included 2 days back / 14 days ahead); other facts are matched by shared words, so use clear subject words; replace instead of duplicating; Forget outdated items; Purge for permanent removal; enable sync to share with desktop bridge.
- Optional small mermaid flowchart (save → stored → auto-included → better replies).
- One line: automatic suggestion of memories from chats is a possible future feature, not implemented.

## Relevant Files
- `A/SlashCommands.kt`, `A/AssistantUi.kt`, `A/AssistantController.kt`, `A/AssistantChatState.kt`
- `M/MemoryTurns.kt`, `M/MemoryParse.kt`, `M/MemoryRecall.kt`, `M/MemorySelect.kt`, `M/MemoryDelete.kt`, `M/MemoryCommand.kt`, `M/MemorySync.kt`, `M/MemoryHttp.kt`, `M/MemoryRuntime.kt`, `M/MemoryMirrorDatabase.kt`
- `S/001_schema.sql`, `S/002_auth.sql`, `S/003_functions.sql`; `tools/memory-bridge/memory_bridge/server.py`
- `magic/MagicAlarmCommand.kt`; existing `docs/memory/` (link to it if relevant, don't edit)

## Acceptance Criteria
- `docs/assistant-features.md` exists with exactly 4 sections: Overview, Slash commands & chips, Memory (write/recall/sync), Learning about you; sections 1–3 each have one Mermaid block; section 4 has prose and an optional small diagram.
- Every Mermaid block parses (validated with mermaid CLI if available, see Tests).
- Content matches the facts above (re-verified against code); `!` shown as non-model; popup Enter shown as apply-not-execute; memory read shown as automatic every turn; doc states no automatic learning.
- No secrets/token values/URLs from `.env` or build config included.
- No other files changed.

## Tests to Add/Run
- If `npx` available: extract each mermaid block and run `npx -y @mermaid-js/mermaid-cli -i <block>.mmd -o /tmp/...svg` (temp dir only, delete outputs) — report pass/fail per block. If unavailable/offline, report "not validated" — don't install globally.
- `git status` shows only `docs/assistant-features.md` added.
- No visual QA.

## Scope Guardrails
- No code, test, tasks.md, AGENTS.md, README or `docs/memory/` edits. No commit/push.
- No device/emulator/Gradle commands.
- Don't document legacy model `!` action dispatch as active.
- Don't invent features (auto-learning, embeddings, WorkManager).

## Open Questions & Risks
- Facts gathered from read-only inspection; code may drift — code wins.
- Known risk worth one line in notes: queued REMEMBER ops can in principle resurrect purged items (`tasks.md` ~line 27) — mention only if confirmed in tasks.md.

## Implementation Task List
- [ ] Skim listed files to confirm facts (cheap, targeted).
- [ ] Write `docs/assistant-features.md` (4 sections, diagrams + bullets, short code map).
- [ ] Validate Mermaid blocks if CLI available.
- [ ] Confirm `git status` scope; report.
