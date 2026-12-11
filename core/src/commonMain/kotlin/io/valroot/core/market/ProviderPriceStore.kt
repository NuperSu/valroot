package io.valroot.core.market

import io.valroot.core.model.AssetId
import io.valroot.core.model.ProviderId
import io.valroot.core.storage.SqliteDatabase

/**
 * Provider prices, stored compactly. Each series is one provider's prices of one coin in one quote currency; assets
 * priced by the same coin share it ([share]). A point's row ID packs its series and market time
 * (`series << 43 | valid_at`), so points stay in series and time order without a second index, and a lookup is one
 * range seek. Each series keeps one price per market time: a changed price replaces the earlier one.
 *
 * Manual prices stay in `market_prices`, with their withdrawals. Provider rows found there, from older databases and
 * backups, are moved here when the store opens.
 */
internal class ProviderPriceStore(
    private val db: SqliteDatabase,
) {
    /** A series' ID and its key: the asset it was created for, or a shared coin key. */
    class Series(
        val id: Long,
        val key: String,
    ) {
        val low: Long get() = id shl TIME_BITS
    }

    /** One saved point, kept as text until a lookup selects it. */
    class Point(
        val validAt: Long,
        val observedAt: Long,
        val value: String,
    )

    /**
     * Creates the tables (in the caller's transaction) and moves provider rows left in `market_prices`. Returns whether
     * rows were moved.
     */
    fun open(): Boolean {
        db.execute(
            "CREATE TABLE IF NOT EXISTS price_series (id INTEGER PRIMARY KEY, provider TEXT NOT NULL, quote TEXT NOT NULL, " +
                "key TEXT NOT NULL, UNIQUE(provider, quote, key))",
        )
        db.execute(
            "CREATE TABLE IF NOT EXISTS price_series_assets (asset TEXT NOT NULL REFERENCES market_assets(id), " +
                "quote TEXT NOT NULL REFERENCES market_assets(id), provider TEXT NOT NULL, " +
                "series INTEGER NOT NULL REFERENCES price_series(id), PRIMARY KEY(asset, quote, provider))",
        )
        db.execute("CREATE TABLE IF NOT EXISTS price_points (id INTEGER PRIMARY KEY, observed_at INTEGER NOT NULL, value TEXT NOT NULL)")
        if (db.query("PRAGMA table_info(price_points)").none { it[1] == "confirmed_at" }) {
            db.execute("ALTER TABLE price_points ADD COLUMN confirmed_at INTEGER")
        }
        if (db.query("SELECT 1 FROM market_prices WHERE manual=0 LIMIT 1").isEmpty()) return false
        db.execute(
            "INSERT OR IGNORE INTO price_series (provider, quote, key) " +
                "SELECT DISTINCT provider, quote_asset, base_asset FROM market_prices WHERE manual=0",
        )
        db.execute(
            "INSERT OR IGNORE INTO price_series_assets (asset, quote, provider, series) " +
                "SELECT DISTINCT p.base_asset, p.quote_asset, p.provider, s.id FROM market_prices p JOIN price_series s " +
                "ON s.provider=p.provider AND s.quote=p.quote_asset AND s.key=p.base_asset WHERE p.manual=0",
        )
        // Of several rows at one market time, the latest recorded correction is kept, as lookups chose before.
        db.execute(
            "INSERT INTO price_points (id, observed_at, value) " +
                "SELECT (m.series << $TIME_BITS) + r.valid_at, r.observed_at, r.value FROM (SELECT base_asset, quote_asset, " +
                "provider, valid_at, observed_at, value, ROW_NUMBER() OVER (PARTITION BY base_asset, quote_asset, provider, " +
                "valid_at ORDER BY observed_at DESC, revision DESC, id ASC) AS n FROM market_prices WHERE manual=0 " +
                "AND valid_at >= 0 AND valid_at < $MAX_TIME) AS r JOIN price_series_assets m ON m.asset=r.base_asset " +
                "AND m.quote=r.quote_asset AND m.provider=r.provider WHERE r.n=1 " +
                "ON CONFLICT(id) DO UPDATE SET observed_at=excluded.observed_at, value=excluded.value, confirmed_at=NULL " +
                "WHERE excluded.observed_at >= COALESCE(price_points.confirmed_at,price_points.observed_at)",
        )
        db.execute("DELETE FROM market_prices WHERE manual=0")
        return true
    }

    fun series(
        asset: AssetId,
        quote: AssetId,
        provider: ProviderId,
    ): Series? =
        db
            .query(
                "SELECT s.id, s.key FROM price_series_assets m JOIN price_series s ON s.id=m.series " +
                    "WHERE m.asset=? AND m.quote=? AND m.provider=?",
                listOf(asset.value, quote.value, provider.value),
            ).singleOrNull()
            ?.let { Series(it[0]!!.toLong(), it[1]!!) }

    private fun seriesOrCreate(
        asset: AssetId,
        quote: AssetId,
        provider: ProviderId,
    ): Series =
        series(asset, quote, provider) ?: run {
            val id = seriesId(provider, quote, asset.value)
            db.execute(
                "INSERT INTO price_series_assets (asset, quote, provider, series) VALUES (?, ?, ?, CAST(? AS INTEGER))",
                listOf(asset.value, quote.value, provider.value, id.toString()),
            )
            Series(id, asset.value)
        }

    /** The series of [key], created when new. */
    private fun seriesId(
        provider: ProviderId,
        quote: AssetId,
        key: String,
    ): Long {
        db.execute("INSERT OR IGNORE INTO price_series (provider, quote, key) VALUES (?, ?, ?)", listOf(provider.value, quote.value, key))
        val id =
            db
                .query("SELECT id FROM price_series WHERE provider=? AND quote=? AND key=?", listOf(provider.value, quote.value, key))
                .single()
                .single()!!
                .toLong()
        check(id in 1 until (1L shl SERIES_BITS)) { "Too many price series" }
        return id
    }

    /**
     * Saves [observation] in its asset's series and returns whether anything changed: a new market time adds a point, a
     * different price at a saved time replaces it unless it predates the latest confirmation. An equal price advances
     * that confirmation without changing the point's visibility or reporting a price change.
     */
    fun record(observation: PriceObservation): Boolean {
        val provider = requireNotNull(observation.providerId) { "Provider observation required" }
        val at = observation.validAtMillis
        require(at in 0 until MAX_TIME) { "Price time out of range" }
        val series = seriesOrCreate(observation.price.baseAssetId, observation.price.quoteAssetId, provider)
        val id = (series.low + at).toString()
        val value = observation.price.value.toString()
        db.execute(
            "INSERT INTO price_points (id, observed_at, value) VALUES (CAST(? AS INTEGER), CAST(? AS INTEGER), ?) " +
                "ON CONFLICT(id) DO UPDATE SET observed_at=excluded.observed_at, value=excluded.value, confirmed_at=NULL " +
                "WHERE excluded.value <> price_points.value AND excluded.observed_at >= COALESCE(price_points.confirmed_at, price_points.observed_at)",
            listOf(id, observation.observedAtMillis.toString(), value),
        )
        val changed = db.query("SELECT changes()").single().single() != "0"
        if (!changed) {
            db.execute(
                "UPDATE price_points SET confirmed_at=CAST(? AS INTEGER) WHERE id=CAST(? AS INTEGER) AND value=? " +
                    "AND COALESCE(confirmed_at, observed_at) < CAST(? AS INTEGER)",
                listOf(observation.observedAtMillis.toString(), id, value, observation.observedAtMillis.toString()),
            )
        }
        return changed
    }

    /**
     * Makes [assets] share the series of [key] for [provider] and [quote], so a coin linked to several assets keeps one
     * price history. An asset's own series (created for it alone) is merged in; a series shared with others is left to
     * them.
     */
    fun share(
        provider: ProviderId,
        quote: AssetId,
        key: String,
        assets: Collection<AssetId>,
    ) {
        if (assets.isEmpty()) return
        val target = seriesId(provider, quote, key)
        assets.forEach { asset ->
            val current = series(asset, quote, provider)
            if (current?.id == target) return@forEach
            if (current != null) {
                val users =
                    db
                        .query("SELECT COUNT(*) FROM price_series_assets WHERE series=CAST(? AS INTEGER)", listOf(current.id.toString()))
                        .single()
                        .single()!!
                        .toLong()
                if (users == 1L && current.key == asset.value) {
                    // The asset's own prices join the shared series; where both have a time, the later observation stays.
                    db.execute(
                        "INSERT INTO price_points (id, observed_at, value, confirmed_at) " +
                            "SELECT CAST(? AS INTEGER) + (id - CAST(? AS INTEGER)), observed_at, value, confirmed_at FROM price_points " +
                            "WHERE id >= CAST(? AS INTEGER) AND id < CAST(? AS INTEGER) AND true " +
                            "ON CONFLICT(id) DO UPDATE SET observed_at=CASE WHEN excluded.value=price_points.value " +
                            "THEN MIN(excluded.observed_at,price_points.observed_at) ELSE excluded.observed_at END, " +
                            "value=excluded.value, confirmed_at=COALESCE(excluded.confirmed_at,excluded.observed_at) " +
                            "WHERE COALESCE(excluded.confirmed_at,excluded.observed_at) > COALESCE(price_points.confirmed_at,price_points.observed_at)",
                        listOf(
                            (target shl TIME_BITS).toString(),
                            current.low.toString(),
                            current.low.toString(),
                            (current.low + MAX_TIME).toString(),
                        ),
                    )
                }
                db.execute(
                    "UPDATE price_series_assets SET series=CAST(? AS INTEGER) WHERE asset=? AND quote=? AND provider=?",
                    listOf(target.toString(), asset.value, quote.value, provider.value),
                )
                // A series no asset uses any more goes, with its points.
                if (users == 1L) {
                    db.execute(
                        "DELETE FROM price_points WHERE id >= CAST(? AS INTEGER) AND id < CAST(? AS INTEGER)",
                        listOf(current.low.toString(), (current.low + MAX_TIME).toString()),
                    )
                    db.execute("DELETE FROM price_series WHERE id=CAST(? AS INTEGER)", listOf(current.id.toString()))
                }
            } else {
                db.execute(
                    "INSERT INTO price_series_assets (asset, quote, provider, series) VALUES (?, ?, ?, CAST(? AS INTEGER))",
                    listOf(asset.value, quote.value, provider.value, target.toString()),
                )
            }
        }
    }

    /** The newest point of [series] valid at [atMillis] and known at [knownAtMillis]. */
    fun latest(
        series: Series,
        atMillis: Long,
        knownAtMillis: Long,
    ): Point? {
        if (atMillis < 0) return null
        return db
            .query(
                "SELECT id, observed_at, value FROM price_points WHERE id >= CAST(? AS INTEGER) AND id <= CAST(? AS INTEGER) " +
                    "AND observed_at <= CAST(? AS INTEGER) ORDER BY id DESC LIMIT 1",
                listOf(series.low.toString(), (series.low + atMillis.coerceAtMost(MAX_TIME - 1)).toString(), knownAtMillis.toString()),
            ).singleOrNull()
            ?.let(::point)
    }

    /** [latest] at each of [times], resolved by SQLite. */
    fun latestPerInstant(
        series: Series,
        times: List<Long>,
        knownAtMillis: Long,
    ): Map<Long, Point> {
        val found = mutableMapOf<Long, Point>()
        times.filter { it >= 0 }.distinct().chunked(400).forEach { chunk ->
            val instants = chunk.joinToString(",") { "(CAST(? AS INTEGER))" }
            db
                .query(
                    "WITH t(at) AS (VALUES $instants) SELECT t.at, p.id, p.observed_at, p.value FROM t JOIN price_points p " +
                        "ON p.id = (SELECT q.id FROM price_points q WHERE q.id >= CAST(? AS INTEGER) " +
                        "AND q.id <= CAST(? AS INTEGER) + MIN(t.at, ${MAX_TIME - 1}) AND q.observed_at <= CAST(? AS INTEGER) " +
                        "ORDER BY q.id DESC LIMIT 1)",
                    chunk.map { it.toString() } + listOf(series.low.toString(), series.low.toString(), knownAtMillis.toString()),
                ).forEach { row -> found[row[0]!!.toLong()] = point(row.drop(1)) }
        }
        return found
    }

    /** Points of [series] valid in [low]..[high] and known at [knownAtMillis]. */
    fun window(
        series: Series,
        low: Long,
        high: Long,
        knownAtMillis: Long,
    ): List<Point> {
        val (from, to) = bounds(series, low, high) ?: return emptyList()
        return db
            .query(
                "SELECT id, observed_at, value FROM price_points WHERE id >= CAST(? AS INTEGER) AND id <= CAST(? AS INTEGER) " +
                    "AND observed_at <= CAST(? AS INTEGER)",
                listOf(from.toString(), to.toString(), knownAtMillis.toString()),
            ).map(::point)
    }

    /** How many points of [series] are valid in [low]..[high]. */
    fun count(
        series: Series,
        low: Long,
        high: Long,
    ): Long {
        val (from, to) = bounds(series, low, high) ?: return 0
        return db
            .query(
                "SELECT COUNT(*) FROM price_points WHERE id >= CAST(? AS INTEGER) AND id <= CAST(? AS INTEGER)",
                listOf(from.toString(), to.toString()),
            ).single()
            .single()!!
            .toLong()
    }

    /** Whether [series] has a point known at [knownAtMillis] that is valid before [beforeMillis]. */
    fun hasBefore(
        series: Series,
        beforeMillis: Long,
        knownAtMillis: Long,
    ): Boolean =
        beforeMillis > 0 &&
            db
                .query(
                    "SELECT 1 FROM price_points WHERE id >= CAST(? AS INTEGER) AND id < CAST(? AS INTEGER) " +
                        "AND observed_at <= CAST(? AS INTEGER) LIMIT 1",
                    listOf(
                        series.low.toString(),
                        (series.low + beforeMillis.coerceAtMost(MAX_TIME)).toString(),
                        knownAtMillis.toString(),
                    ),
                ).isNotEmpty()

    /**
     * Thins points as [MarketRepository.compactProviderPrices] documents: before [recentFrom], the earliest point per
     * series in each hour from [hourlyFrom], in each four-hour UTC period from [fourHourlyFrom], and in each UTC day
     * before that, with the bucket's lowest and highest points (the earliest of equal ones), so a dip or spike a sample
     * caught stays on charts. A bucket's last point also stays when the next point comes more than [maxAgeMillis] after
     * the bucket's first, so an instant before the next point still has a price as fresh as lookups accept. Nothing goes
     * in a bucket where an asset of the series has a manual price. Whole buckets intersecting the freshness window plus
     * two finer periods before either detail cutoff stay intact. Returns how many points were removed.
     */
    fun compact(
        hourlyFrom: Long,
        fourHourlyFrom: Long,
        recentFrom: Long,
        maxAgeMillis: Long,
    ): Int {
        db.execute(
            "DELETE FROM price_points WHERE id IN (" +
                "WITH points AS (SELECT id, id >> $TIME_BITS AS series, id & ${MAX_TIME - 1} AS at, " +
                "CAST(value AS REAL) AS price FROM price_points), " +
                "spans AS (SELECT *, CASE WHEN at >= CAST(? AS INTEGER) THEN $PRICE_HOUR_MILLIS " +
                "WHEN at >= CAST(? AS INTEGER) THEN $PRICE_FOUR_HOURS_MILLIS ELSE $PRICE_DAY_MILLIS END AS span FROM points), " +
                "buckets AS (SELECT *, at - at % span AS bucket FROM spans), " +
                "ranked AS (SELECT id, series, at, bucket, span, " +
                "ROW_NUMBER() OVER (PARTITION BY series, span, bucket ORDER BY at) AS n, " +
                "ROW_NUMBER() OVER (PARTITION BY series, span, bucket ORDER BY at DESC) AS back, " +
                "ROW_NUMBER() OVER (PARTITION BY series, span, bucket ORDER BY price, at) AS lowest, " +
                "ROW_NUMBER() OVER (PARTITION BY series, span, bucket ORDER BY price DESC, at) AS highest, " +
                "MIN(at) OVER (PARTITION BY series, span, bucket) AS first_at, " +
                "LEAD(at) OVER (PARTITION BY series ORDER BY at) AS next_at FROM buckets) " +
                "SELECT id FROM ranked r WHERE at < CAST(? AS INTEGER) AND n > 1 AND lowest > 1 AND highest > 1 " +
                "AND NOT (back = 1 AND (next_at IS NULL OR next_at - first_at > CAST(? AS INTEGER))) " +
                "AND NOT (r.bucket < CAST(? AS INTEGER) AND r.bucket + r.span > CAST(? AS INTEGER)) " +
                "AND NOT (r.bucket < CAST(? AS INTEGER) AND r.bucket + r.span > CAST(? AS INTEGER)) " +
                "AND NOT EXISTS (SELECT 1 FROM price_series_assets m JOIN market_prices p " +
                "ON p.base_asset=m.asset AND p.quote_asset=m.quote AND p.manual=1 WHERE m.series=r.series " +
                "AND p.valid_at >= r.bucket AND p.valid_at < r.bucket + r.span))",
            listOf(
                hourlyFrom.toString(),
                fourHourlyFrom.toString(),
                recentFrom.toString(),
                maxAgeMillis.toString(),
                hourlyFrom.toString(),
                (hourlyFrom - maxAgeMillis - 2 * PRICE_HOUR_MILLIS).toString(),
                fourHourlyFrom.toString(),
                (fourHourlyFrom - maxAgeMillis - 2 * PRICE_FOUR_HOURS_MILLIS).toString(),
            ),
        )
        return db
            .query("SELECT changes()")
            .single()
            .single()!!
            .toInt()
    }

    /** Assets with a series in [quote] that holds a point valid at [atMillis] and known at [knownAtMillis]. */
    fun pricedAssetsSql(): String =
        "EXISTS (SELECT 1 FROM price_series_assets m JOIN price_points p ON p.id >= (m.series << $TIME_BITS) " +
            "AND p.id <= (m.series << $TIME_BITS) + MIN(CAST(? AS INTEGER), ${MAX_TIME - 1}) " +
            "WHERE m.asset=a.id AND m.quote=? AND p.observed_at <= CAST(? AS INTEGER))"

    /** Whether the asset `a.id` has any provider point in a quote bound as the one parameter. */
    fun anyPriceSql(): String =
        "EXISTS (SELECT 1 FROM price_series_assets m JOIN price_points p ON p.id >= (m.series << $TIME_BITS) " +
            "AND p.id < (m.series + 1) << $TIME_BITS WHERE m.asset=a.id AND m.quote=?)"

    /** An observation for [point] of [series], with an ID naming its provider, key, quote and market time. */
    fun observation(
        series: Series,
        provider: ProviderId,
        base: AssetId,
        quote: AssetId,
        point: Point,
    ) = PriceObservation(
        "${provider.value}:${series.key}:${quote.value}:${point.validAt}",
        io.valroot.core.model
            .Price(
                base,
                quote,
                io.valroot.core.model.ExactDecimal
                    .parse(point.value),
            ),
        provider,
        point.validAt,
        point.observedAt,
    )

    private fun bounds(
        series: Series,
        low: Long,
        high: Long,
    ): Pair<Long, Long>? {
        val from = low.coerceAtLeast(0)
        val to = high.coerceAtMost(MAX_TIME - 1)
        return if (from > to) null else (series.low + from) to (series.low + to)
    }

    private fun point(row: List<String?>): Point = Point(row[0]!!.toLong() and (MAX_TIME - 1), row[1]!!.toLong(), row[2]!!)

    companion object {
        /** Market times in milliseconds below 2^43 (the year 2248) fit beside a series number. */
        const val TIME_BITS = 43
        const val SERIES_BITS = 63 - TIME_BITS
        const val MAX_TIME = 1L shl TIME_BITS
    }
}
