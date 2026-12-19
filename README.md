# Valroot

Valroot is a watch-only cryptocurrency portfolio tracker for Android, Linux, Windows x64, and macOS 26 or later on Apple silicon. Kotlin Multiplatform shares Portfolio, Markets and Analysis across platforms. Use More on compact screens or the desktop sidebar to find accounts, activity, favorites, alerts and settings.

Track [Bitcoin addresses, public descriptors and xpub wallets](docs/bitcoin-wallets.md) through Esplora, [EVM addresses](docs/evm.md) through Alchemy, and [Solana SOL, fungible tokens and native staking](docs/solana.md) through Helius. Address discovery for descriptors and xpubs has a scan limit. [Connect Bybit, Binance or MEXC](docs/exchanges.md) with read-only API keys, or track Hyperliquid spot by public address. Valroot does not sign transactions or accept private keys.

Valroot stores exact amounts in SQLite and keeps a versioned ledger with source records, ownership scopes, user corrections and reconciliation. It calculates historical holdings, values assets with saved prices, tracks [cost basis](docs/accounting-methods.md) and exports encrypted portable backups. See the [release limits and recovery instructions](docs/release.md), [Gate D audit](docs/gate-d-audit.md) and [roadmap status](docs/roadmap-status.md).

[Sync Android and desktop using your WebDAV server](docs/device-sync.md).

See [Find a settings section, reset History filters, and filter Favorites](docs/guide/sprint-features.md) for three shortcuts that work on the device.

See [the workspace guide](docs/redesign.md) for the updated navigation, themes and build commands.


[Analysis, Time Machine, and the product expansion](docs/product-expansion.md)

## Build and run

Run these commands from the project root, including after extracting a source ZIP. The Gradle build does not require Git history. On Linux or macOS, run `chmod +x gradlew` if your extractor does not preserve executable permissions. On Windows, use `gradlew.bat` instead.

Use OpenJDK 25. To build Android from a terminal, install the Android SDK command-line tools, set `ANDROID_HOME` to the SDK directory, and run `sdkmanager` from its `cmdline-tools/latest/bin` directory or add it to your `PATH`. Either set `JAVA_HOME` to OpenJDK 25 or put its `bin` directory on your `PATH`.

```sh
sdkmanager 'platforms;android-37.0' 'build-tools;36.0.0'
sdkmanager --licenses
./gradlew -Pvalroot.signing=unsigned :androidApp:assembleRelease
```

The command writes `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk` for independent signing. Android Studio is optional. Valroot uses AndroidX WorkManager and Android system notifications. Its Android release has no Firebase or Google Play Services dependency.

To run the checks and build both apps:

```sh
./gradlew -Pvalroot.signing=unsigned ktlintCheck :core:jvmTest :core:testAndroidHostTest :sharedUi:jvmTest :desktopApp:test :uiModel:test :androidApp:lintDebug :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest :androidApp:assembleRelease :desktopApp:packageUberJarForCurrentOS :desktopApp:createDistributable
./gradlew :desktopApp:run
```

Headless shared UI tests need an X display. On Linux, use Xvfb with `SKIKO_RENDER_API=SOFTWARE`.

For a fresh Android 8.0+ development install, build the debug APK with `./gradlew :androidApp:assembleDebug`. The APK is `androidApp/build/outputs/apk/debug/androidApp-debug.apk`.

To update a Valroot release installation and keep its data, configure the same signing key as the installed APK. By default, Gradle reads `~/.config/valroot-release/signing.properties`. Use `-Pvalroot.signing=<file>` to supply another file. By default the release build requires a key whose certificate matches `androidApp/release-certificate.sha256`. See the [release signing and recovery instructions](docs/release.md#builds).

Find the phone's serial with `adb devices -l`, then update Valroot in its current Android profile:

```sh
export ANDROID_SERIAL=YOUR_PHONE_SERIAL
phone_user=$(adb shell am get-current-user) || exit
./gradlew :androidApp:assembleRelease &&
  adb install --user "$phone_user" -r androidApp/build/outputs/apk/release/androidApp-release.apk &&
  adb shell am start --user "$phone_user" -n io.valroot.android/.MainActivity
```

If Gradle selects a different SDK from the one you prepared, set `sdk.dir=/absolute/path/to/sdk` in local `local.properties`. The selected SDK must contain the required platform, build tools and accepted licenses. Keep `ANDROID_HOME` and `ANDROID_SDK_ROOT` consistent when setting both.

The wrapper pins Gradle 9.8.1 with a distribution checksum. Dependency versions are in `gradle/libs.versions.toml`. CI uses JDK 25, installs the required SDK, validates the wrapper, runs checks, and compiles the shared iOS libraries. Successful runs upload the Android debug APK, Linux desktop JAR and self-contained Linux archive. The main workflow runs the Windows desktop checks and uploads an unsigned MSI. The manual macOS installer workflow runs the macOS desktop checks, smoke-tests startup and uploads an unsigned DMG. The Android instrumentation APK is built for device testing.

## Structure

- `core`: shared types for amounts and identities, ownership, storage, the ledger, connectors and sync, assets and prices, holdings, accounting, corrections and portable backup. Common tests run on JVM and Android host. SQLite integration tests run on JVM.
- `sharedUi`: shared responsive Compose portfolio workflows for Android and JVM.
- `androidApp`: activity, foreground sync service and notification, document picker, WorkManager refresh and native reliability tests.
- `desktopApp`: Compose desktop window, file dialogs, scheduled refresh and runnable JAR packaging.
- `uiModel`: Compose preview with fixed crypto examples and sample actions (`./gradlew :uiModel:run`). It reads no ledger and calls no providers.

Source requests require consent and disclose watched addresses to the chosen HTTPS indexer. The live database is plaintext; the optional privacy lock is a screen barrier, while portable backups are encrypted. Logs use fixed event names without free-form messages, exception payloads or portfolio data. There is no analytics or telemetry integration.

The [historical plans](docs/archive/README.md) preserve earlier scope and decisions. See [Milestone D acceptance](docs/milestone-d.md), [financial-core acceptance](docs/milestone-b.md), [Milestone A acceptance](docs/milestone-a.md), [architecture](docs/architecture.md), [reference audit](docs/reference-audit.md), and [validation evidence](docs/validation.md) for scope and verification details.
