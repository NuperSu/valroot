package io.valroot.core.prediction

import io.valroot.core.model.ExactDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PolymarketReaderTest {
    private val wallet = "0x1234567890123456789012345678901234567890"
    private val other = "0x8765432187654321876543218765432187654321"

    @Test
    fun openPositionsDoNotTreatMissingMarksAsZeroOrImportAnotherWallet() {
        val reader =
            PolymarketReader { path ->
                assertTrue(path.startsWith("/v2/positions?user=$wallet"))
                assertTrue("filter_amount=0" in path)
                """{"data":[
                {"token_id":"1","proxy_wallet":"$wallet","current_size":1.01e2,"current_price":0,"current_value":0,"status":"REDEEMABLE"},
                {"token_id":"2","proxy_wallet":"$wallet","current_size":500,"current_price":null},
                {"token_id":"3","proxy_wallet":"$other","current_size":5}
            ],"pagination":{"has_more":false,"next_cursor":null}}"""
            }
        val result = reader.load(wallet, PredictionView.OPEN)
        assertEquals(listOf("1", "2"), result.positions.map { it.tokenId })
        assertEquals(ExactDecimal.parse("101"), result.positions.first().currentSize)
        assertEquals(ExactDecimal.ZERO, result.positions.first().mark)
        assertNull(result.positions.last().mark)
        assertEquals(1, result.skipped)
    }

    @Test
    fun cursorPreservesWalletAndCannotAddQueryParameters() {
        val reader =
            PolymarketReader { path ->
                assertEquals("/v2/positions?user=$wallet&cursor=AA%2B%2F%3D&status=CLOSED", path)
                """{"data":[],"pagination":{"has_more":false,"next_cursor":null}}"""
            }
        assertNull(reader.load(wallet, PredictionView.CLOSED, "AA+/=").nextCursor)
        assertFails { reader.load(wallet, PredictionView.CLOSED, "a&limit=500") }
    }

    @Test
    fun activityShowsTheProviderWalletWithoutInventingAnExecutionPrice() {
        val reader =
            PolymarketReader {
                """{"data":[{"proxy_wallet":"$other","timestamp":1700000000,"type":"REDEEM",
                  "size":0,"usdc_size":15.7,"price":0,"token_id":""}],
                "pagination":{"has_more":true,"next_cursor":"page-two"}}"""
            }
        val page = reader.load(wallet, PredictionView.ACTIVITY)
        assertEquals("page-two", page.nextCursor)
        assertEquals(other, page.activity.single().wallet)
        assertNull(page.activity.single().price)
        assertEquals(ExactDecimal.parse("15.7"), page.activity.single().usdcSize)
        assertFails { reader.load(wallet, PredictionView.ACTIVITY, "page-two") }
    }
}
