package io.valroot.ui

internal val compactDestinations = listOf(Page.HOME, Page.OVERVIEW, Page.REPORTS)
internal val railDestinations = compactDestinations

internal fun compactDestination(page: Page): Page = if (page in compactDestinations) page else Page.OVERVIEW
