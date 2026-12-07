package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.model.AccountId

@Composable
internal fun FuturesColumns(
    values: List<String>,
    heading: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        values.forEachIndexed { index, value ->
            Text(
                value,
                Modifier.weight(
                    if (index ==
                        0
                    ) {
                        1.5f
                    } else {
                        1f
                    },
                ),
                fontSize = 12.sp,
                fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

@Composable
internal fun OrderRow(
    account: AccountId,
    order: FuturesOrder,
    onRecord: (AccountId, FuturesRecord) -> Unit,
) {
    val hidden = LocalAmountsHidden.current
    FuturesColumns(
        listOf(
            "${order.instrument} · ${order.direction} ${order.type}",
            futuresAmount(order.size).hiddenIf(hidden),
            futuresAmount(order.price).hiddenIf(hidden),
            futuresAmount(order.filled).hiddenIf(hidden),
            orderStatus(order.status),
        ),
        modifier = Modifier.clickable(role = Role.Button) { onRecord(account, order) }.testTag("futures-row-${order.key}"),
    )
}
