package io.valroot.core.exchange

import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.ActivityId
import io.valroot.core.storage.SqliteDatabase

/** A correction can make a formerly accepted activity disappear, for example when a withdrawal is cancelled. */
internal fun removeUndecodedSyncRows(
    db: SqliteDatabase,
    activities: ActivityRepository,
    prefix: String,
    sources: Set<String>,
    decoded: ExchangeDecoded,
): Set<ActivityId> {
    if (decoded.failures.isNotEmpty() || decoded.unresolved.isNotEmpty()) return emptySet()
    val decodedIds = decoded.activities.mapTo(mutableSetOf()) { it.id }
    val affected =
        sources
            .chunked(200)
            .flatMap { keys ->
                val placeholders = keys.joinToString(",") { "?" }
                db
                    .query(
                        "SELECT DISTINCT a.id FROM ledger_activities a " +
                            "JOIN ledger_sources s ON s.activity_id=a.id AND s.revision=a.revision " +
                            "WHERE a.id>=? AND a.id<? AND a.manual=0 AND a.status IN ('CONFIRMED','PENDING') " +
                            "AND a.revision=(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id=a.id) " +
                            "AND s.source_id IN ($placeholders)",
                        listOf("$prefix:", "$prefix;") + keys,
                    ).map { ActivityId(it.single()!!) }
            }.toSet()
    val removed = affected - decodedIds
    removed.forEach { id ->
        val current = requireNotNull(activities.currentById(id))
        activities.saveInTransaction(current.copy(status = ActivityStatus.SUPERSEDED))
    }
    (affected - decoded.transfers.keys).forEach { id ->
        db.execute("DELETE FROM exchange_transfers WHERE activity_id=?", listOf(id.value))
    }
    return removed
}
