package io.valroot.core.solana

import fr.acinq.bitcoin.Base58
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SolanaStakeTest {
    private fun address(seed: Int) = Base58.encode(ByteArray(32) { (seed + it).toByte() })

    private val wallet = address(1)
    private val other = address(2)
    private val stake = address(3)
    private val split = address(4)
    private val account = AccountId("sol")
    private val source = SourceRecordId("raw")

    private fun amount(value: Long) = ExactInteger.parse(value.toString())

    private fun instruction(
        type: String,
        vararg info: Pair<String, String>,
    ) = SolanaInstruction("stake", type, JsonObject(info.associate { it.first to JsonPrimitive(it.second) }))

    private fun transaction(
        slot: Long,
        pre: List<Long>,
        post: List<Long>,
        vararg instructions: SolanaInstruction,
    ) = SolanaTransaction(
        Base58.encode(ByteArray(64) { (slot + it).toByte() }),
        slot,
        0,
        slot * 1000,
        false,
        amount(0),
        listOf(other, stake, split),
        pre.map(::amount),
        post.map(::amount),
        emptyList(),
        emptyList(),
        instructions.toList(),
    )

    @Test fun lifecycleTracksWithdrawerAndInternalSplitMerge() {
        val initialize =
            transaction(
                1,
                listOf(100, 0, 0),
                listOf(0, 100, 0),
                instruction("initialize", "stakeAccount" to stake, "staker" to other, "withdrawer" to wallet),
            )
        val initial = SolanaOwnership().after(initialize)
        assertEquals(
            "100",
            SolanaDecoder
                .decode(wallet, account, initialize, SolanaOwnership(), source)
                .activity!!
                .movements
                .single()
                .amount.atomicUnits
                .toString(),
        )
        val splitting =
            transaction(
                2,
                listOf(0, 100, 0),
                listOf(0, 60, 40),
                instruction("split", "stakeAccount" to stake, "newSplitAccount" to split),
            )
        assertNull(SolanaDecoder.decode(wallet, account, splitting, initial, source).activity)
        val splitState = initial.after(splitting)
        assertEquals(wallet, splitState.stakeAccounts[split]?.withdrawer)
        val merging =
            transaction(
                3,
                listOf(0, 60, 40),
                listOf(0, 100, 0),
                instruction("merge", "destination" to stake, "source" to split),
            )
        assertNull(SolanaDecoder.decode(wallet, account, merging, splitState, source).activity)
        assertFalse(split in splitState.after(merging).stakeAccounts)
        val authorize =
            transaction(
                4,
                listOf(0, 100, 0),
                listOf(0, 100, 0),
                instruction("authorize", "stakeAccount" to stake, "authorityType" to "withdrawer", "newAuthority" to other),
            )
        assertEquals(
            "-100",
            SolanaDecoder
                .decode(wallet, account, authorize, splitState.after(merging), source)
                .activity!!
                .movements
                .single()
                .amount.atomicUnits
                .toString(),
        )
        assertTrue(initial.after(authorize.copy(failed = true)).stakeAccounts[stake]?.withdrawer == wallet)
    }

    @Test fun seededAuthorizeChangesTheWithdrawer() {
        val initialize =
            transaction(
                1,
                listOf(100, 0, 0),
                listOf(0, 100, 0),
                instruction("initialize", "stakeAccount" to stake, "staker" to wallet, "withdrawer" to wallet),
            )
        val initial = SolanaOwnership().after(initialize)
        listOf("authorizeWithSeed", "authorizeCheckedWithSeed").forEach { type ->
            val away =
                transaction(
                    2,
                    listOf(0, 100, 0),
                    listOf(0, 100, 0),
                    instruction(
                        type,
                        "stakeAccount" to stake,
                        "authorityBase" to wallet,
                        "newAuthorized" to other,
                        "authorityType" to "Withdrawer",
                        "authoritySeed" to "seed",
                        "authorityOwner" to other,
                    ),
                )
            assertEquals(other, initial.after(away).stakeAccounts[stake]?.withdrawer, type)
            assertEquals(
                "-100",
                SolanaDecoder
                    .decode(wallet, account, away, initial, source)
                    .activity!!
                    .movements
                    .single()
                    .amount.atomicUnits
                    .toString(),
                type,
            )
        }
    }

    @Test fun stakerOnlyIsNotFinancialOwnership() {
        val tx =
            transaction(
                1,
                listOf(100, 0, 0),
                listOf(0, 100, 0),
                instruction("initialize", "stakeAccount" to stake, "staker" to wallet, "withdrawer" to other),
            )
        assertNull(SolanaDecoder.decode(wallet, account, tx, SolanaOwnership(), source).activity)
        assertTrue(SolanaStakeRewards.ownedEpochs(wallet, listOf(tx), SolanaEpochSchedule(100, 0, 0), 500).isEmpty())
    }

    @Test fun rewardRequestsStopAfterTheWithdrawerChanges() {
        val initialize =
            transaction(
                1,
                listOf(100, 0, 0),
                listOf(0, 100, 0),
                instruction("initialize", "stakeAccount" to stake, "staker" to wallet, "withdrawer" to wallet),
            )
        val authorize =
            transaction(
                250,
                listOf(0, 100, 0),
                listOf(0, 100, 0),
                instruction("authorize", "stakeAccount" to stake, "authorityType" to "withdrawer", "newAuthority" to other),
            )
        assertEquals(
            setOf(stake to 0L, stake to 1L),
            SolanaStakeRewards.ownedEpochs(wallet, listOf(initialize, authorize), SolanaEpochSchedule(100, 0, 0), 500),
        )
    }

    @Test fun rewardUsesWithdrawerBeforeSameSlotAuthorityChangeAndBalanceCreditIsNotRepeated() {
        val initialize =
            transaction(
                1,
                listOf(100, 0, 0),
                listOf(0, 100, 0),
                instruction("initialize", "stakeAccount" to stake, "staker" to wallet, "withdrawer" to wallet),
            )
        val authorize =
            transaction(
                5,
                listOf(0, 107, 0),
                listOf(0, 107, 0),
                instruction("authorize", "stakeAccount" to stake, "authorityType" to "withdrawer", "newAuthority" to other),
            )
        val reward = SolanaStakeReward(stake, 0, SolanaRewardState.RECORDED, amount(7), 5, 5000)
        val replay = SolanaDecoder.replay(wallet, account, listOf(authorize, initialize), rewards = listOf(reward)) { source }
        val income = replay.activities.single { it.movements.single().role == MovementRole.REWARD }
        assertEquals(SolanaIds.rewardActivity(stake, 0, wallet), income.id)
        assertEquals(
            "7",
            income.movements
                .single()
                .amount.atomicUnits
                .toString(),
        )
        assertEquals(
            "107",
            SolanaBalances
                .at(listOf(initialize, authorize), 5, listOf(reward))
                .accounts[stake]
                ?.lamports
                .toString(),
        )
        assertTrue(SolanaStakeRewards.absent(stake, 8, 10).settled)
        assertFalse(SolanaStakeRewards.absent(stake, 9, 10).settled)
        assertFalse(reward.copy(blockTimeMillis = null).settled)
    }

    @Test fun invalidRewardRowsDoNotSuppressValidAccountsOrBecomeFinalAbsences() {
        val addresses = (31..37).map(::address)
        val rows =
            Helius.parseRewards(
                """{"result":[null,false,[],{"epoch":8,"amount":11,"effectiveSlot":601},
                    {"epoch":7,"amount":18446744073709551616,"effectiveSlot":601},
                    {"epoch":7,"amount":2,"effectiveSlot":-1},
                    {"epoch":7,"amount":15,"effectiveSlot":601}]}""",
                addresses,
                epoch = 7,
                currentEpoch = 10,
            )
        assertEquals(addresses, rows.map { it.stakeAccount })
        assertEquals(SolanaRewardState.SETTLED_NONE, rows.first().state)
        assertTrue(rows.subList(1, 6).all { it.state == SolanaRewardState.TEMPORARILY_UNAVAILABLE && !it.settled })
        assertEquals(SolanaRewardState.RECORDED, rows.last().state)
        assertEquals(amount(15), rows.last().amount)
        assertEquals(601L, rows.last().effectiveSlot)
    }

    @Test fun rewardsBeforeASlotThatWaitsForItsOrderAreKept() {
        val initialize =
            transaction(
                1,
                listOf(100, 0, 0),
                listOf(0, 100, 0),
                instruction("initialize", "stakeAccount" to stake, "staker" to wallet, "withdrawer" to wallet),
            )
        // Two transactions in slot 10 at the same position: their order is unknown, so replay waits there.
        val first = transaction(10, listOf(0, 100, 0), listOf(0, 100, 0))
        val second = first.copy(signature = Base58.encode(ByteArray(64) { 7 }))
        val reward = SolanaStakeReward(stake, 0, SolanaRewardState.RECORDED, amount(7), 5, 5000)
        val replay = SolanaDecoder.replay(wallet, account, listOf(initialize, first, second), rewards = listOf(reward)) { source }
        assertEquals(10L, replay.deferredFromSlot)
        assertTrue(replay.activities.any { it.id == SolanaIds.rewardActivity(stake, 0, wallet) })
    }
}
