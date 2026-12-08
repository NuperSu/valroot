package io.valroot.core.application

import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.accounting.Treatment
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransactionDraftTest {
    private val btc = io.valroot.core.bitcoin.BITCOIN_ASSET
    private val usd = AssetId("USD")
    private val a = AccountId("a")
    private val b = AccountId("b")
    private val scales = mapOf(btc to 8, usd to 2, AssetId("eth") to 18)

    private fun draft(
        id: String,
        type: TransactionType,
        amount: String,
        price: String? = null,
        asset: AssetId = btc,
        time: Long = 1000L,
    ) = TransactionDraft(ActivityId(id), type, asset, a, ExactDecimal.parse(amount), time, usd, price?.let(ExactDecimal::parse))

    private fun setup(app: PortfolioApplication) {
        app.snapshot()
        val owner = OwnerId("owner")
        app.accounts.saveOwner(Owner(owner, "Owner"))
        app.accounts.saveAccount(Account(a, owner, "A", AccountKind.ACCOUNT))
        app.accounts.saveAccount(Account(b, owner, "B", AccountKind.ACCOUNT))
    }

    @Test fun sharedNativeAndDesktopWorkflow() {
        io.valroot.testing.verifyManualTransactionWorkflow { BundledSqliteDatabase(":memory:") }
    }

    @Test fun totalsRoundToTheCentWhileAmountsAndFeesMustBeExact() {
        fun refusal(draft: TransactionDraft) =
            assertFailsWith<IllegalArgumentException> { TransactionDrafts.prepare(draft, scales) }.message
        // 0.12345678 × 40000 = 4938.2712, paid as $4,938.27; the cost is what was paid.
        val buy = TransactionDrafts.prepare(draft("buy", TransactionType.BUY, "0.12345678", "40000"), scales)
        assertEquals(listOf("12345678", "-493827"), buy.activity.movements.map { it.amount.atomicUnits.toString() })
        assertEquals(Rational.fromDecimal(ExactDecimal.parse("4938.27")), (buy.treatments[0] as Treatment.Acquire).cost?.amount)
        // 0.005 rounds half up to a cent.
        val sell = TransactionDrafts.prepare(draft("sell", TransactionType.SELL, "0.00000001", "500000"), scales)
        assertEquals(listOf("-1", "1"), sell.activity.movements.map { it.amount.atomicUnits.toString() })
        assertEquals(
            "The total rounds to zero USD; check the price and amount",
            refusal(draft("buy", TransactionType.BUY, "0.00000001", "1")),
        )
        assertEquals("Amount has more than 8 decimal places", refusal(draft("buy", TransactionType.BUY, "0.123456789", "1")))

        val withFee = draft("deposit", TransactionType.DEPOSIT, "0.5").copy(feeAsset = btc)
        assertEquals("Fee has more than 8 decimal places", refusal(withFee.copy(feeQuantity = ExactDecimal.parse("0.000000004"))))
        assertEquals("Fee has more than 8 decimal places", refusal(withFee.copy(feeQuantity = ExactDecimal.parse("0.000000009"))))
        val exact = TransactionDrafts.prepare(withFee.copy(feeQuantity = ExactDecimal.parse("0.00000001")), scales)
        assertEquals(
            "-1",
            exact.activity.movements
                .single { it.role == MovementRole.FEE }
                .amount.atomicUnits
                .toString(),
        )
    }

    @Test fun olderDraftsOpenWithTheFeeThatActuallyPosted() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            for ((raw, charged) in listOf("0.000000009" to "0.00000001", "0.000000004" to null)) {
                val original = draft("legacy-$raw", TransactionType.DEPOSIT, "1")
                val posted = charged?.let { original.copy(feeAsset = btc, feeQuantity = ExactDecimal.parse(it)) } ?: original
                app.transactions.saveTransaction(posted)
                val legacy = posted.copy(feeAsset = btc, feeQuantity = ExactDecimal.parse(raw))
                db.execute(
                    "UPDATE application_settings SET value=? WHERE key=?",
                    listOf(legacy.encode(), "transaction_draft:${legacy.id.value}"),
                )
                assertEquals(posted, app.transactions.draftForEditing(posted.id))
            }
        }
    }

    @Test fun exactLinkedLegsAndFeesNeverBecomeSingleLegTrades() {
        val buy =
            TransactionDrafts.prepare(
                draft("buy", TransactionType.BUY, "1.25", "20000").copy(feeAsset = usd, feeQuantity = ExactDecimal.parse("3.50")),
                scales,
            )
        assertEquals(listOf("125000000", "-2500000", "-350"), buy.activity.movements.map { it.amount.atomicUnits.toString() })
        assertEquals(Rational.of("25000"), (buy.treatments[0] as Treatment.Acquire).cost?.amount)
        assertEquals(Rational.ZERO, (buy.treatments[2] as Treatment.Dispose).proceeds?.amount)
        val sell = TransactionDrafts.prepare(draft("sell", TransactionType.SELL, "0.5", "30000"), scales)
        assertEquals(listOf("-50000000", "1500000"), sell.activity.movements.map { it.amount.atomicUnits.toString() })
        assertTrue(sell.treatments[0] is Treatment.Dispose)
        val third =
            draft(
                "third",
                TransactionType.BUY,
                "1",
                "100",
            ).copy(feeAsset = AssetId("eth"), feeQuantity = ExactDecimal.parse("0.001"))
        assertFailsWith<IllegalArgumentException> { TransactionDrafts.prepare(third, scales) }
        val accepted = TransactionDrafts.prepare(third.copy(feeUnitPrice = ExactDecimal.parse("2000")), scales)
        assertEquals(
            "-1000000000000000",
            accepted.activity.movements
                .last()
                .amount.atomicUnits
                .toString(),
        )
    }

    @Test fun invalidPrecisionPairsAccountsAndSignsCannotSubmit() {
        val value = draft("valid", TransactionType.BUY, "1", "100")
        listOf(
            value.copy(quantity = ExactDecimal.parse("0")),
            value.copy(unitPrice = null),
            value.copy(quote = btc),
            value.copy(quantity = ExactDecimal.parse("0.000000001")),
            value.copy(unitPrice = ExactDecimal.parse("0.001")),
            value.copy(destination = b),
            value.copy(feeQuantity = ExactDecimal.parse("-1"), feeAsset = usd),
            value.copy(atMillis = -1),
        ).forEach { invalid ->
            assertFailsWith<IllegalArgumentException> { TransactionDrafts.prepare(invalid, scales) }
        }
        assertFailsWith<IllegalArgumentException> {
            TransactionDrafts.prepare(draft("same", TransactionType.TRANSFER, "1").copy(destination = a), scales)
        }
    }

    @Test fun internalTransfersCarryBasisAndExternalIncomingKeepsItUnknown() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            app.transactions.saveTransaction(draft("buy", TransactionType.BUY, "2", "100"))
            app.transactions.saveTransaction(draft("transfer", TransactionType.TRANSFER, "0.5", time = 2000).copy(destination = b))
            val report = app.accounting.report().report
            assertEquals(Rational.of("50"), report.lots.single { it.account == b && it.asset == btc }.basis)
            app.transactions.saveTransaction(draft("external", TransactionType.TRANSFER, "0.25", time = 3000).copy(incomingExternal = true))
            assertNull(
                app
                    .accounting
                    .report()
                    .report.lots
                    .single { it.acquisitionActivityId == ActivityId("external") }
                    .basis,
            )
            val other = OwnerId("other")
            app.accounts.saveOwner(Owner(other, "Other"))
            app.accounts.saveAccount(Account(AccountId("c"), other, "C", AccountKind.ACCOUNT))
            assertFailsWith<IllegalArgumentException> {
                app.transactions.saveTransaction(draft("wrong-owner", TransactionType.TRANSFER, "1").copy(destination = AccountId("c")))
            }
        }
    }

    @Test fun buysSellsRewardsWithdrawalsAndSeparateFeesHaveIndependentExactOracle() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            app.transactions.saveTransaction(draft("fund", TransactionType.DEPOSIT, "1000", "1", usd))
            app.transactions.saveTransaction(
                draft("buy", TransactionType.BUY, "2", "100", time = 2000).copy(feeAsset = usd, feeQuantity = ExactDecimal.parse("1")),
            )
            app.transactions.saveTransaction(
                draft(
                    "sell",
                    TransactionType.SELL,
                    "0.5",
                    "150",
                    time = 3000,
                ).copy(feeAsset = btc, feeQuantity = ExactDecimal.parse("0.01")),
            )
            app.transactions.saveTransaction(draft("reward", TransactionType.REWARD, "0.1", "120", time = 4000))
            app.transactions.saveTransaction(draft("withdraw", TransactionType.WITHDRAWAL, "0.05", time = 5000))
            app.transactions.saveTransaction(draft("fee", TransactionType.FEE, "0.01", time = 6000))
            val report = app.accounting.report().report
            assertEquals(Rational.of("25"), report.disposals.single { it.activityId == ActivityId("sell") && !it.fee }.gain)
            assertEquals(Rational.of("-1"), report.disposals.single { it.activityId == ActivityId("sell") && it.fee }.gain)
            assertNull(report.disposals.single { it.activityId == ActivityId("withdraw") }.gain)
            assertEquals(Rational.of("-1"), report.disposals.single { it.activityId == ActivityId("fee") }.gain)
            assertEquals(Rational.of("12"), report.lots.single { it.acquisitionActivityId == ActivityId("reward") }.basis)
            val values = app.snapshot().valuations.associate { it.asset to it.amount.atomicUnits.toString() }
            assertEquals("153000000", values[btc])
            assertEquals("87400", values[usd])
        }
    }

    @Test fun zeroBasisRewardsReplaceOnlyRewardCostAndAreReversible() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            app.transactions.saveTransaction(draft("buy", TransactionType.BUY, "1", "100", time = 2000))
            app.transactions.saveTransaction(draft("reward", TransactionType.REWARD, "0.1", "120", time = 3000))
            app.transactions.saveTransaction(draft("unpriced", TransactionType.REWARD, "0.2", time = 3500))
            app.transactions.saveTransaction(draft("sell", TransactionType.SELL, "1.3", "150", time = 4000))

            fun report() = app.accounting.report().report
            // The unpriced reward has unknown basis, so the gain is unknown until the policy gives it zero.
            assertNull(report().disposals.single { it.activityId == ActivityId("sell") && !it.fee }.gain)

            app.settings.setZeroBasisRewards(true)
            assertTrue(app.settings.general().zeroBasisRewards)
            val zero = report().disposals.single { it.activityId == ActivityId("sell") && !it.fee }
            // Proceeds 195; basis 100 bought + 0 for both rewards.
            assertEquals(Rational.of("95"), zero.gain)

            app.settings.setZeroBasisRewards(false)
            assertNull(report().disposals.single { it.activityId == ActivityId("sell") && !it.fee }.gain)
            assertEquals(TransactionType.REWARD, app.transactions.draft(ActivityId("reward"))?.type)
        }
    }

    @Test fun theCostBasisMethodIsASettingReportsFollow() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            app.transactions.saveTransaction(draft("cheap", TransactionType.BUY, "1", "100", time = 2000))
            app.transactions.saveTransaction(draft("dear", TransactionType.BUY, "1", "300", time = 3000))
            app.transactions.saveTransaction(draft("sell", TransactionType.SELL, "1", "250", time = 4000))

            fun sale() =
                app.accounting
                    .report()
                    .report.disposals
                    .single { it.activityId == ActivityId("sell") && !it.fee }
            assertEquals(CostBasisMethod.FIFO, app.settings.general().costBasisMethod)
            assertEquals(Rational.of("150"), sale().gain)

            app.settings.setCostBasisMethod(CostBasisMethod.AVERAGE)
            assertEquals(CostBasisMethod.AVERAGE, app.settings.general().costBasisMethod)
            assertEquals(
                CostBasisMethod.AVERAGE,
                app.accounting
                    .report()
                    .report.method,
            )
            assertEquals(Rational.of("50"), sale().gain)

            app.settings.setCostBasisMethod(CostBasisMethod.FIFO)
            assertEquals(Rational.of("150"), sale().gain)
        }
    }

    @Test fun failedTreatmentWriteRollsBackAllLegsNotesAndDraft() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            db.execute(
                "CREATE TRIGGER reject_treatment BEFORE INSERT ON accounting_treatments BEGIN SELECT RAISE(ABORT, 'test rollback'); END",
            )
            assertFailsWith<Exception> { app.transactions.saveTransaction(draft("rollback", TransactionType.BUY, "1", "100")) }
            assertTrue(ActivityRepository(db).history(ActivityId("rollback")).isEmpty())
            assertNull(app.transactions.overlay(ActivityId("rollback")))
            assertNull(app.transactions.draft(ActivityId("rollback")))
            assertTrue(app.accounting.treatments(ActivityId("rollback")).isEmpty())
        }
    }

    @Test fun editsReversalsReopenAndEncryptedRestorePreserveIdentityAndEvidence() {
        val file = Files.createTempFile("transaction-reopen", ".sqlite")
        val value = draft("retained", TransactionType.BUY, "1", "100").copy(notes = "Executed quote evidence")
        try {
            BundledSqliteDatabase(file.toString()).use { db ->
                val app = PortfolioApplication(db) { 10000L }
                setup(app)
                app.transactions.saveTransaction(value.copy(notes = "  ", label = "First purchase"))
                assertEquals("  ", app.transactions.draft(value.id)?.notes)
                assertFailsWith<IllegalArgumentException> { app.transactions.saveTransaction(value) }
                app.transactions.saveTransaction(value.copy(quantity = ExactDecimal.parse("2"), notes = "Corrected"), editing = true)
                val history = ActivityRepository(db).history(value.id)
                assertEquals(2, history.size)
                assertEquals(history[0].movements.map { it.id }, history[1].movements.map { it.id })
            }
            BundledSqliteDatabase(file.toString()).use { db ->
                val app = PortfolioApplication(db) { 10000L }
                assertEquals(
                    "2",
                    app.transactions
                        .draft(value.id)
                        ?.quantity
                        .toString(),
                )
                assertEquals("Corrected", app.transactions.overlay(value.id)?.note)
                assertEquals("First purchase", app.transactions.draft(value.id)?.label)
                val backup = app.backup.export("phase3-password".toCharArray())
                BundledSqliteDatabase(":memory:").use { restored ->
                    app.backup.restoreToStaging(restored, backup, "phase3-password".toCharArray())
                    val copy = PortfolioApplication(restored) { 10000L }
                    assertEquals(app.transactions.draft(value.id), copy.transactions.draft(value.id))
                    assertEquals(app.csv.export(), copy.csv.export())
                    copy.transactions.saveTransaction(requireNotNull(copy.transactions.draft(value.id)).copy(label = ""), editing = true)
                    assertNull(copy.transactions.overlay(value.id)?.label)
                    copy.transactions.reverseManual(value.id)
                    assertEquals(ActivityStatus.REVERSED, ActivityRepository(restored).history(value.id).last().status)
                    assertEquals(3, ActivityRepository(restored).history(value.id).size)
                    assertTrue(copy.snapshot().valuations.all { it.amount.atomicUnits.sign == 0 })
                }
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun treatmentsPricedInAnotherCurrencyKeepTheirLotWithUnknownBasis() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            // Reports are in US dollars; a buy paid in euros keeps its lot, but its basis in dollars is unknown.
            app.transactions.saveTransaction(draft("buy", TransactionType.BUY, "2", "100").copy(quote = AssetId("EUR")))
            val view = app.accounting.report()
            assertEquals(listOf(ActivityId("buy")), view.currencyMismatch)
            assertTrue(view.invalidTreatments.isEmpty(), "a currency change must not invalidate the treatment")
            val lot = view.report.lots.single { it.acquisitionActivityId == ActivityId("buy") && it.asset == btc }
            assertEquals("200000000", lot.quantity.toString())
            assertNull(lot.basis)
        }
    }
}
