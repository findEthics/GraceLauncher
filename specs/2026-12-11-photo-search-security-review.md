# Photo-access security review — 2026-12-11

## Verdict

**Scoped static review complete; no confirmed security findings or static security blockers.** This is not global app approval or cross-app runtime acceptance. No implementation, tests, builds, devices, signing operations or delegation performed. Existing author test/build evidence was not rerun or independently verified.

Scope: integrated Lumen provider/protocol and OPEN_PHOTO/runtime-search changes; Grace photo client/session/UI and direct routing/lifecycle dependencies; manifest visibility/export and build-variant trust configuration. Approved contracts: both repositories' `specs/2026-12-11-*-photo*.md`, particularly Grace's frozen contract at lines 7–14. Other gallery/assistant behavior was not audited.

Paths below are relative to each repository. Lumen Kotlin prefix: `app/src/main/java/app/lumen/`; Grace Kotlin prefix: `app/src/main/java/com/galaxyrio/gracelauncher/assistant/`.

## Three highest-risk boundaries

### 1. Unauthorized gallery access / forged viewer caller — no finding

- Lumen `PhotoSearchProvider.kt:27–36,66–75,118` checks actual Binder UID, exact sole package and current sole signer before request parsing or gallery/runtime access. Identity is cleared only afterward and restored in `finally`. Unsupported provider/file/write operations are denied (`150–156`). No original URI/path is returned.
- `PhotoProtocol.kt:15–17` permits Grace's release pin; its debug pin requires a debuggable Lumen process. Grace `PhotoClient.kt:23–33,77–80` and `PhotoSearch.kt:53–58` pin the resolved provider owner/signature before search/cancel/open; debug trust requires `BuildConfig.DEBUG`. Inspected build-type configuration and debug/release manifest override locations do not enable release debuggability or substitute these policies. This is source evidence, not merged-APK verification.
- Lumen `PhotoProtocol.kt:49–66` supplies random 128-bit, owner-UID-bound handles with monotonic ten-minute expiry and a 64-entry cap. `PhotoSearchProvider.kt:47–53` treats Activity opening as bearer-capability access and rechecks permission/current owner trust. `MainActivity.kt:310–325,352–361,423–428,513–524` carries a valid handle into the existing viewer through both creation and new-intent paths. Invalid handles do not assign a new selection. The explicit launch carries no URI grant or claimed caller identity.
- Concrete attack considered: another installed app calls search/cancel or explicitly launches OPEN_PHOTO with a guessed handle. The former is denied before gallery access; the latter requires possession of an unexpired random capability. No bypass identified.

### 2. Cancellation/publication races and resource bounds — no finding

- Lumen `PhotoProtocol.kt:69–88` synchronizes active ownership, invalidation and publication. `PhotoSearchProvider.kt:86–116` checks generation around work and mints handles only within guarded publication after measuring the response. A cancellation that wins before publication prevents old results/handles from being published.
- Lumen `MainActivity.kt:269–297` snapshots Store state under its monitor, releases it before native inference, and uses the existing synchronized `embedQuery`/`embedImage` methods (`203–204`). Native work can finish after cancellation; the active gate remains occupied while unwinding rather than admitting an unbounded queue.
- **Pre-registration race, explicitly bounded/best-effort:** cancellation can reach Lumen before the corresponding search registers. A nonmatching cancel does not reserve a tombstone (`PhotoProtocol.kt:74–82`), so the later search can execute. This matches the approved active-request cancellation contract, not a demonstrated unauthorized disclosure. Grace invalidates its generation before cancellation, and late completion cannot populate the UI (`PhotoSearch.kt:19–35`).
- Grace `PhotoClient.kt:35–68,83–97` uses a 12-second consumer timeout, at most three workers, measured 300-KiB response limits, per-row 24-KiB limits and JPEG header dimensions checked before bitmap allocation. Lumen bounds/scales thumbnail work and measures the result before issuing handles (`PhotoSearchProvider.kt:100–110,133–147`; `MainActivity.kt:118–126`). A hung Binder/native call is not forcibly terminated: worker exhaustion can produce failure until work returns, with no automatic retry. Runtime timing/allocation behavior remains unverified.

### 3. Photo data entering model/Web/memory/history — no finding

- Grace `AssistantController.kt:278–283,312–324` routes photo submits before ordinary inference/source processing. `PhotoSearch.kt:40–50` consumes literal follow-ups, clears the submitted draft/shared block/memory chip, and does not create a ChatTurn. Results live separately in `PhotoSession`, not transcript/history/source-N structures.
- Source entry/removal clears the draft and invalidates results/work (`AssistantChatState.kt:94–100`); UI removal/source selection uses that setter (`AssistantUi.kt:189,414–418,521–529`). Clear/Back/model switch/disable/dispose reach cancellation/reset (`AssistantController.kt:121–123,153–159,231–237,327–330,991–1009`; `AssistantChatState.kt:130–136`). HOME/minimize retains RAM state as approved. Process death discards these ordinary in-memory objects.
- Back's memory-suggestion input is the existing transcript, not the photo session (`AssistantController.kt:233–237`). Photo search cancels suggestion processing via `suggestions.onSubmit()` (`313`); no photo query/result insertion into inference, Web, memory or history was identified in the reviewed flow. Existing assistant enablement remains, but photo routing precedes the ordinary model path, as approved. Missing/untrusted Lumen produces fixed client statuses without fallback.
- Concrete leak scenario considered: clear/remove/change source while a search is running, then submit an ordinary Web/model message. Generation invalidation blocks late photo insertion, and source transitions erase the photo draft rather than forwarding it.

## Remaining runtime acceptance (not static-review incompleteness)

- Real Binder UID/package/signature denial, release rejecting debug, debug admitting only approved pins, and final merged APK debuggability/signers.
- Cold persisted-index search and native serialization; permission revocation and unavailable/model/indexing states; actual Parcel/JPEG bounds and latency.
- Cancel before registration, during native work and near publication; clear/remove/model-switch/dispose with late replies; bounded-worker saturation.
- Explicit viewer opening, expiry/eviction/process-death/revoked-owner failure, and RAM-only lifecycle/visual behavior on the separately authorized target.

No cross-app runtime or signed-release acceptance is claimed. No broader gallery/assistant audit, model-quality assessment or cryptographic-artifact verification was performed.
