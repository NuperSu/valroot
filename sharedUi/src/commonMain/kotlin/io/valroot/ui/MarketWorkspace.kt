package io.valroot.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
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
) {
    // Do not re-project the ranking lists, prices and sparklines on every typed search character.
    val now = Clock.System.now().toEpochMilliseconds()
    val market =
        remember(overview, data.marketCoins, data.valuations, favorites, now / 1000) {
            marketMainState(overview, data.marketCoins, favorites, now, data.valuations)
        }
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
