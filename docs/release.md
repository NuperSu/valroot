# Release builds and recovery

Valroot is a local-first, watch-only portfolio tracker for Android 8.0 and later, Linux, Windows x64 and macOS 26 or later on Apple silicon. It runs without a Valroot account or server.

## Builds

- **Android.** `./gradlew :androidApp:assembleRelease` uses R8 to shrink the APK and signs it with the release key. The release APK runs on 64-bit ARM (`arm64-v8a`) phones only; debug and test APKs also run on x86_64 emulators. Put `storeFile`, `storePassword`, `keyAlias` and `keyPassword` in `~/.config/valroot-release/signing.properties`. To use a different file, pass `-Pvalroot.signing=<file>`. The build stops at its first step if the configuration is missing or incomplete, or if the key's certificate differs from the SHA-256 fingerprint in `androidApp/release-certificate.sha256`.
- **Independent Android signing.** CI and third-party distributors build the standard release with `./gradlew -Pvalroot.signing=unsigned :androidApp:assembleRelease`. The APK is `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk`. It omits the encrypted Google Play dependency metadata. Use `-Pvalroot.signing=debug` to build the locally installable `androidApp-release-debug-signed.apk` test APK. Android requires the installed and update APKs to use the same signing key. To switch signing keys, export a portable backup before uninstalling, then install the new APK and restore the backup.
- **Linux.** `./gradlew :desktopApp:createDistributable` builds a self-contained app with its own Java runtime in `desktopApp/build/compose/binaries/main/app/Valroot`. `packageDeb` builds a Debian package on systems with `dpkg`. `packageUberJarForCurrentOS` builds a JAR that needs Java 25. Data lives in `~/.local/share/valroot`.
- **macOS.** Use `packageDmg` on an Apple silicon Mac running macOS 26 or later, the minimum required by the bundled secp256k1 library. `scripts/build-macos-dmg.sh` checks the host, finds or installs JDK 25, and builds the installer with its own Java runtime. Data lives in `~/Library/Application Support/Valroot/Data`. The privacy lock uses Keychain and notifications use Notification Centre. For the unsigned build, confirm the first launch in System Settings › Privacy & Security › Open Anyway.
- **Windows.** Use `packageMsi` on Windows x64 to build an installer with its own Java runtime. Data lives in `%LOCALAPPDATA%\Valroot\Data`. Windows encrypts the privacy-lock verifier with the user's data protection key. Notifications appear in the tray. For the unsigned installer, confirm SmartScreen's prompt through More info › Run anyway.

The bundled SQLite library supports Apple silicon on macOS and x64 on Windows.

