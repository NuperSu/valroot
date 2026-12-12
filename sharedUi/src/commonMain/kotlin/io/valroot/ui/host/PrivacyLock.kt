package io.valroot.ui.host

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import io.valroot.core.application.DEFAULT_LOCK_DELAY_MILLIS
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.LockPassword
import io.valroot.ui.UnlockResult

/** Where a host keeps the privacy-lock password verifier: the Android Keystore, a sealed file on desktop. */
interface LockVerifierStore {
    val hasLock: Boolean

    fun read(): String

    fun write(verifier: String)

    fun remove()
}

/**
 * The privacy lock every host shares: the locked state the screens show, the password verifier, the delay before an app
 * that left locks, and recovery by erasing local data. It protects the screen, not the database.
 *
 * Verifier work runs through [secretWork] and database work through [dataWork]; results return through [main]. A host
 * with fingerprint or face unlock clears the lock with [completeUnlock] and hears of the lock's removal through [onRemoved].
 */
class PrivacyLock(
    private val store: LockVerifierStore,
    private val threads: HostThreads,
    private val elapsedMillis: () -> Long,
    private val application: () -> PortfolioApplication?,
    /** Names the verifier storage in failure messages, such as "Secure storage". */
    private val storeName: String,
    private val eraseData: ((Boolean) -> Unit) -> Unit,
    private val onErased: () -> Unit,
    private val onRemoved: () -> Unit = {},
    /** Wrong-password count and wait; a host that recreates its lock passes one it keeps for the process. */
    private val attempts: LockAttempts = LockAttempts(),
) {
    val locked: MutableState<Boolean> = mutableStateOf(store.hasLock)
    val hasLock: Boolean get() = store.hasLock
    private var leftAt: Long? = null
    private var unlockGeneration = 0L
    private var away = false

    /** The lock delay; kept in memory so leaving and returning never waits on the database. */
    var delayMillis: Long = DEFAULT_LOCK_DELAY_MILLIS

    fun setLockDelay(millis: Long) {
        delayMillis = millis
        threads.data { runCatching { application()?.settings?.setLockDelay(millis) } }
    }

    /**
     * The app went to the background or lost focus: lock now, or remember when, depending on the delay. While [choosing]
     * a file the picker covers the app, so it only remembers when and [returned] applies the delay.
     */
    fun left(choosing: Boolean = false) {
        unlockGeneration++
        away = true
        if (delayMillis == 0L && !choosing) lock() else leftAt = elapsedMillis()
    }

    /** The app came back: lock if it was away at least as long as the delay. */
    fun returned() {
        away = false
        val away = leftAt?.let { elapsedMillis() - it }
        leftAt = null
        if (away != null && away >= delayMillis) lock()
    }

    fun lock() {
        unlockGeneration++
        if (store.hasLock) locked.value = true
    }

    /** What a host recreated in the same process continues from: the lock was open, and when the app left if it is away. */
    class Handover internal constructor(
        internal val leftAt: Long?,
    )

    /** The open lock's state for [resume]; null while locked, so a recreated host starts locked. */
    fun handOver(): Handover? {
        unlockGeneration++
        return if (store.hasLock && !locked.value) Handover(leftAt) else null
    }

    /** Continues from a previous host's [handOver]; the delay still applies to time the app was away. */
    fun resume(handover: Handover) {
        locked.value = false
        leftAt = handover.leftAt
        away = leftAt != null
    }

    /** Starts a password or host biometric attempt. Main thread. */
    fun beginUnlock(): Long = ++unlockGeneration

    /** Applies verified authentication only while its foreground lock session is still current. Main thread. */
    fun completeUnlock(generation: Long): Boolean {
        if (generation != unlockGeneration || away) return false
        locked.value = false
        unlockGeneration++
        return true
    }

    /**
     * Checks [password]. After [FREE_ATTEMPTS] wrong passwords in a row, each further attempt waits a delay that doubles
     * up to [MAX_WAIT_MILLIS]; the count lives in memory and resets on success.
     */
    fun unlock(
        password: String,
        onResult: (UnlockResult) -> Unit,
    ) {
        val wait = attempts.retryAt?.let { it - elapsedMillis() }
        if (wait != null && wait > 0) {
            onResult(UnlockResult(false, "Too many attempts. Try again in ${(wait + 999) / 1000} s"))
            return
        }
        val generation = beginUnlock()
        threads.secret {
            val result =
                runCatching {
                    if (LockPassword.verify(password, store.read())) {
                        UnlockResult(true)
                    } else {
                        UnlockResult(false, "Incorrect password")
                    }
                }.getOrElse { UnlockResult(false, "Secure privacy lock storage is unavailable or damaged") }
            threads.main {
                if (generation != unlockGeneration || away) {
                    onResult(UnlockResult(false, "Unlock interrupted. Try again."))
                    return@main
                }
                if (result.success) {
                    completeUnlock(generation)
                    attempts.failures = 0
                    attempts.retryAt = null
                } else if (result.message == "Incorrect password") {
                    attempts.failures++
                    if (attempts.failures >= FREE_ATTEMPTS) {
                        val doublings = (attempts.failures - FREE_ATTEMPTS).coerceAtMost(10)
                        attempts.retryAt = elapsedMillis() + minOf(FIRST_WAIT_MILLIS shl doublings, MAX_WAIT_MILLIS)
                    }
                }
                onResult(result)
            }
        }
    }

    fun setLockPassword(
        password: String,
        onResult: (String) -> Unit,
    ) {
        threads.secret {
            val success =
                runCatching {
                    check(!store.hasLock)
                    store.write(LockPassword.create(password))
                }.isSuccess
            threads.main {
                onResult(
                    when {
                        success -> "Privacy lock enabled"
                        password.length < 8 -> "Use a password of at least 8 characters"
                        else -> "$storeName unavailable; privacy lock was not changed"
                    },
                )
            }
        }
    }

    fun removeLockPassword(onResult: (String) -> Unit) {
        if (locked.value) {
            onResult("Unlock first")
            return
        }
        threads.secret {
            val success = runCatching { store.remove() }.isSuccess
            threads.main {
                if (success) onRemoved()
                onResult(if (success) "Privacy lock removed" else "$storeName unavailable; privacy lock was not removed")
            }
        }
    }

    /**
     * Recovery for a forgotten lock password or a lost lock key: erases this device's Valroot data, turns automatic
     * refresh off and removes the lock.
     */
    fun eraseAndRemoveLock(onResult: (String) -> Unit) {
        unlockGeneration++

        fun complete(erased: Boolean) {
            threads.secret {
                val removed = erased && runCatching { store.remove() }.isSuccess
                threads.main {
                    if (erased) onErased()
                    if (removed) {
                        onRemoved()
                        locked.value = false
                    }
                    onResult(
                        when {
                            removed -> "Local data erased and privacy lock removed"
                            erased -> "Local data erased, but $storeName could not remove the privacy lock; retry"
                            else -> "Could not finish erasing; retry"
                        },
                    )
                }
            }
        }
        eraseData(::complete)
    }
}

/** Wrong passwords in a row, and when the next attempt is allowed after too many; used on the main thread. */
class LockAttempts {
    var failures = 0
    var retryAt: Long? = null
}

private const val FREE_ATTEMPTS = 5
private const val FIRST_WAIT_MILLIS = 30_000L
private const val MAX_WAIT_MILLIS = 15 * 60_000L

/**
 * How shared host workflows reach a host's threads: [data] runs database work in turn with the screens' queries,
 * [secret] runs slow verifier and key work off the database thread, and [main] returns to the UI thread.
 */
interface HostThreads {
    fun data(block: () -> Unit)

    fun secret(block: () -> Unit)

    fun main(block: () -> Unit)
}
