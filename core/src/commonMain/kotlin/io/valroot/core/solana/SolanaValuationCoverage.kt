package io.valroot.core.solana

import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.storage.SqliteDatabase

/** A gap affects a single mint or SOL, all tokens, or the wallet's entire Solana history. */
data class SolanaCoverageGap(
    val asset: AssetId?,
    val fromMillis: Long?,
    val tokensOnly: Boolean = false,
) {
    fun excludes(
        asset: AssetId,
        at: Long,
    ): Boolean =
        (fromMillis == null || fromMillis <= at) &&
            when {
                this.asset != null -> this.asset == asset
                asset == SolanaIds.NATIVE -> !tokensOnly
                else -> SolanaIds.mintOf(asset) != null
            }
}

internal class SolanaValuationCoverage(
    private val db: SqliteDatabase,
) {
    init {
        db.execute(
            "CREATE TABLE IF NOT EXISTS solana_valuation_gaps (account TEXT NOT NULL, asset TEXT NOT NULL, " +
                "tokens_only INTEGER NOT NULL, from_millis INTEGER, balance_check INTEGER NOT NULL, " +
                "PRIMARY KEY(account, asset, tokens_only, balance_check))",
        )
    }

    fun replaceInTransaction(
        account: AccountId,
        gaps: List<SolanaCoverageGap>,
        balanceCheck: Boolean = false,
    ) {
        val origin = if (balanceCheck) "1" else "0"
        db.execute("DELETE FROM solana_valuation_gaps WHERE account=? AND balance_check=?", listOf(account.value, origin))
        gaps.groupBy { it.asset to it.tokensOnly }.forEach { (group, entries) ->
            val first = if (entries.any { it.fromMillis == null }) null else entries.minOf { it.fromMillis!! }
            db.execute(
                "INSERT INTO solana_valuation_gaps VALUES (?, ?, ?, ?, ?)",
                listOf(account.value, group.first?.value.orEmpty(), if (group.second) "1" else "0", first?.toString(), origin),
            )
        }
    }

    fun read(): Map<AccountId, List<SolanaCoverageGap>> =
        db
            .query("SELECT account,asset,tokens_only,from_millis FROM solana_valuation_gaps")
            .groupBy({ AccountId(requireNotNull(it[0])) }, {
                SolanaCoverageGap(it[1]?.takeIf(String::isNotEmpty)?.let(::AssetId), it[3]?.toLong(), it[2] == "1")
            })
}
