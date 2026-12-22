package id.nearyou.app.timeline

import id.nearyou.distance.LatLng

/**
 * Supplies the viewer coordinate for the Nearby fetch. Reuses `id.nearyou.distance.LatLng` (already
 * a dependency via `:shared:distance`).
 *
 * The **production** Koin binding consumers inject (the unqualified `LocationProvider`) is the
 * `mobile-location-acquisition-tuning` `CachingLocationProvider` decorator (bound in `mobileModule`),
 * which wraps the real platform device-location provider — `AndroidLocationProvider`
 * (`FusedLocationProviderClient`, coarse) / `IosLocationProvider` (`CLLocationManager`, when-in-use) —
 * now bound behind a `named("deviceLocation")` qualifier in each `platformModule`. A real provider signals
 * "permission granted but no fix" via `LocationUnavailableException` rather than a sentinel coordinate.
 * The Nearby screen gates the fetch on a granted location permission ahead of calling
 * [NearbyTimelineRepository].
 * [StubLocationProvider] is retained as the test double.
 */
interface LocationProvider {
    suspend fun current(): LatLng

    /**
     * The position the system already holds, up to 24 hours old, or `null`. Starts no acquisition. ONLY for
     * reading the Nearby feed after [current] failed; a post must never be placed at it, so
     * `CreatePostRepository` does not call this (`nearby-missing-position` design D1).
     */
    suspend fun lastKnown(): LatLng?
}

/**
 * Fixed-coordinate stub returning Jakarta `LatLng(-6.2, 106.8)`. Retained as the **test double** after
 * `mobile-location-permission-flow` swapped the production binding to the real platform providers
 * (`openspec/specs/mobile-location` § "Production binds the caching decorator over the real provider;
 * stub retained for tests").
 * Deliberately references NO platform location/permission API (`FusedLocationProviderClient`,
 * `CLLocationManager`, `ACCESS_FINE_LOCATION`) — those live in the androidMain/iosMain actuals.
 */
class StubLocationProvider : LocationProvider {
    override suspend fun current(): LatLng = LatLng(lat = -6.2, lng = 106.8)

    override suspend fun lastKnown(): LatLng? = null
}
