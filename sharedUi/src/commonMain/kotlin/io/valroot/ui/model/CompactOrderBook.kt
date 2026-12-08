package io.valroot.ui.model

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun CompactOrderBookHeading(
    modifier: Modifier,
    bidHeader: String,
    askHeader: String,
    amountUnit: String,
) {
    val c = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(bidHeader, color = c.primary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            Text("Amount ($amountUnit)", fontSize = 12.sp)
        }
        Column(Modifier.weight(1f)) {
            Text(askHeader, color = c.error, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            Text("Amount ($amountUnit)", fontSize = 12.sp)
        }
    }
}

@Composable
internal fun CompactOrderBookRow(
    modifier: Modifier,
    row: ModelOrderRow,
    amountUnit: String,
    bidColor: Color,
    askColor: Color,
) {
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OrderBookSide(row.bid, row.amountBid, amountUnit, Modifier.weight(1f), bidColor)
        OrderBookSide(row.ask, row.amountAsk, amountUnit, Modifier.weight(1f), askColor)
    }
}

@Composable
private fun OrderBookSide(
    price: String,
    amount: String,
    amountUnit: String,
    modifier: Modifier,
    color: Color,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (price.isNotEmpty()) Text(price, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        if (amount.isNotEmpty()) Text("$amount $amountUnit", fontSize = 12.sp)
    }
}
