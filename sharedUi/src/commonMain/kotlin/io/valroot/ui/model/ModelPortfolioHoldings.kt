package io.valroot.ui.model

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.valroot.ui.ValrootColors
import io.valroot.ui.ValrootShape
import io.valroot.ui.ValrootSpacing
import io.valroot.ui.tabular

data class ModelHoldingRow(
    val coin: ModelCoinIdentity,
    val quantityAndPrice: String,
    val value: String,
    val change: String,
    val percentChange: String,
    val tone: ModelChangeTone = ModelChangeTone.NEUTRAL,
    /** Already formatted and masked by the host, where a structured quantity is available. */
    val quantityLabel: String? = null,
    val unitQuote: String? = null,
    val location: String? = null,
)

data class ModelPortfolioHoldingsState(
    val holdings: List<ModelHoldingRow>,
    val sortLabel: String,
    val emptyMessage: String = "No holdings yet",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.ModelPortfolioHoldings(
    state: ModelPortfolioHoldingsState,
    onHolding: (ModelCoinIdentity) -> Unit,
    onSort: () -> Unit,
    onView: () -> Unit,
    viewMenuContent: @Composable () -> Unit = {},
    sortMenuContent: @Composable () -> Unit = {},
    /** Unknown tokens and NFTs held but left out of values; the row opens their review. */
    hiddenCount: Int = 0,
    onHidden: () -> Unit = {},
    /** Holdings without a price folded away while small holdings are hidden; the toggle under the list shows them. */
    unpricedCount: Int = 0,
    unpricedShown: Boolean = false,
    onUnpriced: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(Modifier.fillMaxWidth().testTag("portfolio-holdings"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "Holdings",
                style = type.titleLarge,
                modifier = Modifier.align(Alignment.CenterVertically).padding(end = 4.dp).semantics { heading() },
            )
            Box {
                TextButton(
                    onClick = onSort,
                    modifier = Modifier.testTag("holdings-sort").semantics { contentDescription = "Sort holdings: ${state.sortLabel}" },
                ) { Text("Sort: ${state.sortLabel}") }
                sortMenuContent()
            }
            Box {
                TextButton(
                    onClick = onView,
                    modifier = Modifier.testTag("holdings-view").semantics { contentDescription = "Change holdings view" },
                ) { Text("View options") }
                viewMenuContent()
            }
        }

        if (state.holdings.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Asset / quantity", color = colors.onSurfaceVariant, style = type.labelSmall, modifier = Modifier.weight(1f))
                Text(
                    "Position value / unrealized",
                    color = colors.onSurfaceVariant,
                    style = type.labelSmall,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(.85f),
                )
            }
            HorizontalDivider(color = colors.outlineVariant)
            state.holdings.forEach { holding ->
                key(holding.coin.id) {
                    PortfolioHolding(holding, onHolding)
                    HorizontalDivider(color = colors.outlineVariant)
                }
            }
        } else if (unpricedCount == 0) {
            Text(
                state.emptyMessage,
                color = colors.onSurfaceVariant,
                style = type.bodyMedium,
                modifier = Modifier.padding(vertical = 14.dp),
            )
        }

        if (unpricedCount > 0) {
            TextButton(onClick = onUnpriced, modifier = Modifier.testTag("holdings-unpriced-toggle")) {
                Text(
                    if (unpricedShown) {
                        "Hide holdings without a current price"
                    } else {
                        "Show $unpricedCount holding${if (unpricedCount == 1) "" else "s"} without a current price"
                    },
                )
            }
        }
        if (hiddenCount > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = ValrootSpacing.control)
                    .clip(ValrootShape.selection)
                    .clickable(role = Role.Button, onClickLabel = "Review hidden assets", onClick = onHidden)
                    .padding(horizontal = 4.dp, vertical = 8.dp)
                    .testTag("hidden-assets"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "$hiddenCount hidden tokens and NFTs",
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    style = type.bodySmall,
                )
                Text("Review", color = colors.primary, style = type.labelMedium)
            }
        }
    }
}

@Composable
private fun PortfolioHolding(
    holding: ModelHoldingRow,
    open: (ModelCoinIdentity) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val tint =
        when (holding.tone) {
            ModelChangeTone.POSITIVE -> ValrootColors.current.positive
            ModelChangeTone.NEGATIVE -> colors.error
            ModelChangeTone.NEUTRAL -> colors.onSurfaceVariant
        }
    val amountStyle = type.bodySmall.tabular
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ValrootSpacing.row)
            .clip(ValrootShape.selection)
            .clickable(role = Role.Button, onClickLabel = "Open ${holding.coin.ticker}") { open(holding.coin) }
            .testTag("coin-${holding.coin.ticker}")
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ModelCoinLogo(holding.coin, size = 30)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                holding.coin.ticker,
                color = colors.onSurface,
                style = type.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val detail = holding.quantityLabel ?: holding.quantityAndPrice
            Text(
                detail,
                color = colors.onSurfaceVariant,
                style = amountStyle,
            )
            val quote = holding.unitQuote?.let { if (it == "—") "Unit price unavailable" else "Unit price $it" }
            listOfNotNull(holding.location, quote).takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString(" · "), color = colors.onSurfaceVariant, style = amountStyle)
            }
        }
        Column(Modifier.weight(.85f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                if (holding.value == "—") "Unpriced" else holding.value,
                color = if (holding.value == "—") colors.onSurfaceVariant else colors.onSurface,
                style = type.titleMedium.tabular,
                textAlign = TextAlign.End,
            )
            if (holding.change != "—" || holding.percentChange != "—") {
                Text(
                    listOf(holding.change, holding.percentChange).filterNot { it == "—" }.joinToString(" · "),
                    color = tint,
                    style = amountStyle,
                    textAlign = TextAlign.End,
                )
            } else {
                Text("Gain unavailable", color = colors.onSurfaceVariant, style = amountStyle, textAlign = TextAlign.End)
            }
        }
    }
}
