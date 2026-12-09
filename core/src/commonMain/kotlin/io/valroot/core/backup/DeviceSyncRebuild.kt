package io.valroot.core.backup

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.ActivityId

/** Reprojects disputed provider activities from the combined accepted evidence. */
internal fun rebuildDeviceSyncProviders(
    app: PortfolioApplication,
    records: Set<String>,
): Set<String> {
    val ids = records.mapTo(mutableSetOf(), ::ActivityId)
    val replayed = app.solana.rebuildDeviceSyncHistory(ids) + app.exchanges.rebuildDeviceSyncHistory(ids)
    app.reload()
    return replayed.mapTo(mutableSetOf()) { it.value }
}
