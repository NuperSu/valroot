package io.valroot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.MarketCoin
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactInteger

@Composable
internal fun RevisedIcon(
    name: String,
    modifier: Modifier,
    tint: Color = Ink,
) {
    // Icons are decorative: each caller pairs them with a text label or a content description on the parent.
    Canvas(modifier.clearAndSetSemantics {}) {
        val stroke = 1.7.dp.toPx()
        if (name.lowercase() in setOf("menu", "more")) {
            repeat(3) {
                val y = (.23f + it * .27f) * size.height
                drawLine(tint, Offset(.12f * size.width, y), Offset(.88f * size.width, y), stroke, StrokeCap.Round)
            }
        }
    }
}

/** Price and metadata carrier for details without a holding; ownership figures are hidden for market-only assets. */
internal fun MarketCoin.detailValuation(): AssetValuation =
    AssetValuation(asset, AtomicAmount(asset, ExactInteger.ZERO), metadata, priceStatus, null, price)
