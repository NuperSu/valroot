package io.valroot.core.market

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Overlapping price downloads are thinned to one price per hour, per four hours and per day further back, without
 * changing which source or period a lookup resolves to.
 */
class PriceCompactionTest {
    private val btc = AssetId("btc")
    private val usd = AssetId("usd")
    private val primary = ProviderId("primary")
    private val fallback = ProviderId("fallback")
    private val policy = PricePolicy(listOf(primary, fallback), DAY, preferLatest = true, preferSource = true)
    private val now = 130 * DAY + 5 * HOUR

    @Test fun thinnedHistoryResolvesEveryInstantToTheSameSourceAndPeriod() {
        BundledSqliteDatabase(":memory:").use { db ->
            PortfolioApplication(db) { now }
            val market = MarketRepository(db)
            register(market)
            record(market)
            val instants = (0 until 130 * 12).map { it * 2 * HOUR + 7 * MINUTE }
            val before = market.lookupSeries(btc, usd, instants, now, { policy })
            val rows = count(db)

            val removed = market.compactProviderPrices(now)

            assertTrue(removed > rows / 2, "removed $removed of $rows")
            assertEquals(rows - removed, count(db))
            val after = market.lookupSeries(btc, usd, instants, now, { policy })
            instants.indices.forEach { i ->
                val was = before[i].observation!!
                val got = after[i].observation!!
                assertEquals(before[i].status, after[i].status, "status at ${instants[i]}")
                assertEquals(was.providerId, got.providerId, "source at ${instants[i]}")
                val bucket =
                    when {
                        was.validAtMillis >= now - 7 * DAY -> HOUR
                        was.validAtMillis >= now - 90 * DAY -> 4 * HOUR
                        else -> DAY
                    }
                assertEquals(was.validAtMillis / bucket, got.validAtMillis / bucket, "period at ${instants[i]}")
            }

            // Recent prices, manual-price buckets and cutoff guard bands stay intact; ordinary buckets are thinned.
            fun rows(
                where: String,
                vararg arguments: Long,
            ) = db
                .query("SELECT COUNT(*) FROM $SAVED_PRICES WHERE $where", arguments.map { it.toString() })
                .single()
                .single()!!
                .toInt()
            assertEquals((2 * DAY / (10 * MINUTE)).toInt(), rows("provider='primary' AND valid_at >= CAST(? AS INTEGER)", now - 2 * DAY))
            assertEquals(1, rows("manual=1"))
            assertEquals(
                2 * 2 * 24,
                rows("manual=0 AND valid_at >= CAST(? AS INTEGER) AND valid_at < CAST(? AS INTEGER)", 3 * DAY, 4 * DAY),
            )
            val shared =
                db.query(
                    "SELECT COUNT(*) FROM (SELECT provider, " +
                        "valid_at - valid_at % CASE WHEN valid_at >= CAST(? AS INTEGER) THEN 3600000 " +
                        "WHEN valid_at >= CAST(? AS INTEGER) THEN 14400000 ELSE 86400000 END AS b " +
                        "FROM $SAVED_PRICES WHERE manual=0 AND valid_at < CAST(? AS INTEGER) AND valid_at / 86400000 <> 3 " +
                        "GROUP BY provider, b HAVING COUNT(*) > 2 " +
                        "AND NOT (b < ${now - 7 * DAY} AND b + 4 * 3600000 > ${now - 7 * DAY - DAY - 2 * HOUR}) " +
                        "AND NOT (b < ${now - 90 * DAY} AND b + 86400000 > ${now - 90 * DAY - DAY - 8 * HOUR}))",
                    listOf((now - 7 * DAY).toString(), (now - 90 * DAY).toString(), (now - 2 * DAY).toString()),
                )
            assertEquals("0", shared.single().single())
            assertEquals(0, market.compactProviderPrices(now))
        }
    }

