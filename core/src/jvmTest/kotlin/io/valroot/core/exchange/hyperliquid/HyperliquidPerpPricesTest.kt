package io.valroot.core.exchange.hyperliquid

import io.valroot.core.market.CandleStore
import io.valroot.core.market.MarketCandle
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HyperliquidPerpPricesTest {
    @Test
    fun inclusiveProviderCloseRequiresCompletedBoundary() {
        val payload = """[{"s":"BTC","t":0,"T":59999,"o":"10","h":"12","l":"9","c":"11"}]"""
        assertTrue(HyperliquidPerpPrices.parse(payload, "BTC", 60_000, 59_999).isEmpty())
        assertTrue(HyperliquidPerpPrices.parse(payload, "ETH", 60_000, 60_000).isEmpty())
        val candle = HyperliquidPerpPrices.parse(payload, "BTC", 60_000, 60_000).single()
        assertEquals(60_000, candle.closeMillis)
        assertEquals("11", candle.close.toString())
    }

    @Test
    fun completedCoverageDoesNotRefetchWithinTheSameMinute() {
        BundledSqliteDatabase(":memory:").use { db ->
            CandleStore(db).create()
            val requests = mutableListOf<HyperliquidRequest>()
            val budget =
                io.valroot.core.exchange.RequestBudget<HyperliquidRequest>(100) {
                    requests += it
                    "[]"
                }
            val prices = HyperliquidPerpPrices(db)
            val now = 1_800_000_000_000L
            prices.refresh(listOf("BTC"), now - 86_400_000, now, budget)
            assertEquals(5, requests.size)
            prices.refresh(listOf("BTC"), now - 86_400_000, now + 1, budget)
            assertEquals(5, requests.size)
        }
    }

    @Test
    fun pricesPreferFineClosedCandlesAndDoNotCarryAcrossGaps() {
        BundledSqliteDatabase(":memory:").use { db ->
            val store = CandleStore(db)
            store.create()

            fun save(
                interval: Long,
                close: Long,
                value: String,
            ) {
                val price = ExactDecimal.parse(value)
                store.save(
                    store.series(HyperliquidPerpPrices.SOURCE, "BTC", "usdc", interval),
                    listOf(MarketCandle(close - interval, close, price, price, price, price)),
                )
            }
            save(3_600_000, 3_600_000, "10")
            save(60_000, 3_660_000, "11")
            val before = db.query("SELECT COUNT(*) FROM ${CandleStore.SERIES_TABLE}")
            val result =
                HyperliquidPerpPrices(db).prices(
                    setOf("BTC", "ETH"),
                    listOf(3_599_999, 3_600_000, 3_659_999, 3_660_000, 7_200_000),
                )
            assertEquals(
                mapOf(3_600_000L to "10", 3_659_999L to "10", 3_660_000L to "11"),
                result.getValue("BTC").mapValues { it.value.toString() },
            )
            assertTrue(result.getValue("ETH").isEmpty())
            assertEquals(before, db.query("SELECT COUNT(*) FROM ${CandleStore.SERIES_TABLE}"))
        }
    }
}
