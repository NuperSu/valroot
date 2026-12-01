package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.SourceStatus

/** Running, failed or interrupted work is shown; a finished success is not kept as a permanent banner. */
internal fun shouldShowSyncBanner(
    status: SyncStatus,
    saved: SourceStatus?,
): Boolean = status.phase == SyncPhase.SYNCING || status.phase == SyncPhase.ERROR || saved?.interrupted == true

@Composable
internal fun SyncBanner(
    status: SyncStatus,
    saved: SourceStatus?,
    /** What [onDetails] opens, as the banner's link. */
    action: String = "Details →",
    onDetails: () -> Unit,
) {
    val running = status.phase == SyncPhase.SYNCING
    // A short window, such as a phone in landscape, keeps the banner to its title, two lines of message and progress.
    val brief = io.valroot.ui.model.LocalShortWindow.current
    val operation =
        when (status.operation) {
            SyncOperation.HISTORY -> "Sync"
            SyncOperation.DISCOVERY -> "Wallet discovery"
            SyncOperation.ORDER -> "Order verification"
            SyncOperation.PRICES -> "Price import"
        }
    val title =
        when (status.phase) {
            SyncPhase.SYNCING -> if (status.operation == SyncOperation.HISTORY) "Syncing…" else "$operation in progress"
            SyncPhase.SUCCESS -> "$operation complete"
            SyncPhase.ERROR -> "$operation needs attention"
            SyncPhase.IDLE ->
                if (saved?.interrupted ==
                    true
                ) {
                    "Sync interrupted"
                } else if (saved?.lastSuccessfulRefresh != null) {
                    "Saved history available"
                } else {
                    "Not synced yet"
                }
        }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (status.phase ==
                    SyncPhase.ERROR
                ) {
                    WarningSurface
                } else {
                    Mint
                },
            ).clickable(role = Role.Button, onClick = onDetails)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Ink, modifier = Modifier.weight(1f))
            Text(action, fontSize = 11.sp, color = Teal)
        }
        Text(
            if (status.phase !=
                SyncPhase.IDLE
            ) {
                status.message
            } else {
                saved
                    ?.takeIf {
                        it.interrupted
                    }?.let { "The last sync stopped early. It resumes with the next automatic sync, or refresh a connection now." }
                    ?: saved?.lastSuccessfulRefresh?.let { "Last successful sync: ${dateTime(it)}" }
                    ?: "Add an address and allow a provider to fetch public history."
            },
            fontSize = 12.sp,
            color = Muted,
            maxLines = if (brief) 2 else Int.MAX_VALUE,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (running) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Teal, trackColor = MaterialTheme.colorScheme.surface)
            if (!brief && (status.operation == SyncOperation.HISTORY || status.operation == SyncOperation.DISCOVERY)) {
                Text("Balances update when it finishes.", fontSize = 11.sp, color = Muted)
            }
        }
        if (!brief &&
            !running &&
            saved?.lastError != null
        ) {
            Text("The last sync did not finish; everything saved before it is kept.", fontSize = 11.sp, color = Orange)
        }
    }
}
