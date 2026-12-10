# Spec Delta: Ask Grace Attachment Intake

Status: approved (2026-12-10)

## Objective

Create one bounded, temporary intake/staging path for a single attachment. Android Share and the composer picker must converge on it rather than copy files independently.

## Current Behavior

Ask Grace currently accepts shared text through `ShareToGraceActivity.kt`, `assistant/SharedText.kt`, and `MainActivity.receiveShared()`. There is no file intake. Chat and shared-text state live in `assistant/AssistantChatState.kt` and are cleared or retained according to Back, `/clear`, and HOME behavior described in the [capability map](2026-12-10-ask-grace-attachments.md).

## New Behavior

- Accept file content through a granted content URI, not a provider path. Validate actual content; MIME type, filename, and extension are hints, not proof.
- Use one bounded temporary intake path and at most one staged item. Keep a previous valid item if a replacement fails. Report unsupported, unreadable, revoked, corrupt, or over-limit input visibly; never make it disappear silently.
- Use app-private temporary storage only if needed; do not persist grants or content in shared storage, backups, preferences, or the database. Clean up on removal/replacement, failure, cancellation, `/clear`, Back/close, disable/dispose, and the existing chat-reset/model-change paths. HOME minimize retains the active chat. Do not delete or switch downloaded models.
- Bind asynchronous results to the active chat/selection so stale work cannot restore a removed or replaced item. Clean process-death leftovers on a later safe startup if temporary files are used.

## Success Criteria

- Share and picker inputs use the same validator, bounded reader, and staged-item lifecycle.
- Content validation rejects unsupported or misleading metadata safely; every rejection is visible and no provider path or parser exception is shown.
- Replacement, repeated selection, cancellation, stale callbacks, and chat reset leave no orphaned temporary attachment data; a failed replacement does not silently remove the previous valid item.
- No raw attachment data, URI, or filename is logged or persisted, and intake requires no broad storage permission.

## Boundaries

- Always: keep intake temporary, bounded, shared by both entry points, and compatible with the current chat lifecycle; surface failures.
- Ask first: persistent attachment storage/grants, multiple queued attachments, broader permissions, new dependencies, or changed supported formats.
- Never: trust paths or MIME metadata alone; silently discard unsupported input; persist or log attachment content; alter downloaded model files.

## Project Touchpoints and Verification

- Existing handoff: `app/src/main/java/com/galaxyrio/gracelauncher/ShareToGraceActivity.kt`, `MainActivity.kt`, `assistant/SharedText.kt`, and `assistant/AssistantChatState.kt`. Focused tests belong under `app/src/test/java/com/galaxyrio/gracelauncher/assistant/`; lifecycle/UI coverage belongs under `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/`.
- After spec approval, write tests first for content-vs-metadata validation, bounded reads, provider failures, replacement, cleanup, and stale results. Then run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebugAndroidTest`. These commands were not run for this spec.

## Open Questions

- Resolved for intake (2026-12-10): enforce streamed-byte caps of 20 MiB for JPEG/PNG/WebP, PDF, and DOCX; 1 MiB for TXT/Markdown. Reject recognized MIME/name conflicts; resolve generic or missing hints using recognized names and signatures. Sniff JPEG/PNG/WebP/PDF/ZIP; determine text subtype from MIME/name. Treat `application/zip` and `application/octet-stream` as DOCX candidates only with `.docx` or later OOXML verification; reject generic ZIP without `.docx`.
- Use content URIs only and reject this app's authorities. Stage randomized files under an app-private dedicated cache session; allow one active item plus one replacement in progress. Cancellation/failure cleans the candidate. Startup prunes only marked sessions older than 24 hours, at most 32 stale entries per sweep, while a file lock protects live sessions. Never persist grants or use provider paths as filesystem paths.
- Processing-time limits for later format preparation remain open.
