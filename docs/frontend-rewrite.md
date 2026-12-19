# Frontend and refresh behavior

The production default renders the shared `ModelShell` and typed shared screen components in `sharedUi`. `ModelWorkspace` adapts saved application data to each screen's typed state and sends actions to application workflows. The `uiModel` host supplies illustrative fixture data to the same presentation components. Dark, Light and System appearances are available.

Android and desktop share the [Rise animation](../design/logo/valroot-rise.svg). The three bars rise once while local data opens. The completed mark stays centered until the lock screen, setup, or first local portfolio snapshot is ready. Background refresh and chart history can continue after the first screen appears. Opening errors appear immediately.

## Destinations and action map

| Destination | Content and actions |
| --- | --- |
| Markets | CoinGecko top coins, trending searches, top gainers/losers within the top 250, saved market prices and persisted favorites are bound, subject to market-data consent and cached coverage. Portfolio totals are shown on Portfolio. |
| Portfolio | Portfolio and quote selection, priced balance, saved historical value, period-labelled value changes and holdings are bound. In-place controls persist name/value sorting and hide-empty/hide-small preferences. Changes include deposits and withdrawals and are not investment returns. The explanation shows native recorded movements and relevant coverage issues. Add in the header opens a full-screen shared form. |
| Coin detail | Owned quantity, market value, saved quote, per-unit price history and FIFO, LIFO, HIFO or average-cost basis and gains appear when available. Missing basis remains unknown and uncertain ordering is provisional. The ownership summary shows linked holdings. Activity, execution averages and CSV cover linked assets of the selected coin within the portfolio. Current values require a fresh quote in the reporting currency or an equivalent denomination. Back returns to the previous screen. Transaction cards open source records, corrections, manual editing and confirmed reversal. CSV exports stream matching movements from one database snapshot across all pages. Alerts save thresholds and deliver platform notifications for eligible CoinGecko top-250 coins. With consent, Order book shows a snapshot of one trading pair on Kraken. See [notifications](notifications.md) and [order book](order-book.md). |
| Analysis | Shows FIFO, LIFO, HIFO or average-cost basis and gains, allocation by coin and account, activity, trade counts, fees and historical worth per coin. Period-based figures use the range selected on Portfolio. Missing prices, history or basis can leave a figure unavailable. Open detailed accounting from Gains Reporting. |
| Accounts | Each account shows its last sync and a sync button. Shared cards show saved source identity, portfolio membership and per-account acceptance. Direct connection, history refresh/retry, holdings, archive/restore, UTXO, rules and reconciliation actions are available. Owner/group/derived-address management and order verification remain contextual. |
| Settings | Section titles stay in the header. Provider access groups market data, wallet networks, and exchange credentials. Devices & Data groups backup and restore, history and files, and erasure. Notifications shows the check schedule and offers coin selection for new price alerts. |
| Transaction history and accounting tools | Portfolio, Accounts and Devices & Data open History. Search and account, type, network and status filters scope the records. Desktop rows align dates, accounts, types, amounts and statuses. Detailed accounting opens from Analysis. Both use the shared sidebar or compact navigation and provide Back to the original view. |
| Portfolio + | Opens the full-screen shared Add flow. Bitcoin public wallets/addresses, EVM and Solana addresses, exchange connections, manual entries and file imports hand off to their supported workflows. Exchange and file formats retain their connector-specific coverage limits. |

Compact layouts show two to four chosen shortcuts and More. Desktop shows the full sidebar, including Settings. Coin detail and auxiliary screens return via Back. More on compact screens opens the Settings workspace and additional destinations. Back from Settings returns to the tool that opened it. Missing Alchemy keys link from Accounts to Provider access; missing exchange keys link to the account's key editor. Workflow forms use Close. Presenter state saves portfolio, screen, activity filters, period and the selected coin identity across recreation. Coin tabs, chart range and transaction filters use saveable state.

Manual entry supports Buy, Sell, Transfer, Deposit, Withdrawal, Reward and Fee through a validated saved draft and review step. Buy/Sell create both gross asset and consideration legs; fees are separate expense disposals at zero proceeds. Same-owner tracked transfers preserve lot age and basis; external incoming basis and outgoing proceeds remain unknown. A third-asset trade fee requires an explicit evidenced conversion price. Quantities and fees must fit each asset’s atomic precision. Trade consideration rounds to the quote asset’s smallest unit and is shown for review. Labels and notes are optional. Local accounts can be created without a provider. Drafts and review state survive recreation. Manual edits preserve activity and role-based movement IDs; reversal appends a retained status revision. Imported evidence remains editable only through correction overlays. See [Phase 3 evidence](ui-model-phases/phase-3-evidence.md).

The portfolio chart keeps recorded historical values intact. A current sample with a priced reported balance difference is drawn as a separate point, with its actual current value and timestamp available in the tooltip. Its label and reconciliation note identify the balance basis change; the chart does not connect that point to recorded history or show a tooltip percentage across that boundary. Consistent balances retain the continuous price-driven curve.

Portfolio shows historical coverage next to the range change. Sparse ranges use a shorter plot and preserve gaps. Ranges with fewer than two saved values show a status message in place of the plot.

USD display uses two decimals, with nonzero sub-cent amounts bounded as `<$0.01`. Exact stored observations and calculation inputs are retained. See [Phase 2 evidence](ui-model-phases/phase-2-evidence.md) for range, freshness and financial definitions.

The coin alert editor saves Above, Below and Moves by % rules. Checks use fresh-enough CoinGecko top-250 snapshots, with cooldown and crossing state; Android and desktop delivery follow the host timing and permission limits in [notifications](notifications.md).

## Refresh contract

On Android pulling a page down, and on desktop the header refresh action, requests **prices only**, using `refreshAutomaticPrices`. Coin detail delegates to the same coordinator. Missing consent opens the existing price setup flow. The current provider scope/consent and persisted cooldowns govern requests. If another configured supported portfolio currency is outside the allowed scope, refresh opens the existing setup flow for explicit currency-scope consent. To refresh wallet history, use the source's refresh action in Accounts or Settings. Full recovery requires a separate confirmation.

The UI observes `priceRefreshStatus` to distinguish queued and running work. A queued callback is not completion. Saved projections remain visible while host-owned workers run. Results are summarized once when work reaches idle, with persisted status available from Menu → Refresh details. Repeated requests are suppressed while queued or running.

Android schedules automatic price backfills as separate WorkManager jobs. Each step checks consent, Auto-sync and the current network against the unmetered-network preference.

Automatic refresh, price permissions and the unmetered-network preference are portable application settings. Auto-sync has a separate switch and starts off. Auto-sync schedules history for enabled sources and price updates for each permitted provider. It preserves the provider permissions and cancels periodic jobs when turned off. Cadences are 30 minutes for wallet history and hourly for prices, subject to host scheduling. Android background jobs use `UNMETERED` when requested and on-demand price refresh uses `CONNECTED`. Desktop stores the network preference for portability.

## Validation

Executed checks and remaining device limitations are recorded in [validation](validation.md). This frontend work does not close the open financial, chain-verification or release gates in [Milestone D](milestone-d.md).

Account/source identity and acceptance definitions, public fixture provenance and scheduling checks are recorded in [Phase 4 evidence](ui-model-phases/phase-4-evidence.md).

Android wallet-discovery requests received during existing Bitcoin work are queued on the host serial executor. Earlier completions cannot stop later starts. A request acknowledgement does not mean discovery has completed; rejected requests expose the saved wallet's rediscovery action in Accounts.
