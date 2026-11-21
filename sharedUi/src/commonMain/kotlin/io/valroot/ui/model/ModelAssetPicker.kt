package io.valroot.ui.model

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Chooses the coin of a transaction: the [known] coins matching the typed text first, then the coins [search] finds
 * (every coin CoinGecko lists). Typing waits briefly before searching, so each keystroke does not start a search.
 */
@Composable
internal fun ModelAssetPicker(
    known: List<ModelAssetOption>,
    search: (suspend (String) -> List<ModelAssetOption>)?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<ModelAssetOption>()) }
    var searching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(query) {
        val text = query.trim()
        if (search == null || text.isEmpty()) {
            found = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(SEARCH_DELAY_MILLIS)
        found =
            try {
                failed = false
                search(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
                emptyList()
            }
        searching = false
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val text = query.trim().lowercase()
    val local = known.filter { text.isEmpty() || text in it.ticker.lowercase() || text in it.name.lowercase() }
    val shown = (local + found).distinctBy { it.id }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.testTag("asset-picker")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose a coin", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    query,
                    { query = it },
                    label = { Text("Search by name or symbol") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("asset-search"),
                )
                val status =
                    when {
                        searching -> "Searching…"
                        failed -> "Search is unavailable. Your coins are listed."
                        search != null && text.isNotEmpty() && found.isEmpty() && local.isEmpty() ->
                            "No coin matches. Market data must be on to search every CoinGecko coin."
                        else -> null
                    }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(shown, key = { it.id }) { option ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { onPick(option.id) }
                                .padding(vertical = 10.dp)
                                .testTag("asset-option-${option.id}"),
                        ) {
                            Text(option.ticker, fontWeight = FontWeight.SemiBold)
                            if (option.name != option.ticker) {
                                Text(
                                    option.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("asset-picker-close")) { Text("Cancel") }
            }
        }
    }
}

private const val SEARCH_DELAY_MILLIS = 250L
