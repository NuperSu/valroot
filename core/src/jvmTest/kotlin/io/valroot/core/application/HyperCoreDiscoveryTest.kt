package io.valroot.core.application

import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HyperCoreDiscoveryTest {
    private val address = "0x" + "a".repeat(40)
    private val account = AccountId("wallet")

    private fun app(
        db: BundledSqliteDatabase,
        clock: () -> Long,
    ): PortfolioApplication =
        PortfolioApplication(db, clock).also {
            it.snapshot()
            it.accounts.saveOwner(Owner(OwnerId("o"), "Owner"))
            it.accounts.saveAccountAndTarget(
                Account(account, OwnerId("o"), "Wallet", AccountKind.WALLET),
                TrackingTarget(TrackingTargetId("evm"), account, TargetIdentity(EVM_FAMILY, "address", address), TargetRole.LEAF, "Wallet"),
            )
        }

    @Test fun knownAccountAttachesToWalletAndRefreshesWithoutAlchemy() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db) { 1_800_000_000_000L }
            var calls = 0
            app.evm.discoverHyperCore {
                calls++
                "{\"role\":\"user\"}"
            }
            assertEquals(0, calls)
            assertFalse(app.evm.hyperCoreAuthorized(address))
            app.evm.enableHyperCore(address)
            assertTrue(app.evm.hyperCoreAuthorized(address))
            assertTrue(app.sources.anyHistorySource())
            assertTrue(HostRefresh(app).anySource)
            app.evm.discoverHyperCore {
                calls++
                "{\"role\":\"user\"}"
            }
            assertEquals(listOf(account to address), app.exchanges.targets(ExchangeKind.HYPERLIQUID))
            app.evm.discoverHyperCore { error("Already attached") }
            assertTrue(app.evm.hyperCoreAuthorized(address.uppercase().replace("0X", "0x")))
            assertEquals(1, calls)
            assertEquals(
                listOf(ExchangeKind.HYPERLIQUID.network),
                HostRefresh(app).connectors(bitcoin = null, refreshCatalog = {}).flatMap { it.manifest.networks },
            )
        }
    }

    @Test fun negativeIsCachedAndTransientFailureRetries() {
        BundledSqliteDatabase(":memory:").use { db ->
            var now = 1_800_000_000_000L
            val app = app(db) { now }
            app.evm.enableHyperCore(address)
            app.evm.discoverHyperCore { error("Offline") }
            assertTrue(app.evm.hyperCoreDiscoveryDue(address))
            app.evm.discoverHyperCore { "{\"role\":\"missing\"}" }
            assertFalse(app.evm.hyperCoreDiscoveryDue(address))
            app.evm.discoverHyperCore { "{\"role\":\"user\"}" }
            assertTrue(app.exchanges.targets(ExchangeKind.HYPERLIQUID).isEmpty())
            now += 7 * 86_400_000L
            assertTrue(app.evm.hyperCoreDiscoveryDue(address))
            app.evm.discoverHyperCore { "{\"role\":\"subAccount\"}" }
            assertEquals(
                account,
                app.exchanges
                    .targets(ExchangeKind.HYPERLIQUID)
                    .single()
                    .first,
            )
        }
    }

    @Test fun disabledStandaloneTargetIsNeverDuplicatedOrReassigned() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db) { 1_800_000_000_000L }
            val standalone = AccountId("standalone")
            app.accounts.saveAccountAndTarget(
                Account(standalone, OwnerId("o"), "Hyperliquid", AccountKind.ACCOUNT),
                TrackingTarget(
                    TrackingTargetId("legacy"),
                    standalone,
                    TargetIdentity(ExchangeKind.HYPERLIQUID.network, "uid", address),
                    TargetRole.LEAF,
                    "Hyperliquid",
                    enabled = false,
                ),
            )
            app.evm.enableHyperCore(address)
            app.evm.discoverHyperCore { error("Legacy target must not be queried") }
            assertTrue(app.evm.hyperCoreTargets().isEmpty())
            assertEquals(
                standalone,
                app.accounts
                    .targets(standalone)
                    .single()
                    .accountId,
            )
            assertEquals(1, app.accounts.targets(account).size)
        }
    }
}
