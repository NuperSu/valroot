package io.valroot.core.application

import io.valroot.core.evm.EVM_MANIFEST
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeProviders
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import kotlin.test.Test
import kotlin.test.assertEquals

/** The message after a refresh names each source that did not finish and why, and what else needs the user. */
class RefreshSummaryTest {
    @Test fun anUnfinishedRefreshNamesItsSourcesReasonsAndNotes() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            val bybit =
                ExchangeProviders.all
                    .single { it.kind == ExchangeKind.BYBIT }
                    .manifest.id
            val mexc =
                ExchangeProviders.all
                    .single { it.kind == ExchangeKind.MEXC }
                    .manifest.id
            val summary =
                HostRefresh(app).summary(
                    listOf(
                        SourceRefreshOutcome(bybit, listOf(JobState.FAILED), failures = listOf("Could not reach Bybit")),
                        SourceRefreshOutcome(EVM_MANIFEST.id, listOf(JobState.COMPLETED, JobState.PARTIAL)),
                        SourceRefreshOutcome(mexc, emptyList(), listOf("A MEXC account needs its API key again")),
                        SourceRefreshOutcome(BITCOIN_MANIFEST.id, listOf(JobState.FAILED)),
                    ),
                    recoverHistory = false,
                )
            assertEquals(RefreshSummary.State.ERROR, summary.state)
            assertEquals(
                "Could not reach Bybit. EVM wallets did not finish. Bitcoin: history is incomplete. A MEXC account needs its API key again.",
                summary.message,
            )
        }
    }
}
