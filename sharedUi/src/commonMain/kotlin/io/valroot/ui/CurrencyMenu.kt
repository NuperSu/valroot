package io.valroot.ui

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.valroot.core.application.DISPLAY_CURRENCIES
import io.valroot.core.application.displayCurrencyLabel
import io.valroot.core.model.AssetId

/** Only currencies supported by local reporting; changing this choice never sends a provider request. */
@Composable
internal fun CurrencyMenuItems(
    exclude: String? = null,
    label: (String) -> String = { displayCurrencyLabel(AssetId(it)) },
    onPick: (String) -> Unit,
) {
    DISPLAY_CURRENCIES.filter { it != exclude }.forEach { code ->
        DropdownMenuItem(
            text = { Text(label(code)) },
            onClick = { onPick(code) },
            modifier = Modifier.testTag("currency-${displayCurrencyLabel(AssetId(code))}"),
        )
    }
}
