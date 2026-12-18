package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.valroot.core.market.MarketListing
import io.valroot.core.model.AssetId
import kotlin.math.abs

internal enum class HeatmapScope(
    val label: String,
) {
    MARKET("Market"),
    FAVORITES("Favorites"),
    HOLDINGS("Holdings"),
}

internal enum class HeatmapWindow(
    val label: String,
) {
    HOUR("1h"),
    DAY("24h"),
    WEEK("7d"),
    ;

    fun change(row: MarketListing): Double? =
        when (this) {
            HOUR -> row.change1h
            DAY -> row.change24h
            WEEK -> row.change7d
        }?.takeIf(Double::isFinite)
}

internal data class HeatmapCoin(
    val key: AssetId,
    val listing: MarketListing,
    val cap: Double,
)

internal data class HeatmapBox(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
)

/** Match known provider coin IDs, never tickers (which can coincide across unrelated tokens). */
internal fun heatmapKey(
    asset: AssetId,
    links: Map<AssetId, String>,
    keys: Map<String, AssetId>,
): AssetId = links[asset]?.let(keys::get) ?: asset

internal fun heatmapCoins(
    listings: List<MarketListing>,
    keys: Map<String, AssetId>,
    allowed: Set<AssetId>?,
): List<HeatmapCoin> =
    listings
        .mapNotNull { listing ->
            val asset = keys[listing.coinId] ?: return@mapNotNull null
            if (allowed != null && asset !in allowed) return@mapNotNull null
            val cap =
                listing.marketCap
                    ?.toString()
                    ?.toDoubleOrNull()
                    ?.takeIf { it > 0.0 && it.isFinite() } ?: return@mapNotNull null
            HeatmapCoin(asset, listing, cap)
        }.sortedWith(compareByDescending<HeatmapCoin> { it.cap }.thenBy { it.listing.coinId })
        .distinctBy { it.key }
        .take(18)

/** Recursively bisect using market cap on the longer axis. No minimum-area inflation. */
internal fun heatmapLayout(
    coins: List<HeatmapCoin>,
    aspectRatio: Double,
): List<HeatmapBox> {
    if (coins.isEmpty() || !aspectRatio.isFinite() || aspectRatio <= 0.0) return emptyList()
    val scale = coins.maxOf { it.cap }
    val result = mutableListOf<HeatmapBox>()

    fun layout(
        from: Int,
        to: Int,
        box: HeatmapBox,
    ) {
        if (to - from == 1) {
            result += box
            return
        }
        val total = (from until to).sumOf { coins[it].cap / scale }
        var cut = from + 1
        var left = coins[from].cap / scale
        while (cut + 1 < to) {
            val next = left + coins[cut].cap / scale
            if (abs(total / 2 - next) >= abs(total / 2 - left)) break
            left = next
            cut++
        }
        val fraction = left / total
        if (box.width * aspectRatio >= box.height) {
            val width = box.width * fraction
            layout(from, cut, box.copy(width = width))
            layout(cut, to, box.copy(left = box.left + width, width = box.width - width))
        } else {
            val height = box.height * fraction
            layout(from, cut, box.copy(height = height))
            layout(cut, to, box.copy(top = box.top + height, height = box.height - height))
        }
    }
    layout(0, coins.size, HeatmapBox(0.0, 0.0, 1.0, 1.0))
    return result
}

@Composable
internal fun MarketHeatmap(
    listings: List<MarketListing>,
    keys: Map<String, AssetId>,
    favorites: Set<AssetId>,
    holdings: Set<AssetId>,
    onAsset: (HeatmapCoin) -> Unit,
) {
    var scope by rememberSaveable { mutableStateOf(HeatmapScope.MARKET) }
    var range by rememberSaveable { mutableStateOf(HeatmapWindow.DAY) }
    var list by rememberSaveable { mutableStateOf(false) }
    val fitLargeText = LocalDensity.current.fontScale >= 1.5f
    val c = MaterialTheme.colorScheme
    val allowed =
        when (scope) {
            HeatmapScope.MARKET -> null
            HeatmapScope.FAVORITES -> favorites
            HeatmapScope.HOLDINGS -> holdings
        }
    val coins = remember(listings, keys, allowed) { heatmapCoins(listings, keys, allowed) }
    Column(Modifier.fillMaxWidth().testTag("market-heatmap"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HeatmapScope.entries.forEach { choice ->
                FilterChip(scope == choice, { scope = choice }, { Text(choice.label) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HeatmapWindow.entries.forEach { choice ->
                FilterChip(range == choice, { range = choice }, { Text(choice.label) })
            }
            if (!fitLargeText) TextButton(onClick = { list = !list }) { Text(if (list) "Show map" else "Show list") }
        }
        Text(
            "Top matches in the saved CoinGecko top 250. Area is market cap. Color is ${range.label} change; grey means unknown.",
            color = c.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        when {
            coins.isEmpty() -> Text("No matching coins with a saved market cap.", color = c.onSurfaceVariant)
            list || fitLargeText ->
                coins.forEach { coin ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                role = Role.Button,
                            ) { onAsset(coin) }
                            .padding(vertical = 14.dp, horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(coin.listing.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text(percentChange(range.change(coin.listing)), style = MaterialTheme.typography.bodyMedium.tabular)
                    }
                }
            else ->
                BoxWithConstraints(Modifier.fillMaxWidth().height(290.dp)) {
                    val width = maxWidth
                    val height = maxHeight
                    val boxes = remember(coins, width, height) { heatmapLayout(coins, (width / height).toDouble()) }
                    coins.zip(boxes).forEach { (coin, box) ->
                        val w = width * box.width.toFloat()
                        val h = height * box.height.toFloat()
                        if (w < 1.dp || h < 1.dp) return@forEach
                        val change = range.change(coin.listing)
                        val tint =
                            if (change == null || change == 0.0) {
                                c.surfaceContainer
                            } else {
                                lerp(
                                    c.surfaceContainer,
                                    if (change >
                                        0
                                    ) {
                                        c.primary
                                    } else {
                                        c.error
                                    },
                                    (abs(change) / 20).toFloat().coerceIn(.16f, .52f),
                                )
                            }
                        // Tiny areas are visual only; the list gives every coin a readable, full-size target.
                        val canLabel = w >= 50.dp && h >= 44.dp
                        Box(
                            Modifier
                                .offset(width * box.left.toFloat(), height * box.top.toFloat())
                                .size(w, h)
                                .padding(.5.dp)
                                .clip(ValrootShape.control)
                                .background(tint)
                                .then(if (canLabel) Modifier.clickable(role = Role.Button) { onAsset(coin) } else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (canLabel) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        coin.listing.symbol,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(percentChange(change), maxLines = 1, style = MaterialTheme.typography.labelSmall.tabular)
                                }
                            }
                        }
                    }
                }
        }
    }
}
