package id.nearyou.app.location

import id.nearyou.app.timeline.LocationProvider
import id.nearyou.distance.LatLng
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLLocationAccuracyReduced
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.timeIntervalSinceDate
import platform.Foundation.timeIntervalSinceNow
import platform.darwin.NSObject
import kotlin.time.Duration
import kotlin.time.DurationUnit

/**
 * iOS real [LocationProvider] actual — **reduced** accuracy (coarse; `kCLLocationAccuracyReduced`),
 * when-in-use only (no background/"Always" authorization — that lives in
 * `IosLocationPermissionController`).
 *
 * Acquisition is **bounded and stale-tolerant** (`mobile-location-acquisition-tuning`):
 * - A recent `CLLocationManager.location` (its `timestamp` younger than
 *   [LocationTuning.maxCachedFixAge]) is reused first — a recent cached fix costs no cold
 *   `requestLocation()`.
 * - Otherwise a one-shot `requestLocation()` wrapped in [withTimeoutOrNull] at
 *   [LocationTuning.acquisitionTimeout] — a defensive ceiling just above `requestLocation()`'s internal
 *   ~10s self-timeout (the native `didFailWithError` path normally fires first). On expiry it resolves
 *   to the existing [LocationUnavailableException]; a delivered `didFailWithError` likewise surfaces
 *   [LocationUnavailableException], and so does a delivered position older than
 *   [LocationTuning.maxDeliveredFixAge], because iOS can answer with an old one.
 *
 * The coordinate (and the cached fix's `timestamp`) are used to satisfy the request ONLY — neither is
 * ever logged (`openspec/specs/mobile-location` § "Acquired coordinate is never logged"); this class
 * makes no logging/diagnostic call.
 */
@OptIn(ExperimentalForeignApi::class)
class IosLocationProvider : LocationProvider {
    // Main-confined (2026-06-10 audit, 07-#7): CLLocationManager delivers delegate callbacks on
    // the run loop of the creating thread — created off-main the one-shot callback never arrives
    // and every acquisition burns the full timeout. Works today only because all callers are
    // viewModelScope (Main); the wrap makes the requirement structural, not accidental, and keeps
    // the retained-delegate set main-thread-confined.
    override suspend fun current(): LatLng =
        withContext(Dispatchers.Main) {
            val manager = coarseLocationManager()

            manager.cachedFixWithin(LocationTuning.maxCachedFixAge)?.let { return@withContext it }

            withTimeoutOrNull(LocationTuning.acquisitionTimeout) {
                suspendCancellableCoroutine { cont ->
                    lateinit var delegate: OneShotLocationDelegate
                    delegate =
                        OneShotLocationDelegate { result ->
                            retainedLocationDelegates.remove(delegate)
                            if (cont.isActive) cont.resumeWith(result)
                        }
                    // CLLocationManager holds its delegate weakly; retain the delegate (and, transitively
                    // via the cancellation handler, the manager) through the suspension so the one-shot
                    // callback is not lost to deallocation.
                    retainedLocationDelegates.add(delegate)
                    manager.delegate = delegate
                    cont.invokeOnCancellation {
                        manager.delegate = null
                        retainedLocationDelegates.remove(delegate)
                    }
                    manager.requestLocation()
                }
            } ?: throw LocationUnavailableException()
        }

    override suspend fun lastKnown(): LatLng? =
        withContext(Dispatchers.Main) {
            coarseLocationManager().cachedFixWithin(LocationTuning.maxLastKnownFixAge)
        }
}

/** Every read goes through this: a user who switched on "Precise Location" must still send a coarse one. */
private fun coarseLocationManager(): CLLocationManager = CLLocationManager().apply { desiredAccuracy = kCLLocationAccuracyReduced }

/**
 * `CLLocationManager.location` when it is at most [maxAge] old, so a recent fix costs no cold
 * `requestLocation()`; `null` when there is no cached fix or it is out of that range. The coordinate and
 * the `timestamp` drive the reuse decision only — neither is logged.
 */
@OptIn(ExperimentalForeignApi::class)
private fun CLLocationManager.cachedFixWithin(maxAge: Duration): LatLng? {
    val cached = location ?: return null
    if (!cached.isWithin(maxAge)) return null
    val coordinate = cached.coordinate.useContents { latitude to longitude }
    return LatLng(lat = coordinate.first, lng = coordinate.second)
}

/** True when this fix is at most [maxAge] old; a `timestamp` in the future (clock skew) is refused. */
internal fun CLLocation.isWithin(maxAge: Duration): Boolean = -timestamp.timeIntervalSinceNow in 0.0..maxAge.toDouble(DurationUnit.SECONDS)

/** Unlike [isWithin] this accepts a `timestamp` in the future: a brand-new fix can be slightly ahead of the phone's clock. */
internal fun CLLocation.isOlderThan(
    maxAge: Duration,
    now: NSDate = NSDate(),
): Boolean = now.timeIntervalSinceDate(timestamp) > maxAge.toDouble(DurationUnit.SECONDS)

/**
 * One-shot `CLLocationManagerDelegate`: forwards the first `didUpdateLocations` / `didFailWithError`
 * to [onComplete] as a [Result] (a position that is too old as a failure), detaching itself from the
 * manager so the manager fires once.
 */
@OptIn(ExperimentalForeignApi::class)
internal class OneShotLocationDelegate(
    private val onComplete: (Result<LatLng>) -> Unit,
) : NSObject(), CLLocationManagerDelegateProtocol {
    override fun locationManager(
        manager: CLLocationManager,
        didUpdateLocations: List<*>,
    ) {
        manager.delegate = null
        val location = didUpdateLocations.lastOrNull() as? CLLocation
        if (location == null || location.isOlderThan(LocationTuning.maxDeliveredFixAge)) {
            onComplete(Result.failure(LocationUnavailableException()))
        } else {
            val coordinate = location.coordinate.useContents { latitude to longitude }
            onComplete(Result.success(LatLng(lat = coordinate.first, lng = coordinate.second)))
        }
    }

    override fun locationManager(
        manager: CLLocationManager,
        didFailWithError: NSError,
    ) {
        manager.delegate = null
        onComplete(Result.failure(LocationUnavailableException(didFailWithError.localizedDescription)))
    }
}

/** Strong references to in-flight one-shot delegates (CLLocationManager keeps its delegate weak). */
@OptIn(ExperimentalForeignApi::class)
private val retainedLocationDelegates = mutableSetOf<OneShotLocationDelegate>()
