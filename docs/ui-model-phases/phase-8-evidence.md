# Phase 8 evidence — product acceptance and release validation

Recorded 2026-11-20 against code candidate `b15f250` on `main` (not pushed). Acceptance criteria: [Phase 8](8-product-acceptance-and-release.md). Gate D is audited separately in [Gate D audit](../gate-d-audit.md); this record does not certify it.

**Status: pending.** The checks, emulator journeys and desktop journeys below pass at the candidate. Still open: the maintainer's visual sign-off, a TalkBack walk-through and the journeys on a phone, packaged live journeys for sources that need a personal key, and hosted CI.

## Candidate and artifacts

- **Revision:** `b15f250`. Later commits on `main` change only documentation.
- **Android:** `:androidApp:assembleRelease`, R8, signed with the release key (certificate SHA-256 `626b817bbd745503cb622c7de4cf5746667938c9b45b0d829bdc1370a5dccaf4`). APK SHA-256 `dcc99ce05ad711c579d479798ad279ff5a1c42d3c5c470051622b1f11fc1d15d`.
- **Desktop:** `:desktopApp:createDistributable` (bundled runtime, JDK 25 `jlink`) and `:desktopApp:packageUberJarForCurrentOS`. Uber JAR `Valroot-linux-x64-1.0.0.jar` SHA-256 `b909d685a61eaae24419bfc7d86f91d3e9016ee6151f314a4debe72d9e15185d`.
- **Build host:** EndeavourOS x86_64, JDK 25.0.5 (`JAVA_HOME=/usr/lib/jvm/java-25-openjdk`), Gradle wrapper.
- **Emulator:** disposable AVD, Android 15 (API 35, `google_apis` x86_64 image), user 0, Pixel 7 profile. No phone was connected.

## Checks (JDK 25, local)

`xvfb-run -a ./gradlew ktlintCheck checkFileSizes :core:jvmTest :core:testAndroidHostTest :sharedUi:jvmTest :desktopApp:test :uiModel:test :androidApp:lintDebug :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest :androidApp:assembleRelease :desktopApp:packageUberJarForCurrentOS :desktopApp:createDistributable`, then the four iOS compile tasks (`:core` and `:sharedUi` for `IosArm64` and `IosSimulatorArm64`).

All passed at `b15f250`: core JVM 703 tests, Android host 63, shared UI 194, desktop 19, uiModel 1, with no failures, errors or skips; ktlint, file sizes, Android lint, debug, test and release APKs, the uber JAR, the distribution and the iOS compiles. Earlier runs with the system default JDK 27 and a full `/tmp` failed in desktop packaging only (environment, see GOTCHAS).

- **Native harness:** `ReliabilityInstrumentation` on the emulator: 25 checks, 0 failures at `b15f250` (and earlier at `b1d0e9e` and `fb18396`). Its `apiSecretsSealedWithKeystore` check expected unsealed keys to be sealed on first read; it now expects them to read as missing, as the app has done since `1b619a5`.
- **Hosted CI:** pending. It needs an authorized remote ref for this candidate.

## Sources

Fixture results come from deterministic tests with synthetic data; live results use public addresses or synthetic files. Live checks with personal keys or exports were not repeated in the packaged apps this round.

