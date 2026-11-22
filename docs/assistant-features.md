# Assistant features

## Overview

```mermaid
flowchart TD
    Home["Idle Home"] -->|Space or chat button| Chat["Full-screen chat"]
    Home -->|"!"| Magic["Magic alarm / timer: deterministic, no model"]
    Chat --> Source["One source chip: None, Web, Wikipedia, or Health"]
    Source --> None["None: tool-free chat"]
    Source --> Web["Web: Tavily search, model chooses queries"]
    Source --> Wiki["Wikipedia: articles and sections"]
    Source --> Health["Health: read-only MCP, saved token required"]
    Chat --> Follow["Source N: reuse saved source cards, no network"]
    None --> Answer["Local model answer pass: no cloud inference"]
    Web --> Answer
    Wiki --> Answer
    Health --> Answer
    Follow --> Answer
    Memory["Automatic saved-memory lookup each normal answer turn"] --> Answer
    Answer --> Reply["Reply in RAM chat transcript"]
```

- With the assistant enabled, **Space on idle Home** opens/focuses chat without inserting a space or changing a retained draft. The Home button does the same; Advanced → **Show chat button on Home** only controls that button.
- **Enter / IME Send** submits; **Shift+Enter** adds a newline. **Back** closes and clears chat; **HOME** minimizes it. Draft, transcript, and conversational context are RAM-only and disappear on process death. The 4,096-token engine context rolls off oldest complete turns with a notice.
- Advanced → **Offline assistant** selects Gemma 4 E2B (default), Gemma 4 E4B, Qwen3 1.7B, or Qwen2.5 1.5B. One selected model is kept on disk; a confirmed switch clears chat, removes other model files, and downloads the selected model. Local inference does not mean network sources or downloads are offline.
- Source chips are exclusive: **None** (the default) is local, tool-free chat except for keyword-gated Notes tools when Notes is installed; **Web** allows up to two Tavily searches and returns the top three sources; **Wikipedia** retrieves articles/sections. Fresh/cleared chats, model switches, disable/dispose and Ask Grace start with no source chip; removing a selected Health token or losing Notes also resets to None. Select Web with the + tools popup or `/web`; it stays selected through submits/minimize until removed or chat is cleared. Source selection is RAM-only, with no saved preference.
- **Health** is available only with a saved `hc_` token. The app fetches read-only MCP evidence, then the local model answers; an app-rendered **Live / Cached / Unavailable** card shows its status.
- **“source N”** follow-ups in English/German resolve up to three references from the latest sourced reply's RAM cards. The app supplies that saved evidence to a tool-free answer pass, without a new network request.
- Saved memory is looked up automatically for every normal answer turn (details below). The separate idle-Home **`!` Magic alarm/timer is not model-driven**. Model `<think>` text is stripped; raw `<tool_call>` text in tool-free replies is rejected rather than executed.

## Slash commands & chips

```mermaid
flowchart TD
    Input["Composer input"] --> Popup["Exactly / plus ASCII letters: prefix-matched popup"]
    Popup --> Apply["Tap or Enter: APPLY highlighted row, never execute"]
    Apply --> Source["Source row: select source chip, clear input"]
    Apply --> Chip["Memory row: select one-shot memory chip, clear input"]
    Apply --> History["History row: insert /history and a trailing space"]
    Input --> Submit["Submit text when popup is not active"]
    Submit --> Prefix["Source prefix plus whitespace: select source, strip prefix"]
    Prefix --> Blank["Blank remainder: select only"]
    Prefix --> Route["Nonblank remainder"]
    Submit --> Route
    Route --> Memory["Memory slash command or one-shot chip: app-controlled cards"]
    Route --> Normal["Otherwise: normal assistant turn"]
```