    /** A day's last price bridges to the next day's first: an instant between them must not lose its fresh price. */
    @Test fun aDaysLastPriceStaysWhenTheNextDayStartsLate() {
        BundledSqliteDatabase(":memory:").use { db ->
            PortfolioApplication(db) { now }
            val market = MarketRepository(db)
            register(market)
            val day = 10 * DAY
            market.recordChangedProviderPrices(
                listOf(
                    observation(primary, day + 10 * MINUTE, "100"),
                    observation(primary, day + 23 * HOUR + 50 * MINUTE, "101"),
                    observation(primary, day + DAY + HOUR, "102"),
                ),
            )
            val at = day + DAY + 30 * MINUTE
            val dailyPolicy = PricePolicy(listOf(primary), HISTORY_PRICE_MAX_AGE_MILLIS)
            assertEquals(PriceStatus.FRESH, market.lookup(btc, usd, at, now, dailyPolicy).status)
            market.compactProviderPrices(now)
            val after = market.lookup(btc, usd, at, now, dailyPolicy)
            assertEquals(PriceStatus.FRESH, after.status)
            assertEquals(
                "101",
                after.observation!!
                    .price.value
                    .toString(),
            )
        }
    }

    /** A dip or spike a sample caught stays after thinning, in four-hour periods and in days; ordinary samples go. */
    @Test fun eachPeriodKeepsItsLowestAndHighestPrices() {
        BundledSqliteDatabase(":memory:").use { db ->
            PortfolioApplication(db) { now }
            val market = MarketRepository(db)
            register(market)
            val fourHourly = now - 30 * DAY - now % DAY
            val daily = 10 * DAY

            fun hourly(start: Long) = (0 until 24).map { observation(primary, start + it * HOUR, "100") }
            market.recordChangedProviderPrices(
                hourly(fourHourly).toMutableList().apply {
                    this[1] = observation(primary, fourHourly + HOUR, "80")
                    this[2] = observation(primary, fourHourly + 2 * HOUR, "120")
                } +
                    hourly(daily).toMutableList().apply {
                        this[13] = observation(primary, daily + 13 * HOUR, "60")
                        this[20] = observation(primary, daily + 20 * HOUR, "150")
                    },
            )
            market.compactProviderPrices(now)

            fun kept(
                from: Long,
                to: Long,
            ) = db
                .query(
                    "SELECT valid_at, value FROM $SAVED_PRICES WHERE valid_at >= CAST(? AS INTEGER) AND valid_at < CAST(? AS INTEGER) " +
                        "ORDER BY valid_at",
                    listOf(from.toString(), to.toString()),
                ).map { it[0]!!.toLong() - from to it[1] }
            assertEquals(listOf(0L to "100", HOUR to "80", 2 * HOUR to "120"), kept(fourHourly, fourHourly + 4 * HOUR))
            assertEquals(listOf(0L to "100"), kept(fourHourly + 4 * HOUR, fourHourly + 8 * HOUR))
            // No price follows the day within a day, so its last one also stays to bridge the gap.
            assertEquals(listOf(0L to "100", 13 * HOUR to "60", 20 * HOUR to "150", 23 * HOUR to "100"), kept(daily, daily + DAY))
        }
    }

    /** Irregular times: every instant keeps its status and source after thinning. */
    @Test fun irregularPricesKeepEveryInstantsStatus() {
        BundledSqliteDatabase(":memory:").use { db ->
            PortfolioApplication(db) { now }
            val market = MarketRepository(db)
            register(market)
            val random = kotlin.random.Random(7)
            var at = 0L
            val points = mutableListOf<PriceObservation>()
            while (at < now - 3 * DAY) {
                // Gaps from a minute to 30 hours, so some days have no price and others end late.
                at += MINUTE + random.nextLong(30 * HOUR)
                points += observation(if (random.nextInt(4) == 0) fallback else primary, at, "${1000 + points.size}")
            }
            market.recordChangedProviderPrices(points)
            val instants = (0 until 4000).map { random.nextLong(now - 3 * DAY) }
            val policy = PricePolicy(listOf(primary, fallback), HISTORY_PRICE_MAX_AGE_MILLIS, preferLatest = true, preferSource = true)
            val before = market.lookupSeries(btc, usd, instants, now, { policy })
            assertTrue(market.compactProviderPrices(now) > 0)
            val after = market.lookupSeries(btc, usd, instants, now, { policy })
            instants.indices.forEach { i ->
                assertEquals(before[i].status, after[i].status, "status at ${instants[i]}")
                assertEquals(before[i].observation?.providerId, after[i].observation?.providerId, "source at ${instants[i]}")
            }
        }
    }

