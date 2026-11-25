package io.valroot.core.solana

import fr.acinq.bitcoin.Base58
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SolanaReplayCheckpointsTest {
    private val wallet = Base58.encode(ByteArray(32) { (it + 1).toByte() })
    private val other = Base58.encode(ByteArray(32) { (it + 2).toByte() })
    private val account = AccountId("sol")
    private val source = SourceRecordId("raw")

    private fun amount(value: Long) = ExactInteger.parse(value.toString())

    private fun transaction(
        slot: Long,
        index: Int? = 0,
    ) = SolanaTransaction(
        Base58.encode(ByteArray(64) { (it + slot).toByte() }),
        slot,
        index,
        slot * 1000,
        false,
        amount(0),
        listOf(other, wallet),
        listOf(amount(100), amount(slot - 1)),
        listOf(amount(99), amount(slot)),
        emptyList(),
        emptyList(),
        emptyList(),
    )

    @Test fun reopensAndRestoresPrefixFromCurrentLedgerThenResumes() {
        val directory = Files.createTempDirectory("solana-checkpoints")
        val path = directory.resolve("ledger.sqlite").toString()
        try {
            val first = transaction(1)
            val second = transaction(2)
            val evidence = SolanaReplayCheckpoints.Evidence()
            val prefix = SolanaDecoder.replay(wallet, account, listOf(first)) { source }
            BundledSqliteDatabase(path).use { db ->
                SolanaReplayCheckpoints(db).save(wallet, listOf(first), prefix, evidence)
            }
            BundledSqliteDatabase(path).use { db ->
                val restored =
                    assertNotNull(SolanaReplayCheckpoints(db).restore(wallet, listOf(first, second), evidence, prefix.activities))
                val resumed = SolanaDecoder.replay(wallet, account, listOf(second), resume = restored) { source }
                val full = SolanaDecoder.replay(wallet, account, listOf(first, second)) { source }
                assertEquals(full, resumed)
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun changedPrefixEvidenceOrMissingLedgerFallsBack() {
        BundledSqliteDatabase(":memory:").use { db ->
            val checkpoint = SolanaReplayCheckpoints(db)
            val first = transaction(1)
            val prefix = SolanaDecoder.replay(wallet, account, listOf(first)) { source }
            val evidence = SolanaReplayCheckpoints.Evidence()

            fun save() = checkpoint.save(wallet, listOf(first), prefix, evidence)
            save()
            assertNull(
                checkpoint.restore(wallet, listOf(first.copy(postLamports = listOf(amount(98), amount(2)))), evidence, prefix.activities),
            )
            save()
            assertNull(checkpoint.restore(wallet, listOf(first), evidence.copy(feeEvidence = "new fee history"), prefix.activities))
            save()
            assertNull(checkpoint.restore(wallet, listOf(first), evidence, emptyList()))
            save()
            // A checkpoint from an earlier decoder replays in full, so a decoding fix reaches synced wallets.
            db.execute("UPDATE solana_replay_checkpoints SET version='solana-3'")
            assertNull(checkpoint.restore(wallet, listOf(first), evidence, prefix.activities))
            save()
            // A recovered same-slot transaction invalidates a prefix even if the previous last transaction is unchanged.
            val inserted = transaction(1, 1).copy(signature = transaction(3).signature)
            assertNull(checkpoint.restore(wallet, listOf(first, inserted), evidence, prefix.activities))
        }
    }

    @Test fun retainsFourCompleteSlotBoundariesAndRejectsUnknownPositions() {
        BundledSqliteDatabase(":memory:").use { db ->
            val checkpoint = SolanaReplayCheckpoints(db)
            val evidence = SolanaReplayCheckpoints.Evidence()
            val history = (1L..6L).map { transaction(it) }
            history.forEachIndexed { index, _ ->
                val prefix = history.take(index + 1)
                checkpoint.save(wallet, prefix, SolanaDecoder.replay(wallet, account, prefix) { source }, evidence, minSlotInterval = 0)
            }
            assertEquals(listOf("3", "4", "5", "6"), db.query("SELECT slot FROM solana_replay_checkpoints ORDER BY slot").map { it[0] })
            val unordered = listOf(transaction(7, null))
            checkpoint.save(wallet, unordered, SolanaDecoder.replay(wallet, account, unordered) { source }, evidence, minSlotInterval = 0)
            assertEquals("6", db.query("SELECT MAX(slot) FROM solana_replay_checkpoints").single().single())
        }
    }
}
