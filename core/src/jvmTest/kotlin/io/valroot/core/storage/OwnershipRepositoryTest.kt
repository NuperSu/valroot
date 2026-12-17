package io.valroot.core.storage

import io.valroot.core.model.AccountId
import io.valroot.core.model.NetworkId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.Portfolio
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class OwnershipRepositoryTest {
    @Test
    fun loadBatchesTagsAndDistinguishesEntityTypesAndCase() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val id = "shared"
            val owner = Owner(OwnerId(id), "Owner", setOf("z", "tag", "Tag"))
            val otherOwner = Owner(OwnerId("Shared"), "Second owner", setOf("other owner"))
            val account = Account(AccountId(id), owner.id, "Wallet", AccountKind.WALLET, tags = setOf("account"))
            val target =
                TrackingTarget(
                    TrackingTargetId(id),
                    account.id,
                    TargetIdentity(NetworkId("btc:mainnet"), "address", "x"),
                    TargetRole.LEAF,
                    "Address",
                    setOf("target"),
                )
            val portfolio = Portfolio(PortfolioId(id), "Portfolio", "USD", setOf(owner.id), setOf(account.id), setOf("portfolio"))
            val untaggedAccounts =
                List(64) {
                    Account(AccountId("untagged-${it.toString().padStart(2, '0')}"), owner.id, "Account", AccountKind.ACCOUNT)
                }
            val snapshot =
                OwnershipSnapshot(listOf(otherOwner, owner), listOf(account) + untaggedAccounts, listOf(target), listOf(portfolio))
            OwnershipRepository(db).replace(snapshot)
            db.execute("INSERT INTO ownership_tags VALUES (?, ?, ?)", listOf("target", otherOwner.id.value, "orphan"))
            db.execute("INSERT INTO ownership_tags VALUES (?, ?, ?)", listOf("Owner", id, "unknown type"))

            var statements = 0
            val tagReads = mutableListOf<Int>()
            val measured =
                object : SqliteDatabase by db {
                    override fun query(
                        sql: String,
                        arguments: List<String?>,
                    ): List<List<String?>> =
                        db.query(sql, arguments).also { rows ->
                            statements++
                            if ("ownership_tags" in sql) tagReads += rows.size
                        }
                }
            val loaded = OwnershipRepository(measured).load()
            assertEquals(snapshot, loaded)
            assertEquals(
                listOf("Tag", "tag", "z"),
                loaded.owners
                    .last()
                    .tags
                    .toList(),
            )
            assertEquals(7, statements) // Four entity lists, two portfolio membership reads, and one tag read.
            assertEquals(listOf(7), tagReads) // No tag rows for unknown types or missing entities.
        }
    }

    @Test
    fun snapshotSurvivesReopenAndInvalidReplacement() {
        val file = Files.createTempFile("valroot-ownership", ".sqlite")
        val owner = Owner(OwnerId("owner"), "Owner", setOf("personal"))
        val account = Account(AccountId("account"), owner.id, "Wallet", AccountKind.WALLET, tags = setOf("tag"))
        val child = Account(AccountId("child"), owner.id, "Child", AccountKind.ACCOUNT, account.id)
        val wallet =
            TrackingTarget(
                TrackingTargetId("wallet"),
                account.id,
                TargetIdentity(NetworkId("btc:mainnet"), "wallet", "x"),
                TargetRole.WALLET,
                "Wallet",
            )
        val address =
            TrackingTarget(
                TrackingTargetId("address"),
                child.id,
                TargetIdentity(NetworkId("btc:mainnet"), "address", "y"),
                TargetRole.LEAF,
                "Address",
                setOf("receive"),
                false,
                wallet.id,
            )
        val portfolio = Portfolio(PortfolioId("p"), "P", "USD", setOf(owner.id), setOf(account.id), setOf("tax"))
        val snapshot = OwnershipSnapshot(listOf(owner), listOf(account, child), listOf(address, wallet), listOf(portfolio))
        try {
            BundledSqliteDatabase(file.toString()).use { db ->
                Store(db)
                val repo = OwnershipRepository(db)
                repo.replace(snapshot)
                assertEquals(snapshot, repo.load())
                assertFails { repo.replace(snapshot.copy(owners = emptyList())) }
                assertEquals(snapshot, repo.load())
                repo.replace(snapshot)
            }
            BundledSqliteDatabase(file.toString()).use { db ->
                Store(db)
                assertEquals(snapshot, OwnershipRepository(db).load())
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
