package io.valroot.ui.model

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The theme's [press] indication plus a [ring] outline while the element has keyboard focus, so Tab navigation shows
 * where it is; the default focus overlay is too faint on dark surfaces.
 */
internal class FocusRingIndication(
    private val press: IndicationNodeFactory,
    private val ring: Color,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = FocusRingNode(interactionSource, press, ring)

    override fun equals(other: Any?): Boolean = other is FocusRingIndication && other.press == press && other.ring == ring

    override fun hashCode(): Int = 31 * press.hashCode() + ring.hashCode()
}

private class FocusRingNode(
    private val source: InteractionSource,
    press: IndicationNodeFactory,
    private val ring: Color,
) : DelegatingNode(),
    DrawModifierNode {
    private var focuses = 0

    init {
        delegate(press.create(source))
    }

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focuses++
                    is FocusInteraction.Unfocus -> focuses = (focuses - 1).coerceAtLeast(0)
                    else -> return@collect
                }
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (focuses > 0) {
            val width = 2.dp.toPx()
            drawRect(
                ring,
                topLeft =
                    androidx.compose.ui.geometry
                        .Offset(width / 2, width / 2),
                size =
                    size.copy(
                        size.width - width,
                        size.height - width,
                    ),
                style = Stroke(width),
            )
        }
    }
}
