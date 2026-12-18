package io.valroot.core.backup

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.market.mergeDeviceSyncPrices
import io.valroot.core.ownership.OwnershipCatalog
import io.valroot.core.storage.OwnershipRepository
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.StorageCheck
import kotlin.time.Clock

/** Reconciles two validated staging databases. [peer] and optional [ancestor] are portable snapshots. */
fun mergeDeviceSnapshots(
    db: SqliteDatabase,
    peer: String,
    ancestor: String?,
    resolutions: Map<String, Boolean>,
): List<DeviceSyncConflict> {
    val choices = DeviceSyncChoices(resolutions)
    db.execute("ATTACH DATABASE ? AS peer", listOf(peer))
    try {
        if (ancestor != null) db.execute("ATTACH DATABASE ? AS ancestor", listOf(ancestor))
        try {
            db.transaction {
                db.execute("PRAGMA defer_foreign_keys = ON")
                val tables = DeviceSyncTables(db, choices, ancestor != null)
                tables.merge()
                val pending = mergeDeviceSyncLedger(db, choices)
                mergeDeviceSyncPrices(db, choices)
                if (choices.conflicts.isNotEmpty()) throw UnresolvedDeviceSync()
                // Individually valid moves can form a cycle when different accounts are moved on different devices.
                val ownership = OwnershipRepository(db).loadInTransaction()
                OwnershipCatalog(ownership.owners, ownership.accounts, ownership.targets, ownership.portfolios)
                if (pending.isNotEmpty() || tables.affectedExchangeSources.isNotEmpty()) {
                    val application = PortfolioApplication(db, { Clock.System.now().toEpochMilliseconds() }, StorageCheck.NONE)
                    val replayed =
                        rebuildDeviceSyncProviders(application, pending.mapTo(mutableSetOf()) { it.id }, tables.affectedExchangeSources)
                    pending.filterNot { it.id in replayed }.forEach { it.resolveWithoutReplay() }
                    if (choices.conflicts.isNotEmpty()) throw UnresolvedDeviceSync()
                }
                require(db.query("PRAGMA main.foreign_key_check").isEmpty()) { "The merged history has unresolved record references." }
            }
            return emptyList()
        } catch (_: UnresolvedDeviceSync) {
            return choices.conflicts
        } finally {
            if (ancestor != null) db.execute("DETACH DATABASE ancestor")
        }
    } finally {
        db.execute("DETACH DATABASE peer")
    }
}

private class UnresolvedDeviceSync : RuntimeException()
