package io.valroot.core.application

import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.model.ActivityId
import io.valroot.core.reconcile.ClassifiedActivityProjection
import io.valroot.core.reconcile.DuplicateConflict
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.core.reconcile.OverlayRepository
import io.valroot.core.storage.SqliteDatabase

/** Pages of corrected activities for reads that do not need cost-basis transfer links. */
internal class BoundedActivityLedger(
    private val db: SqliteDatabase,
    private val activities: ActivityRepository,
    private val overlays: OverlayRepository,
) {
    fun hasAcceptedDuplicates(): Boolean =
        db
            .query(
                "SELECT 1 FROM duplicate_decisions d WHERE state='ACCEPTED' AND revision=" +
                    "(SELECT MAX(revision) FROM duplicate_decisions WHERE first_id=d.first_id AND second_id=d.second_id) LIMIT 1",
            ).isNotEmpty()

    /** Consume the pages and lookups inside the callback, under the caller's read or write transaction. */
    fun <T> withActivities(
        includeConflicts: Boolean = false,
        block: (Sequence<List<EffectiveActivity>>, List<DuplicateConflict>, (ActivityId) -> EffectiveActivity?) -> T,
    ): T {
        val classify = overlays.classifier()

        fun lookup(id: ActivityId) = activities.currentById(id)?.let(classify)

        fun pages(resolve: (EffectiveActivity) -> EffectiveActivity?) =
            sequence {
                var after: ActivityId? = null
                while (true) {
                    val batch = activities.currentPage(after)
                    if (batch.isEmpty()) break
                    yield(batch.mapNotNull { resolve(classify(it)) })
                    after = batch.last().id
                }
            }

        if (!hasAcceptedDuplicates()) {
            return block(pages(::withMovements), emptyList()) { id -> lookup(id)?.let(::withMovements) }
        }
        return ClassifiedActivityProjection(db).withDuplicates(::lookup) { projection ->
            val conflicts =
                if (includeConflicts) {
                    buildList {
                        var after = 0L
                        while (true) {
                            val batch = projection.duplicateConflictPage(after)
                            if (batch.isEmpty()) break
                            batch.forEach { add(it.second) }
                            after = batch.last().first
                        }
                    }
                } else {
                    emptyList()
                }
            block(pages(projection::withoutRemoved), conflicts) { id -> lookup(id)?.let(projection::withoutRemoved) }
        }
    }

    private fun withMovements(item: EffectiveActivity): EffectiveActivity? = item.takeIf { it.activity.movements.isNotEmpty() }
}
