# Exchange accounts (Bybit, Binance, MEXC, Hyperliquid)

Code: `core/…/exchange/bybit/` (`Bybit.kt` client and parsers, `BybitConnector.kt` with `BybitProvider`, `BybitDecoder.kt`); shared in `core/…/exchange/`: `ExchangeProvider.kt` (providers, `ExchangeHistory`, `ExchangeSnapshot`), `ExchangeConnector.kt` (refresh loop, windowed stream reader, `RequestBudget`, `TradeSymbols`), `ExchangeCoins.kt`, `ExchangeSyncRepository.kt`, `Hmac.kt` (`HmacQuery`); and `ExchangeService` (`app.exchanges`): `targets`, `setKey`, `saveRows`, `applyHistory`, `assets`, `chooseCoin`. Transfer matching across assets: `core/…/reconcile/TransferResolution.kt` (`AmountScale`) and the transfer branch of `core/…/accounting/Fifo.kt`. Transport: `core/src/jvmSharedMain/kotlin/io/valroot/core/exchange/bybit/BybitTransport.kt`, bound in `JvmExchanges`. UI: `sharedUi/…/ExchangeAccountFlows.kt`. Tests: `BybitTest`, `BybitConnectorTest`, `ExchangeCoinsTest`, `FifoTransferTest`, `TransferLinkAccountingTest`, `BybitTransportTest`, `BybitUiTest`.

## Coverage at a glance

| Venue | Read-only API | Historical and account limits | Additional exports |
|---|---|---|---|
| Bybit | Unified and Funding balances and balance-change logs, reported balances of other products, deposits/withdrawals, conversions, and supported futures records | Unified log and selected derivatives history are limited to two years; no full history inside Earn or other products | Bybit ZIP/CSV |
| Binance | Wallet balances, per-symbol spot fills, Convert, supported funding and distribution history | Trade discoverability and endpoint-specific retention vary; order history on unlisted pairs and futures or margin history are not read by API | Binance ZIP/CSV, including supported futures wallet rows |
| MEXC | Spot balances, per-symbol fills, deposits/withdrawals, conversions and supported transfers | Trade history is about one month; many funding records are limited to about 90 days. No futures account API | MEXC XLSX, including supported futures statements |
| Hyperliquid | Public-address HyperCore spot balances, fills and ledger, plus first-perp-DEX positions/history and funding | Most recent 10,000 fills; later perp DEXes are not read. Connect a subaccount's own address separately | Not implemented |

The current Binance Convert pagination change is verified by documented response fixtures and a controlled connector refresh into SQLite, not a new live account test. Prior venue-specific observations below do not imply all account types, regional deployments, or years of history are available. OKX, KuCoin, Gate.io, Bitget, Kraken, Coinbase, HTX, Bitfinex, and BingX are not implemented as authenticated exchange account connectors.

## Tracking an account

A Bybit account is added from Add or Connect with an API key and its secret. Before anything is saved, Bybit's `GET /v5/user/query-api` is asked what the key may do. Only a key with `readOnly = 1` is accepted. The key's user ID becomes the account's identity (target `bybit` / `uid`), so one Bybit account cannot be tracked twice, and a replacement key must belong to the same account.

The key and secret are device settings (`bybit_key:<account>`, `bybit_secret:<account>`), sealed with the device key described in [architecture](architecture.md). They are not in backups, so after a restore the account asks for its key again. They are sent only as Bybit's signing headers, never in a URL, message or log.

Bybit keys without a bound IP address expire after 90 days; the account shows the expiry date Bybit reports.

## Requests

Every request is a signed GET (HMAC-SHA256 over timestamp, key, receive window of 10 seconds and the query string as sent) to `https://api.bybit.com`. The host allows only these paths:

