package io.valroot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()

        fun line(
            x: Float,
            y: Float,
            endX: Float,
            endY: Float,
        ) = drawLine(tint, Offset(x * w, y * h), Offset(endX * w, endY * h), stroke, StrokeCap.Round)
        when (name.lowercase()) {
            "main", "home" -> {
                val path =
                    Path().apply {
                        moveTo(.08f * w, .44f * h)
                        lineTo(.5f * w, .08f * h)
                        lineTo(.92f * w, .44f * h)
                        moveTo(.2f * w, .35f * h)
                        lineTo(.2f * w, .92f * h)
                        lineTo(.4f * w, .92f * h)
                        lineTo(.4f * w, .62f * h)
                        lineTo(.6f * w, .62f * h)
                        lineTo(.6f * w, .92f * h)
                        lineTo(.8f * w, .92f * h)
                        lineTo(.8f * w, .35f * h)
                    }
                drawPath(path, tint, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            "wallet", "portfolio" -> {
                drawRoundRect(tint, Offset(.08f * w, .22f * h), Size(.84f * w, .65f * h), CornerRadius(.07f * w), style = Stroke(stroke))
                drawRoundRect(tint, Offset(.58f * w, .43f * h), Size(.35f * w, .25f * h), CornerRadius(.03f * w), style = Stroke(stroke))
                drawCircle(tint, .025f * w, Offset(.69f * w, .55f * h))
                line(.16f, .22f, .7f, .08f)
                line(.7f, .08f, .82f, .22f)
            }
            "insights", "reports" -> {
                drawCircle(tint, .4f * w, Offset(.5f * w, .5f * h), style = Stroke(stroke))
                line(.5f, .1f, .5f, .5f)
                line(.5f, .5f, .84f, .72f)
                line(.5f, .5f, .13f, .66f)
            }
            "menu", "more" -> repeat(3) { line(.12f, .23f + it * .27f, .88f, .23f + it * .27f) }
        }
    }
}

/** Price and metadata carrier for details without a holding; ownership figures are hidden for market-only assets. */
internal fun MarketCoin.detailValuation(): AssetValuation =
    AssetValuation(asset, AtomicAmount(asset, ExactInteger.ZERO), metadata, priceStatus, null, price)
