package io.valroot.desktop

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.OwnerId
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.SyncPhase
import io.valroot.ui.SyncStatus
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopRestoreTest {
    @Test
    fun restoredRefreshPreferencesKeepAnExplicitDisable() {
        val directory = Files.createTempDirectory("valroot-refresh-preferences-")
        val host = DesktopHost(directory, false)
        try {
            host.updateRefreshPreferences(io.valroot.ui.RefreshPreferences(automaticRefresh = true))
            assertTrue(host.refreshPreferences().automaticRefresh)
            host.updateRefreshPreferences(io.valroot.ui.RefreshPreferences(automaticRefresh = false, wifiOnly = true))
            host.app.value.settings
                .setLockDelay(60_000L)
            assertEquals(false, host.backgroundRefreshEnabled())
            assertEquals(false, host.wifiOnlyRefreshSupported)
            val archive =
                host.app.value.backup
                    .export("password".toCharArray())
            host.updateRefreshPreferences(io.valroot.ui.RefreshPreferences(automaticRefresh = true))
            host.setLockDelay(900_000L)
            assertEquals("Backup restored", restore(host, archive, "password"))
            assertEquals(io.valroot.ui.RefreshPreferences(false, true), host.refreshPreferences())
            assertEquals(900_000L, host.lockDelayMillis)
            assertEquals(
                900_000L,
                host.app.value.settings
                    .lockDelayMillis(),
            )
        } finally {
            host.close()
        }
    }

    @Test
    fun manualPriceRefreshShowsRunningAndRejectsDuplicateRequests() {
        val directory = Files.createTempDirectory("valroot-price-refresh-")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val host =
            DesktopHost(directory, false) { before ->
                { _: String ->
                    before()
                    started.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    "{}"
                }
            }
        try {
            host.app.value.prices
                .setAutomaticConsent(true)
            var first = ""
            host.refreshAutomaticPrices { first = it }
            assertEquals("Price refresh queued.", first)
            assertTrue(started.await(10, TimeUnit.SECONDS))
            assertEquals(io.valroot.ui.PriceRefreshPhase.RUNNING, host.priceRefreshStatus.value)
            var duplicate = ""
            host.refreshAutomaticPrices { duplicate = it }
            assertEquals("A price refresh is already queued or the app is closing.", duplicate)
            release.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (host.priceRefreshStatus.value != io.valroot.ui.PriceRefreshPhase.IDLE && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(io.valroot.ui.PriceRefreshPhase.IDLE, host.priceRefreshStatus.value)
        } finally {
            release.countDown()
            host.close()
        }
    }

    @Test
    fun restoringAutoSyncWithPriceConsentStartsAutomaticRefresh() {
        val directory = Files.createTempDirectory("valroot-price-restore-enable-")
        val requested = CountDownLatch(1)
        val host =
            DesktopHost(directory, false) { before ->
                { _: String ->
                    before()
                    requested.countDown()
                    "{}"
                }
            }
        try {
            val archive =
                BundledSqliteDatabase(":memory:").use { db ->
                    val source = PortfolioApplication(db) { 1000L }
                    source.prices.setAutomaticConsent(true)
                    // Auto-sync is its own saved choice; price consent alone does not start scheduled refresh.
                    source.settings.setRefreshPreferences(automatic = true, wifiOnly = false)
                    source.backup.export("password".toCharArray())
                }
            assertEquals("Backup restored", restore(host, archive, "password"))
            assertTrue(
                host.app.value.prices
                    .automaticConsent(),
            )
            assertTrue(requested.await(10, TimeUnit.SECONDS))
        } finally {
            host.close()
        }
    }

    @Test
    fun restoreWaitsForInFlightAutomaticPriceAndUsesRestoredConsent() {
        val directory = Files.createTempDirectory("valroot-price-restore-")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls =
            java.util.concurrent.atomic
                .AtomicInteger()
        val host =
            DesktopHost(directory, false) { before ->
                { _: String ->
                    before()
                    calls.incrementAndGet()
                    started.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    "{}"
                }
            }
        try {
            host.app.value.prices
                .setAutomaticConsent(true)
            host.updateRefreshPreferences(io.valroot.ui.RefreshPreferences(automaticRefresh = true))
            assertTrue(started.await(10, TimeUnit.SECONDS))
            val archive =
                BundledSqliteDatabase(":memory:").use { db ->
                    val source = PortfolioApplication(db) { 1000L }
                    source.accounts.saveOwner(Owner(OwnerId("restored"), "Restored"))
                    source.backup.export("password".toCharArray())
                }
            val done = CountDownLatch(1)
            var message = ""
            host.restoreBackup(file(archive), "password") {
                message = it
                done.countDown()
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!host.priceReplacementInProgress && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue(host.priceReplacementInProgress)
            assertEquals(1L, done.count)
            release.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals("Backup restored", message)
            assertEquals(
                false,
                host.app.value.prices
                    .automaticConsent(),
            )
            assertEquals(
                listOf(OwnerId("restored")),
                host.app.value
                    .snapshot()
                    .ownership.owners
                    .map { it.id },
            )
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
            host.close()
        }
    }

    /** The host restores from a file the user picks; tests hand it a temporary file. */
    private fun file(archive: ByteArray): java.nio.file.Path =
        Files.createTempFile("valroot-backup-", ".valroot").also {
            Files.write(it, archive)
            it.toFile().deleteOnExit()
        }

    private fun restore(
        host: DesktopHost,
        archive: ByteArray,
        password: String,
    ): String {
        val done = CountDownLatch(1)
        var message = ""
        host.restoreBackup(file(archive), password) {
            message = it
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return message
    }

    private fun sync(
        host: DesktopHost,
        task: (PortfolioApplication) -> Unit,
    ) {
        val done = CountDownLatch(1)
        var result = ""
        host.runSync(SyncStatus(SyncPhase.SYNCING, "Test"), {
            result = it
            done.countDown()
        }) { application ->
            task(application)
            SyncStatus(SyncPhase.SUCCESS, "Complete")
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals("Complete", result)
    }

    @Test
    fun restoreAfterIdleSyncReopensWorkerOnRestoredDatabase() {
        val directory = Files.createTempDirectory("valroot-host-restore-")
        val host = DesktopHost(directory, false)
        try {
            sync(host) { it.accounts.saveOwner(Owner(OwnerId("old"), "Old data")) }
            val archive =
                BundledSqliteDatabase(":memory:").use { db ->
                    val source = PortfolioApplication(db) { 1000L }
                    source.accounts.saveOwner(Owner(OwnerId("restored"), "Restored data"))
                    source.backup.export("password".toCharArray())
                }
            assertEquals("Backup restored", restore(host, archive, "password"))
            sync(host) {
                assertEquals(
                    listOf(OwnerId("restored")),
                    it
                        .snapshot()
                        .ownership.owners
                        .map { owner -> owner.id },
                )
                it.accounts.saveOwner(Owner(OwnerId("after"), "Written after restore"))
            }
            host.app.value.reload()
            assertEquals(
                setOf(OwnerId("restored"), OwnerId("after")),
                host.app.value
                    .snapshot()
                    .ownership.owners
                    .map { it.id }
                    .toSet(),
            )
        } finally {
            host.close()
        }
    }

    @Test
    fun invalidArchiveLeavesExistingUiAndWorkerDataUsable() {
        val directory = Files.createTempDirectory("valroot-host-restore-invalid-")
        val host = DesktopHost(directory, false)
        try {
            sync(host) { it.accounts.saveOwner(Owner(OwnerId("old"), "Existing")) }
            assertEquals("This is not a Valroot backup", restore(host, byteArrayOf(1, 2, 3), "password"))
            sync(host) {
                assertEquals(
                    listOf(OwnerId("old")),
                    it
                        .snapshot()
                        .ownership.owners
                        .map { owner -> owner.id },
                )
            }
            assertEquals(
                listOf(OwnerId("old")),
                host.app.value
                    .snapshot()
                    .ownership.owners
                    .map { it.id },
            )
        } finally {
            host.close()
        }
    }
}
