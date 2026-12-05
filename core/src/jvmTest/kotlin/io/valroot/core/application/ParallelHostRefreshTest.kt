package io.valroot.core.application

import io.valroot.core.bitcoin.BitcoinProviderException
import io.valroot.core.bitcoin.BitcoinProviderFailure
import io.valroot.core.connectors.Capability
import io.valroot.core.connectors.Coverage
import io.valroot.core.connectors.IntegrationManifest
import io.valroot.core.evm.EVM_MANIFEST
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.bybit.BYBIT_MANIFEST
import io.valroot.core.model.AccountId
import io.valroot.core.model.NetworkId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.sync.JobState
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Sources refresh at the same time, each on its own connection, and the host still sees every result. A source that
 * fails is reported beside the others; a cancellation stops the refresh.
 */
class ParallelHostRefreshTest {
    private fun connector(
        id: String,
        refresh: (PortfolioApplication) -> Unit,
    ) = object : SourceConnector {
        override val manifest =
            IntegrationManifest(id, setOf(NetworkId("test:$id")), setOf("address"), setOf(Capability.HISTORY), false, Coverage.PARTIAL)

        override fun refresh(
            app: PortfolioApplication,
            options: SourceRefreshOptions,
        ): SourceRefreshOutcome {
            refresh(app)
            return SourceRefreshOutcome(id, listOf(JobState.COMPLETED))
        }
    }

