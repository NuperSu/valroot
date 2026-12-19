package io.valroot.ui

import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.model.AssetId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class ActivityReportingTest {
    @Test
    fun transactionValuesUseTheReportingQuoteAndPaymentFilter() {
        BundledSqliteDatabase(":memory:").use { db ->
            val now = Instant.parse("2026-12-16T04:00:00Z").toEpochMilliseconds()
            val app = PortfolioApplication(db) { now }
            app.demo.seed()

            fun timeline(type: String = "All") = transactionTimeline(app, app.snapshot(), ActivityFilter(asset = BITCOIN_ASSET), type)

            fun deposit() = timeline().cards.single { it.id == "demo-deposit" }
            assertEquals("$81,250.00", deposit().worthNow)
            assertEquals("demo-payment", timeline("Payment").cards.single().id)
            assertEquals("Payment", timeline("Payment").cards.single().kind)
            app.assets.setCurrency(AssetId("EUR"))
            assertEquals("—", deposit().worthNow)
            assertEquals("—", deposit().worthThen)
            app.prices.importEcbReferenceRates("Date,USD,GBP\n2026-12-15,1.25,0.90\n")
            assertEquals("€65,000.00", deposit().worthNow)
            assertEquals("€65,000.00", deposit().worthThen)
            app.assets.setCurrency(AssetId("GBP"))
            assertEquals("£58,500.00", deposit().worthNow)
            app.assets.setCurrency(BITCOIN_ASSET)
            assertEquals("₿1.25000000", deposit().worthNow)
            assertEquals("₿1.25000000", deposit().worthThen)
        }
    }

    @Test
    fun privatePricesAreMaskedInSavedMarketsAndFavorites() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.demo.seed()
            val data = app.snapshot()
            val state = marketMainState(null, data.marketCoins, setOf(BITCOIN_ASSET), 0, data.valuations, amountsHidden = true)
            assertEquals(HIDDEN_AMOUNT, state.topCoins.single().price)
            assertEquals(HIDDEN_AMOUNT, state.favorites.single().price)
            val quote = data.marketCoins.single().price
            assertEquals("$65,000.00", quote.displayQuote(false))
        }
    }
}
