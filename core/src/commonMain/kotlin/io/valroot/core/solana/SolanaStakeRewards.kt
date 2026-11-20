package io.valroot.core.solana

import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId

/** Each account/epoch remains retryable until its reward or settled absence is established. */
enum class SolanaRewardState { RECORDED, SETTLED_NONE, TEMPORARILY_UNAVAILABLE, HISTORY_UNAVAILABLE }

data class SolanaStakeReward(
    val stakeAccount: String,
    val epoch: Long,
    val state: SolanaRewardState,
    val amount: ExactInteger = ExactInteger.ZERO,
    val effectiveSlot: Long? = null,
    val blockTimeMillis: Long? = null,
) {
    init {
        require(epoch >= 0 && amount.sign >= 0 && (effectiveSlot == null || effectiveSlot >= 0)) { "Invalid stake reward" }
    }

    val settled: Boolean get() =
        state == SolanaRewardState.SETTLED_NONE ||
            (state == SolanaRewardState.RECORDED && effectiveSlot != null && blockTimeMillis != null)
}

object SolanaStakeRewards {
    /** Rewards for epoch E are paid during E+1, before transactions in their effective slot. */
    fun ownedEpochs(
        wallet: String,
        transactions: List<SolanaTransaction>,
        schedule: SolanaEpochSchedule,
        throughSlot: Long,
    ): Set<Pair<String, Long>> =
        buildSet {
            var stakes = emptyMap<String, SolanaStakeAccount>()
            val started = mutableMapOf<String, Long>()

            fun record(
                stake: String,
                first: Long,
                last: Long,
            ) {
                if (first > last) return
                val earliest = (schedule.epochAt(first) - 1).coerceAtLeast(0)
                val latest = schedule.epochAt(last) - 1
                for (epoch in earliest..latest) add(stake to epoch)
            }
            for (transaction in transactions) {
                if (transaction.slot > throughSlot) break
                val next = SolanaStakes.after(stakes, transaction)
                for (stake in started.keys.toList()) {
                    if (next[stake]?.withdrawer != wallet) record(stake, started.remove(stake)!!, transaction.slot)
                }
                next.forEach { (address, owner) ->
                    if (owner.withdrawer == wallet && address !in started && transaction.slot < Long.MAX_VALUE) {
                        started[address] = transaction.slot + 1
                    }
                }
                stakes = next
            }
            started.forEach { (stake, first) -> record(stake, first, throughSlot) }
        }

    /** A null RPC result is final only beyond the partitioned reward distribution horizon. */
    fun absent(
        stakeAccount: String,
        epoch: Long,
        currentEpoch: Long,
    ): SolanaStakeReward =
        SolanaStakeReward(
            stakeAccount,
            epoch,
            if (epoch <= currentEpoch - 2) {
                SolanaRewardState.SETTLED_NONE
            } else {
                SolanaRewardState.TEMPORARILY_UNAVAILABLE
            },
        )

    /** Rewards precede all transactions in their effective slot, including authority changes in that slot. */
    fun activity(
        wallet: String,
        account: AccountId,
        reward: SolanaStakeReward,
        ownership: SolanaOwnership,
        source: SourceRecordId,
    ): Activity? {
        if (!reward.settled ||
            reward.state != SolanaRewardState.RECORDED ||
            reward.amount.sign <= 0 ||
            ownership.stakeAccounts[reward.stakeAccount]?.withdrawer != wallet
        ) {
            return null
        }
        val id = SolanaIds.rewardActivity(reward.stakeAccount, reward.epoch, wallet)
        return Activity(
            id,
            reward.blockTimeMillis!!,
            "solana-chain:${reward.effectiveSlot.toString().padStart(20, '0')}:-000000001:reward:${reward.stakeAccount}:${reward.epoch}",
            ActivityKind.REWARD,
            ActivityStatus.CONFIRMED,
            listOf(Movement(EventId("${id.value}:reward"), account, AtomicAmount(SolanaIds.NATIVE, reward.amount), MovementRole.REWARD)),
            setOf(source),
            SolanaDecoder.VERSION,
        )
    }
}
