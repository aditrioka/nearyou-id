package id.nearyou.app.ui.components

import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The relative-age ladder's boundaries (`mobile-design-system` § "Post and notification times render as relative
 * ages"), one test per spec scenario. `now` and the zone are injected, so the host's clock and time zone never
 * matter (CI runs in UTC, the operator's Mac in WIB). Names stay comma-free for Kotlin/Native.
 */
class RelativeAgeTest {
    private val wib = TimeZone.of("Asia/Jakarta")
    private val now = Instant.parse("2026-12-12T05:00:00Z") // 12.00 WIB

    private fun age(
        instant: Instant,
        at: Instant = now,
    ) = relativeAge(instant.toString(), at, wib)

    @Test
    fun underAMinute_andAFutureInstant_readAsJustNow() {
        assertEquals(RelativeAge.JustNow, age(now))
        assertEquals(RelativeAge.JustNow, age(now - 59.seconds))
        assertEquals(RelativeAge.JustNow, age(now + 3.minutes)) // clock skew: never "-3 mnt"
    }

    @Test
    fun minuteAndHourBoundaries_floor() {
        assertEquals(RelativeAge.Minutes(1), age(now - 60.seconds))
        assertEquals(RelativeAge.Minutes(59), age(now - 59.minutes - 59.seconds))
        assertEquals(RelativeAge.Hours(1), age(now - 60.minutes))
        assertEquals(RelativeAge.Hours(23), age(now - 23.hours - 59.minutes))
    }

    @Test
    fun elapsedHours_winOverACrossedMidnight() {
        // 23.50 WIB on the 11th, seen at 08.00 WIB on the 12th: "8 j", not "Kemarin".
        assertEquals(
            RelativeAge.Hours(8),
            relativeAge("2026-12-11T16:50:00Z", Instant.parse("2026-12-12T01:00:00Z"), wib),
        )
    }

    @Test
    fun past24Hours_theLocalCalendarDayDecides() {
        assertEquals(RelativeAge.Yesterday, age(now - 24.hours)) // "23 j" ends here: exactly 24 h → yesterday
        assertEquals(RelativeAge.Yesterday, relativeAge("2026-12-11T00:00:00Z", now, wib)) // 07.00 WIB yesterday, 29 h
        assertEquals(RelativeAge.Days(2), relativeAge("2026-12-10T05:00:00Z", now, wib))
        assertEquals(RelativeAge.Days(6), relativeAge("2026-12-06T05:00:00Z", now, wib))
    }

    @Test
    fun theCalendarDayIsTheZonesDay_notUtc() {
        // 30 h before 12.00 WIB on the 12th is 06.00 WIB on the 11th → yesterday in WIB; in UTC the same pair is
        // 23.00 on the 10th vs 05.00 on the 12th → 2 days.
        val instant = (now - 30.hours).toString()
        assertEquals(RelativeAge.Yesterday, relativeAge(instant, now, wib))
        assertEquals(RelativeAge.Days(2), relativeAge(instant, now, TimeZone.UTC))
    }

    @Test
    fun sevenDaysAndOlder_readAsADate() {
        assertEquals(RelativeAge.Date(5, Month.DECEMBER, null), relativeAge("2026-12-05T05:00:00Z", now, wib))
        assertEquals(RelativeAge.Date(11, Month.JUNE, 2025), relativeAge("2025-06-11T05:00:00Z", now, wib))
    }

    @Test
    fun theDateRungsYear_isTheLocalYear() {
        // 31 Dec 2025 18.00 UTC is 1 Jan 2026 01.00 WIB: the current local year, so no year is shown.
        assertEquals(RelativeAge.Date(1, Month.JANUARY, null), relativeAge("2025-12-31T18:00:00Z", now, wib))
    }

    @Test
    fun aValueThatIsNotAFullInstant_hasNoRelativeAge() {
        assertNull(relativeAge("2026-07-01", now, wib))
        assertNull(relativeAge("", now, wib))
    }
}
