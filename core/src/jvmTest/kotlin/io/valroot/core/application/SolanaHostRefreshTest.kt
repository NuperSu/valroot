package io.valroot.core.application

import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.solana.SOLANA_MANIFEST
import io.valroot.core.solana.SolanaIds
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SolanaHostRefreshTest {
    @Test
    fun accountConsentRecoveryAndCatalogGates() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1000L }
            app.snapshot()
            val account = AccountId("solana")
            val owner = OwnerId("owner")
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccountAndTarget(
                Account(account, owner, "Solana", AccountKind.WALLET),
                TrackingTarget(
                    TrackingTargetId("solana"),
                    account,
                    TargetIdentity(SolanaIds.NETWORK_ID, "address", "11111111111111111111111111111111"),
                    TargetRole.LEAF,
                    "Solana",
                ),
            )
            assertFalse(app.sources.anyHistorySource())
            app.solana.setConsent(true)
            assertTrue(app.sources.anyHistorySource())
            val plan = HostRefresh(app, withoutBitcoin = true, account = account)
            assertTrue(plan.solanaOn)
            assertTrue(plan.anySource)
            assertFalse(HostRefresh(app, account = AccountId("other")).solanaOn)
            assertEquals(listOf(SOLANA_MANIFEST.id), plan.connectors(null, { error("No catalog needed") }).map { it.manifest.id })
            assertTrue(plan.connectors(null, { error("Recovery must not fetch catalog") }, recoverHistory = true).isEmpty())
            val solana =
                object : SourceConnector {
                    override val manifest = SOLANA_MANIFEST

                    override fun refresh(
                        app: PortfolioApplication,
                        options: SourceRefreshOptions,
                    ): SourceRefreshOutcome = error("Bitcoin recovery must not refresh Solana")
                }
            assertTrue(plan.run(listOf(solana), recoverHistory = true, onProgress = {}).isEmpty())
            assertTrue(plan.catalogChanged(listOf(SourceRefreshOutcome(SOLANA_MANIFEST.id, listOf(JobState.COMPLETED)))))
            assertFalse(plan.catalogChanged(listOf(SourceRefreshOutcome(SOLANA_MANIFEST.id, listOf(JobState.FAILED)))))
            app.solana.setConsent(false)
            assertFalse(HostRefresh(app, account = account).anySource)
        }
    }
}
