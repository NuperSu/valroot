package io.valroot.core.application

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.NetworkId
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

/** Each connection says what keeps it from syncing, so the fix is found on its own row. */
class AccountAttentionTest {
    @Test fun connectionsNameWhatTheyNeed() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.snapshot()
            app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))

            fun connect(
                id: String,
                network: String,
                kind: String,
                key: String,
            ) = app.accounts.saveAccountAndTarget(
                Account(AccountId(id), OwnerId("owner"), id, AccountKind.ACCOUNT),
                TrackingTarget(
                    TrackingTargetId("$id-target"),
                    AccountId(id),
                    TargetIdentity(NetworkId(network), kind, key),
                    TargetRole.LEAF,
                    id,
                ),
            )
            connect("bybit", ExchangeKind.BYBIT.network.value, "uid", "123")
            connect("wallet", "eip155", "address", "0x0000000000000000000000000000000000000001")
            app.accounts.saveAccount(Account(AccountId("manual"), OwnerId("owner"), "manual", AccountKind.ACCOUNT))
            app.evm.setConsent(true)
            val attention = app.analytics.accountOverview().associate { it.account.id.value to it.attention }
            assertEquals("Needs its Bybit API key again.", attention["bybit"])
            assertEquals("Needs an Alchemy API key (Settings › Provider access) to read its history.", attention["wallet"])
            assertEquals(null, attention["manual"])
        }
    }
}
