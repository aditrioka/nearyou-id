package id.nearyou.app.screens.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.ProvideTextStyle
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.age_gate_dob_headline
import id.nearyou.resources.generated.resources.age_gate_dob_type_cd
import id.nearyou.resources.generated.resources.cta_cancel
import id.nearyou.resources.generated.resources.cta_continue
import id.nearyou.resources.generated.resources.ic_pencil
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.stateTitle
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
 * Without a chosen date the list of years opens around the years that turn [ADULT_AGE], so years over and under it are
 * in the first view, in a low window too. The client must not steer towards a birth year that passes
 * (`mobile-age-gate`). Up to [ROWS_ABOVE] rows of [YEAR_COLUMNS] years stand above them.
 */
private const val ADULT_AGE = 18
private const val ROWS_ABOVE = 5
private const val YEAR_COLUMNS = 3

/** Largest text in the calendar: a tap on its month opens Material's own years, 72 dp wide each, where "2000" read "200". */
private val MAX_CALENDAR_TEXT = 25.dp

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
            val body = MaterialTheme.typography.bodyLarge
            val size = with(LocalDensity.current) { minOf(body.fontSize.toDp(), MAX_CALENDAR_TEXT).toSp() }
            val inCalendar =
                if (state.displayMode == DisplayMode.Picker) {
                    // The font's own line height: a taller line pushes the number down in the circle of a chosen day or year.
                    body.copy(fontSize = size, lineHeight = TextUnit.Unspecified, letterSpacing = 0.sp)
                } else {
                    body
                }
            MaterialTheme(typography = MaterialTheme.typography.copy(bodyLarge = inCalendar)) {
                DatePicker(
                    state = state,
                    // At large text the header takes room from the calendar, which would cut off its first and last week.
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    headline = { DobHeadline(state, Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp)) },
                )
            }
        }
    }
}

/** The chosen date, in every view of the dialog. Not Material's: that one stays on one line and cuts the text off. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DobHeadline(
    state: DatePickerState,
    modifier: Modifier = Modifier,
) {
    Text(
        text = state.selectedDateMillis?.let { dobText(dobFromUtcMillis(it)) } ?: stringResource(Res.string.age_gate_dob_headline),
        style = MaterialTheme.typography.stateTitle,
        color = MaterialTheme.colorScheme.onSurface,
        // As Material's: a screen reader says the date after a tap on a day.
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** The dialog's first view: `DatePicker`'s own header, and the years where its calendar would be. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DobYears(
    state: DatePickerState,
    today: LocalDate,
    onDone: () -> Unit,
) {
    val chosenYear = state.selectedDateMillis?.let(::dobFromUtcMillis)?.year
    val years = MIN_DOB_YEAR..today.year
    val rowHeight = with(LocalDensity.current) { maxOf(52.dp, MaterialTheme.typography.bodyLarge.lineHeight.toDp() + 12.dp) }
    Column {
        ProvideTextStyle(MaterialTheme.typography.rowMeta.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
            DatePickerDefaults.DatePickerTitle(
                displayMode = DisplayMode.Picker,
                modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp),
            )
        }
        Row(modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            DobHeadline(state, Modifier.weight(1f))
            IconButton(
                onClick = {
                    state.displayMode = DisplayMode.Input
                    onDone()
                },
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_pencil),
                    contentDescription = stringResource(Res.string.age_gate_dob_type_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider()
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val rowsAbove = ((maxHeight / rowHeight).toInt() - 2).coerceIn(0, ROWS_ABOVE)
            val firstYear = chosenYear ?: (today.year - ADULT_AGE - rowsAbove * YEAR_COLUMNS)
            LazyVerticalGrid(
                columns = GridCells.Fixed(YEAR_COLUMNS),
                state = remember(firstYear) { LazyGridState(firstVisibleItemIndex = firstYear - MIN_DOB_YEAR) },
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.testTag(DOB_YEARS_TAG),
            ) {
                items(count = years.count(), key = { it }) { index ->
                    val year = MIN_DOB_YEAR + index
                    DobYear(
                        year = year,
                        selected = year == chosenYear,
                        height = rowHeight,
                        onClick = {
                            val month = dobFromUtcMillis(state.displayedMonthMillis).month
                            state.displayedMonthMillis = LocalDate(year, month, 1).toUtcMillis()
                            onDone()
                        },
                    )
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun DobYear(
    year: Int,
    selected: Boolean,
    height: Dp,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(MaterialTheme.shapes.extraLarge)
                .selectable(selected = selected, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = year.toString(),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) colors.onPrimary else colors.onSurface,
            softWrap = false,
            modifier =
                Modifier
                    .background(if (selected) colors.primary else Color.Transparent, MaterialTheme.shapes.extraLarge)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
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
