package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Product workflows replace the workspace. Standalone previews can still use their original dialog containers. */
internal val LocalForegroundWorkflow = compositionLocalOf { false }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun WorkflowScreen(
    title: String,
    onBack: () -> Unit,
    busy: Boolean = false,
    backLabel: String = "Back",
    titleTag: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler { if (!busy) onBack() }
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier =
            Modifier.fillMaxSize().imePadding().testTag("workflow-screen").onPreviewKeyEvent {
                if (it.key != Key.Escape) {
                    false
                } else {
                    if (it.type == KeyEventType.KeyUp && !busy) onBack()
                    true
                }
            },
    ) {
        Box(contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        Modifier.weight(1f).semantics { heading() }.then(titleTag?.let { Modifier.testTag(it) } ?: Modifier),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    TextButton(onClick = onBack, enabled = !busy) { Text(backLabel) }
                }
                HorizontalDivider()
                content()
            }
        }
    }
}
