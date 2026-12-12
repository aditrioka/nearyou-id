package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import id.nearyou.app.theme.NearYouTheme
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The copy and the minute tick of [relativeAgeLabel] (`mobile-design-system` § "Post and notification times render
 * as relative ages"): every rung in the compact and sentence forms, the non-instant fallback, and a visible label
 * advancing "1 mnt" → "2 mnt" on its own. The ladder's boundaries are [RelativeAgeTest]'s; the default time zone is
 * pinned to WIB here so the calendar rungs never depend on the host (CI runs in UTC).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class RelativeAgeLabelTest {
    private val now = Instant.parse("2026-12-12T05:00:00Z") // 12.00 WIB
    private val fixedClock =
        object : Clock {
            override fun now(): Instant = this@RelativeAgeLabelTest.now
        }
    private val ages =
        listOf(
            now - 30.seconds,
            now - 5.minutes,
            now - 2.hours,
            // 12.00 WIB yesterday.
            now - 1.days,
            now - 3.days,
            // 2 Dec, this year.
            now - 10.days,
            Instant.parse("2025-06-11T05:00:00Z"),
        )
    private lateinit var hostZone: TimeZone

    @Before
    fun pinZone() {
        hostZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Jakarta"))
    }

    @After
    fun restoreZone() = TimeZone.setDefault(hostZone)

    private fun rendersEach(
        form: RelativeAgeForm,
        expected: List<String>,
    ) = runComposeUiTest {
        setContent {
            NearYouTheme(darkTheme = false) {
                Column { ages.forEach { Text(relativeAgeLabel(it.toString(), fixedClock, form)) } }
            }
        }
        expected.forEach { onNodeWithText(it).assertExists() }
    }

    @Test
    fun eachRung_rendersItsCompactCopy() =
        rendersEach(RelativeAgeForm.COMPACT, listOf("Baru saja", "5 mnt", "2 j", "Kemarin", "3 hr", "2 Des", "11 Jun 2025"))

    @Test
    fun eachRung_rendersItsSentenceCopy() =
        rendersEach(
            RelativeAgeForm.SENTENCE,
            listOf("baru saja", "5 menit lalu", "2 jam lalu", "kemarin", "3 hari lalu", "2 Des", "11 Jun 2025"),
        )

    @Test
    fun aValueThatIsNotAFullInstant_rendersItsDatePortion() =
        runComposeUiTest {
            setContent { NearYouTheme(darkTheme = false) { Text(relativeAgeLabel("2026-07-01", fixedClock)) } }
            onNodeWithText("2026-07-01").assertExists()
        }

    @Test
    fun aVisibleLabel_advancesEachMinute() =
        runComposeUiTest {
            var current = now
            val movingClock =
                object : Clock {
                    override fun now(): Instant = current
                }
            mainClock.autoAdvance = false
            setContent {
                NearYouTheme(darkTheme = false) { Text(relativeAgeLabel((now - 90.seconds).toString(), movingClock)) }
            }
            mainClock.advanceTimeByFrame()
            onNodeWithText("1 mnt").assertExists()
            current += 1.minutes
            mainClock.advanceTimeBy(60_000)
            onNodeWithText("2 mnt").assertExists()
        }
}
