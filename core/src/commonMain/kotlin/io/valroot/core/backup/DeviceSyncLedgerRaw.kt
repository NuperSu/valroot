package io.valroot.core.backup

import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.sha256

/** Maps equivalent source identities before unioning immutable payloads and their retrieval evidence. */
internal fun mergeDeviceSyncRaw(
    db: SqliteDatabase,
    choices: DeviceSyncChoices,
): Map<String, String> {
    db.execute("CREATE TEMP TABLE sync_raw_ids (peer_id TEXT PRIMARY KEY, local_id TEXT NOT NULL)")
    try {
        val collisions =
            db.query(
                "SELECT p.id FROM peer.raw_records p JOIN main.raw_records m ON m.id=p.id " +
                    "WHERE m.namespace<>p.namespace OR m.external_id<>p.external_id OR m.network<>p.network",
            )
        require(collisions.isEmpty()) { "A source record identifies different immutable evidence on the two devices" }
        db.execute(
            "INSERT INTO sync_raw_ids SELECT p.id, COALESCE(m.id,p.id) FROM peer.raw_records p " +
                "LEFT JOIN main.raw_records m ON m.namespace=p.namespace AND m.external_id=p.external_id AND m.network=p.network",
        )
        val aliases =
            db
                .query("SELECT peer_id, local_id FROM sync_raw_ids WHERE peer_id<>local_id")
                .associate { it[0]!! to it[1]!! }
        db.execute(
            "INSERT OR IGNORE INTO main.raw_records SELECT i.local_id,p.namespace,p.external_id,p.network " +
                "FROM peer.raw_records p JOIN sync_raw_ids i ON i.peer_id=p.id",
        )
        for (row in db.query(
            "SELECT i.local_id,p.checksum FROM peer.raw_revisions p JOIN sync_raw_ids i ON i.peer_id=p.record_id " +
                "JOIN main.raw_revisions m ON m.record_id=i.local_id AND m.checksum=p.checksum " +
                "WHERE m.payload<>p.payload OR m.payload_version<>p.payload_version",
        )) {
            val local = db.query("SELECT payload,payload_version FROM main.raw_revisions WHERE record_id=? AND checksum=?", row).single()
            val remote =
                db
                    .query(
                        "SELECT p.payload,p.payload_version FROM peer.raw_revisions p JOIN sync_raw_ids i ON i.peer_id=p.record_id " +
                            "WHERE i.local_id=? AND p.checksum=?",
                        row,
                    ).single()
            if (choices.preferPeer(
                    "raw-revision:${row[0]}:${row[1]}",
                    "Source payload ${sha256(row[0]!!).take(12)} has different metadata",
                    local,
                    remote,
                )
            ) {
                db.execute("UPDATE main.raw_revisions SET payload=?,payload_version=? WHERE record_id=? AND checksum=?", remote + row)
            }
        }
        db.execute(
            "INSERT OR IGNORE INTO main.raw_revisions SELECT i.local_id,p.checksum,p.payload,p.payload_version " +
                "FROM peer.raw_revisions p JOIN sync_raw_ids i ON i.peer_id=p.record_id",
        )
        for (row in db.query(
            "SELECT i.local_id,p.checksum,p.source_id,p.retrieved_at,m.context,p.context FROM peer.raw_observations p " +
                "JOIN sync_raw_ids i ON i.peer_id=p.record_id JOIN main.raw_observations m ON m.record_id=i.local_id " +
                "AND m.checksum=p.checksum AND m.source_id=p.source_id AND m.retrieved_at=p.retrieved_at WHERE m.context<>p.context",
        )) {
            val key = row.take(4)
            if (choices.preferPeer(
                    "raw-observation:${key.joinToString(":")}",
                    "Source observation ${sha256(row[0]!!).take(12)} has different metadata",
                    listOf(row[4]),
                    listOf(row[5]),
                )
            ) {
                db.execute(
                    "UPDATE main.raw_observations SET context=? WHERE record_id=? AND checksum=? AND source_id=? AND retrieved_at=?",
                    listOf(row[5]) + key,
                )
            }
        }
        db.execute(
            "INSERT OR IGNORE INTO main.raw_observations SELECT i.local_id,p.checksum,p.source_id,p.retrieved_at,p.context " +
                "FROM peer.raw_observations p JOIN sync_raw_ids i ON i.peer_id=p.record_id",
        )
        return aliases
    } finally {
        db.execute("DROP TABLE sync_raw_ids")
    }
}