    /** Fine-period lookups may reach a preferred quote in a coarse bucket just before either cutoff. */
    @Test fun detailCutoffsPreservePreferredSourceForSingleAndBulkLookups() {
        for ((age, finer, coarse) in listOf(Triple(7 * DAY, HOUR, 4 * HOUR), Triple(90 * DAY, 4 * HOUR, DAY))) {
            // An unaligned cutoff also exercises buckets straddling two detail widths with the same start.
            val compactionNow = now + 37 * MINUTE
            val cutoff = compactionNow - age
            val bucket = (cutoff - 20 * MINUTE).floorDiv(coarse) * coarse
            val preferredAt = cutoff - 20 * MINUTE
            val queryAt = cutoff + finer
            BundledSqliteDatabase(":memory:").use { db ->
                PortfolioApplication(db) { compactionNow }
                val market = MarketRepository(db)
                register(market)
                market.recordChangedProviderPrices(
                    listOf(
                        observation(primary, bucket, "100"),
                        observation(primary, bucket + 10 * MINUTE, "110"),
                        observation(primary, preferredAt, "105"),
                        observation(primary, cutoff + 2 * finer, "108"),
                        observation(fallback, cutoff + finer - 10 * MINUTE, "130"),
                    ),
                )
                val before = market.lookup(btc, usd, queryAt, compactionNow, policy)
                assertEquals(primary, before.observation!!.providerId)
                assertEquals(
                    "105",
                    before.observation!!
                        .price.value
                        .toString(),
                )
                val bulkBefore = market.lookupSeries(btc, usd, listOf(queryAt), compactionNow, { policy })
                market.compactProviderPrices(compactionNow)
                assertEquals(before, market.lookup(btc, usd, queryAt, compactionNow, policy), "single at $age")
                assertEquals(bulkBefore, market.lookupSeries(btc, usd, listOf(queryAt), compactionNow, { policy }), "bulk at $age")
            }
        }
    }

    @Test fun thinningRunsAtMostOnceADay() {
        var clock = now
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { clock }
            val market = MarketRepository(db)
            register(market)
            record(market)
            assertTrue(app.market.compactPriceHistory() > 0)
            record(market)
            assertEquals(0, app.market.compactPriceHistory())
            clock += DAY
            assertTrue(app.market.compactPriceHistory() > 0)
        }
    }

    /** Two overlapping hourly downloads per source, one on the hour and one at 47 minutes past, and a manual price. */
    private fun record(market: MarketRepository) {
        val points =
            listOf(primary, fallback).flatMap { provider ->
                listOf(0L, 47 * MINUTE).flatMap { offset ->
                    (0 until 130 * 24 - 48).map { hour -> observation(provider, hour * HOUR + offset, "${10_000 + hour}") }
                }
            } + (0 until 2 * DAY / (10 * MINUTE)).map { observation(primary, now - 2 * DAY + it * 10 * MINUTE, "20000") }
        market.recordChangedProviderPrices(points)
        market.recordPrice(PriceObservation("manual", Price(btc, usd, ExactDecimal.parse("1")), null, 3 * DAY + 5 * HOUR, 0, true))
    }

    private fun observation(
        provider: ProviderId,
        at: Long,
        value: String,
    ) = PriceObservation("${provider.value}:$at", Price(btc, usd, ExactDecimal.parse(value)), provider, at, at + MINUTE)

    private fun count(db: BundledSqliteDatabase) =
        db
            .query("SELECT COUNT(*) FROM $SAVED_PRICES")
            .single()
            .single()!!
            .toInt()

    private fun register(market: MarketRepository) {
        market.registerAsset(AssetDefinition(btc, AssetIdentity(AssetKind.CUSTOM, null, "btc")), AssetMetadata("BTC", "Bitcoin", 8, 0))
        market.registerAsset(AssetDefinition(usd, AssetIdentity(AssetKind.FIAT, null, "usd")), AssetMetadata("USD", "Dollar", 2, 0))
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
    }
}
