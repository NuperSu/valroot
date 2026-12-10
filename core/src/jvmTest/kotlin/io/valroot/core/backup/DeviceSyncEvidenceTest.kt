package io.valroot.core.backup

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.bitcoin.BitcoinGraphRepository
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.model.ActivityId
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeviceSyncEvidenceTest {
    @Test
    fun acceptedWithdrawalCorrectionRebuildsTheLedgerAndTransferLink() =
        withDatabases { local, peer, ancestor ->
            val sourceIds = setOf("funding-source", "withdrawal-source")
            val activity = ActivityId("bybit:123:funding:entry")
            val funding = """{"txnAmt":"1.05","ioDirection":"O","currcCursor":"entry","currency":"BTC","afterAmt":"0",
            "createTime":1700000000,"showBusiTypeEn":"Withdrawal"}"""

            fun withdrawal(done: Boolean): String =
                """{"withdrawId":"withdrawal","coin":"BTC","chain":"BTC","amount":"${if (done) "1" else "1.05"}",
                "withdrawFee":"${if (done) "0.05" else "0"}","txID":"${if (done) "corrected-txid" else ""}",
                "status":"${if (done) "success" else "Pending"}","createTime":1700000000000,"withdrawType":0}"""
            for (db in listOf(local, peer, ancestor)) {
                db.execute("INSERT INTO owners VALUES ('owner','Owner')")
                db.execute("INSERT INTO accounts VALUES ('exchange','owner','Bybit','ACCOUNT',NULL)")
                db.execute("INSERT INTO targets VALUES ('target','exchange','bybit','uid','123','LEAF','Bybit',1,NULL)")
                db.execute(
                    "INSERT INTO exchange_rows VALUES ('exchange','funding','entry',1700000000000,?,'funding-source')",
                    listOf(funding),
                )
                db.execute(
                    "INSERT INTO exchange_rows VALUES ('exchange','withdrawals','withdrawal',1700000000000,?,'withdrawal-source')",
                    listOf(withdrawal(false)),
                )
                val app = PortfolioApplication(db) { 1_700_000_000_000L }
                db.transaction { app.exchanges.rebuildDeviceSyncHistory(emptySet(), mapOf("exchange" to sourceIds)) }
            }
            assertEquals(1, ActivityRepository(local).currentById(activity)?.movements?.size)
            peer.execute("UPDATE exchange_rows SET payload=? WHERE stream='withdrawals'", listOf(withdrawal(true)))
            val paths = local.query("PRAGMA database_list").associate { it[1] to it[2] }
            local.execute("DETACH DATABASE peer")
            local.execute("DETACH DATABASE ancestor")
            assertEquals(emptyList(), mergeDeviceSnapshots(local, paths.getValue("peer")!!, paths.getValue("ancestor"), emptyMap()))
            assertEquals(2, ActivityRepository(local).currentById(activity)?.movements?.size)
            assertEquals(listOf(listOf("corrected-txid")), local.query("SELECT tx_id FROM exchange_transfers"))
        }

    @Test
    fun sourceCorrectionsUseAncestorPayloadRatherThanEventTime() =
        withDatabases { local, peer, ancestor ->
            listOf(local, peer, ancestor).forEach { db ->
                db.execute("INSERT INTO exchange_rows VALUES ('account','trades','trade',100,'original','source')")
                db.execute("INSERT INTO futures_records VALUES ('account','trade','trade','binance','linear','BTCUSDT',100,'original')")
            }
            listOf("exchange_rows", "futures_records").forEach { table ->
                peer.execute("UPDATE $table SET payload='corrected'")
            }
            val choices = DeviceSyncChoices(emptyMap())
            DeviceSyncTables(local, choices, true).merge()
            assertTrue(choices.conflicts.isEmpty())
            listOf("exchange_rows", "futures_records").forEach { table ->
                assertEquals("corrected", local.query("SELECT payload FROM $table").single().single())
                local.execute("UPDATE $table SET payload='local correction'")
                peer.execute("UPDATE $table SET payload='peer correction'")
            }
            val divergent = DeviceSyncChoices(emptyMap())
            DeviceSyncTables(local, divergent, true).merge()
            assertEquals(2, divergent.conflicts.size)
        }

    @Test
    fun peerGraphPreservesOtherScopesAndRemapsSnapshotReferences() =
        withDatabases { local, peer, _ ->
            local.execute("INSERT INTO bitcoin_graph_snapshots VALUES (1,'local','provider',1,'hash','2026-01-01T00:00:00Z',1)")
            peer.execute("INSERT INTO bitcoin_graph_snapshots VALUES (1,'peer','provider',2,'hash','2026-02-01T00:00:00Z',1)")
            peer.execute("INSERT INTO bitcoin_graph_scope VALUES (1,'address','account')")
            peer.execute("INSERT INTO bitcoin_graph_delta_snapshots VALUES (1)")
            peer.execute("INSERT INTO bitcoin_graph_facts VALUES ('peer','fact',1,NULL,'kind','tx',0,NULL,NULL,NULL,NULL,NULL,NULL)")
            mergeDeviceSyncBitcoinGraph(local)
            assertEquals(
                listOf(listOf("1", "local"), listOf("2", "peer")),
                local.query("SELECT id,scope_key FROM bitcoin_graph_snapshots ORDER BY id"),
            )
            assertEquals("2", local.query("SELECT snapshot_id FROM bitcoin_graph_scope").single().single())
            assertEquals("2", local.query("SELECT valid_from FROM bitcoin_graph_facts").single().single())
            assertTrue(local.query("PRAGMA foreign_key_check").isEmpty())
        }

    @Test
    fun transferredScopeDoesNotReviveAnchorsBeforeRecovery() =
        withDatabases { local, peer, _ ->
            local.execute(
                "INSERT INTO bitcoin_graph_snapshots VALUES (1,'local','provider',10,?,'2026-02-01T00:00:00Z',1)",
                listOf("a".repeat(64)),
            )
            local.execute("INSERT INTO application_settings VALUES ('bitcoin_graph_baseline:all','1')")
            peer.execute(
                "INSERT INTO bitcoin_graph_snapshots VALUES (1,'peer','provider',99,?,'2026-01-01T00:00:00Z',1)",
                listOf("b".repeat(64)),
            )
            mergeDeviceSyncBitcoinGraph(local)
            assertEquals(
                listOf(
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                ),
                BitcoinGraphRepository(local).anchors().map {
                    it.hash
                },
            )
        }

    @Test
    fun updatedScopeRetainsLocalHistoryAndClipsPeerIntervalsAtTheJoin() =
        withDatabases { local, peer, _ ->
            for (db in listOf(local, peer)) {
                db.execute("INSERT INTO bitcoin_graph_snapshots VALUES (1,'shared','provider',1,'hash','2026-01-01T00:00:00Z',1)")
            }
            local.execute(
                "INSERT INTO bitcoin_graph_facts VALUES ('shared','local-fact',1,NULL,'kind','tx',0,NULL,NULL,NULL,NULL,NULL,NULL)",
            )
            peer.execute("INSERT INTO bitcoin_graph_facts VALUES ('shared','peer-fact',1,NULL,'kind','tx',0,NULL,NULL,NULL,NULL,NULL,NULL)")
            peer.execute("INSERT INTO bitcoin_graph_snapshots VALUES (2,'shared','provider',2,'hash','2026-01-01T00:00:00.100Z',1)")

            mergeDeviceSyncBitcoinGraph(local)
            mergeDeviceSyncBitcoinGraph(local)
            assertEquals(listOf(listOf("1"), listOf("2")), local.query("SELECT id FROM bitcoin_graph_snapshots ORDER BY id"))
            assertEquals(
                listOf(listOf("local-fact", "1", "2"), listOf("peer-fact", "2", null)),
                local.query("SELECT fact_key, valid_from, valid_to FROM bitcoin_graph_facts ORDER BY valid_from"),
            )
            assertTrue(local.query("PRAGMA foreign_key_check").isEmpty())
        }

    private fun withDatabases(block: (BundledSqliteDatabase, BundledSqliteDatabase, BundledSqliteDatabase) -> Unit) {
        val directory = Files.createTempDirectory("valroot-sync-evidence").toFile()
        try {
            BundledSqliteDatabase(directory.resolve("local").path).use { local ->
                BundledSqliteDatabase(directory.resolve("peer").path).use { peer ->
                    BundledSqliteDatabase(directory.resolve("ancestor").path).use { ancestor ->
                        listOf(local, peer, ancestor).forEach { PortfolioApplication(it) { 100L } }
                        local.execute("ATTACH DATABASE ? AS peer", listOf(directory.resolve("peer").path))
                        local.execute("ATTACH DATABASE ? AS ancestor", listOf(directory.resolve("ancestor").path))
                        block(local, peer, ancestor)
                    }
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
