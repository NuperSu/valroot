# Architecture and inception decisions

Valroot is an AGPL-3.0 local-first, watch-only portfolio tracker. Initial validation targets are Android API 26+ and Linux x86-64 desktop; macOS 26 or later on Apple silicon and Windows x64 are also built. This repository is independent of the adjacent Rotki checkout.

## Boundaries

Core handles the versioned ledger, source records, ownership, connector and sync interfaces, historical holdings and prices, FIFO and average-cost accounting, user corrections, reviewed reconciliation and portable backups. It stores exact values in SQLite and runs independently of Compose and platform frameworks. `PortfolioApplication` coordinates those services and caches projections. Shared Compose calls it for portfolio workflows. The Android and desktop hosts supply storage, networking, background scheduling, file dialogs and privacy-lock integration. They serialize application operations and reload projections after background writes.

With consent, Valroot fetches Bitcoin mainnet history for public addresses from Esplora. It checks page counts and scan consistency, and saves the source transactions before updating the ledger in one transaction. The initial balance sync can finish before Valroot fetches block positions. For public descriptors and xpubs, it limits address discovery and saves the derived targets. Bitcoin reports identify cases where timestamps alone leave FIFO order uncertain. Source coverage remains partial. Independent chain verification and full financial and product acceptance remain open. See [Milestone D](milestone-d.md).

## Privacy and threat model

Valroot stores user data on the device. Public explorer requests disclose watched addresses and network metadata to the configured endpoint. Valroot never accepts seeds or private keys, signs or broadcasts transactions, or requires a cloud account. Malware, access to an unlocked device, backups and diagnostic output can expose financial information.

The live SQLite database is plaintext. The privacy lock covers the screen and Valroot encrypts portable backups. The lock verifier is kept in the Android Keystore, the Linux Secret Service, the macOS keychain or, on Windows, encrypted with the user's data protection key (DPAPI); a marker file in the data folder keeps the screen locked when that store is unavailable. Password-encrypted portable backups include known provider credentials, including exchange API keys and secrets and keys for Alchemy, Etherscan, Helius, 1inch and CoinGecko. Restore reseals them with the receiving device’s key before writing them to SQLite. Device sync snapshots exclude credentials and reject credential-bearing backups; privacy-lock and WebDAV credentials remain device-local. `DeviceSecrets` seals these credentials in device settings with AES-256-GCM. On Android the device key stays in the Keystore and cannot be exported. On desktop a random key lives outside the data folder: `~/.config/valroot/device-secret.key` on Linux, `~/Library/Application Support/Valroot/Secrets/device-secret.key` on macOS and `%LOCALAPPDATA%\Valroot\Secrets\device-secret.key` on Windows (`DesktopPaths`). The file is owner-only and needs no password. A copy of the database alone cannot reveal the credentials. A process running as the desktop user can still read the key file. If Valroot cannot open a saved credential, it asks for it again. Diagnostic events must exclude addresses, payloads, credentials and arbitrary exception text.

Files the user picks (backups, exchange exports, CSV and Ledger Live files) and provider answers are untrusted input. A file is read or refused with a message (an `IllegalArgumentException`), within import limits (`ImportLimits`), and a refused restore leaves its staging database empty. Workbooks with a document type declaration are refused. JSON is read through `parseBounded`, which refuses nesting deeper than `MAX_JSON_DEPTH`, so a hostile answer cannot overflow a thread's stack. Seeded fuzz tests (`core/src/jvmTest/.../fuzz`) check these rules; `VALROOT_FUZZ_ITERATIONS` raises their input count for longer runs.

## Decisions

Five modules separate platform entry points from shared UI and core; `uiModel` is a fixture host for previewing the shared presentation layer. The Gradle wrapper and dependency versions are pinned; JDK 25 is the development baseline. Linux and Android are the initial acceptance targets. macOS and Windows tests, including the keychain and DPAPI checks, run only on those systems (the CI `desktop` job); the manual checks for them are in [release](release.md). [Validation evidence](validation.md) distinguishes automated checks from device and hosted CI verification.

## Code layout

- **`core/src/commonMain`**: domain and application logic for every platform.
  - `application/PortfolioApplication` is the composition root. It holds `snapshot()`, `reload()` and the feature services, which share one `AppContext` for the database, clock, repositories and settings. SQLite triggers change `LedgerRevision` after a writer changes ledger inputs. Detailed reports can reuse a full replay for that revision. Snapshots count and page activities in SQLite. Search and filters that need corrections or duplicate decisions read in batches and sort matching IDs in a temporary table. Duplicate decisions resolve across the full ledger before scope and pagination apply. Holdings replay bounded batches and store their revision and time coverage with their balances. Historical charts aggregate exact movements into the requested time intervals. `AppContext.consistentRead` checks the holdings stamp in the same SQLite transaction as the screen read, so a background refresh cannot mix the activity list from one state with balances from another. A transaction begun inside another is a savepoint of it.
  - Sources implement `SourceConnector` and run through a `SourceRegistry` (`app.sources.refresh`). They write only through their service, never into holdings or accounting.
  - `exchange/` is the layer shared by exchanges: `ExchangeProvider` and the `ExchangeProviders` registry, `ExchangeConnector` (refresh loop, windowed stream reader, request budget), `ExchangeHistory` (decoding saved rows plus an `ExchangeSnapshot`), `TradeSymbols`, `ExchangeLedgerBuilder` and `HmacQuery`. `exchange/bybit`, `exchange/binance` and `exchange/mexc` hold each exchange's client, parsers, connector with its provider, and decoder.
  - Common code compiles for iOS too (`iosArm64`, `iosSimulatorArm64`; klibs build on Linux, CI checks them), so it may use only the common standard library and multiplatform libraries: no `java.*`, `toSortedMap`, `String.format` or `@Synchronized` (use `sortedByKeys`, string templates and atomicfu locks). The SQLite connection (`BundledSqliteDatabase`) and cryptography (`crypto.Crypto` over cryptography-kotlin: the backup envelope, `LockPassword`, exchange signing, hashing) are common.
