# Exchange futures roadmap

Build read-only futures tracking for Binance, Bybit, MEXC and Hyperliquid on Android and Linux desktop. Cover linear and inverse perpetuals, and dated futures where the venue offers them. The finished feature shows current positions, open and historical orders, fills, closed positions, realized and unrealized P&L, funding, fees, transfers and liquidations, wherever the source provides them.

This roadmap is medium-term. It is developed in milestones alongside Phase 8 acceptance; see [roadmap status](roadmap-status.md). What exists today is described in [exchange futures](exchange-futures.md).

## Progress

- **Section 1:** futures records, evidence per source, undo and backups; Binance, Bybit and MEXC futures reports, and re-reading earlier imports' futures rows. Real Bybit derivatives, Unified, trade history, closed P&L and copy-trading exports, MEXC futures workbooks and a Binance transaction history were read with their API overlap; the results equal the sum of each ledger's own change column. Open: Hyperliquid account-history JSON and the Valroot CSV template, the MEXC event, grid and copy-trading reports (the samples had no rows), the meaning of the numeric types in Bybit's copy-trading log, and review of ambiguous overlaps.
- **Section 2:** Hyperliquid (first perp DEX) and Bybit, both read from live accounts: positions, orders, funding and fills on Hyperliquid, and the Bybit transaction log, executions, closed P&L and order history, whose results equal the venues' own figures. Open: Binance (whether a read-only key reads `/fapi` and `/dapi` is unverified), MEXC, other perp DEXes, and per-stream request budgets.
- **Section 3:** results from ledger records, counted once across sources, per settlement asset. Open: conversion with saved quotes, collateral modelling and reconciliation, and Futures Insights.
- **Section 4:** the Futures view from Portfolio and each exchange account, with Positions, Orders and History, coverage notes and Hide amounts. It is a full-size dialog rather than a page. Open: sortable desktop tables, filters by account and instrument, and the staged release checks.

## Division of sources

The API gives the latest information; file imports give the rest of the history. Each source also works on its own: an account with only an API key, or only imported files, gets the full futures view from what that source provides, marked incomplete where the other source would add more.

**Incomplete data is always shown, never hidden.** Every position, order, fill, P&L figure and total that Valroot has is displayed, with a note on what it does not cover (a period, a stream, a price or an account). Incompleteness is never a reason to blank a figure or leave a section out.

- **API:** current positions, equity and working orders, plus recent history as far back as each venue's API keeps it (for example, Binance COIN-M fills go back 6 months). API history streams stop at the venue's retention limit rather than trying to rebuild older history.
- **File imports:** history older than the API reaches, and streams the API cannot read under Valroot's read-only permissions.
- **Coverage:** an account's futures history is the API range joined with the imported ranges. A gap between them is reported with an import action that names the missing period.
- **Overlap:** where the two meet, records match by stable IDs (see section 1), so importing a file that also covers the API period adds nothing twice.

Out of scope: options, order placement, tax reporting and reconstructed historical margin curves.

## 1. Futures records and file import

- **Records:** a shared futures service with separate records for instruments, position and equity snapshots, orders, fills and cash events.
  - Records are keyed by venue, account, product and provider identity.
  - Hedge-mode long and short legs stay separate.
  - Each record keeps exact quantities, contract multipliers, settlement assets, timestamps and raw evidence.
