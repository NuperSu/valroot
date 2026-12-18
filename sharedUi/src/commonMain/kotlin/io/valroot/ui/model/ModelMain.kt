package io.valroot.ui.model

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.MinimumTouchTarget

data class ModelMarketCoin(
    val identity: ModelCoinIdentity,
    val price: String,
    val change: String,
    val sparkline: List<Float?> = emptyList(),
    val smoothChart: Boolean = false,
    val favorite: Boolean = false,
    val chain: String? = null,
    val priceStatus: String? = null,
)

data class ModelMainState(
    val topCoins: List<ModelMarketCoin> = emptyList(),
    val favorites: List<ModelMarketCoin> = emptyList(),
    val trending: List<ModelMarketCoin> = emptyList(),
    val gainers: List<ModelMarketCoin> = emptyList(),
    val losers: List<ModelMarketCoin> = emptyList(),
    val topCoinsTitle: String = "Top Coins",
    val topCoinsEyebrow: String = "CRYPTO MARKET",
    val topCoinsEmptyMessage: String = "Unavailable",
    val favoritesEmptyMessage: String = "Unavailable",
    val trendingEmptyMessage: String = "Unavailable",
    val gainersEmptyMessage: String = "Unavailable",
    val losersEmptyMessage: String = "Unavailable",
    val canToggleFavorites: Boolean = false,
    /** Names the ranked universe and window behind Top Gainers and Top Losers. */
    val moversEyebrow: String? = null,
    /** Feed freshness, failures and attribution, shown under the sections. */
    val status: String? = null,
    /** Label of the button that turns market data on; null when it is already on. */
    val loadAction: String? = null,
    val showLiveSections: Boolean = true,
    val compactTopCoins: Boolean = false,
    val reading: Boolean = false,
)

sealed interface ModelMainAction {
    data class OpenCoin(
        val identity: ModelCoinIdentity,
    ) : ModelMainAction

    data class ToggleFavorite(
        val identity: ModelCoinIdentity,
    ) : ModelMainAction

    data object LoadMarkets : ModelMainAction
}

enum class ModelMarketView(
    val label: String,
) {
    DISCOVER("Discover"),
    FAVORITES("Favorites"),
}

enum class ModelMarketRanking(
    val label: String,
    val tag: String,
) {
    TOP("Top", "top"),
    TRENDING("Trending", "trending"),
    GAINERS("Gainers", "gainers"),
    LOSERS("Losers", "losers"),
}

@Composable
fun ModelMain(
    state: ModelMainState,
    wide: Boolean,
    favoritesFilterState: MutableState<String?> = rememberSaveable { mutableStateOf<String?>(null) },
    marketViewState: MutableState<ModelMarketView> = rememberSaveable { mutableStateOf(ModelMarketView.DISCOVER) },
    marketRankingState: MutableState<ModelMarketRanking> = rememberSaveable { mutableStateOf(ModelMarketRanking.TOP) },
    searching: Boolean = false,
    search: @Composable () -> Unit = {},
    onFindCoin: () -> Unit = {},
    extraDiscover: (@Composable () -> Unit)? = null,
    favoritesOnly: Boolean = false,
    onAction: (ModelMainAction) -> Unit,
) {
    var view by marketViewState
    var ranking by marketRankingState
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!favoritesOnly) {
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup().testTag("market-views"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ModelMarketView.entries.forEach { choice ->
                    MarketChoice(choice.label, choice == view, "market-view-${choice.name.lowercase()}") { view = choice }
                }
            }
        }
        if (favoritesOnly || view == ModelMarketView.FAVORITES) {
            if (state.favorites.isEmpty()) {
                MarketCard(gap = 8) {
                    Text("No favorites yet", style = MaterialTheme.typography.titleMedium)
                    Text(state.favoritesEmptyMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(
                        onClick = {
                            view = ModelMarketView.DISCOVER
                            onFindCoin()
                        },
                        modifier = Modifier.testTag("market-favorites-browse"),
                    ) { Text("Find a coin") }
                }
            } else {
                MarketFavorites(state, favoritesFilterState, wide, onAction)
            }
        } else {
            search()
            if (!searching) {
                extraDiscover?.invoke()
                state.status?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("market-status"),
                    )
                }
                if (state.showLiveSections) {
                    FlowRow(
                        Modifier.fillMaxWidth().selectableGroup().testTag("market-rankings"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ModelMarketRanking.entries.forEach { choice ->
                            MarketChoice(choice.label, ranking == choice, "market-ranking-${choice.tag}") { ranking = choice }
                        }
                    }
                }
                val selected = if (state.showLiveSections) ranking else ModelMarketRanking.TOP
                if (state.showLiveSections || state.topCoins.isNotEmpty()) {
                    val (title, note) =
                        when (selected) {
                            ModelMarketRanking.TOP -> state.topCoinsTitle to state.topCoinsEyebrow
                            ModelMarketRanking.TRENDING -> "Trending coins" to "CoinGecko search trends"
                            ModelMarketRanking.GAINERS -> "Top Gainers" to state.moversEyebrow
                            ModelMarketRanking.LOSERS -> "Top Losers" to state.moversEyebrow
                        }
                    val (coins, emptyMessage) =
                        when (selected) {
                            ModelMarketRanking.TOP -> state.topCoins to state.topCoinsEmptyMessage
                            ModelMarketRanking.TRENDING -> state.trending to state.trendingEmptyMessage
                            ModelMarketRanking.GAINERS -> state.gainers to state.gainersEmptyMessage
                            ModelMarketRanking.LOSERS -> state.losers to state.losersEmptyMessage
                        }
                    MarketSection(title, note) {
                        MarketCoinList(
                            coins,
                            emptyMessage,
                            onAction,
                            state.canToggleFavorites,
                            selected.tag,
                            wide,
                        )
                    }
                }
                if (state.reading && state.topCoins.isEmpty()) {
                    Text("Opening saved market data…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            state.loadAction?.let { label ->
                MarketCard(gap = 8) {
                    Text("Market data is off", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Search holdings and saved prices, or allow external market data for rankings and the wider coin catalog.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { onAction(ModelMainAction.LoadMarkets) },
                        modifier = Modifier.testTag("market-load"),
                    ) { Text(label) }
                }
            }
        }
    }
}

