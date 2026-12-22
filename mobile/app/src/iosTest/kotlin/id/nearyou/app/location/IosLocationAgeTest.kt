package id.nearyou.app.location

import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationCoordinate2DMake
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** The two age limits of [IosLocationProvider] on a real `CLLocation` (`nearby-missing-position`). */
@OptIn(ExperimentalForeignApi::class)
class IosLocationAgeTest {
    private fun positionAged(age: Duration): CLLocation =
        CLLocation(
            coordinate = CLLocationCoordinate2DMake(latitude = -7.25, longitude = 112.75),
            altitude = 0.0,
            horizontalAccuracy = 1_000.0,
            verticalAccuracy = -1.0,
            timestamp = NSDate.dateWithTimeIntervalSinceNow(-age.toDouble(DurationUnit.SECONDS)),
        )

    private fun CLLocation.isFresh() = isWithin(LocationTuning.maxCachedFixAge)

    private fun CLLocation.isUsableAsOlder() = isWithin(LocationTuning.maxLastKnownFixAge)

    @Test
    fun a_12_minute_old_position_is_not_fresh_but_is_usable_as_the_older_one() {
        assertFalse(positionAged(12.minutes).isFresh())
        assertTrue(positionAged(12.minutes).isUsableAsOlder())
    }

    @Test
    fun a_recent_position_is_fresh() = assertTrue(positionAged(30.seconds).isFresh())

    @Test
    fun a_position_older_than_a_day_or_from_the_future_is_refused_at_both_limits() {
        for (age in listOf(25.hours, (-5).minutes)) {
            assertFalse(positionAged(age).isFresh(), "age $age")
            assertFalse(positionAged(age).isUsableAsOlder(), "age $age")
        }
    }
}
