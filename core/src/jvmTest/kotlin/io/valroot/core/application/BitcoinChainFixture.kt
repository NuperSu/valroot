package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_MAINNET
import io.valroot.core.bitcoin.BitcoinBlockAnchor
import io.valroot.core.bitcoin.BitcoinGraphRepository
import io.valroot.core.bitcoin.EsploraTransport
import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import io.valroot.testing.utxoResponse
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A one-address Bitcoin chain served by a scripted Esplora provider, for the chain acceptance tests. */
abstract class BitcoinChainFixture {
    protected val address = "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa"
    protected val txid = "a".repeat(64)
    protected val other = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"

    protected fun blockHash(height: Long): String = height.toString(16).padStart(64, '0')

    protected fun setUp(db: BundledSqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { 15552000000L }
        val owner = OwnerId("owner")
        val account = AccountId("account")
        app.accounts.saveOwner(Owner(owner, "Owner"))
        app.accounts.saveAccount(Account(account, owner, "Account", AccountKind.WALLET))
        app.accounts.saveTarget(
            TrackingTarget(
                TrackingTargetId("target"),
                account,
                TargetIdentity(BITCOIN_MAINNET, "address", address),
                TargetRole.LEAF,
                "Address",
            ),
        )
        app.sources.setConsent(true)
        app.sources.setEndpoint("https://example.org/api")
        return app
    }

    protected fun otherTarget(account: AccountId) =
        TrackingTarget(
            TrackingTargetId("second"),
            account,
            TargetIdentity(BITCOIN_MAINNET, "address", other),
            TargetRole.LEAF,
            "Second address",
        )

