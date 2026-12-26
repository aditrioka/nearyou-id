package id.nearyou.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.date_day_month
import id.nearyou.resources.generated.resources.date_day_month_year
import id.nearyou.resources.generated.resources.date_today
import id.nearyou.resources.generated.resources.date_yesterday
import id.nearyou.resources.generated.resources.month_short_agu
import id.nearyou.resources.generated.resources.month_short_apr
import id.nearyou.resources.generated.resources.month_short_des
import id.nearyou.resources.generated.resources.month_short_feb
import id.nearyou.resources.generated.resources.month_short_jan
import id.nearyou.resources.generated.resources.month_short_jul
import id.nearyou.resources.generated.resources.month_short_jun
import id.nearyou.resources.generated.resources.month_short_mar
import id.nearyou.resources.generated.resources.month_short_mei
import id.nearyou.resources.generated.resources.month_short_nov
import id.nearyou.resources.generated.resources.month_short_okt
import id.nearyou.resources.generated.resources.month_short_sep
import id.nearyou.resources.generated.resources.time_ago_days
import id.nearyou.resources.generated.resources.time_ago_days_sentence
import id.nearyou.resources.generated.resources.time_ago_hours
import id.nearyou.resources.generated.resources.time_ago_hours_sentence
import id.nearyou.resources.generated.resources.time_ago_just_now
import id.nearyou.resources.generated.resources.time_ago_just_now_sentence
import id.nearyou.resources.generated.resources.time_ago_minutes
import id.nearyou.resources.generated.resources.time_ago_minutes_sentence
import id.nearyou.resources.generated.resources.time_ago_yesterday_sentence
import id.nearyou.resources.generated.resources.weekday_short_fri
import id.nearyou.resources.generated.resources.weekday_short_mon
import id.nearyou.resources.generated.resources.weekday_short_sat
import id.nearyou.resources.generated.resources.weekday_short_sun
import id.nearyou.resources.generated.resources.weekday_short_thu
import id.nearyou.resources.generated.resources.weekday_short_tue
import id.nearyou.resources.generated.resources.weekday_short_wed
import kotlinx.coroutines.delay
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * ISO-8601 server instant → its calendar date in [zone], the device's time zone by default, or null when
 * [instantIso] is not a full instant. A bare `substringBefore('T')` cut reads the UTC date, which is a day early
 * for an instant between 00:00 and 07:00 WIB (#507). [zone] is the test seam. [localDateLabel] renders it.
 */
fun localDate(
    instantIso: String,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): LocalDate? = Instant.parseOrNull(instantIso)?.toLocalDateTime(zone)?.date

/**
 * ISO-8601 server instant → its date in the device time zone as "5 Mei 2026". The ONE date label for every server
 * timestamp the app renders as a full date: chat and edit-history dates, the account-deletion restore-by and
 * data-export download-by deadlines, the privacy-flip deadline and the old-username release date. A value that is
 * not a full instant (a bare date, an empty string) falls back to its date portion, i.e. is returned unchanged.
 */
@Composable
fun localDateLabel(instantIso: String): String {
    val date = localDate(instantIso) ?: return instantIso.substringBefore('T')
    return stringResource(Res.string.date_day_month_year, date.day, stringResource(monthShortLabel(date.month)), date.year)
}

/**
 * ISO-8601 server instant → its local clock time in [zone] as "09.12" (24-hour `HH.mm`, the Indonesian
 * separator — the chat bubble / conversation-row time in mockup frames 2 + 5). Null when [instantIso] is not a
 * full instant.
 */
fun localTimeLabel(
    instantIso: String,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): String? =
    Instant.parseOrNull(instantIso)?.toLocalDateTime(zone)?.let { t ->
        t.hour.toString().padStart(2, '0') + "." + t.minute.toString().padStart(2, '0')
    }

/**
 * ISO-8601 server instant → its local month and year in [zone] ("2026-02-14T03:00:00Z" → FEBRUARY, 2026), or
 * null when [instantIso] is not a full instant. Feeds the profile header's "Gabung Feb 2026" (mockup frame 3)
 * through [monthShortLabel]; [zone] is the test seam.
 */
fun localMonthYear(
    instantIso: String,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): Pair<Month, Int>? = Instant.parseOrNull(instantIso)?.toLocalDateTime(zone)?.let { it.month to it.year }

/** The Indonesian short month name resource ("Jan" … "Mei" … "Des"). */
fun monthShortLabel(month: Month): StringResource =
    when (month) {
        Month.JANUARY -> Res.string.month_short_jan
        Month.FEBRUARY -> Res.string.month_short_feb
        Month.MARCH -> Res.string.month_short_mar
        Month.APRIL -> Res.string.month_short_apr
        Month.MAY -> Res.string.month_short_mei
        Month.JUNE -> Res.string.month_short_jun
        Month.JULY -> Res.string.month_short_jul
        Month.AUGUST -> Res.string.month_short_agu
        Month.SEPTEMBER -> Res.string.month_short_sep
        Month.OCTOBER -> Res.string.month_short_okt
        Month.NOVEMBER -> Res.string.month_short_nov
        Month.DECEMBER -> Res.string.month_short_des
    }

/**
 * How many calendar days in [zone] the instant's local date lies before [now]'s (0 = today, 1 = yesterday,
 * negative = a future date from a skewed clock). Null when [instantIso] is not a full instant. [now] and
 * [zone] are the test seams.
 */
fun localDaysAgo(
    instantIso: String,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault(),
): Int? {
    val date = localDate(instantIso, zone) ?: return null
    return date.daysUntil(now.toLocalDateTime(zone).date)
}

/**
 * The relative DAY of [instantIso] in the device time zone: today → "Hari ini", yesterday → "Kemarin", anything
 * else (or a value that is not a full instant) → the date. The chat thread's day chip (mockup frame 5).
 */
@Composable
fun relativeDayLabel(
    instantIso: String,
    now: Instant = Clock.System.now(),
): String =
    when (localDaysAgo(instantIso, now)) {
        null -> localDateLabel(instantIso)
        in Int.MIN_VALUE..0 -> stringResource(Res.string.date_today)
        1 -> stringResource(Res.string.date_yesterday)
        else -> localDateLabel(instantIso)
    }

/**
 * The relative day-or-time of [instantIso] in the device time zone: today → the clock time ("09.12"), yesterday →
 * "Kemarin", the rest of the past week → the short weekday ("Sel"), anything older → the date. A value that is not a
 * full instant renders its date portion. Only the conversation row's last-message time (mockup frame 2, a chat clock
 * label); how long ago a post / reply / edit / notification happened is [relativeAgeLabel].
 */
@Composable
fun relativeDayTimeLabel(
    instantIso: String,
    now: Instant = Clock.System.now(),
): String {
    val daysAgo = localDaysAgo(instantIso, now) ?: return localDateLabel(instantIso)
    return when {
        daysAgo <= 0 -> localTimeLabel(instantIso) ?: localDateLabel(instantIso)
        daysAgo == 1 -> stringResource(Res.string.date_yesterday)
        daysAgo < 7 -> stringResource(weekdayShortLabel(instantIso))
        else -> localDateLabel(instantIso)
    }
}

private fun weekdayShortLabel(instantIso: String): StringResource =
    when (Instant.parse(instantIso).toLocalDateTime(TimeZone.currentSystemDefault()).dayOfWeek) {
        DayOfWeek.MONDAY -> Res.string.weekday_short_mon
        DayOfWeek.TUESDAY -> Res.string.weekday_short_tue
        DayOfWeek.WEDNESDAY -> Res.string.weekday_short_wed
        DayOfWeek.THURSDAY -> Res.string.weekday_short_thu
        DayOfWeek.FRIDAY -> Res.string.weekday_short_fri
        DayOfWeek.SATURDAY -> Res.string.weekday_short_sat
        DayOfWeek.SUNDAY -> Res.string.weekday_short_sun
    }

/**
 * How long ago an instant was, as a rung of the ONE relative-age ladder (`mobile-design-system` § "Post and
 * notification times render as relative ages"). [relativeAgeLabel] maps it to copy.
 */
sealed interface RelativeAge {
    data object JustNow : RelativeAge

    data class Minutes(val count: Int) : RelativeAge

    data class Hours(val count: Int) : RelativeAge

    data object Yesterday : RelativeAge

    data class Days(val count: Int) : RelativeAge

    /** Seven or more local days ago: a date, [year] null when it is [now]'s local year ("11 Jun" vs "11 Jun 2025"). */
    data class Date(val day: Int, val month: Month, val year: Int?) : RelativeAge
}

/**
 * The relative-age rung of [instantIso] at [now], or null when it is not a full instant. Elapsed time decides first
 * (under 1 min, a future instant from clock skew included → [RelativeAge.JustNow]; under 1 h → floored minutes;
 * under 24 h → floored hours, so 23.50 yesterday seen at 08.00 is "8 j"), then local calendar days in [zone]: 1 →
 * [RelativeAge.Yesterday], 2–6 → [RelativeAge.Days], 7+ → [RelativeAge.Date]. [now] and [zone] are the test seams.
 */
fun relativeAge(
    instantIso: String,
    now: Instant,
    zone: TimeZone = TimeZone.currentSystemDefault(),
): RelativeAge? {
    val instant = Instant.parseOrNull(instantIso) ?: return null
    val elapsed = now - instant
    return when {
        elapsed < 1.minutes -> RelativeAge.JustNow
        elapsed < 1.hours -> RelativeAge.Minutes(elapsed.inWholeMinutes.toInt())
        elapsed < 24.hours -> RelativeAge.Hours(elapsed.inWholeHours.toInt())
        else -> {
            val date = instant.toLocalDateTime(zone).date
            val today = now.toLocalDateTime(zone).date
            // ponytail: clamp — a 25 h DST day could put 24 h+ on the same date; Indonesia has no DST.
            when (val days = maxOf(1, date.daysUntil(today))) {
                1 -> RelativeAge.Yesterday
                in 2..6 -> RelativeAge.Days(days)
                else -> RelativeAge.Date(date.day, date.month, date.year.takeIf { it != today.year })
            }
        }
    }
}

/** Where a [relativeAgeLabel] sits: a meta line ("· 5 mnt", frames 1/4/7) or inside a sentence ("Diposting dari …, 5 menit lalu"). */
enum class RelativeAgeForm { COMPACT, SENTENCE }

/**
 * How long ago [instantIso] was, as Bahasa Indonesia copy in [form] ([relativeAge] at [clock]'s now, device time
 * zone). The label re-reads [clock] once a minute while composed, so a visible "5 mnt" becomes "6 mnt" with no
 * reload (the minute-tick idiom of `DailyCapUpsellDialog`); leaving composition stops it. A value that is not a
 * full instant renders its date portion ([localDateLabel]).
 */
@Composable
fun relativeAgeLabel(
    instantIso: String,
    clock: Clock = Clock.System,
    form: RelativeAgeForm = RelativeAgeForm.COMPACT,
): String {
    val now by produceState(clock.now(), clock) {
        while (true) {
            value = clock.now() // read first: a new clock (the key) is current at once, not up to 60 s later
            delay(60_000)
        }
    }
    val sentence = form == RelativeAgeForm.SENTENCE
    return when (val age = relativeAge(instantIso, now)) {
        null -> localDateLabel(instantIso)
        RelativeAge.JustNow -> stringResource(if (sentence) Res.string.time_ago_just_now_sentence else Res.string.time_ago_just_now)
        is RelativeAge.Minutes ->
            stringResource(if (sentence) Res.string.time_ago_minutes_sentence else Res.string.time_ago_minutes, age.count)
        is RelativeAge.Hours -> stringResource(if (sentence) Res.string.time_ago_hours_sentence else Res.string.time_ago_hours, age.count)
        RelativeAge.Yesterday -> stringResource(if (sentence) Res.string.time_ago_yesterday_sentence else Res.string.date_yesterday)
        is RelativeAge.Days -> stringResource(if (sentence) Res.string.time_ago_days_sentence else Res.string.time_ago_days, age.count)
        is RelativeAge.Date -> {
            val month = stringResource(monthShortLabel(age.month))
            if (age.year == null) {
                stringResource(Res.string.date_day_month, age.day, month)
            } else {
                stringResource(Res.string.date_day_month_year, age.day, month, age.year)
            }
        }
    }
}
