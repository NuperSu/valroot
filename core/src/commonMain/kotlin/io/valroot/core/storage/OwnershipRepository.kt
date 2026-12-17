package io.valroot.core.storage

import io.valroot.core.model.AccountId
import io.valroot.core.model.NetworkId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.OwnershipCatalog
import io.valroot.core.ownership.Portfolio
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget

data class OwnershipSnapshot(
    val owners: List<Owner>,
    val accounts: List<Account>,
    val targets: List<TrackingTarget>,
    val portfolios: List<Portfolio>,
)

class OwnershipRepository(
    private val db: SqliteDatabase,
) {
    fun replace(snapshot: OwnershipSnapshot) = db.transaction { replaceInTransaction(snapshot) }

    /** Writes within the caller’s existing transaction. */
    internal fun replaceInTransaction(snapshot: OwnershipSnapshot) {
        OwnershipCatalog(snapshot.owners, snapshot.accounts, snapshot.targets, snapshot.portfolios)
        listOf("portfolio_owners", "portfolio_accounts", "ownership_tags", "targets", "accounts", "portfolios", "owners").forEach {
            db.execute("DELETE FROM $it")
        }

        fun tags(
            type: String,
            id: String,
            tags: Set<String>,
        ) {
            tags.forEach { db.execute("INSERT INTO ownership_tags VALUES (?, ?, ?)", listOf(type, id, it)) }
        }
        snapshot.owners.forEach {
            db.execute("INSERT INTO owners VALUES (?, ?)", listOf(it.id.value, it.label))
            tags("owner", it.id.value, it.tags)
        }
        snapshot.accounts.forEach {
            db.execute(
                "INSERT INTO accounts VALUES (?, ?, ?, ?, ?)",
                listOf(it.id.value, it.ownerId.value, it.label, it.kind.name, it.parentId?.value),
            )
            tags("account", it.id.value, it.tags)
        }
        snapshot.targets.forEach {
            db.execute(
                "INSERT INTO targets VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(
                    it.id.value,
                    it.accountId.value,
                    it.identity.networkId.value,
                    it.identity.kind,
                    it.identity.canonicalKey,
                    it.role.name,
                    it.label,
                    if (it.enabled) "1" else "0",
                    it.walletId?.value,
                ),
            )
            tags("target", it.id.value, it.tags)
        }
        snapshot.portfolios.forEach {
            db.execute("INSERT INTO portfolios VALUES (?, ?, ?)", listOf(it.id.value, it.label, it.valuationCurrency))
            it.ownerIds.forEach { owner -> db.execute("INSERT INTO portfolio_owners VALUES (?, ?)", listOf(it.id.value, owner.value)) }
            it.accountIds.forEach { account ->
                db.execute("INSERT INTO portfolio_accounts VALUES (?, ?)", listOf(it.id.value, account.value))
            }
            tags("portfolio", it.id.value, it.tags)
        }
    }

    fun load(): OwnershipSnapshot = db.readTransaction { loadInTransaction() }

    /** Reads within the caller’s existing transaction. */
    internal fun loadInTransaction(): OwnershipSnapshot {
        val tagsByEntity = mutableMapOf<Pair<String, String>, MutableSet<String>>()
        // Drive indexed lookups from the entities in the snapshot; skip stale or unknown tag rows.
        db.query(TAGS_FOR_SNAPSHOT).forEach { (type, id, tag) ->
            tagsByEntity.getOrPut(type!! to id!!) { linkedSetOf() }.add(tag!!)
        }

        fun tags(
            type: String,
            id: String,
        ): Set<String> = tagsByEntity[type to id].orEmpty()

        val owners =
            db
                .query(
                    "SELECT id, label FROM owners ORDER BY id",
                ).map { Owner(OwnerId(it[0]!!), it[1]!!, tags("owner", it[0]!!)) }
        val accounts =
            db.query("SELECT id, owner_id, label, kind, parent_id FROM accounts ORDER BY id").map {
                Account(
                    AccountId(it[0]!!),
                    OwnerId(it[1]!!),
                    it[2]!!,
                    AccountKind.valueOf(it[3]!!),
                    it[4]?.let(::AccountId),
                    tags("account", it[0]!!),
                )
            }
        val targets =
            db
                .query(
                    "SELECT id, account_id, network, kind, canonical_key, role, label, enabled, wallet_id FROM targets ORDER BY id",
                ).map {
                    TrackingTarget(
                        TrackingTargetId(it[0]!!),
                        AccountId(it[1]!!),
                        TargetIdentity(NetworkId(it[2]!!), it[3]!!, it[4]!!),
                        TargetRole.valueOf(it[5]!!),
                        it[6]!!,
                        tags("target", it[0]!!),
                        it[7] == "1",
                        it[8]?.let(::TrackingTargetId),
                    )
                }
        val portfolios =
            db.query("SELECT id, label, currency FROM portfolios ORDER BY id").map { row ->
                val id = row[0]!!
                Portfolio(
                    PortfolioId(
                        id,
                    ),
                    row[1]!!,
                    row[2]!!,
                    db
                        .query("SELECT owner_id FROM portfolio_owners WHERE portfolio_id=?", listOf(id))
                        .map {
                            OwnerId(it[0]!!)
                        }.toSet(),
                    db
                        .query("SELECT account_id FROM portfolio_accounts WHERE portfolio_id=?", listOf(id))
                        .map {
                            AccountId(it[0]!!)
                        }.toSet(),
                    tags("portfolio", id),
                )
            }
        return OwnershipSnapshot(owners, accounts, targets, portfolios)
    }
}

private val TAGS_FOR_SNAPSHOT =
    """
    SELECT t.entity_type, t.entity_id, t.tag
    FROM (
        SELECT 'owner' AS type, id FROM owners UNION ALL
        SELECT 'account', id FROM accounts UNION ALL
        SELECT 'target', id FROM targets UNION ALL
        SELECT 'portfolio', id FROM portfolios
    ) e CROSS JOIN ownership_tags t ON t.entity_type = e.type AND t.entity_id = e.id
    ORDER BY t.entity_type, t.entity_id, t.tag
    """.trimIndent()
