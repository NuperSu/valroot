package io.valroot.core.application

import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.CoingeckoPrices
import io.valroot.core.market.KrakenPrices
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
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.solana.SolanaCoverageGap
import io.valroot.core.solana.SolanaIds
import io.valroot.core.solana.SolanaValuationCoverage
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountOverviewCoverageCharacterizationTest {
    private val usd = AssetId("USD")
    private val hour = 3_600_000L
    private val coingecko = ProviderId(CoingeckoPrices.PROVIDER_ID)
    private val kraken = ProviderId(KrakenPrices.PROVIDER_ID)

    @Test
    fun providerPriorityManualTieAndFreshFallbackAreUnchanged() {
        var now = 20 * hour + 10_000
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            val market = MarketRepository(db)
            val coin = AssetId("provider-fixture")
            val positions = listOf("100000000000000000001", "270000000000000000003")
            val fixed = now
            app.assets.ensureDefaults()
            app.assets.register(
                AssetDefinition(coin, AssetIdentity(AssetKind.CUSTOM, null, coin.value)),
                AssetMetadata("COIN", "Fixture", 8, 0),
            )
            addHoldings(app, coin, positions)

            val coinValue = "4.000000000000000019"
            val newerKraken = "7.000000000000000021"
            val manualTie = "6.000000000000000023"
            market.recordPrice(observation(coin, fixed - 3_000, coinValue, coingecko))
            market.recordPrice(observation(coin, fixed - 2_000, newerKraken, kraken))
            market.recordPrice(observation(coin, fixed - 4_000, "11", null))
            // The two fresh provider quotes are in the same hour; the preferred provider remains selected.
            assertSharedQuote(app, positions, coingecko, coinValue, PriceStatus.FRESH)

            // A manual price wins the preferred provider's same-time quote.
            market.recordPrice(observation(coin, fixed - 3_000, manualTie, null))
            assertSharedQuote(app, positions, null, manualTie, PriceStatus.FRESH)

            // The current-price freshness window still applies in each account. A stale value is displayed as such.
            now += 2 * hour
            assertSharedQuote(app, positions, null, manualTie, PriceStatus.STALE)

            // A fresh fallback outranks both the stale preferred quote and stale manual override.
            market.recordPrice(observation(coin, now - 1_000, newerKraken, kraken))
            assertSharedQuote(app, positions, kraken, newerKraken, PriceStatus.FRESH)
        }
    }

    @Test
    fun currentCoverageGapsAffectOnlyTheOwningAccount() {
        var now = 20 * hour + 10_000
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            val market = MarketRepository(db)
            val coverage = SolanaValuationCoverage(db)
            val sol = SolanaIds.NATIVE
            val decimals = SolanaIds.NATIVE_DECIMALS
            val positions = listOf("100000000000000000001", "270000000000000000003", "300000000000000000005")
            val price = "199.000000000000000019"
            app.assets.ensureDefaults()
            app.assets.register(
                AssetDefinition(sol, AssetIdentity(AssetKind.NATIVE, SolanaIds.NETWORK_ID, "native")),
                AssetMetadata("SOL", "Solana", decimals, 0),
            )
            val accounts = addHoldings(app, sol, positions)
            market.recordPrice(observation(sol, now - 1_000, price, kraken))
            db.transaction {
                coverage.replaceInTransaction(accounts[0], listOf(SolanaCoverageGap(sol, now - 1)))
                coverage.replaceInTransaction(accounts[1], listOf(SolanaCoverageGap(null, null, tokensOnly = true)))
                coverage.replaceInTransaction(accounts[2], listOf(SolanaCoverageGap(sol, now + 1)))
            }

            fun verify(expected: List<PriceStatus>) {
                val rows = app.analytics.accountOverview()
                assertEquals(accounts, rows.map { it.account.id })
                rows.forEachIndexed { i, row ->
                    val v = row.holdings.single()
                    val atoms = ExactInteger.parse(positions[i])
                    assertEquals(sol, v.asset)
                    assertEquals(atoms, v.amount.atomicUnits)
                    assertEquals(decimals, v.metadata?.decimals)
                    assertEquals(expected[i], v.priceStatus)
                    if (expected[i] == PriceStatus.MISSING) {
                        assertNull(v.price)
                        assertNull(v.value)
                    } else {
                        assertEquals(kraken, v.price?.providerId)
                        assertEquals(ExactDecimal(atoms, decimals) * ExactDecimal.parse(price), v.value)
                    }
                }
            }

            // The first account is unverified; seeing it first cannot poison the other accounts' quote.
            verify(listOf(PriceStatus.MISSING, PriceStatus.FRESH, PriceStatus.FRESH))
            now++
            verify(listOf(PriceStatus.MISSING, PriceStatus.FRESH, PriceStatus.MISSING))
            db.transaction {
                coverage.replaceInTransaction(accounts[0], emptyList())
            }
            verify(listOf(PriceStatus.FRESH, PriceStatus.FRESH, PriceStatus.MISSING))
        }
    }

    private fun addHoldings(
        app: PortfolioApplication,
        asset: AssetId,
        atoms: List<String>,
    ): List<AccountId> {
        val owner = OwnerId("test-owner")
        app.accounts.saveOwner(Owner(owner, "Test owner"))
        return atoms.mapIndexed { i, amount ->
            val account = AccountId("account-$i")
            app.accounts.saveAccount(Account(account, owner, account.value, AccountKind.ACCOUNT))
            app.transactions.saveManualActivity(
                Activity(
                    ActivityId(account.value),
                    10,
                    account.value,
                    ActivityKind.DEPOSIT,
                    ActivityStatus.CONFIRMED,
                    listOf(
                        Movement(
                            EventId("${account.value}:${asset.value}"),
                            account,
                            AtomicAmount(asset, ExactInteger.parse(amount)),
                            MovementRole.TRANSFER,
                        ),
                    ),
                    emptySet(),
                    null,
                    manual = true,
                ),
            )
            account
        }
    }

    private fun observation(
        asset: AssetId,
        at: Long,
        value: String,
        provider: ProviderId?,
    ): PriceObservation =
        PriceObservation(
            "${asset.value}:${provider?.value ?: "manual"}:$at",
            Price(asset, usd, ExactDecimal.parse(value)),
            provider,
            at,
            at,
            manual = provider == null,
        )

    private fun assertSharedQuote(
        app: PortfolioApplication,
        positions: List<String>,
        provider: ProviderId?,
        price: String,
        status: PriceStatus,
    ) {
        val held = app.analytics.accountOverview().map { it.holdings.single() }
        val expected = ExactDecimal.parse(price)
        assertEquals(positions, held.map { it.amount.atomicUnits.toString() })
        held.forEachIndexed { i, view ->
            assertEquals(status, view.priceStatus)
            assertEquals(provider, view.price?.providerId)
            assertEquals(expected, view.price?.price?.value)
            assertEquals(ExactDecimal(ExactInteger.parse(positions[i]), 8) * expected, view.value)
        }
    }
}
