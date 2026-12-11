# Order book

Code: `core/…/market/KrakenOrderBook.kt`, `MarketService.krakenPair` / `orderBook` (`app.market`), `loadOrderBook` in `PlatformActions.kt`. Tests: `KrakenOrderBookTest`, `OrderBookApplicationTest`.

## Venue and pair

The coin page shows Kraken's book for one pair in the display currency, labelled with the venue and pair. It is never presented as a global order book.

- Bitcoin uses Kraken's XBT pair.
- Other coins use the Kraken markets CoinGecko lists for that coin's ID (one request, cached on the device for a week), so a coin is never matched to a Kraken market by ticker alone.
- A coin without a Kraken market in the display currency says so.

## Requests and consent

Loading needs a one-time consent: Kraken receives the pair and the device's IP address. Requests use Kraken's public Depth endpoint through the paced Kraken transport. The same consent lets coin charts fall back to Kraken's candles when CoinGecko has none (see `market-data.md`, Candles).

## Updates, gaps and staleness

While the tab is open, the app fetches a complete 10-level snapshot every 10 seconds and stops when the tab closes. Each snapshot replaces the previous one, so there are no incremental updates that a gap could corrupt; a missed or failed request is recovered by the next snapshot.

Valroot rejects an error response, nonpositive prices or amounts, bids out of descending order, asks out of ascending order, and any book whose best bid meets or exceeds its best ask. A failed request keeps the last book, offers Retry and marks the book stale after 30 seconds. Each side pairs its price with its amount. Values keep Kraken's precision, with digit grouping and trailing zeros removed. Column headings show both units and stay visible while the levels scroll.

At narrow widths or larger text sizes, each bid and ask stacks its amount under its price. Long values can wrap.
