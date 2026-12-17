package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.market.CoinChoice
import io.valroot.core.model.AssetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A coin search result: the coin, and the asset that stands for it on Main (null until one is linked). */
internal data class CoinSearchResult(
    val coin: CoinChoice,
    val asset: AssetId?,
    val rank: Int?,
)

private data class LocalCoinResult(
    val valuation: AssetValuation,
    val holding: Boolean,
) {
    val asset get() = valuation.asset
    val name get() = valuation.metadata?.name ?: symbol
    val symbol get() = valuation.metadata?.symbol ?: asset.value
}

private fun localCoinResults(
    data: PortfolioSnapshot,
    query: String,
): List<LocalCoinResult> {
    if (query.isEmpty()) return emptyList()
    return (
        data.valuations.map { LocalCoinResult(it, holding = true) } +
            data.marketCoins.map { LocalCoinResult(it.detailValuation(), holding = false) }
    ).distinctBy { it.asset }
        .mapNotNull { local ->
            val score =
                when {
                    local.symbol.equals(query, ignoreCase = true) -> 0
                    local.name.equals(query, ignoreCase = true) || local.asset.value.equals(query, ignoreCase = true) -> 1
                    local.symbol.startsWith(query, ignoreCase = true) || local.name.startsWith(query, ignoreCase = true) -> 2
                    local.symbol.contains(query, ignoreCase = true) || local.name.contains(query, ignoreCase = true) -> 3
                    else -> return@mapNotNull null
                }
            local to score
        }.sortedWith(compareBy({ it.second }, { !it.first.holding }, { it.first.name.lowercase() }))
        .take(30)
        .map { it.first }
}

