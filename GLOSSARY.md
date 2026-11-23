# Grace Assistant Memory

The offline assistant's long-term memory: durable facts the user chooses to keep, and the suggestions that offer them.

## Language

**Memory**:
A durable fact, preference, place, plan or event about the user that the user explicitly saved.
_Avoid_: Note, fact, entry

**Suggestion pass**:
One extraction run over a just-closed chat (closed with Back) that proposes memories the user stated.
_Avoid_: Suggest job, extraction, close pass

**Pending suggestion**:
A proposed memory from a suggestion pass, waiting to be shown as an editable card at the next chat open. It becomes a Memory only if the user saves it.
_Avoid_: Draft memory, candidate card

**Pass outcome**:
The content-free result of one suggestion pass (for example: cards produced, nothing found, cancelled, timed out), kept so failures are visible.
_Avoid_: Drop reason, error, status
