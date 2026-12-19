# Market data

The Markets screen uses CoinGecko's public API. CoinGecko is also the first source for every price the app values holdings with; see [Price sources](#price-sources).

Code: `core/…/market/MarketFeeds.kt` (parsing and cache), `MarketService.refreshFeeds` / `overview` (`app.market`), `sharedUi/…/MarketPresentation.kt` (sections), and `HttpCoingeckoTransport` in `core/src/jvmSharedMain/kotlin/io/valroot/core/market/`.

## Provider

- **Requests.** Two requests per refresh, with no API key required:
  - `/coins/markets?vs_currency=usd&order=market_cap_desc&per_page=250&page=1&sparkline=true&price_change_percentage=1h,24h,7d` returns the top 250 coins with prices, market caps, changes and 7-day hourly sparklines (about 1 MB);
  - `/search/trending` returns CoinGecko's trending searches.
- **Rate limit.** The keyless limit is a few requests per minute.
  - The market list is refetched at most once a minute on manual refresh. With Auto-sync on, the hourly price job and opening Markets refresh a list older than 15 minutes.
  - Trending is refetched at most every 10 minutes.
  - An HTTP 429 pauses every feed request for one minute, and the saved lists stay on screen.
- **API key.** An optional CoinGecko Demo key (Settings › Provider access › Market data) is sent as `x-cg-demo-api-key` for feeds and price history. Valroot seals the key in `device_settings` and includes it in password-encrypted portable backups. See [Privacy and threat model](architecture.md#privacy-and-threat-model).
- **Consent.** CoinGecko receives coin IDs, USD as the market currency and the device's IP address. DefiLlama receives coin IDs and the IP address for USD prices. Market-data consent can be granted on Markets or changed under Settings › Display & preferences › Prices and price sources. The choice is backed up in `application_settings`.
- **Attribution.** "Data by CoinGecko" appears under the Markets sections.

## Identity and caching

- **Identity.** Coins are identified by CoinGecko coin ID, never by symbol. `bitcoin` maps to the portfolio's `bitcoin:btc`, so favorites and coin pages match holdings; other coins are `coingecko:<id>`.
- **Caching.** Each feed is cached in USD, with the time CoinGecko returned it, in `market_feed_cache`. The cache is excluded from backups and refetched after a restore. Each feed is saved independently: a failed trending request keeps the market list, and every failure keeps the previous copy.
- **Trending prices.** A trending coin's price is its `price_btc` times CoinGecko's Bitcoin USD price from the market list. Its 24-hour change comes from the trending entry in USD.

## Price sources

Valroot prefers quotes up to two hours old for current values and up to one day old for history. It uses the first source in the list below whose quote falls in the newest eligible quote's hour or the preceding hour for values up to seven days back; from seven to 90 days, it uses the newest four-hour UTC period or the preceding one. For values more than 90 days back, the quote must come from the same UTC day as the newest eligible quote. Valroot downloads CoinGecko history once per coin. Saved Kraken or DefiLlama quotes fill gaps when the app was closed.

1. **CoinGecko**: current prices of linked coins (`/simple/price`) and their history (`/market_chart`, a year of daily prices, then 90 days of hourly ones). The free Demo key reaches back 365 days.
2. **Kraken**: Bitcoin's hourly and daily prices and the fallback for candles. Candle requests use the order-book permission.
3. **DefiLlama**: US dollar prices of linked coins (EVM tokens, exchange coins), current and back to each coin's first movement. It fills coins CoinGecko does not price and history older than CoinGecko's year.

Auto-sync schedules wallet history and refreshes enabled price sources hourly. Market data and Kraken Bitcoin prices have separate permissions in the Prices dialog. A third permission enables on-demand CoinGecko history for Bitcoin and any held asset with a CoinGecko mapping.

A saved manual quote newer than the chosen provider quote takes precedence. The coin page labels these quotes as saved overrides. **Use provider prices from today** ends the saved override at the current time, preserving earlier valuations. Prices recorded on transactions remain part of those transactions.

Provider prices are stored compactly (`ProviderPriceStore`):
- Each series is one provider's prices of one coin in one quote currency. Assets linked to the same coin (USDC on several chains, for example) share its series, so a coin's prices are saved once (`MarketRepository.shareProviderSeries`).
- A point's row ID packs its series and market time, so points stay in time order without a second index and a lookup is one range seek. A point costs about 40 bytes.
- Each series keeps one price per market time. The latest observation wins. A repeat of the same price records when the provider last confirmed it, so a delayed correction cannot displace it. The price remains visible from its first observation. Single-price and series queries read the same points.

Manual prices stay in `market_prices`, with their withdrawals. Provider rows found there, from older databases and portable backups, are moved to the compact store when the database opens; of several corrections at one time, the latest recorded is kept.

Saved provider prices are thinned once a day before the background history downloads (`MarketService.compactPriceHistory`, `MarketRepository.compactProviderPrices`):
- Every price from the last two days stays.
- Older prices keep, per series, the earliest price in each hour back to 7 days, in each four-hour UTC period back to 90 days, then in each UTC day, together with that period's lowest and highest prices, so a dip or spike a saved price caught stays on charts. Saved prices are samples (CoinGecko history gives one per hour), so a move between samples was never saved; candles keep each period's true high and low. A bucket's last price also stays when the next price comes more than a day after the bucket's first, so an instant early in the next day still has a price under a day old.
- Whole buckets intersecting the guard band before the seven-day and 90-day cutoffs keep every point. Each band covers one day of freshness plus two finer periods (two hours or eight hours), so lookups across a cutoff keep their preferred source. Bucket identity includes its width as well as its series and start time.
- An hour, four-hour period or day in which an asset of the series has a manual price keeps all its provider prices, so the next provider price still ends the override when it did before.

A lookup accepts a price up to a day old (`HISTORY_PRICE_MAX_AGE_MILLIS`), so every instant keeps its fresh or stale status and its source, and resolves to the same hour, four-hour period or day. Overlapping downloads otherwise pile up, because each history request returns points at its own minutes past the hour. After a removal of 20,000 prices or more, the database file is rebuilt (`VACUUM`) and its write-ahead log truncated, so the space returns to the device.

## Currencies

Portfolio and Analysis values support USD, EUR, GBP and BTC; the optional secondary total is shown only for comparable holdings coverage. Reporting preferences do not change a ledger/import quote, enable a provider, or start a download. Market rankings, exchange candles, alerts, and ordinary price downloads still use USD. An older saved EUR or GBP preference becomes active on upgrade; an unsupported preference falls back to USD. Transactions and backups retain their existing asset IDs and recorded prices.

Per point, Valroot prefers a fresh saved direct quote, then a valid inverse, then a saved cross-rate. Crypto cross-rates use the saved USD asset price and the corresponding USD/EUR, USD/GBP or BTC/USD legs effective at that instant. For a fiat cross, EUR is the reference pivot; BTC is not used as a proxy for a fiat rate. Held BTC is exactly one BTC per BTC; stablecoins and wrapped BTC remain separate assets needing actual prices. Nonterminating ratios stay rational for accounting and are converted to high-precision decimals for presentation. Missing conversion legs remain missing instead of applying a later rate to the whole series.

### Optional offline reference rate import

On the [ECB official reference-rates page](https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html), choose **Time series → CSV (.zip)**, or download the archive directly:

```sh
curl --fail --location --output eurofxref-hist.zip https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist.zip
unzip eurofxref-hist.zip
```

In **Settings → Display & preferences → Prices and price sources → Import ECB CSV**, choose the extracted `eurofxref-hist.csv`. Import is local and explicit; Valroot validates the ECB wide Date/USD/GBP format, dates, duplicates and positive rates in the broad 0.01–100 interval but does not authenticate where the selected file came from. It records units of USD and GBP per EUR. ECB usually publishes after the day's observation; each date-only rate becomes eligible at the *following* UTC midnight to avoid intraday look-ahead. Carry-forward is limited to five calendar days, allowing normal weekend/holiday gaps without indefinite stale pricing. Coverage depends on the file and on corresponding saved crypto observations. The import does not request live prices, claim live FX, or reprice existing ledger records.

## Sections and semantics

- **Top Coins:** the first 20 of the top 250 by market cap that are not stablecoins (`isStablecoin` in `MarketPresentation.kt`): a known non-dollar stablecoin, or a coin within 3% of $1 whose hourly prices stayed within 2% of each other over seven days. Each card shows the 24-hour change and a line of the last 24 hourly points.
- **Search** (the magnifier in the Markets header, `CoinSearch.kt`): shows local holdings and saved prices first, with exact matches ahead of prefixes and partial matches. When market data is enabled, a second section searches the cached CoinGecko catalog and omits coins already shown locally. A catalog result without a cached listing requests one on demand under the same consent and rate-limit pause as the market lists. The star adds a favorite and links a catalog coin for prices when needed.
- **Offline Markets:** saved prices use compact rows. Favorites can use saved quotes, cached listings, or the identity of a local holding without a price. One market data control enables the live rankings and discovery sections.
- **Trending:** CoinGecko's trending searches; their order is CoinGecko's.
- **Top Gainers / Top Losers:** the five largest 24-hour rises and falls *within the top 250 by market cap*, labelled "TOP 250 BY MARKET CAP · 24H". They are not whole-market rankings.
- **Favorites:** a star on any list adds or removes a coin; favorites are stored in `application_settings` as asset IDs.
- **Status line:** shows when the lists were updated, and any rate limit (with the wait), offline state or unreadable response.
- **Coin pages for coins you do not hold:**
  - they show the CoinGecko price, 24-hour and 7-day change, market cap and rank, and the 7-day hourly chart labelled 1W;
  - market identity alone does not create a ledger asset or holding. Manual entry requires a supported ledger asset and account.

## Candles

Coin charts can show candles: the open, high, low and close prices traded in each period, as the market reported them. Code: `core/…/market/MarketCandles.kt`, `MarketService.candles` (`app.market`), `loadCandles` / `fetchCandles` in `PlatformActions.kt`, `CoinCandles.kt`. Tests: `MarketCandlesTest`, `CoinCandlesTest`, `InteractiveChartTest`.

- **CoinGecko first:** `/coins/{id}/ohlc` in USD, with market data consent. The ranges are 4H, 12H, 1D, 3D, 1W, 1M, 3M, 6M, YTD (from 1 January UTC) and 1Y (`CandleRange`). Each asks for the shortest `days` value CoinGecko's free API accepts that covers it (1, 7, 30, 90, 180 or 365) and keeps the candles inside the range. CoinGecko sets the candle length from `days`: 30 minutes for 1, 4 hours for 7 and 30, 4 days beyond. So 4H, 12H and 1D share one response of 30-minute candles, and 3D and 1W share the 4-hour one. Its prices are aggregated across exchanges. It lists closed candles only, so a 4-day candle can be up to four days behind: the candle still forming is combined from its shorter closed candles (4-hour ones, then 30-minute ones). If those fail, the closed candles still show. The forming candle's tooltip ends at "now". A rate-limited candle request starts the same one-minute pause as the market lists; no candle request is made during it. Candles come before background price history: for a minute after a candle request, the CoinGecko history backfill makes no request and continues with its next run (`CoingeckoPriority`).
- **Saved, and fetched only where missing** (`CandleStore`, `CoingeckoCandleHistory`, `KrakenCandleHistory` in `SavedCandles.kt`): closed candles are saved on the device per source, coin, currency and length, in device-local tables that backups leave out. Each view first brings the needed length up to date:
  - When earlier requests of that length did not reach back to the range start, the range's own request is made once (a young coin with less history is not asked again).
  - Otherwise, after three minutes, the gap since the newest saved candle is fetched with the shortest window that covers it: `days=1` for a gap under a day, 7 for under a week, 30 for under a month, then 90 to 365.
  - A gap that shorter candles cover is built from them and saved instead: 4-hour candles from 30-minute ones (gap under a day), 4-day candles from 4-hour ones (under 30 days). A closed rollup needs coverage from start to end without a hole (within a minute). Only consecutive complete buckets advance the cache. The chart leaves gaps for incomplete historical buckets and can show the contiguous start of the current bucket while it forms. A historical gap prompts a request for the provider's candle once the previous request is no longer fresh.
  - So the first view of 1Y asks for 365, 7 and 1 days, and a later view the same day asks only for 1 day. Providers serve short candles only for recent periods, so none is thrown away: after 2 days (30-minute), 31 days (4-hour) or 720 candles (Kraken), a candle is removed only when a saved longer candle of the same source covers its whole period, whose high and low include it. The longest saved candles are kept. A coin's candles take tens of kilobytes a year.
  - When a request fails, saved candles that reach the range start still show, and the note under the chart says they could not be updated.
- **Kraken as fallback:** when CoinGecko cannot answer (no market data consent, or a rate limit, failed request or no data with nothing saved for the range) and Kraken requests are allowed (the order book consent), Kraken's public OHLC for the coin's Kraken pair in USD: candles sized to the range's span: 5 minutes for 4H, 15 minutes for 12H, 30 minutes for 1D, hourly for 3D, 4 hours for 1W, daily up to 90 days (1M, 3M, and YTD early in the year), weekly beyond. Kraken's candles are one venue's trades and include the candle still forming. Requests ask from the newest saved candle (`since`); the forming candle is kept in memory until its interval ends.
- **No guesses:** without candles from either source the chart draws its line for the chosen range and says why. A coin charted by CoinGecko's 7-day sparkline has a line only for 1W; under another range the chart shows just the reason. Candles are never derived from a sampled line.
- **The chosen range:** the range chip and the price change follow the candles of the chosen range. While another range's candles stay on screen during loading, the price change comes from saved prices for the chosen range.
- **Loading:** candles load when the Candles style is chosen on a coin's General tab, and for the line of 4H, 12H and 1D, whose line is drawn from the candles: the first open, then each close, with the price change across them and the candle source in the note. Saved prices are hourly at best, too coarse for those ranges; other ranges draw saved prices. Market-only coins with a cached 7-day sparkline open at 1W. Users can switch to a short range and see its loading or failure message while that range stays selected. Recently loaded candles are reused when switching back to a range.
- **Portfolio and Analysis charts** are always lines: a portfolio's value is not traded, so it has no candles, and adding up each coin's highs would overstate its high.

### Portfolio value history

The chart shows a gap when it lacks a fresh price for a holding. Hyperliquid perpetuals in pooled accounts use replayed first-DEX positions and the last saved perpetual candle close at or before each sample. Missing fill history leaves the position uncertain until a fill establishes a known entry or flat position. A range change requires complete perpetual P&L at both endpoints. Fees and closed P&L count once, and funding contributes at each settlement.

The current point uses the latest reported HyperEVM and HyperCore balances, including current unrealized P&L from HyperCore. When the current balance differs from the recorded history, the chart plots the current point separately and names the affected assets.

## Logos

- **Source:** each coin's logo is the `image` URL from the market list, or `small` from trending, converted to CoinGecko's small size. Only `https://coin-images.coingecko.com` and `https://assets.coingecko.com` image URLs are accepted.
- **When they load:** logos load only after market-data consent, at most four downloads at a time, without redirects, up to 256 KiB each.
- **Caching:** logos are files in the host's cache folder, one per URL named by its SHA-256, outside the database and backups: Android's app cache (`logos/`), `~/.cache/valroot/logos` on Linux, `~/Library/Caches/Valroot/logos` on macOS and `%LOCALAPPDATA%\Valroot\Cache\logos` on Windows (`FileLogoStore`). They are refetched after 30 days, or after the system clears the cache. A logo that fails is not retried until the next launch.
- **Where they appear:** the same logo is used on Markets, Portfolio holdings and coin pages, because coins share one asset ID. Coins without a logo URL show a coloured mark with their initial.

## Alerts and order books

[Price alerts and notifications](notifications.md) use fresh-enough CoinGecko top-250 snapshots and host checks. [Order books](order-book.md) use a separately consented Kraken pair and polling while the tab is open. Neither feature provides continuous whole-market monitoring.
