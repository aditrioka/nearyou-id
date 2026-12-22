package id.nearyou.app.location

import android.location.Location
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.tasks.CancellationToken
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import id.nearyou.distance.LatLng
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val POSITION = LatLng(lat = -7.25, lng = 112.75)

/** A fused client holding [last]; a new position never arrives (`getCurrentLocation` yields `null`). */
private class NoNewFixClient(
    private val last: Task<Location>,
) : FusedLocationProviderClient by unused() {
    var acquisitions = 0
        private set

    override fun getLastLocation(): Task<Location> = last

    override fun getCurrentLocation(
        request: CurrentLocationRequest,
        token: CancellationToken?,
    ): Task<Location> {
        acquisitions++
        return Tasks.forResult(null)
    }
}

private fun unused(): FusedLocationProviderClient =
    Proxy.newProxyInstance(
        FusedLocationProviderClient::class.java.classLoader,
        arrayOf(FusedLocationProviderClient::class.java),
    ) { _, method, _ -> error("unexpected call: ${method.name}") } as FusedLocationProviderClient

/**
 * The two age limits of [AndroidLocationProvider] against a fake fused client (`nearby-missing-position`):
 * a position past 90 seconds is not fresh, but up to 24 hours it is readable as the older one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidLocationProviderTest {
    @BeforeTest
    fun bootTwoDaysAgo() = ShadowSystemClock.advanceBy(java.time.Duration.ofDays(2))

    private fun positionAged(age: Duration): Location =
        Location("fused").apply {
            latitude = POSITION.lat
            longitude = POSITION.lng
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - age.inWholeNanoseconds
        }

    private fun clientHolding(age: Duration) = NoNewFixClient(Tasks.forResult(positionAged(age)))

    /** Runs [block] to its end; Play Services delivers task results on the main looper. */
    private fun <T> run(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        shadowOf(Looper.getMainLooper()).idle()
        return checkNotNull(result) { "the provider did not finish" }.getOrThrow()
    }

    @Test
    fun `a 12-minute-old position is not fresh but is offered as the older one`() {
        val client = clientHolding(12.minutes)
        val provider = AndroidLocationProvider(client)

        assertFailsWith<LocationUnavailableException> { run { provider.current() } }
        assertEquals(1, client.acquisitions, "current() tried for a new position")

        assertEquals(POSITION, run { provider.lastKnown() })
        assertEquals(1, client.acquisitions, "lastKnown() starts no acquisition")
    }

    @Test
    fun `a position within 90 seconds is still fresh`() {
        assertEquals(POSITION, run { AndroidLocationProvider(clientHolding(89.seconds)).current() })
    }

    @Test
    fun `the older position ends at 24 hours`() {
        assertEquals(POSITION, run { AndroidLocationProvider(clientHolding(24.hours)).lastKnown() })
        assertNull(run { AndroidLocationProvider(clientHolding(24.hours + 1.milliseconds)).lastKnown() })
    }

    @Test
    fun `a position from the future - none at all - or a failed read is no older position`() {
        assertNull(run { AndroidLocationProvider(clientHolding((-1).minutes)).lastKnown() })
        assertNull(run { AndroidLocationProvider(NoNewFixClient(Tasks.forResult(null))).lastKnown() })
        assertNull(run { AndroidLocationProvider(NoNewFixClient(Tasks.forException(IllegalStateException("no store")))).lastKnown() })
    }
}
