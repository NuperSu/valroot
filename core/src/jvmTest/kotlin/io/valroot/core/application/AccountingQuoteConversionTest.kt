package io.valroot.core.application

import io.valroot.core.accounting.HistoricalQuoteRates
import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.MarketRepository
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountingQuoteConversionTest {
    private val day = 86_400_000L
    private val now = 14 * day
    private val usd = AssetId("USD")
    private val eur = AssetId("EUR")
    private val gbp = AssetId("GBP")
    private val account = AccountId("wallet")

    private fun PortfolioApplication.price(
        from: AssetId,
        to: AssetId,
        at: Long,
        value: String,
        observedAt: Long = now,
    ) = prices.recordManual(
        PriceObservation(
            "${from.value}:${to.value}:$at:$observedAt",
            Price(from, to, ExactDecimal.parse(value)),
            null,
            at,
            observedAt,
            true,
        ),
    )

    private fun PortfolioApplication.entry(
        id: String,
        at: Long,
        atoms: String,
        quote: QuoteValue,
        fee: Boolean = false,
    ) {
        val activity = ActivityId(id)
        val event = EventId(id)
        val units = ExactInteger.parse(atoms)
        transactions.saveManualActivity(
            Activity(
                activity,
                at,
                id,
                ActivityKind.OTHER,
                ActivityStatus.CONFIRMED,
                listOf(
                    Movement(
                        event,
                        account,
                        AtomicAmount(BITCOIN_ASSET, units),
                        if (fee) MovementRole.FEE else MovementRole.TRADE_LEG,
                    ),
                ),
                emptySet(),
                null,
                true,
            ),
        )
        val treatment = if (units.sign > 0) Treatment.Acquire(event, quote) else Treatment.Dispose(event, quote, fee)
        accounting.saveTreatments(activity, listOf(treatment))
    }

    @Test
    fun recordedForeignValuesUseExactHistoricalRatesWithoutRewritingEvidence() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            val owner = OwnerId("owner")
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccount(Account(account, owner, "Wallet", AccountKind.WALLET))
            val recordedBasis = QuoteValue(eur, Rational.of("1001") / Rational.of("3"))
            app.entry("purchase", day, "3", recordedBasis)
            app.entry("sale", 7 * day, "-1", QuoteValue(eur, Rational.of("200")))
            app.entry("fee", 8 * day, "-1", QuoteValue(gbp, Rational.ZERO), fee = true)
            // A quote from after the sale cannot value it. The first rate will also be too old for the sale.
            app.price(eur, usd, day, "1.125")
            app.price(eur, usd, 9 * day, "2")
            val incomplete = app.accounting.report()
            assertEquals(listOf(ActivityId("sale")), incomplete.currencyMismatch)
            assertNull(
                incomplete.report.disposals
                    .first()
                    .proceeds,
            )
            assertEquals(
                Rational.ZERO,
                incomplete.report.disposals
                    .last()
                    .proceeds,
            )
            // Inverse quote at the sale gives one euro = $1.25. A late import still has the historical valid date.
            app.price(usd, eur, 7 * day, "0.8")
            val view = app.accounting.report()
            val (sale, fee) = view.report.disposals
            val perUnit = Rational.of("1001") / Rational.of("8") // (€1001/3) × ($9/8 per €) / 3 units.
            assertTrue(view.currencyMismatch.isEmpty())
            assertEquals(Rational.of("250"), sale.proceeds)
            assertEquals(perUnit, sale.basis)
            assertEquals(Rational.of("999") / Rational.of("8"), sale.gain)
            assertEquals(Rational.ZERO - perUnit, fee.gain)
            assertEquals(
                perUnit,
                view.report.lots
                    .single()
                    .basis,
            )
            assertEquals(recordedBasis, (app.accounting.treatments(ActivityId("purchase")).single() as Treatment.Acquire).cost)
            assertEquals(
                QuoteValue(eur, Rational.of("200")),
                (app.accounting.treatments(ActivityId("sale")).single() as Treatment.Dispose).proceeds,
            )
        }
    }

    @Test
    fun bothFreshDollarLegsAreRequiredToConvertARecordedEuroValueToBitcoin() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            // At the first instant both saved legs exist; at the second only one is fresh. Future observed marks
            // are excluded even though their valid timestamp agrees with the requested instant.
            app.price(eur, usd, day, "1.1")
            app.price(BITCOIN_ASSET, usd, day, "50000")
            app.price(eur, usd, 4 * day, "1.05")
            app.price(BITCOIN_ASSET, usd, 4 * day, "60000", observedAt = now + 1)
            val rates = HistoricalQuoteRates(MarketRepository(db), now, app.prices.policy())
            val expected = Rational.of("11") / Rational.of("500000")
            assertEquals(mapOf(day to expected), rates.resolve(eur, BITCOIN_ASSET, listOf(day, 4 * day)))
        }
    }
}
