package io.valroot.core.application

import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetLinkRepository
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.NetworkId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which assets count as one coin, and when an exchange withdrawal and a wallet arrival are one transfer. A withdrawal
 * and an arrival link when they share an on-chain transaction on the same chain and move opposite, equal amounts of one
 * CoinGecko coin, whatever each asset's decimals; anything else stays two separate activities.
 */
class AssetEquivalenceTest {
    private val exchange = AccountId("exchange")
    private val wallet = AccountId("wallet")
    private val exchangeUsdt = ExchangeAssets.asset("tether")
    private val exchangeBtc = ExchangeAssets.asset("bitcoin")
    private val usdt = token("0xdac17f958d2ee523a2206206994597c13d831ec7")
    private val usdc = token("0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48")
    private val lookalike = token("0x00000000000000000000000000000000000000bb")
    private val hash = "0x" + "ab".repeat(32)

    private fun token(contract: String) = AssetId("eip155:1/erc20:$contract")

    private fun units(text: String) = ExactInteger.parse(text)

    private fun scenario(block: (PortfolioApplication, BundledSqliteDatabase) -> Unit) =
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
            app.accounts.saveAccount(Account(exchange, OwnerId("owner"), "Bybit", AccountKind.ACCOUNT))
            app.accounts.saveAccount(Account(wallet, OwnerId("owner"), "Wallet", AccountKind.ACCOUNT))
            val links = AssetLinkRepository(db)

