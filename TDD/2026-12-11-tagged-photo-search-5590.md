# Tagged public-photo search — personal emulator-5590

## Scope and prerequisites
- Authorized device/user: `emulator-5590`, personal user 0 only. Existing private gallery/tags and managed profile are out of scope; no model switches, resets or downloads.
- Lumen `app.lumen`: existing search model 462 MiB and SFace 37 MiB present; both DownloadManager completion preferences true. Initial index: 12 semantic rows, 12 face rows, zero tag examples. Requested names have no collisions.
- Person tags use detected/aligned face crops and SFace identity embeddings (`MainActivity.kt:666–687,781–786`); pet tags use whole-image semantic embeddings. Names are AND filters before semantic ranking (`MainActivity.kt:283–297`), not LLM recognition.
- Downloaded files decoded as JPEG and visually checked: Curie portrait; Einstein at blackboard; Obama head-and-shoulders portrait; Obama standing with folded arms. No pet fixture supplied.

## Expected matrix (written before device searches)
Results below refer only to the four public fixtures; unrelated private results will not be recorded.

| Query/path | Fixture expectation |
|---|---|
| `Barack Obama` | Both Obama files after each has been face-tagged; neither Curie nor Einstein |
| `Marie Curie` | Curie file, no other supplied subject |
| `Albert Einstein` | Einstein file, no other supplied subject |
| `show me photos of Barack Obama wearing a suit` | Results must satisfy Obama face filter; semantic ranking/subset observed, not a fixed accuracy threshold |
| `Albert Einstein at a blackboard` | Must satisfy Einstein face filter; semantic ranking observed |
| `black and white portrait` | Semantic-only control; observe ranking without inventing an absolute relevance threshold |
| `GRACE nonexistent person 20261211` | Unknown text is semantic search, not a known identity filter; no expected zero-result guarantee or confident identity claim |
| `Barack Obama and Marie Curie` | Empty for the supplied single-subject fixtures (tag AND) |
| Grace `/photos` + follow-up | App-rendered photo results; source persists until removed/cleared; first Enter completes slash row, second submits |
| Explicit result tap | Lumen viewer must open the actual selected fixture URI, not merely a same-subject image |

## License/download manifest
Authoritative Commons `imageinfo` with `url|size|mime|extmetadata`, width 800, queried 2026-12-11. Downloads used the returned thumbnail URLs (960 px). Source metadata—not age or filenames—determines licensing. The first Obama candidate was **CC BY 3.0**, contrary to the initial sourcing note; attribution retained here.

