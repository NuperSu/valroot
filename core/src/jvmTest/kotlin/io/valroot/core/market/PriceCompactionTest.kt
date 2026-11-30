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
 * Overlapping price downloads are thinned to one price per hour, and per day further back, without changing which
 * source or period a lookup resolves to.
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
                val bucket = if (was.validAtMillis >= now - 90 * DAY) HOUR else DAY
                assertEquals(was.validAtMillis / bucket, got.validAtMillis / bucket, "period at ${instants[i]}")
            }

            // Recent prices stay as saved, the manual one and its whole day stay, and no other older hour or day keeps two.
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
                        "valid_at - valid_at % CASE WHEN valid_at >= CAST(? AS INTEGER) THEN 3600000 ELSE 86400000 END AS b " +
                        "FROM $SAVED_PRICES WHERE manual=0 AND valid_at < CAST(? AS INTEGER) AND valid_at / 86400000 <> 3 " +
                        "GROUP BY provider, b HAVING COUNT(*) > 1)",
                    listOf((now - 90 * DAY).toString(), (now - 2 * DAY).toString()),
                )
            assertEquals("0", shared.single().single())
            assertEquals(0, market.compactProviderPrices(now))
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
