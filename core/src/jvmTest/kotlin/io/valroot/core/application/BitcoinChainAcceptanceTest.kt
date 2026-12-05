package io.valroot.core.application

import io.valroot.core.backup.PortableBackup
import io.valroot.core.bitcoin.BITCOIN_MAINNET
import io.valroot.core.bitcoin.BitcoinBlockAnchor
import io.valroot.core.bitcoin.BitcoinGraphRepository
import io.valroot.core.bitcoin.BitcoinProviderException
import io.valroot.core.bitcoin.BitcoinProviderFailure
import io.valroot.core.bitcoin.BitcoinScanStage
import io.valroot.core.bitcoin.EsploraTransport
import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BitcoinChainAcceptanceTest : BitcoinChainFixture() {
    @Test
    fun unchangedProviderSkipsHistoryAndLeavesAcceptedDataIdentical() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))

            assertTrue(app.sources.lastRefreshSkipped())
            assertEquals(before, acceptedData(db))
            assertEquals(1, app.snapshot().activityTotal)
            assertNotNull(app.sources.lastSuccessMillis())
            assertEquals(listOf("/address/$address"), provider.calls.filter { it.startsWith("/address/") })
            assertTrue(provider.calls.none { it.endsWith("/txs/chain") || it.endsWith("/utxo") }, provider.calls.toString())
        }
    }

    /** A check that finds nothing new saves no snapshot, yet the account still counts as synced at that check. */
    @Test
    fun aCheckWithNothingNewStillMarksTheAccountSynced() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val account = AccountId("account")
            // The account's first own refresh records its scope; the second finds nothing new.
            app.bitcoin.refresh(provider.transport, accounts = setOf(account))
            db.execute("UPDATE bitcoin_graph_snapshots SET observed_at='1970-01-02T00:00:00Z'")
            db.execute("DELETE FROM application_settings WHERE key LIKE 'bitcoin_checked:%'")
            db.execute("UPDATE application_settings SET value='false' WHERE key='source_last_refresh_skipped'")

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, accounts = setOf(account)))

            // The account's own refresh reports its skip, and its last sync is this check, not the old snapshot.
            assertTrue(app.sources.lastRefreshSkipped())
            assertEquals(15552000000L, app.bitcoin.lastCheckedMillis(account))
            assertEquals(
                15552000000L,
                app.analytics
                    .accountOverview()
                    .single { it.account.id == account }
                    .lastSyncMillis,
            )
        }
    }

    @Test
    fun newTransactionForcesFullScanThatAppliesIt() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            provider.extraTransaction = true

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))

            assertFalse(app.sources.lastRefreshSkipped())
            assertTrue("/address/$address/txs/chain" in provider.calls, provider.calls.toString())
            assertEquals(2, app.snapshot().activityTotal)
        }
    }

    @Test
    fun anAddressWithMoreUnconfirmedTransactionsThanEsploraListsStillCompletes() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            provider.busyMempool = 60
            // Confirmed history is complete; the 50 visible pending transactions are accepted and the cap is recorded.
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            val snapshot = app.snapshot()
            assertEquals(50, snapshot.pendingCount)
            assertEquals(1, snapshot.sourceStatus.pendingCapped)
            assertEquals(null, snapshot.sourceStatus.lastError)
        }
    }

    @Test
    fun pendingTransactionsNoLongerListedInABusyMempoolAreNotReversed() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            provider.busyMempool = 60
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            // The provider now lists transactions 5..54; 0..4 are still unconfirmed but outside the 50-entry list.
            provider.busyOffset = 5
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            assertEquals(55, app.snapshot().pendingCount)
        }
    }

    @Test
    fun pendingTransactionAtLastScanForcesFullScanOnNextRefresh() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            provider.pendingTransaction = true
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            provider.calls.clear()

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))

            assertFalse(app.sources.lastRefreshSkipped())
            assertTrue("/address/$address/txs/chain" in provider.calls, provider.calls.toString())
        }
    }

    @Test
    fun changedProviderOrRecoveryForcesFullScan() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)

            app.sources.setEndpoint("https://other.example/api")
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            assertFalse(app.sources.lastRefreshSkipped())
            assertTrue("/address/$address/txs/chain" in provider.calls, provider.calls.toString())

            provider.calls.clear()
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, recoverHistory = true))
            assertFalse(app.sources.lastRefreshSkipped())
            assertTrue("/address/$address/txs/chain" in provider.calls, provider.calls.toString())
        }
    }

    @Test
    fun shallowReorganizationWithProvenAncestorAcceptsReplacementSnapshot() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            provider.tipHeight = 111
            provider.changedBlocks[110] = "b".repeat(64)

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            val repository = BitcoinGraphRepository(db)
            assertEquals(2, repository.snapshots().size)
            assertEquals(BitcoinBlockAnchor(111, blockHash(111)), repository.latest()?.anchor)
            assertEquals(1, app.snapshot().activityTotal)
            assertTrue("/block-height/100" in provider.calls)
        }
    }

    @Test
    fun deepReorganizationPreservesAcceptedLedgerAndGraphSnapshot() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)
            provider.tipHeight = 250
            provider.changedBlocks[110] = "b".repeat(64)

            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.REORG_RECOVERY_REQUIRED, failure.reason)
            assertEquals(before, acceptedData(db))
            assertEquals(1, app.snapshot().activityTotal)
            assertTrue("/block-height/100" !in provider.calls)
        }
    }

    @Test
    fun explicitDeepRecoveryEstablishesBaselineAndAllowsNormalRefresh() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            provider.tipHeight = 250
            provider.changedBlocks[110] = "b".repeat(64)

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, recoverHistory = true))
            val repository = BitcoinGraphRepository(db)
            assertEquals(2, repository.snapshots().size)
            assertEquals(BitcoinBlockAnchor(110, blockHash(110)), repository.snapshot(1)?.anchor)
            assertEquals(listOf(250L, 100L), repository.anchors().map { it.height })
            provider.calls.clear()
            provider.tipHeight = 251
            provider.extraTransaction = true
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            assertTrue("/block-height/110" !in provider.calls)
            assertTrue("/block-height/250" in provider.calls)
            assertEquals(3, repository.snapshots().size)
        }
    }

    @Test
    fun failedRecoveryRetainsAcceptedDataAndDoesNotAdvanceBaseline() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)
            provider.tipHeight = 250
            provider.changedBlocks[110] = "b".repeat(64)
            val inconsistent =
                EsploraTransport { path ->
                    if (path == "/address/$address") {
                        """{"chain_stats":{"tx_count":2},"mempool_stats":{"tx_count":0}}"""
                    } else {
                        provider.transport.get(path)
                    }
                }
            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(inconsistent, recoverHistory = true) }
            assertEquals(BitcoinProviderFailure.HISTORY_CHANGED, failure.reason)
            assertEquals(before, acceptedData(db))
            assertTrue(db.query("SELECT value FROM application_settings WHERE key LIKE 'bitcoin_graph_baseline:%'").isEmpty())
            val normalFailure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.REORG_RECOVERY_REQUIRED, normalFailure.reason)
        }
    }

    @Test
    fun recoveryDiscardsCompletedScratchHistoryFromAnInterruptedAttempt() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            provider.tipHeight = 250
            provider.changedBlocks[110] = "b".repeat(64)
            val unavailable =
                EsploraTransport { path ->
                    if (path == "/address/$address/utxo") throw BitcoinProviderException(BitcoinProviderFailure.OFFLINE)
                    provider.transport.get(path)
                }
            assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(unavailable, recoverHistory = true) }
            assertEquals(1, BitcoinGraphRepository(db).snapshots().size)
            provider.calls.clear()
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, recoverHistory = true))
            assertTrue("/address/$address/txs/chain" in provider.calls)
            assertTrue("/address/$address/txs/mempool" in provider.calls)
            assertEquals(2, BitcoinGraphRepository(db).snapshots().size)
        }
    }

    @Test
    fun recoveryRetainsBlockAndFinalTipValidation() {
        for (movingTip in listOf(false, true)) {
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setUp(db)
                val provider = ChainProvider()
                initialScan(app, db, provider)
                val before = acceptedData(db)
                provider.tipHeight = 250
                provider.changedBlocks[110] = "b".repeat(64)
                if (!movingTip) provider.changedBlocks[100] = "c".repeat(64)
                val inconsistent =
                    EsploraTransport { path ->
                        provider.transport.get(path).also {
                            if (movingTip && path == "/block-height/100") provider.changedBlocks[250] = "d".repeat(64)
                        }
                    }
                val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(inconsistent, recoverHistory = true) }
                assertEquals(BitcoinProviderFailure.REORGANIZED, failure.reason)
                assertEquals(before, acceptedData(db))
                assertTrue(db.query("SELECT value FROM application_settings WHERE key LIKE 'bitcoin_graph_baseline:%'").isEmpty())
            }
        }
    }

    @Test
    fun lowerRecoveryBaselineSurvivesPortableBackupAndNormalRefresh() {
        val archive =
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setUp(db)
                val provider = ChainProvider()
                initialScan(app, db, provider)
                provider.tipHeight = 109
                assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, recoverHistory = true))
                assertEquals(listOf(109L, 100L), BitcoinGraphRepository(db).anchors().map { it.height })
                assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
                PortableBackup.discover(db).export(db)
            }
        BundledSqliteDatabase(":memory:").use { restored ->
            PortfolioApplication(restored) { 15552000000L }
            PortableBackup.discover(restored).restoreToStaging(restored, archive)
            val app = PortfolioApplication(restored) { 15552000000L }
            val provider =
                ChainProvider().apply {
                    tipHeight = 109
                    extraTransaction = true
                }
            assertEquals(listOf(109L, 100L), BitcoinGraphRepository(restored).anchors().map { it.height })
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            // The restored snapshot count is 2: the source's no-change refresh skipped and recorded no snapshot.
            assertEquals(3, BitcoinGraphRepository(restored).snapshots().size)
            assertEquals(2, app.snapshot().activityTotal)
        }
    }

    @Test
    fun staleAnchorsWithoutProvenAncestorPreserveAcceptedData() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)
            provider.tipHeight = 111
            provider.changedBlocks[110] = "b".repeat(64)
            provider.changedBlocks[100] = "c".repeat(64)

            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.REORG_RECOVERY_REQUIRED, failure.reason)
            assertEquals(before, acceptedData(db))
        }
    }

    @Test
    fun laggingProviderPreservesAcceptedLedgerAndGraphSnapshot() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)
            provider.tipHeight = 109

            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.LAGGING_CHAIN, failure.reason)
            assertEquals(before, acceptedData(db))
            assertTrue(provider.calls.none { it.startsWith("/address/") })
        }
    }

    @Test
    fun addingAnAddressKeepsTheLagGuardOfTheEarlierScan() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)
            app.accounts.saveTarget(
                TrackingTarget(
                    TrackingTargetId("second"),
                    AccountId("account"),
                    TargetIdentity(BITCOIN_MAINNET, "address", other),
                    TargetRole.LEAF,
                    "Second address",
                ),
            )
            provider.tipHeight = 109

            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.LAGGING_CHAIN, failure.reason)
            assertEquals(before, acceptedData(db))
            assertTrue(provider.calls.none { it.startsWith("/address/") })
        }
    }

    @Test
    fun aTransactionThatConfirmsDuringTheScanIsAccepted() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            for (height in listOf(105L, 111L)) {
                // At 111 the confirming block is mined after the scan started at 110.
                val provider =
                    ChainProvider().apply {
                        confirmsDuringScan = true
                        confirmationHeight = height
                    }
                assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, recoverHistory = true))
                assertEquals(2, app.snapshot().activityTotal)
            }
        }
    }

    @Test
    fun pausingAnAddressKeepsItsMovementsInTransactionsFoundThroughAnother() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider().apply { shared = true }
            val second = AccountId("second")
            app.accounts.saveAccount(Account(second, OwnerId("owner"), "Second", AccountKind.WALLET))
            val target = otherTarget(second)
            app.accounts.saveTarget(target)
            assertEquals(listOf(JobState.COMPLETED, JobState.COMPLETED), app.bitcoin.refresh(provider.transport))

            fun funding() =
                app
                    .snapshot()
                    .activities
                    .single { it.activity.id.value == "bitcoin:$txid" }
                    .activity
            assertEquals(setOf(AccountId("account"), second), funding().movements.map { it.accountId }.toSet())
            app.accounts.saveTarget(target.copy(enabled = false))
            provider.tipHeight = 115
            provider.extraTransaction = true
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            assertEquals(setOf(AccountId("account"), second), funding().movements.map { it.accountId }.toSet())
        }
    }

    @Test
    fun returningToAnEarlierAddressSetKeepsTheNewerScansLagGuard() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            // A alone is accepted at 110 by the initial scan; then A+B is accepted at 115.
            initialScan(app, db, provider)
            val second = otherTarget(AccountId("account"))
            app.accounts.saveTarget(second)
            provider.tipHeight = 115
            assertEquals(listOf(JobState.COMPLETED, JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            // Back to A alone, whose own checkpoint is 110, with a provider at 112: still behind what was accepted.
            app.accounts.saveTarget(second.copy(enabled = false))
            val before = acceptedData(db)
            provider.tipHeight = 112

            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.LAGGING_CHAIN, failure.reason)
            assertEquals(before, acceptedData(db))
        }
    }

    @Test
    fun lowerRecoveryResetsContinuityForEveryAddressSet() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            val repository = BitcoinGraphRepository(db)
            initialScan(app, db, provider)
            val second = otherTarget(AccountId("account"))
            app.accounts.saveTarget(second)
            provider.tipHeight = 115
            assertEquals(listOf(JobState.COMPLETED, JobState.COMPLETED), app.bitcoin.refresh(provider.transport))

            app.accounts.saveTarget(second.copy(enabled = false))
            provider.tipHeight = 109
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport, recoverHistory = true))
            assertEquals(listOf(109L, 100L), repository.anchors().map { it.height })
            assertEquals(listOf(110L, 115L, 109L), repository.snapshots().map { it.anchor.height })
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))

            app.accounts.saveTarget(second)
            provider.tipHeight = 108
            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.LAGGING_CHAIN, failure.reason)
            provider.tipHeight = 109
            assertEquals(listOf(JobState.COMPLETED, JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
        }
    }

    @Test
    fun longDowntimeAcceptsCanonicalSavedCheckpointBeyondRewindBound() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            provider.tipHeight = 500
            provider.extraTransaction = true

            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            val repository = BitcoinGraphRepository(db)
            assertEquals(2, repository.snapshots().size)
            assertEquals(BitcoinBlockAnchor(500, blockHash(500)), repository.latest()?.anchor)
            assertEquals(2, app.snapshot().activityTotal)
            assertTrue("/block-height/110" in provider.calls)
        }
    }

    @Test
    fun reorganizationDuringBlockValidationCannotCommitStaleCheckpoint() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedLedgerAndGraph(db)
            provider.tipHeight = 111
            provider.extraTransaction = true
            val movingChain =
                EsploraTransport { path ->
                    provider.transport.get(path).also {
                        if (path == "/block-height/100") provider.changedBlocks[111] = "d".repeat(64)
                    }
                }
            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(movingChain) }
            assertEquals(BitcoinProviderFailure.REORGANIZED, failure.reason)
            assertEquals(before, acceptedLedgerAndGraph(db))
            assertEquals(1, BitcoinGraphRepository(db).snapshots().size)
        }
    }

    @Test
    fun orphanedInterruptedSessionIsDiscardedAndNextRetryAcceptsFreshHistory() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedLedgerAndGraph(db)
            provider.tipHeight = 111
            provider.extraTransaction = true
            val interrupted =
                EsploraTransport { path ->
                    if (path.endsWith("/utxo")) throw BitcoinProviderException(BitcoinProviderFailure.RATE_LIMITED)
                    provider.transport.get(path)
                }
            val interruptedFailure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(interrupted) }
            assertEquals(BitcoinProviderFailure.RATE_LIMITED, interruptedFailure.reason)
            assertEquals("1", db.query("SELECT COUNT(*) FROM bitcoin_scan_session").single().single())
            assertEquals("2", db.query("SELECT COUNT(*) FROM bitcoin_scan_validated_blocks").single().single())
            assertEquals(before, acceptedLedgerAndGraph(db))

            provider.tipHeight = 112
            provider.changedBlocks[111] = "e".repeat(64)
            val reorgFailure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport) }
            assertEquals(BitcoinProviderFailure.REORGANIZED, reorgFailure.reason)
            assertEquals(before, acceptedLedgerAndGraph(db))
            BitcoinScanStage.SCRATCH_TABLES.forEach { table ->
                assertEquals("0", db.query("SELECT COUNT(*) FROM $table").single().single())
            }

            provider.calls.clear()
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            assertTrue("/address/$address/txs/chain" in provider.calls)
            assertEquals(BitcoinBlockAnchor(112, blockHash(112)), BitcoinGraphRepository(db).latest()?.anchor)
            assertEquals(2, app.snapshot().activityTotal)
        }
    }

    @Test
    fun unverifiedPositionScanRejectsNoncanonicalTransactionBlockBeforeApply() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedLedgerAndGraph(db)
            provider.tipHeight = 111
            provider.changedBlocks[100] = "c".repeat(64)
            provider.extraTransaction = true

            val failure =
                assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(provider.transport, verifyBlockPositions = false) }
            assertEquals(BitcoinProviderFailure.REORGANIZED, failure.reason)
            assertEquals(before, acceptedLedgerAndGraph(db))
            assertTrue("/block-height/100" in provider.calls)
        }
    }

    @Test
    fun endpointChangeDuringInitialTipRequestCannotAttributeOldResponseToNewProvider() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedData(db)
            val endpoints = app.bitcoin.providerEndpoints()
            val changingEndpoint =
                EsploraTransport { path ->
                    provider.transport.get(path).also {
                        if (path == "/blocks/tip/hash") app.sources.setEndpoint("https://different.example/api")
                    }
                }
            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(changingEndpoint) }
            assertEquals(BitcoinProviderFailure.HISTORY_CHANGED, failure.reason)
            assertEquals(listOf("/blocks/tip/hash"), provider.calls)
            assertEquals(before, acceptedData(db))
            assertEquals(endpoints, app.bitcoin.providerEndpoints())
            BitcoinScanStage.SCRATCH_TABLES.forEach { table ->
                assertEquals("0", db.query("SELECT COUNT(*) FROM $table").single().single())
            }
        }
    }

    @Test
    fun endpointChangeAfterBlockVerificationPreservesAcceptedDataAndDiscardsOldStage() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedLedgerAndGraph(db)
            val endpoints = app.bitcoin.providerEndpoints()
            provider.tipHeight = 111
            provider.extraTransaction = true
            val changingEndpoint =
                EsploraTransport { path ->
                    provider.transport.get(path).also {
                        if (path.endsWith("/utxo")) app.sources.setEndpoint("https://different.example/api")
                    }
                }
            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(changingEndpoint) }
            assertEquals(BitcoinProviderFailure.HISTORY_CHANGED, failure.reason)
            assertEquals(before, acceptedLedgerAndGraph(db))
            assertEquals(endpoints, app.bitcoin.providerEndpoints())
            BitcoinScanStage.SCRATCH_TABLES.forEach { table ->
                assertEquals("0", db.query("SELECT COUNT(*) FROM $table").single().single())
            }

            provider.calls.clear()
            assertEquals(listOf(JobState.COMPLETED), app.bitcoin.refresh(provider.transport))
            assertTrue("/address/$address/txs/chain" in provider.calls)
            assertEquals(2, app.bitcoin.providerEndpoints().size)
        }
    }

    @Test
    fun precreatedTransportEndpointMismatchCannotResumePendingOldProviderSession() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedLedgerAndGraph(db)
            val originalEndpoint = app.sources.endpoint()
            provider.tipHeight = 111
            provider.extraTransaction = true
            val interrupted =
                EsploraTransport { path ->
                    if (path.endsWith("/utxo")) throw BitcoinProviderException(BitcoinProviderFailure.RATE_LIMITED)
                    provider.transport.get(path)
                }
            assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(interrupted) }
            assertEquals("1", db.query("SELECT COUNT(*) FROM bitcoin_scan_validation").single().single())
            app.sources.setEndpoint("https://different.example/api")
            provider.calls.clear()

            val failure =
                assertFailsWith<BitcoinProviderException> {
                    app.bitcoin.refresh(provider.transport, providerEndpoint = originalEndpoint)
                }
            assertEquals(BitcoinProviderFailure.HISTORY_CHANGED, failure.reason)
            assertEquals(emptyList(), provider.calls)
            assertEquals(before, acceptedLedgerAndGraph(db))
            BitcoinScanStage.SCRATCH_TABLES.forEach { table ->
                assertEquals("0", db.query("SELECT COUNT(*) FROM $table").single().single())
            }
        }
    }

    @Test
    fun changedWatchedScopeCannotCommitAnInFlightScan() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = ChainProvider()
            initialScan(app, db, provider)
            val before = acceptedLedgerAndGraph(db)
            provider.tipHeight = 111
            provider.extraTransaction = true
            val changingScope =
                EsploraTransport { path ->
                    provider.transport.get(path).also {
                        if (path.endsWith("/utxo")) app.accounts.archiveAccount(AccountId("account"))
                    }
                }
            val failure = assertFailsWith<BitcoinProviderException> { app.bitcoin.refresh(changingScope) }
            assertEquals(BitcoinProviderFailure.HISTORY_CHANGED, failure.reason)
            assertEquals(before, acceptedLedgerAndGraph(db))
            assertEquals(1, BitcoinGraphRepository(db).snapshots().size)
            BitcoinScanStage.SCRATCH_TABLES.forEach { table ->
                assertEquals("0", db.query("SELECT COUNT(*) FROM $table").single().single())
            }
        }
    }
}
