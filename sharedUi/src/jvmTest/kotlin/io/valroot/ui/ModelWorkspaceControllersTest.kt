package io.valroot.ui

import io.valroot.core.model.AssetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModelWorkspaceControllersTest {
    @Test fun marketIdentityLoadsAccountingThroughItsLinkedHolding() {
        val market = AssetId("coingecko:ethereum")
        val held = AssetId("eip155:1/native")
        assertEquals(true, workspaceNeedsAccounting(Page.OVERVIEW, market, setOf(held), setOf(held), true))
        assertEquals(false, workspaceNeedsAccounting(Page.OVERVIEW, market, setOf(held), emptySet(), true))
        assertEquals(true, workspaceNeedsAccounting(Page.REPORTS, null, emptySet(), emptySet(), true))
        assertEquals(false, workspaceNeedsAccounting(Page.REPORTS, null, emptySet(), emptySet(), false))
    }

    @Test fun accountingReuseRequiresSameRevisionAndFreshClock() {
        val loaded = 4L to 1_000L
        assertEquals(true, accountingReusable(loaded, 4L, 300_999L))
        assertEquals(false, accountingReusable(loaded, 4L, 301_000L))
        assertEquals(false, accountingReusable(loaded, 5L, 1_000L))
        assertEquals(false, accountingReusable(loaded, 4L, 999L))
    }

    @Test fun accountingFailureKeepsRetryPossibleAndEndsLoading() =
        runBlocking {
            val state = WorkspaceAccountingState()
            state.load(1L, 0L) { error("unavailable") }
            assertEquals(true, state.error.value)
            assertEquals(false, state.loading.value)
            assertEquals(true, state.needsLoad(1L, 0L))
            assertFailsWith<CancellationException> {
                state.load(1L, 0L) { throw CancellationException("left page") }
            }
            assertEquals(false, state.loading.value)
            assertEquals(false, state.error.value)
        }

    @Test fun insightsPartsFailIndependentlyAndPreserveCancellation() =
        runBlocking<Unit> {
            assertEquals(null, loadInsightPart<Int> { error("unavailable") })
            assertEquals(42, loadInsightPart { 42 })
            assertFailsWith<CancellationException> { loadInsightPart<Int> { throw CancellationException("left page") } }
        }
}
