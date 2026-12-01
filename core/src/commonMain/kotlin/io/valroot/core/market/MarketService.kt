package io.valroot.core.market

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.MarketRefreshResult
import io.valroot.core.application.ORDER_BOOK_DEPTH
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.model.AssetId
import io.valroot.core.model.ProviderId

/** Market data: CoinGecko market lists and favourites, logos, and the Kraken order book. */
class MarketService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    fun favorites(): Set<AssetId> =
        setting("market_favorites")
            ?.lineSequence()
            ?.filter { it.isNotBlank() }
            ?.map(::AssetId)
            ?.toSet()
            .orEmpty()

    fun setFavorites(assets: Set<AssetId>) {
        require(assets.all { it.value.isNotBlank() && '\n' !in it.value && '\r' !in it.value }) { "Invalid asset ID" }
        putSetting("market_favorites", assets.map { it.value }.sorted().joinToString("\n"))
    }

    /** Cached CoinGecko feeds for the display currency, with the request state Main needs to explain gaps. */
    fun overview(): MarketOverview {
        val currency = app.assets.currency()
        val code = currency.value.lowercase()
        val markets = marketFeeds.markets(code)
        val trending = marketFeeds.trending(code)
        val ids = (markets?.items.orEmpty().map { it.coinId } + trending?.items.orEmpty().map { it.coinId }).toSet()
        return MarketOverview(
            currency,
            consent(),
            markets,
            trending,
            marketFeeds.deviceSetting("market_feed_error"),
            marketFeeds.deviceSetting("coingecko_retry_after")?.toLongOrNull()?.takeIf { it > now() },
            coingeckoApiKey() != null,
            market.providerMappings(ProviderId(CoingeckoPrices.PROVIDER_ID)).let { mapped ->
                ids.associateWith { id -> if (id == "bitcoin") BITCOIN_ASSET else mapped[id] ?: AssetId("coingecko:$id") }
            },
            app.linkedCoins.assetLogos(
                (
                    markets?.items.orEmpty().mapNotNull { coin -> coin.image?.let { coin.coinId to it } } +
                        trending?.items.orEmpty().mapNotNull { coin -> coin.image?.let { coin.coinId to it } }
                ).toMap(),
            ),
        )
    }

    /** A cached CoinGecko logo, or null when it was never fetched or is over 30 days old. */
    fun cachedLogo(url: String): ByteArray? = marketFeeds.logo(url, now())

    /** Logos are cached only for CoinGecko image URLs and only after market data consent. */
    fun saveLogo(
        url: String,
        bytes: ByteArray,
    ) {
        require(consent() && CoingeckoMarkets.logoUrl(url) == url)
        marketFeeds.saveLogo(url, bytes, now())
    }

    /**
     * Coins in CoinGecko's cached catalog whose symbol or name matches [query], best first: an exact symbol, then a
     * symbol or name starting with the query, then one containing it; ties go to the higher market-cap rank in the
     * cached market list, then the name. Empty without a cached catalog (market data off or not loaded yet).
     */
    fun searchCoins(
        query: String,
        limit: Int = 50,
    ): List<CoinChoice> {
        val wanted = query.trim().lowercase()
        if (wanted.isEmpty()) return emptyList()
        val coins =
            marketFeeds
                .catalog()
                ?.second
                ?.coins()
                .orEmpty()
        if (coins.isEmpty()) return emptyList()
        val ranks =
            marketFeeds
                .markets(
                    app.assets
                        .currency()
                        .value
                        .lowercase(),
                )?.items
                .orEmpty()
                .associate { it.coinId to (it.rank ?: Int.MAX_VALUE) }
        return coins
            .mapNotNull { (symbol, id, name) ->
                val s = symbol.lowercase()
                val n = name.lowercase()
                val tier =
                    when {
                        s == wanted -> 0
                        s.startsWith(wanted) || n.startsWith(wanted) -> 1
                        wanted in s || wanted in n || wanted in id -> 2
                        else -> return@mapNotNull null
                    }
                Triple(tier, ranks[id] ?: Int.MAX_VALUE, CoinChoice(id, symbol, name))
            }.sortedWith(compareBy({ it.first }, { it.second }, { it.third.name.lowercase() }))
            .distinctBy { it.third.coinId }
            .take(limit)
            .map { it.third }
    }

    /** The CoinGecko coin each linked asset is priced as (Bitcoin, exchange coins, linked EVM and Solana tokens). */
    fun coinLinks(): Map<AssetId, String> = assetLinks.links() + (BITCOIN_ASSET to "bitcoin")

    /**
     * The asset a manual transaction of CoinGecko coin [coin] records: Bitcoin's own asset for bitcoin, otherwise the
     * shared coin asset exchange imports use (`coin:<id>`), registered and linked for prices if new.
     */
    fun coinAsset(coin: CoinChoice): AssetId =
        if (coin.coinId == "bitcoin") BITCOIN_ASSET else app.exchanges.coinAsset(coin.symbol, coin.coinId)

    fun consent(): Boolean = setting("market_data_consent") == "true"

    fun setConsent(accepted: Boolean) = putSetting("market_data_consent", accepted.toString())

    /**
     * Thins saved provider prices ([io.valroot.core.market.MarketRepository.compactProviderPrices]) at most once a day,
     * since price history downloads overlap. After a large removal the file is rebuilt so the space returns to the device.
     * Returns how many prices were removed.
     */
    fun compactPriceHistory(): Int {
        val at = now()
        val last = marketFeeds.deviceSetting(PRICES_COMPACTED_AT)?.toLongOrNull()
        if (last != null && at - last in 0 until 86_400_000L) return 0
        val removed = market.compactProviderPrices(at)
        marketFeeds.putDeviceSetting(PRICES_COMPACTED_AT, at.toString())
        if (removed >= REBUILD_AFTER_REMOVED) {
            // Best effort: another connection's open transaction makes either step busy, and the next large removal retries.
            runCatching { db.execute("VACUUM") }
            runCatching { db.query("PRAGMA wal_checkpoint(TRUNCATE)") }
        }
        return removed
    }

    /** The optional CoinGecko Demo key raises request limits. It stays on this device and is not part of backups. */
    fun coingeckoApiKey(): String? = secrets.get("coingecko_api_key")

    fun setCoingeckoApiKey(key: String?) {
        val trimmed = key?.trim()?.takeIf { it.isNotEmpty() }
        require(trimmed == null || trimmed.matches(Regex("[A-Za-z0-9_-]{10,100}"))) { "That does not look like a CoinGecko API key" }
        db.transaction {
            secrets.put("coingecko_api_key", trimmed)
            // A new key may lift a rate limit reached without one.
            marketFeeds.putDeviceSetting("coingecko_retry_after", null)
        }
    }

    /**
     * Refreshes the top-250 market list and the trending list for the display currency, skipping a feed younger than
     * [maxAgeMillis] (trending at most every 10 minutes). Each successful feed is saved on its own, so a failure keeps the
     * other feed and every earlier copy. A rate limit pauses all CoinGecko feed requests for a minute.
     */
    fun refreshFeeds(
        transport: (url: String, apiKey: String?) -> String,
        maxAgeMillis: Long = 60_000L,
        baseUrl: String = "https://api.coingecko.com/api/v3",
    ): MarketRefreshResult {
        require(consent()) { "Market data consent required" }
        val started = now()
        marketFeeds.deviceSetting("coingecko_retry_after")?.toLongOrNull()?.takeIf { it > started }?.let {
            return MarketRefreshResult(0, CoingeckoProviderFailure.RATE_LIMITED, it)
        }
        val code =
            app.assets
                .currency()
                .value
                .lowercase()
        val key = coingeckoApiKey()
        var updated = 0

        fun due(
            feed: String,
            age: Long,
        ) = marketFeeds.observedAt(feed, code)?.let { started - it >= age } ?: true
        try {
            if (due("markets", maxAgeMillis)) {
                val payload = transport(CoingeckoMarkets.marketsUrl(baseUrl, code), key)
                val listings =
                    runCatching { CoingeckoMarkets.parseMarkets(payload) }.getOrNull()?.takeIf { it.isNotEmpty() }
                        ?: throw CoingeckoProviderException(CoingeckoProviderFailure.INVALID_RESPONSE)
                marketFeeds.saveMarkets(MarketFeed(code, now(), listings))
                updated++
            }
            if (due("trending", maxOf(maxAgeMillis, 600_000L))) {
                val btc =
                    marketFeeds
                        .markets(code)
                        ?.items
                        ?.firstOrNull { it.coinId == "bitcoin" }
                        ?.price
                val payload = transport(CoingeckoMarkets.trendingUrl(baseUrl), key)
                val listings =
                    runCatching { CoingeckoMarkets.parseTrending(payload, code, btc) }.getOrNull()
                        ?: throw CoingeckoProviderException(CoingeckoProviderFailure.INVALID_RESPONSE)
                marketFeeds.saveTrending(MarketFeed(code, now(), listings))
                updated++
            }
            marketFeeds.putDeviceSetting("market_feed_error", null)
            return MarketRefreshResult(updated, null, null)
        } catch (failure: CoingeckoProviderException) {
            val retry = if (failure.failure == CoingeckoProviderFailure.RATE_LIMITED) now() + 60_000L else null
            db.transaction {
                retry?.let { marketFeeds.putDeviceSetting("coingecko_retry_after", it.toString()) }
                marketFeeds.putDeviceSetting("market_feed_error", failure.failure.name)
            }
            return MarketRefreshResult(updated, failure.failure, retry)
        }
    }

    /**
     * One coin's current market entry, for a coin page outside the cached lists (a coin found by search), with the time
     * it was read; null when CoinGecko does not list it. Needs market data consent. Nothing is saved, but a rate limit
     * pauses every CoinGecko feed request for a minute, as for the lists.
     */
    fun coinListing(
        transport: (url: String, apiKey: String?) -> String,
        coinId: String,
        baseUrl: String = "https://api.coingecko.com/api/v3",
    ): Pair<MarketListing, Long>? {
        require(consent()) { "Market data consent required" }
        if ((marketFeeds.deviceSetting("coingecko_retry_after")?.toLongOrNull() ?: 0L) > now()) {
            throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED)
        }
        val code =
            app.assets
                .currency()
                .value
                .lowercase()
        val payload =
            try {
                transport(CoingeckoMarkets.coinUrl(baseUrl, code, coinId), coingeckoApiKey())
            } catch (failure: CoingeckoProviderException) {
                if (failure.failure == CoingeckoProviderFailure.RATE_LIMITED) {
                    marketFeeds.putDeviceSetting("coingecko_retry_after", (now() + 60_000L).toString())
                }
                throw failure
            }
        val listings =
            runCatching { CoingeckoMarkets.parseMarkets(payload) }.getOrNull()
                ?: throw CoingeckoProviderException(CoingeckoProviderFailure.INVALID_RESPONSE)
        return listings.firstOrNull { it.coinId == coinId }?.let { it to now() }
    }

    /** The CoinGecko coin ID for a portfolio or market asset, or null when it has none. */
    fun coinId(asset: AssetId): String? =
        assetLinks.coinOf(asset) ?: when {
            asset == BITCOIN_ASSET -> "bitcoin"
            asset.value.startsWith("coingecko:") -> asset.value.removePrefix("coingecko:")
            else ->
                market
                    .providerMappings(ProviderId(CoingeckoPrices.PROVIDER_ID))
                    .entries
                    .firstOrNull { it.value == asset }
                    ?.key
        }

    /** Order book requests send the pair and the device's IP address to Kraken; a separate consent from prices. */
    fun orderBookConsent(): Boolean = setting("order_book_consent") == "true"

    fun setOrderBookConsent(accepted: Boolean) = putSetting("order_book_consent", accepted.toString())

    /**
     * The Kraken market for [coinId] in the display currency. Bitcoin is Kraken's XBT; other coins use the Kraken markets
     * CoinGecko lists for that coin ID, cached on this device for a week, so a coin is never matched by ticker alone.
     * Null when Kraken has no market in the display currency.
     */
    fun krakenPair(
        coinId: String,
        coingecko: (url: String, apiKey: String?) -> String,
        baseUrl: String = "https://api.coingecko.com/api/v3",
    ): KrakenPair? {
        val currency = app.assets.currency().value
        if (coinId == "bitcoin") return KrakenPair("XBT", currency)
        val key = "kraken_pairs:$coinId"
        val cached =
            marketFeeds.deviceSetting(key)?.split(';')?.takeIf { it.size == 2 && now() - (it[0].toLongOrNull() ?: 0L) < 7 * 86_400_000L }
        val pairs =
            if (cached != null) {
                cached[1].split(',').filter { it.contains('/') }.map { KrakenPair(it.substringBefore('/'), it.substringAfter('/')) }
            } else {
                require(consent()) { "Market data consent required" }
                marketFeeds.deviceSetting("coingecko_retry_after")?.toLongOrNull()?.takeIf { it > now() }?.let {
                    throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED)
                }
                KrakenOrderBook.parseKrakenPairs(coingecko(KrakenOrderBook.tickersUrl(baseUrl, coinId), coingeckoApiKey()), coinId).also {
                    marketFeeds.putDeviceSetting(key, "${now()};" + it.joinToString(",") { pair -> pair.display })
                }
            }
        return KrakenOrderBook.pairFor(pairs, currency)
    }

    /** A fresh Kraken order book snapshot for [pair]; [kraken] performs the request. Needs order book consent. */
    fun orderBook(
        pair: KrakenPair,
        kraken: (url: String) -> String,
        depth: Int = ORDER_BOOK_DEPTH,
    ): OrderBookSnapshot {
        require(orderBookConsent()) { "Order book consent required" }
        val payload = kraken(KrakenOrderBook.depthUrl(pair, depth))
        return KrakenOrderBook.parseDepth(payload, pair, now(), depth)
    }

    /**
     * CoinGecko's candles of [coinId] for [days]. A rate limit starts the same one-minute pause as the market lists, and
     * no candle request is made during it.
     */
    private fun coingeckoCandles(
        coinId: String,
        currency: String,
        days: Int,
        coingecko: (url: String, apiKey: String?) -> String,
        baseUrl: String,
    ): List<MarketCandle> {
        marketFeeds.deviceSetting("coingecko_retry_after")?.toLongOrNull()?.takeIf { it > now() }?.let {
            throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED)
        }
        val payload =
            try {
                coingecko(CoingeckoCandles.url(baseUrl, coinId, currency, days), coingeckoApiKey())
            } catch (failure: CoingeckoProviderException) {
                if (failure.failure == CoingeckoProviderFailure.RATE_LIMITED) {
                    marketFeeds.putDeviceSetting("coingecko_retry_after", (now() + 60_000L).toString())
                }
                throw failure
            }
        return CoingeckoCandles.parse(payload, CoingeckoCandles.intervalMillis(days))
    }

    /**
     * Candles of [coinId] in the display currency for [range], as traded: CoinGecko's first; Kraken's when CoinGecko
     * cannot give them (no market data consent, or a failed request with nothing saved for the range) and Kraken
     * requests are allowed (the order book consent). Candles are saved on this device and each request asks only for
     * what is missing ([CoingeckoCandleHistory], [KrakenCandleHistory]). Null when neither has candles; a failure is
     * rethrown when no source answered.
     */
    fun candles(
        coinId: String,
        range: CandleRange,
        coingecko: (url: String, apiKey: String?) -> String,
        kraken: (url: String) -> String,
        baseUrl: String = "https://api.coingecko.com/api/v3",
    ): CandleSeries? {
        val currency = app.assets.currency().value
        val at = now()
        val from = range.startMillis(at)
        var failure: Exception? = null
        val days = CoingeckoCandles.days(range, at)
        if (consent()) {
            try {
                val tier = CoingeckoTier.of(days)
                val store = CandleStore(db)
                prepareCandleRollups(store)
                val history =
                    CoingeckoCandleHistory(store, coinId, currency, at) { requested ->
                        coingeckoCandles(coinId, currency, requested, coingecko, baseUrl)
                    }
                val candles = history.candles(tier, from).filter { it.closeMillis > from }
                if (candles.isNotEmpty()) return CandleSeries(CoingeckoCandles.SOURCE, tier.intervalMillis, candles, history.failed)
            } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                failure = failed
            }
        }
        if (orderBookConsent()) {
            val pair =
                try {
                    krakenPair(coinId, coingecko, baseUrl)
                } catch (failed: Exception) {
                    if (failed is kotlin.coroutines.cancellation.CancellationException) throw failed
                    failure = failure ?: failed
                    null
                }
            if (pair != null) {
                val minutes = KrakenCandles.intervalMinutes(range, at)
                val history =
                    KrakenCandleHistory(CandleStore(db), pair, coinId, minutes, at) { since ->
                        KrakenCandles.parse(kraken(KrakenCandles.url(pair, minutes, since)), minutes)
                    }
                val candles = history.candles(from).filter { it.closeMillis > from }
                if (candles.isNotEmpty()) {
                    return CandleSeries("${KrakenCandles.SOURCE} ${pair.display}", minutes * 60_000L, candles, history.failed)
                }
            }
        }
        failure?.let { throw it }
        return null
    }

    /** The device-only cache format for complete CoinGecko rollups. */
    private fun prepareCandleRollups(store: CandleStore) {
        if (marketFeeds.deviceSetting(CANDLE_ROLLUP_FORMAT) == COMPLETE_CANDLE_ROLLUPS) return
        db.transaction {
            if (marketFeeds.deviceSetting(CANDLE_ROLLUP_FORMAT) != COMPLETE_CANDLE_ROLLUPS) {
                store.clearCoingeckoRollups()
                marketFeeds.putDeviceSetting(CANDLE_ROLLUP_FORMAT, COMPLETE_CANDLE_ROLLUPS)
            }
        }
    }
}

private const val CANDLE_ROLLUP_FORMAT = "coingecko_candle_rollup_format"
private const val COMPLETE_CANDLE_ROLLUPS = "1"

/** A CoinGecko coin: its ID, upper-case symbol and name. */
data class CoinChoice(
    val coinId: String,
    val symbol: String,
    val name: String,
)

/** Device setting: when saved provider prices were last thinned. */
private const val PRICES_COMPACTED_AT = "prices_compacted_at"

/** Removing at least this many prices rebuilds the database file. */
private const val REBUILD_AFTER_REMOVED = 20_000
