package io.valroot.core.application

import io.valroot.core.connectors.Capability
import io.valroot.core.connectors.Coverage
import io.valroot.core.connectors.IntegrationManifest
import io.valroot.core.model.NetworkId
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Sources refresh at the same time, each on its own connection, and the host still sees every result and failure. */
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
}
