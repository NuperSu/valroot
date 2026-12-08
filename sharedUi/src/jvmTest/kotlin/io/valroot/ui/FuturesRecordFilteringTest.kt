package io.valroot.ui

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import kotlin.test.Test
import kotlin.test.assertEquals

class FuturesRecordFilteringTest {
    @Test
    fun filteringFindsOlderRecordsBeforePaginationAndSortsAllMatches() {
        val records =
            (1..120).map { index ->
                AccountId("account") to
                    FuturesCash(
                        ExchangeKind.BYBIT,
                        "linear",
                        if (index <
                            3
                        ) {
                            "BTCUSDT"
                        } else {
                            "ETHUSDT"
                        },
                        "$index",
                        index.toLong(),
                        FuturesCashKind.FUNDING,
                        "USDT",
                        ExactDecimal.parse("1"),
                        true,
                        "Funding",
                        "{}",
                    )
            }
        assertEquals(listOf("2", "1"), futuresVisibleRecords(records, "btc", false).map { it.second.key })
        assertEquals(listOf("1", "2"), futuresVisibleRecords(records, "btc", true).map { it.second.key })
        assertEquals(120, futuresVisibleRecords(records, "bybit", false).size)
        val ordered =
            (1..520).reversed().map { index ->
                AccountId("account") to (
                    records.last().second.copy(
                        key = "$index",
                        atMillis = index.toLong(),
                        instrument = if (index <= 2) "BTCUSDT" else "ETHUSDT",
                    )
                )
            }
        val reads = mutableListOf<Long?>()
        val page =
            futuresRecordPage("btc", 1) { after, count ->
                reads += after?.atMillis
                ordered.filter { after == null || it.second.atMillis < after.atMillis }.take(count)
            }
        assertEquals(listOf(null, 321L, 121L), reads)
        assertEquals(listOf("2", "1"), page.map { it.second.key })
    }

    @Test
    fun exactAmountsGroupThousandsWithoutRoundingSmallValues() {
        assertEquals("+12,345.678901", futuresAmount(ExactDecimal.parse("12345.67890100"), true))
        assertEquals("-0.0000000001", futuresAmount(ExactDecimal.parse("-0.0000000001")))
    }
}
