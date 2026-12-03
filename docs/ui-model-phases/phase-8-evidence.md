# Phase 8 evidence — product acceptance and release validation

Baseline recorded 2026-11-20 against `b15f250`. The current release candidate is `0f8a89d`. [Phase 8 criteria](8-product-acceptance-and-release.md) · [Gate D audit](../gate-d-audit.md)

**Status: pending.** The checks and packaged journeys below were run at the candidate. The remaining acceptance checks are listed at the end.

## Baseline candidate and artifacts

- **Revision:** `b15f250`.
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
| EVM and HyperEVM | `EvmConnectorTest`, `HyperEvmSyncTest` (reported holdings agree across Portfolio, Accounts, Insights and the current chart sample; history-only past points; open basis, unrealized and returns unavailable while the difference lasts and back once history reconciles; Alchemy alone versus Etherscan; a refused Etherscan plan), `ReportedBalanceDisplayTest` (portfolio and chart change kept with a note on the value the reported difference adds, other holdings' changes kept), `EvmDuplicateHandlingTest` | Core smoke on a public HyperEVM address earlier this month (counts only) | Fixture pass; packaged live journey needs an Alchemy key on a test device |
| Solana | `SolanaConnectorTest`, `SolanaDecoderTest`, `SolanaStakeTest` (rewards once, withdraw-authority ownership, pending and unavailable rewards), `SolanaValuationCoverageTest` | Helius probe 2026-11-18 | Fixture pass; packaged live journey pending |
| HyperCore | `HyperliquidConnectorTest` (spot fills and fees, futures flows, fills sharing a millisecond, gaps, pooled and unknown modes), `BybitUiTest.hyperliquidConnectsByAddressWithoutAKey`, `ExchangeImportEntryTest` (Add › Connect Exchange Account › Hyperliquid), `FuturesAmountPrivacyTest` | Release APK: a public address refreshed by the scheduled worker and kept its balances after restart. Portfolio and Accounts quantities agreed. Hide amounts masked holdings and chart values in the accessibility tree. Desktop distribution: a second public address ingested 13,386 spot trades with 1,860 fee movements and showed futures transfers in Accounts. | **Gap scenario failed.** Reported spot balances and displayed holdings disagreed for the desktop fixture. See Findings. |
| Exchange APIs, exports and CSV | `BybitConnectorTest`, `BinanceConnectorTest`, `MexcConnectorTest`, `BinanceImportTest`, `BybitImportTest`, `MexcImportTest`, `EventMatcherTest`, `CsvImportTest`, `ExchangeImportWorkflowTest`, `CsvImportFlowTest`, `ExchangeImportEntryTest` | Release APK on the emulator: synthetic generic CSV, Binance spot trade CSV, Bybit funding CSV and MEXC spot trade XLSX. Desktop distribution: synthetic generic CSV import, repeat and undo. Bybit and MEXC API checks 2026-11-14. | Packaged fixture scenarios below pass; packaged API refresh, API overlap and supporting-report scenarios open |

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
- **Scheduled history refresh:** with public Bitcoin and HyperCore accounts connected, Android registered the periodic WorkManager history job. After an early trigger deferred and the worker retried during a manual sync, the real `RefreshWorker` completed successfully. The HyperCore last-sync time advanced and holdings survived restart. This run exercised the scheduler's worker and retry path. A natural 30-minute interval and Doze are unverified.
- **Exchange export:** a synthetic Binance trade CSV recognised as spot trade history, a UTC offset chosen, an account created from the export with a user ID, imported with a receipt; repeating it previews "already imported: 2". Holdings 0.0499 BTC and −450.55 USDT.
- **Bybit and MEXC exports:** a synthetic Bybit funding CSV produced a 2 USDT reward and a 12 USDT balance. A synthetic MEXC spot trade XLSX, interpreted in UTC, produced 0.0999 BTC after fees and −1,000 USDT. Each import created a file-only account and a receipt; repeating reported one already imported row. Both balances survived restart. Undoing the repeat receipts preserved the original holdings, and undoing the original receipts removed the imported movements while retaining the accounts.
- **Upgrade:** release APK of `1b2fb64` with a manual account, a 0.125 BTC buy and Hide amounts on, updated in place with the same key through `b1d0e9e` and `fb18396`: data and setting kept. The candidate was installed over the journey data in the same way.
- **Offline and retry:** with Wi-Fi and data off, refreshing the Bitcoin connection showed "The provider could not be reached. Check your connection and endpoint." and "Saved history has been retained"; after reconnecting, a retry cleared the message.

**Desktop (packaged distribution, disposable home, keyboard only).** Keys were sent with `java.awt.Robot` on a virtual display; each step was checked on screenshots.
- Setup skipped with Tab and Enter. Focus order on setup, Main (navigation, Settings, Refresh, Load market data), Portfolio (19 stops through header, portfolio, explanation, currency, Hide amounts, ranges, holdings controls and Add) and Add follows the visual order, with a visible focus indicator.
- A local account created and a buy of 0.125 BTC at $40,000 entered, reviewed and saved with the keyboard; the portfolio then showed −$5,000 USD and a $5,000 basis, and focus returned to Add.
- A second launch on the same data folder shows "Valroot is already open. Use that window, or close it first."
- A follow-up packaged run used mouse and keyboard on Xvfb in a disposable home. Generic CSV previewed and imported four rows, including two equal buys. Repeating previewed zero new rows and four already imported. The app exported five activities (eleven movement rows) through the native picker. A buy correction from 0.01 to 0.02 BTC left five activities and changed its USD leg from −500 to −1,000. A Bitcoin alert below USD 50,000 appeared in the Alerts tab. Archiving the fixture account moved it to Archived accounts with history retained. Restoring the account returned 0.555 BTC and −22,005 USD to the active list.
- **Encrypted desktop backup and restore:** the native save picker wrote an encrypted backup containing the corrected buy, the original manual transaction, the import receipt, the alert, and preferences. Undo then left one confirmed activity and four reversed activities. A restore attempt with the wrong password left that state intact. The correct password restored five confirmed activities, including the 0.02 BTC correction, one active four-row receipt, the alert, and market-data consent. The restored totals were 0.555 BTC and −22,005 USD. After reopening the packaged app, the fixture data and settings were present and SQLite's integrity check passed. A separate restore reset Hide amounts to its backed-up value.
- **Public HyperCore repeat:** the follow-up refresh retained all 14,234 existing activity IDs and added 34 current fills. Reopening the packaged app preserved the result. The account details displayed the futures transfer summary and flagged unread history. Current holdings failed the provider comparison described below.

## Accessibility

- Every clickable or checkable element on Main, Portfolio, Insights, Settings, Connections, the coin page tabs, Add and the manual form has a spoken label in the Android release build (uiautomator scan, 0 unlabelled of 5–16 per screen).
- With Hide amounts on, no amount-like text or description appears in Android accessibility output on Portfolio, Insights (scrolled through) or the coin page and its transactions; futures transfers and pooled Hyperliquid collateral are masked too (`FuturesAmountPrivacyTest`).
- Charts carry a spoken summary of their range, start, end, change, low and high; candle charts take these from their candles. With amounts hidden only times and the change remain, and no change is given across reported and recorded quantities (`InteractiveChartTest`, `ReportedBalanceDisplayTest`).
- Tab and Shift+Tab move focus out of the multi-line fields (notes, Bitcoin address or descriptor, wallet expression) without inserting tab characters (`ModelTransactionDialogTest`).
- Open: a TalkBack walk-through (focus order, dialog dismissal and focus return) on a phone. The emulator image has TalkBack, but its spoken output could not be recorded.

## Visual review

Bundle for sign-off: `~/.cache/valroot-p8/review/index.html` and ``valroot-phase8-review-b15f250.zip`` (210 production captures grouped by workflow and state: 108 from `ModelProductionCaptureTest` and 102 from `ReleaseCaptureTest`, rendered at `b15f250`). States: populated example data; empty; partly covered (example data plus a HyperEVM wallet whose reported balance differs from its history); loading (the app opening, then Portfolio and Insights while their data is read). Sizes: 360×800, 390×844, 800×360, 1440×900, 390×844 and 320×700 at 1.5× text.

Fixed during review:
- At 320 dp with 1.5× text the portfolio balance wrapped into itself and the currency stacked letter by letter; the balance now stays on one line and shrinks to fit.
- Coin figures broke inside numbers ("93250.0 / 0 USD") at that size; they now stay on one line, two per row when space is short.
- The back icon was clipped at enlarged text; it no longer scales with text.
- In landscape (800×360) the bottom bar left about 100 px of content; short wide windows now use a side rail.

## Findings

**Open financial acceptance failure.** A standard-mode HyperCore account with known unread fill history saved a non-reconcilable spot snapshot. The provider reported 349.96515465 HYPE. The account details displayed −41,041.95026814 HYPE as holdings, derived from the partial ledger. The same screen said earlier balances appear as opening amounts. The fixture had no inferred openings or reconciliation adjustments, consistent with the rule that a known history gap prevents inference. The current holding and its coverage explanation need to distinguish the provider's balance from the incomplete ledger. [Hyperliquid account and history contract](../exchanges.md#hyperliquid-hypercore)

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
- Fractional-cent trade totals are refused under the Phase 3 decision. Rounding the cash leg needs the maintainer's decision.
- An empty portfolio shows "—" as its value while Performance shows $0.00.
- "Leaves out N without a historical price" also counts priced holdings without a cost basis (such as a negative cash balance).
- A HyperEVM or local account's tools list Bitcoin-only actions (Review UTXOs, order verification).
- After creating a local account in the manual form, keyboard focus returns to the start of the dialog.
- The kind chooser's options are centred with uneven indents; the desktop "already open" window is unstyled text.
- An account refresh that finds no new history leaves "Last synced" at the previous accepted scan.

## Unified wallet import candidate — 2026-11-21

- **Revision and artifacts:** `0f8a89d`. The release-signed APK is `~/.cache/valroot-p8/valroot-release-0f8a89d.apk` (SHA-256 `b9f5b207145cbb48fb5289a2c1864cf2d6d0522940567575b6f355b63374e360`, certificate SHA-256 `626b817bbd745503cb622c7de4cf5746667938c9b45b0d829bdc1370a5dccaf4`). The desktop distribution and uber JAR were rebuilt. The JAR SHA-256 is `532135adcbb4ed1ea2297d8128ee888795f1dd574888e99fb87c794a6032eacf`.
- **Local verification:** JDK 25 lint, file sizes, all APK and desktop packages, and four iOS compiles passed. Test counts were 706 core JVM, 63 Android host, 195 shared UI, 19 desktop and 1 uiModel, with zero failures, errors or skips. The updated native harness passed 25 checks on the Android 15 emulator.
- **Packaged wallet import:** the Android release exchange chooser showed Bybit, Binance and MEXC. Connecting a public EVM address without an Alchemy key discovered and synced HyperCore on the same wallet. Its details showed EVM chain selections awaiting sync and a successful HyperCore sync with saved spot holdings. Exactly one connection remained after restart. The connection list still said “Not synced yet” while source details showed the completed HyperCore sync.
- **Visual review:** both capture tests passed on `0f8a89d`. The candidate's 210 images are grouped by workflow and state in `~/.cache/valroot-p8/review-0f8a89d/index.html` and `valroot-phase8-review-0f8a89d.zip`.
- **Phone baseline:** the Android test phone running Android 17 had the exact `b15f250` release installed in the active Android profile and launched it successfully. A portfolio chart exposed no amounts with Hide amounts active. TalkBack bound and moved accessibility focus into Valroot, and the original settings were restored. The naturally scheduled `RefreshWorker` started and returned `RETRY`. Its eventual outcome and a spoken walkthrough remain unverified. The phone disconnected before the rebuilt candidate could be installed.

## Remaining before acceptance

- Maintainer visual sign-off on the current candidate's review bundle.
- On the phone in its current Android user, install the current candidate in place, complete a spoken TalkBack walkthrough, and observe a scheduled history refresh through completion.
- Live packaged journeys for EVM/HyperEVM (Alchemy), Solana (Helius), and the exchange APIs with authorized read-only keys. Binance still needs a key.
- Resolve the packaged HyperCore holdings and coverage failure with unread history. Verify the resulting presentation across Portfolio, Accounts, Transactions and Insights and on a device. API and file overlap and supporting exports also need packaged coverage.
- Remaining desktop journeys in the phase criteria include live sources, manual sell and transfer, and privacy lock. Packaged Android evidence also needs the full manual sell and transfer journeys.
- Hosted CI on an authorized remote ref.
