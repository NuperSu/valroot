package io.valroot.ui.host

import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.application.LandingPage
import io.valroot.core.application.NavigationDestination
import io.valroot.core.application.NavigationPreferences
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.ByteArraySource
import io.valroot.core.model.ActivityId
import io.valroot.core.model.EventId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupWorkflowTest {
    private val directory: Path = Files.createTempDirectory("valroot-restore")
    private val file: Path = directory.resolve("portfolio.sqlite")

    private object Immediate : HostThreads {
        override fun data(block: () -> Unit) = block()

        override fun secret(block: () -> Unit) = block()

        override fun main(block: () -> Unit) = block()
    }

    private class Host(
        private val file: Path,
    ) : RestoreHost {
        var db = BundledSqliteDatabase(file.toString())
        var app = PortfolioApplication(db) { 1_700_000_000_000 }
        var paused = false
        var rescheduled = 0
        var reopenFailures = 0
        override var files: DatabaseFiles = JvmDatabaseFiles(file)

        override fun <T> onData(task: () -> T): T = task()

        override fun current() = app

        override fun pauseBackgroundWork(app: PortfolioApplication) {
            paused = true
        }

        override fun resumeBackgroundWork() {
            paused = false
        }

        override fun <T> underWriteGate(block: () -> T): T = block()

        override fun closeLive() = db.close()

        override fun reopenLive() {
            if (reopenFailures > 0) {
                reopenFailures--
                throw IllegalStateException("The database could not be opened")
            }
            db = BundledSqliteDatabase(file.toString())
        }

        override fun publishFresh() {
            app = PortfolioApplication(db) { 1_700_000_000_000 }
        }

        override fun afterRestore(app: PortfolioApplication) {
            rescheduled++
        }
    }

    private val host = Host(file)
    private val progress = MutableStateFlow<String?>(null)
    private val workflow = BackupWorkflow(host, Immediate, progress)

    @AfterTest fun cleanUp() {
        runCatching { host.db.close() }
        directory.toFile().deleteRecursively()
    }

    private fun backupOfDemoData(password: String): ByteArray {
        host.app.demo.seed()
        val archive = host.app.backup.export(password.toCharArray())
        host.app.backup.wipe()
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isEmpty(),
        )
        return archive
    }

    private fun restore(
        archive: ByteArray,
        password: String,
        exclusive: (() -> Unit, () -> Unit) -> Boolean = { task, released ->
            task()
            released()
            true
        },
    ): String {
        var message = ""
        workflow.restore(password, exclusive, { read -> read(ByteArraySource(archive)) }) { message = it }
        return message
    }

    @Test fun erasureWaitsForExclusiveWorkAndClearsEncryptedAncestryWhilePaused() {
        host.app.demo.seed()
        val ancestry = directory.resolve(".valroot-sync-base-example.valroot")
        Files.writeString(ancestry, "encrypted archive")
        var pending: (() -> Unit)? = null
        var released: (() -> Unit)? = null
        var result: Boolean? = null
        workflow.erase({ task, complete ->
            pending = task
            released = complete
            true
        }, {
            assertTrue(host.paused)
            DeviceSyncWorkflow.forgetBaselines(directory)
        }) { result = it }
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isNotEmpty(),
        )
        assertTrue(Files.exists(ancestry))
        assertNull(result)
        pending!!()
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isEmpty(),
        )
        assertFalse(Files.exists(ancestry))
        assertFalse(host.paused)
        assertNull(result)
        released!!()
        assertEquals(true, result)
        assertEquals(1, host.rescheduled)
        assertNull(progress.value)
    }

    @Test fun refusedErasurePreservesDataAndAncestry() {
        host.app.demo.seed()
        var forgot = false
        var result: Boolean? = null
        workflow.erase({ _, _ -> false }, { forgot = true }) { result = it }
        assertEquals(false, result)
        assertFalse(forgot)
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isNotEmpty(),
        )
        assertNull(progress.value)
    }

    @Test fun startupRemovesOnlyInterruptedRestoreAndSyncFiles() {
        val staging =
            java.nio.file.Path
                .of(JvmDatabaseFiles(file).createStaging())
        val owned =
            listOf(staging, directory.resolve(".valroot-device-input-123.tmp"), directory.resolve(".valroot-download-456.tmp")) +
                listOf("-shm", "-wal", "-journal").map { directory.resolve(staging.fileName.toString() + it) }
        val keep = listOf("restore-personal.sqlite", ".valroot-sync-base-example.valroot", "restore-123.sqlite.bak").map(directory::resolve)
        (owned.drop(1) + keep).forEach { Files.createFile(it) }
        JvmDatabaseFiles.clearAbandonedStaging(directory)
        assertTrue(owned.none { Files.exists(it) })
        assertTrue(keep.all { Files.exists(it) })
        assertTrue(Files.exists(file))
    }

    @Test fun suggestedBackupNamesCarryTheDate() {
        kotlin.test.assertEquals("valroot-backup-2027-01-15.valroot", backupFileName(1_800_000_000_000L))
    }

    @Test fun aRestoreReplacesTheDataAndReschedules() {
        val archive = backupOfDemoData("backup password")
        assertEquals("Backup restored", restore(archive, "backup password"))
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isNotEmpty(),
        )
        assertEquals(1, host.rescheduled)
        assertFalse(host.paused)
        assertNull(progress.value)
        assertEquals(listOf("portfolio.sqlite"), directory.toFile().list()!!.filter { !it.endsWith("-wal") && !it.endsWith("-shm") })
    }

    @Test fun aWrongPasswordLeavesTheLiveDataAndExplainsWhy() {
        val archive = backupOfDemoData("backup password")
        host.app.demo.seed()
        assertEquals("Wrong password or damaged backup", restore(archive, "other password"))
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isNotEmpty(),
        )
        assertEquals(0, host.rescheduled)
        assertFalse(host.paused)
    }

    @Test fun anotherConnectionStillWritingStopsTheSwap() {
        val archive = backupOfDemoData("backup password")
        // A second connection keeps the write-ahead log alive after the live one closes.
        BundledSqliteDatabase(file.toString()).use { other ->
            other.execute("INSERT OR REPLACE INTO application_settings VALUES ('held', 'x')")
            assertEquals("Valroot is still writing; retry the restore", restore(archive, "backup password"))
        }
        assertTrue(
            host.app
                .snapshot()
                .activities
                .isEmpty(),
            "the live data is unchanged and usable again",
        )
    }

    /** Files a restore leaves beside the live database; none after any outcome. */
    private fun stagingFiles() =
        directory
            .toFile()
            .list()
            .orEmpty()
            .filter { it.startsWith("restore-") }

    /** The live files, except that [fail] stands in for one step. */
    private fun failing(fail: String) =
        object : DatabaseFiles by JvmDatabaseFiles(file) {
            override fun createStaging(): String =
                if (fail ==
                    "staging"
                ) {
                    throw java.io.IOException("No space left on device")
                } else {
                    JvmDatabaseFiles(file).createStaging()
                }

            override fun replaceLive(staging: String) =
                if (fail == "swap") throw java.io.IOException("No space left on device") else JvmDatabaseFiles(file).replaceLive(staging)
        }

    @Test fun aFailureBeforeTheSwapLeavesTheLiveDataUsable() {
        for (step in listOf("staging", "swap")) {
            val archive = backupOfDemoData("backup password")
            host.app.reload()
            host.files = failing(step)
            assertEquals("Could not restore backup", restore(archive, "backup password"), step)
            // The live database is the one from before the restore, open and usable; nothing of the backup is left.
            assertTrue(
                host.app
                    .snapshot()
                    .activities
                    .isEmpty(),
                step,
            )
            host.app.demo.seed()
            assertTrue(
                host.app
                    .snapshot()
                    .activities
                    .isNotEmpty(),
                step,
            )
            assertFalse(host.paused, step)
            assertEquals(0, host.rescheduled, step)
            assertEquals(emptyList(), stagingFiles(), step)
            host.app.backup.wipe()
            host.files = JvmDatabaseFiles(file)
        }
    }

    @Test fun aDatabaseThatCannotBeReopenedAfterTheSwapAsksToReopenTheApp() {
        val archive = backupOfDemoData("backup password")
        host.reopenFailures = 1
        assertEquals("Backup restored; reopen the app to load it", restore(archive, "backup password"))
        assertFalse(host.paused)
        assertEquals(emptyList(), stagingFiles())
        // Reopening, as a restart does, finds the restored data.
        BundledSqliteDatabase(file.toString()).use { reopened ->
            assertTrue(
                PortfolioApplication(reopened) { 1_700_000_000_000 }
                    .snapshot()
                    .activities
                    .isNotEmpty(),
            )
        }
    }

    @Test fun aBusySyncDefersTheRestore() {
        val archive = backupOfDemoData("backup password")
        assertEquals("Wait for the active sync to finish, then restore", restore(archive, "backup password") { _, _ -> false })
        assertNull(progress.value)
    }

    private class Remote : DeviceSyncRemote {
        var version = 0
        var beforeUpload: (() -> Unit)? = null
        var bodyDownloads = 0
            private set
        private val etag: String get() = "\"version-$version\""
        private var archive: ByteArray? = null

        fun copyArchive(): ByteArray = requireNotNull(archive).copyOf()

        fun restoreEarlierArchive(bytes: ByteArray) {
            archive = bytes.copyOf()
            version++
        }

        override fun download(
            destination: Path,
            knownEtag: String?,
        ): DeviceSyncDownload {
            val current = archive ?: return DeviceSyncDownload.Missing
            if (knownEtag == etag) return DeviceSyncDownload.Unchanged
            Files.write(destination, current)
            bodyDownloads++
            return DeviceSyncDownload.Received(etag)
        }

        override fun upload(
            source: Path,
            previousEtag: String?,
        ): String {
            beforeUpload.also { beforeUpload = null }?.invoke()
            require(previousEtag == etag.takeIf { archive != null }) { "The remote WebDAV file changed" }
            archive = Files.readAllBytes(source)
            version++
            return etag
        }
    }

    private fun deviceSync(target: Host): DeviceSyncWorkflow {
        val backupWork = MutableStateFlow<String?>(null)
        val snapshots = Files.createTempDirectory(directory, "device-sync-")
        return DeviceSyncWorkflow(snapshots, target, Immediate, backupWork, BackupWorkflow(target, Immediate, backupWork)) { _, _ -> false }
    }

    @Test fun deviceSyncTransfersInBothDirectionsAndPreservesDeviceSettings() {
        val remote = Remote()
        val first = deviceSync(host)
        val other = Host(directory.resolve("other.sqlite"))
        try {
            val second = deviceSync(other)
            val endpoint = "https://sync.example/portfolio.valroot"
            val password = "shared backup password"
            host.app.demo.seed()
            host.app.settings.setHideAmounts(true)
            host.app.sources.setConsent(true)
            host.app.backup.saveDeviceSyncState("first-device-key", "first")
            other.app.backup.saveDeviceSyncState("second-device-key", "second")
            val firstNav = NavigationPreferences(listOf(NavigationDestination.PORTFOLIO, NavigationDestination.ACTIVITY))
            val secondNav = NavigationPreferences(listOf(NavigationDestination.FAVORITES, NavigationDestination.ALERTS))
            host.app.settings.setNavigation(firstNav)
            host.app.settings.setLandingPage(LandingPage.INSIGHTS)
            other.app.settings.setNavigation(secondNav)
            other.app.settings.setLandingPage(LandingPage.FAVORITES)

            assertTrue(first.exchange(endpoint, remote, password).contains("published"))
            assertFailsWith<IllegalArgumentException> { second.exchange(endpoint, remote, "incorrect passphrase") }
            assertTrue(
                other.app
                    .snapshot()
                    .activities
                    .isEmpty(),
            )
            assertTrue(second.exchange(endpoint, remote, password).contains("Applied"))
            assertEquals(host.app.snapshot().activities, other.app.snapshot().activities)
            assertEquals("second", other.app.backup.deviceSyncState("second-device-key"))
            assertNull(other.app.backup.deviceSyncState("first-device-key"))
            assertFalse(
                other.app.settings
                    .general()
                    .hideAmounts,
            )
            assertFalse(other.app.sources.consent())
            assertEquals(secondNav, other.app.settings.navigation())
            assertEquals(
                LandingPage.FAVORITES,
                other.app.settings
                    .general()
                    .landing,
            )
            assertEquals("Device sync complete. No changes to transfer.", second.exchange(endpoint, remote, password))
            assertEquals(1, remote.version)

            other.app.settings.setCostBasisMethod(CostBasisMethod.AVERAGE)
            assertTrue(second.exchange(endpoint, remote, password).contains("published"))
            val ancestors =
                Files.walk(directory).use { paths ->
                    paths
                        .filter {
                            it.fileName.toString().startsWith(
                                ".valroot-sync-base-",
                            )
                        }.toList()
                        .associateWith { Files.readAllBytes(it) }
                }
            assertEquals(2, ancestors.size)
            host.files = failing("swap")
            assertEquals("Could not restore backup", first.exchange(endpoint, remote, password))
            for ((path, bytes) in ancestors) assertTrue(Files.readAllBytes(path).contentEquals(bytes))
            host.files = JvmDatabaseFiles(file)
            assertTrue(first.exchange(endpoint, remote, password).contains("Applied"))
            assertEquals(
                CostBasisMethod.AVERAGE,
                host.app.settings
                    .general()
                    .costBasisMethod,
            )
            assertTrue(
                host.app.settings
                    .general()
                    .hideAmounts,
            )
            assertTrue(host.app.sources.consent())
            assertEquals("first", host.app.backup.deviceSyncState("first-device-key"))
            assertEquals(firstNav, host.app.settings.navigation())
            assertEquals(
                LandingPage.INSIGHTS,
                host.app.settings
                    .general()
                    .landing,
            )

            val btc =
                io.valroot.core.model
                    .AssetId("bitcoin:btc")
            val eth =
                io.valroot.core.model
                    .AssetId("coingecko:ethereum")
            host.app.market.setFavorites(setOf(btc))
            other.app.market.setFavorites(setOf(eth))
            assertTrue(second.exchange(endpoint, remote, password).contains("published"))
            assertTrue(first.exchange(endpoint, remote, password).contains("Reconciled"))
            assertEquals(setOf(btc, eth), host.app.market.favorites())
            assertEquals(4, remote.version)
            assertTrue(second.exchange(endpoint, remote, password).contains("Applied"))
            assertEquals(setOf(btc, eth), other.app.market.favorites())
            assertEquals("Device sync complete. No changes to transfer.", first.exchange(endpoint, remote, password))
            assertEquals(4, remote.version)
        } finally {
            other.db.close()
        }
    }

    @Test fun aCachedValidatorStillChecksThePassphraseAndRecoversADamagedAncestor() {
        val remote = Remote()
        val device = deviceSync(host)
        val endpoint = "https://sync.example/portfolio.valroot"
        val password = "shared backup password"
        val same = "Device sync complete. No changes to transfer."
        host.app.demo.seed()
        assertTrue(device.exchange(endpoint, remote, password).contains("published"))
        assertEquals(same, device.exchange(endpoint, remote, password))
        assertEquals(0, remote.bodyDownloads)
        assertEquals(1, remote.version)

        // The server will return 304, but a wrong secret must not authorize replacing the remote archive.
        host.app.settings.setCostBasisMethod(CostBasisMethod.AVERAGE)
        assertFailsWith<IllegalArgumentException> { device.exchange(endpoint, remote, "incorrect passphrase") }
        assertEquals(1, remote.bodyDownloads)
        assertEquals(1, remote.version)
        assertTrue(device.exchange(endpoint, remote, password).contains("published"))
        assertEquals(1, remote.bodyDownloads)
        assertEquals(2, remote.version)

        val ancestor =
            Files.walk(directory).use { paths ->
                paths.filter { it.fileName.toString().startsWith(".valroot-sync-base-") }.toList().single()
            }
        Files.write(ancestor, "interrupted archive".encodeToByteArray())
        assertEquals(same, device.exchange(endpoint, remote, password))
        assertEquals(2, remote.bodyDownloads)
        assertEquals(same, device.exchange(endpoint, remote, password))
        assertEquals(2, remote.bodyDownloads)
        assertEquals(2, remote.version)
    }

    @Test fun aConcurrentUploadIsNotOverwrittenAndRetryConverges() {
        val remote = Remote()
        val first = deviceSync(host)
        val other = Host(directory.resolve("other.sqlite"))
        try {
            val second = deviceSync(other)
            val endpoint = "https://sync.example/portfolio.valroot"
            val password = "shared backup password"
            val btc =
                io.valroot.core.model
                    .AssetId("bitcoin:btc")
            val eth =
                io.valroot.core.model
                    .AssetId("coingecko:ethereum")
            host.app.demo.seed()
            assertTrue(first.exchange(endpoint, remote, password).contains("published"))
            assertTrue(second.exchange(endpoint, remote, password).contains("Applied"))
            host.app.market.setFavorites(setOf(btc))
            other.app.market.setFavorites(setOf(eth))
            remote.beforeUpload = { assertTrue(second.exchange(endpoint, remote, password).contains("published")) }

            val stale = assertFailsWith<IllegalArgumentException> { first.exchange(endpoint, remote, password) }
            assertTrue(stale.message.orEmpty().contains("changed"))
            assertEquals(2, remote.version)
            assertEquals(setOf(btc), host.app.market.favorites())
            assertEquals(setOf(eth), other.app.market.favorites())

            assertTrue(first.exchange(endpoint, remote, password).contains("Reconciled"))
            assertTrue(second.exchange(endpoint, remote, password).contains("Applied"))
            assertEquals(3, remote.version)
            assertEquals(setOf(btc, eth), host.app.market.favorites())
            assertEquals(setOf(btc, eth), other.app.market.favorites())
        } finally {
            other.db.close()
        }
    }

    @Test fun aKnownOlderServerArchiveCannotSilentlyEraseANewTransaction() {
        val remote = Remote()
        val device = deviceSync(host)
        val endpoint = "https://sync.example/portfolio.valroot"
        val password = "shared backup password"
        host.app.demo.seed()
        assertTrue(device.exchange(endpoint, remote, password).contains("published"))
        val earlier = remote.copyArchive()

        val original =
            host.app
                .snapshot()
                .activities
                .first { it.activity.id.value == "demo-deposit" }
                .activity
        val newId = ActivityId("rollback-proof")
        host.app.transactions.saveManualActivity(
            original.copy(
                id = newId,
                orderingKey = newId.value,
                movements = original.movements.mapIndexed { index, movement -> movement.copy(id = EventId("rollback-proof-$index")) },
            ),
        )
        assertTrue(device.exchange(endpoint, remote, password).contains("published"))
        assertEquals(2, remote.version)

        fun retained() = host.db.query("SELECT 1 FROM ledger_activities WHERE id=?", listOf(newId.value)).isNotEmpty()
        assertTrue(retained())

        remote.restoreEarlierArchive(earlier)
        val blocked = assertFailsWith<DeviceSyncWorkflow.ReviewRequired> { device.exchange(endpoint, remote, password) }
        val conflict = blocked.conflicts.single()
        assertTrue(conflict.description.contains("previously synced"))
        assertEquals(3, remote.version)
        assertTrue(retained())

        val preserved = device.exchange(endpoint, remote, password, mapOf(conflict.id to false))
        assertTrue(preserved.contains("published"))
        assertEquals(4, remote.version)
        assertTrue(retained())

        // A deliberate rollback remains possible, but only after review of the actual older copy.
        remote.restoreEarlierArchive(earlier)
        val repeat = assertFailsWith<DeviceSyncWorkflow.ReviewRequired> { device.exchange(endpoint, remote, password) }
        assertTrue(retained())
        val accepted = device.exchange(endpoint, remote, password, mapOf(repeat.conflicts.single().id to true))
        assertTrue(accepted.contains("Applied"))
        assertFalse(retained())
    }

    @Test fun deviceSyncMergesAnUnlinkedPortfolioAndDoesNotRecreateAMissingRemoteFile() {
        val remote = Remote()
        val device = deviceSync(host)
        val endpoint = "https://sync.example/portfolio.valroot"
        val password = "shared backup password"
        host.app.demo.seed()
        assertTrue(device.exchange(endpoint, remote, password).contains("published"))
        val unlinked = Host(directory.resolve("unlinked.sqlite"))
        try {
            unlinked.app.demo.seed()
            unlinked.app.snapshot()
            host.app.snapshot()
            unlinked.db.execute("INSERT INTO price_series(id,provider,quote,key) VALUES(1,'kraken','USD','bitcoin:btc')")
            unlinked.db.execute(
                "INSERT INTO price_points(id,observed_at,value) VALUES ((1 << 43) + 1700000000000,1700000000000,'42000.125')",
            )
            assertTrue(deviceSync(unlinked).exchange(endpoint, remote, password).startsWith("Device sync complete."))
            assertEquals(
                "42000.125",
                unlinked.db
                    .query("SELECT value FROM price_points")
                    .single()
                    .single(),
            )
            assertEquals(2, remote.version)
            assertTrue(device.exchange(endpoint, remote, password).startsWith("Device sync complete."))
            assertEquals(
                "42000.125",
                host.db
                    .query("SELECT value FROM price_points")
                    .single()
                    .single(),
            )

            val missing = Remote()
            assertTrue(device.exchange(endpoint, missing, password).contains("missing"))
            assertEquals(0, missing.version)
        } finally {
            unlinked.db.close()
        }
    }
}