    protected inner class ChainProvider {
        var tipHeight = 110L
        val changedBlocks = mutableMapOf<Long, String>()
        val calls = mutableListOf<String>()

        private fun canonical(height: Long): String = changedBlocks[height] ?: blockHash(height)

        /** A second confirmed transaction in block 105 that the provider reports once [extraTransaction] is set. */
        var extraTransaction = false

        /** An unconfirmed transaction paying the address that the provider reports once [pendingTransaction] is set. */
        var pendingTransaction = false

        /** A pending transaction that confirms in block 105 right after the address's pending list is first read. */
        var confirmsDuringScan = false

        /** The block that confirms it; above the tip, the tip advances to it as the pending list is first read. */
        var confirmationHeight = 105L
        private var mempoolReads = 0

        /** The funding transaction also pays [other], so it touches both tracked addresses. */
        var shared = false

        /** More unconfirmed transactions than Esplora lists: the summary counts all of them, the list stops at 50. */
        var busyMempool = 0

        /** First listed unconfirmed transaction; earlier ones are still counted but no longer listed. */
        var busyOffset = 0

        private fun busy(index: Int): String =
            """
            {"txid":"${index.toString(16).padStart(64, 'd')}","vin":[{"txid":"${"e".repeat(64)}","vout":$index,
            "prevout":{"scriptpubkey_address":"1BoatSLRHtKNngkdXEeobR76b53LETtpyT","value":1000}}],
            "vout":[{"scriptpubkey_address":"$address","value":250}],"fee":750,"status":{"confirmed":false}}
            """.trimIndent().replace("\n", "")

        private fun transaction(
            id: String,
            height: Long,
            value: Long,
        ): String =
            """
            {"txid":"$id","vin":[{"is_coinbase":true}],"vout":[{"scriptpubkey_address":"$address","value":$value}${
                if (shared && id == txid) ",{\"scriptpubkey_address\":\"$other\",\"value\":400}" else ""
            }],"fee":0,
            "status":{"confirmed":true,"block_time":1,"block_height":$height,"block_hash":"${blockHash(height)}"}}
            """.trimIndent().replace("\n", "")

        private fun funding(): String = transaction(txid, 100, 1000)

        private fun chainPayloads(): List<String> {
            val later = transaction("c".repeat(64), 105, 500).takeIf { extraTransaction }
            val confirmed = transaction("d".repeat(64), confirmationHeight, 250).takeIf { confirmsDuringScan && mempoolReads > 0 }
            return listOfNotNull(later, confirmed, funding())
        }

        private fun pending(): String =
            """
            {"txid":"${"d".repeat(64)}","vin":[{"txid":"${"e".repeat(64)}","vout":0,
            "prevout":{"scriptpubkey_address":"1BoatSLRHtKNngkdXEeobR76b53LETtpyT","value":1000}}],
            "vout":[{"scriptpubkey_address":"$address","value":250}],"fee":750,"status":{"confirmed":false}}
            """.trimIndent().replace("\n", "")

        val transport =
            EsploraTransport { path ->
                calls.add(path)
                when {
                    path == "/blocks/tip/hash" -> canonical(tipHeight)
                    path == "/block/${canonical(tipHeight)}" -> """{"id":"${canonical(tipHeight)}","height":$tipHeight}"""
                    path.startsWith("/block-height/") -> canonical(path.removePrefix("/block-height/").toLong())
                    path == "/address/$address" ->
                        """{"chain_stats":{"tx_count":${chainPayloads().size}},"mempool_stats":{"tx_count":${if (busyMempool > 0) {
                            busyMempool
                        } else if (pendingTransaction) {
                            1
                        } else {
                            0
                        }}}}"""
                    path == "/address/$address/txs/mempool" && busyMempool > 0 ->
                        "[${(busyOffset until minOf(busyMempool, busyOffset + 50)).joinToString(",") { busy(it) }}]"
                    path == "/address/$address/txs/mempool" && confirmsDuringScan ->
                        if (mempoolReads++ == 0) {
                            tipHeight = maxOf(tipHeight, confirmationHeight)
                            "[${pending()}]"
                        } else {
                            "[]"
                        }
                    path == "/address/$address/txs/mempool" -> if (pendingTransaction) "[${pending()}]" else "[]"
                    path == "/address/$address/txs/chain" -> "[${chainPayloads().joinToString(",")}]"
                    path == "/address/$address/txs/chain/$txid" -> "[]"
                    path == "/address/$address/utxo" -> utxoResponse(address, chainPayloads())
                    path == "/address/$other" -> """{"chain_stats":{"tx_count":${if (shared) 1 else 0}},"mempool_stats":{"tx_count":0}}"""
                    path == "/address/$other/txs/mempool" -> "[]"
                    path == "/address/$other/txs/chain" -> if (shared) "[${funding()}]" else "[]"
                    path == "/address/$other/txs/chain/$txid" -> "[]"
                    path == "/address/$other/utxo" -> if (shared) utxoResponse(other, listOf(funding())) else "[]"
                    else -> error("Unexpected provider request: $path")
                }
            }
    }

    protected fun acceptedData(db: BundledSqliteDatabase): Map<String, List<List<String?>>> =
        listOf(
            "ledger_activities",
            "ledger_movements",
            "ledger_sources",
            "raw_records",
            "raw_revisions",
            "raw_observations",
            "bitcoin_graph_snapshots",
            "bitcoin_graph_scope",
            "bitcoin_graph_transactions",
            "bitcoin_graph_outputs",
            "bitcoin_graph_owned_outputs",
        ).associateWith { table -> db.query("SELECT * FROM $table ORDER BY rowid") }

    /**
     * The accepted ledger and graph. Raw provider observations are evidence that a scan stores before it is applied, so a
     * rejected scan may add them while the accepted state stays unchanged.
     */
    protected fun acceptedLedgerAndGraph(db: BundledSqliteDatabase) = acceptedData(db).filterKeys { !it.startsWith("raw_") }

    protected fun initialScan(
        app: PortfolioApplication,
        db: BundledSqliteDatabase,
        provider: ChainProvider,
    ) {
        assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
        assertEquals(1, app.snapshot().activityTotal)
        val saved = assertNotNull(BitcoinGraphRepository(db).latest())
        assertEquals(BitcoinBlockAnchor(110, blockHash(110)), saved.anchor)
        assertEquals(
            BitcoinBlockAnchor(100, blockHash(100)),
            saved.graph.transactions
                .getValue(txid)
                .block,
        )
        provider.calls.clear()
    }
}
