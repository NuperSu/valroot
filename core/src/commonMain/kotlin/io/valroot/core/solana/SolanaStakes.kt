package io.valroot.core.solana

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Stake authority can delegate; withdraw authority owns the account's financial value. */
data class SolanaStakeAccount(
    val staker: String,
    val withdrawer: String,
)

/** Stake-program instructions, including CPI instructions, applied in execution order. */
object SolanaStakes {
    fun after(
        known: Map<String, SolanaStakeAccount>,
        transaction: SolanaTransaction,
    ): Map<String, SolanaStakeAccount> {
        if (transaction.failed) return known
        val accounts = known.toMutableMap()
        transaction.instructions.filter { it.program == "stake" }.forEach { instruction ->
            val key =
                instruction.text("stakeAccount") ?: instruction.text("account")
                    ?: instruction.text("destination").takeIf { instruction.type == "merge" } ?: return@forEach
            when (instruction.type) {
                "initialize", "initializeChecked" -> {
                    val authorized = instruction.info["authorized"] as? JsonObject
                    val staker = instruction.text("staker") ?: (authorized?.get("staker") as? JsonPrimitive)?.content ?: return@forEach
                    val withdrawer =
                        instruction.text("withdrawer")
                            ?: (authorized?.get("withdrawer") as? JsonPrimitive)?.content ?: return@forEach
                    accounts[key] = SolanaStakeAccount(staker, withdrawer)
                }
                "authorize", "authorizeChecked", "authorizeWithSeed", "authorizeCheckedWithSeed" -> {
                    val current = accounts[key] ?: return@forEach
                    // The RPC parser names the new authority `newAuthorized` for the seeded instructions.
                    val authority = instruction.text("newAuthority") ?: instruction.text("newAuthorized") ?: return@forEach
                    accounts[key] =
                        when (instruction.text("authorityType")) {
                            "staker", "Staker" -> current.copy(staker = authority)
                            "withdrawer", "Withdrawer" -> current.copy(withdrawer = authority)
                            else -> current
                        }
                }
                "split" -> {
                    val destination = instruction.text("newSplitAccount") ?: instruction.text("splitStakeAccount")
                    if (destination != null) accounts[key]?.let { accounts[destination] = it }
                }
                "merge" -> {
                    val source = instruction.text("source") ?: instruction.text("sourceStakeAccount")
                    if (source != null) accounts.remove(source)
                }
            }
        }
        // A fully withdrawn, merged or split source ceases to be a live stake account. Partial withdrawals retain it.
        transaction.accounts.forEachIndexed { index, key ->
            if (transaction.postLamports[index].sign == 0) accounts.remove(key)
        }
        return accounts
    }
}
