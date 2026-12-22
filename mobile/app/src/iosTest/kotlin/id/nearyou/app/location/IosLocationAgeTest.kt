package id.nearyou.app.location

import id.nearyou.distance.LatLng
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationCoordinate2DMake
import platform.CoreLocation.CLLocationManager
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeInterval
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** The age limits of [IosLocationProvider] on a real `CLLocation` (`nearby-missing-position`). */
@OptIn(ExperimentalForeignApi::class)
class IosLocationAgeTest {
    private fun positionAged(
        age: Duration,
        now: NSDate = NSDate(),
    ): CLLocation =
        CLLocation(
            coordinate = CLLocationCoordinate2DMake(latitude = -7.25, longitude = 112.75),
            altitude = 0.0,
            horizontalAccuracy = 1_000.0,
            verticalAccuracy = -1.0,
            timestamp = NSDate.dateWithTimeInterval(-age.toDouble(DurationUnit.SECONDS), sinceDate = now),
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

    @Test
    fun a_delivered_position_is_too_old_only_past_30_minutes() {
        val now = NSDate()

        fun tooOld(age: Duration) = positionAged(age, now).isOlderThan(LocationTuning.maxDeliveredFixAge, now)

        assertFalse(tooOld(30.minutes))
        assertTrue(tooOld(30.minutes + 1.milliseconds))
        assertFalse(tooOld((-5).seconds), "a brand-new fix can be slightly ahead of the phone's clock")
    }

    private fun resultOfDelivering(position: CLLocation): Result<LatLng>? {
        var result: Result<LatLng>? = null
        OneShotLocationDelegate { result = it }
            .locationManager(CLLocationManager(), didUpdateLocations = listOf(position))
        return result
    }

    @Test
    fun a_delivered_position_past_the_limit_counts_as_no_position() {
        val refused = resultOfDelivering(positionAged(31.minutes))
        assertIs<LocationUnavailableException>(refused?.exceptionOrNull())
    }

    @Test
    fun a_delivered_position_within_the_limit_or_slightly_in_the_future_is_used() {
        for (age in listOf(12.minutes, (-5).seconds)) {
            assertEquals(LatLng(lat = -7.25, lng = 112.75), resultOfDelivering(positionAged(age))?.getOrNull(), "age $age")
        }
    }
}
