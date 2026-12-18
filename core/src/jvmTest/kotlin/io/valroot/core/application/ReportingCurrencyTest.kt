package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Price
import io.valroot.core.model.Rational
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ReportingCurrencyTest {
    private val usd = AssetId("USD")
    private val eur = AssetId("EUR")
    private val gbp = AssetId("GBP")
    private val coin = AssetId("fixture-token")
    private val importAt = at("2026-12-16T04:00")

    private fun at(time: String) = Instant.parse("$time:00Z").toEpochMilliseconds()

    @Test
    fun fxUsesHistoricalReferenceDirectionBusinessDayCarryAndKnowledgeCutoff() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { importAt }
            app.assets.ensureDefaults()
            register(app, coin)
            val friday = at("2026-12-11T09:00")
            val saturday = at("2026-12-12T12:00")
            val monday = at("2026-12-14T09:00")
            val tuesday = at("2026-12-15T09:00")
            listOf(friday, saturday, monday, tuesday).forEach { sample -> record(app, coin, usd, "120", sample) }
            val input = "Date,USD,GBP,\n2026-12-14,1.25,0.90,\n2026-12-11,1.20,0.75,\n"
            assertEquals(4, app.prices.importEcbReferenceRates(input))
            assertEquals(4, app.prices.importEcbReferenceRates(input))

            fun value(
                display: AssetId,
                whenAt: Long,
                knownAt: Long = importAt,
            ) = app.assets.unitPrice(coin, display, whenAt, current = false, knownAtMillis = knownAt)?.amount
            assertNull(value(eur, friday), "Do not apply Friday's afternoon rate before publication")
            assertNull(value(eur, saturday, saturday), "The downloaded rates were not yet known")
            assertEquals(Rational.of("100"), value(eur, saturday))
            assertEquals(Rational.of("100"), value(eur, monday))
            assertEquals(Rational.of("96"), value(eur, tuesday))
            assertEquals(Rational.of("75"), value(gbp, monday))
            assertEquals(Rational.fromDecimal(ExactDecimal.parse("86.4")), value(gbp, tuesday))
            val stale = at("2026-12-21T12:00")
            record(app, coin, usd, "120", stale)
            assertNull(value(eur, stale, stale))
            assertFailsWith<IllegalArgumentException> {
                app.prices.importEcbReferenceRates("Date,USD,GBP\n2026-12-15,1.20,0.75\n2026-12-16,garbage,0.70\n")
            }
            assertEquals(listOf(usd), app.prices.automaticCurrencies())
            assertEquals(usd, app.market.overview().currency)
        }
    }

    @Test
    fun btcUsesDifferentSavedPricesAtEachPointAndDoesNotPegUnknownStablecoins() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { importAt }
            app.assets.ensureDefaults()
            register(app, coin)
            val stable = AssetId("coin:usd-coin")
            register(app, stable)
            val one = at("2026-12-11T12:00")
            val two = at("2026-12-15T12:00")
            record(app, BITCOIN_ASSET, usd, "40000", one)
            record(app, BITCOIN_ASSET, usd, "60000", two)
            record(app, coin, usd, "1200", one)
            record(app, coin, usd, "1200", two)
            app.assets.setCurrency(BITCOIN_ASSET)
            val series = app.assets.unitPrices(coin, BITCOIN_ASSET, listOf(one, two), false, importAt)
            assertEquals(Rational.fromDecimal(ExactDecimal.parse("0.03")), series[one]?.amount)
            assertEquals(Rational.fromDecimal(ExactDecimal.parse("0.02")), series[two]?.amount)
            val policy = app.prices.policy()
            val points = app.prices.lookupSeries(coin, BITCOIN_ASSET, listOf(two, one, two), importAt) { policy }
            assertEquals(points[0], points[2])
            assertEquals(PriceStatus.FRESH, points[1].status)
            assertTrue(
                points.all { it.observation?.let { quote -> quote.manual && quote.derived && quote.providerId == null } == true },
                "Derived private overrides stay private",
            )
            assertNull(app.assets.unitPrice(stable, BITCOIN_ASSET, two, false, importAt))
            record(app, stable, usd, "0.94", two)
            assertEquals(
                Rational.fromDecimal(ExactDecimal.parse("0.94")) / Rational.of("60000"),
                app.assets.unitPrice(stable, BITCOIN_ASSET, two, false, importAt)?.amount,
            )
            assertEquals(BITCOIN_ASSET, app.snapshot().currency)
            assertEquals(usd, app.market.overview().currency)
        }
    }

    private fun register(
        app: PortfolioApplication,
        asset: AssetId,
    ) {
        app.assets.register(
            AssetDefinition(asset, AssetIdentity(AssetKind.CUSTOM, null, asset.value)),
            AssetMetadata(asset.value, asset.value, 0, 0),
        )
    }

    private fun record(
        app: PortfolioApplication,
        asset: AssetId,
        quote: AssetId,
        value: String,
        time: Long,
    ) {
        app.prices.recordManual(
            PriceObservation("${asset.value}:$time", Price(asset, quote, ExactDecimal.parse(value)), null, time, time, true),
        )
    }
}
