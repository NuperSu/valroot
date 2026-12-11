package io.valroot.core.evm

import io.valroot.core.model.ExactInteger
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EvmRecoveryBoundaryTest : EvmConnectorTestFixture() {
    @Test fun overlappingListedAndRecoveredTransactionsStillSearchOutstandingNonces() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            app.evm.recovered().saveNonce(
                me,
                chain,
                0,
                EvmTransaction(h(4), 104, 0, 0, me, other, ExactInteger.ZERO, ExactInteger.ZERO, true),
            )
            val transactions = EvmConnector(FakeAlchemy().post).recoverSentTransactions(app, me, chain, 3, setOf(h(4), h(7)))
            assertTrue(transactions.any { it.hash == h(20) })
            assertTrue(2L in app.evm.recovered().nonces(me, chain))
        }
    }

    @Test fun nonceSearchOnlyMaterializesItsBoundedBatch() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            EvmConnector(FakeAlchemy().post).recoverSentTransactions(app, me, chain, Long.MAX_VALUE, emptySet())
            assertEquals(
                setOf(0L, 1L, 2L),
                app.evm
                    .recovered()
                    .nonces(me, chain)
                    .keys,
            )
        }
    }

    @Test fun historyOverlapsTimestampAndDeduplicatesBoundaryEvents() {
        val boundary = oneInchEvent(1, other)
        val full = oneInchHistory(*(List(OneInch.HISTORY_LIMIT - 1) { oneInchEvent(2, other) } + boundary).toTypedArray())
        val paths = mutableListOf<String>()
        val events =
            OneInch.history(me, chain) { path ->
                paths += path
                if (paths.size == 1) full else oneInchHistory(boundary, oneInchEvent(0, other))
            }
        assertEquals(3, events.size)
        assertTrue(paths.last().endsWith("toTimestampMs=1767312000000"))
    }

    @Test fun fullUnchangingTimestampBoundaryReportsHistoryGap() {
        val full = oneInchHistory(*Array(OneInch.HISTORY_LIMIT) { oneInchEvent(1, other) })
        var requests = 0
        val error =
            assertFailsWith<IllegalArgumentException> {
                OneInch.history(me, chain) {
                    requests++
                    full
                }
            }
        assertEquals(2, requests)
        assertTrue(error.message!!.contains("history gap"))
    }
}
