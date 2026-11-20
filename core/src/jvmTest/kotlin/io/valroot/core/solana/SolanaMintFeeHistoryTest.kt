package io.valroot.core.solana

import fr.acinq.bitcoin.Base58
import io.valroot.core.model.ExactInteger
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SolanaMintFeeHistoryTest {
    private val mint = Base58.encode(ByteArray(32) { 4 })
    private val transfer = SolanaInstruction("spl-token-2022", "transferChecked", buildJsonObject { put("amount", "101") })

    private fun config(
        type: String,
        basis: Int,
    ) = SolanaInstruction(
        "spl-token-2022",
        type,
        buildJsonObject {
            put("mint", mint)
            put("transferFeeBasisPoints", basis)
            put("maximumFee", "3")
        },
    )

    private fun transaction(
        slot: Long,
        vararg instructions: SolanaInstruction,
    ) = SolanaTransaction(
        Base58.encode(ByteArray(64) { (slot + it).toByte() }),
        slot,
        0,
        slot * 1000,
        false,
        ExactInteger.ZERO,
        listOf(mint),
        listOf(ExactInteger.ZERO),
        listOf(ExactInteger.ZERO),
        emptyList(),
        emptyList(),
        instructions.toList(),
    )

    @Test fun roundingCapAndDelayedReplacementUseTheHistoricalEpoch() {
        val history =
            SolanaMintFeeHistory.build(
                listOf(
                    transaction(10, config("initializeTransferFeeConfig", 100)),
                    transaction(20, config("setTransferFee", 200)),
                    transaction(110, config("setTransferFee", 400)),
                ),
                mapOf(mint to 399L),
                SolanaEpochSchedule(100, 0, 0),
            )
        assertEquals("2", history.fee(mint, transaction(210, transfer), transfer).toString())
        assertEquals("3", history.fee(mint, transaction(310, transfer), transfer).toString())
        assertNull(history.fee(mint, transaction(410, transfer), transfer))
    }

    @Test fun opaqueMintInstructionsBreakTheProofUntilKnownInitialization() {
        val opaque =
            SolanaInstruction("spl-token-2022", null, buildJsonObject { put("unused", JsonPrimitive(0)) }, accountKeys = listOf(mint))
        val history =
            SolanaMintFeeHistory.build(
                listOf(transaction(10, config("initializeTransferFeeConfig", 100)), transaction(20, opaque)),
                mapOf(mint to 80L),
                SolanaEpochSchedule(100, 0, 0),
            )
        assertEquals("2", history.fee(mint, transaction(15, transfer), transfer).toString())
        assertNull(history.fee(mint, transaction(25, transfer), transfer))
        assertEquals(0L, SolanaEpochSchedule(100, 2, 96).epochAt(31))
        assertEquals(1L, SolanaEpochSchedule(100, 2, 96).epochAt(95))
        assertEquals(2L, SolanaEpochSchedule(100, 2, 96).epochAt(96))
    }
}
