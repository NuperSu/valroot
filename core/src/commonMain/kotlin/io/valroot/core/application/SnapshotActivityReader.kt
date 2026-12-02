package io.valroot.core.application

import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.reconcile.DuplicateConflict
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.core.reconcile.OverlayRepository
import io.valroot.core.storage.SqliteDatabase
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

internal data class SnapshotActivities(
    val items: List<EffectiveActivity>,
    val total: Int,
    val pending: Int,
    val conflicts: List<DuplicateConflict>,
)

/** Reads only the requested page into memory; global reconciliation remains the ledger's responsibility. */
internal class SnapshotActivityReader(
    private val db: SqliteDatabase,
    private val activities: ActivityRepository,
    private val overlays: OverlayRepository,
) {
    fun read(
        filter: ActivityFilter,
        selected: Set<AccountId>,
        ledger: BoundedActivityLedger,
    ): SnapshotActivities {
        val scope = json(selected.map { it.value })
        val scoped =
            "EXISTS (SELECT 1 FROM ledger_movements m WHERE m.activity_id=a.id AND m.revision=a.revision " +
                "AND m.account_id IN (SELECT value FROM json_each(?)))"
        val conditions = mutableListOf(LATEST, scoped)
        val arguments = mutableListOf<String?>(scope)
        filter.account?.let {
            conditions +=
                "EXISTS (SELECT 1 FROM ledger_movements m WHERE m.activity_id=a.id AND m.revision=a.revision AND m.account_id=? AND m.account_id IN (SELECT value FROM json_each(?)))"
            arguments += it.value
            arguments += scope
        }
        filter.asset?.let {
            conditions +=
                "EXISTS (SELECT 1 FROM ledger_movements m WHERE m.activity_id=a.id AND m.revision=a.revision AND m.account_id IN (SELECT value FROM json_each(?)) AND m.asset_id IN (SELECT value FROM json_each(?)))"
            arguments += scope
            arguments += json((filter.sameCoin + it).map { asset -> asset.value })
        }
        filter.kind?.let {
            conditions += "a.kind=?"
            arguments += it.name
        }
        filter.status?.let {
            conditions += "a.status=?"
            arguments += it.name
        }
        filter.network?.let {
            conditions +=
                "EXISTS (SELECT 1 FROM ledger_sources s JOIN raw_records r ON r.id=s.source_id WHERE s.activity_id=a.id AND s.revision=a.revision AND r.network=?)"
            arguments += it
        }
        val where = conditions.joinToString(" AND ")
        if (!ledger.hasAcceptedDuplicates() &&
            filter.search.isBlank() &&
            !requiresTransformation(filter) &&
            !exists("SELECT EXISTS(SELECT 1 FROM ledger_activities a WHERE $where AND a.id GLOB '*[^ -~]*')", arguments)
        ) {
            val total = scalar("SELECT COUNT(*) FROM ledger_activities a WHERE $where", arguments)
            val pending = scalar("SELECT COUNT(*) FROM ledger_activities a WHERE $LATEST AND $scoped AND a.status='PENDING'", listOf(scope))
            val ids =
                db.query(
                    "SELECT a.id FROM ledger_activities a WHERE $where ORDER BY (a.status='PENDING') DESC, CAST(a.occurred AS INTEGER) DESC, a.id COLLATE BINARY LIMIT ? OFFSET ?",
                    arguments + listOf(filter.limit.toString(), filter.offset.toString()),
                )
            val page = ids.map { requireNotNull(activities.currentById(ActivityId(requireNotNull(it.single())))) }
            return SnapshotActivities(overlays.classifyCurrent(page), total, pending, emptyList())
        }
        return scan(filter, selected, ledger)
    }

    private fun requiresTransformation(filter: ActivityFilter): Boolean {
        if (filter.asset != null && exists("SELECT EXISTS(SELECT 1 FROM overlay_amounts)")) return true
        if (filter.kind == null) return false
        return exists("SELECT EXISTS(SELECT 1 FROM overlay_revisions WHERE kind IS NOT NULL)") ||
            exists("SELECT EXISTS(SELECT 1 FROM classification_rules WHERE enabled=1)")
    }

    private fun scan(
        filter: ActivityFilter,
        selected: Set<AccountId>,
        ledger: BoundedActivityLedger,
    ): SnapshotActivities =
        ledger.withActivities(includeConflicts = true) { batches, conflicts, resolve ->
            db.execute(
                "CREATE TEMP TABLE snapshot_activity_page (id TEXT PRIMARY KEY, pending INTEGER NOT NULL, occurred INTEGER NOT NULL, sort_key TEXT NOT NULL)",
            )
            try {
                var pending = 0
                var total = 0
                for (batch in batches) {
                    val networkMatches = networkMatches(batch, filter.network)
                    for (item in batch) {
                        val activity = item.activity
                        if (activity.movements.none { it.accountId in selected }) continue
                        if (activity.status == ActivityStatus.PENDING) pending++
                        if (filter.account != null &&
                            activity.movements.none { it.accountId == filter.account && it.accountId in selected }
                        ) {
                            continue
                        }
                        if (filter.asset != null &&
                            activity.movements.none { it.accountId in selected && filter.matchesAsset(it.amount.assetId) }
                        ) {
                            continue
                        }
                        if (filter.kind != null && activity.kind != filter.kind) continue
                        if (filter.status != null && activity.status != filter.status) continue
                        if (filter.search.isNotBlank() &&
                            listOfNotNull(
                                item.label,
                                item.note,
                                activity.id.value,
                                activity.kind.name,
                            ).none { it.contains(filter.search, ignoreCase = true) }
                        ) {
                            continue
                        }
                        if (networkMatches != null && activity.sources.none { it.value in networkMatches }) continue
                        total++
                        db.execute(
                            "INSERT INTO snapshot_activity_page VALUES (?, ?, ?, ?)",
                            listOf(
                                activity.id.value,
                                if (activity.status ==
                                    ActivityStatus.PENDING
                                ) {
                                    "1"
                                } else {
                                    "0"
                                },
                                activity.occurredAtEpochMillis.toString(),
                                utf16Key(activity.id.value),
                            ),
                        )
                    }
                }
                val items =
                    db
                        .query(
                            "SELECT id FROM snapshot_activity_page ORDER BY pending DESC, occurred DESC, sort_key COLLATE BINARY LIMIT ? OFFSET ?",
                            listOf(filter.limit.toString(), filter.offset.toString()),
                        ).map { requireNotNull(resolve(ActivityId(requireNotNull(it.single())))) }
                SnapshotActivities(items, total, pending, conflicts)
            } finally {
                db.execute("DROP TABLE temp.snapshot_activity_page")
            }
        }

    private fun networkMatches(
        batch: List<EffectiveActivity>,
        network: String?,
    ): Set<String>? {
        if (network == null) return null
        val ids = batch.flatMap { it.activity.sources.map { source -> source.value } }.distinct()
        if (ids.isEmpty()) return emptySet()
        return db
            .query(
                "SELECT id FROM raw_records WHERE network=? AND id IN (SELECT value FROM json_each(?))",
                listOf(network, json(ids)),
            ).map { requireNotNull(it.single()) }
            .toSet()
    }

    /** Fixed-width code units give SQLite the same tie order as Kotlin's String.compareTo. */
    private fun utf16Key(value: String): String =
        buildString(value.length * 4) {
            value.forEach { append(it.code.toString(16).padStart(4, '0')) }
        }

    private fun json(values: List<String>): String = JsonArray(values.map(::JsonPrimitive)).toString()

    private fun scalar(
        sql: String,
        arguments: List<String?> = emptyList(),
    ): Int = requireNotNull(db.query(sql, arguments).single().single()).toInt()

    private fun exists(
        sql: String,
        arguments: List<String?> = emptyList(),
    ): Boolean = scalar(sql, arguments) != 0

    private companion object {
        const val LATEST = "a.revision=(SELECT MAX(newer.revision) FROM ledger_activities newer WHERE newer.id=a.id)"
    }
}