| Retained fixture filename | Source and author | Verified license | SHA-256 |
|---|---|---|---|
| `GRACE_20261211_obama_2009.jpg` | [Official portrait of Barack Obama](https://commons.wikimedia.org/wiki/File:Official_portrait_of_Barack_Obama.jpg), Pete Souza | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0), copyrighted=True | `ff969230b4a2262c450c1c3ef3187db18f0c880665bc0342c6cae1a7e1e40612` |
| `GRACE_20261211_obama_2012.jpg` | [President Barack Obama](https://commons.wikimedia.org/wiki/File:President_Barack_Obama.jpg), Official White House Photo / Pete Souza | Public domain, copyrighted=False | `0b290c69894c6779b0345b6665fe828a7b2de96c415943265ecadf9ad15a38ba` |
| `GRACE_20261211_curie_1920s.jpg` | [Marie Curie c. 1920s](https://commons.wikimedia.org/wiki/File:Marie_Curie_c._1920s.jpg), Henri Manuel | Public domain, copyrighted=False | `e776f761207bee6092752f0445bd11eb41c5013c178332aa32812176ee0f3beb` |
| `GRACE_20261211_einstein_1921.jpg` | [Einstein 1921 by F Schmutzer — restoration](https://commons.wikimedia.org/wiki/File:Einstein_1921_by_F_Schmutzer_-_restoration.jpg), Ferdinand Schmutzer / Adam Cuerden | Public domain, copyrighted=False | `772dea9b897dcf228fd1fbeaf13a09ac470acb94a98ccc402eafa66864f0df1a` |

Commons thumbnail transformations only; no additional image edits. No use of the rejected Einstein 1947 candidate.

## Execution results
### Installed fixtures and saved FACE tags — PASS
- Retained album: `/sdcard/Pictures/GRACE_Public_Photos_20261211/`. Refused overwrite; scanned each new file individually with `MEDIA_SCANNER_SCAN_FILE`, no broad media reset.
- MediaStore mapping: Obama 2009 **66**, Obama 2012 **67**, Einstein **68**, Curie **69** (`content://media/external/images/media/ID`). JPEG dimensions respectively **960×1307**, **960×1199**, **960×1261**, **960×1305**.
- Opened each exact URI with supported `ACTION_VIEW` in `app.lumen/.MainActivity`; tapped **Face, tap to name**, entered the real name in the focused **Who is this? → Name** field and saved via IME Done. All four saves displayed `Tagged "NAME". Search "NAME" to find them.` Never used **Tag pet** or direct database writes.
- Store confirms normalized names, all **kind 1 (face)**: `barack obama` two examples, `albert einstein` one, `marie curie` one. No preexisting-name collision.
- Final index: **16 semantic, 16 face, 3 tag rows**, including all four new IDs. Read-only comparison confirmed all original 12 semantic rows and all original 12 face rows unchanged, including fingerprints/vector bytes.

### Actual Grace `/photos` expected/actual matrix
Used the installed real apps, not synthetic vectors/providers. First Enter selected `/photos`; subsequent Enter submitted the query. Follow-ups omitted `/photos`, proving source persistence. Every returned card was explicitly tapped and its actual Lumen **Viewing** URI mapped to MediaStore—not inferred from the source filename or query. Private result identifiers/content are omitted.

| Query | Actual ordered IDs | Assessment |
|---|---|---|
| `Barack Obama` | **67,66** | PASS: both Obama fixtures, neither other subject |
| `Marie Curie` | **69** | PASS: correct fixture only |
| `Albert Einstein` | **68** | PASS: correct fixture only |
| `show me photos of Barack Obama wearing a suit` | **66,67** | PASS: natural-language name/context search stayed inside Obama face filter |
| `Albert Einstein at a blackboard` | **68** | PASS: correct named/context fixture |
| `black and white portrait` | **69,68,66** | Observation: semantic ranking also returned a color Obama portrait; not strict visual-attribute filtering |
| `GRACE nonexistent person 20261211` | Four non-fixture matches | Observation: unknown text gets semantic nearest matches, not guaranteed zero results or verified identity. Generic `Lumen matches` label, no person-identity claim. No absolute rejection threshold was approved. |
| `Barack Obama and Marie Curie` | **empty** | PASS: AND, not OR; `No matching photos in Lumen.` |

- Each explicit tap opened the corresponding Lumen viewer; initial Obama viewers also reported **Loaded** for the same exact public URIs. Back from the reused Lumen task reached its gallery; HOME → reopen assistant retained Photos/results. Initial automation assumed a one-Back return; navigation corrected, no product defect inferred.
- Actual Lumen search UI independently returned **67,66** for Obama, **69** for Curie, **68** for Einstein, no photo rows for the AND query.
- Photos chip removal cleared source/results. Re-selection plus Curie returned one card. `/clear` first Enter completed the slash row without clearing; second Enter removed source/cards/draft, leaving chat open.
- Visually examined public-only Lumen and Grace screenshots: both corresponding Obama portraits, app-rendered cards/status, no LLM-written identification. No private screenshot/content added to repository.

### Focused checks / TDD accounting
Existing TDD records inspected: Grace `TDD/2026-12-11-photos-assistant.md`; Lumen `TDD/2026-12-11-grace-photo-search.md`. **No deterministic defect established; no new failing test, production edit or new RED→GREEN cycle claimed.** Existing focused tests support deterministic parser/protocol/consumer behavior, not model accuracy.

Commands used JDK `/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home` and `ANDROID_USER_HOME=/Users/susuresh/.android`:

```sh
# Lumen repo; ANDROID_HOME / ANDROID_SDK_ROOT set to Grace's existing sdk.dir.
bash ./gradlew :app:testDebugUnitTest --tests app.lumen.SearchTest --tests app.lumen.PhotoProtocolTest
# PASS: 4 + 6 tests, zero failures/errors/skips.
# Grace repo:
bash ./gradlew :app:testDebugUnitTest --tests com.galaxyrio.gracelauncher.assistant.PhotosConsumerTest
# PASS: 8 tests, zero failures/errors/skips.
```

Initial Lumen invocation failed before tests because SDK location was unset; existing SDK environment supplied, retry PASS. Environment failure is **not TDD RED**; stale XML from that failed invocation was not counted as success.

### Retained state / limitations
- **Retained personal 5590 additions:** four public files, three names/four face examples, four semantic/face index additions. Grace left showing two Obama cards with Photos selected; Lumen's last direct query `Barack Obama`. No fixture cleanup requested/performed.
- Local uncommitted execution material: `/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/grace-public-photos-20261211/` (`manifest.json`, public JPEGs/contact sheet, public-only screenshots, sanitized query/tag logs). Repository evidence: this document and `tasks.md` only.
- Installed identities inherited from coordinator, **not rehashed here**: Grace debug 1.2.25/33 SHA-256 `dc4032d42e6c8450c8e7abece81b4de455ef33c674dbd083d8c2de92099e52d6`; Lumen debug 1.3/4 SHA-256 `2e1b2086f526c1ce9546af906db9bd5fa30a6ed4a36a72419599ce70820b291a`; signer `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`.
- No APK/test APK installation, device instrumentation, model download/switch, data clear, uninstall, profile/policy change, other-device contact, commit or push. Original private index rows preserved as checked above.
- **Unchecked:** unseen/untagged-face generalization, pet tagging (no fixture), calibrated semantic rejection thresholds, release/R8/physical devices, Binder security/cancellation faults, accessibility, exhaustive visual QA, full suites/lint. All four images were tagged examples—not an unseen-face benchmark. Never describe semantic-only/unknown-name nearest matches as verified identities.
