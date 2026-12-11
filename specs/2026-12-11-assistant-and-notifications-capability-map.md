# Capability Map: Assistant and Notification Work

**Status:** USER APPROVED | **Date:** 2026-12-11

The user approved this map and the module specifications. Photos consumer implementation follows the implemented Lumen v1 provider and the later RAM-only decision; no notification production changes are included in that assignment.

| Module id | Responsibility | Depends on | Status / boundary |
|---|---|---|---|
| `lumen-photo-provider` | Lumen-side authenticated photo search/status/cancel contract over existing person/pet tags, read-only | — | Separate provider work by another worker; no Lumen repository changes in this task. |
| `grace-photo-search` | Grace `/photos` source, trusted provider client, in-app result thumbnails, explicit open-in-Lumen action, privacy and cancellation | `lumen-photo-provider` | Draft spec: [`2026-12-11-photos-assistant.md`](2026-12-11-photos-assistant.md); not approved. |
| `notification-adjustment-preview` | Ring notification adjustment preview | — | Independent work by another worker; its files are not edited here. |
| `work-profile-notification-icons` | Launcher icons for work-profile apps | — | Independent work by another worker; its files are not edited here. |
| `paperclip-check` | Read-only check of the existing paperclip control | — | Recon complete: Paperclip and Send already use Material3 `IconButton` with a 24dp `Icon`; no code/spec edit. |

**Build order:** `lumen-photo-provider` → `grace-photo-search`. The notification modules are independent of each other and of the photo-search path. `paperclip-check` is closed as recon-only, not an implementation module.

The notification worker's artifacts (`specs/2026-12-11-notification-adjustments.md` and `TDD/2026-12-11-notification-adjustments.md`) and the Lumen repository are outside this worktree scope and were not edited. No notification behavior is specified by this map beyond the module boundaries above.

**Gate:** No implementation or detailed planning starts until the map and the applicable module spec are reviewed and approved. The module IDs above are stable for this initiative; change them only through an explicit map revision.
