package io.valroot.ui.model

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** From this width transactions are listed as rows, not cards. */
internal val COMPACT_TRANSACTIONS_WIDTH = 720.dp

/** One row per transaction: kind, date and source, account, amount and its worth now; a click opens its details. */
@Composable
internal fun TransactionRows(
    transactions: List<ModelTransactionCard>,
    onOpen: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val amountLabel = "Amount"
    val worthLabel = "Worth now"
    val columnSpacing = Arrangement.spacedBy(12.dp)
    val kindWidth = 110.dp
    val dateWeight = 1.2f
    val accountsWeight = 1f
    val amountWeight = 1f
    val worthWeight = 0.6f
    Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(14.dp))) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = columnSpacing,
        ) {
            Text("Type", color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.width(kindWidth))
            Text("Date / source", color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(dateWeight))
            Text("Account", color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(accountsWeight))
            Text(amountLabel, color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(amountWeight))
            Text(worthLabel, color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(worthWeight))
        }
        transactions.forEach { transaction ->
            androidx.compose.material3.HorizontalDivider(color = c.surfaceVariant)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onOpen(transaction.id) }
                    .testTag("transaction-card-${transaction.id}")
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = columnSpacing,
            ) {
                Text(
                    transaction.kind,
                    color = c.onSurface,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier =
                        Modifier
                            .width(kindWidth)
                            .border(1.dp, c.tertiary, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                )
                Text(transaction.dateAndSource, color = c.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.weight(dateWeight))
                Text(
                    transaction.account,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(accountsWeight),
                )
                Column(Modifier.weight(amountWeight)) {
                    Text(
                        transaction.amount,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier =
                            Modifier.clearAndSetSemantics {
                                contentDescription = "$amountLabel ${transaction.amount}"
                            },
                    )
                    transaction.consideration?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
                }
                Text(
                    transaction.worthNow,
                    fontSize = 13.sp,
                    color = c.onSurfaceVariant,
                    modifier =
                        Modifier.weight(worthWeight).clearAndSetSemantics {
                            contentDescription = "$worthLabel ${transaction.worthNow}"
                        },
                )
            }
        }
    }
}