| Path | Window | Use |
|---|---|---|
| `/v5/user/query-api` | — | Key check: read-only, user ID, expiry, Unified account |
| `/v5/account/wallet-balance?accountType=UNIFIED` | — | Unified Trading wallet balances |
| `/v5/asset/transfer/query-account-coins-balance?accountType=FUND` | — | Funding wallet balances |
| `/v5/asset/asset-overview` | — | Balances in Earn, bots, copy trading, loans and other account types |
| `/v5/account/transaction-log` | 7 days, 2 years back (729 days; Bybit refuses older windows) | Every Unified wallet balance change, with the balance after it |
| `/v5/asset/fundinghistory` | 7 days | Every Funding wallet balance change, with the balance after it |
| `/v5/asset/deposit/query-record` | under 30 days | On-chain transaction and chain of deposits |
| `/v5/asset/withdraw/query-record` | under 30 days | On-chain transaction, chain and fee of withdrawals |
| `/v5/asset/exchange/query-convert-history` | pages | The two sides of converts |
| `/v5/asset/coin/query-info?coin=…` | — | Token contracts of a coin not matched yet |
| `/v5/market/time` | — | Bybit's clock, after it rejects a timestamp (unsigned) |

Requests are spaced 150 ms apart across the process, and deposit records 650 ms (Bybit allows 100 a minute). HTTP 403 means too many requests from the IP address; nothing is sent for 10 minutes. A `10006` answer waits a second and tries once more; a `10002` answer reads Bybit's time, keeps the offset and tries once more.

## What a refresh reads

