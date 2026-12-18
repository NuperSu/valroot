package io.valroot.core.accounting

import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import kotlin.test.Test
import kotlin.test.assertEquals

class AverageCostReplayTest {
    @Test
    fun manyOpenLotsAndSmallSalesRetainExactPoolTotals() {
        val account = AccountId("account")
        val asset = AssetId("asset")
        val quote = AssetId("quote")
        val owners = mapOf(account to OwnerId("owner"))
        val actions =
            buildList {
                repeat(4_000) { index ->
                    add(
                        AccountingAction.Acquisition(
                            ActivityId("buy-$index"),
                            index.toLong(),
                            "0",
                            account,
                            asset,
                            ExactInteger.parse("2"),
                            QuoteValue(quote, Rational.of(if (index % 2 == 0) "2" else "6")),
                        ),
                    )
                }
                repeat(4_000) { index ->
                    add(
                        AccountingAction.Disposal(
                            ActivityId("sell-$index"),
                            4_000L + index,
                            "0",
                            account,
                            asset,
                            ExactInteger.parse("1"),
                            QuoteValue(quote, Rational.of("3")),
                        ),
                    )
                }
            }
        for (method in CostBasisMethod.entries) {
            val start = System.nanoTime()
            val report = FifoAccounting.calculate(actions, owners, quote, method = method)
            println("Accounting 4000 acquisitions + 4000 disposals $method: ${(System.nanoTime() - start) / 1_000_000} ms")
            assertEquals(2_000, report.lots.size)
            val highestFirst = method == CostBasisMethod.HIFO
            assertEquals(
                Rational.of(if (highestFirst) "12000" else "8000"),
                report.disposals.fold(Rational.ZERO) { sum, disposal -> sum + disposal.basis!! },
            )
            assertEquals(
                Rational.of(if (highestFirst) "4000" else "8000"),
                report.lots.fold(Rational.ZERO) { sum, lot -> sum + lot.basis!! },
            )
            if (method == CostBasisMethod.AVERAGE) {
                assertEquals(setOf(Rational.of("2")), report.disposals.map { it.basis }.toSet())
                assertEquals(setOf(Rational.of("4")), report.lots.map { it.basis }.toSet())
            }
        }
    }

    @Test
    fun interleavedHighPrecisionTradesRetainExactBasis() = checkInterleavedBasis(400)

    @Test
    fun interleavedTradesWithDenominatorsOver65536BitsRetainExactBasis() = checkInterleavedBasis(1_300)

    private fun checkInterleavedBasis(pairs: Int) {
        val account = AccountId("account")
        val asset = AssetId("asset")
        val quote = AssetId("quote")
        val quantity = ExactInteger.parse("1234567890123456789")
        val actions =
            buildList {
                for (index in 1..pairs) {
                    add(
                        AccountingAction.Acquisition(
                            ActivityId("buy-$index"),
                            index * 2L,
                            "0",
                            account,
                            asset,
                            quantity,
                            QuoteValue(quote, Rational.of((19_999 + index).toString())),
                        ),
                    )
                    add(
                        AccountingAction.Disposal(
                            ActivityId("sell-$index"),
                            index * 2L + 1,
                            "0",
                            account,
                            asset,
                            quantity - ExactInteger.parse(index.toString()),
                            QuoteValue(quote, Rational.of("25000")),
                        ),
                    )
                }
            }
        val start = System.nanoTime()
        val report =
            FifoAccounting.calculate(
                actions,
                mapOf(account to OwnerId("owner")),
                quote,
                method = CostBasisMethod.AVERAGE,
            )
        val consumed = Rational.sum(report.disposals.map { it.basis!! })
        val open = Rational.sum(report.lots.map { it.basis!! })
        println("Average cost $pairs interleaved precise pairs with exact aggregation: ${(System.nanoTime() - start) / 1_000_000} ms")
        val remainder = pairs * (pairs + 1) / 2
        assertEquals(Rational.of((19_999 * pairs + remainder).toString()), consumed + open)
        assertEquals(ExactInteger.parse(remainder.toString()), report.lots.fold(ExactInteger.ZERO) { sum, lot -> sum + lot.quantity })
        assertEquals(Rational.of("20000") * Rational(quantity - ExactInteger.parse("1"), quantity), report.disposals.first().basis)
        assertEquals(
            true,
            open.denominator.canonical.length > if (pairs == 400) 6_000 else 19_729,
        )
    }
}
