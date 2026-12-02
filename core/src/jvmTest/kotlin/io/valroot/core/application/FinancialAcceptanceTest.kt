package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetLinkRepository
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * End-to-end figures worked out by hand from the accounting rules, not taken from the app's output. Each expected value
 * is derived in the comments: FIFO per account and asset; a trade's legs take the value of its currency leg; a fee is
 * disposed of for nothing, so its cost basis is a realized loss; a linked withdrawal moves lots with their cost; a
 * reward is acquired at its market value when received. Amounts and gains are exact rationals, never rounded.
 */
class FinancialAcceptanceTest {
    private val usd = AssetId("USD")
    private val btc = ExchangeAssets.asset("bitcoin")
    private val exchange = AccountId("exchange")
    private val wallet = AccountId("wallet")
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val txid = "cd".repeat(32)

    private fun units(text: String) = ExactInteger.parse(text)

    private fun dollars(text: String) = Rational.fromDecimal(ExactDecimal.parse(text))

    /** [whole] BTC as exchange units (30 decimals). */
    private fun exchangeBtc(whole: String) =
        ExactDecimal.parse(whole).let {
            it.coefficient.timesPowerOfTen(
                ExchangeAssets.DECIMALS - it.scale,
            )
        }

    /** [whole] dollars as cents. */
    private fun cents(whole: String) = ExactDecimal.parse(whole).let { it.coefficient.timesPowerOfTen(2 - it.scale) }

    private fun move(
        id: String,
        account: AccountId,
        asset: AssetId,
        amount: ExactInteger,
        role: MovementRole,
    ) = Movement(EventId(id), account, AtomicAmount(asset, amount), role)

    private fun PortfolioApplication.record(
        id: String,
        at: Long,
        kind: ActivityKind,
        vararg movements: Movement,
    ) = transactions.saveManualActivity(
        Activity(ActivityId(id), at, id, kind, ActivityStatus.CONFIRMED, movements.toList(), emptySet(), null, true),
    )

    private fun PortfolioApplication.price(
        asset: AssetId,
        at: Long,
        value: String,
    ) = prices.recordManual(PriceObservation("${asset.value}@$at", Price(asset, usd, ExactDecimal.parse(value)), null, at, at, true))

