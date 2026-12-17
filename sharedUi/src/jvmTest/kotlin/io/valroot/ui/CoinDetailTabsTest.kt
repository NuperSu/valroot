package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.valroot.ui.model.CoinDetailTabs
import io.valroot.ui.model.ModelCoinTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CoinDetailTabsTest {
    @Test
    fun labelsStayVisibleAndTargetsStayReachableAtCompactAndLargeText() {
        for ((width, fontScale, wide) in listOf(
            Triple(360, 1f, false),
            Triple(360, 1.5f, false),
            Triple(390, 1.5f, false),
            Triple(320, 2f, false),
            Triple(1100, 1f, true),
        )) {
            runDesktopComposeUiTest(width = width, height = 600) {
                val selected = mutableStateOf(ModelCoinTab.GENERAL)
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                        ValrootTheme(AppearanceTheme.DARK) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                CoinDetailTabs(selected.value) { selected.value = it }
                            }
                        }
                    }
                }
                onNodeWithTag("coin-detail-tabs").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                val topEdges = mutableSetOf<Dp>()
                for (tab in ModelCoinTab.entries) {
                    val control = onNodeWithTag("detail-${tab.testName}")
                    control.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                    val bounds = control.getBoundsInRoot()
                    assertTrue(bounds.left >= 16.dp && bounds.right <= (width - 16).dp, "Clipped tab at $width dp: ${tab.label}")
                    assertTrue(bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp, "Undersized tab: ${tab.label}")
                    topEdges += bounds.top
                    val layouts = mutableListOf<TextLayoutResult>()
                    onNodeWithText(tab.label, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                        it(layouts)
                    }
                    val layout = layouts.single()
                    val context = "${tab.label} at ${width}dp / $fontScale×"
                    assertEquals(1, layout.lineCount, "Wrapped tab label: $context")
                    assertEquals(tab.label.length, layout.getLineEnd(0, visibleEnd = true), "Truncated tab label: $context")
                    // The paragraph may be as wide as its constraint even when the text node shrink-wraps.
                    // Check the visible line's bounds, allowing one pixel for rounding.
                    assertTrue(
                        layout.getLineLeft(0) >= -1f &&
                            layout.getLineRight(0) <= layout.size.width + 1f &&
                            layout.getLineBottom(0) <= layout.size.height + 1f,
                        "Clipped tab label: $context",
                    )
                }
                assertEquals(wide, topEdges.size == 1)
                val general = onNodeWithTag("detail-General")
                val transactions = onNodeWithTag("detail-Transactions")
                val alerts = onNodeWithTag("detail-Alerts")
                val book = onNodeWithTag("detail-Order book")
                general.assertIsSelected().performSemanticsAction(SemanticsActions.RequestFocus)
                for ((current, next) in listOf(general to transactions, transactions to alerts, alerts to book)) {
                    current.assertIsFocused().performKeyInput {
                        keyDown(Key.Tab)
                        keyUp(Key.Tab)
                    }
                    next.assertIsFocused()
                }
                book.performKeyInput {
                    keyDown(Key.Enter)
                    keyUp(Key.Enter)
                }
                book.assertIsSelected()
                general.assertIsNotSelected()
                alerts.performTouchInput { click() }
                alerts.assertIsSelected()
                book.assertIsNotSelected()
            }
        }
    }
}
