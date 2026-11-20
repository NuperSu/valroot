package io.valroot.core.evm

import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.TransactionDraft
import io.valroot.core.application.TransactionType
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Release acceptance for automatic duplicate handling of wallet data: a repeated refresh keeps one activity per
 * transaction and watched address, distinct movements of one transaction all count even when their amounts are equal,
 * and the two sides of a transfer between watched addresses link by their shared transaction and keep the lot's cost.
 */
class EvmDuplicateHandlingTest {
    private val day = 86_400_000L
    private val chain = 8453L
    private val me = "0x1111111111111111111111111111111111111111"
    private val friend = "0x4444444444444444444444444444444444444444"
    private val stranger = "0x2222222222222222222222222222222222222222"
    private val usdc = "0x833589fcd6edb6e08f4c7c32d4f71b54bda02913"
    private val mine = AccountId("evm-me")
    private val friends = AccountId("evm-friend")
    private val native = EvmAssets.native(chain)
    private val token = EvmAssets.token(chain, usdc)

    private fun h(n: Int) = "0x" + n.toString(16).padStart(64, '0')

    private fun setUp(db: BundledSqliteDatabase): PortfolioApplication {
        // A fixed clock: both addresses read the same transaction in the same millisecond.
        val app = PortfolioApplication(db) { 400 * day }
        app.snapshot()
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        for ((account, address) in listOf(mine to me, friends to friend)) {
            app.accounts.saveAccountAndTarget(
                Account(account, OwnerId("owner"), account.value, AccountKind.WALLET),
                TrackingTarget(
                    TrackingTargetId(account.value),
                    account,
                    TargetIdentity(EVM_FAMILY, "address", address),
                    TargetRole.LEAF,
                    account.value,
                ),
            )
        }
        app.evm.setConsent(true)
        return app
    }

    private fun usdcIn(
        logIndex: Int,
        amount: String,
    ) = EvmTokenTransfer(
        h(1),
        101,
        logIndex,
        10 * day,
        stranger,
        me,
        usdc,
        EvmTokenStandard.ERC20,
        null,
        ExactInteger.parse(amount),
        6,
        "USDC",
        "USD Coin",
        false,
    )

    private fun quantity(
        app: PortfolioApplication,
        account: AccountId,
        asset: AssetId,
    ) = app.snapshot().balances.quantities[BalanceKey(account, asset)]

    @Test fun twoEqualTransfersInOneTransactionBothCountAndARepeatedRefreshAddsNothing() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)

            // Two log events of one transaction with the same amount: different events, not a duplicate.
            fun groups() =
                EvmDecoder.group(
                    chain,
                    emptyList(),
                    emptyList(),
                    listOf(usdcIn(3, "5000000"), usdcIn(4, "5000000")),
                    mapOf(
                        h(1) to 0,
                    ),
                )
            repeat(3) { app.evm.applyChainHistory(mine, me, chain, groups(), head = null) }

            val activities = app.transactions.entries(ActivityFilter()).filter { h(1) in it.activity.id.value }
            assertEquals(1, activities.size)
            assertEquals(ExactInteger.parse("10000000"), quantity(app, mine, token))
        }
    }

    @Test fun aTransferBetweenTwoWatchedAddressesLinksByItsTransactionAndKeepsTheLotsCost() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            // One ETH from one watched address to the other, with gas paid by the sender.
            val move =
                EvmTransaction(
                    h(2),
                    102,
                    0,
                    20 * day,
                    me,
                    friend,
                    ExactInteger.parse("1000000000000000000"),
                    ExactInteger.parse("1000000000000000"),
                    true,
                )

            fun groups() = EvmDecoder.group(chain, listOf(move), emptyList(), emptyList())

            fun refresh() {
                app.evm.applyChainHistory(mine, me, chain, groups(), head = null)
                app.evm.applyChainHistory(friends, friend, chain, groups(), head = null)
            }
            // The first refresh registers the chain's coin; the purchase is recorded after it and the refresh repeated.
            refresh()
            val usd = AssetId("USD")
            app.transactions.saveTransaction(
                TransactionDraft(
                    ActivityId("cash"),
                    TransactionType.DEPOSIT,
                    usd,
                    mine,
                    ExactDecimal.parse("4000"),
                    10 * day,
                    usd,
                    ExactDecimal.parse("1"),
                ),
            )
            app.transactions.saveTransaction(
                TransactionDraft(
                    ActivityId("buy"),
                    TransactionType.BUY,
                    native,
                    mine,
                    ExactDecimal.parse("2"),
                    11 * day,
                    usd,
                    ExactDecimal.parse("2000"),
                ),
            )
            refresh()

            val sides = app.transactions.entries(ActivityFilter()).filter { h(2) in it.activity.id.value }
            assertEquals(2, sides.size)
            // One raw record and revision for the transaction, observed once per address.
            val record = "eip155:$chain:${h(2)}"
            assertEquals(1, db.query("SELECT checksum FROM raw_revisions WHERE record_id=?", listOf(record)).size)
            assertEquals(
                setOf("alchemy:$me", "alchemy:$friend"),
                db.query("SELECT source_id FROM raw_observations WHERE record_id=?", listOf(record)).map { it.single() }.toSet(),
            )
            assertEquals(ExactInteger.parse("1000000000000000000"), quantity(app, friends, native))
            assertEquals(ExactInteger.parse("999000000000000000"), quantity(app, mine, native))

            val report = app.accounting.report().report
            val received = report.lots.single { it.asset == native && it.account == friends }
            assertEquals(Rational.of("2000"), received.basis)
            assertEquals(11 * day, received.acquiredAt)
            // Only the gas is disposed of; the moved coin keeps its lot.
            assertTrue(
                report.disposals.filter { it.asset == native }.all { it.quantity == ExactInteger.parse("1000000000000000") },
                report.disposals.toString(),
            )
        }
    }
}
