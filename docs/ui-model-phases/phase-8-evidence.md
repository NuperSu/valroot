# Phase 8 evidence — product acceptance and release validation

Recorded 2026-11-20 against code candidate `fb18396` on `main` (not pushed). Acceptance criteria: [Phase 8](8-product-acceptance-and-release.md). Gate D is audited separately in [Gate D audit](../gate-d-audit.md); this record does not certify it.

**Status: pending.** Automated, emulator and desktop checks below pass. Still open: the maintainer's visual sign-off, a TalkBack walk-through and journeys on a phone, live journeys in the packaged apps for sources that need a personal key, and hosted CI.

## Candidate and artifacts

- **Revision:** `fb18396`. The full check run below was at `bbd5e7e`; `fb18396` adds `FuturesAmountPrivacyTest` and makes the two composables it renders internal, and was checked with that test, the exchange UI tests, ktlint and a rebuild of every artifact. Later commits on `main` change only documentation.
- **Android:** `:androidApp:assembleRelease`, R8, signed with the release key (certificate SHA-256 `626b817bbd745503cb622c7de4cf5746667938c9b45b0d829bdc1370a5dccaf4`). APK SHA-256 `bd2ab6eb75ac23bfeac5501ccc3f539fc10709566f220852f7ba5e91ea72f8e7`.
- **Desktop:** `:desktopApp:createDistributable` (bundled runtime, JDK 25 `jlink`) and `:desktopApp:packageUberJarForCurrentOS`. Uber JAR `Valroot-linux-x64-1.0.0.jar` SHA-256 `f44e8bfe5e53ccfc730bd4e41b5e8d4688ad57d897283371556533ac8a351c8a`.
- **Build host:** EndeavourOS x86_64, JDK 25.0.5 (`JAVA_HOME=/usr/lib/jvm/java-25-openjdk`), Gradle wrapper.
- **Emulator:** disposable AVD, Android 15 (API 35, `google_apis` x86_64 image), user 0, Pixel 7 profile. No phone was connected.

## Checks (JDK 25, local)

`xvfb-run -a ./gradlew ktlintCheck checkFileSizes :core:jvmTest :core:testAndroidHostTest :sharedUi:jvmTest :desktopApp:test :uiModel:test :androidApp:lintDebug :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest :androidApp:assembleRelease :desktopApp:packageUberJarForCurrentOS :desktopApp:createDistributable`, then the four iOS compile tasks (`:core` and `:sharedUi` for `IosArm64` and `IosSimulatorArm64`).

All passed: core JVM 703 tests, Android host 63, shared UI 186, desktop 19, uiModel 1, with no failures, errors or skips; ktlint, file sizes, Android lint, debug, test and release APKs, the uber JAR, the distribution and the iOS compiles. Earlier runs with the system default JDK 27 and a full `/tmp` failed in desktop packaging only (environment, see GOTCHAS).

- **Native harness:** `ReliabilityInstrumentation` on the emulator: 25 checks, 0 failures, at `b1d0e9e` (after the fix below) and again at `fb18396`. Its `apiSecretsSealedWithKeystore` check still expected unsealed keys to be sealed on first read; it now expects them to read as missing, as the app has done since `1b619a5`.
- **Hosted CI:** pending. It needs an authorized remote ref for this candidate.

## Sources

Fixture results come from deterministic tests with synthetic data; live results use public addresses. Live checks with personal keys or exports are listed separately and were not repeated in the packaged apps this round.

| Source | Fixture evidence | Live evidence | Status |
| --- | --- | --- | --- |
| Bitcoin | `BitcoinWholeHistoryAcceptanceTest` (interrupted at four points and resumed, rebuilt from scratch: identical exports, holdings, lots and graph), `BitcoinChainAcceptanceTest`, `BitcoinFailoverAndReorgTest` | Release APK on the emulator: a public Taproot address from the block-800000 fixture transaction imported, refreshed, refreshed again and the app restarted: its 2 transactions once each, 0 BTC as the provider reports | Pass; pinned independent UTXO and cost-basis reference still open (Gate D) |
| EVM and HyperEVM | `EvmConnectorTest`, `HyperEvmSyncTest` (reported holdings agree across Portfolio, Accounts, Insights and the current chart sample; history-only past points; open basis, unrealized and returns unavailable while the difference lasts and back once history reconciles; Alchemy alone versus Etherscan; a refused Etherscan plan), `ReportedBalanceDisplayTest`, `EvmDuplicateHandlingTest` | Core smoke on a public HyperEVM address earlier this month (counts only); not repeated in a package | Fixture pass; packaged live journey needs an Alchemy key on a test device |
| Solana | `SolanaConnectorTest`, `SolanaDecoderTest`, `SolanaStakeTest` (rewards once, withdraw-authority ownership, pending and unavailable rewards), `SolanaValuationCoverageTest` | Helius probe 2026-11-18 | Fixture pass; packaged live journey pending |
| HyperCore | `HyperliquidConnectorTest` (spot fills and fees, futures flows, fills sharing a millisecond, gaps, pooled and unknown modes), `BybitUiTest.hyperliquidConnectsByAddressWithoutAKey`, `FuturesAmountPrivacyTest` | Core smoke on 4 public addresses | Fixture pass; packaged live journey pending |
| Exchange APIs, exports and CSV | `BybitConnectorTest`, `BinanceConnectorTest`, `MexcConnectorTest`, `BinanceImportTest`, `BybitImportTest`, `MexcImportTest`, `EventMatcherTest`, `CsvImportTest`, `ExchangeImportWorkflowTest`, `CsvImportFlowTest` | Bybit and MEXC API checks 2026-11-14; Binance has no key | Fixture pass; Binance live pending |

