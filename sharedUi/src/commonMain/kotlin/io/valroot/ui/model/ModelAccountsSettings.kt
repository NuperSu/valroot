package io.valroot.ui.model

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val foreground @Composable get() = MaterialTheme.colorScheme.onSurface
private val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
private val card @Composable get() = MaterialTheme.colorScheme.surface
private val divider @Composable get() = MaterialTheme.colorScheme.surfaceVariant
private val green @Composable get() = MaterialTheme.colorScheme.primary

data class ModelAccountRow(
    val name: String,
    val description: String,
    val refreshStatus: String,
    val id: String = name,
    val sources: List<String> = emptyList(),
    val portfolios: String? = null,
    val accepted: Boolean = true,
)

data class ModelAccountsState(
    val accounts: List<ModelAccountRow>,
    val emptyMessage: String = "No accounts yet",
)

data class ModelSettingsState(
    val automatic: Boolean,
    val wifiOnly: Boolean,
    val description: String,
    val footer: String? = null,
    /** This device can limit background refresh to unmetered networks; otherwise the setting is not shown. */
    val wifiOnlySupported: Boolean = true,
)

@Composable
fun ColumnScope.ModelAccounts(
    state: ModelAccountsState,
    onConnect: () -> Unit,
    onAccount: (String) -> Unit = {},
) {
    Text(
        "Your accounts",
        color = foreground,
        fontSize = 22.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
    if (state.accounts.isEmpty()) Text(state.emptyMessage, color = muted)
    state.accounts.forEach { account ->
        Column(
            Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(14.dp))
                .clickable(role = Role.Button) {
                    onAccount(account.id)
                }.testTag("account-${account.id}")
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(account.name, fontWeight = FontWeight.Bold)
            Text(account.description, color = muted)
            account.sources.forEach { Text(it, color = muted, fontSize = 12.sp) }
            account.portfolios?.let { Text(it, color = muted, fontSize = 12.sp) }
            Text(account.refreshStatus, color = if (account.accepted) green else muted, fontSize = 12.sp)
        }
    }
    Text(
        "＋ Connect wallet",
        color = muted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier =
            Modifier
                .border(
                    1.dp,
                    divider,
                    RoundedCornerShape(50),
                ).clickable(role = Role.Button, onClick = onConnect)
                .padding(horizontal = 13.dp, vertical = 9.dp),
    )
}

@Composable
fun ColumnScope.ModelSettings(
    state: ModelSettingsState,
    onAutomatic: (Boolean) -> Unit,
    onWifi: (Boolean) -> Unit,
) {
    Text(
        "Sync settings",
        color = foreground,
        fontSize = 22.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { heading() },
    )
    Column(
        Modifier.fillMaxWidth().background(card, RoundedCornerShape(14.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Each row is the toggle, so its title and description are read together with the switch state.
        Row(
            Modifier
                .toggleable(value = state.automatic, role = Role.Switch, onValueChange = onAutomatic)
                .testTag("automatic-refresh"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Automatic refresh", fontWeight = FontWeight.Bold)
                Text("Prices and wallet history", fontSize = 12.sp, color = muted)
            }
            Switch(checked = state.automatic, onCheckedChange = null)
        }
        if (state.wifiOnlySupported) HorizontalDivider(color = divider)
        if (state.wifiOnlySupported) {
            Row(
                Modifier.toggleable(value = state.wifiOnly, role = Role.Switch, onValueChange = onWifi),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Unmetered networks only in background", fontWeight = FontWeight.Bold)
                    Text("Manual refresh can use your connection", fontSize = 12.sp, color = muted)
                }
                Switch(checked = state.wifiOnly, onCheckedChange = null)
            }
        }
    }
    Text(state.description, color = muted, fontSize = 13.sp)
    state.footer?.let { Text(it, color = muted, fontSize = 12.sp) }
}