- The popup appears only for `/` followed by zero or more ASCII letters. **Up/Down** stop at the ends; **Tab/Shift+Tab** wrap; **Escape** hides it until the next edit. Tap or Enter—including hardware Enter/numpad, IME Send, and an editor-inserted newline—**applies the highlighted row, not the command**. Shift+Enter still adds a newline.
- Source rows: **`/web`**, **`/wikipedia`** (alias **`/wiki`**), **`/health`**. Applying one selects its chip, clears input, and makes no model call. The Health row is hidden without a token. Typed `/web question` (likewise wiki/health) selects that session source, strips the prefix, then submits `question`; a whitespace-separated blank remainder only selects. Unavailable `/health` is ordinary text, not a source switch.
- **`/remember text`** (alias **`/save`**) opens an editable type/subject/body/date card with replacement candidates. The local model only suggests subject/type, with rule-based fallback; the body stays verbatim unless you edit it. **Nothing persists until Save.**
- **`/recall [words]`** displays an app list, without model inference: blank means the latest ten active memories; words select up to ten lexical matches.
- **`/forget [words|n]`** (alias **`/delete`**) invalidates a memory but keeps its history. Pick from up to five candidates, or use a number from the latest memory list. **`/purge [words|n]`** (alias **`/erase`**) adds confirmation and permanently removes the whole version chain.
- **`/history n`** displays the version chain of numbered memory `n` from the latest list. Its popup row inserts `/history ` so you can supply the number.
- Memory chips **Save / Recall / Forget / Purge** are one-shot modes for the next submit, equivalent to the corresponding memory commands. They are separate from the source chip; an explicit memory slash command overrides the memory chip. Recall also accepts an empty submit.

## Memory (write/recall/sync)

```mermaid
sequenceDiagram
    participant U as User
    participant UI as Chat UI
    participant M as App memory (Room)
    participant L as Local model
    participant S as Supabase (Postgres RPCs)
    participant D as Desktop memory bridge (stdio MCP)
    U->>UI: /remember text
    UI->>L: Suggest subject/type, if model ready
    L-->>UI: Suggestion, or use rule fallback
    UI-->>U: Editable card and replacement candidates
    U->>UI: Save
    UI->>M: Save entry/version and queue outbox operation
    opt Sync configured and token saved
        M->>S: Push queued remember/replace/forget/purge
        S-->>M: Acknowledge operations
        M->>S: Pull changes since cursor minus 50
        S-->>M: Canonical rows and content-free purge tombstones
        M->>M: Update mirror, delete purged rows, advance cursor
    end
    U->>UI: Normal question
    UI->>M: Automatic lookup on every answer turn
    M-->>UI: Preferences, nearby events, lexical matches (at most 400 tokens)
    Note over UI,L: Tool-calling search passes do not receive this memory block
    UI->>L: Tool-free answer pass with memory, history, and any evidence
    L-->>UI: Answer
    UI-->>U: Show reply without storing memory block in chat history
    D->>S: Explicit memory_recall tool call
    S-->>D: Server-side memory matches (bridge recall)
```

