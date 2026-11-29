package io.valroot.core.exchange.hyperliquid

import io.valroot.core.exchange.ExchangeBalance
import io.valroot.core.exchange.ExchangePooledPeriod
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.SnapshotCodec
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.SourceRecordId
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An account that traded perps in standard mode, emptied its perp balance, and later pooled: USDC sent to its perp
 * balance then paid for spot trades, and perp results settled in the same USDC.
 */
class HyperliquidPooledTest {
    private val address = "0x00000000000000000000000000000000000000a1"
    private val other = "0x00000000000000000000000000000000000000b2"
    private val usdc = AssetId("coin:usd-coin")
    private val hype = AssetId("coin:hyperliquid")
    private val decimals = 30

    private fun ledger(
        t: Long,
        delta: String,
    ) = ExchangeRow(HyperliquidDecoder.LEDGER, "ledger-$t", t, """{"time":$t,"hash":"0x${t.toString(16)}","delta":$delta}""", "s")

    private fun send(
        t: Long,
        from: String,
        to: String,
        fromDex: String,
        toDex: String,
        amount: String,
    ) = ledger(
        t,
        """{"type":"send","user":"$from","destination":"$to","sourceDex":"$fromDex","destinationDex":"$toDex","token":"USDC",""" +
            """"amount":"$amount","usdcValue":"$amount","fee":"0.0","nativeTokenFee":"0.0","nonce":$t,"feeToken":""}""",
    )

    private fun spotBuy(
        t: Long,
        usdcPaid: String,
    ) = ExchangeRow(
        HyperliquidDecoder.FILLS,
        "@107:$t:B",
        t,
        """{"coin":"@107","px":"$usdcPaid","sz":"1","side":"B","time":$t,"startPosition":"0","dir":"Buy","closedPnl":"0",""" +
            """"hash":"0x$t","oid":$t,"crossed":true,"fee":"0","tid":$t,"feeToken":"HYPE"}""",
        "s",
    )

    private fun perpFill(
        t: Long,
        closedPnl: String,
        fee: String,
    ) = ExchangeRow(
        HyperliquidDecoder.PERP_FILLS,
        "BTC:$t:A",
        t,
        """{"coin":"BTC","px":"60000","sz":"0.01","side":"A","time":$t,"startPosition":"0.01","dir":"Close Long",""" +
            """"closedPnl":"$closedPnl","hash":"0x$t","oid":$t,"crossed":true,"fee":"$fee","tid":$t,"feeToken":"USDC"}""",
        "s",
    )

    private fun funding(
        t: Long,
        amount: String,
    ) = ExchangeRow(
        HyperliquidPerps.FUNDING,
        "funding:BTC:$t",
        t,
        """{"time":$t,"hash":"0x$t","delta":{"type":"funding","coin":"BTC","usdc":"$amount","szi":"0.01","fundingRate":"0.0001"}}""",
        "s",
    )

    /** Standard mode: deposit to perps, move it to spot, buy, move the rest back, a perp result, and withdraw it all. */
    private fun standardEra(withdraw: Boolean = true) =
        listOfNotNull(
            ledger(1_000, """{"type":"deposit","usdc":"300.0"}"""),
            ledger(2_000, """{"type":"accountClassTransfer","usdc":"300.0","toPerp":false}"""),
            spotBuy(3_000, "100"),
            ledger(4_000, """{"type":"accountClassTransfer","usdc":"200.0","toPerp":true}"""),
            perpFill(5_000, "50", "1"),
            if (withdraw) ledger(6_000, """{"type":"withdraw","usdc":"248.0","nonce":1,"fee":"1.0"}""") else null,
        )

    /** Pooled: USDC another account sends to the perp balance pays for spot; perp results and funding settle in it. */
    private val pooledEra =
        listOf(
            send(10_000, other, address, "spot", "", "1000"),
            spotBuy(11_000, "900"),
            perpFill(12_000, "400", "2"),
            funding(13_000, "-3"),
            send(14_000, address, other, "", "spot", "100"),
        )

