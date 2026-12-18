package io.valroot.ui

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import io.valroot.core.application.CSV_MAX_CHARS
import io.valroot.core.application.PortfolioApplication
import io.valroot.ui.model.SettingsNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EcbRateImport(
    app: PortfolioApplication,
    host: PlatformActions,
    onChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    Text("Euro and sterling reference rates")
    SettingsNote(
        "Download the ECB time-series archive, unzip it, then select the CSV. Valroot imports the file locally; " +
            "its origin is not authenticated. Each reference applies from the following UTC day, for up to five days. " +
            "These are reporting references, not live trade prices.",
    )
    TextButton(onClick = {
        links.openUri("https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html")
    }) { Text("Open official ECB downloads") }
    OutlinedButton(
        onClick = {
            host.openTextFile(CSV_MAX_CHARS) { name, text ->
                if (text == null) {
                    if (name.isNotEmpty()) notice = "The file could not be read. Choose the extracted CSV."
                } else {
                    busy = true
                    scope.launch {
                        try {
                            val count = withContext(host.dispatcher) { app.prices.importEcbReferenceRates(text) }
                            notice = "$count daily reference observations processed. Portfolio values update from saved rates."
                            onChanged()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (rejected: IllegalArgumentException) {
                            notice = rejected.message ?: "The ECB file could not be imported."
                        } catch (_: Exception) {
                            notice = "Could not import reference rates. No rates were saved."
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        },
        enabled = !busy,
        modifier = Modifier.testTag("import-ecb-rates"),
    ) { Text(if (busy) "Importing reference rates…" else "Import ECB CSV") }
    notice?.let { SettingsNote(it) }
}
