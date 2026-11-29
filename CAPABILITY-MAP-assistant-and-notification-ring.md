# Capability Map: Assistant Send Button and Notification Ring

Status: both modules implemented 2026-11-29 (1.2.21/29); JVM/lint/debug-build checks passed; on-device, OEM native-AOD and visual verification pending.

| Module id | Responsibility | Depends on | Specification |
|---|---|---|---|
| assistant-send-button | Configurable trailing Send control in the existing assistant composer | Existing assistant/settings/theme infrastructure | [SPEC-assistant-send-button.md](SPEC-assistant-send-button.md) |
| notification-camera-ring | Optional native-AOD blackout with notification-app symbols (amended 2026-11-29; formerly a camera ring) and Productivity calibration settings | Existing accessibility service, notification listener, settings/theme infrastructure | [SPEC-notification-camera-ring.md](SPEC-notification-camera-ring.md) |

Build order: **assistant-send-button → notification-camera-ring**. This is sequencing, not a dependency between modules; either can ship independently.

Implementation plan: `assets/plans/2026-11-29-assistant-send-button-aod-ring.md` (local, intentionally not committed). Evidence and pending checks: `tasks.md`. Do not create duplicate `tasks/plan.md` or `tasks/todo.md` artifacts.
