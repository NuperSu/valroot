package io.valroot.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.valroot.core.application.LandingPage
import io.valroot.core.application.PortfolioApplication
import kotlinx.coroutines.withContext

/**
 * The first page of a launch: Portfolio right after setup finishes with [openPortfolio], otherwise the saved landing
 * page, applied once per launch and only if nothing has navigated away from Main yet.
 */
@Composable
internal fun ApplyLandingPage(
    app: PortfolioApplication,
    host: PlatformActions,
    page: Page,
    setPage: (Page) -> Unit,
    openPortfolio: Boolean,
    onPortfolioOpened: () -> Unit,
): Boolean {
    var landingApplied by rememberSaveable { mutableStateOf(false) }
    // Read when the saved choice arrives, not at launch: a page opened meanwhile stays open.
    val currentPage by rememberUpdatedState(page)
    LaunchedEffect(openPortfolio) {
        if (openPortfolio) {
            landingApplied = true
            setPage(Page.OVERVIEW)
            onPortfolioOpened()
        }
    }
    LaunchedEffect(app) {
        if (!landingApplied) {
            val landing = withContext(host.dispatcher) { app.settings.general().landing }
            landingApplied = true
            if (currentPage == Page.HOME) {
                setPage(
                    when (landing) {
                        LandingPage.MAIN -> Page.HOME
                        LandingPage.PORTFOLIO -> Page.OVERVIEW
                        LandingPage.INSIGHTS -> Page.REPORTS
                    },
                )
            }
        }
    }
    return landingApplied
}
