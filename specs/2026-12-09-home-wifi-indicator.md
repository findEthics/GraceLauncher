# Spec: Home Wi-Fi indicator (`home-wifi-indicator`)

Status: approved.

## Objective

Show a red crossed Wi-Fi icon beside the Home battery display when the device is not associated with a Wi-Fi network. Hide the icon when Wi-Fi is associated.

## Behaviour and success criteria

- Visibility reflects Wi-Fi association only. Cellular availability and internet reachability do not affect it.
- Association changes update the icon while Home is displayed, without restarting the launcher.
- The disconnected icon is red, visibly crossed, accessible, and styled/positioned consistently with `RingerIndicator` beside the battery.
- The connected state renders no Wi-Fi icon.
- The icon does not overlap or disrupt battery, weather, or ringer indicators.

## Tech stack, structure, and style

- Kotlin/Compose in `:app`; follow surrounding Home status-row and `RingerIndicator` patterns.
- Relevant paths: `ui/home/RingerIndicator.kt`, `ui/home/HomeScreen.kt`, `AndroidManifest.xml`.
- Keep any new text in existing localized `strings.xml` files. Do not add a dependency.

## Testing strategy (TDD)

- First add focused tests for associated/disconnected visibility and state changes, using the repository's existing test conventions.
- Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.
- On 5590, verify visible/hidden behavior across Wi-Fi association changes if the emulator exposes a reliable, reversible toggle. Preserve the retained model setup.

## Boundaries

- Always: use Wi-Fi association, not internet validation or the default network as a proxy; follow the ringer indicator's visual/accessibility conventions.
- Ask first: add any permission not already available or required by the chosen supported API.
- Never: add a setting or persistent Wi-Fi state.

## Out of scope

- Wi-Fi signal strength, network name, cellular state, and connectivity troubleshooting.

## Open questions

- None at the behavior level. The implementation plan must identify a supported association signal and a safe emulator verification method; do not assume the emulator's default network represents Wi-Fi association.
