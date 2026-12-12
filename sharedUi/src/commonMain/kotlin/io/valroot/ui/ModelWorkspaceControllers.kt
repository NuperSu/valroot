package io.valroot.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import io.valroot.core.application.AccountingView
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

internal class WorkspaceAccountingState {
    val report = mutableStateOf<AccountingView?>(null)
    val loading = mutableStateOf(false)
    val error = mutableStateOf(false)
    private var loaded: Pair<Long, Long>? = null

    fun needsLoad(
        revision: Long,
        now: Long,
    ): Boolean = report.value == null || !accountingReusable(loaded, revision, now)

    suspend fun load(
        revision: Long,
        now: Long,
        calculate: suspend () -> AccountingView,
    ) {
        loading.value = true
        error.value = false
        try {
            report.value = calculate()
            loaded = revision to now
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error.value = true
        } finally {
            loading.value = false
        }
    }
}

/** Current prices make a report reusable for five minutes within the same data revision. */
internal fun accountingReusable(
    loaded: Pair<Long, Long>?,
    revision: Long,
    now: Long,
): Boolean = loaded?.let { (savedRevision, at) -> savedRevision == revision && now - at in 0 until 300_000L } == true

internal fun workspaceNeedsAccounting(
    page: Page,
    selected: AssetId?,
    heldAssets: Set<AssetId>,
    linked: Set<AssetId>,
    hasSnapshot: Boolean,
): Boolean =
    if (selected != null) {
        selected in heldAssets || linked.any { it in heldAssets }
    } else {
        hasSnapshot && (page == Page.OVERVIEW || page == Page.REPORTS)
    }

@Composable
internal fun rememberWorkspaceAccounting(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
    snapshot: PortfolioSnapshot?,
    selected: AssetId?,
    linked: Set<AssetId>,
    revision: Long,
    page: Page,
): WorkspaceAccountingState {
    val state = remember(app, portfolio, snapshot?.currency) { WorkspaceAccountingState() }
    val held =
        snapshot
            ?.valuations
            .orEmpty()
            .map { it.asset }
            .toSet()
    LaunchedEffect(app, host, state, selected, linked, held, revision, page) {
        val now = app.analytics.evaluationTimeMillis()
        if (workspaceNeedsAccounting(page, selected, held, linked, snapshot != null) && state.needsLoad(revision, now)) {
            state.load(revision, now) { loadAccountingReport(app, host, portfolio) }
        }
    }
    return state
}

/** Each Insights component can fail independently while the other still supplies its figures. */
internal suspend fun <T> loadInsightPart(calculate: suspend () -> T): T? =
    try {
        calculate()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

@Composable
internal fun rememberWorkspaceInsights(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
    currency: AssetId?,
    page: Page,
    period: Int,
    start: Long?,
    end: Long?,
    chartLoading: Boolean,
    chartError: Boolean,
    revision: Long,
): MutableState<InsightsData?> {
    val state =
        remember(app, portfolio, currency, period, start, end, chartLoading, chartError, revision) {
            mutableStateOf<InsightsData?>(null)
        }
    LaunchedEffect(host, state, page) {
        if (!chartLoading && !chartError && page == Page.REPORTS && start != null && end != null && end > start) {
            state.value =
                withContext(host.dispatcher) {
                    InsightsData(
                        loadInsightPart { app.analytics.insights(portfolio, start, end) },
                        loadInsightPart { app.analytics.report(end, portfolio) },
                    )
                }
        }
    }
    return state
}
