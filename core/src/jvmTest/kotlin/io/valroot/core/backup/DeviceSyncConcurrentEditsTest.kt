package io.valroot.core.backup

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DeviceSyncConcurrentEditsTest {
    private val btc = AssetId("bitcoin:btc")
    private val eth = AssetId("coingecko:ethereum")
    private val sol = AssetId("coingecko:solana")
    private val usdc = AssetId("coingecko:usd-coin")

    @Test
    fun independentOwnershipFieldsAndFavoriteMembershipsConverge() =
        withSharedBase { db, local, peer, base ->
            db.execute("UPDATE accounts SET label='Phone name' WHERE id='wallet'")
            db.execute("UPDATE portfolios SET currency='EUR' WHERE id='main'")
            app(db).market.setFavorites(setOf(eth, sol))
            BundledSqliteDatabase(peer).use { remote ->
                remote.execute("UPDATE accounts SET owner_id='business' WHERE id='wallet'")
                remote.execute("UPDATE portfolios SET label='Work' WHERE id='main'")
                app(remote).market.setFavorites(setOf(btc, usdc))
            }

            fun assertMerged(on: BundledSqliteDatabase) {
                assertEquals(
                    listOf("Phone name", "business"),
                    on.query("SELECT label, owner_id FROM accounts WHERE id='wallet'").single(),
                )
                assertEquals(listOf("Work", "EUR"), on.query("SELECT label, currency FROM portfolios WHERE id='main'").single())
                assertEquals(setOf(sol, usdc), app(on).market.favorites())
            }

            assertEquals(emptyList(), mergeDeviceSnapshots(db, peer, base, emptyMap()))
            assertMerged(db)
            BundledSqliteDatabase(peer).use { remote ->
                assertEquals(emptyList(), mergeDeviceSnapshots(remote, local, base, emptyMap()))
                assertMerged(remote)
            }
            assertEquals(emptyList(), mergeDeviceSnapshots(db, peer, base, emptyMap()))
            assertMerged(db)
        }

    @Test
    fun choosingAConflictingNameDoesNotDiscardAnIndependentOwnershipChange() =
        withSharedBase { db, _, peer, base ->
            db.execute("UPDATE accounts SET label='Phone name', owner_id='business' WHERE id='wallet'")
            BundledSqliteDatabase(peer).use { it.execute("UPDATE accounts SET label='Desktop name' WHERE id='wallet'") }
            val conflict = mergeDeviceSnapshots(db, peer, base, emptyMap()).single()
            assertEquals(listOf("Name" to "Phone name"), conflict.localPreview)
            assertEquals(listOf("Name" to "Desktop name"), conflict.remotePreview)
            assertEquals(emptyList(), mergeDeviceSnapshots(db, peer, base, mapOf(conflict.id to true)))
            assertEquals(
                listOf("Desktop name", "business"),
                db.query("SELECT label, owner_id FROM accounts WHERE id='wallet'").single(),
            )
        }

    @Test
    fun deletionVersusEditRequiresReviewAndAnOldChoiceCannotResolveANewerEdit() =
        withSharedBase { db, _, peer, base ->
            db.execute("DELETE FROM portfolios WHERE id='main'")
            BundledSqliteDatabase(peer).use { it.execute("UPDATE portfolios SET label='New name' WHERE id='main'") }
            val first = mergeDeviceSnapshots(db, peer, base, emptyMap()).single()
            assertEquals(listOf("Record" to "Removed"), first.localPreview)
            BundledSqliteDatabase(peer).use { it.execute("UPDATE portfolios SET label='Newer name' WHERE id='main'") }
            val latest = mergeDeviceSnapshots(db, peer, base, mapOf(first.id to true)).single()
            assertNotEquals(first.id, latest.id)
            assertTrue(db.query("SELECT 1 FROM portfolios WHERE id='main'").isEmpty())
            assertEquals(emptyList(), mergeDeviceSnapshots(db, peer, base, mapOf(latest.id to true)))
            assertEquals("Newer name", db.query("SELECT label FROM portfolios WHERE id='main'").single().single())
        }

    @Test
    fun archiveWithConcurrentRenameRemembersWhetherTheSourceWasEnabled() =
        withSharedBase { db, _, peer, base ->
            val wallet = AccountId("wallet")
            db.execute("UPDATE accounts SET label='Phone name' WHERE id='wallet'")
            BundledSqliteDatabase(peer).use { app(it).accounts.archiveAccount(wallet) }

            assertEquals(emptyList(), mergeDeviceSnapshots(db, peer, base, emptyMap()))
            assertEquals("Phone name", db.query("SELECT label FROM accounts WHERE id='wallet'").single().single())
            val application = app(db)
            assertFalse(
                application.accounts
                    .targets(wallet)
                    .single()
                    .enabled,
            )
            assertTrue(db.query("SELECT 1 FROM application_settings WHERE key='archive_root:wallet'").isNotEmpty())
            application.accounts.archiveAccount(wallet, archived = false)
            assertTrue(
                application.accounts
                    .targets(wallet)
                    .single()
                    .enabled,
            )
        }

    @Test
    fun incompatibleCrossAccountParentsNeverLeaveAnInvalidMergedDatabase() =
        withSharedBase { db, _, peer, base ->
            db.execute("UPDATE accounts SET parent_id='second' WHERE id='wallet'")
            BundledSqliteDatabase(peer).use { it.execute("UPDATE accounts SET parent_id='wallet' WHERE id='second'") }

            assertFailsWith<IllegalArgumentException> { mergeDeviceSnapshots(db, peer, base, emptyMap()) }
            assertEquals(
                listOf(listOf("second", null), listOf("wallet", "second")),
                db.query("SELECT id, parent_id FROM accounts ORDER BY id"),
            )
        }

    private fun withSharedBase(test: (BundledSqliteDatabase, String, String, String) -> Unit) {
        val directory = createTempDirectory("valroot-device-edits").toFile()
        try {
            val local = directory.resolve("phone.sqlite").path
            val peer = directory.resolve("desktop.sqlite").path
            val base = directory.resolve("base.sqlite").path
            for (file in listOf(local, peer, base)) {
                BundledSqliteDatabase(file).use { db ->
                    app(db).market.setFavorites(setOf(btc, eth))
                    db.execute("INSERT INTO owners VALUES ('personal','Personal'),('business','Business')")
                    db.execute(
                        "INSERT INTO accounts VALUES ('wallet','personal','Wallet','WALLET',NULL),('second','personal','Second','ACCOUNT',NULL)",
                    )
                    db.execute("INSERT INTO portfolios VALUES ('main','Main','USD')")
                    db.execute("INSERT INTO targets VALUES ('address','wallet','bitcoin','address','public-fixture','LEAF','Watch',1,NULL)")
                }
            }
            BundledSqliteDatabase(local).use { test(it, local, peer, base) }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun app(db: BundledSqliteDatabase) = PortfolioApplication(db) { 1_700_000_000_000L }
}
