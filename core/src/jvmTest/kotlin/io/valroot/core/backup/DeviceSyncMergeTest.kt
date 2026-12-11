package io.valroot.core.backup

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.RawObservation
import io.valroot.core.storage.Store
import io.valroot.core.storage.sha256
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeviceSyncMergeTest {
    @Test
    fun manualConflictShowsExactAmountsAndAccountNamesForBothChoices() {
        val directory = createTempDirectory("valroot-conflict-preview").toFile()
        try {
            val local = directory.resolve("local.sqlite").path
            val peer = directory.resolve("peer.sqlite").path
            BundledSqliteDatabase(local).use { db ->
                PortfolioApplication(db) { 1_700_000_000_000L }.demo.seed()
                BundledSqliteDatabase(peer).use { other ->
                    PortfolioApplication(other) { 1_700_000_000_000L }.demo.seed()
                    other.execute("UPDATE ledger_movements SET units='150000000' WHERE activity_id='demo-deposit'")
                }
                val conflict = mergeDeviceSnapshots(db, peer, null, emptyMap()).single()
                assertTrue(("Date" to "2023-11-14T22:13:20Z") in conflict.localPreview)
                assertTrue(("Account" to "Example wallet") in conflict.localPreview)
                assertTrue(("Amount" to "1.25000000 BTC") in conflict.localPreview)
                assertTrue(("Amount" to "1.50000000 BTC") in conflict.remotePreview)
                assertEquals(emptyList(), mergeDeviceSnapshots(db, peer, null, mapOf(conflict.id to true)))
                assertEquals(
                    listOf("150000000"),
                    db.query("SELECT units FROM ledger_movements WHERE activity_id='demo-deposit' ORDER BY revision DESC LIMIT 1").single(),
                )
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun sourceRevisionsAndQuotesFromBothDevicesSurviveAnUnlinkedMerge() {
        val directory = Files.createTempDirectory("valroot-sync-merge").toFile()
        try {
            val left = directory.resolve("left.sqlite").path
            val right = directory.resolve("right.sqlite").path
            BundledSqliteDatabase(left).use { db ->
                populate(db, 1, 1_700_000_000_000L, "123.45")
                BundledSqliteDatabase(right).use { peer -> populate(peer, 4, 1_700_000_000_001L, "124.56") }
                assertEquals(emptyList(), mergeDeviceSnapshots(db, right, null, emptyMap()))
                assertEquals(
                    1,
                    db
                        .query("SELECT count(*) FROM raw_records")
                        .single()
                        .single()!!
                        .toInt(),
                )
                assertEquals(
                    2,
                    db
                        .query("SELECT count(*) FROM raw_revisions")
                        .single()
                        .single()!!
                        .toInt(),
                )
                assertEquals(
                    2,
                    db
                        .query("SELECT count(*) FROM raw_observations")
                        .single()
                        .single()!!
                        .toInt(),
                )
                assertEquals(listOf("123.45", "124.56"), db.query("SELECT value FROM price_points ORDER BY id").map { it.single() })
                assertEquals(listOf("1"), db.query("SELECT id FROM price_series").single())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun priceConfirmationsPreventAnOlderPeerCorrection() {
        val directory = Files.createTempDirectory("valroot-price-confirmation").toFile()
        try {
            val left = directory.resolve("left.sqlite").path
            val right = directory.resolve("right.sqlite").path
            BundledSqliteDatabase(left).use { db ->
                populate(db, 1, 100, "10")
                db.execute("UPDATE price_points SET confirmed_at=300")
                BundledSqliteDatabase(right).use { peer ->
                    populate(peer, 4, 100, "20")
                    peer.execute("UPDATE price_points SET observed_at=200")
                }
                assertEquals(emptyList(), mergeDeviceSnapshots(db, right, null, emptyMap()))
                assertEquals(listOf("10", "100", "300"), db.query("SELECT value, observed_at, confirmed_at FROM price_points").single())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun populate(
        db: BundledSqliteDatabase,
        series: Int,
        at: Long,
        quote: String,
    ) {
        val app = PortfolioApplication(db) { 1_700_000_000_000L }
        app.demo.seed()
        app.snapshot()
        val payload = "fixture-$series"
        Store(db).ingest(
            RawObservation(
                "fixture:record",
                "fixture",
                "record",
                "fixture",
                "test-source",
                kotlin.time.Instant
                    .fromEpochMilliseconds(at)
                    .toString(),
                payload,
                "fixture-1",
                sha256(payload),
                "",
            ),
        )
        db.execute("INSERT INTO price_series VALUES (?, 'kraken', 'USD', 'bitcoin:btc')", listOf(series.toString()))
        db.execute("INSERT INTO price_series_assets VALUES ('bitcoin:btc', 'USD', 'kraken', ?)", listOf(series.toString()))
        db.execute(
            "INSERT INTO price_points(id, observed_at, value) VALUES (?, ?, ?)",
            listOf(((series.toLong() shl 43) + at).toString(), at.toString(), quote),
        )
    }
}