            fun register(
                asset: AssetId,
                symbol: String,
                decimals: Int,
                coin: String?,
            ) {
                if (asset != BITCOIN_ASSET) {
                    val identity =
                        if (asset.value.startsWith("eip155:")) {
                            AssetIdentity(AssetKind.TOKEN, NetworkId("eip155:1"), asset.value.substringAfter("erc20:"))
                        } else {
                            AssetIdentity(AssetKind.CUSTOM, null, asset.value)
                        }
                    app.assets.register(AssetDefinition(asset, identity), AssetMetadata(symbol, symbol, decimals, 0))
                }
                coin?.let { links.link(asset, it) }
            }
            app.assets.ensureDefaults()
            register(exchangeUsdt, "USDT", ExchangeAssets.DECIMALS, "tether")
            register(exchangeBtc, "BTC", ExchangeAssets.DECIMALS, "bitcoin")
            register(usdt, "USDT", 6, "tether")
            register(usdc, "USDC", 6, "usd-coin")
            register(lookalike, "USDT", 6, null)
            block(app, db)
        }

    private fun activity(
        id: String,
        kind: ActivityKind,
        vararg movements: Movement,
    ) = Activity(ActivityId(id), 1_700_000_000_000L, id, kind, ActivityStatus.CONFIRMED, movements.toList(), emptySet(), null, true)

    private fun move(
        id: String,
        account: AccountId,
        asset: AssetId,
        units: String,
        role: MovementRole = MovementRole.TRANSFER,
    ) = Movement(EventId(id), account, AtomicAmount(asset, units(units)), role)

    /** A Bybit withdrawal of [units] of [asset] with a network fee, recorded with its on-chain transaction. */
    private fun withdraw(
        app: PortfolioApplication,
        db: BundledSqliteDatabase,
        asset: AssetId,
        units: String,
        fee: String,
        chain: String = "ETH",
        transaction: String = hash.uppercase().replace("0X", "0x"),
    ) {
        val id = "bybit:1:withdrawal:w1"
        app.transactions.saveManualActivity(
            activity(
                id,
                ActivityKind.PAYMENT,
                move("w1-out", exchange, asset, "-$units"),
                move("w1-fee", exchange, asset, "-$fee", MovementRole.FEE),
            ),
        )
        db.execute("INSERT INTO exchange_transfers VALUES (?, ?, ?, ?)", listOf(id, exchange.value, chain, transaction))
    }

    /** The wallet's side of the transaction: an Ethereum transaction ID, or a Bitcoin one for [BITCOIN_ASSET]. */
    private fun arrive(
        app: PortfolioApplication,
        asset: AssetId,
        units: String,
        id: String =
            if (asset ==
                BITCOIN_ASSET
            ) {
                "bitcoin:${hash.removePrefix("0x")}"
            } else {
                "eip155:1:$hash:0x00000000000000000000000000000000000000c1"
            },
    ) = app.transactions.saveManualActivity(activity(id, ActivityKind.DEPOSIT, move("$id-in", wallet, asset, units)))

    @Test fun anExchangeCoinAndItsTokenLinkAcrossDecimalsAndHexCase() =
        scenario { app, db ->
            // 100 USDT leave Bybit (30 decimals) and 100 USDT arrive as the 6-decimal ERC-20 token.
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30))
            arrive(app, usdt, "100000000")
            val link = app.accounting.transferLinks().single()
            assertEquals(ActivityId("bybit:1:withdrawal:w1"), link.outgoingActivity)
            assertEquals(EventId("w1-out"), link.outgoingEvent)
            assertEquals(EventId("eip155:1:$hash:0x00000000000000000000000000000000000000c1-in"), link.incomingEvent)
        }

    @Test fun exchangeBitcoinLinksToTheChainsBitcoinWithoutACoinLinkOnIt() =
        scenario { app, db ->
            withdraw(app, db, exchangeBtc, "1" + "0".repeat(28), "5" + "0".repeat(25), chain = "BTC", transaction = hash.removePrefix("0x"))
            arrive(app, BITCOIN_ASSET, "1000000")
            assertEquals(1, app.accounting.transferLinks().size)
        }

    @Test fun anotherCoinWithTheSameAmountDoesNotLink() =
        scenario { app, db ->
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30))
            arrive(app, usdc, "100000000")
            assertTrue(app.accounting.transferLinks().isEmpty())
        }

    @Test fun aTokenLinkedToNoCoinDoesNotLinkEvenWithTheSameSymbol() =
        scenario { app, db ->
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30))
            arrive(app, lookalike, "100000000")
            assertTrue(app.accounting.transferLinks().isEmpty())
        }

    @Test fun aDifferentAmountDoesNotLink() =
        scenario { app, db ->
            // The arrival is the withdrawal plus its fee: the exchange's amount is what was sent, so these differ.
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30))
            arrive(app, usdt, "101000000")
            assertTrue(app.accounting.transferLinks().isEmpty())
        }

    @Test fun theSameHashOnAnotherChainDoesNotLink() =
        scenario { app, db ->
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30), chain = "BSC")
            arrive(app, usdt, "100000000")
            assertTrue(app.accounting.transferLinks().isEmpty())
        }

    @Test fun aThirdActivityOnTheTransactionLeavesItUnlinked() =
        scenario { app, db ->
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30))
            arrive(app, usdt, "100000000")
            arrive(app, usdt, "100000000", "eip155:1:$hash:0x00000000000000000000000000000000000000c2")
            assertTrue(app.accounting.transferLinks().isEmpty())
        }

    /** A linked withdrawal moves the coin's lots with their cost; only the network fee is disposed of (at zero). */
    @Test fun aLinkedWithdrawalMovesLotsInsteadOfSellingThem() =
        scenario { app, db ->
            val usd = AssetId("USD")
            app.transactions.saveManualActivity(
                activity(
                    "buy",
                    ActivityKind.TRADE,
                    move("buy-usd", exchange, usd, "-10100", MovementRole.TRADE_LEG),
                    move("buy-usdt", exchange, exchangeUsdt, "101" + "0".repeat(30), MovementRole.TRADE_LEG),
                ).copy(occurredAtEpochMillis = 1_600_000_000_000L),
            )
            app.accounting.saveTreatments(
                ActivityId("buy"),
                listOf(
                    Treatment.Dispose(EventId("buy-usd"), QuoteValue(usd, Rational.of("101"))),
                    Treatment.Acquire(EventId("buy-usdt"), QuoteValue(usd, Rational.of("101"))),
                ),
            )
            withdraw(app, db, exchangeUsdt, "100" + "0".repeat(30), "1" + "0".repeat(30))
            arrive(app, usdt, "100000000")
            val report = app.accounting.report().report
            // Bought 101 USDT for $101: $100 of lots move to the wallet, the $1 fee is disposed of for nothing.
            val moved = report.lots.single { it.account == wallet }
            assertEquals(usdt, moved.asset)
            assertEquals(units("100000000"), moved.quantity)
            assertEquals(Rational.of("100"), moved.basis)
            val disposals = report.disposals.filter { it.asset == exchangeUsdt }
            assertEquals(1, disposals.size)
            assertTrue(disposals.single().fee)
            assertEquals(Rational.of("-1"), disposals.single().gain)
            assertTrue(report.lots.none { it.account == exchange && it.asset == exchangeUsdt })
        }
}
