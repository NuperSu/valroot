package io.valroot.core.reconcile

import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import io.valroot.core.storage.SqliteDatabase

/** User overlays, rule revisions and reconciliation decisions outlive decoder replays. */
class OverlayRepository(
    private val db: SqliteDatabase,
) {
    init {
        db.execute("PRAGMA foreign_keys = ON")
        db.transaction {
            db.execute("CREATE TABLE IF NOT EXISTS overlay_schema (version INTEGER NOT NULL)")
            val schema = db.query("SELECT version FROM overlay_schema")
            if (schema.isEmpty()) {
                db.execute("INSERT INTO overlay_schema VALUES (2)")
                db.execute(
                    "CREATE TABLE overlay_revisions (activity_id TEXT NOT NULL, revision INTEGER NOT NULL, label TEXT, note TEXT, kind TEXT, PRIMARY KEY(activity_id, revision))",
                )
                db.execute(
                    "CREATE TABLE overlay_amounts (activity_id TEXT NOT NULL, revision INTEGER NOT NULL, event_id TEXT NOT NULL, asset_id TEXT NOT NULL, units TEXT NOT NULL, PRIMARY KEY(activity_id, revision, event_id), FOREIGN KEY(activity_id, revision) REFERENCES overlay_revisions(activity_id, revision))",
                )
                db.execute(
                    "CREATE TABLE classification_rules (id TEXT NOT NULL, revision INTEGER NOT NULL, priority INTEGER NOT NULL, result TEXT NOT NULL, match_kind TEXT, match_asset TEXT, match_source TEXT, enabled INTEGER NOT NULL, PRIMARY KEY(id, revision))",
                )
                db.execute(
                    "CREATE TABLE link_decisions (first_id TEXT NOT NULL, second_id TEXT NOT NULL, revision INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(first_id, second_id, revision))",
                )
                db.execute(
                    "CREATE TABLE duplicate_decisions (first_id TEXT NOT NULL, second_id TEXT NOT NULL, revision INTEGER NOT NULL, canonical_id TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY(first_id, second_id, revision))",
                )
            } else {
                require(schema.size == 1 && schema.single().single() == "2") { "Unsupported overlay schema" }
                val tables = db.query("SELECT name FROM sqlite_master WHERE type='table'").mapNotNull { it.single() }.toSet()
                check(
                    tables.containsAll(
                        setOf("overlay_revisions", "overlay_amounts", "classification_rules", "link_decisions", "duplicate_decisions"),
                    ),
                ) {
                    "Overlay schema is incomplete"
                }
            }
        }
    }

    fun saveOverlay(overlay: ActivityOverlay): Int = db.transaction { saveOverlayInTransaction(overlay) }

    internal fun saveOverlayInTransaction(overlay: ActivityOverlay): Int {
        val previous = readOverlay(overlay.activityId)
        if (previous?.second == overlay) return previous.first
        val revision = (previous?.first ?: -1) + 1
        db.execute(
            "INSERT INTO overlay_revisions VALUES (?, ?, ?, ?, ?)",
            listOf(overlay.activityId.value, revision.toString(), overlay.label, overlay.note, overlay.kind?.name),
        )
        overlay.amounts.entries.sortedBy { it.key.value }.forEach { (event, amount) ->
            db.execute(
                "INSERT INTO overlay_amounts VALUES (?, ?, ?, ?, ?)",
                listOf(overlay.activityId.value, revision.toString(), event.value, amount.assetId.value, amount.atomicUnits.toString()),
            )
        }
        return revision
    }

    fun overlay(id: ActivityId): Pair<Int, ActivityOverlay>? = readOverlay(id)

    private fun readOverlay(id: ActivityId): Pair<Int, ActivityOverlay>? {
        val row =
            db
                .query(
                    "SELECT revision, label, note, kind FROM overlay_revisions WHERE activity_id=? ORDER BY revision DESC LIMIT 1",
                    listOf(id.value),
                ).singleOrNull()
                ?: return null
        val revision = row[0]!!.toInt()
        val values =
            db.query(
                "SELECT event_id, asset_id, units FROM overlay_amounts WHERE activity_id=? AND revision=? ORDER BY event_id",
                listOf(id.value, revision.toString()),
            )
        val amounts = values.associate { EventId(it[0]!!) to AtomicAmount(AssetId(it[1]!!), ExactInteger.parse(it[2]!!)) }
        return revision to ActivityOverlay(id, row[1], row[2], row[3]?.let(ActivityKind::valueOf), amounts)
    }

    fun saveRule(rule: ClassificationRule): Int =
        db.transaction {
            val previous = readRules().firstOrNull { it.second.id == rule.id }
            if (previous?.second == rule) return@transaction previous.first
            val revision = (previous?.first ?: -1) + 1
            db.execute(
                "INSERT INTO classification_rules VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(
                    rule.id,
                    revision.toString(),
                    rule.priority.toString(),
                    rule.result.name,
                    rule.matchKind?.name,
                    rule.matchAsset?.value,
                    rule.matchSource?.value,
                    if (rule.enabled) "1" else "0",
                ),
            )
            revision
        }

    fun rules(): List<Pair<Int, ClassificationRule>> = readRules()

    private fun readRules(): List<Pair<Int, ClassificationRule>> =
        db
            .query(
                "SELECT id, revision, priority, result, match_kind, match_asset, match_source, enabled FROM classification_rules r WHERE revision=(SELECT MAX(revision) FROM classification_rules WHERE id=r.id) ORDER BY priority DESC, id",
            ).map {
                it[1]!!.toInt() to
                    ClassificationRule(
                        it[0]!!,
                        it[2]!!.toInt(),
                        ActivityKind.valueOf(it[3]!!),
                        it[4]?.let(ActivityKind::valueOf),
                        it[5]?.let(::AssetId),
                        it[6]?.let(::SourceRecordId),
                        it[7] == "1",
                    )
            }

    /** Resolve against one consistent snapshot; caller supplies the current decoded versions. */
    fun replay(activities: Collection<Activity>): List<EffectiveActivity> = db.transaction { replayInTransaction(activities) }

    private fun replayInTransaction(activities: Collection<Activity>): List<EffectiveActivity> {
        require(activities.map { it.id }.distinct().size == activities.size) { "Duplicate activity identity" }
        val rules = readRules()
        return activities.map { base -> replayOne(base, rules) }
    }

    /** Uses the current read transaction's rules. The caller may use the classifier on successive bounded pages. */
    internal fun classifier(): (Activity) -> EffectiveActivity {
        val rules = readRules()
        val hasOverlays = db.query("SELECT 1 FROM overlay_revisions LIMIT 1").isNotEmpty()
        return { base -> replayOne(base, rules, hasOverlays) }
    }

    internal fun classifyCurrent(activities: List<Activity>): List<EffectiveActivity> = activities.map(classifier())

    /**
     * Apply classifications and corrections in bounded batches under one database transaction.
     * The consumer must write to this database and resolve duplicate and transfer decisions globally
     * before treating its output as an effective ledger.
     *
     * The app itself replays through [ClassifiedActivityProjection]. This public form is how the Android on-device
     * checks (`SqliteChecks`) reach [withClassificationBatches] from another module, to confirm its batching and
     * rollback on the phone's SQLite.
     */
    fun replayClassificationsBatched(
        batches: Sequence<List<Activity>>,
        consume: (List<EffectiveActivity>) -> Unit,
    ) = withClassificationBatches(batches, consume) { Unit }

    internal fun <T> withClassificationBatches(
        batches: Sequence<List<Activity>>,
        consume: (List<EffectiveActivity>) -> Unit,
        complete: () -> T,
    ): T =
        db.transaction {
            val rules = readRules()
            db.execute("CREATE TEMP TABLE overlay_replay_seen (id TEXT PRIMARY KEY)")
            try {
                batches.forEach { batch ->
                    require(batch.size <= 500) { "Classification batch exceeds 500 activities" }
                    batch.forEach { base ->
                        require(db.query("SELECT 1 FROM overlay_replay_seen WHERE id=?", listOf(base.id.value)).isEmpty()) {
                            "Duplicate activity identity"
                        }
                        db.execute("INSERT INTO overlay_replay_seen VALUES (?)", listOf(base.id.value))
                    }
                    consume(batch.map { base -> replayOne(base, rules) })
                }
                complete()
            } finally {
                db.execute("DROP TABLE overlay_replay_seen")
            }
        }

    private fun replayOne(
        base: Activity,
        rules: List<Pair<Int, ClassificationRule>>,
        hasOverlays: Boolean = true,
    ): EffectiveActivity {
        val saved = if (hasOverlays) readOverlay(base.id) else null
        val user = saved?.second
        val chosenRule = rules.firstOrNull { it.second.matches(base) }
        if (user == null && chosenRule == null) {
            return EffectiveActivity(base, base, null, null, ClassificationOrigin.ORIGINAL, null, null, null, emptySet())
        }
        val kind = user?.kind ?: chosenRule?.second?.result ?: base.kind
        val origin =
            when {
                user?.kind != null -> ClassificationOrigin.USER
                chosenRule != null -> ClassificationOrigin.RULE
                else -> ClassificationOrigin.ORIGINAL
            }
        val amounts = user?.amounts.orEmpty()
        val corrected = base.movements.map { movement -> amounts[movement.id]?.let { movement.copy(amount = it) } ?: movement }
        return EffectiveActivity(
            base,
            base.copy(kind = kind, movements = corrected),
            user?.label,
            user?.note,
            origin,
            chosenRule?.second?.id?.takeIf { origin == ClassificationOrigin.RULE },
            chosenRule?.first?.takeIf { origin == ClassificationOrigin.RULE },
            saved?.first,
            amounts.keys - base.movements.map { it.id }.toSet(),
        )
    }

    fun setDecision(
        first: ActivityId,
        second: ActivityId,
        state: LinkState,
    ): Int =
        db.transaction {
            require(first != second) { "Cannot reconcile an activity with itself" }
            val ids = listOf(first.value, second.value).sorted()
            val previous =
                db
                    .query(
                        "SELECT revision, state FROM link_decisions WHERE first_id=? AND second_id=? ORDER BY revision DESC LIMIT 1",
                        ids,
                    ).singleOrNull()
            if (previous?.get(1) == state.name) return@transaction previous[0]!!.toInt()
            val revision = (previous?.get(0)?.toInt() ?: -1) + 1
            db.execute("INSERT INTO link_decisions VALUES (?, ?, ?, ?)", listOf(ids[0], ids[1], revision.toString(), state.name))
            revision
        }

    fun decisions(): List<LinkDecision> =
        db
            .query(
                "SELECT first_id, second_id, state FROM link_decisions l WHERE revision=(SELECT MAX(revision) FROM link_decisions WHERE first_id=l.first_id AND second_id=l.second_id) ORDER BY first_id, second_id",
            ).map { LinkDecision(ActivityId(it[0]!!), ActivityId(it[1]!!), LinkState.valueOf(it[2]!!)) }

    fun setDuplicateDecision(
        first: ActivityId,
        second: ActivityId,
        canonical: ActivityId,
        state: LinkState,
    ): Int =
        db.transaction {
            require(first != second && canonical in setOf(first, second)) { "Canonical activity must belong to a distinct pair" }
            val ids = listOf(first.value, second.value).sorted()
            val previous =
                db
                    .query(
                        "SELECT revision, canonical_id, state FROM duplicate_decisions WHERE first_id=? AND second_id=? ORDER BY revision DESC LIMIT 1",
                        ids,
                    ).singleOrNull()
            if (previous?.get(1) == canonical.value && previous[2] == state.name) return@transaction previous[0]!!.toInt()
            val revision = (previous?.get(0)?.toInt() ?: -1) + 1
            db.execute(
                "INSERT INTO duplicate_decisions VALUES (?, ?, ?, ?, ?)",
                listOf(ids[0], ids[1], revision.toString(), canonical.value, state.name),
            )
            revision
        }

    fun duplicateDecisions(): List<DuplicateDecision> =
        db
            .query(
                "SELECT first_id, second_id, canonical_id, state FROM duplicate_decisions l WHERE revision=(SELECT MAX(revision) FROM duplicate_decisions WHERE first_id=l.first_id AND second_id=l.second_id) ORDER BY first_id, second_id",
            ).map { DuplicateDecision(ActivityId(it[0]!!), ActivityId(it[1]!!), ActivityId(it[2]!!), LinkState.valueOf(it[3]!!)) }

    /**
     * The effective ledger: activities with accepted duplicates suppressed (only unique equal movements; all original
     * records remain available), and transfer links. A link is either a
     * reviewed decision or automatic: two activities of one on-chain transaction ([transaction] gives an activity's,
     * when known) that resolve to exactly one departure and its arrival, with no decision on the pair either way.
     */
    fun replayForLedger(
        activities: Collection<Activity>,
        scale: AmountScale = AmountScale.SAME_ASSET,
        transaction: (Activity) -> String? = { null },
    ): EffectiveLedger =
        db.transaction {
            val replayed = replayInTransaction(activities)
            val byId = replayed.associateBy { it.activity.id }
            val removed = mutableMapOf<ActivityId, MutableSet<EventId>>()
            val suppressed = mutableListOf<SuppressedMovement>()
            val conflicts = mutableListOf<DuplicateConflict>()
            for (decision in duplicateDecisions().filter { it.state == LinkState.ACCEPTED }) {
                val canonical = byId[decision.canonical]
                val duplicateId = if (decision.canonical == decision.first) decision.second else decision.first
                val duplicate = byId[duplicateId]

                when (
                    val resolution =
                        resolveDuplicate(canonical, duplicate, removed[decision.canonical].orEmpty(), removed[duplicateId].orEmpty())
                ) {
                    is DuplicateResolution.Conflict -> conflicts.add(DuplicateConflict(decision.first, decision.second, resolution.reason))
                    is DuplicateResolution.Matches ->
                        resolution.movements.forEach { movement ->
                            removed.getOrPut(movement.duplicateActivity) { mutableSetOf() }.add(movement.duplicateEvent)
                            suppressed.add(movement)
                        }
                }
            }
            val projected =
                replayed.mapNotNull { item ->
                    val movements = item.activity.movements.filter { it.id !in removed[item.activity.id].orEmpty() }
                    if (movements.isEmpty()) null else item.copy(activity = item.activity.copy(movements = movements))
                }
            val (links, linkConflicts) = resolveTransferLinks(projected, byId.keys, scale, transaction)
            EffectiveLedger(projected, suppressed, conflicts, links, linkConflicts)
        }

    private fun resolveTransferLinks(
        activities: List<EffectiveActivity>,
        originalIds: Set<ActivityId>,
        scale: AmountScale,
        transaction: (Activity) -> String?,
    ): Pair<List<TransferLink>, List<TransferLinkConflict>> {
        val byId = activities.associateBy { it.activity.id }
        val conflicts = mutableListOf<TransferLinkConflict>()
        val candidates = mutableListOf<Pair<LinkDecision, TransferLink>>()
        for (decision in decisions().filter { it.state == LinkState.ACCEPTED }) {
            val first = byId[decision.first]
            val second = byId[decision.second]

            if (io.valroot.core.model.TransactionChains
                    .conflict(first?.activity?.let(transaction), second?.activity?.let(transaction))
            ) {
                conflicts.add(TransferLinkConflict(decision.first, decision.second, "different transaction chains"))
                continue
            }
            when (val resolution = resolveTransfer(first, second, decision.first in originalIds, decision.second in originalIds, scale)) {
                is TransferResolution.Conflict -> conflicts.add(TransferLinkConflict(decision.first, decision.second, resolution.reason))
                is TransferResolution.Match -> candidates.add(decision to resolution.link)
            }
        }
        val claims =
            candidates
                .flatMap { (_, link) ->
                    listOf(link.outgoingActivity to link.outgoingEvent, link.incomingActivity to link.incomingEvent)
                }.groupingBy { it }
                .eachCount()
        val links =
            candidates.mapNotNull { (decision, link) ->
                if (claims.getValue(link.outgoingActivity to link.outgoingEvent) > 1 ||
                    claims.getValue(link.incomingActivity to link.incomingEvent) > 1
                ) {
                    conflicts.add(TransferLinkConflict(decision.first, decision.second, "movement claimed by multiple links"))
                    null
                } else {
                    link
                }
            }
        return links + automaticLinks(activities, links, scale, transaction) to
            conflicts.sortedWith(compareBy({ it.first.value }, { it.second.value }))
    }

    /** Links for pairs of activities that share an on-chain transaction; see [replayForLedger]. */
    private fun automaticLinks(
        activities: List<EffectiveActivity>,
        reviewed: List<TransferLink>,
        scale: AmountScale,
        transaction: (Activity) -> String?,
    ): List<TransferLink> {
        val decided = decisions().map { setOf(it.first, it.second) }.toSet()
        val claimed =
            reviewed
                .flatMap { listOf(it.outgoingActivity to it.outgoingEvent, it.incomingActivity to it.incomingEvent) }
                .toSet()
        return activities
            .mapNotNull { entry -> transaction(entry.activity)?.let { it to entry } }
            .groupBy({ it.first }, { it.second })
            .values
            .filter { it.size == 2 && setOf(it[0].activity.id, it[1].activity.id) !in decided }
            .mapNotNull { (first, second) ->
                (resolveTransfer(first, second, true, true, scale) as? TransferResolution.Match)?.link?.takeIf { link ->
                    (link.outgoingActivity to link.outgoingEvent) !in claimed && (link.incomingActivity to link.incomingEvent) !in claimed
                }
            }
    }
}
