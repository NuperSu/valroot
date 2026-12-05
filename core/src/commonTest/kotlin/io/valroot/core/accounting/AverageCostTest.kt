package io.valroot.core.accounting

import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Average cost: coins that leave carry their pool's average unit cost; totals match FIFO, the realized split does not. */
class AverageCostTest {
    private val usd = AssetId("usd")
    private val btc = AssetId("btc")
    private val a = AccountId("a")
    private val b = AccountId("b")
    private val owners = mapOf(a to OwnerId("o"), b to OwnerId("o"))

    private fun v(n: String) = QuoteValue(usd, Rational.of(n))

    private fun n(n: String) = ExactInteger.parse(n)

    private fun q(n: String) = Rational.of(n)

    private fun buy(
        id: String,
        at: Long,
        quantity: String,
        cost: String?,
        account: AccountId = a,
    ) = AccountingAction.Acquisition(ActivityId(id), at, "o", account, btc, n(quantity), cost?.let(::v))

    private fun sell(
        id: String,
        at: Long,
        quantity: String,
        proceeds: String,
        account: AccountId = a,
    ) = AccountingAction.Disposal(ActivityId(id), at, "o", account, btc, n(quantity), v(proceeds))

    private fun average(
        actions: List<AccountingAction>,
        price: String = "30",
    ) = FifoAccounting.calculate(actions, owners, usd, mapOf(btc to v(price)), method = CostBasisMethod.AVERAGE)

    @Test fun aSaleCarriesThePoolsAverageCost() {
        // 1 at 10 and 3 at 30 average 25 a coin.
        val actions = listOf(buy("b1", 1, "1", "10"), buy("b2", 2, "3", "90"), sell("s", 3, "2", "60"))
        val report = average(actions)
        assertEquals(CostBasisMethod.AVERAGE, report.method)
        assertEquals(q("50"), report.disposals.single().basis)
        assertEquals(q("10"), report.disposals.single().gain)
        // What stays costs 25 a coin as well, while the lot keeps its date.
        assertEquals(listOf(n("2") to q("50")), report.lots.map { it.quantity to it.basis })
        assertEquals(2L, report.lots.single().acquiredAt)
        assertEquals(q("10"), report.valuations.single().unrealizedGain)

        // FIFO sells the cheap coin first: a different realized split of the same total gain.
        val fifo = FifoAccounting.calculate(actions, owners, usd, mapOf(btc to v("30")))
        assertEquals(CostBasisMethod.FIFO, fifo.method)
        assertEquals(q("40"), fifo.disposals.single().basis)
        assertEquals(q("0"), fifo.valuations.single().unrealizedGain)

        fun total(report: AccountingReport) =
            report.disposals.fold(Rational.ZERO) { sum, it -> sum + it.gain!! } +
                report.valuations.fold(Rational.ZERO) { sum, it -> sum + it.unrealizedGain!! }
        assertEquals(total(fifo), total(report))
    }

    @Test fun purchasesAfterASaleMoveTheAverageOnlyFromThen() {
        val report =
            average(
                listOf(
                    buy("b1", 1, "2", "20"),
                    sell("s1", 2, "1", "15"),
                    buy("b2", 3, "1", "40"),
                    // 1 left at 10 and 1 bought at 40 average 25.
                    sell("s2", 4, "1", "30"),
                ),
            )
        assertEquals(listOf(q("10"), q("25")), report.disposals.map { it.basis })
        assertEquals(q("25"), report.lots.single().basis)
    }

    @Test fun averagesStayExactWhenTheyDoNotDivideEvenly() {
        val report = average(listOf(buy("b1", 1, "1", "1"), buy("b2", 2, "2", "1"), sell("s", 3, "1", "1")))
        assertEquals(q("2") / q("3"), report.disposals.single().basis)
        assertEquals(q("4") / q("3"), report.lots.fold(Rational.ZERO) { sum, it -> sum + it.basis!! })
    }

    @Test fun anUnknownCostMakesThePoolsAverageUnknown() {
        val report = average(listOf(buy("b1", 1, "1", "10"), buy("b2", 2, "1", null), sell("s", 3, "1", "20")))
        assertNull(report.disposals.single().basis)
        assertNull(report.disposals.single().gain)
        assertNull(report.lots.single().basis)
    }

    @Test fun aTransferCarriesTheSendingPoolsAverageAndEachAccountAveragesApart() {
        val report =
            average(
                listOf(
                    buy("b1", 1, "1", "10"),
                    buy("b2", 2, "1", "30"),
                    buy("b3", 3, "1", "100", account = b),
                    AccountingAction.Transfer(ActivityId("t"), 4, "o", a, b, btc, n("1")),
                    // b holds 1 at 100 and 1 moved at 20: 60 a coin.
                    sell("s", 5, "1", "70", account = b),
                ),
            )
        assertEquals(q("60"), report.disposals.single().basis)
        assertEquals(mapOf(a to q("20"), b to q("60")), report.lots.associate { it.account to it.basis!! })
    }

    @Test fun aPoolNobodySoldFromIsAveragedInTheReport() {
        val report = average(listOf(buy("b1", 1, "1", "10"), buy("b2", 2, "1", "30")))
        assertEquals(listOf(q("20"), q("20")), report.lots.map { it.basis })
    }

    @Test fun unknownAveragePersistsAfterItsOriginalLotLeavesAndResetsWhenEmpty() {
        val report =
            average(
                listOf(
                    buy("unknown", 1, "1", null),
                    buy("known", 2, "2", "20"),
                    sell("first", 3, "1", "20"),
                    buy("added", 4, "1", "50"),
                    sell("empty", 5, "3", "90"),
                    buy("fresh", 6, "2", "14"),
                    sell("fresh-sale", 7, "1", "10"),
                ),
            )
        assertEquals(listOf(null, null, q("7")), report.disposals.map { it.basis })
        assertEquals(
            listOf("unknown:o"),
            report.disposals
                .first()
                .consumed
                .map { it.lotId },
        )
        assertEquals("fresh:o", report.lots.single().id)
        assertEquals(q("7"), report.lots.single().basis)
    }

    @Test fun transfersAllocateAverageCostAcrossRoundedPartsAndRecipientInventory() {
        val token = AssetId("token")
        val report =
            average(
                listOf(
                    buy("small", 1, "5", "10"),
                    buy("large", 2, "25", "20"),
                    AccountingAction.Acquisition(ActivityId("recipient"), 3, "o", b, token, n("1"), v("8")),
                    AccountingAction.Transfer(ActivityId("transfer"), 4, "o", a, b, token, n("2"), btc, n("20")),
                    AccountingAction.Disposal(ActivityId("sale"), 5, "o", b, token, n("1"), v("12")),
                ),
            )
        // The first five outgoing units round away, carrying their cost into the next transfer part.
        assertEquals(q("28") / q("3"), report.disposals.single().basis)
        assertEquals(
            listOf("transfer:o:1"),
            report.disposals
                .single()
                .consumed
                .map { it.lotId },
        )
        assertEquals(q("10"), report.lots.single { it.account == a }.basis)
        assertEquals(q("56") / q("3"), report.lots.filter { it.account == b }.fold(Rational.ZERO) { sum, lot -> sum + lot.basis!! })
    }
}
