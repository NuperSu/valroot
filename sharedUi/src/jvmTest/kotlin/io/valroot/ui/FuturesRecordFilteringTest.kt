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
            records.asReversed().let { fixtures ->
                List(4) { fixtures.take(100) }.flatten() + fixtures
            }
        val reads = mutableListOf<Int>()
        val page =
            futuresRecordPage("btc", 1) { offset, count ->
                reads += offset
                ordered.drop(offset).take(count)
            }
        assertEquals(listOf(0, 200, 400), reads)
        assertEquals(listOf("2", "1"), page.map { it.second.key })
    }

    @Test
    fun exactAmountsGroupThousandsWithoutRoundingSmallValues() {
        assertEquals("+12,345.678901", futuresAmount(ExactDecimal.parse("12345.67890100"), true))
        assertEquals("-0.0000000001", futuresAmount(ExactDecimal.parse("-0.0000000001")))
    }
}
