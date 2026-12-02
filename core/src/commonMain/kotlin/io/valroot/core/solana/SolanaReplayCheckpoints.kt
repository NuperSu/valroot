package io.valroot.core.solana

import io.valroot.core.ledger.Activity
import io.valroot.core.model.AssetId
import io.valroot.core.model.parseBounded
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.sha256
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Compact replay accelerators. The caller commits these together with raw history and projected activities. */
class SolanaReplayCheckpoints(
    private val db: SqliteDatabase,
) {
    /** Inputs affecting attribution, including a caller-supplied digest of certified mint fee history. */
    data class Evidence(
        val ignoredMints: Set<String> = emptySet(),
        val blockTimes: Map<Long, Long> = emptyMap(),
        val feeEvidence: String = "",
        val rewards: List<SolanaStakeReward> = emptyList(),
    )

    init {
        db.execute(
            "CREATE TABLE IF NOT EXISTS solana_replay_checkpoints (wallet TEXT NOT NULL, slot INTEGER NOT NULL, " +
                "version TEXT NOT NULL, prefix_digest TEXT NOT NULL, evidence_digest TEXT NOT NULL, " +
                "activity_digest TEXT NOT NULL, state TEXT NOT NULL, PRIMARY KEY(wallet, slot))",
        )
    }

    /** Restores the newest verified prefix; any mismatch safely falls back to an older checkpoint or full replay. */
    fun restore(
        wallet: String,
        transactions: List<SolanaTransaction>,
        evidence: Evidence,
        currentActivities: List<Activity>,
    ): SolanaDecoder.Replay? {
        val ordered = transactions.distinctBy { it.signature }.sortedWith(SolanaDecoder.CHAIN_ORDER)
        val rows =
            db.query(
                "SELECT slot, version, prefix_digest, evidence_digest, activity_digest, state " +
                    "FROM solana_replay_checkpoints WHERE wallet=? ORDER BY slot DESC",
                listOf(wallet),
            )
        for (row in rows) {
            val slot = row[0]!!.toLong()
            val prefix = ordered.takeWhile { it.slot <= slot }
            val activities = activitiesThrough(wallet, slot, currentActivities)
            val valid =
                row[1] == SolanaDecoder.VERSION &&
                    complete(prefix, slot) &&
                    row[2] == prefixDigest(prefix) &&
                    row[3] == evidenceDigest(evidence, slot) &&
                    row[4] == activityDigest(activities)
            val replay = if (valid) runCatching { decode(row[5]!!, prefix.last(), evidence, activities) }.getOrNull() else null
            if (replay != null) return replay
            db.execute("DELETE FROM solana_replay_checkpoints WHERE wallet=? AND slot=?", listOf(wallet, slot.toString()))
        }
        return null
    }

    /** Saves only a complete slot boundary, retaining the four most recent checkpoints. */
    fun save(
        wallet: String,
        transactions: List<SolanaTransaction>,
        replay: SolanaDecoder.Replay,
        evidence: Evidence,
        minSlotInterval: Long = 1024,
    ) {
        require(minSlotInterval >= 0)
        val last = replay.last ?: return
        if (replay.deferredFromSlot != null || replay.ignoredMints != evidence.ignoredMints) return
        val prefix = transactions.distinctBy { it.signature }.sortedWith(SolanaDecoder.CHAIN_ORDER).takeWhile { it.slot <= last.slot }
        if (!complete(prefix, last.slot) || prefix.last().signature != last.signature) return
        val previous =
            db
                .query(
                    "SELECT MAX(slot) FROM solana_replay_checkpoints WHERE wallet=?",
                    listOf(wallet),
                ).single()
                .single()
                ?.toLong()
        if (previous != null && last.slot > previous && last.slot - previous < minSlotInterval) return
        val activities = activitiesThrough(wallet, last.slot, replay.activities)
        db.execute(
            "INSERT OR REPLACE INTO solana_replay_checkpoints VALUES (?, ?, ?, ?, ?, ?, ?)",
            listOf(
                wallet,
                last.slot.toString(),
                SolanaDecoder.VERSION,
                prefixDigest(prefix),
                evidenceDigest(evidence, last.slot),
                activityDigest(activities),
                encode(replay),
            ),
        )
        val retained = db.query("SELECT slot FROM solana_replay_checkpoints WHERE wallet=? ORDER BY slot DESC", listOf(wallet))
        retained.drop(4).forEach {
            db.execute("DELETE FROM solana_replay_checkpoints WHERE wallet=? AND slot=?", listOf(wallet, it[0]))
        }
    }

    private fun complete(
        prefix: List<SolanaTransaction>,
        slot: Long,
    ): Boolean =
        prefix.lastOrNull()?.slot == slot &&
            prefix.all { it.index != null } &&
            prefix.groupBy { it.slot }.values.all { group -> group.map { it.index }.distinct().size == group.size }

    private fun prefixDigest(prefix: List<SolanaTransaction>): String = sha256(prefix.joinToString("\n") { it.toString() })

    private fun evidenceDigest(
        evidence: Evidence,
        slot: Long,
    ): String =
        sha256(
            buildString {
                appendLine(evidence.ignoredMints.sorted().joinToString(","))
                evidence.blockTimes
                    .filterKeys { it <= slot }
                    .entries
                    .sortedBy { it.key }
                    .forEach { (key, value) -> appendLine("$key:$value") }
                appendLine(evidence.feeEvidence)
                evidence.rewards
                    .filter { it.effectiveSlot == null || it.effectiveSlot <= slot }
                    .sortedWith(compareBy({ it.stakeAccount }, { it.epoch }))
                    .forEach { appendLine(it.toString()) }
            },
        )

    private fun activitiesThrough(
        wallet: String,
        slot: Long,
        activities: List<Activity>,
    ): List<Activity> =
        activities
            .filter { activity ->
                activity.id.value.endsWith(":$wallet") &&
                    activity.orderingKey.startsWith("solana-chain:") &&
                    (
                        activity.orderingKey
                            .split(':')
                            .getOrNull(1)
                            ?.toLongOrNull()
                            ?.let { it <= slot } == true
                    )
            }.sortedWith(compareBy({ it.orderingKey }, { it.id.value }))

    private fun activityDigest(activities: List<Activity>): String = sha256(activities.joinToString("\n") { it.toString() })

    private fun encode(replay: SolanaDecoder.Replay): String =
        buildJsonObject {
            put(
                "tokens",
                JsonArray(
                    replay.ownership.tokenAccounts.entries.sortedBy { it.key }.map { (key, value) ->
                        JsonArray(listOf(key, value.owner, value.mint).map(::JsonPrimitive))
                    },
                ),
            )
            put(
                "stakes",
                JsonArray(
                    replay.ownership.stakeAccounts.entries.sortedBy { it.key }.map { (key, value) ->
                        JsonArray(listOf(key, value.staker, value.withdrawer).map(::JsonPrimitive))
                    },
                ),
            )
            put(
                "gaps",
                JsonArray(
                    replay.gaps.map {
                        JsonArray(listOf(it.signature, it.asset?.value.orEmpty(), it.reason.name).map(::JsonPrimitive))
                    },
                ),
            )
            put("undated", JsonArray(replay.undatedSlots.sorted().map(::JsonPrimitive)))
            put("last", replay.last!!.signature)
        }.toString()

    private fun decode(
        text: String,
        last: SolanaTransaction,
        evidence: Evidence,
        activities: List<Activity>,
    ): SolanaDecoder.Replay {
        val node = Json.parseBounded(text).jsonObject
        require(node.getValue("last").jsonPrimitive.content == last.signature)

        fun rows(key: String) = node.getValue(key).jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.content } }
        val ownership =
            SolanaOwnership(
                rows("tokens").associate { it[0] to SolanaTokenAccount(it[1], it[2]) },
                rows("stakes").associate { it[0] to SolanaStakeAccount(it[1], it[2]) },
            )
        val gaps = rows("gaps").map { SolanaGap(it[0], it[1].takeIf(String::isNotEmpty)?.let(::AssetId), SolanaGapReason.valueOf(it[2])) }
        return SolanaDecoder.Replay(
            activities,
            gaps,
            ownership,
            null,
            last,
            evidence.ignoredMints,
            node
                .getValue("undated")
                .jsonArray
                .map { it.jsonPrimitive.content.toLong() }
                .toSet(),
        )
    }
}