    private fun usdcHistory(
        rows: List<ExchangeRow>,
        wallet: String,
        periods: List<ExchangePooledPeriod>? = null,
    ): List<Pair<Long, BigDecimal>> {
        val snapshot =
            ExchangeSnapshot(
                20_000,
                listOf(ExchangeBalance(wallet, "USDC", ExactDecimal.parse("395"))),
                mapOf("@107" to ("HYPE" to "USDC")),
                reconcilable = false,
                pooledPeriods = periods,
            )
        val decoded =
            HyperliquidDecoder.decode(
                AccountId("hl"),
                address,
                rows,
                mapOf("USDC" to usdc, "HYPE" to hype),
                snapshot,
                SourceRecordId("balances"),
                null,
            ) { decimals }
        assertTrue(decoded.failures.isEmpty(), decoded.failures.toString())
        var balance = BigDecimal.ZERO
        return decoded.activities
            .sortedBy { it.occurredAtEpochMillis }
            .map { activity ->
                activity.movements.filter { it.amount.assetId == usdc }.forEach {
                    balance += BigDecimal(it.amount.atomicUnits.toString()).movePointLeft(decimals)
                }
                activity.occurredAtEpochMillis to balance.stripTrailingZeros()
            }
    }

    @Test
    fun onceAPooledAccountsPerpBalanceEmptiedPerpUsdcIsItsSpotUsdc() {
        val history = usdcHistory(standardEra() + pooledEra, HyperliquidDecoder.WALLET_POOLED)
        assertTrue(history.all { it.second.signum() >= 0 }, "never below zero: $history")
        assertEquals(0, BigDecimal("395").compareTo(history.last().second), "Hyperliquid's balance")
        // The standard era is spot alone: 300 in, 100 spent, 200 back to perps.
        assertEquals(0, history.last { it.first < 10_000 }.second.signum())
    }

    @Test
    fun aStandardAccountKeepsPerpUsdcOutOfSpot() {
        val history = usdcHistory(standardEra() + pooledEra, HyperliquidDecoder.WALLET_SPOT)
        assertEquals(0, BigDecimal("-900").compareTo(history.last().second), "the perp side moves nothing in spot")
    }

    @Test
    fun aPooledAccountWhosePerpBalanceNeverEmptiedStaysAsRecorded() {
        val history = usdcHistory(standardEra(withdraw = false) + pooledEra, HyperliquidDecoder.WALLET_POOLED)
        assertEquals(0, BigDecimal("-900").compareTo(history.last().second))
    }

    @Test
    fun pooledPeriodsSurviveAnEmptySnapshotAndModeChanges() {
        val first = ExchangeSnapshot(15_000, listOf(ExchangeBalance(HyperliquidDecoder.WALLET_POOLED, "USDC", ExactDecimal.parse("395"))))
        val closed = HyperliquidPooled.periods(first, HyperliquidMode.STANDARD, 16_000)
        val standard = SnapshotCodec.decode(SnapshotCodec.encode(ExchangeSnapshot(16_000, emptyList(), pooledPeriods = closed)))
        assertEquals(listOf(ExchangePooledPeriod(15_000, 16_000, inferStart = true)), standard.pooledPeriods)
        assertEquals(standard.pooledPeriods, HyperliquidPooled.periods(standard, HyperliquidMode.UNKNOWN, 17_000))
        val reopened = HyperliquidPooled.periods(standard, HyperliquidMode.UNIFIED, 19_000)
        assertEquals(standard.pooledPeriods.orEmpty() + ExchangePooledPeriod(19_000), reopened)

        val laterRows =
            listOf(
                ledger(17_000, """{"type":"accountClassTransfer","usdc":"10","toPerp":true}"""),
                funding(18_000, "-1"),
                funding(19_500, "5"),
            )
        val history = usdcHistory(standardEra() + pooledEra + laterRows, HyperliquidDecoder.WALLET_SPOT, reopened).toMap()
        assertEquals(BigDecimal("395"), history[14_000])
        assertEquals(null, history[18_000])
        assertEquals(BigDecimal("3.9E+2"), history[19_500])
    }