    private fun withFile(block: (String) -> Unit) {
        val file = Files.createTempFile("valroot-parallel", ".sqlite")
        try {
            block(file.toString())
        } finally {
            listOf("", "-wal", "-shm").forEach { Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + it)) }
        }
    }

    @Test fun sourcesRunAtTheSameTimeOnTheirOwnConnectionsAndWritesAreSeenAfterwards() =
        withFile { path ->
            BundledSqliteDatabase(path).use { db ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.snapshot()
                // Each source waits until the other has started: run one after the other, they would never finish.
                val started = CountDownLatch(2)
                val connections = mutableSetOf<PortfolioApplication>()

                fun source(id: String) =
                    connector(id) { own ->
                        synchronized(connections) { connections += own }
                        started.countDown()
                        check(started.await(10, TimeUnit.SECONDS)) { "Sources ran one after the other" }
                        own.settings.setDeviceName("written by $id")
                    }
                val outcomes =
                    HostRefresh(
                        app,
                        openDatabase = { BundledSqliteDatabase(path) },
                    ).run(listOf(source("a"), source("b")), false) {}
                assertEquals(listOf("a", "b"), outcomes.map { it.connector })
                assertEquals(2, connections.size)
                assertTrue(app !in connections)
                assertTrue(
                    app.settings
                        .general()
                        .deviceName
                        .orEmpty()
                        .startsWith("written by "),
                )
            }
        }

    @Test fun everySourceFinishesBeforeTheFirstFailureIsThrown() =
        withFile { path ->
            BundledSqliteDatabase(path).use { db ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.snapshot()
                var finished = false
                val failing = connector("a") { throw RefreshCancelled("cancelled") }
                val slow =
                    connector("b") {
                        Thread.sleep(200)
                        finished = true
                    }
                assertFailsWith<RefreshCancelled> {
                    HostRefresh(app, openDatabase = { BundledSqliteDatabase(path) }).run(listOf(failing, slow), false) {}
                }
                assertTrue(finished)
            }
        }

    /** Runs [connectors] on the parallel path, then on the sequential one, giving each path's outcomes to [check]. */
    private fun bothPaths(
        connectors: (PortfolioApplication) -> List<SourceConnector>,
        check: (PortfolioApplication, () -> List<SourceRefreshOutcome>) -> Unit,
    ) = withFile { path ->
        BundledSqliteDatabase(path).use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.snapshot()
            check(app) { HostRefresh(app, openDatabase = { BundledSqliteDatabase(path) }).run(connectors(app), false) {} }
            check(app) { HostRefresh(app).run(connectors(app), false) {} }
        }
    }

    private fun bitcoin(failure: Exception) =
        object : SourceConnector {
            override val manifest = BITCOIN_MANIFEST

            override fun refresh(
                app: PortfolioApplication,
                options: SourceRefreshOptions,
            ): SourceRefreshOutcome = throw failure
        }

    private fun evm() =
        object : SourceConnector {
            override val manifest = EVM_MANIFEST

            override fun refresh(
                app: PortfolioApplication,
                options: SourceRefreshOptions,
            ) = SourceRefreshOutcome(EVM_MANIFEST.id, listOf(JobState.COMPLETED), listOf("A note from EVM"))
        }

    @Test fun aFailedSourceIsReportedBesideTheOthersOutcomes() =
        bothPaths({ listOf(bitcoin(BitcoinProviderException(BitcoinProviderFailure.TIMEOUT)), evm()) }) { app, refresh ->
            val outcomes = refresh()
            assertEquals(listOf(BITCOIN_MANIFEST.id, EVM_MANIFEST.id), outcomes.map { it.connector })
            assertEquals(listOf(JobState.FAILED), outcomes[0].jobs)
            assertEquals(listOf(JobState.COMPLETED), outcomes[1].jobs)
            val plan = HostRefresh(app)
            // The completed source's new tokens are still linked and priced.
            assertTrue(plan.catalogChanged(outcomes))
            val summary = plan.summary(outcomes, false)
            assertEquals(RefreshSummary.State.ERROR, summary.state)
            assertTrue(summary.message.startsWith("Bitcoin: ${BitcoinProviderFailure.TIMEOUT.userMessage}"), summary.message)
            assertTrue("A note from EVM" in summary.message, summary.message)
        }

    @Test fun aConnectionFailureStillReturnsTheSuccessfulSourceForPricing() {
        for (failure in ConnectionFailure.entries) {
            withFile { path ->
                BundledSqliteDatabase(path).use { db ->
                    val app = PortfolioApplication(db) { 1_800_000_000_000L }
                    app.snapshot()
                    val failNext = AtomicBoolean(true)
                    val plan =
                        HostRefresh(
                            app,
                            openDatabase = {
                                if (failNext.getAndSet(false)) failingConnection(path, failure) else BundledSqliteDatabase(path)
                            },
                        )

                    fun source(id: String) =
                        connector(id) { own ->
                            own.settings.setDeviceName("written by a live source")
                        }
                    val outcomes = plan.run(listOf(source(EVM_MANIFEST.id), source(BYBIT_MANIFEST.id)), false) {}
                    assertEquals(listOf(EVM_MANIFEST.id, BYBIT_MANIFEST.id), outcomes.map { it.connector }, failure.name)
                    assertEquals(setOf(JobState.FAILED, JobState.COMPLETED), outcomes.flatMap { it.jobs }.toSet(), failure.name)
                    assertTrue(plan.catalogChanged(outcomes), failure.name)
                    assertEquals("written by a live source", app.settings.general().deviceName)
                }
            }
        }
    }

    private enum class ConnectionFailure { OPEN, INITIALIZE, CLOSE }

    private fun failingConnection(
        path: String,
        failure: ConnectionFailure,
    ): SqliteDatabase {
        check(failure != ConnectionFailure.OPEN) { "Could not open database" }
        val database = BundledSqliteDatabase(path)
        return object : SqliteDatabase by database {
            override fun execute(
                sql: String,
                arguments: List<String?>,
            ) {
                check(failure != ConnectionFailure.INITIALIZE) { "Could not initialize database" }
                database.execute(sql, arguments)
            }

            override fun close() {
                database.close()
                check(failure != ConnectionFailure.CLOSE) { "Could not close database" }
            }
        }
    }

    @Test fun anUnexpectedFailureShowsOnlyAFixedMessage() =
        bothPaths({ listOf(bitcoin(IllegalStateException("disk I/O error at /home/someone/portfolio.sqlite")), evm()) }) { app, refresh ->
            val summary = HostRefresh(app).summary(refresh(), false)
            assertEquals(RefreshSummary.State.ERROR, summary.state)
            assertTrue(summary.message.startsWith("Bitcoin: Could not finish sync."), summary.message)
            assertTrue("someone" !in summary.message, summary.message)
        }

    @Test fun aCancelledBitcoinRefreshStillCancelsTheRefresh() =
        bothPaths({ listOf(bitcoin(BitcoinProviderException(BitcoinProviderFailure.CANCELLED)), evm()) }) { _, refresh ->
            val cancelled = assertFailsWith<BitcoinProviderException> { refresh() }
            assertEquals(BitcoinProviderFailure.CANCELLED, cancelled.reason)
        }

    @Test fun aCatalogThatCannotBeRefreshedIsNotedAndTheExchangesStillRefresh() =
        withFile { path ->
            BundledSqliteDatabase(path).use { db ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.snapshot()
                val account = AccountId("bybit")
                app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
                app.accounts.saveAccountAndTarget(
                    Account(account, OwnerId("owner"), "Bybit", AccountKind.ACCOUNT),
                    TrackingTarget(
                        TrackingTargetId("bybit"),
                        account,
                        TargetIdentity(ExchangeKind.BYBIT.network, "uid", "1001"),
                        TargetRole.LEAF,
                        "Bybit",
                    ),
                )
                val plan = HostRefresh(app)
                val connectors = plan.connectors(bitcoin = null, refreshCatalog = { error("catalog provider down") })
                assertEquals(1, connectors.size)
                val summary = plan.summary(listOf(SourceRefreshOutcome("bybit", listOf(JobState.COMPLETED))), false)
                assertTrue(HostRefresh.CATALOG_NOT_UPDATED in summary.message, summary.message)
                assertTrue(HostRefresh.CATALOG_NOT_UPDATED !in HostRefresh(app).summary(emptyList(), false).message)
                assertFailsWith<RefreshCancelled> {
                    HostRefresh(app).connectors(bitcoin = null, refreshCatalog = { throw RefreshCancelled("closing") })
                }
            }
        }
}
