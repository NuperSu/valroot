package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.onboarding.OnboardingGoal
import io.valroot.core.onboarding.OnboardingPresentation
import io.valroot.core.onboarding.OnboardingState
import io.valroot.core.onboarding.OnboardingStep
import io.valroot.core.sources.SourceWorkflow
import io.valroot.core.sources.SupportedSources

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OnboardingScreen(
    state: OnboardingState,
    busy: Boolean,
    error: String?,
    onAction: (OnboardingAction) -> Unit,
    onAdd: () -> Unit = {},
    onRestore: (() -> Unit)? = null,
    onExplore: (() -> Unit)? = null,
    onFinish: (SourceWorkflow?) -> Unit,
) {
    val welcome = state.step == OnboardingStep.WELCOME
    val assisted = state.presentation == OnboardingPresentation.ASSISTED
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 628.dp).fillMaxSize().testTag("onboarding"),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 26.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(color = Color(0xFF080809), shape = RoundedCornerShape(12.dp)) {
                        ValrootMark(Modifier.size(42.dp))
                    }
                    Text("Valroot", style = MaterialTheme.typography.titleMedium)
                }
            }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (welcome) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                        Text(
                            "WATCH-ONLY PORTFOLIO",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            "Set up your space",
                            style = MaterialTheme.typography.headlineLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            "See what you hold without giving Valroot control of your funds.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = onAdd,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("onboarding-add"),
                        ) { Text("Add an account or import data") }
                        onRestore?.let { restore ->
                            OutlinedButton(
                                onClick = restore,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().testTag("onboarding-restore"),
                            ) { Text("Restore an encrypted backup") }
                        }
                        onExplore?.let { explore ->
                            TextButton(
                                onClick = explore,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().testTag("onboarding-explore"),
                            ) { Text("Explore without connecting") }
                        }
                    }
                }
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Private by default", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Your records stay on this device unless you choose to export or sync. " +
                                    "Never enter a private key or recovery phrase.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = { onAction(OnboardingAction.Next) }, enabled = !busy) { Text("Continue") }
                        if (onExplore == null) {
                            TextButton(onClick = { onAction(OnboardingAction.Skip) }, enabled = !busy) { Text("Skip setup for now") }
                        }
                    }
                    Text(
                        "Continue for the optional guide to supported wallets, exchanges and files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                item {
                    val step = if (state.step == OnboardingStep.READY) 3 else 2
                    val prompt =
                        when (state.step) {
                            OnboardingStep.WELCOME -> "Set up your space"
                            OnboardingStep.GOALS -> if (assisted) "What would you like to keep track of?" else "Choose your interests"
                            OnboardingStep.SOURCES -> if (assisted) "How would you like to start tracking?" else "Explore supported sources"
                            OnboardingStep.READY -> if (assisted) "Your space is ready. Where shall we begin?" else "Ready at your pace"
                        }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("OPTIONAL GUIDE · STEP $step OF 3", style = MaterialTheme.typography.labelMedium)
                        Text(
                            prompt,
                            style = MaterialTheme.typography.headlineMedium,
                            modifier =
                                Modifier
                                    .semantics { heading() }
                                    .then(if (assisted) Modifier.testTag("onboarding-guide-message") else Modifier),
                        )
                        if (assisted) {
                            Text(
                                "Valroot guide · Local prompts, no AI model or account needed",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OnboardingPresentation.entries.forEach { presentation ->
                                FilterChip(
                                    selected = state.presentation == presentation,
                                    enabled = !busy,
                                    onClick = { onAction(OnboardingAction.SetPresentation(presentation)) },
                                    label = {
                                        Text(if (presentation == OnboardingPresentation.FORM) "Step-by-step" else "Guided conversation")
                                    },
                                )
                            }
                        }
                    }
                }
                when (state.step) {
                    OnboardingStep.WELCOME -> Unit
                    OnboardingStep.GOALS ->
                        item {
                            Text("These choices are optional and do not change your balances or accounting.")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                OnboardingGoal.entries.filterNot { it == OnboardingGoal.DEFI_USER }.forEach { goal ->
                                    FilterChip(
                                        selected = goal in state.goals,
                                        enabled = !busy,
                                        onClick = { onAction(OnboardingAction.ToggleGoal(goal)) },
                                        modifier = Modifier.testTag("onboarding-goal-${goal.name}"),
                                        label = { Text(goal.label()) },
                                    )
                                }
                            }
                        }
                    OnboardingStep.SOURCES ->
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Bitcoin, Ethereum and other EVM networks, Solana, Hyperliquid, Bybit, Binance and MEXC.")
                                Text(
                                    "Choose a starter below, or continue to connect, import or record activity later. " +
                                        "These selections do not contact providers.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SupportedSources.choices.forEach { choice ->
                                        FilterChip(
                                            selected = choice.id in state.sourceIds,
                                            enabled = !busy,
                                            onClick = { onAction(OnboardingAction.ToggleSource(choice.id)) },
                                            label = { Text(choice.title) },
                                        )
                                    }
                                }
                            }
                        }
                    OnboardingStep.READY ->
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "You can add wallets, exchange accounts, files and manual transactions from Portfolio.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SupportedSources.choices.filter { it.id in state.sourceIds }.forEach { choice ->
                                    OutlinedButton(onClick = { onFinish(choice.workflow) }, enabled = !busy) {
                                        Text("Continue with ${choice.title}")
                                    }
                                }
                                Button(onClick = onAdd, enabled = !busy, modifier = Modifier.testTag("onboarding-add")) {
                                    Text("Add my first source")
                                }
                                OutlinedButton(
                                    onClick = { onFinish(null) },
                                    enabled = !busy,
                                    modifier = Modifier.testTag("onboarding-finish"),
                                ) { Text("Open my portfolio") }
                            }
                        }
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onAction(OnboardingAction.Back) }, enabled = !busy) { Text("Back") }
                        if (state.step != OnboardingStep.READY) {
                            Button(onClick = { onAction(OnboardingAction.Next) }, enabled = !busy) { Text("Continue") }
                            TextButton(onClick = { onAction(OnboardingAction.Skip) }, enabled = !busy) { Text("Skip setup for now") }
                        }
                    }
                    Text(
                        "Resume setup from Settings at any time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun OnboardingGoal.label(): String =
    when (this) {
        OnboardingGoal.LONG_TERM_HOLDER -> "Long-term holdings"
        OnboardingGoal.ACTIVE_TRADER -> "Trading activity"
        OnboardingGoal.DEFI_USER -> "DeFi positions"
        OnboardingGoal.BALANCES -> "Just track balances"
        OnboardingGoal.OTHER -> "Something else"
    }