**Duplicates.** `EvmDuplicateHandlingTest` saves one transaction with two equal 5 USDC transfers three times: one activity and 10 USDC. A transfer of 1 coin between two watched addresses saves one activity per address, links them through the shared transaction without a review step, and the receiving lot keeps its $2,000 basis and original date; only the gas is disposed of. Exchange records with equal amounts but different operations or transaction IDs stay distinct (`MexcImportTest`, `EventMatcherTest`).

## Platform and recovery

- **Upgrade:** release APK of `1b2fb64` installed on the emulator, a manual account and a 0.125 BTC buy recorded, Hide amounts on, then the `b1d0e9e` release installed over it with `install -r` and the same key: account, transaction, balances and the setting were kept. The `fb18396` release was then installed over that build in the same way and kept the same data.
- **Refresh and restart:** a manual Bitcoin refresh on the emulator; the app was stopped during a second refresh and reopened without duplicates. Scheduled refresh, queued wallet discovery, database replacement, lock, wrong-password restore staging and SQLite busy handling are covered by the native harness.
- **Offline and retry:** with Wi-Fi and data off, refreshing the Bitcoin connection showed "The provider could not be reached. Check your connection and endpoint." and "Saved history has been retained"; after reconnecting, a retry completed and cleared the message. An account refresh that finds nothing new keeps its earlier "Last synced" time.
- **Desktop:** the packaged distribution started with a disposable home folder; a second launch on the same data folder showed "Valroot is already open. Use that window, or close it first." Desktop restore and closing are covered by `DesktopRestoreTest` and `DesktopCloseTest`.

## Accessibility

- Every clickable or checkable element on Main, Portfolio, Insights, Settings, Connections, the coin page tabs, Add and the manual form has a spoken label in the release build on Android (uiautomator scan, 0 unlabelled of 5–16 per screen).
- With Hide amounts on, no amount-like text or description appears in Android accessibility output on Portfolio, Insights (scrolled through) or the coin page and its transactions.
- Charts now carry a spoken summary of range, start, end, change, low and high; with amounts hidden only times and the percentage change remain (`InteractiveChartTest`).
- Hide amounts also masks futures transfers and pooled Hyperliquid collateral (`FuturesAmountPrivacyTest`).
- Desktop keyboard focus, labels and 48 dp targets are covered by `AccessibilityTest` and `ModelWorkspaceRestorationTest`.
- Open: a TalkBack walk-through (focus order, dialog dismissal and focus return) on a phone. The emulator image has TalkBack, but its spoken output could not be recorded.

## Visual review

Bundle for sign-off: `~/.cache/valroot-p8/review/index.html` and `valroot-phase8-review-fb18396.zip` (202 production captures grouped by workflow: 108 from `ModelProductionCaptureTest`, 94 from `ReleaseCaptureTest`, rendered at `bbd5e7e`, whose UI code matches `fb18396`). States: populated example data; empty; partly covered (example data plus a HyperEVM wallet whose reported balance differs from its history). Sizes: 360×800, 390×844, 800×360, 1440×900, 390×844 and 320×700 at 1.5× text. Loading states are transient and are not captured.

Fixed during review:
- At 320 dp with 1.5× text the portfolio balance wrapped into itself and the currency stacked letter by letter; the balance now stays on one line and shrinks to fit.
- Coin figures broke inside numbers ("93250.0 / 0 USD") at that size; they now stay on one line, two per row when space is short.
- The back icon was clipped at enlarged text; it no longer scales with text.
- In landscape (800×360) the bottom bar left about 100 px of content; short wide windows now use a side rail.

## Findings

Fixed (with tests where behavior changed):
- Native harness check out of date (above).
- A reported HyperEVM difference hid every holding's period change; only the affected holding's change is now hidden, and the portfolio's period change is hidden with its percentage (`ReportedBalanceDisplayTest`).
- "Valroot records transactions for Bitcoin only" shown on market-only coins, though EVM, Solana and exchanges are recorded; removed.
- A manual buy whose price × amount is finer than a cent was refused as "Amount has fractional atomic units"; the refusal now names the price × amount total (`TransactionDraftTest`).
- "1 unpriced assets", "1 derived addresses" wording.

Recorded, not release blockers:
- The manual-entry review lists internal identifiers (`bitcoin:btc`, `TRADE_LEG`). Repro: Add › Add Manual Transaction › fill a buy › Review transaction.
- Fractional-cent trade totals are refused, not rounded (Phase 3 decision); rounding the cash leg needs the maintainer's decision.
- An empty portfolio shows "—" as its value while Performance shows $0.00.
- "Leaves out N without a historical price" also counts priced holdings without a cost basis (such as a negative cash balance), so its wording can mislead.
- A HyperEVM account's tools list Bitcoin-only actions (Review UTXOs).
- The desktop "already open" window is unstyled text.
- An account refresh that finds no new history leaves "Last synced" at the previous accepted scan.
- Saving one EVM transaction for two watched addresses in the same millisecond is refused as conflicting metadata and saved by the next refresh; it needs two refreshes finishing in one millisecond.

## Remaining before acceptance

- Maintainer visual sign-off on the review bundle.
- On a phone in its current Android user: install the release APK over the existing app, a TalkBack walk-through, and a scheduled refresh.
- Live packaged journeys for EVM/HyperEVM (Alchemy), Solana (Helius), HyperCore and the exchanges with existing read-only keys.
- Hosted CI on an authorized remote ref.
