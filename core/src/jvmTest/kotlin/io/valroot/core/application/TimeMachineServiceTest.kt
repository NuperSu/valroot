package io.valroot.core.application

import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.evm.HyperEvm
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesRepository
import io.valroot.core.futures.FuturesSide
import io.valroot.core.futures.FuturesSnapshot
import io.valroot.core.futures.FuturesSource
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.holdings.HoldingsRepository
import io.valroot.core.holdings.ReportedBalance
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.CoingeckoPrices
import io.valroot.core.market.MarketRepository
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.Portfolio
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimeMachineServiceTest {
    private val now = 1_800_000_000_000L
    private val at = now - 1
    private val usd = AssetId("USD")
    private val first = AccountId("first")
    private val second = AccountId("second")
    private val firstOnly = PortfolioId("first-only")

    @Test fun nearPresentSnapshotNeverUsesFutureEventsOrReportedBalances() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            app.transactions.saveManualActivity(event("before", at - 5, movement("a", first, "100000000")))
            app.transactions.saveManualActivity(event("at", at, movement("b", second, "200000000")))
            app.transactions.saveManualActivity(event("after", now, movement("c", first, "400000000")))
            app.transactions.saveManualActivity(
                event("pending", at, movement("d", first, "800000000")).copy(status = ActivityStatus.PENDING),
            )
            HoldingsRepository(db).observe(
                ReportedBalance(first, BITCOIN_ASSET, units("9900000000"), at, HyperEvm.BALANCE_PROVIDER),
            )
            savePrice(db, "future", now, "300")
            val beforeQuote = app.timeMachine.snapshot(at)
            assertEquals(
                units("300000000"),
                beforeQuote.holdings
                    .single()
                    .amount.atomicUnits,
            )
            assertEquals(PriceStatus.MISSING, beforeQuote.holdings.single().priceStatus)
            assertNull(beforeQuote.holdings.single().value)

            // The quote's valid time is historic, even though it was not downloaded until the app's present.
            savePrice(db, "historic", at - 1, "20")
            val snapshot = app.timeMachine.snapshot(at)
            assertEquals(units("100000000"), snapshot.recordedQuantities[BalanceKey(first, BITCOIN_ASSET)])
            assertEquals(units("200000000"), snapshot.recordedQuantities[BalanceKey(second, BITCOIN_ASSET)])
            assertEquals(0, ExactDecimal.parse("60").compareTo(snapshot.holdings.single().value!!))
            assertEquals(
                at - 1,
                snapshot.holdings
                    .single()
                    .price
                    ?.validAtMillis,
            )
            assertEquals(
                now,
                snapshot.holdings
                    .single()
                    .price
                    ?.observedAtMillis,
            )
            assertTrue(HistoricalGap.REPORTED_BALANCE_UNEXPLAINED in snapshot.accounts.single { it.id == first }.gaps)

            val scoped = app.timeMachine.snapshot(at, firstOnly)
            assertEquals(listOf(first), scoped.accounts.map { it.id })
            assertEquals(
                units("100000000"),
                scoped.holdings
                    .single()
                    .amount.atomicUnits,
            )
            assertEquals(0, ExactDecimal.parse("20").compareTo(scoped.holdings.single().value!!))
            assertFailsWith<IllegalArgumentException> { app.timeMachine.snapshot(now + 1) }
        }
    }

    @Test fun revisingAndReversingPastMovementsInvalidatesAnExistingHistoricalIndex() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            repeat(140) { index ->
                app.transactions.saveManualActivity(event("fixture-$index", index.toLong(), movement("m$index", first, "1")))
            }
            assertEquals(
                units("64"),
                app.timeMachine
                    .snapshot(63)
                    .holdings
                    .single()
                    .amount.atomicUnits,
            )
            assertEquals(
                units("65"),
                app.timeMachine
                    .snapshot(64)
                    .holdings
                    .single()
                    .amount.atomicUnits,
            )
            assertEquals(
                units("129"),
                app.timeMachine
                    .snapshot(128)
                    .holdings
                    .single()
                    .amount.atomicUnits,
            )
            assertEquals(
                units("1"),
                app.timeMachine
                    .snapshot(0)
                    .holdings
                    .single()
                    .amount.atomicUnits,
            )
            app.transactions.saveManualActivity(event("fixture-63", 63, movement("m63", first, "3")))
            assertEquals(
                units("66"),
                app.timeMachine
                    .snapshot(63)
                    .holdings
                    .single()
                    .amount.atomicUnits,
            )
            app.transactions.reverseManual(ActivityId("fixture-63"))
            assertEquals(
                units("63"),
                app.timeMachine
                    .snapshot(63)
                    .holdings
                    .single()
                    .amount.atomicUnits,
            )
        }
    }

    @Test fun activityPaginationAndFeeRewardQuantitiesFollowHistoricalAccountAndAssetScopes() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            app.transactions.saveManualActivity(event("deposit", at - 3, movement("a", first, "100")))
            app.transactions.saveManualActivity(event("fee", at - 1, movement("b", first, "-2", MovementRole.FEE)))
            app.transactions.saveManualActivity(
                event("reward", at, movement("c", first, "3", MovementRole.REWARD), movement("d", second, "4", MovementRole.REWARD)),
            )
            app.transactions.saveManualActivity(event("future-reward", now, movement("e", first, "5", MovementRole.REWARD)))
            val snapshot = app.timeMachine.snapshot(at, firstOnly)
            assertEquals(units("2"), snapshot.income.single().netFees)
            assertEquals(units("3"), snapshot.income.single().netRewards)
            val page = app.timeMachine.activity(at, firstOnly, first, BITCOIN_ASSET, limit = 2)
            assertEquals(listOf(at, at - 1), page.items.map { it.atMillis })
            assertEquals(
                listOf(first),
                page.items
                    .first()
                    .movements
                    .map { it.accountId },
            )
            assertTrue(page.hasMore)
            val tail = app.timeMachine.activity(at, firstOnly, offset = 2, limit = 2)
            assertEquals(listOf(at - 3), tail.items.map { it.atMillis })
            assertFalse(tail.hasMore)
            assertTrue(
                app.timeMachine
                    .activity(at, firstOnly, second)
                    .items
                    .isEmpty(),
            )
            assertTrue(
                app.timeMachine
                    .activity(at, firstOnly, first, usd)
                    .items
                    .isEmpty(),
            )
        }
    }

    @Test fun accountingCutsBothLotsAndPricingAtTheSelectedInstant() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            val purchase = event("buy", at - 2, movement("acquire", first, "200000000"))
            val sale = event("sell", now, movement("dispose", first, "-100000000"))
            app.transactions.saveManualActivity(purchase)
            app.transactions.saveManualActivity(sale)
            app.accounting.saveTreatments(
                purchase.id,
                listOf(Treatment.Acquire(EventId("acquire"), QuoteValue(usd, Rational.of("30")))),
            )
            app.accounting.saveTreatments(
                sale.id,
                listOf(Treatment.Dispose(EventId("dispose"), QuoteValue(usd, Rational.of("100")))),
            )
            savePrice(db, "older", at, "20")
            savePrice(db, "future", now, "900")
            val past =
                app.timeMachine
                    .prepareAccounting(at, firstOnly)
                    .invoke {}
                    .report
            assertEquals(units("200000000"), past.lots.single().quantity)
            assertEquals(Rational.of("30"), past.lots.single().basis)
            assertEquals(Rational.of("10"), past.valuations.single().unrealizedGain)
            assertTrue(past.disposals.isEmpty())
            val present = app.accounting.report(firstOnly).report
            assertEquals(units("100000000"), present.lots.single().quantity)
            assertEquals(Rational.of("85"), present.disposals.single().gain)
        }
    }

    @Test fun flatPresentFuturesDoNotImplyFlatHistoricalExposure() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            val futures = FuturesRepository(db)
            val exchange = ExchangeKind.BYBIT
            val open =
                FuturesFill(
                    exchange,
                    FuturesProduct.LINEAR,
                    "BTCUSDT",
                    "open",
                    at - 10,
                    "Buy",
                    FuturesSide.LONG,
                    ExactDecimal.parse("100"),
                    ExactDecimal.parse("1"),
                    raw = "{}",
                )
            val close = open.copy(key = "close", atMillis = now, direction = "Sell", price = ExactDecimal.parse("110"))
            futures.save(first, FuturesSource.API, listOf(open, close))
            futures.saveCoverage(first, FuturesCoverage("fills", FuturesSource.API, at - 10, now, FuturesCoverageState.COMPLETE))
            futures.saveSnapshot(first, FuturesSource.API, FuturesSnapshot(exchange, now, true, emptyMap(), emptyList(), emptyList()))

            val previous = app.timeMachine.snapshot(at, firstOnly)
            assertTrue(previous.holdings.isEmpty())
            assertTrue(HistoricalGap.UNSUPPORTED_FUTURES in previous.accounts.single().gaps)
        }
    }

    private fun setup(db: BundledSqliteDatabase): PortfolioApplication =
        PortfolioApplication(db) { now }.also { app ->
            val owner = OwnerId("owner")
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccount(Account(first, owner, "First", AccountKind.ACCOUNT))
            app.accounts.saveAccount(Account(second, owner, "Second", AccountKind.ACCOUNT))
            app.accounts.savePortfolio(Portfolio(firstOnly, "First only", "USD", accountIds = setOf(first)))
            app.snapshot()
        }

    private fun savePrice(
        db: BundledSqliteDatabase,
        id: String,
        validAt: Long,
        amount: String,
    ) {
        MarketRepository(db).recordPrice(
            PriceObservation(
                id,
                Price(BITCOIN_ASSET, usd, ExactDecimal.parse(amount)),
                ProviderId(CoingeckoPrices.PROVIDER_ID),
                validAt,
                now,
                false,
            ),
        )
    }

    private fun event(
        id: String,
        time: Long,
        vararg moves: Movement,
    ) = Activity(ActivityId(id), time, id, ActivityKind.OTHER, ActivityStatus.CONFIRMED, moves.toList(), emptySet(), null, manual = true)

    private fun movement(
        id: String,
        account: AccountId,
        amount: String,
        role: MovementRole = MovementRole.TRANSFER,
    ) = Movement(EventId(id), account, AtomicAmount(BITCOIN_ASSET, units(amount)), role)

    private fun units(value: String) = ExactInteger.parse(value)
}
