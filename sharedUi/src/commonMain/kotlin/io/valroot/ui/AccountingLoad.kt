package io.valroot.ui

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.PortfolioId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Keep the profile's data executor available while exact replay runs on a CPU worker. */
internal suspend fun loadAccountingReport(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
) = withContext(host.dispatcher) { app.accounting.prepareReport(portfolio) }.let { calculate ->
    withContext(Dispatchers.Default) { calculate { ensureActive() } }
}
