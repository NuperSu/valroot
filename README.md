# Valroot

A Kotlin Multiplatform, watch-only portfolio tracker for Android and desktop. Its shared interface uses Main, Portfolio and Insights, with account, public Bitcoin address, activity, reporting and settings workflows available from the menu. The shared core provides exact amounts, ownership scopes, SQLite persistence, raw provenance, a versioned activity ledger, Esplora history, historical holdings, asset prices, FIFO accounting, user corrections, reconciliation and encrypted portable backup. Public descriptors and xpub wallets support bounded address discovery; see [supported wallet imports](docs/bitcoin-wallets.md). EVM addresses are read through Alchemy ([EVM](docs/evm.md)), Bybit, Binance and MEXC accounts through read-only API keys, and Hyperliquid spot accounts by public address ([exchanges](docs/exchanges.md)). Valroot does not sign transactions or accept private keys. Release 1.0.0 limits, builds and recovery steps are in [release](docs/release.md); the [Gate D audit](docs/gate-d-audit.md) lists what remains.

Solana mainnet addresses support SOL, fungible tokens and native staking through Helius. See [Solana wallets](docs/solana.md) for setup and coverage. The [product roadmap status](docs/roadmap-status.md) tracks the remaining gates.

## Build and run

Use JDK 25 and an Android SDK with platform 37 (`platforms;android-37.0`) and build tools 36.0.0. Set `ANDROID_HOME` to the SDK directory or set `sdk.dir` in untracked `local.properties`.

```sh
./gradlew -Pvalroot.signing=debug ktlintCheck :core:jvmTest :core:testAndroidHostTest :sharedUi:jvmTest :desktopApp:test :uiModel:test :androidApp:lintDebug :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest :androidApp:assembleRelease :desktopApp:packageUberJarForCurrentOS :desktopApp:createDistributable
./gradlew :desktopApp:run
```

Headless shared UI tests need an X display; use Xvfb with `SKIKO_RENDER_API=SOFTWARE` on Linux.

For a fresh Android 8.0+ development install, use Android Studio or build the debug APK with `./gradlew :androidApp:assembleDebug`. The APK is `androidApp/build/outputs/apk/debug/androidApp-debug.apk`.

To update a release installation and keep its data, configure the same signing key as the installed APK. The default configuration file is `~/.config/valroot-release/signing.properties`; `-Pvalroot.signing=<file>` names another. A release build fails without a key whose certificate matches `androidApp/release-certificate.sha256`. `-Pvalroot.signing=debug` signs it with the debug key instead, for checks only, as in the command above. See the [release signing and recovery instructions](docs/release.md#builds).

Find the phone's serial with `adb devices -l`, then update Valroot in its current Android profile:

```sh
export ANDROID_SERIAL=YOUR_PHONE_SERIAL
phone_user=$(adb shell am get-current-user) || exit
./gradlew :androidApp:assembleRelease &&
  adb install --user "$phone_user" -r androidApp/build/outputs/apk/release/androidApp-release.apk &&
  adb shell am start --user "$phone_user" -n io.valroot.android/.MainActivity
```

If Gradle selects a different SDK from the one you prepared, set `sdk.dir=/absolute/path/to/sdk` in local `local.properties`. The selected SDK must contain the required platform, build tools and accepted licenses. Keep `ANDROID_HOME` and `ANDROID_SDK_ROOT` consistent when setting both.

The wrapper pins Gradle 9.8.1 with a distribution checksum. Dependency versions are in `gradle/libs.versions.toml`. CI uses JDK 25, installs the required SDK, validates the wrapper, runs checks, and compiles the shared iOS libraries. Successful runs upload the Android debug APK, Linux desktop JAR and self-contained Linux archive. The Android instrumentation APK is built for device testing.

## Structure

- `core`: shared financial/identity primitives, ownership, transactional storage, provenance, ledger, connector contracts and synchronization, asset/price registry, holdings, accounting, overlays and portable backup; common tests run on JVM and Android host, with SQLite integration tests on JVM.
- `sharedUi`: shared responsive Compose portfolio workflows for Android and JVM.
- `androidApp`: activity, foreground sync service and notification, document picker, WorkManager refresh and native reliability harness.
- `desktopApp`: Compose desktop window, file dialogs, scheduled refresh and runnable JAR packaging.
- `uiModel`: deterministic Compose fixture host (`./gradlew :uiModel:run`) that renders the shared presentation layer with illustrative crypto-only data and preview actions; it reads no ledger and calls no provider.

Source requests require consent and disclose watched addresses to the chosen HTTPS indexer. The live database is plaintext; the optional privacy lock is a screen barrier, while portable backups are encrypted. Logs use fixed event names without free-form messages, exception payloads or portfolio data. There is no analytics or telemetry integration.

The [historical plans](docs/archive/README.md) preserve earlier scope and decisions. See [Milestone D acceptance](docs/milestone-d.md), [financial-core acceptance](docs/milestone-b.md), [Milestone A acceptance](docs/milestone-a.md), [architecture](docs/architecture.md), [reference audit](docs/reference-audit.md), and [validation evidence](docs/validation.md) for scope and verification details.
