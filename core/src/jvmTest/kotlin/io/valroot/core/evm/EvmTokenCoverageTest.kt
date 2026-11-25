package io.valroot.core.evm

import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.model.ExactInteger
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Token precision Alchemy leaves out, and held tokens it does not list. */
class EvmTokenCoverageTest : EvmConnectorTestFixture() {
    @Test fun aTransferWithoutPrecisionAsksTheContract() {
        val mystery = "0x9999999999999999999999999999999999999999"
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = FakeAlchemy()
            provider.transfers = provider.transfers + transfer(3, "erc20", other, me, raw = hex(7), contract = mystery, decimals = null)
            val asset = EvmAssets.token(chain, mystery)
            val connector = EvmConnector(provider.post)
            // A provider error is retried: nothing is applied.
            provider.decimalsAnswer = """"error":{"code":-32000,"message":"header not found"}"""
            assertEquals(listOf(JobState.FAILED), connector.refresh(app, SourceRefreshOptions()).jobs)
            // A contract stating no decimals leaves only its transfers out.
            provider.decimalsAnswer = """"error":{"code":3,"message":"execution reverted"}"""
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertEquals(
                "1 token without stated precision is left out of history",
                app.evm
                    .chainStates(me)
                    .single()
                    .coverage,
            )
            assertTrue(
                app.transactions.entries(ActivityFilter()).none { item ->
                    item.activity.movements.any { it.amount.assetId == asset }
                },
            )
            // While it states none, an unchanged chain asks only the contract again.
            val asked = provider.decimalsCalls
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertEquals(asked + 1, provider.decimalsCalls)
            assertEquals(null, app.evm.tokenDecimals(chain, mystery))
            // A chain whose note names such tokens but whose contracts are not remembered is read in full once.
            app.evm.recovered().forgetKinds(me, chain, setOf(EvmConnector.NO_PRECISION))
            // Once it states decimals, the unchanged chain is read again and the token registered with them.
            provider.decimalsAnswer = """"result":"0x${"0".repeat(63)}6""""
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertEquals(6, app.evm.tokenDecimals(chain, mystery))
            assertNull(
                app.evm
                    .chainStates(me)
                    .single()
                    .coverage,
            )
        }
    }

    @Test fun aHeldTokenMissingFromACompleteListingIsADifference() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val provider = FakeAlchemy()
            EvmConnector(provider.post).refresh(app, SourceRefreshOptions())
            val account =
                app.evm
                    .targets()
                    .single()
                    .first
            val native = ExactInteger.parse("1999999999999999350")
            val listed = app.evm.checkBalances(account, me, chain, native, emptyList())
            assertTrue(listed == null || "eip155:$chain/erc20:$usdc" !in listed, listed)
            val unread = app.evm.checkBalances(account, me, chain, native, emptyList(), listingComplete = true, unread = setOf(usdc))
            assertTrue(unread == null || "erc20:$usdc" !in unread, unread)
            val missing = app.evm.checkBalances(account, me, chain, native, emptyList(), listingComplete = true)
            assertTrue(missing.orEmpty().contains("erc20:$usdc: ledger 2500000, provider 0"), missing)
        }
    }
}
