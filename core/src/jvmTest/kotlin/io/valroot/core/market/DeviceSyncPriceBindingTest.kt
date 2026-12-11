package io.valroot.core.market

import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceSyncPriceBindingTest {
    @Test
    fun bitcoinUsesItsBuiltInLinkWithoutAnExplicitCoinLinkRow() {
        BundledSqliteDatabase(":memory:").use { db ->
            schema(db)
            db.execute("INSERT INTO price_series VALUES (1, 'coingecko', 'USD', 'bitcoin:btc')")
            db.execute("INSERT INTO price_series VALUES (2, 'coingecko', 'USD', 'coingecko:bitcoin')")
            db.execute("INSERT INTO price_series_assets VALUES ('bitcoin:btc', 'USD', 'coingecko', 1)")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((2 << 43) + 100, 100, '150.00')")
            reconcileDeviceSyncPriceBindings(db)
            assertEquals(
                listOf(listOf("150.00")),
                db.query("SELECT value FROM price_series_assets JOIN price_points ON series=id >> 43"),
            )
        }
    }

    @Test
    fun selectedCoinLinkRebindsOnlyItsProviderSeriesAndKeepsOtherCoinHistorySeparate() {
        BundledSqliteDatabase(":memory:").use { db ->
            schema(db)
            db.execute("INSERT INTO asset_coin_links VALUES ('token', 'new-coin')")
            db.execute("INSERT INTO price_series VALUES (1, 'coingecko', 'USD', 'coingecko:old-coin')")
            db.execute("INSERT INTO price_series VALUES (2, 'coingecko', 'USD', 'coingecko:new-coin')")
            db.execute("INSERT INTO price_series VALUES (3, 'defillama', 'USD', 'coingecko:old-coin')")
            db.execute("INSERT INTO price_series VALUES (4, 'defillama', 'USD', 'coingecko:new-coin')")
            db.execute("INSERT INTO price_series VALUES (5, 'kraken', 'USD', 'token')")
            db.execute("INSERT INTO price_series_assets VALUES ('token', 'USD', 'coingecko', 1)")
            db.execute("INSERT INTO price_series_assets VALUES ('token', 'USD', 'defillama', 3)")
            db.execute("INSERT INTO price_series_assets VALUES ('token', 'USD', 'kraken', 5)")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((1 << 43) + 100, 10, '1')")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((2 << 43) + 100, 20, '2')")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((3 << 43) + 100, 10, '3')")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((4 << 43) + 100, 20, '4')")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((5 << 43) + 100, 10, '5')")

            reconcileDeviceSyncPriceBindings(db)

            assertEquals(
                listOf("2", "4", "5"),
                db.query("SELECT series FROM price_series_assets ORDER BY provider").map { it.single() },
            )
            assertEquals(
                listOf("2", "4"),
                db
                    .query(
                        "SELECT p.value FROM price_series_assets m JOIN price_points p " +
                            "ON p.id >= (m.series << 43) AND p.id < ((m.series + 1) << 43) " +
                            "WHERE m.provider IN ('coingecko','defillama') ORDER BY m.provider",
                    ).map { it.single() },
            )
            assertEquals("1", db.query("SELECT value FROM price_points WHERE id=(1 << 43) + 100").single().single())
            assertEquals("3", db.query("SELECT value FROM price_points WHERE id=(3 << 43) + 100").single().single())
        }
    }

    @Test
    fun assetOwnedObservationJoinsSelectedCoinWithoutImportingThePreviousCoin() {
        BundledSqliteDatabase(":memory:").use { db ->
            schema(db)
            db.execute("INSERT INTO asset_coin_links VALUES ('token', 'effective')")
            db.execute("INSERT INTO price_series VALUES (1, 'coingecko', 'USD', 'token')")
            db.execute("INSERT INTO price_series VALUES (2, 'coingecko', 'USD', 'coingecko:effective')")
            db.execute("INSERT INTO price_series_assets VALUES ('token', 'USD', 'coingecko', 1)")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((1 << 43) + 100, 10, 'asset-observation')")
            db.execute("INSERT INTO price_points(id, observed_at, value) VALUES ((2 << 43) + 200, 20, 'coin-observation')")

            reconcileDeviceSyncPriceBindings(db)

            assertEquals(listOf("2"), db.query("SELECT series FROM price_series_assets").single())
            assertEquals(
                listOf("asset-observation", "coin-observation"),
                db.query("SELECT value FROM price_points WHERE id >= (2 << 43) AND id < (3 << 43) ORDER BY id").map { it.single() },
            )
        }
    }

    @Test
    fun peerAssetOwnedSeriesSurvivesWhenLocalBindingAlreadyUsesSharedSeries() {
        BundledSqliteDatabase(":memory:").use { db ->
            schema(db)
            db.execute("ATTACH DATABASE ':memory:' AS peer")
            db.execute("INSERT INTO asset_coin_links VALUES ('token', 'effective')")
            db.execute("INSERT INTO price_series VALUES (1, 'coingecko', 'USD', 'coingecko:effective')")
            db.execute("INSERT INTO price_series VALUES (2, 'coingecko', 'USD', 'token')")
            db.execute("INSERT INTO price_series_assets VALUES ('token', 'USD', 'coingecko', 1)")
            db.execute("CREATE TABLE peer.price_series(id INTEGER PRIMARY KEY, provider TEXT, quote TEXT, key TEXT)")
            db.execute("CREATE TABLE peer.price_series_assets(asset TEXT, quote TEXT, provider TEXT, series INTEGER)")
            db.execute("CREATE TABLE peer.price_points(id INTEGER PRIMARY KEY, observed_at INTEGER, value TEXT, confirmed_at INTEGER)")
            db.execute("INSERT INTO peer.price_series VALUES (1, 'coingecko', 'USD', 'token')")
            db.execute("INSERT INTO peer.price_series_assets VALUES ('token', 'USD', 'coingecko', 1)")
            db.execute("INSERT INTO peer.price_points(id, observed_at, value) VALUES ((1 << 43) + 300, 30, 'peer-asset-price')")

            importPeerAssetOwnedPriceSeries(db)

            assertEquals(
                listOf(
                    "peer-asset-price",
                ),
                db.query("SELECT value FROM price_points WHERE id >= (1 << 43) AND id < (2 << 43)").map {
                    it.single()
                },
            )
        }
    }

    private fun schema(db: BundledSqliteDatabase) {
        db.execute("CREATE TABLE asset_coin_links(asset_id TEXT PRIMARY KEY, coin_id TEXT NOT NULL)")
        db.execute("CREATE TABLE price_series(id INTEGER PRIMARY KEY, provider TEXT, quote TEXT, key TEXT, UNIQUE(provider,quote,key))")
        db.execute(
            "CREATE TABLE price_series_assets(asset TEXT, quote TEXT, provider TEXT, series INTEGER, PRIMARY KEY(asset,quote,provider))",
        )
        db.execute("CREATE TABLE price_points(id INTEGER PRIMARY KEY, observed_at INTEGER, value TEXT, confirmed_at INTEGER)")
    }
}
