# Exchange futures

Valroot keeps read-only futures records for exchange accounts. Open Futures from Portfolio to see the selected portfolio's non-archived exchange accounts, or from an exchange account's details to see that account. The API gives the latest information and file imports add older history. Either source can work on its own. Coverage gaps appear next to the figures. See the [exchange futures roadmap](exchange-futures-roadmap.md) for planned work.

Futures records stay out of holdings and cost basis. The Portfolio value chart uses Hyperliquid fills to estimate historical open-position P&L for pooled accounts. Hyperliquid perps count in current USDC holdings (see [exchanges](exchanges.md#hyperliquid-hypercore)), Bybit's Unified balance includes its collateral, and transfers between spot or funding wallets and futures are shown as futures flows.

## Sources

| Venue | API (read-only) | Files |
|---|---|---|
| Hyperliquid | Positions and account value of the first perp DEX, working and past orders with each order's latest status (Hyperliquid lists the 2,000 most recent status changes, spot orders included), perp fills with their closed result and fee (the 10,000 most recent fills), funding payments | Not yet |
| Bybit | Positions and working orders (linear by USDT and USDC, inverse), the Unified transaction log's derivative entries as the ledger, and executions, closed P&L and order history in 7-day windows back two years, read only for windows in which the log shows trades of that category. Each refresh first reads each category's recent order history, before older history can spend its requests: Bybit lists closed orders without fills for a week, and cancelled or rejected ones for a day. Each category keeps a queue of fixed windows, with its own share of requests: each refresh adds one from where the last ended (after any window still being read) to now, with the last day a window of its own, and saves it with its checkpoint in one write. New orders get a capped first pass. Saved windows then get priority over further new pages, with the ones still inside the short retention period read first. A bounded replay revisits recent pages for late-listed orders when forward reading resumes a saved cursor. A failed request pauses that category until the next refresh and preserves the queued pages. A window stays open until Bybit returns no next cursor. A repeated cursor leaves the window unfinished. Incomplete position and order pages keep the last successful snapshot. Coverage names every period since the queue began that was not read, and a window counts only what Bybit still listed when it was finished. Coverage shows the periods read for each; a period not read is still to read while Bybit lists it, and a gap after that. Paged windows and replays keep their cursors between refreshes | Derivatives transaction log, Unified log derivative rows, trade histories, closed P&L and copy-trading reports |
| Binance | Not read: Valroot accepts only keys without trading permissions, and whether `/fapi` and `/dapi` account reads work without Enable Futures is unverified. Check with a read-only key against `/fapi/v3/positionRisk` before adding them. | USDⓈ-M and COIN-M wallet rows of the transaction history |
| MEXC | Not read (the contract API has its own host and signing) | Funds log (`capital`), futures balance statements, trades, orders, positions, event, grid and copy-trading reports |

## Records

`core/…/futures/`: `FuturesRecords.kt` (types), `FuturesRepository.kt` (tables), `FuturesService.kt` (`app.futures`), `FuturesCodec.kt` (saved JSON).

- **Fills, orders, cash records and closed positions** are kept per account in `futures_records`, keyed by kind and the provider's identity: a trade or execution ID (`trade:<id>`, shared by Bybit's API and files), an order ID, or for rows without one the report, a digest of the row's cells and how many identical rows came before it. Bybit log entries without a trade ID are keyed by their type, contract, currency, second and amounts, numbered when the log lists an equal entry again, so the API's log and its export match. Amounts are exact decimals; values a source does not give stay absent, never zero. Each record keeps its evidence (the API JSON or the row's cells).
- **Evidence:** `futures_evidence` lists the sources holding each record (`api` or `file:<import batch>`) with what each said. A record shows what its API read said, else what the latest import said. Undoing an import removes its evidence and the records no other source holds; the records that remain show what their other sources said. "Re-read older history" forgets API evidence; imported records stay, as their imports saved them.
- **Snapshots:** `futures_snapshots` keeps the latest positions, working orders and equity per source. A complete empty answer clears them. A failed read keeps the last snapshot and records the failure next to it.
- **Coverage:** `futures_coverage` keeps, per stream and source, the period read and how it ends: complete, still reading, at the venue's retention, with a gap, or refused.
- All four tables are part of encrypted backups; backups made before they existed restore with them empty.

## Results

Cash records cover realized results, funding, fees, rebates, liquidation and delivery settlements, transfers and other adjustments. Results come from the venue's account or funds log, Binance futures wallet rows, and Hyperliquid fills and funding. Full trade histories and closed-position reports appear in History. Transfers and unknown operations stay out of net results.

Valroot matches overlapping copies of the same ledger by content when they lack a shared ID. This applies to a MEXC funds log and futures balance statement, or to Bybit's API transaction log and its derivatives or Unified export. A match requires the same account, venue, kind, asset and second. Amounts must match exactly unless the statement rounds them. A MEXC statement can match a funds-log amount rounded half up to eight places. The total uses the funds-log amount.

Different exchange IDs, different named contracts and different Bybit trade quantities keep records separate. If one report lists both records, each counts. A row missing an ID or contract can still match a row that supplies it.

For small groups, Valroot counts the fewest changes consistent with those rules. Results marks inferred matches provisional. Groups with IDs for every change, or one report that lists every row, have a definitive count. Other groups larger than 16 records use a limited greedy match. Rows left when the comparison budget runs out count separately. History retains every saved row.

## File imports

Futures rows of an import are read into futures records when the import is committed (receipt status "futures"). Each futures report is dated by one column; when its header states no time zone, the preview asks for one. Serial dates of a workbook that counts days from 1904 are read from that day, also when its rows are read again. Bybit's reports write signs differently: the API and the derivatives transaction log write a paid fee as positive, the Unified log export as negative, and funding appears under either sign. Each log entry is read with the signs that add up to its change, and with its report's own signs when its change is missing or both fit. The older derivatives log names types in its own form (`feeRefund`, `transferIn`, `withdraw`, `bonusClaimed`) and leaves the currency of inverse contracts blank; these read as Bybit's API types and the contract's settlement coin. Bonus transfers are transfers; bonus claimed or reclaimed after expiring and refunded fees are rebates. Types that are numeric codes stay "other", outside net results. Rows that still cannot be read stay deferred with their cells. Futures rows saved by earlier imports are read again from those cells with "Add them" in the Futures view, each import's records replacing what it saved before. When the way rows are read changes, or a backup from before such a change is restored, the rows already read are read again once, when the Futures view next opens; rows whose time zone was never recorded wait until their file is imported again.

## Futures view

`sharedUi/…/FuturesScreen.kt`, `FuturesPresentation.kt`.

The date range and tabs stay visible as you scroll. Wide layouts show positions and working orders in columns. Search History or Orders by instrument or exchange. Orders also match status and side. Search covers the whole period and returns pages of matches. You can sort oldest or newest first. Search and sorting leave the period totals intact.

- **Results** for the chosen period (30 days, 90 days, 1 year, all) per settlement asset, with the venues and period they come from.
- **Positions:** per account, what the positions are as of (current, not refreshed, or the last read failed), equity, unrealized results, and each position's side, size, entry, value, unrealized result, leverage and liquidation price. Details add margin and mark price.
- **Orders:** working orders from the latest read, then order history; an order's details list its fills.
- **History:** results, funding and fees; fills; closed positions. Details show the sources and the evidence.
- **What this covers:** each stream's period and how it ends (with the venue's own retention note when it gives one), the period missing between the API's retention and imported files, futures rows of earlier imports, and an import action. Importing or adding earlier rows from here also refreshes the page that opened the view.
- Hide amounts covers amounts, sizes and prices, and hides the evidence.