1. The key check, then the three balance requests.
2. Each history stream forward from where it stopped, with one day of overlap for records Bybit adds late; then further back until the stream's start: two years for the Unified log (Bybit's retention), five years for the Funding history (it can be quiet for months while deposits and withdrawals happen), and for deposits and withdrawals until a year passes without a record, at most five years. A refused older window ends history only as described in [History ends](#history-ends); a server error (no `retCode`, 10000, 10016) fails the refresh instead, and the stream is read again next time.
3. Convert history, newest first, until a page holds only known converts; until it has been read to its last page once, reading resumes from the page an interrupted refresh reached. A history window that stops between pages also resumes from its next page.
4. Token contracts of symbols not matched to a coin yet.

At most 400 requests are made per account and refresh; a first refresh needs about 500 and so takes two refreshes. Whatever remains continues with the next refresh, and the account says older history is still being read. Each record is saved as it arrives, as Bybit's JSON row (table `exchange_rows`) and as a raw provider record, so an interrupted refresh resumes and a record Bybit changes (a withdrawal that completes) replaces the saved one. Read progress per stream is in `exchange_sync`.

## From records to activities

The account's activities are derived again from every saved record on each refresh. Activity IDs are `bybit:<user ID>:<kind>:<record>`, so they stay the same across refreshes; activities no longer produced are superseded.

- **The two balance logs are the ledger.** Every balance change of the Unified wallet and the Funding wallet is one of them.
- **Moves between the wallets:** a Unified log transfer and a Funding row of the same coin and opposite amount, at most 10 minutes apart, are the two sides of one move and produce no activity. A side without its pair (before one wallet's history starts) is a transfer.
- **Trades:** Unified log rows of one spot trade (one per coin, sharing a trade ID) become one trade. Each leg is the row's change before its fee; the fee is its own movement, and a negative fee (a rebate) is a reward. Conversions inside the Unified wallet (`CURRENCY_BUY`/`SELL` and similar) are grouped by order.
- **Converts in the Funding wallet:** the two rows that match a successful convert record by coin, amount and time become one trade.
- **Deposits and withdrawals:** Funding rows are matched to deposit and withdrawal records by coin, amount and time (within 6 hours). The record adds the on-chain transaction and chain. A withdrawal whose debit equals amount plus fee becomes a transfer of the amount and a separate fee movement, so its amount equals what arrives on chain.
- **Rewards:** airdrops, bonuses, fee refunds, Earn interest and Launchpool yield are rewards.
- **Moves into and out of Bybit products** (Earn, Launchpool, trading bots, copy trading, MT5 and the old Spot account) are transfers. These products have no history of their own, and coins do not always return the way they went (Earn principal can be spent by the card or sold), so recording each move keeps the two wallets' balances exact over time. What the products hold now is the remainder.
- **Card spending and ATM withdrawals** are payments. P2P sales and purchases, Dual Asset plans and their settlement are kept as other activity.
- **Everything else** (derivatives settlement and funding, borrowing, unknown types) is kept as it is, as other activity, never dropped.

### History ends

Every exchange reads its history streams through one shared reader. When the exchange refuses an older window with an error that does not stop the refresh (rate limit, invalid key, clock or server error), the reader requests the newest window it has already read once more:

- If that window still reads, the reader also requests the window just before the refused one and the stream's oldest window. If both are refused, Valroot infers an age limit and marks the stream complete at the refused window. It checks this inferred retention end every 30 days in case the exchange now keeps more history. If the refused window is already the oldest the stream reads, no older window is available for comparison, so Valroot does not treat it as a retention end.
- If one of those older windows reads, the newest is refused too, nothing was read yet, or the answer carries no specific code (Binance `success: false`, MEXC non-numeric codes), the refusal is unexplained. The stream stays incomplete, the refresh adds a note that some older history could not be read, and the refused window is read again after a day, then a week, then every 30 days.

A stream marked complete short of its limit without a recorded end is checked once in the same way. Ends are kept per account and stream in `exchange_stream_ends`, and "Re-read older history" clears them.

### Opening balances and remainder

Each log records the balance after every row, so each wallet's balance before its first row is known: the current balance less every change since. It is recorded as one opening amount per wallet and coin, 1 ms before that wallet's first row. Coins held where there is no history (Earn, bots, copy trading, loans), and anything the records do not explain, are one adjustment per coin just after the latest record, derived again on each refresh. With complete logs the remainder is what sits in those products. An activity that moves a coin still waiting for the user's choice is left out until then, so its other side shows in the remainder meanwhile.


No activity needs a classification before it counts in cost basis, on exchanges or wallets. Until the user saves a classification, each report classifies an activity by its recorded movement roles (`DefaultTreatments`, listed in `AccountingView.automaticTreatments` and shown as "Automatic" in Accounting):

- a two-sided trade gives both legs one value (the currency leg, otherwise the market value of the coin given, otherwise of the coin received);
- fees are expense disposals at zero proceeds; rewards are acquired at market value;
- a send between two of the owner's accounts within one activity (one Bitcoin transaction between two tracked wallets) is a transfer;
- every other arrival (receipts, deposits, opening amounts, balance fills) counts as bought at its market value at that time, and every other departure (sends, withdrawals) as sold at its market value. These are listed in `AccountingView.estimatedBasis`.

A value without a saved historical price within 24 hours stays unknown; the movement is still classified. Values are calculated by each report and never stored, so they follow newer prices and history.

A transfer link carries each lot's cost and age between accounts of one owner. Automatic links require two activities on the same resolved chain with the same transaction ID and exactly one matching departure and arrival. A rejected decision keeps the activities apart. A matching hash on different chains cannot establish a link. Transfers matched only by amount and time, such as bridges, remain review suggestions. A saved classification always replaces the defaults.

## Coins

An exchange balance is a claim on a coin, not a token of one chain, so every exchange shares one asset per CoinGecko coin: `coin:<coingecko-id>`, with 30 decimals (MEXC reports MX to 25). Bybit reports BTC to 14 decimals, so Bybit BTC is `coin:bitcoin`, not the 8-decimal `bitcoin:btc` of Bitcoin wallets. Prices and logos come through the asset's coin link.

Every coin Bybit holds is tracked once it is matched to a CoinGecko coin. A symbol becomes a coin through a short list of well-known symbols (BTC, ETH, USDT, USDC, …); else through its token contracts: Bybit's coin information lists each chain the coin can be deposited on with its contract, and CoinGecko's contract map names the coin when all of them agree (EVM networks, found by Bybit's chain code or by the chain's name); else the only CoinGecko coin with that symbol; else the one ranked highest by market capitalization in the cached market list; else the one whose CoinGecko ID is the symbol itself. Up to 50 unmatched symbols are looked up per refresh. Non-EVM contracts are matched on TON, Solana, Tron, NEAR, Sui and Aptos.

A symbol no CoinGecko coin carries is counted as `unlisted:<exchange>:<SYMBOL>`, without a price. When several coins carry a symbol and none of the rules decides, the account asks which coin it is, or "none of these", which counts it without a price.

Currencies (EUR, USD, GBP) are `fiat:<CODE>` with 30 decimals, since Bybit counts EUR to 8 decimals; each is worth one of the portfolio currency of the same code. A symbol none of these decides waits for the user, who picks the coin on the account; its records are left out until then. Matches are saved in `exchange_coin_map`; a user's choice is never replaced. An amount finer than 30 decimals fails that record, with a note on the account.

## Transfers between Bybit and wallets

A withdrawal and its arrival in a tracked wallet can be different assets of one coin (Bybit's `coin:tether` and USDT on Ethereum). Transfer suggestions and links compare such amounts as decimals of the coin (`AmountScale`), so they match only when the amounts are exactly equal. A pair that shares an on-chain transaction (Bybit's record and a Bitcoin txid or EVM hash) is suggested with the top score.

An accepted link moves lots from the outgoing asset to the incoming one with their cost and acquisition dates. Lot quantities follow the incoming asset's decimals; parts that round away are given to the last part, so the moved lots add up to exactly what arrived.

## Not covered

- Derivatives results, funding and fees change balances as other activity; positions, executions, closed P&L and the log's derivative entries are also kept as [futures records](exchange-futures.md), outside holdings.
- Earn rewards that stay inside Earn have no history and appear in the remainder.
- Bybit ZIP/CSV exports are imported through the shared workflow; see [exchange imports](exchange-imports.md) for supported reports and evidence roles.

# Binance

Code: `core/…/exchange/binance/` (`Binance.kt` requests and signing, `BinanceParsers.kt`, `BinanceConnector.kt` with `BinanceProvider`, `BinanceDecoder.kt`); shared with Bybit: `Exchanges.kt` (`ExchangeKind`), `ExchangeLedgerBuilder.kt`, `ExchangeCoins.kt`, `ExchangeSyncRepository.kt` (also `exchange_cursors`), `TradeSymbols`. In `ExchangeService` (`app.exchanges`): `applyHistory`, `pairs`, `addPair`. Transport: `core/src/jvmSharedMain/kotlin/io/valroot/core/exchange/binance/BinanceTransport.kt`, bound in `JvmExchanges`. Tests: `BinanceTest`, `BinanceConnectorTest`, `BinanceTransportTest`, `BybitUiTest` (Binance connect and pairs).

## Tracking an account

As for Bybit: the key and secret are checked before anything is saved. `GET /sapi/v1/account/apiRestrictions` must show reading enabled and every other permission (withdrawals, internal and universal transfer, spot, margin, futures, options and portfolio-margin trading, FIX trading) off. The user ID comes from `/api/v3/account` (`uid`). The key and secret are device settings `binance_key:<account>` and `binance_secret:<account>`.

## Requests

Signed requests carry the query, then `timestamp` and `recvWindow=10000`, then `signature` (hex HMAC-SHA256 of everything before it); the key goes in `X-MBX-APIKEY`. The host allows only these GET paths, each paced by Binance's weights:

| Path | Window, reach | Spacing |
|---|---|---|
| `/sapi/v1/account/apiRestrictions`, `/api/v3/account` | — | 0.15 s, 0.25 s |
| `/sapi/v1/asset/wallet/balance?needBalanceDetail=true` | every wallet | 0.15 s |
| `/sapi/v1/simple-earn/{flexible,locked}/position` | when Earn has a value without coin detail | 0.8 s |
| `/api/v3/ticker/price` | every listed symbol (public) | 0.25 s |
| `/api/v3/myTrades?symbol=…&fromId=…` | per symbol, 1,000 per page | 0.25 s |
| `/sapi/v1/capital/deposit/hisrec` | 89 days, back to Binance's launch (2017-07-14) | 0.15 s |
| `/sapi/v1/capital/withdraw/history` | 89 days, back to launch | 6.5 s (weight 18,000 of 180,000 a minute) |
| `/sapi/v1/asset/assetDividend` | 180 days, back to launch; a window holding more than one answer (500) is halved down to an hour; an hour still holding more keeps what was returned as a lasting gap | 0.15 s |
| `/sapi/v1/convert/tradeFlow` | 30 days, until a year without records; up to 1,000 per answer, split when Binance reports more | 1.1 s |
| `/sapi/v1/simple-earn/{flexible,locked}/history/rewardsRecord` | 30 days, until a year without records | 0.8 s |
| `/sapi/v1/pay/transactions` | 89 days, 18 months; a full answer (100) is halved until each part holds fewer; a full answer within one millisecond keeps what was returned as a lasting gap | 1.1 s |
| `/sapi/v1/fiat/payments` (card buys and sales) | 89 days, until three years without records | 0.15 s |
| `/sapi/v1/c2c/orderMatch/listUserOrderHistory` (P2P) | 30 days, 6 months | 0.15 s |
| `/sapi/v1/asset/dribblet` (dust) | Binance's last 100 | 0.15 s |
| `/sapi/v1/capital/config/getall` | coin contracts, when coins are unmatched | 0.15 s |

HTTP 429 or 418 stops requests for Binance's `Retry-After` (one minute to an hour). A `-1021` answer reads `/api/v3/time`, keeps the offset and tries once more. Binance's error answers reach the decoder as they are; a refused older window is handled as described in [History ends](#history-ends), and an answer without a numeric code (`success: false`) never counts as the end of history. Server errors (-1000, -1001, -1006 to -1008) fail the refresh instead. At most 600 requests are made per account and refresh; a first refresh takes several minutes, mostly for withdrawal history.

## Trades

Binance lists trades only per symbol, and no endpoint names the symbols an account traded. rotki (`rotkehlchen/exchanges/binance.py`) asks the user to pick market pairs and reads each with `fromId`, keeping the last trade ID. Valroot picks them: every listed symbol that pairs two coins the account holds or moved, or such a coin with a common quote coin (USDT, USDC, FDUSD, BUSD, TUSD, BTC, ETH, BNB, EUR, TRY, BRL, JPY, DAI, XRP). The user can add pairs on the account. Each symbol keeps its next trade ID and last full read (`exchange_cursors`); it is read again when one of its coins' balance changed since the last refresh, or after a day.

Trades in symbols Binance no longer lists (old BUSD pairs, delisted coins) cannot be read; their effect shows as a gap or balance adjustment.

[Binance Convert history](https://developers.binance.com/en/docs/catalog/core-trading-convert/api/rest-api/trade#get-convert-trade-history-user_data) has a `moreData` flag but no cursor. Valroot splits truncated windows instead of assuming a row order. A capped 1 ms window is a coverage gap, not a complete result. After upgrading, Convert history starts a new pass over the normal lookback, with the same order IDs and stored records.

## From records to activities

Activity IDs are `binance:<user ID>:<kind>:<record>`.

- **Trades:** each fill is a trade of its base and quote coins, with the commission as a fee.
- **Converts** are trades; each **dust** conversion is one trade of its small balances into BNB, with Binance's charge as a fee.
- **Deposits** (credited, statuses 1 and 6) and **withdrawals** (completed, status 6) are transfers; a withdrawal's fee is its own movement. On-chain ones keep network and transaction for matching with wallets; off-chain ones (`transferType` 1, "Off-chain transfer") do not.
- **Distributions** (airdrops, staking and savings payouts) and **Simple Earn rewards** are rewards; a distribution Binance marks as a debit is an outflow.
- **Pay** is a transfer in or out. **Card buys** bring crypto in, **card sales** take it out; **P2P** buys bring crypto in, sales take it out with the commission as a fee.
- **Moves between Binance's wallets** (Spot, Funding, Earn, …) have no records: the account is every wallet together, and its balance is every wallet's coins (and Earn positions when Binance gives Earn only as a value).

### Balance check

Binance keeps no balance log. Each coin's running balance goes through the activities in order; wherever it would fall below zero, the missing amount arrives 1 ms before (history Binance no longer keeps, or trades in unlisted pairs). Whatever then differs from Binance's balance is one adjustment after the latest record (futures and margin results, rewards Binance does not list). Both are derived again on each refresh.

## Not covered

- Futures, margin and options are not read; their effect on balances is an adjustment. Futures history comes from imported files ([exchange futures](exchange-futures.md)).
- Binance exports can extend the history available from the API; see [exchange imports](exchange-imports.md) for supported report formats.
- Retention of deposits, withdrawals, converts and rewards is not documented; the live check shows how far back they reach.

# MEXC

Code: `core/…/exchange/mexc/` (`Mexc.kt` client and parsers, `MexcConnector.kt` with `MexcProvider`, `MexcDecoder.kt`); shared: `ExchangeLedgerBuilder.settleByRunningBalance`, trading pairs (`ExchangeService.pairs`, `addPair`). Transport: `core/src/jvmSharedMain/kotlin/io/valroot/core/exchange/mexc/MexcTransport.kt`, bound in `JvmExchanges`. Tests: `MexcTest`, `MexcConnectorTest`, `MexcTransportTest`, `BybitUiTest` (MEXC connect).

## Tracking an account

MEXC reports neither a key's permissions nor, in its documentation, the account's ID. The account is identified by `GET /api/v3/uid`, which works though it is undocumented (the documented referral code is empty for accounts without one). **The key cannot be checked**: Valroot sends only GET requests, and the connect screen asks for a key with read permissions only and says MEXC cannot confirm it. Keys without a bound IP address expire after 90 days. The key and secret are device settings `mexc_key:<account>` and `mexc_secret:<account>`.

## Requests

Signed like Binance (query, `timestamp`, `recvWindow=10000`, then the hex HMAC-SHA256 `signature`); the key goes in `X-MEXC-APIKEY`. Requests are at least 0.25 s apart, balances 0.6 s (MEXC allows 2 a second); HTTP 429 stops requests for 10 minutes (MEXC's lock); a `700003` answer reads `/api/v3/time` and tries once more. MEXC's error codes reach the decoder: `700004` is a malformed parameter, not a key problem.

| Path | Window, reach (checked live 2026-11-13) |
|---|---|
| `/api/v3/uid`, `/api/v3/account` | spot balances (MX to 25 decimals) |
| `/api/v3/ticker/price` | every listed symbol (public) |
| `/api/v3/myTrades?symbol=…&startTime=…&endTime=…` | the last month only, 100 per request (1,000 for a full page within one millisecond) |
| `/api/v3/capital/deposit/hisrec`, `/withdraw/history` | 7 days per request (longer windows are refused, code 33333), 90 days back |
| `/api/v3/capital/transfer/internal` | transfers with other MEXC users, 7 days, 90 days back |
| `/api/v3/capital/transfer` (spot↔futures) | 7 days; refused beyond about two months, which ends that stream (see [History ends](#history-ends)) |
| `/api/v3/capital/convert` | dust conversions into MX; paging parameters are refused, so when MEXC states more than one page the rest is kept as a lasting gap until it returns them all |
| `/api/v3/capital/config/getall` | coin contracts, when coins are unmatched |

## Keeping MEXC's short history

MEXC API history has a rolling retention window. Valroot keeps every record it reads. Trade symbols include pairs of the account's coins and MEXC's quote coins USDT, USDC, USDE, BTC, ETH, MX and EUR, along with pairs the user adds. Each symbol is read from its last accepted timestamp with a one-day overlap. A balance change or a day since the last read makes it due again. When a trade, deposit or withdrawal request returns a full page, Valroot splits the time window and resumes remaining work on the next refresh. A full page within one millisecond cannot be split: trades for that moment are requested again with MEXC's largest page (1,000). When that answer is full or exactly 100 long, or a deposit or withdrawal page is full, Valroot keeps what MEXC returned, records the moment as a gap so the account's history shows as incomplete, and continues the refresh.

## From records to activities

Activity IDs are `mexc:<user ID>:<kind>:<record>`. Trades, dust conversions (into MX, with MEXC's fee), deposits (status SUCCESS or COMPLETED), withdrawals (SUCCESS; network fee as its own movement; on-chain hash kept for matching with wallets), transfers with other MEXC users (incoming when addressed to the account's user ID, or to the one email or phone every such transfer shares; when all name the same two parties only the user ID counts), and spot↔futures transfers (out and in: futures balances are not read).

Balance check: as for Binance, each coin's running balance fills gaps 1 ms before it would fall below zero. Because MEXC keeps so little, coins nothing explains are an opening amount at the start of the records rather than an adjustment after the latest one; a negative difference (coins the kept records over-count, such as MX spent in older trades) follows the latest record.

## Not covered

- Futures balances and results through the API; they come from imported files ([exchange futures](exchange-futures.md)).
- API history older than MEXC's retention appears as opening amounts when no export supplies those records. See [exchange imports](exchange-imports.md) for supported XLSX reports.

# Hyperliquid (HyperCore)

Code: `core/…/exchange/hyperliquid/` (`Hyperliquid.kt` requests, modes and parsers, `HyperliquidConnector.kt` with `HyperliquidProvider`, `HyperliquidDecoder.kt`). Transport: `core/src/jvmSharedMain/kotlin/io/valroot/core/exchange/hyperliquid/HyperliquidTransport.kt` (`HyperliquidPacer`), bound in `JvmExchanges`. The EVM wallet connection authorizes discovery and `HyperliquidSpotSummary` shows balances and futures flows. Tests include `HyperliquidConnectorTest` and `HyperliquidTransportTest`.

## Tracking an account

Use [Connect Wallet › EVM address](evm.md#tracking-an-address). Connecting authorizes sending the public address and your IP address to Hyperliquid. A wallet connected before discovery existed is not checked until **Check Hyperliquid** in its connection details authorizes it and refreshes the connection. HyperCore needs no key and sends no signed requests. The refresh checks `userRole` and adds the Hyperliquid source to the wallet when it finds an account or subaccount. Agent wallets, vaults and addresses without an account have no HyperCore source to attach. Connect each subaccount's address to track it.

Valroot retries temporary lookup failures on a later refresh and checks negative results again after seven days. HyperCore spot history and HyperEVM chain history remain separate sources in the wallet. Transfers between them can be suggested for review.

## Requests

Every request is a POST of a JSON body to `https://api.hyperliquid.xyz/info`. Only these types are sent: `userRole` (wallet discovery), `userAbstraction`, `clearinghouseState` (perp account value and open positions), `spotMeta`, `spotClearinghouseState`, `userFillsByTime` (with `aggregateByTime: false`), `userNonFundingLedgerUpdates`, and for perps `userFunding`, `frontendOpenOrders`, `historicalOrders` and public `candleSnapshot` requests. Hyperliquid allows 1,200 weight a minute per IP address; requests are paced by weight (2 for balances, 60 for `userRole`, 20 otherwise, plus one per 20 fills, funding payments or past orders returned and one per 60 candles), and HTTP 429 stops requests for a minute. At most 200 requests are made per account and refresh; the rest continues with the next refresh, and the account says older history is still being read.

Pooled-account candle requests use up to 25 of that refresh's remaining requests. The least recently fetched series go first. A contract refusal leaves other contracts eligible, while a provider outage or rate limit pauses candle fetching. Each series rereads recent candles, and its first fetch in a new UTC day also checks for holes within saved history still listed by the provider.

## What a refresh reads

1. The account's mode, the perp state of the first perp DEX, spot metadata (tokens with their token IDs, and markets) and spot balances.
2. Fills and non-funding ledger updates, forward from where the last refresh stopped (10 minutes earlier, for records indexed late) up to one moment fixed when the refresh starts. Answers are oldest first and capped (2,000 fills; 500 or more elements are treated as possibly cut). A long answer is cut at its last moment and the next request starts at that moment again, so records sharing a moment never straddle pages.
3. **Gaps** (`StreamEndReason.GAP`, coverage incomplete, never retried): a page whose records all share one moment cannot be cut, and Hyperliquid lists only an account's 10,000 most recent fills, so reading that many in one pass may have missed older ones. Each fill counts once: records read again at a page boundary or in the overlap with the last refresh do not count.

Records are saved as received: spot fills keyed by market, trade ID and side (a self-trade gives both sides one trade ID); ledger updates keyed by moment, hash and a digest of the delta, numbered when identical updates repeat. Perpetual fills, positions, orders and funding are kept as [futures records](exchange-futures.md), and perp fills and funding also as the account's records (`perp-fills`, `perp-funding`) for pooled accounts' spot history; perp fills and funding read before they were kept are read once more.

## Modes

`userAbstraction` tells how spot and perpetual balances relate:

- `disabled` is standard mode: spot balances are spot holdings alone, and are reconciled.
- `unifiedAccount` and `portfolioMargin` pool collateral with perpetuals in the spot balances. Collateral entries (with `ltv`, `supplied` or `spotHold`, and USDC) are shown on the account as pooled collateral; nothing is adjusted to them.
- `default` (the account never chose) behaves as standard for some accounts and pooled for others; it counts as standard only when the first perp DEX holds value of its own, which a pooled account never shows. Otherwise, like any other value, the mode is unknown and balances are shown as read without adjustment.

The mode read now says nothing about what an older ledger entry meant, so it only decides how current balances are used.

## From records to activities

Regular fills use `hyperliquid:<address>:fill:<market>:<trade ID>:<side>`, and ledger updates use `hyperliquid:<address>:ledger:<key>`. Spot dust conversions can reuse a trade ID. Valroot identifies each conversion by its time and fill amounts, retaining the activity ID of any already saved conversion. The first sync of an affected account rereads the fills still available and keeps existing records. The account is the address's spot balance:

- **Spot fills** are trades of the market's base and quote token (`PURR/USDC` or `@<universe index>`, resolved through `spotMeta`), at exactly price × size. The fee is a movement in its fee token; a negative fee (rebate) is a reward. For fills sharing a base token and millisecond, Valroot looks for a sequence consistent with the reported `startPosition` values. A fee affects the base position only when charged in the base token. For complete standard-mode history, Valroot works back from the spot snapshot through all recorded movements to establish a starting position. When the evidence leaves more than one order possible, the accounting report records the fills as provisional and reconciliation uses the net movement at that millisecond.
- **Spot transfers and sends** that debit or credit the address's spot balance are transfers out or in; the sender's `fee` (in `feeToken`, USDC when not named) and `nativeTokenFee` (HYPE) are fees.
- **Spot↔perp transfers:** `accountClassTransfer`, and a `send` from the address to itself between `spot` and a perp DEX, are transfers out of or into spot. They are the only records counted in the futures-transfer report (`ExchangeHistory.futuresFlows`, shown on the account with per-coin to, from and net). Coins returning from perps follow the default treatment for arrivals (unknown basis, valued at market) until linked by review.
- **HYPE staking transfers** (`cStakingTransfer`) leave or return to spot; **genesis distributions** (`spotGenesis`) are rewards.
- **Perp collateral:** during each recorded pooled period, bridge deposits and withdrawals, external perp transfers and their fees, closed perp results, fills' fees and funding change spot. Closed results appear as "Perp result" activities. Each UTC day's net funding appears as one "Perp funding" activity, and the history chart recognizes the individual settlement times. Valroot uses the refresh time for observed mode changes and saves the periods with the account's snapshot. For the first observation of an already pooled account, the first perp record after the last spot↔perp transfer and after the separate perp balance emptied can identify an earlier start. When those records cannot identify a start, the first pooled observation starts the period. Vault movements and unknown types stay as evidence.

**Current holdings:** the account's holdings are what Hyperliquid reports at the last refresh (`Hyperliquid.BALANCE_PROVIDER`, through the same reported-balance view as HyperEVM): every spot balance, pooled collateral included, plus perps in USDC. A standard account keeps perps apart, so the first perp DEX's whole account value is added; pooled and unknown modes already hold the collateral in spot, so only the open positions' unrealized profit or loss is added. Amounts finer than an asset's atomic unit are cut toward zero, and a coin present in history or a prior report counts as zero when absent from the current report. Cost basis stays as recorded. The historical value chart estimates first-DEX open-position P&L for pooled accounts using saved perpetual candle closes; settled cash changes stay in recorded history and are counted once. The money-weighted return leaves out accounts and coins whose unadjusted recorded balances disagree with the reported holding. Perp DEXes other than the first are not read.

**Balance check:** only a complete refresh of a standard account with no recorded pooled periods or history gaps infers balance adjustments: each coin's running balance is filled 1 ms before it would fall below zero (records of one moment that each need a fill share one inflow), and the rest of the difference to Hyperliquid's spot total is one adjustment after the latest record. While older history is still being read, after a gap (fills Hyperliquid no longer lists, or a moment longer than a page), and in pooled or unknown modes, nothing is inferred, so a missing record or a collateral movement no record shows never appears as money entering or leaving.

## Coins

Tokens are matched by identity, never by symbol: CoinGecko lists HyperCore tokens on its `hyperliquid` platform by token ID, so HYPE and USDC become `coin:hyperliquid` and `coin:usd-coin`. A token CoinGecko does not list there is counted as `unlisted:hyperliquid:<NAME>`, without a price, and starts hidden like an unknown EVM token.

## Importing exchange exports

Binance and Bybit ZIP/CSV exports and MEXC XLSX exports can extend history their APIs no longer return or create an exchange account without API credentials. They are imported into the same accounts; see [exchange imports](exchange-imports.md) for supported reports, evidence roles, matching, receipts and undo. Imported records are kept in the account's rows (stream `file`, decisions in `file-decision`) and settle against API records on every decode (`ImportedEvents`), so importing before or after a refresh gives the same history. "Re-read older history" keeps them.

The shared workflow is `sharedUi/…/ExchangeImportWorkflow.kt`. Android file selection is in `androidApp/…/AndroidImports.kt`; desktop file selection is in `desktopApp/…/DesktopImports.kt`. Exchange report adapters are `BinanceExports`, `BybitExports`, and `MexcExports`.
