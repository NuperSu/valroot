package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.valroot.core.backup.DeviceSyncConflict

@Composable
internal fun DeviceSyncDialog(
    host: PlatformActions,
    close: () -> Unit,
    notify: (String) -> Unit,
) {
    // Credentials live only for this dialog instance and are never saved with Compose state.
    var url by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var webDavPassword by remember { mutableStateOf("") }
    var encryptionPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var conflicts by remember { mutableStateOf(emptyList<DeviceSyncConflict>()) }
    var resolutions by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    var running by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(true) }
    val work by host.backupWork.collectAsState()
    val lasting = LocalLastingNotices.current
    DisposableEffect(Unit) { onDispose { active = false } }

    val normalizedUrl = url.trim()
    val validUrl =
        normalizedUrl.startsWith("https://", ignoreCase = true) &&
            normalizedUrl.substringAfter("://").let { rest ->
                rest.isNotBlank() &&
                    rest.none(Char::isWhitespace) &&
                    rest
                        .substringBefore('/')
                        .substringBefore('?')
                        .substringBefore('#')
                        .isNotBlank()
            }
    val authPairValid =
        (username.isBlank() && webDavPassword.isBlank()) ||
            (username.isNotBlank() && webDavPassword.isNotBlank())
    val canSync =
        validUrl &&
            authPairValid &&
            encryptionPassword.length >= 12 &&
            !running &&
            work == null &&
            conflicts.all { it.id in resolutions }

    AlertDialog(
        onDismissRequest = { if (!running && work == null) close() },
        title = { Text("Sync devices") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Use the same HTTPS WebDAV URL and encryption passphrase on both devices. " +
                        "Use the full file URL and a passphrase of at least 12 characters. Sync before switching devices.",
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        error = null
                        conflicts = emptyList()
                        resolutions = emptyMap()
                    },
                    label = { Text("HTTPS WebDAV URL") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = url.isNotBlank() && !validUrl,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("device-sync-url"),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        error = null
                    },
                    label = { Text("WebDAV username (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("device-sync-username"),
                )
                OutlinedTextField(
                    value = webDavPassword,
                    onValueChange = {
                        webDavPassword = it
                        error = null
                    },
                    label = { Text("WebDAV password (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("device-sync-webdav-password"),
                )
                OutlinedTextField(
                    value = encryptionPassword,
                    onValueChange = {
                        encryptionPassword = it
                        error = null
                    },
                    label = { Text("Encryption passphrase (12+ characters)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("device-sync-encryption-password"),
                )
                if (username.isNotBlank() xor webDavPassword.isNotBlank()) {
                    Text("Enter both WebDAV username and password, or leave both empty.")
                }
                error?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
                conflicts.forEach { conflict ->
                    DeviceSyncComparison(conflict, resolutions[conflict.id], !running && work == null) { useServer ->
                        resolutions = resolutions + (conflict.id to useServer)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSync,
                onClick = {
                    error = null
                    running = true
                    host.syncDevices(
                        normalizedUrl,
                        username.trim(),
                        webDavPassword,
                        encryptionPassword,
                        resolutions,
                    ) { result ->
                        val message = result.message
                        if (message.startsWith("Device sync complete")) {
                            val delivered = lasting?.trySend(message)?.isSuccess == true
                            if (active) {
                                if (!delivered) notify(message)
                                close()
                            }
                        } else if (active) {
                            running = false
                            // Keep the current review visible unless the result supplies new conflicts.
                            if (result.conflicts.isNotEmpty()) conflicts = result.conflicts
                            error = message
                        }
                    }
                },
                modifier = Modifier.testTag("device-sync-submit"),
            ) {
                Text(if (conflicts.isEmpty()) "Sync now" else "Apply choices")
            }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = !running && work == null) { Text("Cancel") }
        },
    )
}

@Composable
private fun DeviceSyncComparison(
    conflict: DeviceSyncConflict,
    choice: Boolean?,
    enabled: Boolean,
    choose: (Boolean) -> Unit,
) {
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 12.dp))
    Text(conflict.description, style = MaterialTheme.typography.titleSmall)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (maxWidth >= 380.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    SyncVersion("This device", conflict.localPreview, conflict.remotePreview, choice == false, enabled) { choose(false) }
                }
                Column(Modifier.weight(1f)) {
                    SyncVersion("Server", conflict.remotePreview, conflict.localPreview, choice == true, enabled) { choose(true) }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SyncVersion("This device", conflict.localPreview, conflict.remotePreview, choice == false, enabled) { choose(false) }
                SyncVersion("Server", conflict.remotePreview, conflict.localPreview, choice == true, enabled) { choose(true) }
            }
        }
    }
}

@Composable
private fun SyncVersion(
    source: String,
    fields: List<Pair<String, String>>,
    otherFields: List<Pair<String, String>>,
    selected: Boolean,
    enabled: Boolean,
    choose: () -> Unit,
) {
    val hidden = LocalAmountsHidden.current
    val other = otherFields.toMap()
    Text(source, style = MaterialTheme.typography.labelLarge)
    if (fields.isEmpty()) {
        Text("Saved version", style = MaterialTheme.typography.bodySmall)
    }
    fields.forEach { (label, value) ->
        val private = label.startsWith("Amount") || label.startsWith("Price") || label == "Threshold"
        Text(
            "$label · ${readableTimes(value).hiddenIf(private && hidden)}",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (other[label] != value) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
    val removed = fields.any { it == ("Record" to "Removed") }
    FilterChip(
        selected = selected,
        enabled = enabled,
        onClick = choose,
        label = { Text(if (removed) "Remove record" else "Use this version") },
        modifier = Modifier.testTag(if (source == "Server") "sync-use-server" else "sync-use-local"),
    )
}