| Source | Fixture evidence | Live or packaged evidence | Status |
| --- | --- | --- | --- |
| Bitcoin | `BitcoinWholeHistoryAcceptanceTest` (interrupted at four points and resumed, rebuilt from scratch: identical exports, holdings, lots and graph), `BitcoinChainAcceptanceTest`, `BitcoinFailoverAndReorgTest` | Release APK on the emulator: a public Taproot address from the block-800000 fixture transaction imported, refreshed twice, the app restarted: its 2 transactions once each, 0 BTC as the provider reports; offline refresh and retry | Pass; pinned independent UTXO and cost-basis reference still open (Gate D) |
| EVM and HyperEVM | `EvmConnectorTest`, `HyperEvmSyncTest` (reported holdings agree across Portfolio, Accounts, Insights and the current chart sample; history-only past points; open basis, unrealized and returns unavailable while the difference lasts and back once history reconciles; Alchemy alone versus Etherscan; a refused Etherscan plan), `ReportedBalanceDisplayTest` (portfolio change and chart change unavailable, other holdings' changes kept), `EvmDuplicateHandlingTest` | Core smoke on a public HyperEVM address earlier this month (counts only) | Fixture pass; packaged live journey needs an Alchemy key on a test device |
| Solana | `SolanaConnectorTest`, `SolanaDecoderTest`, `SolanaStakeTest` (rewards once, withdraw-authority ownership, pending and unavailable rewards), `SolanaValuationCoverageTest` | Helius probe 2026-11-18 | Fixture pass; packaged live journey pending |
| HyperCore | `HyperliquidConnectorTest` (spot fills and fees, futures flows, fills sharing a millisecond, gaps, pooled and unknown modes), `BybitUiTest.hyperliquidConnectsByAddressWithoutAKey`, `ExchangeImportEntryTest` (Add › Connect Exchange Account › Hyperliquid), `FuturesAmountPrivacyTest` | Core smoke on 4 public addresses | Fixture pass; packaged live journey pending |
| Exchange APIs, exports and CSV | `BybitConnectorTest`, `BinanceConnectorTest`, `MexcConnectorTest`, `BinanceImportTest`, `BybitImportTest`, `MexcImportTest`, `EventMatcherTest`, `CsvImportTest`, `ExchangeImportWorkflowTest`, `CsvImportFlowTest`, `ExchangeImportEntryTest` | Release APK on the emulator: synthetic CSV and a synthetic Binance trade export imported, repeated and (CSV) undone, see below; Bybit and MEXC API checks 2026-11-14; Binance has no key | Pass for files; API refresh in a package pending |

**Duplicates.** `EvmDuplicateHandlingTest` saves one transaction with two equal 5 USDC transfers three times: one activity and 10 USDC. A transfer of 1 coin between two watched addresses, both read in the same millisecond, keeps one raw revision with one observation per address, saves one activity per address, links them through the shared transaction without a review step, and the receiving lot keeps its $2,000 basis and original date; only the gas is disposed of. In the package, a CSV with two identical rows imports both, and a repeated import of the same CSV or Binance export adds nothing.

## Packaged journeys

**Android (release build of the candidate, emulator).** Each step was driven through the UI and checked against the screen's accessibility tree; screenshots are blocked by the app's secure flag.
- **First run:** the four setup steps, then the portfolio.
- **Market browsing without holdings:** "Load market data" consent, live CoinGecko lists, a market-only coin page.
- **Alert:** "Below 50,000 USD" on BTC saved, switched off and on; kept after a restart and after restore.
- **CSV import:** with no account yet, a local account is created in the import, 4 rows previewed (including two identical rows) and imported with a receipt. Repeating the file previews 0 new and 4 already imported.
- **Correction:** an imported buy edited from 0.01 to 0.02 BTC; holdings 0.43 BTC, kept after a forced stop and restart.
- **Consistency:** holdings 0.42 BTC and −16,505 USD as computed from the file; once prices were allowed, Portfolio, Insights and the account all gave $8,266.38, and unrealized $7,771.38 matched a $17,000 basis.
- **Export:** "Export matching transactions" saved through the system picker; the file held the 4 entries with the corrected amount.
- **Encrypted backup and restore:** backup saved; the import then undone (0 BTC); restore with a wrong password showed "Wrong password or damaged backup" and left 0 BTC; restore with the right password brought back 0.43 BTC, −17,005 USD, the alert and the import receipt.
- **Archive:** the account archived (Portfolio empty, saved holdings kept on the account) and restored.
- **Privacy lock:** set, the app reopened locked, a wrong password refused, the right one unlocked; the lock returned after leaving the app.
- **Scheduled refresh:** turning on Auto-sync scheduled WorkManager work with a validated-network constraint, and `AutomaticPriceWorker` reported success.
- **Exchange export:** a synthetic Binance trade CSV recognised as spot trade history, a UTC offset chosen, an account created from the export with a user ID, imported with a receipt; repeating it previews "already imported: 2". Holdings 0.0499 BTC and −450.55 USDT.
- **Upgrade:** release APK of `1b2fb64` with a manual account, a 0.125 BTC buy and Hide amounts on, updated in place with the same key through `b1d0e9e` and `fb18396`: data and setting kept. The candidate was installed over the journey data in the same way.
- **Offline and retry:** with Wi-Fi and data off, refreshing the Bitcoin connection showed "The provider could not be reached. Check your connection and endpoint." and "Saved history has been retained"; after reconnecting, a retry cleared the message.

**Desktop (packaged distribution, disposable home, keyboard only).** Keys were sent with `java.awt.Robot` on a virtual display; each step was checked on screenshots.
- Setup skipped with Tab and Enter. Focus order on setup, Main (navigation, Settings, Refresh, Load market data), Portfolio (19 stops through header, portfolio, explanation, currency, Hide amounts, ranges, holdings controls and Add) and Add follows the visual order, with a visible focus indicator.
- A local account created and a buy of 0.125 BTC at $40,000 entered, reviewed and saved with the keyboard; the portfolio then showed −$5,000 USD and a $5,000 basis, and focus returned to Add.
- A second launch on the same data folder shows "Valroot is already open. Use that window, or close it first." Desktop restore and closing are covered by `DesktopRestoreTest` and `DesktopCloseTest`; desktop backup and restore were not run in the package.

## Accessibility

- Every clickable or checkable element on Main, Portfolio, Insights, Settings, Connections, the coin page tabs, Add and the manual form has a spoken label in the Android release build (uiautomator scan, 0 unlabelled of 5–16 per screen).
- With Hide amounts on, no amount-like text or description appears in Android accessibility output on Portfolio, Insights (scrolled through) or the coin page and its transactions; futures transfers and pooled Hyperliquid collateral are masked too (`FuturesAmountPrivacyTest`).
- Charts carry a spoken summary of their range, start, end, change, low and high; candle charts take these from their candles. With amounts hidden only times and the change remain, and no change is given across reported and recorded quantities (`InteractiveChartTest`, `ReportedBalanceDisplayTest`).
- Tab and Shift+Tab leave the multi-line fields (notes, Bitcoin address or descriptor, wallet expression) instead of typing a tab (`ModelTransactionDialogTest`).
- Open: a TalkBack walk-through (focus order, dialog dismissal and focus return) on a phone. The emulator image has TalkBack, but its spoken output could not be recorded.

## Visual review

Bundle for sign-off: `~/.cache/valroot-p8/review/index.html` and ``valroot-phase8-review-b15f250.zip`` (210 production captures grouped by workflow and state: 108 from `ModelProductionCaptureTest` and 102 from `ReleaseCaptureTest`, rendered at `b15f250`). States: populated example data; empty; partly covered (example data plus a HyperEVM wallet whose reported balance differs from its history); loading (the app opening, then Portfolio and Insights while their data is read). Sizes: 360×800, 390×844, 800×360, 1440×900, 390×844 and 320×700 at 1.5× text.

Fixed during review:
- At 320 dp with 1.5× text the portfolio balance wrapped into itself and the currency stacked letter by letter; the balance now stays on one line and shrinks to fit.
- Coin figures broke inside numbers ("93250.0 / 0 USD") at that size; they now stay on one line, two per row when space is short.
- The back icon was clipped at enlarged text; it no longer scales with text.
- In landscape (800×360) the bottom bar left about 100 px of content; short wide windows now use a side rail.

## Findings

Fixed, with tests:
- **Crash:** Settings › Devices & Data › Import exchange exports closed the app (`ProductDialog` had no entry for the dialog's key) (`ExchangeImportEntryTest`).
- **Unavailable modeled action:** Add › Connect Exchange Account was always disabled; it now lists the exchange accounts (`ExchangeImportEntryTest`).
- **Keyboard trap:** Tab inside the notes field typed tabs, so the keyboard could not reach Review (`ModelTransactionDialogTest`).
- **CSV import dead end:** without an account the import said "Add an account before importing"; it now creates a local account in place (`CsvImportFlowTest`).
- **Chart changes across incompatible values:** the spoken summary and tooltip gave a change while reported and recorded HyperEVM quantities differed; they now give none, as the headline does.
- **Candle summaries:** candle charts were announced from closing prices (a $100–$150–$80–$110 candle as 0% with low and high $110); they now use the candles.
- **EVM observations:** one transaction read for two watched addresses in the same millisecond was refused as conflicting metadata; each address now keeps its own observation of the shared revision.
- **Insights loading:** charts still loading said "History unavailable" and "No position in this period"; they now say "Updating history…".
- **HyperEVM over-suppression:** a reported difference hid every holding's period change; only the affected holding's change is hidden.
- **Outdated text:** first-run setup offered only Bitcoin and manual entry and said other networks and exchanges were not available; coin pages said "Valroot records transactions for Bitcoin only"; Connect Wallet omitted Solana.
- **Unclear refusal:** a total finer than a cent was refused as "Amount has fractional atomic units"; the message now names the price × amount total (`TransactionDraftTest`).
- **Native harness:** one Android check was out of date.
- "1 unpriced assets", "1 derived addresses" wording.

Recorded, not release blockers:
- Internal identifiers and raw timestamps in user text: the manual review (`bitcoin:btc`, `TRADE_LEG`), activity details (atomic units, entry IDs), transaction cards and coin sources (ISO timestamps), exchange receipts (`binance.trades: 2`), the export file name (`valroot-bitcoin:btc-transactions.csv`, saved by Android as `…_btc…`).
- Loading market data on Main does not price held assets; Portfolio shows BTC unpriced until "Allow CoinGecko price requests" is also accepted under Price observations.
- After a file-only exchange import, the exchange's BTC was unpriced in its own Portfolio row and blanked the coin's Market Value until the next automatic price refresh; both holdings were labelled "Other" on the coin page, and the account said "Enter this account's API key again to refresh it." although it never had one. Repro: Settings › Devices & Data › Import exchange exports with a Binance trade CSV, then open Portfolio. The exchange coins were priced by the next automatic price refresh; a pull-to-refresh inside the refresh cooldown did not price them.
- Fractional-cent trade totals are refused, not rounded (Phase 3 decision); rounding the cash leg needs the maintainer's decision.
- An empty portfolio shows "—" as its value while Performance shows $0.00.
- "Leaves out N without a historical price" also counts priced holdings without a cost basis (such as a negative cash balance).
- A HyperEVM or local account's tools list Bitcoin-only actions (Review UTXOs, order verification).
- After creating a local account in the manual form, keyboard focus returns to the start of the dialog.
- The kind chooser's options are centred with uneven indents; the desktop "already open" window is unstyled text.
- An account refresh that finds no new history leaves "Last synced" at the previous accepted scan.

## Remaining before acceptance

- Maintainer visual sign-off on the review bundle.
- On a phone in its current Android user: install the release APK over the existing app, a TalkBack walk-through, and a scheduled refresh.
- Live packaged journeys for EVM/HyperEVM (Alchemy), Solana (Helius), HyperCore and the exchange APIs with existing read-only keys.
- Hosted CI on an authorized remote ref.
