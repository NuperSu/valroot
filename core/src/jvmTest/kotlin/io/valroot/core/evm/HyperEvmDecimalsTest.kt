package io.valroot.core.evm

import kotlin.test.Test
import kotlin.test.assertEquals

/** How HyperEVM `decimals()` replies are matched to their contracts and told apart. */
class HyperEvmDecimalsTest {
    @Test
    fun missingAndDuplicateDecimalRepliesDoNotShiftOtherContracts() {
        val payload =
            """[{"id":2,"result":"0x12"},{"id":1,"result":"0x00"},{"id":3,"result":"0x06"},{"id":3,"result":"0x08"}]"""
        assertEquals(listOf(null, 0, 18, null), HyperEvm.parseDecimals(payload, 4))
    }

    @Test
    fun aRevertOrAnUnusableResultStatesNoDecimalsWhileProviderErrorsStayUnavailable() {
        val payload =
            """[{"id":0,"result":"0x12"},{"id":1,"error":{"code":3,"message":"execution reverted"}},""" +
                """{"id":2,"error":{"code":-32000,"message":"execution reverted"}},{"id":3,"result":"0x"},""" +
                """{"id":4,"result":"0x${"f".repeat(64)}"},{"id":5,"error":{"code":-32000,"message":"state unavailable"}},""" +
                """{"id":6,"error":{"code":-32005,"message":"limit exceeded"}},{"id":7,"result":null}]"""
        assertEquals(
            listOf(
                TokenDecimals.Known(18),
                TokenDecimals.Absent,
                TokenDecimals.Absent,
                TokenDecimals.Absent,
                TokenDecimals.Absent,
                TokenDecimals.Unavailable,
                TokenDecimals.Unavailable,
                TokenDecimals.Unavailable,
                TokenDecimals.Unavailable,
            ),
            HyperEvm.parseDecimalAnswers(payload, 9),
        )
    }

    @Test fun heldTokenNamesLoseDirectionChangingCharacters() {
        val contract = "0x" + "a".repeat(40)
        val name = "USD\u202E\u2066Coin\u200B"
        val payload =
            """{"data":{"tokens":[{"network":"${Alchemy.network(HyperEvm.CHAIN)!!.slug}","tokenAddress":"$contract",""" +
                """"tokenBalance":"0x1","tokenMetadata":{"symbol":"USDC","name":"$name","decimals":6}}]}}"""
        assertEquals("USDCoin", HyperEvm.parseHeldTokens(payload).getValue(contract).second)
    }

    @Test fun balanceAndSystemRepliesAreMatchedByTheirId() {
        val quantity = { n: Int -> "\"0x" + n.toString(16).padStart(64, '0') + "\"" }
        // Out of order, with contract 1's reply missing: contract 2 keeps its own balance.
        val balances = """[{"id":2,"result":${quantity(7)}},{"id":0,"result":"0x5"}]"""
        assertEquals(
            listOf("5", null, "7"),
            HyperEvm.parseBalances(balances, 3).map { it?.toString() },
        )
        // A repeated reply is no answer at all.
        val repeated = """[{"id":0,"result":"0x5"},{"id":1,"result":${quantity(1)}},{"id":1,"result":${quantity(2)}}]"""
        assertEquals(listOf("5", null), HyperEvm.parseBalances(repeated, 2).map { it?.toString() })
        // System transactions of a block whose reply is missing fail the lookup rather than move to another block.
        kotlin.test.assertFailsWith<IllegalStateException> { HyperEvm.parseSystem("""[{"id":1,"result":[]}]""", listOf(10L, 11L)) }
    }
}
