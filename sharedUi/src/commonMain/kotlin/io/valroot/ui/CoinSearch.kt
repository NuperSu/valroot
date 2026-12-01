package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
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

/**
 * Searches every coin in CoinGecko's catalog cached on the device, by symbol or name. A result opens the coin's page
 * (its market entry is fetched when no list holds it) and its star adds or removes it from Favorites. A coin outside the
 * market lists is linked for prices when it becomes a favorite, so Favorites keeps its price.
 */
@Composable
internal fun CoinSearchDialog(
    app: io.valroot.core.application.PortfolioApplication,
    host: PlatformActions,
    overview: MarketOverview?,
    data: PortfolioSnapshot,
    favorites: Set<AssetId>,
    onFavorite: (AssetId) -> Unit,
    onOpen: (AssetValuation) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<CoinSearchResult>()) }
    var searched by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val consent = overview?.consent == true
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.isEmpty()) {
            results = emptyList()
            searched = false
            return@LaunchedEffect
        }
        delay(150)
        val held = data.valuations.map { it.asset }.toSet()
        results =
            host
                .loadOrNull {
                    val ranks =
                        overview
                            ?.markets
                            ?.items
                            .orEmpty()
                            .associate { it.coinId to it.rank }
                    app.market.searchCoins(text, 50).map { coin ->
                        // The asset Main shows the coin as, else one held, else any linked to it.
                        val linked = app.assets.forCoin(coin.coinId)
                        val asset = overview?.assetKeys?.get(coin.coinId) ?: linked.firstOrNull { it in held } ?: linked.firstOrNull()
                        CoinSearchResult(coin, asset, ranks[coin.coinId])
                    }
                }.orEmpty()
        searched = true
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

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
        opening = coinId
        message = null
        host.fetchMarketCoin(coinId) { lookup ->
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
            }
        }
    }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.testTag("coin-search")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Search coins", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Close") }
                }
                OutlinedTextField(
                    query,
                    { query = it },
                    label = { Text("Name or symbol") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("coin-search-field"),
                )
                val status =
                    message ?: when {
                        opening != null -> "Loading…"
                        !consent -> "Turn on market data on Main to search every CoinGecko coin."
                        searched && results.isEmpty() -> "No coin matches."
                        else -> null
                    }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                    items(results, key = { it.coin.coinId }) { result ->
                        val favorite = result.asset != null && result.asset in favorites
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button, enabled = opening == null) { open(result) }
                                .padding(vertical = 8.dp)
                                .testTag("coin-result-${result.coin.coinId}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(result.coin.symbol.uppercase(), fontWeight = FontWeight.SemiBold)
                                Text(
                                    listOfNotNull(result.coin.name, result.rank?.let { "#$it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { toggle(result) },
                                modifier =
                                    Modifier.semantics {
                                        val name = result.coin.name
                                        contentDescription = if (favorite) "Remove $name from Favorites" else "Add $name to Favorites"
                                    },
                            ) { Text(if (favorite) "★" else "☆", fontSize = 22.sp) }
                        }
                    }
                }
            }
        }
    }
}
