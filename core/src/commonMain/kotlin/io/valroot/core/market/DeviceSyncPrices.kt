package io.valroot.core.market

import io.valroot.core.backup.DeviceSyncChoices
import io.valroot.core.storage.SqliteDatabase

/** Merges price observations from the attached `peer` snapshot into the destination snapshot. */
internal fun mergeDeviceSyncPrices(
    db: SqliteDatabase,
    choices: DeviceSyncChoices,
) {
    val seriesJoin = "JOIN main.price_series dst ON dst.provider=src.provider AND dst.quote=src.quote AND dst.key=src.key"
    db.execute(
        "INSERT INTO main.price_series(provider, quote, key) SELECT provider, quote, key FROM peer.price_series " +
            "WHERE 1 ORDER BY provider, quote, key ON CONFLICT(provider, quote, key) DO NOTHING",
    )
    // Distinct series remain available by their provider identity. Existing asset bindings are kept when they differ.
    db.execute(
        "INSERT INTO main.price_series_assets(asset, quote, provider, series) " +
            "SELECT m.asset, m.quote, m.provider, dst.id FROM peer.price_series_assets m " +
            "JOIN peer.price_series src ON src.id=m.series $seriesJoin WHERE 1 ON CONFLICT(asset, quote, provider) DO NOTHING",
    )
    val bits = ProviderPriceStore.TIME_BITS
    val mask = ProviderPriceStore.MAX_TIME - 1
    db.execute(
        "INSERT INTO main.price_points(id, observed_at, value) " +
            "SELECT (dst.id << $bits) + (p.id & $mask), p.observed_at, p.value FROM peer.price_points p " +
            "JOIN peer.price_series src ON src.id=(p.id >> $bits) $seriesJoin WHERE 1 " +
            "ON CONFLICT(id) DO UPDATE SET observed_at=excluded.observed_at, value=excluded.value " +
            "WHERE excluded.observed_at>price_points.observed_at " +
            "OR (excluded.observed_at=price_points.observed_at AND excluded.value>price_points.value)",
    )

    // Manual rows are durable user edits. Preserve withdrawal history and report an ID collision for the caller's
    // conflict resolver; provider rows in this legacy table are selected by their logical observation key below.
    for (row in db.query(
        "SELECT id, base_asset, quote_asset, value, provider, valid_at, observed_at, manual, revision FROM peer.market_prices WHERE manual=1 ORDER BY id",
    )) {
        val id = row[0]!!
        val previous =
            db
                .query(
                    "SELECT base_asset, quote_asset, value, provider, valid_at, observed_at, manual, revision FROM market_prices WHERE id=?",
                    listOf(id),
                ).singleOrNull()
        val payload = row.drop(1)
        if (previous != null && previous != payload) {
            val preferPeer =
                choices.preferPeer(
                    "manual-market-price:$id",
                    "Manual price at ${row[5]}",
                    previous,
                    payload,
                )
            if (preferPeer) {
                db.execute(
                    "UPDATE market_prices SET base_asset=?, quote_asset=?, value=?, provider=?, valid_at=CAST(? AS INTEGER), " +
                        "observed_at=CAST(? AS INTEGER), manual=1, revision=CAST(? AS INTEGER) WHERE id=?",
                    listOf(row[1], row[2], row[3], row[4], row[5], row[6], row[8], id),
                )
                continue
            } else {
                continue
            }
        }
        db.execute(
            "INSERT OR IGNORE INTO market_prices(id, base_asset, quote_asset, value, provider, valid_at, observed_at, manual, revision) " +
                "VALUES (?, ?, ?, ?, ?, CAST(? AS INTEGER), CAST(? AS INTEGER), 1, CAST(? AS INTEGER))",
            listOf(id, row[1], row[2], row[3], row[4], row[5], row[6], row[8]),
        )
    }
    for (row in db.query(
        "SELECT price_id, effective_at, observed_at FROM peer.market_override_withdrawals ORDER BY price_id, effective_at, observed_at",
    )) {
        val local = db.query("SELECT manual FROM market_prices WHERE id=?", listOf(row[0]!!)).singleOrNull()
        if (local?.single() == "1") {
            db.execute(
                "INSERT OR IGNORE INTO market_override_withdrawals(price_id, effective_at, observed_at) VALUES (?, CAST(? AS INTEGER), CAST(? AS INTEGER))",
                row,
            )
        }
    }

    // Older snapshots can still contain provider observations in market_prices. Merge each logical key by its
    // newest observation while retaining the selected source row's stable ID.
    for (row in db.query(
        "SELECT id, base_asset, quote_asset, value, provider, valid_at, observed_at, revision FROM peer.market_prices WHERE manual=0 ORDER BY base_asset, quote_asset, provider, valid_at",
    )) {
        val logical = listOf(row[1], row[2], row[4], row[5])
        val previous =
            db
                .query(
                    "SELECT id, observed_at, revision FROM market_prices WHERE manual=0 AND base_asset=? AND quote_asset=? AND provider=? AND valid_at=? ORDER BY observed_at DESC, revision DESC, id ASC LIMIT 1",
                    logical,
                ).singleOrNull()
        val shouldTakePeer =
            previous == null ||
                row[6]!!.toLong() > previous[1]!!.toLong() ||
                (row[6]!!.toLong() == previous[1]!!.toLong() && row[7]!!.toLong() > previous[2]!!.toLong())
        if (!shouldTakePeer) continue
        if (previous != null && previous[0] != row[0]) db.execute("DELETE FROM market_prices WHERE id=? AND manual=0", listOf(previous[0]))
        db.execute(
            "INSERT OR IGNORE INTO market_prices(id, base_asset, quote_asset, value, provider, valid_at, observed_at, manual, revision) " +
                "VALUES (?, ?, ?, ?, ?, CAST(? AS INTEGER), CAST(? AS INTEGER), 0, CAST(? AS INTEGER))",
            listOf(row[0], row[1], row[2], row[3], row[4], row[5], row[6], row[7]),
        )
    }
}
