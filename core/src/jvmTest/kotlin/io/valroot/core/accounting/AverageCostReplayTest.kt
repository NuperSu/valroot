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
            assertEquals(Rational.of("8000"), report.disposals.fold(Rational.ZERO) { sum, disposal -> sum + disposal.basis!! })
            assertEquals(Rational.of("8000"), report.lots.fold(Rational.ZERO) { sum, lot -> sum + lot.basis!! })
            if (method == CostBasisMethod.AVERAGE) {
                assertEquals(setOf(Rational.of("2")), report.disposals.map { it.basis }.toSet())
                assertEquals(setOf(Rational.of("4")), report.lots.map { it.basis }.toSet())
            }
        }
    }
}
