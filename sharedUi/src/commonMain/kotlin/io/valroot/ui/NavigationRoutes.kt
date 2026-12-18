package io.valroot.ui

import io.valroot.core.application.LandingPage
import io.valroot.core.application.NavigationDestination
import io.valroot.core.application.NavigationPreferences
import io.valroot.ui.model.ModelPage

internal val NavigationDestination.modelPage: ModelPage
    get() =
        when (this) {
            NavigationDestination.PORTFOLIO -> ModelPage.PORTFOLIO
            NavigationDestination.MARKETS -> ModelPage.MAIN
            NavigationDestination.ANALYSIS -> ModelPage.INSIGHTS
            NavigationDestination.ACTIVITY -> ModelPage.ACTIVITY
            NavigationDestination.ACCOUNTS -> ModelPage.ACCOUNTS
            NavigationDestination.FAVORITES -> ModelPage.FAVORITES
            NavigationDestination.ALERTS -> ModelPage.ALERTS
        }

internal val NavigationPreferences.modelPages: List<ModelPage>
    get() = primary.map(NavigationDestination::modelPage) + ModelPage.MORE

internal fun Page.shellPage(): ModelPage =
    when (this) {
        Page.HOME -> ModelPage.MAIN
        Page.OVERVIEW -> ModelPage.PORTFOLIO
        Page.REPORTS -> ModelPage.INSIGHTS
        Page.ACTIVITY -> ModelPage.ACTIVITY
        Page.ACCOUNTS -> ModelPage.ACCOUNTS
        Page.FAVORITES -> ModelPage.FAVORITES
        Page.ALERTS -> ModelPage.ALERTS
        Page.SETTINGS, Page.MORE -> ModelPage.MORE
    }

internal fun ModelPage.primaryPage(): Page =
    when (this) {
        ModelPage.MAIN -> Page.HOME
        ModelPage.PORTFOLIO -> Page.OVERVIEW
        ModelPage.INSIGHTS -> Page.REPORTS
        ModelPage.ACTIVITY -> Page.ACTIVITY
        ModelPage.ACCOUNTS -> Page.ACCOUNTS
        ModelPage.FAVORITES -> Page.FAVORITES
        ModelPage.ALERTS -> Page.ALERTS
        ModelPage.MORE -> Page.SETTINGS
    }

internal val LandingPage.destination: Page
    get() =
        when (this) {
            LandingPage.MAIN -> Page.HOME
            LandingPage.PORTFOLIO -> Page.OVERVIEW
            LandingPage.INSIGHTS -> Page.REPORTS
            LandingPage.ACTIVITY -> Page.ACTIVITY
            LandingPage.ACCOUNTS -> Page.ACCOUNTS
            LandingPage.FAVORITES -> Page.FAVORITES
            LandingPage.ALERTS -> Page.ALERTS
        }
