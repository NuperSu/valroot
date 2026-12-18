package io.valroot.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioSnapshot

/** Reports tools page: accounting, reconciliation, and report exports. */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.classicReportsItems(
    shell: ProductShellState,
    data: PortfolioSnapshot,
) {
    // Value, chart, return and allocation are on Insights; these tools hold the records behind them.
    item {
        Text(
            "Records behind Analysis: how each transaction counts for cost basis, the CSV export and reconciliation. " +
                "Find value, returns and allocation in Analysis.",
            color = Muted,
        )
    }
    item { PortfolioSelector(data, shell.selectedPortfolio) { shell.selectedPortfolio = it } }
    item {
        AccountingPanel(
            shell.app,
            shell.host,
            shell.selectedPortfolio,
            shell.revision + shell.hostRevision.toInt(),
            { shell.selectedActivity = it },
        ) { shell.revision++ }
    }
    item {
        Panel {
            Text("Understand your cost basis", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Text(
                "Settings chooses FIFO, LIFO, HIFO, or weighted average cost. Transfers between your tracked accounts " +
                    "carry the cost; an external arrival does not prove a purchase price. Pending activity is excluded.",
                color = Muted,
                lineHeight = 22.sp,
            )
            Text(
                "Values use saved price observations at each point in time. Changes in the " +
                    "chart may reflect deposits and withdrawals, not investment performance.",
                color = Muted,
                fontSize = 13.sp,
            )
            OutlinedButton(onClick = {
                shell.execute("Export ready") {
                    val csv = shell.app.csv.export(ActivityFilter(portfolio = shell.selectedPortfolio))
                    shell.host.saveFile("valroot-activities.csv", csv.encodeToByteArray(), shell::notify)
                }
            }) {
                Text(
                    if (shell.selectedPortfolio == null) {
                        "↓  Export all active activity CSV"
                    } else {
                        "↓  Export selected portfolio CSV"
                    },
                )
            }
        }
    }
    item { SectionTitle("Reconciliation", "Review") { shell.dialog = "reconcile" } }
    item {
        Text(
            "${data.duplicateConflicts.size} unresolved duplicate conflicts. Transfer " +
                "suggestions always require your review.",
            color = Muted,
        )
    }
}
