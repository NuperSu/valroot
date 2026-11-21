package io.valroot.core.storage

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks the database once: the first connection opened through [open] runs [StorageCheck.QUICK], later ones use
 * [StorageCheck.NONE]. A failed check is not recorded, so the next connection checks again.
 */
class StorageCheckOnce {
    private val verified = AtomicBoolean(false)

    /** Runs [open] with the check this connection needs and records a successful check. */
    fun <T> open(open: (StorageCheck) -> T): T {
        val check = if (verified.get()) StorageCheck.NONE else StorageCheck.QUICK
        val opened = open(check)
        if (check == StorageCheck.QUICK) verified.set(true)
        return opened
    }
}

/**
 * The host process's database check. A background job can open the file before any window does, for example after a
 * phone restart, so whichever connection comes first checks it.
 */
val ProcessStorageCheck = StorageCheckOnce()