@Composable
internal fun MarketCoinSearch(
    app: io.valroot.core.application.PortfolioApplication,
    host: PlatformActions,
    overview: MarketOverview?,
    data: PortfolioSnapshot,
    favorites: Set<AssetId>,
    onFavorite: (AssetId) -> Unit,
    onOpen: (AssetValuation) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    focusRequested: Boolean,
    onFocusHandled: () -> Unit,
) {
    var results by remember { mutableStateOf(emptyList<CoinSearchResult>()) }
    var catalogStatus by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf<Any?>(null) }
    var linking by remember { mutableStateOf(emptySet<String>()) }
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val consent = overview?.consent == true
    val text = query.trim()
    val local = remember(data, text) { localCoinResults(data, text) }
    var visible by remember(text) { mutableStateOf(12) }
    DisposableEffect(text, consent) {
        // Discard a details response after changing the query or leaving this screen.
        onDispose { opening = null }
    }
    LaunchedEffect(text, consent, local, data.valuations, overview?.assetKeys) {
        results = emptyList()
        catalogStatus = null
        message = null
        if (text.isEmpty() || !consent) return@LaunchedEffect
        delay(150)
        val held = data.valuations.mapTo(mutableSetOf()) { it.asset }
        val shownLocally = local.mapTo(mutableSetOf()) { it.asset }
        val catalog =
            host.loadOrNull {
                val ranks =
                    overview.markets
                        ?.items
                        .orEmpty()
                        .associate { it.coinId to it.rank }
                app.market.searchCoins(text, 50).mapNotNull { coin ->
                    val linked = app.assets.forCoin(coin.coinId)
                    val listed = overview.assetKeys[coin.coinId]
                    if (listed in shownLocally || linked.any { it in shownLocally }) return@mapNotNull null
                    val asset = listed ?: linked.firstOrNull { it in held } ?: linked.firstOrNull()
                    CoinSearchResult(coin, asset, ranks[coin.coinId])
                }
            }
        results = catalog.orEmpty()
        catalogStatus =
            when {
                catalog == null -> "The saved market catalog could not be searched."
                catalog.isEmpty() && local.isEmpty() -> "No catalog matches."
                catalog.isEmpty() -> "No additional matches."
                else -> null
            }
    }
    LaunchedEffect(focusRequested) {
        if (focusRequested) {
            if (focus.requestFocus()) keyboard?.show()
            onFocusHandled()
        }
    }

    fun open(result: CoinSearchResult) {
        val coinId = result.coin.coinId
        val key = result.asset ?: AssetId("coingecko:$coinId")
        val now =
            kotlin.time.Clock.System
                .now()
                .toEpochMilliseconds()
        // A coin held, saved or in a market list opens at once, as from Main.
        val held = data.valuations.find { it.asset == key }
        val saved = data.marketCoins.find { it.asset == key }?.detailValuation()
        val listing = overview?.markets?.items?.find { it.coinId == coinId }
        val known =
            held ?: saved
                ?: listing?.detailValuation(key, overview.currency, overview.markets!!.observedAtMillis, now)
        if (known != null) {
            onOpen(known)
            return
        }
        val request = Any()
        opening = request
        message = null
        host.fetchMarketCoin(coinId) { lookup ->
            if (opening !== request) return@fetchMarketCoin
            opening = null
            when (lookup) {
                is CoinLookup.Found ->
                    onOpen(
                        lookup.listing.detailValuation(
                            key,
                            overview?.currency ?: data.currency,
                            lookup.observedAtMillis,
                            kotlin.time.Clock.System
                                .now()
                                .toEpochMilliseconds(),
                        ),
                    )
                is CoinLookup.Failed -> message = lookup.message
            }
        }
    }

    fun toggle(result: CoinSearchResult) {
        val asset = result.asset
        if (asset != null) {
            onFavorite(asset)
            return
        }
        // A coin no list holds is linked for prices first, so Favorites can show it.
        val key = result.coin.coinId
        if (key in linking) return
        linking = linking + key
        scope.launch {
            try {
                val linked = withContext(host.dispatcher) { app.market.coinAsset(result.coin) }
                results = results.map { if (it.coin.coinId == result.coin.coinId) it.copy(asset = linked) else it }
                onFavorite(linked)
                host.refreshAutomaticPrices {}
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Could not add ${result.coin.name} to Favorites."
            } finally {
                linking = linking - key
            }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("coin-search"), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                opening = null
                onQuery(it)
            },
            label = { Text("Search coins") },
            placeholder = { Text("Name or symbol") },
            singleLine = true,
            keyboardOptions = SearchKeyboard,
            trailingIcon =
                if (query.isNotEmpty()) {
                    {
                        TextButton(
                            onClick = {
                                opening = null
                                onQuery("")
                            },
                            modifier = Modifier.testTag("coin-search-clear"),
                        ) { Text("Clear") }
                    }
                } else {
                    null
                },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("coin-search-field"),
        )
        (message ?: "Opening coin…".takeIf { opening != null })?.let { SearchNote(it) }
        if (text.isNotEmpty()) {
            SearchSection("On this device")
            if (local.isEmpty()) SearchNote("No matching holdings or saved prices.")
            local.take(visible).forEach { result ->
                androidx.compose.runtime.key(result.asset) {
                    SearchCoinRow(
                        result.symbol,
                        "${result.name} · ${if (result.holding) "Holding" else "Saved price"}",
                        result.name,
                        result.asset in favorites,
                        Modifier.testTag("coin-local-${result.asset.value}"),
                        opening == null,
                        { onOpen(result.valuation) },
                        { onFavorite(result.asset) },
                    )
                }
            }
            SearchSection("CoinGecko catalog")
            if (!consent) {
                SearchNote("Market data is off. Search on this device still works.")
            } else {
                catalogStatus?.let { SearchNote(it) }
                results.take(visible).forEach { result ->
                    androidx.compose.runtime.key(result.coin.coinId) {
                        SearchCoinRow(
                            result.coin.symbol.uppercase(),
                            listOfNotNull(result.coin.name, result.rank?.let { "#$it" }).joinToString(" · "),
                            result.coin.name,
                            result.asset != null && result.asset in favorites,
                            Modifier.testTag("coin-result-${result.coin.coinId}"),
                            opening == null,
                            { open(result) },
                            { toggle(result) },
                            favoriteEnabled = result.coin.coinId !in linking,
                        )
                    }
                }
            }
            if (local.size > visible || results.size > visible) {
                TextButton(
                    onClick = { visible += 12 },
                    modifier = Modifier.testTag("coin-search-more"),
                ) { Text("Show more results") }
            }
        }
    }
}

@Composable
private fun SearchSection(label: String) {
    Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
}

@Composable
private fun SearchNote(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SearchCoinRow(
    symbol: String,
    description: String,
    name: String,
    favorite: Boolean,
    modifier: Modifier,
    enabled: Boolean,
    onOpen: () -> Unit,
    onFavorite: () -> Unit,
    favoriteEnabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, enabled = enabled, onClick = onOpen).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(symbol, fontWeight = FontWeight.SemiBold)
            SearchNote(description)
        }
        TextButton(
            onClick = onFavorite,
            enabled = favoriteEnabled,
            modifier =
                Modifier.semantics {
                    contentDescription = if (favorite) "Remove $name from Favorites" else "Add $name to Favorites"
                },
        ) { Text(if (favorite) "★" else "☆", fontSize = 22.sp) }
    }
}