- **File import:** the existing import preview, receipts and undo workflow is extended to:
  - Binance USDⓈ-M and COIN-M exports ([order history](https://www.binance.com/en/support/faq/how-to-download-my-order-history-for-usd%E2%93%A2-m-and-coin-m-futures-orders-e21b95dc590e4c13b8f8bdcc9bbc4f82), [transaction history](https://www.binance.com/en/support/faq/how-to-generate-transaction-history-990afa0a0a9341f78e7a9298a9575163));
  - Bybit linear and inverse exports ([account data export](https://www.bybit.com/en/help-center/article/How-to-Self-Export-Account-Data));
  - MEXC futures workbooks ([account data export](https://www.mexc.com/support/article/how-to-use-mexc-s-account-data-export-function-410103096834075648));
  - for Hyperliquid, saved account-history API JSON and a versioned Valroot CSV template.
- **Validation:** each supported header is validated against real or sanitized samples.
- **Account assignment:** when a file cannot identify the exchange account or wallet address, the user confirms it.
- **Deferred rows:** rows deferred by earlier imports are processed again from their saved source cells when the report and timestamp can be recovered. The preview asks for a time zone or account assignment when needed.
- **Matching:**
  - API and file records match by stable IDs where available.
  - Repeated equal fills are preserved.
  - Ambiguous overlaps go to review.
  - Undo removes only the evidence that import contributed.
- **Historical evidence:** a file's orders and positions are historical. Without an API read, the latest imported snapshot is shown as of its timestamp, marked as not current. With a successful current API read, the API's positions and working orders are shown as current.

## 2. Read-only API sync for all four venues

| Venue | Implementation |
|---|---|
| Binance | Read USDⓈ-M and COIN-M account and position snapshots, open orders, order history, fills and income. Discover historical symbols from available account evidence, income, imports and user-added symbols, and report any resulting coverage gaps. If an endpoint requires a permission that Valroot's read-only policy excludes, that stream stays file-backed. [USDⓈ-M API](https://developers.binance.com/docs/derivatives/usds-margined-futures/general-info), [COIN-M API](https://developers.binance.com/docs/derivatives/coin-margined-futures/general-info) |
| Bybit | Read linear and inverse positions, open orders, order history, executions, closed P&L and account transaction logs. Use settlement-coin scopes where required. Reuse Unified account evidence for collateral and settlement. [Positions](https://bybit-exchange.github.io/docs/v5/position), [closed P&L](https://bybit-exchange.github.io/docs/v5/position/close-pnl), [transaction log](https://bybit-exchange.github.io/docs/v5/account/transaction-log) |
| MEXC | Use its futures-specific request signing, and allow only the documented reads of account assets, positions, orders, fills, funding and transfers. Report permission failures on the affected futures stream, and keep the file import path. [Futures API guide and signing](https://www.mexc.com/api-docs/futures/integration-guide), [account and trading endpoints](https://www.mexc.com/api-docs/futures/account-and-trading-endpoints) |
| Hyperliquid | Extend the public-address integration to keep perp fills, positions, open orders, historical orders, funding and relevant ledger updates. Scope positions and equity by perp DEX where the API can enumerate them. Authenticated account reads apply only to the centralized venues. [Info endpoint](https://hyperliquid.gitbook.io/hyperliquid-docs/for-developers/api/info-endpoint), [perpetuals](https://hyperliquid.gitbook.io/hyperliquid-docs/for-developers/api/info-endpoint/perpetuals) |

- **Per-stream state:** each history stream has its own durable cursor, request budget, coverage range and gap state.
- **Failures:** a failed order or history request leaves the last successful positions visible with their timestamp.
- **Empty snapshots:** a complete empty snapshot clears old open positions or orders.
- **Transport and credentials:** the transport stays restricted to reads. The existing credential storage and consent model is unchanged.

## 3. Equity and P&L

- **Futures results:**
  - Results come from provider-recorded realized settlement, funding, fees and rebates, and liquidation or delivery settlements.
  - A cash effect counts once when several records describe it.
  - Transfers stay out of P&L.
  - Gross, funding, fees and net are shown separately where the source establishes those components.
  - Without a breakdown, the venue-reported closed P&L is used with its documented definition.
- **Holdings and current values:**
  - Position size and notional stay out of holdings.
  - Current values use the provider's equity and unrealized P&L snapshots.
  - Amounts are grouped by settlement asset and converted with saved quotes.
  - When values or prices are missing, an aggregate shows the total of what is known and names what it leaves out.
- **Collateral:**
  - Separate and shared collateral are modelled explicitly.
  - A combined spot-plus-futures total counts each balance once. Where shared collateral cannot yet be separated, the spot and futures figures are still shown side by side, with a note that they overlap.
  - Hyperliquid's existing perp contribution and Bybit's Unified wallet treatment are reconciled before combined figures are shown.
- **Returns and Insights:**
  - The existing money-weighted return keeps its current evidence.
  - Futures Insights gets a separate, date-filtered P&L view, with coverage for the selected period.

## 4. UI integration and validation

- **Entry points:** a Futures entry from Portfolio and from each exchange account opens the same view. Portfolio uses its selected scope; Accounts prefilters to that exchange account. The view reuses the existing design and navigation.
- **Tabs:**
  - **Positions:** equity, unrealized P&L, and open positions with side, size, entry and mark price, and exposure.
  - **Orders:** working orders separated from order history, opening linked fills.
  - **History:** fills, closed positions, realized P&L, funding, fees, transfers and liquidations, with account, instrument and date filters.
- **Detail views:** margin, leverage, liquidation price and source evidence, when available.
- **Layout:** Android uses compact rows with drill-down; desktop uses sortable tables.
- **Hide amounts:** applies to summaries, rows, details, charts and accessibility labels.
- **States:** stale snapshots, API failures, empty accounts and history gaps are shown as distinct states. A failure or gap appears next to the data that is still available, never in its place. An import action appears where files can extend coverage.
- **Staged release:**
  1. Validate file imports and reconciliation with fixtures.
  2. Verify API snapshots and restarts for each venue.
  3. Compare packaged Android and desktop views against venue balances and statements.
- **Acceptance cases:**
  - linear and inverse contracts, and hedge sides;
  - partial fills and position flips;
  - funding and rebates, expiry and liquidation;
  - pooled collateral;
  - pagination and gaps;
  - API/file overlap and undo;
  - backup restore.

  Existing backups must stay restorable, and in-place upgrades on both devices must preserve saved state.
