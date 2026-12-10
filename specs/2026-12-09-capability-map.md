# Capability Map — Grace Launcher changes

Status: approved. See the [approved implementation plan](2026-12-09-implementation-plan.md).

| Module id | Responsibility | Depends on | Spec |
|---|---|---|---|
| `home-wifi-indicator` | Show Wi-Fi disconnection state beside Home battery indicator | Home status row | `2026-12-09-home-wifi-indicator.md` |
| `low-battery-percentage-color` | Turn Home battery percentage text red at or below 20% | Home battery display | `2026-12-09-low-battery-color.md` |
| `assistant-clear-command` | Reset assistant chat through `/clear` | Slash-command and chat reset flows | `2026-12-09-assistant-clear-command.md` |
| `keep-awake-policy` | Keep screen awake on visible assistant and active model-download screen | Assistant/download visibility and progress state | `2026-12-09-keep-awake-policy.md` |
| `news-command-output` | Make regional news commands cards-only while preserving `/news` source behavior | Slash commands and News turn flow | `2026-12-09-news-command-output.md` |

## Build order

The five features are independently testable. The Wi-Fi indicator and battery color share the Home status row, so coordinate those edits if implemented in parallel. `/clear` and regional news both touch slash-command handling; coordinate those edits if implemented in parallel. Run final build and emulator smoke only after feature work is integrated.

## Shared project constraints

- Android app: Kotlin, Jetpack Compose, single Gradle module `:app`.
- Focused behavior tests first (RED → GREEN); existing test locations and conventions apply.
- Relevant checks: `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, `bash ./gradlew :app:assembleDebug`.
- Keep strings in the existing `values/` and `values-<locale>/strings.xml` files. No database changes or new dependencies are specified.

## Final validation on emulator 5590

- Build the debug APK with `ANDROID_USER_HOME=/Users/susuresh/.android` and verify compatibility with the retained debug signing certificate (`f1849f41…`).
- Update-install with `adb -s emulator-5590 install -r`; preserve the app data, downloaded model, and selected model.
- Smoke-test the changed behaviors that can be exercised without changing model selection or deleting model files. Do not uninstall, clear app data, switch devices, or run `connectedDebugAndroidTest`.
- Any model-download runtime check must use a non-destructive method; otherwise record it as not device-verified.
