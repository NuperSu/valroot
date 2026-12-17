# Valroot source cleanup

Baseline: [f9eff11a8e](https://github.com/NuperSu/valroot/commit/f9eff11a8e8f2492bd257c8e38a76eb11e1650d0). This ZIP is a separate source snapshot. The GitHub repository was not modified.

## Net size

| Physical lines | Baseline | This snapshot | Reduction |
| --- | ---: | ---: | ---: |
| Production Kotlin | 85,098 | 84,026 | 1,072 (1.26%) |
| All Kotlin, including build scripts and tests | 139,166 | 138,071 | 1,095 (0.79%) |

Counts use tracked baseline paths and the surviving tracked plus intentionally added source files; blanks and comments count. Production means Kotlin under main source sets, not build scripts, tests or debug-only sources. This is smaller than the requested 20–50%. No tests or product features were intentionally removed, no generated-source substitution or minification was used, and the archive is not presented as a released or signed build.

## Changes

- Removed unreferenced shared Compose components and helpers. Kept both navigation modes and the standalone preview.
- Reused shared account-form presentation, navigation and display helpers without removing provider-specific paths.
- Consolidated bounded UTF‑8 response reads and repeated exchange value parsing. Added three reader tests for split UTF‑8 at the limit, overflow/close and cancellation at EOF.
- Reused receipt and chain parsing, Bitcoin graph primitives, and test fixtures while keeping migrations, test cases, and supported connectors.
- Shared Android/desktop host routines and repeated Android document display-name lookup.

## Verification

- Untouched baseline `:core:jvmTest`: 998 passed.
- Modified `:core:jvmTest`: 1,001 passed, including 3 new tests.
- Modified `:core:testAndroidHostTest`: 73 passed.
- Modified `:desktopApp:test`: 34 passed; `:uiModel:test`: 1 passed.
- `ktlintCheck`, `checkFileSizes`, and `git diff --check` passed.
- Android lint, debug APK, instrumentation APK, and unsigned release APK built. Instrumentation was compiled, not run on a device.
- Linux desktop JAR built and opened a 1100×800 Valroot window under a virtual display.
- macOS, Windows, and iOS platform execution were not verified here. No live financial accounts or production data were used for testing.
- Audit used 19 GPT‑6.3 Astra subagents at max reasoning, including the five added after the first update. The thread limit blocked a twentieth.
- Shared UI: 321 of 323 passed on the complete run. The two failures (history button not yet visible and a one-minute coroutine timeout in manual entry) both passed on a focused rerun with no source or test changes. The full run was not all-green in one pass.

