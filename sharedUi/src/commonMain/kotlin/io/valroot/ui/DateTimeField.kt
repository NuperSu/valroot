package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** The calendar day of [millis] in [zone], as the UTC midnight a date picker selects. */
internal fun pickerDay(
    millis: Long,
    zone: TimeZone,
): Long =
    Instant
        .fromEpochMilliseconds(millis)
        .toLocalDateTime(zone)
        .date
        .atStartOfDayIn(TimeZone.UTC)
        .toEpochMilliseconds()

/** The moment of [hour]:[minute] in [zone] on the day a date picker selected ([dayMillis], a UTC midnight). */
internal fun pickedMoment(
    dayMillis: Long,
    hour: Int,
    minute: Int,
    zone: TimeZone,
): Long {
    val day: LocalDate = Instant.fromEpochMilliseconds(dayMillis).toLocalDateTime(TimeZone.UTC).date
    return LocalDateTime(day, LocalTime(hour, minute)).toInstant(zone).toEpochMilliseconds()
}

/**
 * A date and time shown as "1 Dec 2026, 17:46" in the device's time zone. Tapping it opens a calendar, then a clock;
 * days after today cannot be chosen. [millis] null shows [emptyText] and starts the pickers at [nowMillis].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateTimeField(
    label: String,
    millis: Long?,
    nowMillis: Long,
    onChange: (Long) -> Unit,
    modifier: Modifier = Modifier,
    emptyText: String = "Now",
) {
    val zone = TimeZone.currentSystemDefault()
    var step by remember { mutableStateOf(0) }
    // What is chosen but not yet confirmed: kept while the pickers are open, so Back returns to it.
    var day by remember { mutableStateOf<Long?>(null) }
    var clockTime by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val start = millis ?: nowMillis
    Box(modifier) {
        OutlinedTextField(
            millis?.let(::dateTime) ?: emptyText,
            {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            modifier = Modifier.fillMaxWidth(),
        )
        // The text field only shows the value; the whole field opens the pickers.
        Box(
            Modifier
                .matchParentSize()
                .testTag("date-time-field")
                .clickable(role = Role.Button, onClickLabel = "Choose date and time") {
                    day = null
                    clockTime = null
                    step = 1
                },
        )
    }
    if (step == 1) {
        val today = pickerDay(nowMillis, zone)
        val dates =
            rememberDatePickerState(
                initialSelectedDateMillis = day ?: pickerDay(start, zone),
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today
                    },
            )
        DatePickerDialog(
            onDismissRequest = { step = 0 },
            confirmButton = {
                TextButton(onClick = {
                    day = dates.selectedDateMillis ?: day ?: pickerDay(start, zone)
                    step = 2
                }) { Text("Next") }
            },
            dismissButton = { TextButton(onClick = { step = 0 }) { Text("Cancel") } },
        ) { DatePicker(dates) }
    }
    if (step == 2) {
        val time = Instant.fromEpochMilliseconds(start).toLocalDateTime(zone)
        val (hour, minute) = clockTime ?: (time.hour to time.minute)
        val clock = rememberTimePickerState(hour, minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { step = 0 },
            title = { Text("Time") },
            text = { TimePicker(clock) },
            confirmButton = {
                TextButton(onClick = {
                    onChange(pickedMoment(day ?: pickerDay(start, zone), clock.hour, clock.minute, zone))
                    step = 0
                }) { Text("Done") }
            },
            dismissButton = {
                TextButton(onClick = {
                    clockTime = clock.hour to clock.minute
                    step = 1
                }) { Text("Back") }
            },
        )
    }
}
