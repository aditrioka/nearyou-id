package id.nearyou.app.screens.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.age_gate_dob_type_cd
import id.nearyou.resources.generated.resources.cta_cancel
import id.nearyou.resources.generated.resources.cta_continue
import id.nearyou.resources.generated.resources.ic_edit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Test tag on the list of years the DOB dialog opens with. */
const val DOB_YEARS_TAG: String = "dobYears"

/** Earliest selectable birth year — generous lower bound; the gate is the server, not this range. */
private const val MIN_DOB_YEAR = 1900

/**
 * Without a chosen date the list of years opens this many years ago: what most users look for, with years under 18 in
 * the same view. The client must not steer towards a birth year that passes (`mobile-age-gate`).
 */
private const val YEARS_BACK = 32

/**
 * The date-of-birth dialog: a list of years first, then the Material 3 `DatePicker` at the tapped year. The list is
 * ours because `DatePicker` cannot be told to open its own.
 *
 * `selectableDates` rejects future dates (format/sanity per design D1) but does NOT constrain to 18+ — under-18 dates
 * remain selectable. The year range ends at [today]'s year for the same reason (no future years; all ages 0+ allowed).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DobPickerDialog(
    initialMillis: Long?,
    today: LocalDate,
    onConfirm: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    val state =
        rememberDatePickerState(
            initialSelectedDateMillis = initialMillis,
            initialDisplayedMonthMillis = initialMillis ?: today.toUtcMillis(),
            yearRange = MIN_DOB_YEAR..today.year,
            selectableDates = NonFutureSelectableDates(today),
        )
    var showYears by rememberSaveable { mutableStateOf(true) }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onConfirm(state.selectedDateMillis) }) {
                Text(text = stringResource(Res.string.cta_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(Res.string.cta_cancel))
            }
        },
    ) {
        if (showYears) {
            DobYears(state = state, today = today, onDone = { showYears = false })
        } else {
            DatePicker(state = state)
        }
    }
}

/** The dialog's first view: `DatePicker`'s own header, and the years where its calendar would be. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DobYears(
    state: DatePickerState,
    today: LocalDate,
    onDone: () -> Unit,
) {
    val chosenYear = state.selectedDateMillis?.let { dobFromUtcMillis(it).year }
    val years = MIN_DOB_YEAR..today.year
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = (chosenYear ?: (today.year - YEARS_BACK)) - MIN_DOB_YEAR)
    Column {
        DatePickerDefaults.DatePickerTitle(
            displayMode = DisplayMode.Picker,
            modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp),
        )
        Row(modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            DatePickerDefaults.DatePickerHeadline(
                selectedDateMillis = state.selectedDateMillis,
                displayMode = DisplayMode.Picker,
                dateFormatter = remember { DatePickerDefaults.dateFormatter() },
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    state.displayMode = DisplayMode.Input
                    onDone()
                },
            ) {
                Icon(painterResource(Res.drawable.ic_edit), contentDescription = stringResource(Res.string.age_gate_dob_type_cd))
            }
        }
        HorizontalDivider()
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.weight(1f).testTag(DOB_YEARS_TAG),
        ) {
            items(count = years.count(), key = { it }) { index ->
                val year = MIN_DOB_YEAR + index
                DobYear(
                    year = year,
                    selected = year == chosenYear,
                    onClick = {
                        val month = dobFromUtcMillis(state.displayedMonthMillis).month
                        state.displayedMonthMillis = LocalDate(year, month, 1).toUtcMillis()
                        onDone()
                    },
                )
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun DobYear(
    year: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(MaterialTheme.shapes.extraLarge)
                .selectable(selected = selected, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = year.toString(),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) colors.onPrimary else colors.onSurface,
            modifier =
                Modifier
                    .background(if (selected) colors.primary else Color.Transparent, MaterialTheme.shapes.extraLarge)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

private fun LocalDate.toUtcMillis(): Long = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

/**
 * Allows any date up to and including [today]; rejects future dates. Deliberately does NOT exclude
 * under-18 dates (design D1) — only future dates are format/sanity-invalid.
 */
@OptIn(ExperimentalMaterial3Api::class)
private class NonFutureSelectableDates(private val today: LocalDate) : SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long): Boolean = dobFromUtcMillis(utcTimeMillis) <= today

    override fun isSelectableYear(year: Int): Boolean = year <= today.year
}
