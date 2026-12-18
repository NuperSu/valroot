package io.valroot.core.application

import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.reconcile.LinkState
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoricalTransferAccountingTest {
    private val exchange = AccountId("exchange")
    private val wallet = AccountId("wallet")
    private val out = ActivityId("sent")
    private val into = ActivityId("received")
    private val sale = ActivityId("actual-sale")

    private fun PortfolioApplication.post(
        id: ActivityId,
        at: Long,
        account: AccountId,
        amount: String,
        worth: String,
    ) {
        val event = EventId(id.value)
        val units = ExactInteger.parse(amount)
        val quote = QuoteValue(AssetId("USD"), Rational.of(worth))
        transactions.saveManualActivity(
            Activity(
                id,
                at,
                id.value,
                if (id == sale) ActivityKind.TRADE else ActivityKind.TRANSFER,
                ActivityStatus.CONFIRMED,
                listOf(Movement(event, account, AtomicAmount(BITCOIN_ASSET, units), MovementRole.TRANSFER)),
                emptySet(),
                null,
                true,
            ),
        )
        accounting.saveTreatments(
            id,
            listOf(if (units.sign > 0) Treatment.Acquire(event, quote) else Treatment.Dispose(event, quote)),
        )
    }

    private fun PortfolioApplication.fixture(
        sentAt: Long,
        receivedAt: Long,
        saleAt: Long,
    ) {
        val owner = OwnerId("owner")
        accounts.saveOwner(Owner(owner, "Owner"))
        accounts.saveAccount(Account(exchange, owner, "Exchange", AccountKind.ACCOUNT))
        accounts.saveAccount(Account(wallet, owner, "Wallet", AccountKind.WALLET))
        post(ActivityId("buy"), 1, exchange, "3", "30")
        post(out, sentAt, exchange, "-2", "50")
        post(into, receivedAt, wallet, "2", "50")
        post(sale, saleAt, wallet, "-1", "15")
        transactions.setDecision(out, into, LinkState.ACCEPTED)
        assertEquals(out, accounting.transferLinks().single().outgoingActivity)
    }

    @Test
    fun aWithdrawnLotInTransitIsNotSoldOrAcquiredAtEitherRecordedValue() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10 }
            app.fixture(sentAt = 2, receivedAt = 4, saleAt = 5)
            val before = app.timeMachine.prepareAccounting(1).invoke {}
            assertEquals(
                Rational.of("30"),
                before.report.lots
                    .single()
                    .basis,
            )
            assertTrue(before.transfersCrossingCutoff.isEmpty())

            val balances = app.snapshot().balances.quantities
            val inTransit = app.timeMachine.prepareAccounting(3).invoke {}
            assertEquals(listOf(out), inTransit.transfersCrossingCutoff)
            assertTrue(inTransit.report.disposals.isEmpty(), "the historical $50 withdrawal is not proceeds")
            val remaining = inTransit.report.lots.single()
            assertEquals(exchange, remaining.account)
            assertEquals(ExactInteger.parse("1"), remaining.quantity)
            assertEquals(Rational.of("10"), remaining.basis)

            val after = app.timeMachine.prepareAccounting(4).invoke {}
            assertTrue(after.transfersCrossingCutoff.isEmpty())
            assertEquals(
                Rational.of("20"),
                after.report.lots
                    .single { it.account == wallet }
                    .basis,
            )
            assertEquals(
                1L,
                after.report.lots
                    .single { it.account == wallet }
                    .acquiredAt,
            )
            assertTrue(after.report.disposals.isEmpty())
            assertEquals(
                Rational.of("5"),
                app.timeMachine
                    .prepareAccounting(5)
                    .invoke {}
                    .report.disposals
                    .single()
                    .gain,
            )
            assertEquals(balances, app.snapshot().balances.quantities)

            // Even unreadable treatment data for the later leg must not turn the known withdrawal into a sale.
            db.execute("UPDATE accounting_treatments SET kind='invalid' WHERE activity_id='received'")
            val gap = app.timeMachine.prepareAccounting(3).invoke {}
            assertEquals(listOf(out), gap.transfersCrossingCutoff)
            assertTrue(gap.report.disposals.isEmpty())
            assertTrue(gap.report.lots.isEmpty(), "unreconciled inventory is unavailable")
        }
    }

    @Test
    fun aReceiptPostedFirstCanBeSoldBeforeTheWithdrawalPosts() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10 }
            app.fixture(sentAt = 4, receivedAt = 2, saleAt = 3)
            val report = app.timeMachine.prepareAccounting(3).invoke {}
            assertEquals(listOf(into), report.transfersCrossingCutoff)
            val realized = report.report.disposals.single()
            assertEquals(sale, realized.activityId)
            assertEquals(Rational.of("10"), realized.basis)
            assertEquals(Rational.of("5"), realized.gain)
            assertEquals(ActivityId("buy"), realized.consumed.single().acquisitionActivityId)
            assertEquals(
                Rational.of("10"),
                report.report.lots
                    .single { it.account == wallet }
                    .basis,
            )
            val after = app.timeMachine.prepareAccounting(4).invoke {}
            assertTrue(after.transfersCrossingCutoff.isEmpty())
            assertEquals(
                realized.gain,
                after.report.disposals
                    .single()
                    .gain,
            )
        }
    }
}