@Composable
private fun MarketChoice(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) c.surfaceVariant else c.background)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) c.onSurface else c.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun MarketFavorites(
    state: ModelMainState,
    filterState: MutableState<String?>,
    wide: Boolean,
    onAction: (ModelMainAction) -> Unit,
) {
    var query by filterState
    val input = query
    val text = input.orEmpty().trim()
    val favorites = state.favorites
    val visible =
        if (text.isEmpty()) {
            favorites
        } else {
            favorites.filter { coin ->
                coin.identity.ticker.contains(text, ignoreCase = true) ||
                    coin.identity.name.contains(text, ignoreCase = true) ||
                    coin.chain?.contains(text, ignoreCase = true) == true
            }
        }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val count =
            when {
                text.isNotEmpty() -> "${visible.size} of ${favorites.size} shown"
                favorites.size == 1 -> "1 coin"
                else -> "${favorites.size} coins"
            }
        Text(count, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(
            onClick = { query = if (query == null) "" else null },
            modifier = Modifier.testTag("market-favorites-filter-toggle"),
        ) {
            Text(if (input != null) "Hide filter" else "Filter favorites")
        }
    }
    if (input != null) {
        OutlinedTextField(
            value = input,
            onValueChange = { query = it },
            label = { Text("Name, symbol or network") },
            singleLine = true,
            trailingIcon = {
                if (input.isNotEmpty()) {
                    TextButton(onClick = { query = "" }, modifier = Modifier.testTag("market-favorites-filter-clear")) {
                        Text("Clear")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("market-favorites-filter"),
        )
    }
    MarketCoinList(visible, "No favorites match this filter.", onAction, state.canToggleFavorites, "favorites", wide)
}

@Composable
private fun FavoriteStar(
    coin: ModelMarketCoin,
    onAction: (ModelMainAction) -> Unit,
) {
    val name = coin.identity.name
    IconButton(
        onClick = { onAction(ModelMainAction.ToggleFavorite(coin.identity)) },
        modifier =
            Modifier
                .size(MinimumTouchTarget)
                .testTag("favorite-${coin.identity.id}")
                .semantics {
                    contentDescription = "Favorite $name"
                    stateDescription = if (coin.favorite) "Favorite" else "Not favorite"
                },
    ) {
        Text(
            if (coin.favorite) "★" else "☆",
            modifier = Modifier.clearAndSetSemantics {},
            fontSize = 24.sp,
            color = if (coin.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
internal fun MarketSection(
    title: String,
    eyebrow: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MarketHeading(title, eyebrow)
        content()
    }
}

@Composable
internal fun MarketCard(
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surface,
    gap: Int = 14,
    padding: Int = 16,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(color)
            .padding(padding.dp),
        verticalArrangement = Arrangement.spacedBy(gap.dp),
        content = content,
    )
}

@Composable
internal fun MarketHeading(
    title: String,
    eyebrow: String? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        if (eyebrow !=
            null
        ) {
            Text(eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 27.sp,
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
private fun MarketChange(value: String) {
    val c = MaterialTheme.colorScheme
    val tint =
        when {
            value.startsWith("−") || value.startsWith("-") -> c.error
            value.startsWith("+") -> c.primary
            else -> c.onSurfaceVariant
        }
    Text(value.ifBlank { "—" }, color = tint, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun MarketCoinList(
    coins: List<ModelMarketCoin>,
    emptyMessage: String,
    onAction: (ModelMainAction) -> Unit,
    canToggleFavorites: Boolean,
    section: String,
    wide: Boolean,
) {
    if (coins.isEmpty()) {
        Text(
            emptyMessage,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        return
    }
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // State and price stay below identity on small phones or with large system text.
        val stacked = maxWidth < 345.dp * fontScale
        val hasChanges = coins.any { it.change.isNotBlank() && it.change != "—" }
        val table = wide && maxWidth >= 610.dp * fontScale
        val showTrend = table && coins.any { it.sparkline.isNotEmpty() }
        val priceWidth = 136.dp * fontScale
        val changeWidth = 90.dp * fontScale
        val trendWidth = 110.dp
        val starWidth = MinimumTouchTarget
        val compactQuoteWidth = maxWidth * .46f
        Column {
            if (table) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) { MarketColumnLabel("Asset") }
                    MarketColumnLabel("Unit price", Modifier.width(priceWidth), TextAlign.End)
                    if (hasChanges) MarketColumnLabel("24h change", Modifier.width(changeWidth), TextAlign.End)
                    if (showTrend) MarketColumnLabel("24h trend", Modifier.width(trendWidth), TextAlign.End)
                    if (canToggleFavorites) MarketColumnLabel("Star", Modifier.width(starWidth), TextAlign.Center)
                }
                HorizontalDivider(color = c.outlineVariant)
            }
            coins.forEachIndexed { index, coin ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onAction(ModelMainAction.OpenCoin(coin.identity)) }
                        .testTag("market-$section-${coin.identity.id}")
                        .padding(vertical = 8.dp),
                    verticalAlignment = if (stacked) Alignment.Top else Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ModelCoinLogo(coin.identity)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            coin.identity.ticker,
                            modifier = Modifier.fillMaxWidth(),
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            coin.chain?.let { "${coin.identity.name} · $it" } ?: coin.identity.name,
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.onSurfaceVariant,
                            maxLines = if (stacked) 2 else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (stacked) MarketCoinQuote(coin, Modifier.padding(top = 2.dp), start = true)
                    }
                    if (!stacked) {
                        MarketCoinQuote(
                            coin,
                            if (table) Modifier.width(priceWidth) else Modifier.widthIn(max = compactQuoteWidth),
                            includeChange = !table,
                        )
                    }
                    if (table && hasChanges) {
                        Column(Modifier.width(changeWidth), horizontalAlignment = Alignment.End) { MarketChange(coin.change) }
                    }
                    if (showTrend) {
                        val tint = if (coin.change.startsWith("-") || coin.change.startsWith("−")) c.error else c.primary
                        MarketChart(
                            coin.sparkline,
                            Modifier.width(trendWidth).height(30.dp),
                            tint,
                            labels = false,
                            smooth = coin.smoothChart,
                        )
                    }
                    if (canToggleFavorites) FavoriteStar(coin, onAction)
                }
                if (index < coins.lastIndex) HorizontalDivider(color = c.outlineVariant, thickness = .5.dp)
            }
        }
    }
}

@Composable
private fun MarketColumnLabel(
    text: String,
    modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Start,
) {
    Text(
        text,
        modifier,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
        textAlign = align,
    )
}

@Composable
private fun MarketCoinQuote(
    coin: ModelMarketCoin,
    modifier: Modifier,
    start: Boolean = false,
    includeChange: Boolean = true,
) {
    Column(
        modifier,
        horizontalAlignment = if (start) Alignment.Start else Alignment.End,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            coin.price,
            modifier = if (start) Modifier.fillMaxWidth() else Modifier,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = if (start) TextAlign.Start else TextAlign.End,
        )
        coin.priceStatus?.let {
            MarketColumnLabel(
                it,
                modifier = if (start) Modifier.fillMaxWidth() else Modifier,
                align = if (start) TextAlign.Start else TextAlign.End,
            )
        }
        if (includeChange && coin.change.isNotBlank() && coin.change != "—") MarketChange(coin.change)
    }
}
