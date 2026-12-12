package io.valroot.ui.host

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrivacyLockTest {
    private class MemoryStore : LockVerifierStore {
        var verifier: String? = null
        var failing = false
        override val hasLock: Boolean get() = verifier != null

        override fun read(): String = checkNotNull(verifier)

        override fun write(verifier: String) {
            check(!failing)
            this.verifier = verifier
        }

        override fun remove() {
            check(!failing)
            verifier = null
        }
    }

    private object Immediate : HostThreads {
        override fun data(block: () -> Unit) = block()

        override fun secret(block: () -> Unit) = block()

        override fun main(block: () -> Unit) = block()
    }

    private var now = 0L
    private val store = MemoryStore()
    private var removed = 0
    private var erased = 0

    private val attempts = LockAttempts()

    private fun lock(app: PortfolioApplication? = null) =
        PrivacyLock(
            store = store,
            threads = Immediate,
            elapsedMillis = { now },
            application = { app },
            storeName = "Test storage",
            eraseData = { done ->
                requireNotNull(app).backup.wipe()
                app.settings.setRefreshPreferences(automatic = false, wifiOnly = false)
                done(true)
            },
            onErased = { erased++ },
            onRemoved = { removed++ },
            attempts = attempts,
        )

    @Test fun aPasswordLocksAndUnlocksOnlyWithTheRightPassword() {
        val lock = lock()
        var message: String? = null
        lock.setLockPassword("short") { message = it }
        assertEquals("Use a password of at least 8 characters", message)
        lock.setLockPassword("long enough") { message = it }
        assertEquals("Privacy lock enabled", message)
        lock.lock()
        assertTrue(lock.locked.value)
        var result: io.valroot.ui.UnlockResult? = null
        lock.unlock("wrong password") { result = it }
        assertEquals("Incorrect password", result?.message)
        assertTrue(lock.locked.value)
        lock.unlock("long enough") { result = it }
        assertTrue(result!!.success)
        assertFalse(lock.locked.value)
    }

    @Test fun leavingLocksOnlyAfterTheDelay() {
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("long enough")
        val lock = lock().also { it.locked.value = false }
        lock.delayMillis = 60_000
        lock.left()
        now += 59_999
        lock.returned()
        assertFalse(lock.locked.value)
        lock.left()
        now += 60_000
        lock.returned()
        assertTrue(lock.locked.value)
        lock.locked.value = false
        lock.delayMillis = 0
        lock.left(choosing = true)
        assertFalse(lock.locked.value, "a file picker covering the app does not lock at once")
        lock.left()
        assertTrue(lock.locked.value)
    }

    @Test fun removingNeedsAnUnlockedScreenAndReportsStorageFailure() {
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("long enough")
        val lock = lock()
        var message: String? = null
        lock.removeLockPassword { message = it }
        assertEquals("Unlock first", message)
        lock.locked.value = false
        store.failing = true
        lock.removeLockPassword { message = it }
        assertEquals("Test storage unavailable; privacy lock was not removed", message)
        store.failing = false
        lock.removeLockPassword { message = it }
        assertEquals("Privacy lock removed", message)
        assertEquals(1, removed)
        assertFalse(lock.hasLock)
    }

    @Test fun eraseWipesDataTurnsRefreshOffAndRemovesTheLock() {
        val db = BundledSqliteDatabase(":memory:")
        val app = PortfolioApplication(db) { 1_700_000_000_000 }
        app.demo.seed()
        app.settings.setRefreshPreferences(automatic = true, wifiOnly = false)
        app.prices.setAutomaticConsent(true)
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("long enough")
        val lock = lock(app)
        var message: String? = null
        lock.eraseAndRemoveLock { message = it }
        assertEquals("Local data erased and privacy lock removed", message)
        assertTrue(app.snapshot().activities.isEmpty())
        assertFalse(app.prices.automaticConsent())
        assertEquals(false, app.settings.automaticRefresh())
        assertNull(store.verifier)
        assertFalse(lock.locked.value)
        assertEquals(1, erased)
        db.close()
    }

    /** Erased data shows as erased even when the lock store fails; a retry then removes the lock. */
    @Test fun eraseReportsErasedDataWhenOnlyTheLockCouldNotBeRemoved() {
        val db = BundledSqliteDatabase(":memory:")
        val app = PortfolioApplication(db) { 1_700_000_000_000 }
        app.demo.seed()
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("long enough")
        store.failing = true
        val lock = lock(app)
        var message: String? = null
        lock.eraseAndRemoveLock { message = it }
        assertEquals("Local data erased, but Test storage could not remove the privacy lock; retry", message)
        assertTrue(app.snapshot().activities.isEmpty())
        assertEquals(1, erased)
        assertEquals(0, removed)
        assertTrue(lock.hasLock)
        store.failing = false
        lock.eraseAndRemoveLock { message = it }
        assertEquals("Local data erased and privacy lock removed", message)
        assertFalse(lock.hasLock)
        db.close()
    }

    @Test fun aRecreatedLockContinuesOpenAndStillCountsTimeAway() {
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("long enough")
        val first = lock()
        assertNull(first.handOver())
        first.locked.value = false
        first.delayMillis = 60_000
        val open = assertNotNull(first.handOver())
        val second = lock().also { it.delayMillis = 60_000 }
        assertTrue(second.locked.value)
        second.resume(open)
        second.returned()
        assertFalse(second.locked.value)
        // Recreated while away: the time already away counts toward the delay.
        second.left()
        now += 50_000
        val away = assertNotNull(second.handOver())
        val third = lock().also { it.delayMillis = 60_000 }
        third.resume(away)
        now += 10_000
        third.returned()
        assertTrue(third.locked.value)
    }

    @Test fun repeatedWrongPasswordsWaitBeforeTheNextAttempt() {
        val lock = lock()
        lock.setLockPassword("long enough") {}
        lock.lock()
        var result: io.valroot.ui.UnlockResult? = null
        repeat(5) { lock.unlock("wrong password") { result = it } }
        assertEquals("Incorrect password", result?.message)
        lock.unlock("long enough") { result = it }
        assertEquals("Too many attempts. Try again in 30 s", result?.message)
        assertTrue(lock.locked.value)
        // A lock the host recreates, as Android does on rotation, keeps the wait.
        lock().unlock("long enough") { result = it }
        assertEquals("Too many attempts. Try again in 30 s", result?.message)
        now += 30_000
        lock.unlock("long enough") { result = it }
        assertTrue(result!!.success)
        // Success starts the count again.
        lock.lock()
        lock.unlock("wrong password") { result = it }
        lock.unlock("long enough") { result = it }
        assertTrue(result!!.success)
    }

    @Test fun leavingInvalidatesAnInFlightPasswordUnlock() {
        lateinit var pending: () -> Unit
        val threads =
            object : HostThreads by Immediate {
                override fun secret(block: () -> Unit) {
                    pending = block
                }
            }
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("test secret")
        val gate = PrivacyLock(store, threads, { now }, { null }, "fixture", {}, {})
        gate.delayMillis = 0
        var result: io.valroot.ui.UnlockResult? = null
        gate.unlock("test secret") { result = it }
        gate.left()
        pending()
        gate.returned()
        assertTrue(gate.locked.value)
        assertFalse(result!!.success)
        gate.unlock("test secret") { result = it }
        pending()
        assertTrue(result!!.success)
        assertFalse(gate.locked.value)
    }

    @Test fun biometricAuthenticationBelongsToItsForegroundLockSession() {
        store.verifier =
            io.valroot.core.backup.LockPassword
                .create("test secret")
        val gate = lock()
        val beforeLeaving = gate.beginUnlock()
        gate.left()
        gate.returned()
        assertFalse(gate.completeUnlock(beforeLeaving))
        assertTrue(gate.locked.value)
        val beforeLocking = gate.beginUnlock()
        gate.lock()
        assertFalse(gate.completeUnlock(beforeLocking))
        assertTrue(gate.completeUnlock(gate.beginUnlock()))
        assertFalse(gate.locked.value)
    }
}