For F-Droid build metadata, use `androidApp` as the Gradle subdirectory and pass `valroot.signing=unsigned` in `gradleprops`. See the [F-Droid build metadata reference](https://f-droid.org/docs/Build_Metadata_Reference/#Builds.gradleprops).

The main GitHub Actions workflow verifies Android, Linux and Windows builds. Run the separate macOS installer workflow manually when you need a DMG and a macOS launch check.

## F-Droid listing

The [Fastlane listing](../fastlane/metadata/android/) contains English and Russian text. Name each release note after the Android `versionCode`. Use the root [AGPL-3.0 license](../LICENSE) for the F-Droid license field. Capture screenshots from a fresh emulator with synthetic records and the example-data label visible where the app displays it.

Include the listing in the source revision selected for the F-Droid build. Leave the separate `Name`, `Summary` and `Description` fields out of the F-Droid recipe so the localized text comes from the repository. See [F-Droid listing metadata](https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/).

## Supported sources

All sources are read-only. Each source's coverage is shown on its account, and amounts whose history is incomplete stay out of measured values and returns.

- **Bitcoin mainnet**, watch-only. Accepted inputs: single addresses, mainnet `xpub` keys (native SegWit receive and change branches) and the descriptors `addr`, `pkh`, `wpkh` and `sh(wpkh)` with unhardened derivation. Legacy and nested-SegWit extended-key versions (`ypub`, `zpub`), Taproot descriptors and multipath syntax are not accepted; see [wallets](bitcoin-wallets.md). Key handling uses ACINQ's bitcoin-kmp with libsecp256k1. History comes from an Esplora-compatible API: blockstream.info by default, failing over to mempool.space while it is unavailable; a custom endpoint is used alone and must answer as Bitcoin mainnet. Providers are trusted: Valroot checks the consistency of what they return (block continuity, reorganisations, UTXO comparison), but cannot prove that a provider returned every transaction.
- **EVM addresses** on Ethereum, BNB Smart Chain, Base, Polygon, Arbitrum One, OP Mainnet, Gnosis, Celo, Ronin and HyperEVM, through Alchemy with the user's free key ([EVM](evm.md)). HyperEVM holdings come from the chain's RPC balances; while they differ from the recorded history, open cost basis, unrealized gains and measured returns of the affected holding are unavailable, and no activity is invented to close the difference. HYPE payments made by contracts may be missing unless an optional Etherscan key is added.
- **Solana addresses**: SOL, fungible SPL and Token-2022 tokens and native staking, through Helius with the user's free key ([Solana](solana.md)). Confidential transfers, interest-bearing and scaled display amounts, fee-authority claims, liquid-staking protocol accounting, NFTs and name resolution are not covered.
- **Exchange accounts**: Binance, Bybit and MEXC through read-only API keys, and their history exports (Binance ZIP/CSV, Bybit ZIP/CSV, MEXC XLSX) with preview, receipts and undo ([exchanges](exchanges.md), [exchange imports](exchange-imports.md)). History older than an exchange's API keeps is filled from imports or shown as an opening. Futures are kept as read-only records in the Futures view (Bybit by API and files, Binance and MEXC by files; [exchange futures](exchange-futures.md)) and stay out of totals and accounting; transfers between spot or funding wallets and futures are shown as flows.
- **Hyperliquid (HyperCore)** through the EVM wallet connection: spot balances, trades with fees, deposits, withdrawals and transfers, spot–perps transfers as futures flows, and perp positions, fills, funding and orders in the Futures view ([exchanges](exchanges.md#hyperliquid-hypercore)). HyperCore needs no API key. Balances are reconciled only for complete history in standard account mode. Unified and portfolio-margin collateral is shown separately.
- **CSV import** of transactions in Valroot's template, with explicit account, currency, fee and asset choices ([CSV import](csv-import.md)).
- **Duplicates**: repeating a refresh or an import keeps the same activity. Wallet records are identified by chain, address and transaction, and by log, trace, output or event within one transaction, so two equal movements in one transaction both count. Both sides of a transfer between your own watched accounts link by their shared transaction and keep the lot's cost. An overlap between sources is merged only when the evidence identifies one movement; otherwise both stay and can be reviewed.

New source families use the connector registry (`SourceConnector`).

## Prices and market data

- Portfolio and Analysis support USD, EUR, GBP and BTC using saved rates ([currencies](market-data.md#currencies)). Prices come from CoinGecko first, with Kraken and then DefiLlama as fallbacks ([price sources](market-data.md#price-sources)). Market lists, trending coins and alerts use CoinGecko's top-250 list without a key; an optional free Demo key raises CoinGecko's limits ([market data](market-data.md)).
- Order books are Kraken's, for one pair, refreshed every 10 seconds while open ([order book](order-book.md)).
- Portfolio totals flag stale prices and count unpriced holdings separately. Activity shows current worth only when a fresh rate or an equivalent denomination is available.

## Accounting

- [FIFO, LIFO, HIFO or weighted average cost](accounting-methods.md) (Settings › Portfolio) per owner, account and asset, in the portfolio currency. Average cost gives every lot in an account's pool the pool's average unit cost whenever coins leave, and an unknown cost in the pool makes the average unknown. Transfers between your own accounts, through reviewed links or links found from a shared on-chain transaction, keep each lot's cost and age; other arrivals and departures count at their market value at the time.
- Cost basis and gains stay unknown when a transaction lacks a classification or a required historical conversion rate. You can choose to count rewards with zero cost.
- Analysis reports [cost basis and gains](insights.md) using the selected method. It does not apply tax-jurisdiction rules or prepare filings.

## Notifications

Valroot checks alerts against CoinGecko's top-250 list every five minutes while the desktop app is open. On Android, it checks about every 15 minutes, subject to battery-related delays. Android lock-screen notifications hide amounts. Android keeps pending notifications for up to a day and posts them on a later check when permission and the alert channel allow it. See [notifications](notifications.md).

## Privacy and storage

- Valroot stores the portfolio on the device. When enabled, the Bitcoin provider, Alchemy, Helius, Etherscan and Hyperliquid receive the addresses you watch and your IP address. Each exchange receives its API key and your IP address. Kraken and CoinGecko receive price and market requests along with your IP address. Valroot never sends them wallet addresses. Valroot seals API keys with a device key. Password-encrypted portable backups carry provider API keys and exchange secrets; restore seals them with the receiving device’s key. Device sync excludes credentials.
- The live SQLite database is plaintext. Use full-disk encryption to protect the file and the privacy lock to cover the screen. After five wrong passwords in a row, the lock starts with a 30-second wait and doubles it after each failed attempt, up to 15 minutes. Restarting the app resets the count. Valroot encrypts backups, including saved provider credentials, with a password you choose.
- Desktop refresh and notification checks run only while the app is open.
- The desktop app logs failures it recovers from (a refresh, a file picker, opening local data) to the rotating files `valroot0.log` and `valroot1.log` in its cache folder (`~/.cache/valroot` on Linux, `~/Library/Caches/Valroot` on macOS, `%LOCALAPPDATA%\Valroot\Cache` on Windows), two files of up to 1 MB. Entries hold the event, the error type and code locations, never error messages, addresses, amounts or keys.

## Recovery

- **Back up:** Settings › Devices & Data › Back up creates an encrypted file. It contains accounts, wallets, transactions, corrections, rules, links, alerts, notification history, CSV import receipts, settings and saved provider credentials, including exchange secrets. If a credential cannot be read, you must confirm its omission. The file excludes market caches and the lock password.
- **Restore.** In Settings › Devices & Data › Restore, choose a backup file, check its displayed name, enter its password and acknowledge replacement. Clear selection removes the chosen file; a failed restore keeps it available for retry. Older backups without credentials remain restorable; their provider keys must be entered again. Valroot checks the password and validates the file's structure, row counts and foreign keys in a staging database. It then replaces the live database and runs SQLite's full integrity check when opening the restored file. Restore requires the current schema version. If the password is wrong, the schema is incompatible, the file is damaged or the staging file cannot be written or moved into place, the live database stays intact. If Valroot cannot reopen the database after replacement, it reports a successful restore and asks you to reopen the app to load the data.
- **Updates:** a new version adds the tables and columns it needs when it opens the database; an update stopped part way (the app killed, the disk full) finishes on the next start without losing data.
- **Windows 1.0.0 preview:** open the preview and create an encrypted backup before installing the new version. Open the new app, restore the backup from Settings › Devices & Data, then re-enter API keys and set up the privacy lock. The preview profile remains in your home folder under `.local/share/valroot`. Its device key is stored separately under `.config/valroot`.
- **Forgotten lock password:** the lock screen offers to erase this device's data and remove the lock after typed confirmation. Data can then come back only from a backup.
- **Wrong or partial Bitcoin history:** Accounts › Recover full history fetches the history again from the provider; an interrupted sync resumes without accepting partial data.
- **Moving to the release key on Android:** back up, uninstall the debug-signed app, install the release APK, restore.

## Known limits

- The synthetic 100,000-transaction wallet completes Bitcoin refreshes, portfolio snapshots and chart samples under a 64 MiB JVM heap. Cost-basis reports and detailed analytics can require more memory because they still replay the full history. See [large-wallet validation](validation.md#large-wallet-snapshot-and-history--2026-12-03).
- Duplicate decisions are honoured by holdings, accounting and export, but there is no screen to review duplicate suggestions; transfer links are reviewed in the transfer review.
- Screen-reader labels, roles and 48 dp touch targets are tested on desktop, and every interactive element of the main Android screens has a spoken label; a full TalkBack walk-through on a phone has not been done. Charts give a spoken summary of their range, change, low and high (percentages only while amounts are hidden).
- The Advanced-mode coin dialog keeps its unavailable Alerts and Order book tabs; the main coin page has working ones.
