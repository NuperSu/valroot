package io.valroot.core.solana

import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger

/** An account as stored history last left it: lamports, and for a token account its mint and raw amount. */
data class SolanaReplayedAccount(
    val lamports: ExactInteger,
    val mint: String?,
    val amount: ExactInteger?,
)

/** Stored history replayed up to one slot: each account as the latest transaction left it, and token/stake authorities. */
data class SolanaReplayedState(
    val accounts: Map<String, SolanaReplayedAccount>,
    val ownership: SolanaOwnership,
)

data class SolanaBalanceDifference(
    val asset: AssetId,
    val detail: String,
)

/**
 * Balance checks against the chain. Each snapshot batch is compared only with stored history replayed to that batch's
 * own slot, account by account, so batches read at different slots are never summed into one balance.
 */
object SolanaBalances {
    /** Every account in [transactions] (chain order) as the last one at or before [slot] left it. */
    fun at(
        transactions: List<SolanaTransaction>,
        slot: Long,
        rewards: List<SolanaStakeReward> = emptyList(),
    ): SolanaReplayedState {
        val accounts = mutableMapOf<String, SolanaReplayedAccount>()
        var ownership = SolanaOwnership()
        val pending =
            rewards
                .distinctBy { it.stakeAccount to it.epoch }
                .filter {
                    it.settled &&
                        it.state == SolanaRewardState.RECORDED &&
                        it.effectiveSlot!! <= slot
                }.sortedBy { it.effectiveSlot }
                .iterator()
        var reward = if (pending.hasNext()) pending.next() else null

        fun applyRewards(through: Long) {
            while (reward != null && reward!!.effectiveSlot!! <= through) {
                val current = reward!!
                accounts[current.stakeAccount]?.let { accounts[current.stakeAccount] = it.copy(lamports = it.lamports + current.amount) }
                reward = if (pending.hasNext()) pending.next() else null
            }
        }
        transactions.sortedWith(SolanaDecoder.CHAIN_ORDER).takeWhile { it.slot <= slot }.forEach { transaction ->
            applyRewards(transaction.slot)
            val post = transaction.postTokens.associateBy { transaction.accounts[it.accountIndex] }
            transaction.accounts.forEachIndexed { index, key ->
                val token = post[key]
                val previous = accounts[key]
                accounts[key] =
                    SolanaReplayedAccount(
                        transaction.postLamports[index],
                        token?.mint ?: previous?.mint.takeIf { !transaction.tokenBalancesKnown },
                        token?.amount ?: previous?.amount.takeIf { !transaction.tokenBalancesKnown },
                    )
            }
            ownership = ownership.after(transaction)
        }
        applyRewards(slot)
        return SolanaReplayedState(accounts, ownership)
    }

    /** Token and stake accounts [wallet] owns in [state] that still hold lamports: the ones a balance check reads. */
    fun openAccounts(
        wallet: String,
        state: SolanaReplayedState,
    ): List<String> =
        (
            state.ownership.tokenAccounts
                .filterValues { it.owner == wallet }
                .keys +
                state.ownership.stakeAccounts
                    .filterValues { it.withdrawer == wallet }
                    .keys
        ).filter { (state.accounts[it]?.lamports?.sign ?: 0) > 0 }
            .sorted()

    /**
     * Short descriptions of accounts in [batch] whose chain state differs from [state] (history replayed to the batch's
     * slot); empty when they all agree. Wrapped SOL accounts count by lamports only.
     */
    fun differences(
        wallet: String,
        batch: SolanaAccountBatch,
        state: SolanaReplayedState,
        ignoredMints: Set<String> = emptySet(),
    ): List<SolanaBalanceDifference> =
        batch.accounts.flatMap { (key, chain) ->
            val replayed = state.accounts[key]
            val ownedInHistory =
                key == wallet ||
                    state.ownership.tokenAccounts[key]?.owner == wallet ||
                    state.ownership.stakeAccounts[key]?.withdrawer == wallet
            val ownedOnChain = chain != null && (key == wallet || chain.owner == wallet || chain.stake?.withdrawer == wallet)
            val label = "${key.take(4)}…${key.takeLast(4)}"
            val before = replayed.takeIf { ownedInHistory }
            val after = chain.takeIf { ownedOnChain }
            buildList {
                if ((after?.lamports ?: ExactInteger.ZERO) != (before?.lamports ?: ExactInteger.ZERO)) {
                    add(SolanaBalanceDifference(SolanaIds.NATIVE, "SOL in $label differs"))
                }
                val mints = listOfNotNull(before?.mint, after?.mint).distinct() - SolanaIds.WRAPPED_SOL_MINTS - ignoredMints
                for (mint in mints) {
                    val expected = before?.takeIf { it.mint == mint }?.amount ?: ExactInteger.ZERO
                    val actual = after?.takeIf { it.mint == mint }?.amount ?: ExactInteger.ZERO
                    if (actual != expected) add(SolanaBalanceDifference(SolanaIds.token(mint), "Token amount in $label differs"))
                }
            }
        }

    /**
     * Assets whose total in [activities] (those at or before the state's slot) differs from what the accounts [wallet]
     * owns in [state] hold: history that starts with balances it does not explain, such as a token account someone
     * else created in a transaction the history does not include. NFTs ([ignoredMints]) are not compared.
     */
    fun unexplained(
        wallet: String,
        state: SolanaReplayedState,
        activities: List<io.valroot.core.ledger.Activity>,
        ignoredMints: Set<String>,
    ): List<SolanaBalanceDifference> {
        val held = mutableMapOf<io.valroot.core.model.AssetId, ExactInteger>()

        fun add(
            to: MutableMap<io.valroot.core.model.AssetId, ExactInteger>,
            asset: io.valroot.core.model.AssetId,
            amount: ExactInteger,
        ) {
            to[asset] = (to[asset] ?: ExactInteger.ZERO) + amount
        }
        state.accounts.forEach { (key, account) ->
            if (key != wallet &&
                state.ownership.tokenAccounts[key]?.owner != wallet &&
                state.ownership.stakeAccounts[key]?.withdrawer != wallet
            ) {
                return@forEach
            }
            add(held, SolanaIds.NATIVE, account.lamports)
            val mint = account.mint
            if (mint != null && mint !in SolanaIds.WRAPPED_SOL_MINTS && mint !in ignoredMints) {
                add(held, SolanaIds.token(mint), account.amount ?: ExactInteger.ZERO)
            }
        }
        val ledger = mutableMapOf<io.valroot.core.model.AssetId, ExactInteger>()
        activities.flatMap { it.movements }.forEach { add(ledger, it.amount.assetId, it.amount.atomicUnits) }
        return (held.keys + ledger.keys)
            .filter { (held[it] ?: ExactInteger.ZERO) != (ledger[it] ?: ExactInteger.ZERO) }
            .map { asset ->
                val name = SolanaIds.mintOf(asset)?.let { "${it.take(4)}…${it.takeLast(4)}" } ?: "SOL"
                SolanaBalanceDifference(asset, "History does not explain all $name held")
            }
    }
}
