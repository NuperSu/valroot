package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.valroot.core.application.LandingPage
import io.valroot.core.application.NavigationDestination
import io.valroot.core.application.NavigationPreferences
import io.valroot.ui.model.SettingsNote
import io.valroot.ui.model.SettingsSectionLabel
import io.valroot.ui.model.SettingsValueRow

@Composable
internal fun NavigationSettings(
    navigation: NavigationPreferences,
    landing: LandingPage,
    onNavigation: ((NavigationPreferences) -> NavigationPreferences) -> Unit,
    onLanding: (LandingPage) -> Unit,
) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    OpeningScreen(landing, onLanding)
    SettingsSectionLabel("In primary navigation")
    SettingsNote("Choose up to four shortcuts. More always stays last and gives you access to hidden destinations.")
    navigation.primary.forEachIndexed { index, destination ->
        key(destination) {
            val label = destination.modelPage.label
            val tag = destination.name.lowercase()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("navigation-row-$tag"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                NavigationButton("↑", "Move $label up", "navigation-up-$tag", index > 0) {
                    onNavigation { it.move(destination, -1) }
                }
                NavigationButton("↓", "Move $label down", "navigation-down-$tag", index < navigation.primary.lastIndex) {
                    onNavigation { it.move(destination, 1) }
                }
                NavigationButton(
                    "×",
                    "Move $label to More",
                    "navigation-hide-$tag",
                    navigation.primary.size > NavigationPreferences.MIN_PRIMARY,
                ) { onNavigation { it.hide(destination) } }
            }
        }
    }
    if (navigation.primary.size == NavigationPreferences.MIN_PRIMARY) {
        SettingsNote("Keep at least two shortcuts in primary navigation.")
    }
    SettingsSectionLabel("In More")
    if (navigation.primary.size == NavigationPreferences.MAX_PRIMARY) {
        SettingsNote("Move a shortcut to More before adding another.")
    }
    NavigationDestination.entries.filter { it !in navigation.primary }.forEach { destination ->
        val label = destination.modelPage.label
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(
                onClick = { onNavigation { it.show(destination) } },
                enabled = navigation.primary.size < NavigationPreferences.MAX_PRIMARY,
                modifier =
                    Modifier
                        .semantics { contentDescription = "Add $label to primary navigation" }
                        .testTag("navigation-show-${destination.name.lowercase()}"),
            ) { Text("Add", Modifier.clearAndSetSemantics {}) }
        }
    }
    TextButton(
        onClick = { onNavigation { NavigationPreferences() } },
        enabled = navigation != NavigationPreferences(),
        modifier = Modifier.testTag("navigation-reset"),
    ) { Text("Reset shortcuts") }
}

@Composable
private fun NavigationButton(
    icon: String,
    label: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label }.testTag(tag),
    ) {
        Text(icon, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun OpeningScreen(
    value: LandingPage,
    onChange: (LandingPage) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsValueRow("Opening screen", value.destination.label, tag = "settings-landing") { expanded = true }
        DropdownMenu(expanded, { expanded = false }) {
            LandingPage.entries.forEach { landing ->
                DropdownMenuItem(
                    text = { Text(landing.destination.label) },
                    onClick = {
                        expanded = false
                        onChange(landing)
                    },
                    modifier = Modifier.testTag("settings-landing-${landing.name.lowercase()}"),
                )
            }
        }
    }
}
