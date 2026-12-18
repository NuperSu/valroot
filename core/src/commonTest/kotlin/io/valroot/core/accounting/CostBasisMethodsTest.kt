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

class CostBasisMethodsTest {
    private val usd = AssetId("USD")
    private val btc = AssetId("bitcoin:btc")
    private val a = AccountId("exchange")
    private val b = AccountId("wallet")
    private val owners = mapOf(a to OwnerId("owner"), b to OwnerId("owner"))

    private fun n(value: String) = ExactInteger.parse(value)

    private fun money(
        num: String,
        den: String = "1",
    ) = Rational(n(num), n(den))

    private fun buy(
        id: String,
        at: Long,
        units: String,
        cost: String?,
        account: AccountId = a,
    ) = AccountingAction.Acquisition(ActivityId(id), at, "1", account, btc, n(units), cost?.let { QuoteValue(usd, money(it)) })

    private fun sell(
        id: String,
        at: Long,
        units: String,
        take: String,
        account: AccountId = a,
    ) = AccountingAction.Disposal(ActivityId(id), at, "1", account, btc, n(units), QuoteValue(usd, money(take)))

    @Test
    fun knownBasisAndProfitReconcileForEachMethod() {
        // Acquire 2 at $10, 4 at $30, then 1 at $20. Sell 3 for $120; remaining 4 are worth $200.
        val actions = listOf(buy("low", 1, "2", "20"), buy("high", 2, "4", "120"), buy("middle", 3, "1", "20"), sell("sold", 4, "3", "120"))
        val prices = mapOf(btc to QuoteValue(usd, money("50")))
        val expected =
            mapOf(
                CostBasisMethod.FIFO to (money("50") to listOf("low", "high")), // 2×10 + 1×30
                CostBasisMethod.LIFO to (money("80") to listOf("middle", "high")), // 1×20 + 2×30
                CostBasisMethod.HIFO to (money("90") to listOf("high")), // 3×30
                CostBasisMethod.AVERAGE to (money("480", "7") to listOf("low", "high")), // 3×(160/7)
            )
        for ((method, result) in expected) {
            val (basis, origins) = result
            val report = FifoAccounting.calculate(actions, owners, usd, unitPrices = prices, method = method)
            val disposal = report.disposals.single()
            assertEquals(method, report.method)
            assertEquals(basis, disposal.basis, method.name)
            assertEquals(origins, disposal.consumed.map { it.acquisitionActivityId?.value }, method.name)
            assertEquals(n("4"), report.lots.fold(ExactInteger.ZERO) { sum, lot -> sum + lot.quantity })
            assertEquals(money("160") - basis, Rational.sum(report.lots.map { requireNotNull(it.basis) }))
            assertEquals(money("120") - basis, disposal.gain)
            val unrealized = Rational.sum(report.valuations.map { requireNotNull(it.unrealizedGain) })
            assertEquals(money("160"), requireNotNull(disposal.gain) + unrealized)
            assertEquals(report, FifoAccounting.calculate(actions.reversed(), owners, usd, unitPrices = prices, method = method))
        }
    }

    @Test
    fun hifoResolvesUnknownAndTiedExactUnitCostsWithoutRounding() {
        // Highest lots cost 9,007,199,254,740,992.5 per unit, more than the oldest lot's
        // 9,007,199,254,740,992, despite the oldest having more total cost and the same rounded double unit cost.
        val actions =
            listOf(
                buy("low", 1, "3", "27021597764222976"),
                buy("high-first", 2, "2", "18014398509481985"),
                buy("high-second", 3, "4", "36028797018963970"),
                buy("unknown", 4, "1", null),
                sell("first", 5, "1", "1"),
                sell("next", 6, "1", "1"),
                sell("rest", 7, "3", "1"),
            )
        val report = FifoAccounting.calculate(actions, owners, usd, method = CostBasisMethod.HIFO)
        val (unknown, one, rest) = report.disposals
        assertEquals(ActivityId("unknown"), unknown.consumed.single().acquisitionActivityId)
        assertNull(unknown.basis)
        assertNull(unknown.gain)
        assertEquals(ActivityId("high-first"), one.consumed.single().acquisitionActivityId)
        assertEquals(money("18014398509481985", "2"), one.basis)
        assertEquals(listOf("high-first", "high-second"), rest.consumed.map { it.acquisitionActivityId?.value })
        assertEquals(money("54043195528445955", "2"), rest.basis)
        assertEquals(listOf(n("3"), n("2")), report.lots.map { it.quantity })
    }

    @Test
    fun lifoKeepsOriginalAcquisitionOrderAcrossTransfers() {
        val actions =
            listOf(
                buy("old", 1, "3", "12"),
                buy("local", 2, "3", "30", b),
                buy("new", 3, "2", "60"),
                AccountingAction.Transfer(ActivityId("move"), 4, "1", a, b, btc, n("3")),
                sell("sale", 5, "4", "100", b),
            )
        val report = FifoAccounting.calculate(actions, owners, usd, method = CostBasisMethod.LIFO)
        val disposal = report.disposals.single()
        assertEquals(listOf("new", "local"), disposal.consumed.map { it.acquisitionActivityId?.value })
        assertEquals(money("80"), disposal.basis) // 2×30 + 2×10, not the old lot moved in later.
        assertEquals(money("22"), Rational.sum(report.lots.map { requireNotNull(it.basis) }))
        assertEquals(listOf(1L, 2L), report.lots.filter { it.account == b }.map { it.acquiredAt })
    }

    @Test
    fun completeLiquidationDoesNotCarryUnknownBasisIntoARepurchase() {
        val actions =
            listOf(
                buy("unknown", 1, "1", null),
                sell("liquidate", 2, "1", "8"),
                buy("repurchase", 3, "2", "14"),
                sell("part", 4, "1", "11"),
            )
        for (method in CostBasisMethod.entries) {
            val report = FifoAccounting.calculate(actions, owners, usd, method = method)
            assertNull(report.disposals.first().gain)
            assertEquals(money("4"), report.disposals.last().gain)
            assertEquals(money("7"), report.lots.single().basis)
        }
    }
}
