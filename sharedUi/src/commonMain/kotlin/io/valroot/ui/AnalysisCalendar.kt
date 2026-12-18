package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.valroot.core.application.DailyPerformancePoint
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Rational
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private const val DAY = 86_400_000L
private val ZERO = ExactDecimal.ZERO

/** Plain one-day percentage is only defined when no capital entered or left. */
internal fun calendarPercent(point: DailyPerformancePoint): Double? {
    val opening = point.openingValue ?: return null
    val gain = point.gain ?: return null
    if (opening <= ZERO || point.contributions?.coefficient?.sign != 0 || point.withdrawals?.coefficient?.sign != 0) return null
    return (Rational.fromDecimal(gain) / Rational.fromDecimal(opening)).truncatedDecimal(14).toString().toDoubleOrNull()
}

@Composable
internal fun AnalysisCalendar(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
    currency: AssetId,
    revision: Long,
    hidden: Boolean,
    onHistory: (Long) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("analysis-calendar")) {
        Text(if (expanded) "Hide performance calendar" else "Performance calendar")
    }
    if (expanded) CalendarBody(app, host, portfolio, currency, revision, hidden, onHistory)
}

@Composable
private fun CalendarBody(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
    currency: AssetId,
    revision: Long,
    hidden: Boolean,
    onHistory: (Long) -> Unit,
) {
    val now = app.analytics.evaluationTimeMillis()
    val utc = Instant.fromEpochMilliseconds(now).toLocalDateTime(TimeZone.UTC).date
    val currentMonth = utc.year * 12 + utc.month.ordinal
    var month by rememberSaveable { mutableStateOf(currentMonth) }
    var percent by rememberSaveable { mutableStateOf(false) }
    var active by rememberSaveable(month, portfolio?.value) { mutableStateOf(0) }
    val times = remember(month, utc) { monthBoundaries(month, now.floorDiv(DAY) * DAY - 1) }
    var daily by remember(times, portfolio, currency, revision) { mutableStateOf<List<DailyPerformancePoint>?>(null) }
    var failed by remember(times, portfolio, currency, revision) { mutableStateOf(false) }
    LaunchedEffect(app, host, times, portfolio, currency, revision) {
        if (times.size >= 2) {
            daily =
                host.loadOrNull {
                    val performance = app.analytics.dailyPerformance(portfolio, times)
                    require(performance.currency == currency)
                    performance.points
                }
            failed = daily == null
        }
    }
    Column(Modifier.fillMaxWidth().testTag("analysis-calendar-body"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(onClick = { month-- }, enabled = month > 1970 * 12) { Text("Previous") }
            Text(monthLabel(month), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { month++ }, enabled = month < currentMonth) { Text("Next") }
        }
        TextButton(onClick = { percent = !percent }) { Text(if (percent) "Show monetary P/L" else "Show one-day returns") }
        Text(
            if (percent) {
                "UTC days · One-day percentage is shown only when no money entered or left."
            } else {
                "UTC days · Ending minus opening value, less contributions plus withdrawals."
            },
            style = MaterialTheme.typography.bodySmall,
        )
        val days = daily
        when {
            times.size < 2 -> Text("No completed UTC days this month.")
            failed -> Text("Saved data could not be read for this month.")
            days == null -> Text("Reconstructing daily portfolio values…")
            else -> {
                CalendarGrid(days, percent, hidden, currency, active) { active = it }
                days.getOrNull(active)?.let { selected ->
                    fun cash(value: ExactDecimal?) = (value?.let { money(it, currency) } ?: "—").hiddenIf(hidden)
                    Text(
                        "${dayLabel(selected.endMillis)} UTC · Open ${cash(selected.openingValue)}" +
                            " · Close ${cash(selected.closingValue)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Contributions ${cash(
                            selected.contributions,
                        )} · Withdrawals ${cash(selected.withdrawals)} · P/L ${cash(selected.gain)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { onHistory(selected.endMillis) }) { Text("View in Time Machine") }
                }
            }
        }
    }
}

@Composable
private fun CalendarGrid(
    days: List<DailyPerformancePoint>,
    percent: Boolean,
    hidden: Boolean,
    currency: AssetId,
    active: Int,
    select: (Int) -> Unit,
) {
    if (days.isEmpty()) return
    val nullLegend = if (hidden) "Amounts hidden" else "Grey days lack sufficient saved data."
    Text(nullLegend, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("analysis-calendar-grid")) {
        val week = maxWidth >= 320.dp && LocalDensity.current.fontScale < 1.65f
        val before =
            if (week) {
                days
                    .first()
                    .endMillis
                    .floorDiv(DAY)
                    .plus(3)
                    .mod(7L)
                    .toInt()
            } else {
                0
            }
        val cells = (List<Int?>(before) { null } + days.indices.toList())
        val columns = if (week) 7 else 4
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            cells.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    row.forEach { index ->
                        if (index == null) {
                            Box(Modifier.weight(1f))
                        } else {
                            val entry = days[index]
                            val sign =
                                if (hidden) {
                                    null
                                } else if (percent) {
                                    calendarPercent(entry)?.compareTo(0.0)
                                } else {
                                    entry.gain?.coefficient?.sign
                                }
                            val description =
                                if (hidden) {
                                    "amount hidden"
                                } else if (percent) {
                                    percentChange(calendarPercent(entry)?.times(100))
                                } else {
                                    entry.gain?.let { money(it, currency) } ?: "insufficient data"
                                }
                            val ink =
                                when (sign) {
                                    1 -> lerp(c.surfaceContainer, c.primary, .24f)
                                    -1 -> lerp(c.surfaceContainer, c.error, .24f)
                                    0 -> c.surfaceContainerHighest
                                    else -> c.surfaceContainerLowest
                                }
                            val marker =
                                when (sign) {
                                    1 -> "+"
                                    -1 -> "−"
                                    0 -> "·"
                                    else -> ""
                                }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .background(ink, ValrootShape.control)
                                    .clickable(role = Role.Button) { select(index) }
                                    .semantics { contentDescription = "${dayLabel(entry.endMillis)} UTC, $description" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "${index + 1}$marker",
                                    color =
                                        if (index ==
                                            active
                                        ) {
                                            c.primary
                                        } else {
                                            c.onSurface
                                        },
                                    modifier = Modifier.padding(2.dp),
                                )
                            }
                        }
                    }
                    repeat(columns - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

internal fun monthBoundaries(
    month: Int,
    availableThrough: Long,
): List<Long> {
    fun start(index: Int) = LocalDate(index / 12, index % 12 + 1, 1).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
    val start = start(month) - 1
    val last = minOf(availableThrough, start(month + 1) - 1)
    return if (last < start) emptyList() else (start..last step DAY).toList()
}

private fun monthLabel(month: Int): String = "${month / 12}-${(month % 12 + 1).toString().padStart(2, '0')}"

private fun dayLabel(millis: Long): String =
    Instant
        .fromEpochMilliseconds(millis)
        .toLocalDateTime(TimeZone.UTC)
        .date
        .toString()
