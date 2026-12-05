package io.valroot.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.valroot.ui.model.ModelScrollRow
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ScrollRowTest {
    /** On a wide window the row offers arrows toward whatever is out of view, so a mouse can reach every card. */
    @Test fun arrowsAppearTowardContentOutOfView() {
        runDesktopComposeUiTest(width = 400, height = 200) {
            setContent {
                ModelScrollRow(arrows = true, tag = "row") {
                    repeat(10) { Box(Modifier.size(100.dp)) { Text("card $it") } }
                }
            }
            onNodeWithTag("row-back").assertDoesNotExist()
            onNodeWithTag("row-forward").performClick()
            waitForIdle()
            onNodeWithTag("row-back").assertExists()
        }
    }

    @Test fun narrowRowsHaveNoArrows() {
        runDesktopComposeUiTest(width = 400, height = 200) {
            setContent {
                ModelScrollRow(arrows = false, tag = "row") {
                    repeat(10) { Box(Modifier.size(100.dp)) { Text("card $it") } }
                }
            }
            onNodeWithTag("row-forward").assertDoesNotExist()
        }
    }
}
