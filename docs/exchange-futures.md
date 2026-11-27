# Exchange futures

Valroot keeps read-only futures records for exchange accounts and shows them in the Futures view, which opens from the Portfolio page (the selected portfolio's exchange accounts, archived ones left out) and from each exchange account's details (that account only). The API gives the latest information and file imports give older history. Each source works on its own, and whatever a source does not cover is named next to the figures, never instead of them. The remaining work is in the [exchange futures roadmap](exchange-futures-roadmap.md).

Futures records stay out of holdings, portfolio totals, cost basis and Insights. Holdings change only as before: Hyperliquid perps count in USDC (see [exchanges](exchanges.md#hyperliquid-hypercore)), Bybit's Unified balance includes its collateral, and transfers between spot or funding wallets and futures are shown as futures flows.

## Sources

| Venue | API (read-only) | Files |
|---|---|---|
| Hyperliquid | Positions and account value of the first perp DEX, working and past orders (the 2,000 most recent), perp fills with their closed result and fee (the 10,000 most recent fills), funding payments | Not yet |
| Bybit | Positions and working orders (linear by USDT and USDC, inverse), the Unified transaction log's derivative entries as the ledger, and executions, closed P&L and order history in 7-day windows back two years, read only for windows in which the log shows trades of that category. Each refresh first reads each category's recent order history, before older history can spend its requests: Bybit lists closed orders without fills for a week, and cancelled or rejected ones for a day. Each category keeps a queue of fixed windows, with its own share of requests: each refresh adds one from where the last ended (after any window still being read) to now, with the last day a window of its own, and saves it with its checkpoint in one write. New orders get a capped first pass. Saved windows then get priority over further new pages, with the ones still inside the short retention period read first. A bounded replay revisits recent pages for late-listed orders when forward reading resumes a saved cursor. A failed request pauses that category until the next refresh and preserves the queued pages. A window keeps its bounds and next page until it is read, and is dropped once Bybit lists nothing of it; coverage names every period since the queue began that was not read, and a window counts only what Bybit still listed when it was finished. Coverage shows the periods read for each; a period not read is still to read while Bybit lists it, and a gap after that. Paged windows and replays keep their cursors between refreshes | Derivatives transaction log, Unified log derivative rows, trade histories, closed P&L and copy-trading reports |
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

Cash records are realized results, funding, fees, rebates, liquidation and delivery settlements, transfers and other changes. Only ledger records count in results: a venue's account log or funds log, Binance's futures wallet rows, and Hyperliquid fills and funding. Trade histories and closed-position reports are shown in full but not summed. Records with different exchange IDs are different changes. Only reports that describe one ledger without shared identities are matched by content: a MEXC funds log and its futures balance statement, and Bybit's transaction log read by API and exported (the derivatives log, with trade IDs, or the Unified log, without). Within one such ledger, small groups of equal records (same account, venue, kind, asset, amount at any precision, and second) are counted as the fewest changes the evidence allows. Records stay separate when both have different exchange IDs, when a report lists both, when they name different contracts, or when their Bybit trade quantities differ. So a record without an ID can be a copy of one another report gives an ID, equal changes within one report all count, a report that names no contract (a balance statement) can match changes another report lists per contract, and rows that some report lists apart stay apart across overlapping reports. The Results card marks inferred matches as provisional. Groups with all exchange IDs or one report that lists every row have a definitive count. Other groups of more than 16 records count each saved record provisionally until the overlap can be resolved. Transfers and unknown operations are shown but stay out of net results. A kind with no records shows as "none recorded", not as zero.

## File imports

Futures rows of an import are read into futures records when the import is committed (receipt status "futures"). Each futures report is dated by one column; when its header states no time zone, the preview asks for one. Serial dates of a workbook that counts days from 1904 are read from that day, also when its rows are read again. Rows that still cannot be read stay deferred with their cells. Futures rows saved by earlier imports are read again from those cells with "Add them" in the Futures view; rows whose time zone was never recorded wait until their file is imported again.

## Futures view

`sharedUi/…/FuturesScreen.kt`, `FuturesPresentation.kt`.

- **Results** for the chosen period (30 days, 90 days, 1 year, all) per settlement asset, with the venues and period they come from.
- **Positions:** per account, what the positions are as of (current, not refreshed, or the last read failed), equity, unrealized results, and each position's side, size, entry, value, unrealized result, leverage and liquidation price. Details add margin and mark price.
- **Orders:** working orders from the latest read, then order history; an order's details list its fills.
- **History:** results, funding and fees; fills; closed positions. Details show the sources and the evidence.
- **What this covers:** each stream's period and how it ends (with the venue's own retention note when it gives one), the period missing between the API's retention and imported files, futures rows of earlier imports, and an import action. Importing or adding earlier rows from here also refreshes the page that opened the view.
- Hide amounts covers amounts, sizes and prices, and hides the evidence.
