package io.valroot.core.market

import io.valroot.core.backup.DeviceSyncChoices
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.storage.SqliteDatabase
import kotlin.time.Instant

/** Merges price observations from the attached `peer` snapshot into the destination snapshot. */
internal fun mergeDeviceSyncPrices(
    db: SqliteDatabase,
    choices: DeviceSyncChoices,
) {
    val seriesJoin = "JOIN main.price_series dst ON dst.provider=src.provider AND dst.quote=src.quote AND dst.key=src.key"
    val bits = ProviderPriceStore.TIME_BITS
    val mask = ProviderPriceStore.MAX_TIME - 1
    db.execute(
        "INSERT INTO main.price_series(provider, quote, key) SELECT provider, quote, key FROM peer.price_series " +
            "WHERE 1 ORDER BY provider, quote, key ON CONFLICT(provider, quote, key) DO NOTHING",
    )
    importPeerAssetOwnedPriceSeries(db)
    // Copy bindings first; the effective coin links below decide which shared series an asset can read.
    db.execute(
        "INSERT INTO main.price_series_assets(asset, quote, provider, series) " +
            "SELECT m.asset, m.quote, m.provider, dst.id FROM peer.price_series_assets m " +
            "JOIN peer.price_series src ON src.id=m.series $seriesJoin WHERE 1 ON CONFLICT(asset, quote, provider) DO NOTHING",
    )

    db.execute(
        "INSERT INTO main.price_points(id, observed_at, value, confirmed_at) " +
            "SELECT (dst.id << $bits) + (p.id & $mask), p.observed_at, p.value, p.confirmed_at FROM peer.price_points p " +
            "JOIN peer.price_series src ON src.id=(p.id >> $bits) $seriesJoin WHERE 1 " +
            providerPriceMergeSql,
    )

    reconcileDeviceSyncPriceBindings(db)

    // Preserve manual rows and their conflict handling before merging legacy provider rows.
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
            fun preview(values: List<String?>): List<Pair<String, String>> {
                fun assetLabel(id: String?): String {
                    if (id == null) return "Unknown"
                    return db
                        .query("SELECT symbol FROM market_metadata WHERE asset_id=? ORDER BY effective_at DESC LIMIT 1", listOf(id))
                        .singleOrNull()
                        ?.single() ?: id
                }
                return listOf(
                    "Date" to Instant.fromEpochMilliseconds(values[4]!!.toLong()).toString(),
                    "Asset" to assetLabel(values[0]),
                    "Currency" to assetLabel(values[1]),
                    "Price" to values[2].orEmpty(),
                )
            }
            val preferPeer =
                choices.preferPeer(
                    "manual-market-price:$id",
                    "Manual price at ${row[5]}",
                    previous,
                    payload,
                    preview(previous),
                    preview(payload),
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

    // Carry withdrawal history only when its manual price is present in the merged database.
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

/** Keeps peer asset-owned observations reachable when a local shared binding wins the asset/provider key conflict. */
internal fun importPeerAssetOwnedPriceSeries(db: SqliteDatabase) {
    val bits = ProviderPriceStore.TIME_BITS
    val mask = ProviderPriceStore.MAX_TIME - 1
    db.execute(
        "INSERT OR IGNORE INTO main.price_series(provider, quote, key) " +
            "SELECT DISTINCT m.provider, m.quote, 'coingecko:' || l.coin_id FROM peer.price_series_assets m " +
            "JOIN peer.price_series own ON own.id=m.series AND own.key=m.asset " +
            "JOIN $effectivePriceLinks l ON l.asset_id=m.asset " +
            "WHERE m.provider IN ('coingecko','defillama')",
    )
    db.execute(
        "INSERT INTO main.price_points(id, observed_at, value, confirmed_at) " +
            "SELECT (target.id << $bits) + (p.id & $mask), p.observed_at, p.value, p.confirmed_at " +
            "FROM peer.price_series_assets m JOIN peer.price_series own ON own.id=m.series AND own.key=m.asset " +
            "JOIN $effectivePriceLinks l ON l.asset_id=m.asset " +
            "JOIN main.price_series target ON target.provider=m.provider AND target.quote=m.quote " +
            "AND target.key='coingecko:' || l.coin_id JOIN peer.price_points p " +
            "ON p.id >= (own.id << $bits) AND p.id < ((own.id + 1) << $bits) " +
            "WHERE m.provider IN ('coingecko','defillama') " +
            providerPriceMergeSql,
    )
}

/** Reconciles bindings using the effective coin links selected by DeviceSyncTables.merge(). */
internal fun reconcileDeviceSyncPriceBindings(db: SqliteDatabase) {
    val bits = ProviderPriceStore.TIME_BITS
    val mask = ProviderPriceStore.MAX_TIME - 1
    // A peer can contribute a shared coin series while the destination still binds this asset to its previous
    // CoinGecko coin. Asset-owned observations join the selected series; a different coin's points stay isolated.
    db.execute(
        "INSERT OR IGNORE INTO main.price_series(provider, quote, key) " +
            "SELECT DISTINCT m.provider, m.quote, 'coingecko:' || l.coin_id FROM main.price_series_assets m " +
            "JOIN main.price_series s ON s.id=m.series JOIN $effectivePriceLinks l ON l.asset_id=m.asset " +
            "WHERE m.provider IN ('coingecko','defillama') AND (s.key=m.asset OR s.key LIKE 'coingecko:%')",
    )
    // Fold only an asset's private series into its newly selected shared series. A shared old coin series may still
    // serve other assets, so rebinding this asset must not move any of those observations.
    db.execute(
        "INSERT INTO main.price_points(id, observed_at, value, confirmed_at) " +
            "SELECT (target.id << $bits) + (p.id & $mask), p.observed_at, p.value, p.confirmed_at " +
            "FROM main.price_series_assets m JOIN main.price_series own ON own.id=m.series AND own.key=m.asset " +
            "JOIN $effectivePriceLinks l ON l.asset_id=m.asset " +
            "JOIN main.price_series target ON target.provider=m.provider AND target.quote=m.quote " +
            "AND target.key='coingecko:' || l.coin_id JOIN main.price_points p " +
            "ON p.id >= (own.id << $bits) AND p.id < ((own.id + 1) << $bits) " +
            "WHERE m.provider IN ('coingecko','defillama') " +
            providerPriceMergeSql,
    )
    db.execute(
        "UPDATE main.price_series_assets SET series=(SELECT target.id FROM main.price_series own " +
            "JOIN $effectivePriceLinks l ON l.asset_id=price_series_assets.asset " +
            "JOIN main.price_series target ON target.provider=price_series_assets.provider " +
            "AND target.quote=price_series_assets.quote AND target.key='coingecko:' || l.coin_id " +
            "WHERE own.id=price_series_assets.series AND price_series_assets.provider IN ('coingecko','defillama') " +
            "AND (own.key=price_series_assets.asset OR own.key LIKE 'coingecko:%')) " +
            "WHERE EXISTS (SELECT 1 FROM main.price_series own JOIN $effectivePriceLinks l " +
            "ON l.asset_id=price_series_assets.asset WHERE own.id=price_series_assets.series " +
            "AND price_series_assets.provider IN ('coingecko','defillama') " +
            "AND (own.key=price_series_assets.asset OR own.key LIKE 'coingecko:%'))",
    )
}

// Bitcoin's built-in link applies even without a row in asset_coin_links.
private val effectivePriceLinks =
    "(SELECT asset_id,coin_id FROM main.asset_coin_links WHERE asset_id<>'${BITCOIN_ASSET.value}' " +
        "UNION ALL SELECT '${BITCOIN_ASSET.value}','bitcoin')"

/** Equal values retain their first visibility while their newest confirmation prevents stale corrections. */
private val providerPriceMergeSql =
    "ON CONFLICT(id) DO UPDATE SET observed_at=CASE WHEN excluded.value=price_points.value " +
        "THEN MIN(excluded.observed_at,price_points.observed_at) ELSE excluded.observed_at END, " +
        "value=excluded.value, confirmed_at=MAX(COALESCE(excluded.confirmed_at,excluded.observed_at)," +
        "COALESCE(price_points.confirmed_at,price_points.observed_at)) " +
        "WHERE COALESCE(excluded.confirmed_at,excluded.observed_at)>COALESCE(price_points.confirmed_at,price_points.observed_at) " +
        "OR (COALESCE(excluded.confirmed_at,excluded.observed_at)=COALESCE(price_points.confirmed_at,price_points.observed_at) " +
        "AND excluded.value>price_points.value) " +
        "OR (excluded.value=price_points.value AND excluded.observed_at<price_points.observed_at)"