- **`core/src/jvmSharedMain`**: code for both JVM hosts (desktop and Android). It holds the `HttpURLConnection` transports next to their features, the export readers (XLSX, ZIP), `JvmExchanges` (each provider bound to its transport) and `HostRefresh` (consent gates, connectors, progress text and the summary both hosts show).
- **`core/src/jvmMain`, `androidMain`, `iosMain`**: platform-only code: the device key for `DeviceSecrets` (a key file, the Android Keystore, the iOS Keychain).
- **`sharedUi`**: the Compose UI. `PlatformActions` is everything the UI asks of a host. `ui/host` holds host workflows every host shares: `PrivacyLock` (lock state, delay, password, erase) and `BackupWorkflow` (save, and restore through a staging file), driven by small host interfaces (`LockVerifierStore`, `RestoreHost`, `HostThreads`).
- **`desktopApp`, `androidApp`**: entry points, storage locations, scheduling, file pickers, fingerprint unlock and notifications, plus the adapters for the shared host workflows. Neither holds source logic. There is no iOS host yet.
- **`uiModel`**: deterministic Compose fixture host (`./gradlew :uiModel:run`) for the shared presentation layer. It renders illustrative crypto-only data and preview actions, and makes no database or provider requests.

No Kotlin file may exceed 800 lines (`checkFileSizes`, run by `ktlintCheck`). Keep files under 500 lines where practical.

Loading cost on a phone is dominated by the number of SQLite statements and by exact arithmetic, so:
- Reads that cover the whole ledger or many assets use one statement per table or per few hundred assets, not one per row: `ActivityRepository.current`, `TreatmentRepository.loadAll`, `MarketRepository.metadataHistories` and `basesWithPrices`, and `lookupSeries` for many instants of one asset. Bulk reads must give the per-row reads' results; tests compare them.
- Assets without any saved price in the quote currency (most airdropped tokens) skip price lookups, and hidden assets are not priced for charts.
- `ExactInteger` multiplication and `Rational` reduction use `java.math.BigInteger` on JVM hosts and decimal strings on iOS (`model.IntegerArithmetic`), with identical results.
- The shared UI reuses a snapshot, chart range or accounting report loaded for the same data revision and scope for up to five minutes. Chart ranges load when selected, leaving the database dispatcher available for interactive work between selections.
- `ActivityRepository.current` reads the revisions once and each child table (movements, sources, fees) in one pass, keeping only the latest revisions' rows; a lookup per activity costs far more on a phone than reading the few older revisions.
- A host refresh runs its sources (Bitcoin, EVM, Solana, each exchange) at the same time, each on its own database connection (`HostRefresh` with `openDatabase`), so one provider's rate-limit waits do not delay the others; SQLite still takes writes one at a time.

### Adding an exchange

1. Add an `ExchangeKind` entry with its identity rule.
2. Add a package `core/…/exchange/<name>/` containing:
   - the client (requests, signing and parsers, raising an `ExchangeApiException` subclass);
   - an `ExchangeConnector` subclass whose `sync` reads streams through `readStream` and ends with `app.exchanges.applyHistory`;
   - an `ExchangeHistory` decoder;
   - an `ExchangeProvider` object, listed in `ExchangeProviders.all`.
3. Add the transport in `core/src/jvmSharedMain/…/exchange/<name>/`, implementing `ExchangeTransport`, and bind it in `JvmExchanges`.
   An exchange read by public address (Hyperliquid) sets `ExchangeKind.credentials` to `ADDRESS` and implements `checkAddress` instead of `checkKey`; its accounts need no stored key.
4. Add the connect screen's help text. `exchangeKeyHelp` matches every kind, so the compiler asks for it.
5. Add tests: client parsing against documented samples, the connector against a fake API, and the transport.

### Adding a chain family

1. Add an identity, a client and a decoder in a core package, with a `SourceConnector` that declares an `IntegrationManifest`.
2. Add a service in its feature package, exposed as a property of `PortfolioApplication`, for its settings and history writes.
3. Add the transport in `jvmSharedMain`, and add its connector and consent gate to `HostRefresh`.
4. Add a connect flow in `sharedUi`, offered from `SupportedSourceDialog`.

[Solana](solana.md) stores finalized Helius responses as raw observations, then replays wallet ownership and activity in block order. Per-stream progress, stake reward evidence, and compact replay checkpoints are durable. Balance comparisons use the context slot of each account batch.