    private fun scenario(block: (PortfolioApplication, BundledSqliteDatabase) -> Unit) =
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.assets.ensureDefaults()
            app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
            app.accounts.saveAccount(Account(exchange, OwnerId("owner"), "Exchange", AccountKind.ACCOUNT))
            app.accounts.saveAccount(Account(wallet, OwnerId("owner"), "Wallet", AccountKind.ACCOUNT))
            app.assets.register(ExchangeAssets.definition("bitcoin"), AssetMetadata("BTC", "Bitcoin", ExchangeAssets.DECIMALS, 0))
            AssetLinkRepository(db).link(btc, "bitcoin")
            block(app, db)
        }

    /**
     * Deposit $50,000; buy 1 BTC for $20,000 (+$10 fee) and 0.5 BTC for $15,000 (+$7.50 fee); sell 1.2 BTC for $36,000
     * (+$18 fee); withdraw 0.1 BTC to an own Bitcoin wallet, paying a 0.0005 BTC network fee. BTC is worth $32,000 at
     * the withdrawal and $40,000 now.
     */
    @Test fun tradesFeesAndAWithdrawalAddUpToTheHandWorkedFigures() =
        scenario { app, db ->
            val t = now - 10 * day
            app.record("deposit", t, ActivityKind.DEPOSIT, move("d", exchange, usd, cents("50000"), MovementRole.TRANSFER))
            app.record(
                "buy-1",
                t + day,
                ActivityKind.TRADE,
                move("b1-usd", exchange, usd, -cents("20000"), MovementRole.TRADE_LEG),
                move("b1-btc", exchange, btc, exchangeBtc("1"), MovementRole.TRADE_LEG),
                move("b1-fee", exchange, usd, -cents("10"), MovementRole.FEE),
            )
            app.record(
                "buy-2",
                t + 2 * day,
                ActivityKind.TRADE,
                move("b2-usd", exchange, usd, -cents("15000"), MovementRole.TRADE_LEG),
                move("b2-btc", exchange, btc, exchangeBtc("0.5"), MovementRole.TRADE_LEG),
                move("b2-fee", exchange, usd, -cents("7.50"), MovementRole.FEE),
            )
            app.record(
                "sell",
                t + 3 * day,
                ActivityKind.TRADE,
                move("s-btc", exchange, btc, -exchangeBtc("1.2"), MovementRole.TRADE_LEG),
                move("s-usd", exchange, usd, cents("36000"), MovementRole.TRADE_LEG),
                move("s-fee", exchange, usd, -cents("18"), MovementRole.FEE),
            )
            app.record(
                "withdraw",
                t + 4 * day,
                ActivityKind.PAYMENT,
                move("w-btc", exchange, btc, -exchangeBtc("0.1"), MovementRole.TRANSFER),
                move("w-fee", exchange, btc, -exchangeBtc("0.0005"), MovementRole.FEE),
            )
            db.execute("INSERT INTO exchange_transfers VALUES (?, ?, ?, ?)", listOf("withdraw", exchange.value, "BTC", txid))
            app.record(
                "bitcoin:$txid",
                t + 4 * day + 600_000,
                ActivityKind.DEPOSIT,
                move("arrive", wallet, BITCOIN_ASSET, units("10000000"), MovementRole.TRANSFER),
            )
            app.price(btc, t + 4 * day, "32000")
            app.price(BITCOIN_ASSET, t + 4 * day, "32000")
            app.price(btc, now, "40000")
            app.price(BITCOIN_ASSET, now, "40000")

            val report = app.accounting.report().report
            val gains = report.disposals.associate { (it.activityId.value + ":" + it.asset.value + if (it.fee) ":fee" else "") to it.gain }
            // USD lots are bought at par, so spending dollars on a trade realizes nothing; every fee is lost at its cost.
            assertEquals(Rational.ZERO, gains["buy-1:USD"])
            assertEquals(dollars("-10"), gains["buy-1:USD:fee"])
            assertEquals(Rational.ZERO, gains["buy-2:USD"])
            assertEquals(Rational.of("-15") / Rational.of("2"), gains["buy-2:USD:fee"])
            // 1.2 BTC sold for $36,000: the first lot (1 BTC, $20,000) and 0.2 of the second (0.2/0.5 × $15,000 = $6,000).
            assertEquals(dollars("10000"), gains["sell:${btc.value}"])
            assertEquals(dollars("-18"), gains["sell:USD:fee"])
            // The withdrawal moves 0.1 BTC of the second lot ($3,000); the 0.0005 BTC fee costs 0.0005 × $30,000 = $15.
            assertEquals(dollars("-15"), gains["withdraw:${btc.value}:fee"])
            assertEquals(7, report.disposals.size)
            val realized = report.disposals.fold(Rational.ZERO) { sum, it -> sum + it.gain!! }
            assertEquals(Rational.of("19899") / Rational.of("2"), realized) // $9,949.50

            // Open lots: the deposit's $14,964.50 left, the sale's $36,000, 0.1995 BTC ($5,985) and the wallet's 0.1 BTC ($3,000).
            val lots = report.lots.map { Triple(it.account, it.asset, it.quantity) to it.basis }.toMap()
            assertEquals(dollars("14964.50"), lots[Triple(exchange, usd, cents("14964.50"))])
            assertEquals(dollars("36000"), lots[Triple(exchange, usd, cents("36000"))])
            assertEquals(dollars("5985"), lots[Triple(exchange, btc, exchangeBtc("0.1995"))])
            assertEquals(dollars("3000"), lots[Triple(wallet, BITCOIN_ASSET, units("10000000"))])
            assertEquals(4, report.lots.size)
            // At $40,000: 0.1995 BTC is $7,980 ($1,995 above cost) and 0.1 BTC $4,000 ($1,000 above); dollars gain nothing.
            val unrealized = report.valuations.fold(Rational.ZERO) { sum, it -> sum + it.unrealizedGain!! }
            assertEquals(dollars("2995"), unrealized)

            // Holdings and value now: $50,964.50 + $7,980 + $4,000 = $62,944.50.
            val snapshot = app.snapshot()
            assertEquals(cents("50964.50"), snapshot.balances.quantities[BalanceKey(exchange, usd)])
            assertEquals(exchangeBtc("0.1995"), snapshot.balances.quantities[BalanceKey(exchange, btc)])
            assertEquals(units("10000000"), snapshot.balances.quantities[BalanceKey(wallet, BITCOIN_ASSET)])
            val total = snapshot.valuations.mapNotNull { it.value }.reduce(ExactDecimal::plus)
            assertEquals(0, ExactDecimal.parse("62944.50").compareTo(total))
            // What was put in ($50,000) and what it is worth now differ by exactly the realized plus unrealized gains.
            assertEquals(Rational.fromDecimal(total) - dollars("50000"), realized + unrealized)

            // Fees in the period, each in its own coin and valued when paid: $35.50, and 0.0005 BTC at $32,000 = $16.
            val insights = app.analytics.insights(null, t, now)
            assertEquals(3, insights.trades)
            val fees = insights.fees.associateBy { it.asset }
            assertEquals(cents("35.50"), fees.getValue(usd).atomicUnits)
            assertEquals(0, ExactDecimal.parse("35.50").compareTo(fees.getValue(usd).value!!))
            assertEquals(exchangeBtc("0.0005"), fees.getValue(btc).atomicUnits)
            assertEquals(0, ExactDecimal.parse("16").compareTo(fees.getValue(btc).value!!))
        }

    /** Basis splits as an exact fraction: three coins for $100 are $100/3 each, and nothing is rounded away. */
    @Test fun proportionalBasisStaysAnExactFraction() =
        scenario { app, _ ->
            val t = now - 5 * day
            app.record("deposit", t, ActivityKind.DEPOSIT, move("d", exchange, usd, cents("100"), MovementRole.TRANSFER))
            app.record(
                "buy",
                t + day,
                ActivityKind.TRADE,
                move("b-usd", exchange, usd, -cents("100"), MovementRole.TRADE_LEG),
                move("b-btc", exchange, btc, exchangeBtc("3"), MovementRole.TRADE_LEG),
            )
            app.record(
                "sell",
                t + 2 * day,
                ActivityKind.TRADE,
                move("s-btc", exchange, btc, -exchangeBtc("1"), MovementRole.TRADE_LEG),
                move("s-usd", exchange, usd, cents("50"), MovementRole.TRADE_LEG),
            )
            val report = app.accounting.report().report
            // Sold 1 of 3 coins that cost $100: basis $100/3, gain $50 − $100/3 = $50/3.
            val sale = report.disposals.single { it.asset == btc }
            assertEquals(Rational.of("100") / Rational.of("3"), sale.basis)
            assertEquals(Rational.of("50") / Rational.of("3"), sale.gain)
            // The 2 coins left carry the other $200/3, so the whole $100 is accounted for.
            assertEquals(Rational.of("200") / Rational.of("3"), report.lots.single { it.asset == btc }.basis)
        }

    /** A reward is acquired at its market value when received, so its later sale gains only the rise since then. */
    @Test fun aRewardCostsItsValueWhenReceived() =
        scenario { app, _ ->
            val t = now - 5 * day
            app.price(btc, t, "30000")
            app.record("reward", t, ActivityKind.REWARD, move("r", exchange, btc, exchangeBtc("0.01"), MovementRole.REWARD))
            app.record(
                "sell",
                t + day,
                ActivityKind.TRADE,
                move("s-btc", exchange, btc, -exchangeBtc("0.01"), MovementRole.TRADE_LEG),
                move("s-usd", exchange, usd, cents("350"), MovementRole.TRADE_LEG),
            )
            val report = app.accounting.report().report
            // 0.01 BTC at $30,000 costs $300; sold for $350, it gains $50.
            val sale = report.disposals.single { it.asset == btc }
            assertEquals(dollars("300"), sale.basis)
            assertEquals(dollars("50"), sale.gain)
        }
}
