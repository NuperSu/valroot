package io.valroot.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.AssetId
import io.valroot.ui.model.ModelMain
import io.valroot.ui.model.ModelMainAction
import io.valroot.ui.model.ModelMarketRanking
import io.valroot.ui.model.ModelMarketView
import kotlin.time.Clock

/** Presentation-only discovery; the view changing does not enable a provider or start a network request. */
@Composable
internal fun MarketWorkspace(
    app: PortfolioApplication,
    host: PlatformActions,
    overview: MarketOverview?,
    data: PortfolioSnapshot,
    favorites: Set<AssetId>,
    wide: Boolean,
    favoritesFilter: MutableState<String?>,
    view: MutableState<ModelMarketView>,
    ranking: MutableState<ModelMarketRanking>,
    query: String,
    onQuery: (String) -> Unit,
    focusRequested: Boolean,
    onFocusHandled: () -> Unit,
    onFindCoin: () -> Unit,
    onFavorite: (AssetId) -> Unit,
    onOpen: (AssetValuation) -> Unit,
    onLoadMarkets: () -> Unit,
    favoritesOnly: Boolean = false,
) {
    // Do not re-project the ranking lists, prices and sparklines on every typed search character.
    val now = Clock.System.now().toEpochMilliseconds()
    val market =
        remember(overview, data.marketCoins, data.valuations, favorites, now / 1000) {
            marketMainState(overview, data.marketCoins, favorites, now, data.valuations)
        }
    var heatmapOpen by rememberSaveable { mutableStateOf(false) }
    ModelMain(
        state = market,
        wide = wide,
        favoritesFilterState = favoritesFilter,
        marketViewState = view,
        marketRankingState = ranking,
        searching = query.isNotBlank(),
        search = {
            MarketCoinSearch(
                app,
                host,
                overview,
                data,
                favorites,
                onFavorite,
                onOpen,
                query,
                onQuery,
                focusRequested,
                onFocusHandled,
            )
        },
        onFindCoin = onFindCoin,
        favoritesOnly = favoritesOnly,
        extraDiscover = {
            val feed = overview?.markets?.takeIf { overview.consent }
            if (feed != null && overview != null) {
                TextButton(onClick = { heatmapOpen = !heatmapOpen }, modifier = Modifier.testTag("market-toggle-heatmap")) {
                    Text(if (heatmapOpen) "Hide heatmap" else "Market heatmap")
                }
                if (heatmapOpen) {
                    val holdings =
                        remember(data.valuations) {
                            data.valuations.filter { it.amount.atomicUnits.sign != 0 }.mapTo(mutableSetOf()) { it.asset }
                        }
                    MarketHeatmap(feed.items, overview.assetKeys, favorites, holdings) { coin ->
                        val held = data.valuations.find { it.asset == coin.key }
                        onOpen(held ?: coin.listing.detailValuation(coin.key, overview.currency, feed.observedAtMillis, now))
                    }
                }
            }
        },
    ) { action ->
        when (action) {
            is ModelMainAction.ToggleFavorite -> onFavorite(AssetId(action.identity.id))
            ModelMainAction.LoadMarkets -> onLoadMarkets()
            is ModelMainAction.OpenCoin -> {
                val key = AssetId(action.identity.id)
                val owned = data.valuations.find { it.asset == key }
                val saved = data.marketCoins.find { it.asset == key }
                val openTime = Clock.System.now().toEpochMilliseconds()
                val asset =
                    owned ?: saved?.detailValuation() ?: overview?.let { snapshot ->
                        snapshot.markets?.let { feed ->
                            feed.items
                                .find { snapshot.assetKeys[it.coinId] == key }
                                ?.detailValuation(key, snapshot.currency, feed.observedAtMillis, openTime)
                        } ?: snapshot.trending?.let { feed ->
                            feed.items
                                .find { snapshot.assetKeys[it.coinId] == key }
                                ?.detailValuation(key, snapshot.currency, feed.observedAtMillis, openTime)
                        }
                    }
                asset?.let(onOpen)
            }
        }
    }
}
