package io.valroot.core.solana

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService

/** Matches Solana assets to linked market coins using exact, case-sensitive mint identities. */
class SolanaAssetLinks internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    /** Refreshes the shared catalog and links registered SOL and uniquely identified fungible mints. */
    fun refreshCatalog(
        transport: (url: String, apiKey: String?) -> String,
        baseUrl: String = "https://api.coingecko.com/api/v3",
    ) {
        require(app.market.consent()) { "Market data consent required" }
        linkAssets()
        app.evm.refreshCatalog(transport, baseUrl)
        linkAssets()
    }

    /** Existing links are preserved; ambiguous or unknown mint identities stay unlinked. */
    fun linkAssets(): Int {
        val catalog = marketFeeds.catalog()?.second
        val linked = assetLinks.links()
        var count = 0
        db.transaction {
            market.assetIds().filter { it !in linked }.forEach { asset ->
                val coin =
                    if (asset == SolanaIds.NATIVE) {
                        "solana"
                    } else {
                        SolanaIds.mintOf(asset)?.let { catalog?.platformCoin("solana", it) }
                    }
                if (coin != null) {
                    assetLinks.link(asset, coin)
                    count++
                }
            }
        }
        if (count > 0) invalidate()
        return count
    }
}