    @Test
    fun pooledPerpSendsRecordBothFeeCurrencies() {
        val row =
            ledger(
                10_000,
                """{"type":"send","user":"$address","destination":"$other","sourceDex":"","destinationDex":"spot",""" +
                    """"token":"USDC","amount":"100","fee":"1","feeToken":"USDC","nativeTokenFee":"0.2"}""",
            )
        val event = HyperliquidPooled.pooled(listOf(row), address, listOf(ExchangePooledPeriod(9_000))).single()
        assertEquals(
            mapOf("USDC" to "-1", "HYPE" to "-0.2"),
            event.movements.filter { it.third == io.valroot.core.ledger.MovementRole.FEE }.associate { it.first to it.second.toString() },
        )
        assertTrue("HYPE" in HyperliquidDecoder.coins(listOf(row), emptyMap()))
    }

    @Test
    fun perpResultsAndFundingAreOtherActivityAndUsdcTheyBringIsATransfer() {
        val snapshot =
            ExchangeSnapshot(
                20_000,
                listOf(ExchangeBalance(HyperliquidDecoder.WALLET_POOLED, "USDC", ExactDecimal.parse("395"))),
                mapOf("@107" to ("HYPE" to "USDC")),
                reconcilable = false,
            )
        val decoded =
            HyperliquidDecoder.decode(
                AccountId("hl"),
                address,
                standardEra() + pooledEra,
                mapOf("USDC" to usdc, "HYPE" to hype),
                snapshot,
                SourceRecordId("balances"),
                null,
            ) { decimals }
        val kinds = decoded.activities.filter { ":pooled:" in it.id.value }.associate { it.id.value.substringAfter(":pooled:") to it.kind }
        assertEquals(
            mapOf(
                "ledger:ledger-10000" to ActivityKind.TRANSFER,
                "perp-fills:BTC:12000:A" to ActivityKind.OTHER,
                "perp-funding:1970-01-01" to ActivityKind.OTHER,
                "ledger:ledger-14000" to ActivityKind.TRANSFER,
            ),
            kinds,
        )
        assertEquals(
            listOf(HyperliquidPerpActivity.RESULT, HyperliquidPerpActivity.FUNDING),
            decoded.activities.mapNotNull { HyperliquidPerpActivity.of(it.id) },
        )
    }

    @Test
    fun aDaysFundingIsOneActivityAddingUpItsPayments() {
        val day = HyperliquidPooled.DAY_MILLIS
        val rows =
            standardEra() + pooledEra +
                listOf(funding(day + 1_000, "-1"), funding(day + 3_601_000, "0.25"), funding(2 * day + 5_000, "2"))
        val snapshot =
            ExchangeSnapshot(
                3 * day,
                listOf(ExchangeBalance(HyperliquidDecoder.WALLET_POOLED, "USDC", ExactDecimal.parse("395"))),
                mapOf("@107" to ("HYPE" to "USDC")),
                reconcilable = false,
            )
        val decoded =
            HyperliquidDecoder.decode(
                AccountId("hl"),
                address,
                rows,
                mapOf("USDC" to usdc, "HYPE" to hype),
                snapshot,
                SourceRecordId("b"),
                null,
            ) {
                decimals
            }
        val funding =
            decoded.activities
                .filter { HyperliquidPerpActivity.of(it.id) == HyperliquidPerpActivity.FUNDING }
                .associate { activity ->
                    activity.id.value.substringAfterLast(':') to
                        (
                            activity.occurredAtEpochMillis to
                                BigDecimal(
                                    activity.movements
                                        .single()
                                        .amount.atomicUnits
                                        .toString(),
                                ).movePointLeft(decimals)
                        )
                }
        assertEquals(setOf("1970-01-01", "1970-01-02", "1970-01-03"), funding.keys)
        assertEquals(day + 3_601_000, funding.getValue("1970-01-02").first)
        assertEquals(0, BigDecimal("-0.75").compareTo(funding.getValue("1970-01-02").second))
        assertEquals(0, BigDecimal("2").compareTo(funding.getValue("1970-01-03").second))
        assertEquals(
            null,
            HyperliquidPerpActivity.of(
                io.valroot.core.model
                    .ActivityId("bybit:x:pooled:perp-funding:1970-01-02"),
            ),
        )
    }
}
