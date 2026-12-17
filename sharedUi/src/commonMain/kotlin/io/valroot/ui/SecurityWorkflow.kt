package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.valroot.core.application.PortfolioApplication
import kotlinx.coroutines.withContext

/**
 * Messages that outlive the product screens: a restored backup replaces the application and so rebuilds the screens,
 * and its result is shown by the new ones.
 */
internal val LocalLastingNotices =
    androidx.compose.runtime.staticCompositionLocalOf<kotlinx.coroutines.channels.Channel<String>?> { null }

/**
 * Blocks the screen while a backup is saved or restored, so a long restore does not look like a failure. It sits outside
 * the screens a restore rebuilds, so it stays up until the restore ends.
 */
@Composable
internal fun BackupWorkDialog(host: PlatformActions) {
    val work by host.backupWork.collectAsState()
    val message = work ?: return
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.testTag("backup-work"),
        ) {
            Row(
                Modifier.padding(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(28.dp))
                Column(Modifier.padding(start = 16.dp)) {
                    Text(message)
                    Text("Keep Valroot open until it finishes.", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.SecurityWorkflow(
    type: String,
    app: PortfolioApplication,
    host: PlatformActions,
    passwordState: MutableState<String>,
    confirmationState: MutableState<String>,
    errorState: MutableState<String?>,
    notify: (String) -> Unit,
    close: () -> Unit,
) {
    val lasting = LocalLastingNotices.current
    val openedBackup by host.openedBackup.collectAsState()
    val backupWork by host.backupWork.collectAsState()
    var active by remember { mutableStateOf(true) }
    var selecting by remember { mutableStateOf(false) }
    DisposableEffect(host) { onDispose { active = false } }
    var password by passwordState
    var confirmation by confirmationState
    var acceptedBackup by remember(openedBackup) { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var credentialCheck by remember(app) { mutableStateOf<Set<String>?>(null) }
    var checkVersion by remember { mutableStateOf(0) }
    var acceptOmissions by remember(credentialCheck) { mutableStateOf(false) }
    var error by errorState

    LaunchedEffect(app, type, checkVersion) {
        if (type == "backup") {
            credentialCheck =
                catchingFailures { withContext(host.dispatcher) { app.backup.unreadableCredentials() } }.getOrElse {
                    error = "Could not check saved credentials. Close the dialog and try again."
                    null
                }
        }
    }

    LaunchedEffect(openedBackup) {
        if (type == "restore") {
            password = ""
            error = null
        }
    }

    Text(
        when (type) {
            "restore" ->
                "Choose an encrypted Valroot backup. " +
                    "After authentication and schema validation, it replaces this device’s portfolio. " +
                    "Save a backup of your current data first."
            "lock" ->
                "This password hides the app screen. It does not encrypt the local database. " +
                    "Use device or disk encryption for storage protection."
            else ->
                "Your encrypted backup includes saved provider and exchange API credentials. " +
                    "Keep the backup and its password safe."
        },
        fontSize = 13.sp,
    )

    fun submit() {
        if (password.length < 8 ||
            (type != "restore" && password != confirmation)
        ) {
            error = "Use at least 8 characters and matching passwords."
            return
        }
        when (type) {
            "lock" ->
                host.setLockPassword(password) {
                    notify(it)
                    close()
                }
            "restore" -> {
                if (!acceptedBackup) {
                    error = "Confirm that this backup will replace the local portfolio."
                    return
                }
                val selection = openedBackup ?: return
                if (restoring || selecting || backupWork != null) return
                restoring = true
                host.restoreBackup(selection, password) { message ->
                    restoring = false
                    if (active && !message.startsWith("Backup restored")) {
                        error = message
                    } else {
                        lasting?.trySend(message) ?: notify(message)
                        if (active) close()
                    }
                }
            }
            else -> {
                val unavailable = credentialCheck ?: return
                if (saving || backupWork != null || (unavailable.isNotEmpty() && !acceptOmissions)) return
                saving = true
                error = null
                host.saveBackup(password, unavailable) { message ->
                    if (active) {
                        saving = false
                        if (message.startsWith("Backup saved") || message == "Backup was not saved") {
                            notify(message)
                            close()
                        } else {
                            error = message
                            credentialCheck = null
                            checkVersion++
                        }
                    }
                }
            }
        }
    }
    if (type == "restore") {
        openedBackup?.let { Text("Selected file · ${it.name}", Modifier.testTag("restore-selected-file")) }
        Button(
            onClick = {
                selecting = true
                error = null
                host.selectRestoreBackup { message ->
                    if (active) {
                        selecting = false
                        error = message
                    }
                }
            },
            enabled = !selecting && !restoring && backupWork == null,
        ) { Text(if (openedBackup == null) "Choose backup file" else "Choose another file") }
        if (openedBackup != null) {
            TextButton(
                onClick = { host.forgetOpenedBackup() },
                enabled = !selecting && !restoring && backupWork == null,
            ) { Text("Clear selection") }
        }
        if (openedBackup == null) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("restore-file-error")) }
            return
        }
    }
    // Enter moves from the password to its confirmation (or the restore checkbox), and confirms on the last field.
    SecretField("Password (at least 8 characters)", password) { password = it }
    if (type != "restore") SecretField("Confirm password", confirmation, onDone = ::submit) { confirmation = it }
    if (type == "backup") {
        val unavailable = credentialCheck
        if (unavailable == null && error == null) Text("Checking saved credentials…", fontSize = 13.sp)
        if (!unavailable.isNullOrEmpty()) {
            Text(
                "Valroot could not read saved credentials for ${unavailable.sorted().joinToString()}. " +
                    "Re-enter them before backing up, or save the portfolio without those credentials.",
                fontSize = 13.sp,
            )
            Row(Modifier.toggleable(value = acceptOmissions, enabled = !saving, role = Role.Checkbox) { acceptOmissions = it }) {
                Checkbox(checked = acceptOmissions, onCheckedChange = null, enabled = !saving)
                Text("Save without the unreadable credentials", Modifier.weight(1f).padding(top = 8.dp), fontSize = 13.sp)
            }
        }
    }
    if (type ==
        "restore"
    ) {
        Row(Modifier.toggleable(value = acceptedBackup, role = Role.Checkbox) { acceptedBackup = it }) {
            Checkbox(checked = acceptedBackup, onCheckedChange = null)
            Text(
                "Replace the current local portfolio with ${openedBackup?.name.orEmpty()} after validation",
                Modifier.weight(1f).padding(top = 8.dp),
                fontSize = 13.sp,
            )
        }
    }
    Button(
        onClick = ::submit,
        enabled =
            password.length >= 8 &&
                !selecting &&
                !restoring &&
                !saving &&
                backupWork == null &&
                when (type) {
                    "restore" -> acceptedBackup && openedBackup != null
                    "backup" -> password == confirmation && credentialCheck?.let { it.isEmpty() || acceptOmissions } == true
                    else -> password == confirmation
                },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            when (type) {
                "restore" -> "Restore selected backup"
                "lock" -> "Enable privacy lock"
                else -> "Save encrypted backup"
            },
        )
    }
}

@Composable
internal fun ColumnScope.WipeWorkflow(
    app: PortfolioApplication,
    host: PlatformActions,
    nameState: MutableState<String>,
    execute: (String, () -> Unit) -> Unit,
    close: () -> Unit,
) {
    var name by nameState

    Text(
        "This removes owners, accounts, activity, prices, corrections and settings from this device. Export a backup first. Funds on the blockchain are unaffected.",
    )

    fun erase() {
        if (name != "ERASE") return
        host.eraseLocalData { message ->
            execute(message) {}
            close()
        }
    }
    Field("Type ERASE to confirm", name, onDone = ::erase) { name = it }
    Button(
        onClick = ::erase,
        enabled =
            name == "ERASE",
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
    ) { Text("Erase this device’s data") }
}
