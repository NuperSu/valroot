package io.valroot.core.market

import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.SqliteDatabase

/**
 * Closed market candles saved on this device, so a chart asks a provider only for what it has not seen. Each series is
 * one source's candles of one coin in one currency at one length; a row's ID packs its series and close time
 * (`series << 43 | close`), as [ProviderPriceStore] does for prices. Providers serve short candles only for recent
 * periods, so a candle is removed only when a longer saved candle of the same source covers its period ([prune]); the
 * longer candle's high and low include it. The tables stay out of backups ([MarketFeedRepository.LOCAL_TABLES]).
 */
internal class CandleStore(
    private val db: SqliteDatabase,
) {
    /**
     * A series' ID, candle length, when it was last fetched (0 if never) and how far back its requests have reached
     * (null if never): a young coin has no candles that old, and asking again would not change that.
     */
    class Series(
        val id: Long,
        val intervalMillis: Long,
        val fetchedAt: Long,
        val coveredFrom: Long?,
    ) {
        val low: Long get() = id shl ProviderPriceStore.TIME_BITS
    }

    /** Creates the tables; called with the other device-local market tables. */
    fun create() {
        db.execute(
            "CREATE TABLE IF NOT EXISTS $SERIES_TABLE (id INTEGER PRIMARY KEY, source TEXT NOT NULL, coin TEXT NOT NULL, " +
                "currency TEXT NOT NULL, interval_millis INTEGER NOT NULL, fetched_at INTEGER NOT NULL, covered_from INTEGER, " +
                "UNIQUE(source, coin, currency, interval_millis))",
        )
        db.execute(
            "CREATE TABLE IF NOT EXISTS $ROWS_TABLE (id INTEGER PRIMARY KEY, open TEXT NOT NULL, high TEXT NOT NULL, low TEXT NOT NULL, close TEXT NOT NULL)",
        )
    }

    /** Clears CoinGecko series that can contain rolled-up candles, including their recorded coverage. */
    fun clearCoingeckoRollups() {
        val arguments = listOf(CoingeckoCandleHistory.SOURCE, CoingeckoTier.HALF_HOUR.intervalMillis.toString())
        val rollups = "source=? AND interval_millis > CAST(? AS INTEGER)"
        val seriesIds = "SELECT id FROM $SERIES_TABLE WHERE $rollups"
        db.execute("DELETE FROM $ROWS_TABLE WHERE id >> ${ProviderPriceStore.TIME_BITS} IN ($seriesIds)", arguments)
        db.execute("UPDATE $SERIES_TABLE SET fetched_at=0, covered_from=NULL WHERE $rollups", arguments)
    }

    fun series(
        source: String,
        coin: String,
        currency: String,
        intervalMillis: Long,
    ): Series {
        val key = listOf(source, coin, currency.lowercase(), intervalMillis.toString())
        db.execute(
            "INSERT OR IGNORE INTO $SERIES_TABLE (source, coin, currency, interval_millis, fetched_at) VALUES (?, ?, ?, CAST(? AS INTEGER), 0)",
            key,
        )
        val row =
            db
                .query(
                    "SELECT id, fetched_at, covered_from FROM $SERIES_TABLE WHERE source=? AND coin=? AND currency=? AND interval_millis=CAST(? AS INTEGER)",
                    key,
                ).single()
        val id = row[0]!!.toLong()
        check(id < (1L shl ProviderPriceStore.SERIES_BITS)) { "Too many candle series" }
        return Series(id, intervalMillis, row[1]!!.toLong(), row[2]?.toLong())
    }

    /** Looks up a saved series without creating tables or rows, including during analytics reads. */
    fun findSeries(
        source: String,
        coin: String,
        currency: String,
        intervalMillis: Long,
    ): Series? =
        db
            .query(
                "SELECT id, fetched_at, covered_from FROM $SERIES_TABLE WHERE source=? AND coin=? AND currency=? AND interval_millis=CAST(? AS INTEGER)",
                listOf(source, coin, currency.lowercase(), intervalMillis.toString()),
            ).singleOrNull()
            ?.let { Series(it[0]!!.toLong(), intervalMillis, it[1]!!.toLong(), it[2]?.toLong()) }

    /**
     * Saves closed [candles] of [series] (a later save of the same close time replaces it). For a fetch, notes its time
     * [fetchedAt] and how far back it asked ([fromMillis]).
     */
    fun save(
        series: Series,
        candles: List<MarketCandle>,
        fetchedAt: Long? = null,
        fromMillis: Long? = null,
    ) = db.transaction {
        candles.filter { !it.forming && it.closeMillis in 1 until ProviderPriceStore.MAX_TIME }.forEach { candle ->
            db.execute(
                "INSERT OR REPLACE INTO $ROWS_TABLE (id, open, high, low, close) VALUES (CAST(? AS INTEGER), ?, ?, ?, ?)",
                listOf(
                    (series.low + candle.closeMillis).toString(),
                    candle.open.toString(),
                    candle.high.toString(),
                    candle.low.toString(),
                    candle.close.toString(),
                ),
            )
        }
        if (fetchedAt != null && fromMillis != null) {
            db.execute(
                "UPDATE $SERIES_TABLE SET fetched_at=CAST(? AS INTEGER), covered_from=MIN(COALESCE(covered_from, CAST(? AS INTEGER)), " +
                    "CAST(? AS INTEGER)) WHERE id=CAST(? AS INTEGER)",
                listOf(fetchedAt.toString(), fromMillis.toString(), fromMillis.toString(), series.id.toString()),
            )
        }
    }

    /** Saved candles of [series] closing after [fromMillis], oldest first. */
    fun candles(
        series: Series,
        fromMillis: Long,
    ): List<MarketCandle> =
        db
            .query(
                "SELECT id, open, high, low, close FROM $ROWS_TABLE WHERE id > CAST(? AS INTEGER) AND id < CAST(? AS INTEGER) ORDER BY id",
                listOf(
                    (series.low + fromMillis.coerceIn(0, ProviderPriceStore.MAX_TIME - 1)).toString(),
                    (
                        series.low +
                            ProviderPriceStore.MAX_TIME
                    ).toString(),
                ),
            ).map { row ->
                val close = row[0]!!.toLong() - series.low
                MarketCandle(
                    close - series.intervalMillis,
                    close,
                    ExactDecimal.parse(row[1]!!),
                    ExactDecimal.parse(row[2]!!),
                    ExactDecimal.parse(row[3]!!),
                    ExactDecimal.parse(row[4]!!),
                )
            }

    /** The close times of the oldest and newest saved candles of [series], or null when it has none. */
    fun span(series: Series): Pair<Long, Long>? =
        db
            .query(
                "SELECT MIN(id), MAX(id) FROM $ROWS_TABLE WHERE id >= CAST(? AS INTEGER) AND id < CAST(? AS INTEGER)",
                listOf(series.low.toString(), (series.low + ProviderPriceStore.MAX_TIME).toString()),
            ).single()
            .takeIf { it[0] != null }
            ?.let { (it[0]!!.toLong() - series.low) to (it[1]!!.toLong() - series.low) }

    /** Open time of the first missing candle between saved closes in the requested interval. */
    fun firstInteriorGap(
        series: Series,
        fromMillis: Long,
        untilMillis: Long,
    ): Long? {
        if (fromMillis >= untilMillis) return null
        return db
            .query(
                "SELECT c.id FROM $ROWS_TABLE c WHERE c.id>=CAST(? AS INTEGER) AND c.id<CAST(? AS INTEGER) " +
                    "AND NOT EXISTS (SELECT 1 FROM $ROWS_TABLE n WHERE n.id=c.id+CAST(? AS INTEGER)) ORDER BY c.id LIMIT 1",
                listOf(
                    (series.low + fromMillis).toString(),
                    (series.low + untilMillis).toString(),
                    series.intervalMillis.toString(),
                ),
            ).singleOrNull()
            ?.single()
            ?.let { it.toLong() - series.low }
    }

    /**
     * Removes candles of [series] that closed before [beforeMillis], older than any range shows at its length, but only
     * those whose whole period a saved longer candle of the same source, coin and currency covers. The longest saved
     * candles are never removed, so no high or low is lost.
     */
    fun prune(
        series: Series,
        beforeMillis: Long,
    ) {
        if (beforeMillis <= 0) return
        val low = series.low.toString()
        db.execute(
            "DELETE FROM $ROWS_TABLE WHERE id >= CAST(? AS INTEGER) AND id < CAST(? AS INTEGER) AND EXISTS (" +
                "SELECT 1 FROM $SERIES_TABLE f JOIN $SERIES_TABLE s ON s.source=f.source AND s.coin=f.coin " +
                "AND s.currency=f.currency AND s.interval_millis > f.interval_millis " +
                "JOIN $ROWS_TABLE c ON c.id >= (s.id << ${ProviderPriceStore.TIME_BITS}) + ($ROWS_TABLE.id - CAST(? AS INTEGER)) " +
                "AND c.id <= (s.id << ${ProviderPriceStore.TIME_BITS}) + ($ROWS_TABLE.id - CAST(? AS INTEGER)) " +
                "- f.interval_millis + s.interval_millis " +
                "WHERE f.id=CAST(? AS INTEGER))",
            listOf(
                low,
                (series.low + beforeMillis.coerceAtMost(ProviderPriceStore.MAX_TIME)).toString(),
                low,
                low,
                series.id.toString(),
            ),
        )
    }

    companion object {
        const val SERIES_TABLE = "market_candle_series"
        const val ROWS_TABLE = "market_candles"
    }
}
