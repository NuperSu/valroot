package io.valroot.core.solana

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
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
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

class SolanaValuationCoverageTest {
    @Test fun oneWalletGapDoesNotExcludeAnotherWalletOrInventAReturnFlow() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 20_000 }
            app.snapshot()
            val owner = OwnerId("owner")
            val a = AccountId("a")
            val b = AccountId("b")
            val sol = SolanaIds.NATIVE
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.assets.register(
                AssetDefinition(sol, AssetIdentity(AssetKind.NATIVE, SolanaIds.NETWORK_ID, "native")),
                AssetMetadata("SOL", "Solana", 9, 0),
            )
            for ((account, units) in listOf(a to "2000000000", b to "3000000000")) {
                app.accounts.saveAccount(Account(account, owner, account.value, AccountKind.WALLET))
                ActivityRepository(db).save(
                    Activity(
                        ActivityId(account.value),
                        1_000,
                        account.value,
                        ActivityKind.DEPOSIT,
                        ActivityStatus.CONFIRMED,
                        listOf(
                            Movement(EventId(account.value), account, AtomicAmount(sol, ExactInteger.parse(units)), MovementRole.TRANSFER),
                        ),
                        emptySet(),
                        null,
                        manual = true,
                    ),
                )
            }
            app.reload()
            app.prices.recordManual(
                PriceObservation("price", Price(sol, AssetId("USD"), ExactDecimal.parse("10")), null, 1_000, 1_000, true),
            )
            val coverage = SolanaValuationCoverage(db)
            db.transaction { coverage.replaceInTransaction(a, listOf(SolanaCoverageGap(sol, 10_000))) }
            val current = app.snapshot().valuations.single { it.asset == sol }
            assertEquals("3000000000", current.amount.atomicUnits.toString())
            assertEquals(0, current.value?.compareTo(ExactDecimal.parse("30")))
            val performance = app.analytics.moneyWeightedReturn(null, 5_000, 15_000)
            assertEquals(1, performance.incompleteHistoryAssets)
            assertEquals(0, performance.startValue?.compareTo(ExactDecimal.parse("30")))
            assertEquals(0, performance.endValue?.compareTo(ExactDecimal.parse("30")))
            assertEquals(0, performance.gain?.coefficient?.sign)
            assertEquals(
                2,
                app
                    .snapshot()
                    .balances.quantities.size,
            )
        }
    }
}
