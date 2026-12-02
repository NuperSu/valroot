# Architecture and inception decisions

Valroot is an AGPL-3.0 local-first, watch-only portfolio tracker. Initial validation targets are Android API 26+ and Linux x86-64 desktop. This repository is independent of the adjacent Rotki checkout.

## Boundaries

Shared core owns domain and application behavior without Compose or platform framework dependencies. It provides exact financial primitives, ownership scopes, SQLite persistence, source provenance, versioned activities, connector and synchronization contracts, historical holdings and prices, explicit FIFO accounting, user overlays and reviewed reconciliation, and portable backups. `PortfolioApplication` coordinates those engines and caches projections. Shared Compose consumes that application service for portfolio workflows; Android and desktop hosts provide storage, networking, background scheduling, file dialogs and privacy-lock integration. The hosts serialize application operations and reload projections after background writes.

Bitcoin mainnet public-address history is fetched from a user-consented Esplora endpoint. Scans validate pagination counts and consistency and retain original transaction provenance before atomically updating the ledger. Block-position enrichment is optional; it does not delay the initial balance sync. Source coverage remains partial: independent chain verification and full financial acceptance remain open. Public descriptors and xpubs use bounded gap discovery with persisted child targets. Bitcoin accounting reports identify uncertain FIFO ordering where timestamps do not establish chain order. The roadmap's full Bitcoin and product acceptance gates remain open; see [Milestone D](milestone-d.md).

## Privacy and threat model

Authoritative user data resides locally. Public explorer requests disclose watched addresses and network metadata to the configured endpoint. The application never ingests seeds or private keys, signs or broadcasts transactions, or requires a cloud account. Local malware, unlocked-device access, backups and diagnostic output can expose financial information. The live SQLite database is plaintext. A privacy lock protects the visible screen, not the underlying database; encrypted portable backups protect exported archives. Android Keystore and Linux Secret Service protect privacy-lock verifiers. Provider API keys and secrets (exchange keys, Alchemy, 1inch, CoinGecko) are device settings, never in backups, sealed with AES-256-GCM under a device key (`DeviceSecrets`): a non-exportable Android Keystore key, or on desktop a random key in `~/.config/valroot/device-secret.key` (owner-only), outside the data folder and with no password prompt. A copy of the database alone does not reveal them; a process running as the desktop user can still read the key file. A value the device cannot open counts as missing, so the app asks for it again. Diagnostic events must not include addresses, payloads, credentials or arbitrary exception text.

Files the user picks (backups, exchange exports, CSV and Ledger Live files) and provider answers are untrusted input. A file is read or refused with a message (an `IllegalArgumentException`), within import limits (`ImportLimits`), and a refused restore leaves its staging database empty. Workbooks with a document type declaration are refused. JSON is read through `parseBounded`, which refuses nesting deeper than `MAX_JSON_DEPTH`, so a hostile answer cannot overflow a thread's stack. Seeded fuzz tests (`core/src/jvmTest/.../fuzz`) check these rules; `VALROOT_FUZZ_ITERATIONS` raises their input count for longer runs.

## Decisions

Five modules separate platform entry points from shared UI and core; `uiModel` is a fixture host for previewing the shared presentation layer. The Gradle wrapper and dependency versions are pinned; JDK 25 is the development baseline. Linux and Android are initial acceptance targets; other desktop platforms need independent validation. [Validation evidence](validation.md) distinguishes automated checks from device and hosted CI verification.

## Code layout

- **`core/src/commonMain`**: domain and application logic for every platform.
  - `application/PortfolioApplication` is the composition root. It holds `snapshot()`, `reload()` and the feature services, which share one `AppContext` (database, clock, repositories, replayed-ledger cache, settings): `assets`, `linkedCoins`, `evm`, `exchanges`, `bitcoin`, `bitcoinWallets`, `sources`, `analytics`, `accounting`, `prices`, `settings`, `market`, `notifications`, `accounts`, `transactions`, `csv`, `backup`, `demo`. Each service lives in its feature package (`exchange.ExchangeService`, `evm.EvmService`, …). The replayed ledger and the holdings projection are cached per connection under a ledger revision that SQLite triggers change on every write to a table the replay reads (`LedgerRevision`), so a write from any connection, including a background worker's, has them rebuilt on the next read; `reload()` forgets them outright. Reads that combine several queries (`snapshot()`, history series, Insights, account overview, the accounting and analytics reports) run in one read transaction (`AppContext.consistentRead`), so they never mix data from before and after another connection's commit. A transaction begun inside another is a savepoint of it.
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
