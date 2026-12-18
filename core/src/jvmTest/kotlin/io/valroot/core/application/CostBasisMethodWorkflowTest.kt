package io.valroot.core.application

import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CostBasisMethodWorkflowTest {
    private val usd = AssetId("USD")
    private val btc = BITCOIN_ASSET
    private val eth = ExchangeAssets.asset("ethereum")
    private val sol = ExchangeAssets.asset("solana")
    private val exchange = AccountId("exchange")
    private val wallet = AccountId("wallet")
    private val now = 1_800_000_000_000L
    private val start = now - 86_400_000L

    private fun draft(
        id: String,
        step: Long,
        type: TransactionType,
        account: AccountId,
        asset: AssetId,
        quantity: String,
        price: String? = null,
    ) = TransactionDraft(
        ActivityId(id),
        type,
        asset,
        account,
        ExactDecimal.parse(quantity),
        start + step,
        usd,
        price?.let(ExactDecimal::parse),
    )

    private fun PortfolioApplication.recordFixture() {
        assets.ensureDefaults()
        val owner = OwnerId("owner")
        accounts.saveOwner(Owner(owner, "Owner"))
        accounts.saveAccount(Account(exchange, owner, "Exchange", AccountKind.ACCOUNT))
        accounts.saveAccount(Account(wallet, owner, "Wallet", AccountKind.WALLET))
        assets.register(ExchangeAssets.definition("ethereum"), AssetMetadata("ETH", "Ether", ExchangeAssets.DECIMALS, 0))
        assets.register(ExchangeAssets.definition("solana"), AssetMetadata("SOL", "Solana", ExchangeAssets.DECIMALS, 0))
        val deposit = TransactionType.DEPOSIT
        val buy = TransactionType.BUY
        listOf(
            draft("fund-exchange", 1, deposit, exchange, usd, "1000", "1"),
            draft("fund-wallet", 2, deposit, wallet, usd, "1000", "1"),
            draft("source-first", 3, buy, exchange, btc, "3", "10"),
            draft("source-expensive", 4, buy, exchange, btc, "2", "30"),
            draft("source-newest", 5, buy, exchange, btc, "4", "20"),
            draft("wallet-btc", 6, buy, wallet, btc, "1", "15"),
            draft("network-fee-inventory", 7, buy, exchange, sol, "2", "4"),
            draft("trade-fee-inventory", 8, buy, wallet, sol, "2", "6"),
            draft("own-transfer", 9, TransactionType.TRANSFER, exchange, btc, "3").copy(
                destination = wallet,
                feeAsset = sol,
                feeQuantity = ExactDecimal.parse("1"),
                feeUnitPrice = ExactDecimal.parse("7"),
            ),
        ).forEach { transactions.saveTransaction(it) }

        val swapAt = start + 10
        prices.recordManual(PriceObservation("btc-swap", Price(btc, usd, ExactDecimal.parse("40")), null, swapAt, swapAt, true))
        transactions.saveManualActivity(
            Activity(
                ActivityId("swap"),
                swapAt,
                "swap",
                ActivityKind.TRADE,
                ActivityStatus.CONFIRMED,
                listOf(
                    Movement(EventId("swap-btc"), wallet, amount(btc, "-1", 8), MovementRole.TRADE_LEG),
                    Movement(EventId("swap-eth"), wallet, amount(eth, "3", ExchangeAssets.DECIMALS), MovementRole.TRADE_LEG),
                    Movement(EventId("swap-sol"), wallet, amount(sol, "-1", ExchangeAssets.DECIMALS), MovementRole.FEE),
                ),
                emptySet(),
                null,
                true,
            ),
        )
    }

    private fun amount(
        asset: AssetId,
        whole: String,
        decimals: Int,
    ) = AtomicAmount.fromDecimal(asset, ExactDecimal.parse(whole), decimals)

    @Test
    fun switchingMethodsReplaysAnOwnedTransferAndSwapWithThirdAssetFees() {
        val file = Files.createTempFile("valroot-accounting-methods", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { db ->
                val app = PortfolioApplication(db) { now }
                app.recordFixture()
                val holdings = app.snapshot().balances.quantities
                val history = ActivityRepository(db).history(ActivityId("source-expensive"))
                assertEquals(amount(btc, "6", 8).atomicUnits, holdings[BalanceKey(exchange, btc)])
                assertEquals(amount(btc, "3", 8).atomicUnits, holdings[BalanceKey(wallet, btc)])
                assertEquals(amount(eth, "3", ExchangeAssets.DECIMALS).atomicUnits, holdings[BalanceKey(wallet, eth)])
                assertEquals(amount(sol, "1", ExchangeAssets.DECIMALS).atomicUnits, holdings[BalanceKey(exchange, sol)])
                assertEquals(amount(sol, "1", ExchangeAssets.DECIMALS).atomicUnits, holdings[BalanceKey(wallet, sol)])

                // The sender bought 9 BTC for $170. Recipient already owned one ($15), more recent
                // than every transferred lot. At the swap the recipient gives up one BTC worth $40.
                val expected =
                    mapOf(
                        CostBasisMethod.FIFO to Rational.of("10"), // Oldest transferred coin.
                        CostBasisMethod.LIFO to Rational.of("15"), // Newest after moving lots: recipient's own.
                        CostBasisMethod.AVERAGE to (Rational.of("215") / Rational.of("12")), // (3×170/9 + 15) / 4.
                        CostBasisMethod.HIFO to Rational.of("30"), // Highest transferred coin.
                    )
                for ((method, basis) in expected) {
                    app.settings.setCostBasisMethod(method)
                    assertEquals(method, app.settings.general().costBasisMethod)
                    val report = app.accounting.report().report
                    assertEquals(method, report.method)
                    val sold = report.disposals.single { it.activityId.value == "swap" && !it.fee }
                    assertEquals(Rational.of("40"), sold.proceeds)
                    assertEquals(basis, sold.basis, method.name)
                    assertEquals(Rational.of("40") - basis, sold.gain, method.name)
                    val btcLots = report.lots.filter { it.asset == btc }
                    assertEquals(Rational.of("185") - basis, Rational.sum(btcLots.map { requireNotNull(it.basis) }))
                    assertEquals(Rational.of("40"), report.lots.single { it.asset == eth }.basis)
                    val fees = report.disposals.filter { it.fee }.associateBy { it.activityId.value }
                    assertEquals(setOf("own-transfer", "swap"), fees.keys)
                    assertTrue(fees.values.all { it.asset == sol && it.proceeds == Rational.ZERO })
                    assertEquals(Rational.of("-4"), fees.getValue("own-transfer").gain)
                    assertEquals(Rational.of("-6"), fees.getValue("swap").gain)
                    assertEquals(holdings, app.snapshot().balances.quantities)
                    assertEquals(history, ActivityRepository(db).history(ActivityId("source-expensive")))
                }
            }
            BundledSqliteDatabase(file.toString()).use { db ->
                val app = PortfolioApplication(db) { now }
                assertEquals(CostBasisMethod.HIFO, app.settings.general().costBasisMethod)
                val corrected = draft("source-expensive", 4, TransactionType.BUY, exchange, btc, "2", "35")
                app.transactions.saveTransaction(corrected, editing = true)
                val report = app.accounting.report().report
                assertEquals(Rational.of("5"), report.disposals.single { it.activityId.value == "swap" && !it.fee }.gain)
                assertEquals(2, ActivityRepository(db).history(corrected.id).size)
                assertEquals(amount(btc, "3", 8).atomicUnits, app.snapshot().balances.quantities[BalanceKey(wallet, btc)])
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
