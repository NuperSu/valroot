package io.valroot.core.exchange.hyperliquid

import io.valroot.core.exchange.RequestBudget
import io.valroot.core.market.CandleStore
import io.valroot.core.market.MarketCandle
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HyperliquidPerpPricesTest {
    private val day = 86_400_000L
    private val now = 1_800_057_600_000L

    private fun HyperliquidRequest.field(name: String): String =
        Json
            .parseToJsonElement(body)
            .jsonObject
            .getValue("req")
            .jsonObject
            .getValue(name)
            .jsonPrimitive.content

    @Test
    fun dailyBudgetsGiveEveryInstrumentAndTierProgressAcrossNewInstances() {
        BundledSqliteDatabase(":memory:").use { db ->
            val store = CandleStore(db)
            store.create()
            val coins = listOf("BTC", "ETH", "SOL", "XRP", "AVAX", "HYPE")
            repeat(4) { index ->
                var count = 0
                HyperliquidPerpPrices(db).refresh(
                    coins,
                    now - day,
                    now + day * index,
                    RequestBudget(200) {
                        count++
                        "[]"
                    },
                )
                assertEquals(25, count)
                coins.forEach { coin ->
                    assertEquals(
                        now + day * index,
                        store.findSeries(HyperliquidPerpPrices.SOURCE, coin, "usdc", day)!!.fetchedAt,
                    )
                }
            }
            coins.forEach { coin ->
                listOf(day, 14_400_000L, 3_600_000L, 300_000L, 60_000L).forEach { interval ->
                    assertTrue(store.findSeries(HyperliquidPerpPrices.SOURCE, coin, "usdc", interval)!!.fetchedAt >= now + day * 2)
                }
            }
        }
    }

    @Test
    fun contractRefusalDoesNotBlockOtherInstruments() {
        BundledSqliteDatabase(":memory:").use { db ->
            CandleStore(db).create()
            val requested = mutableListOf<String>()
            HyperliquidPerpPrices(db).refresh(
                listOf("OLD", "BTC"),
                now - day,
                now,
                RequestBudget(200) {
                    requested += it.field("coin")
                    if (it.field("coin") == "OLD") throw HyperliquidException(400, "refused")
                    "[]"
                },
            )
            assertEquals(1, requested.count { it == "OLD" })
            assertEquals(5, requested.count { it == "BTC" })
        }
    }

    @Test
    fun globalRateLimitStopsEnrichmentAndCancellationPropagates() {
        BundledSqliteDatabase(":memory:").use { db ->
            CandleStore(db).create()
            var requests = 0
            val prices = HyperliquidPerpPrices(db)
            prices.refresh(
                listOf("BTC", "ETH"),
                now - day,
                now,
                RequestBudget(200) {
                    requests++
                    throw HyperliquidException(429, "slow down")
                },
            )
            assertEquals(1, requests)
            assertFailsWith<kotlin.coroutines.cancellation.CancellationException> {
                prices.refresh(
                    listOf("BTC", "ETH"),
                    now - day,
                    now,
                    RequestBudget(200) {
                        throw kotlin.coroutines.cancellation.CancellationException("cancelled")
                    },
                )
            }
        }
    }

    @Test
    fun boundedRecentReplayRepairsAnInteriorOmission() {
        BundledSqliteDatabase(":memory:").use { db ->
            CandleStore(db).create()
            val close = now / 60_000 * 60_000
            val missingClose = close - 60_000

            fun candle(end: Long) = """{"s":"BTC","t":${end - 60_000},"T":${end - 1},"o":"10","h":"10","l":"10","c":"10"}"""
            val prices = HyperliquidPerpPrices(db)
            repeat(2) { index ->
                prices.refresh(
                    listOf("BTC"),
                    close - day,
                    close + index * 60_000,
                    RequestBudget(200) {
                        if (it.field("interval") != "1m") {
                            "[]"
                        } else if (index == 0) {
                            "[${candle(close)}]"
                        } else {
                            val start = it.field("startTime").toLong()
                            assertTrue(start <= missingClose - 60_000)
                            assertTrue(start >= close - 12 * 60_000)
                            "[${candle(missingClose)},${candle(close)},${candle(close + 60_000)}]"
                        }
                    },
                )
            }
            assertEquals("10", prices.prices(setOf("BTC"), listOf(missingClose)).getValue("BTC")[missingClose].toString())
        }
    }

    @Test
    fun nextUtcDayRepairsAnInteriorOmissionBeyondTheRecentReplayWindow() {
        BundledSqliteDatabase(":memory:").use { db ->
            CandleStore(db).create()
            val minute = 60_000L
            val midnight = (now / day + 1) * day
            val previous = midnight - 40 * minute
            val missing = previous + minute

            fun candle(end: Long) = """{"s":"BTC","t":${end - minute},"T":${end - 1},"o":"11","h":"11","l":"11","c":"11"}"""
            val prices = HyperliquidPerpPrices(db)
            prices.refresh(
                listOf("BTC"),
                previous - minute,
                midnight - minute,
                RequestBudget(200) {
                    if (it.field("interval") == "1m") "[${candle(previous)},${candle(midnight - minute)}]" else "[]"
                },
            )
            assertEquals(null, prices.prices(setOf("BTC"), listOf(missing)).getValue("BTC")[missing])
            prices.refresh(
                listOf("BTC"),
                previous - minute,
                midnight,
                RequestBudget(200) {
                    if (it.field("interval") == "1m") {
                        assertEquals(previous, it.field("startTime").toLong())
                        "[${candle(missing)},${candle(midnight)}]"
                    } else {
                        "[]"
                    }
                },
            )
            assertEquals("11", prices.prices(setOf("BTC"), listOf(missing)).getValue("BTC")[missing].toString())
        }
    }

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