- **Local storage:** separate, backup-excluded Room database `memory_mirror.db`: `entries`, FTS4 `entries_fts`, `outbox`, `sync_state`. Types are **fact / preference / event / place / note**. Save keeps your body text; replacement closes the old version instead of silently overwriting its history.
- **Automatic answer context:** up to eight newest active preferences, events from **two days ago through fourteen days ahead**, then up to eight other lexical matches. The whole block is capped at **400 estimated tokens** and can shrink with the turn budget; later lexical/event lines are dropped before preferences. It is rebuilt for ordinary chat, Health, Web/Wikipedia answer passes, and source-N answers—not stored in history or supplied to tool-calling search passes.
- **Matching is not learning:** Android compares words in memory subjects/bodies in memory; it does not use embeddings or the existing FTS4 index for this automatic lookup. Supabase's separate recall RPC uses PostgreSQL full-text search.
- **Opt-in suggestions (default off):** Advanced → Memory → "Suggest memories when chat closes". When Back closes chat, one local pass reads only your own messages (no replies, sources or memory commands) and proposes up to 3 grounded notes as editable Save cards next time chat opens. Nothing saves without Save; suggestions are RAM-only and dropped on a model-using submit, leaving the launcher, or the next close (`/recall`, `/forget`, `/purge`, `/history` don't cancel).
- **Sync is optional:** it needs a build-config Supabase URL + anon key and your saved Health `hc_` token, sent in the `x-grace-token` header. Without the configuration or token, memories remain local-only. Sync sends memory operations, **not chat transcripts**; there is no server LLM or embeddings service.
- **When sync runs:** chat open, a local write, connectivity restored while the listener is registered, or token saved. A process coroutine pushes the outbox before pulling changes with a 50-sequence overlap; server rows are canonical and purge tombstones remove mirror rows. Transient failures wait for the next trigger—there is no WorkManager background guarantee. Advanced → Memory → **Sync memory now** runs `requeueUnconfirmed` then `syncLocalNow` to retry unconfirmed local rows as well.
- **Server and desktop:** versioned `memory_entries` and content-free `purged_ids` are behind token-hash-checked `SECURITY DEFINER` RPCs for remember/forget/purge/recall/history/changes/export; direct client table access is revoked. The desktop bridge calls the same RPCs via stdio MCP, including `memory_recall` ("bridge recall") and explicit writes/history/export. It sees server-synced data, not unsynced phone-only entries.
- **Known deletion caveat:** a queued REMEMBER can recreate an item purged manually in SQL; sync first before manual server deletion. See the existing [memory specifications](memory/SPEC-memory-chat.md) and [ledger specification](memory/SPEC-memory-ledger.md) for details.

## Learning about you

```mermaid
flowchart LR
    You["You explicitly save a memory"] --> Store["Stored note, not model training"]
    Store --> Retrieve["App automatically retrieves relevant notes per answer"]
    Retrieve --> Context["Local model receives temporary answer context"]
    Context --> Reply["Reply can reflect your saved preferences and facts"]
```

- **No automatic learning today:** chats do not automatically extract facts, create a profile/summary, or fine-tune the model. Short-term conversational continuity is RAM chat history only; saving memory does not change model weights.
- What looks like “learning” is **you saving memories, then the app automatically retrieving them for replies**. A retrieved note can inform the answer, but does not guarantee a correct reply.
- Save enduring preferences as **preference**: the newest eight are considered every turn, subject to the shared token cap. Save dated things as **event** with a date: they are considered from two days back to fourteen days ahead.
- Give other facts clear subject words you are likely to use again; shared words drive matching. **Replace** instead of duplicating, **Forget** outdated items, and **Purge** for permanent removal, noting the manual-SQL caveat above. Enable sync to share saved memory with the desktop bridge.
- Per-reply/on-demand memory suggestions are a possible future feature, **not implemented** (close-time opt-in exists above).

**Code map** (paths relative to the repository):

- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`: `SlashCommands.kt`, `AssistantUi.kt`, `AssistantController.kt`, `AssistantChatState.kt`, `WebTurn.kt`, `SourceReference.kt`, `ModelFiles.kt`, `ModelText.kt`.
- Its `memory/` directory: `MemoryTurns.kt`, `MemoryParse.kt`, `MemoryRecall.kt`, `MemorySelect.kt`, `MemoryDelete.kt`, `MemoryCommand.kt`, `MemorySync.kt`, `MemoryHttp.kt`, `MemoryRuntime.kt`, `MemoryMirrorDatabase.kt`.
- `server/supabase/grace_memory/{001_schema,002_auth,003_functions}.sql`; `tools/memory-bridge/memory_bridge/server.py`.
- `app/src/main/java/com/galaxyrio/gracelauncher/magic/MagicAlarmCommand.kt`: deterministic Magic alarm/timer parsing.

## Ask Grace (share / text selection)

- Share text or pick **Ask Grace** from a text-selection menu in any app: Home chat opens fresh with the text as a quoted block plus **Summarize / Explain / Translate (English)** chips, or type a question + Enter. Nothing runs until you choose.
- Uses the currently selected source (Web by default, so shared text may reach Tavily); the text is cut to the source's input limit with a notice. Links alone are not opened/fetched. Shared text is excluded from memory suggestions. Needs the offline assistant turned on.
