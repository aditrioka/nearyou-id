## ADDED Requirements

### Requirement: An older system position is readable apart from a fresh one

`LocationProvider` SHALL offer `suspend fun lastKnown(): LatLng?` next to `current()`, without a default body, so that the compiler asks every provider for it. It SHALL return the position that the operating system already holds when that position is at most **24 hours** old, and `null` otherwise: nothing held, too old, a timestamp in the future, or a failed platform read. It SHALL start no acquisition and SHALL NOT wait for a fix. Android SHALL read `FusedLocationProviderClient.lastLocation` and measure its age on the monotonic `elapsedRealtimeNanos` clock; iOS SHALL read `CLLocationManager.location` and measure its age from `timestamp`. The limit SHALL be one named constant in `LocationTuning`.

`current()` SHALL keep its rule: a position it reads from the system's store (`lastLocation`, `CLLocationManager.location`) is not returned past the 90-second window. A position that iOS delivers from `requestLocation()` has its own limit (§ "A position iOS delivers is refused past 30 minutes"). The caching decorator SHALL pass `lastKnown()` through to the wrapped provider and SHALL NOT keep the result, so a later `current()` does not return it from memory as a fresh one.

Only the Nearby feed SHALL call `lastKnown()`. Creating a post SHALL NOT (`mobile-post-creation` § "Outcome mapping …"). The older position is under the same rule as a fresh one: it is never logged.

#### Scenario: A 12-minute-old position is refused as fresh and offered as older
- **GIVEN** the Android provider over a fused client whose `lastLocation` is 12 minutes old and whose `getCurrentLocation` yields `null`
- **WHEN** `current()` and then `lastKnown()` are invoked
- **THEN** `current()` throws `LocationUnavailableException` AND `lastKnown()` returns that position without a further `getCurrentLocation` call

#### Scenario: The 24-hour limit holds on Android
- **GIVEN** the Android provider over a fused client whose `lastLocation` is exactly 24 hours old, one millisecond older than that, dated in the future, `null`, or a failed task
- **WHEN** `lastKnown()` is invoked for each
- **THEN** only the first returns the position; the others return `null` AND none throws

#### Scenario: The age limits hold on iOS
- **GIVEN** a `CLLocation` with a `timestamp` 12 minutes ago, one 25 hours ago, and one in the future
- **WHEN** the iOS provider's age check is applied with the 90-second limit and with the 24-hour limit
- **THEN** the 12-minute position is refused at 90 seconds and accepted at 24 hours AND the other two are refused at both

#### Scenario: The decorator does not turn an older position into a warm one
- **GIVEN** the caching decorator over a fake device source whose `current()` throws and whose `lastKnown()` returns a position
- **WHEN** `lastKnown()` is invoked and then `current()`
- **THEN** `lastKnown()` returns the position AND `current()` asks the device again and throws `LocationUnavailableException`

#### Scenario: Only Nearby uses it and no position is logged
- **WHEN** inspecting the mobile sources with comments stripped
- **THEN** outside the providers and the interface the only caller is `NearbyTimelineRepository` AND neither it nor the providers pass a position or its timestamp to a logging call

### Requirement: A position iOS delivers is refused past 30 minutes

iOS can answer `requestLocation()` with a position that is many minutes old. The iOS provider SHALL refuse a delivered position whose `timestamp` is more than **30 minutes** old: `current()` then throws the existing `LocationUnavailableException`, as when no position arrives. A position of exactly 30 minutes SHALL be accepted, and so SHALL one whose `timestamp` lies in the future, because a brand-new position can be slightly ahead of the phone's clock. The limit SHALL be one named constant in `LocationTuning`.

The rule holds for every caller of `current()`. After a refusal the Nearby feed goes on to `lastKnown()` (`mobile-nearby-timeline` § "Fetch outcome mapping …"), and creating a post sends nothing (`mobile-post-creation` § "Outcome mapping …").

#### Scenario: The 30-minute limit holds for a delivered position
- **GIVEN** a `CLLocation` whose `timestamp` is exactly 30 minutes ago, one a millisecond older than that, and one 5 seconds in the future
- **WHEN** the age check for delivered positions is applied
- **THEN** only the one older than 30 minutes is refused

#### Scenario: A refused position counts as no position
- **GIVEN** the one-shot delegate behind `requestLocation()`
- **WHEN** it receives a position 31 minutes old, one 12 minutes old, and one 5 seconds in the future
- **THEN** the first completes with `LocationUnavailableException` AND the other two complete with their coordinate

#### Scenario: The delivered position keeps its age check
- **WHEN** inspecting `IosLocationProvider` with comments stripped
- **THEN** it compares the delivered position with the `LocationTuning` constant for delivered positions

## MODIFIED Requirements

### Requirement: Location acquisition is bounded — no unbounded wait

The real device-location provider SHALL bound each acquisition so that a granted-but-no-timely-fix surfaces `LocationUnavailableException` within a bounded duration rather than waiting indefinitely. The Android provider SHALL pass a `CurrentLocationRequest` carrying `setDurationMillis(...)` to `getCurrentLocation` (so the request expires instead of hanging). The iOS provider SHALL bound its one-shot `requestLocation()` acquisition with a coroutine timeout as a defensive ceiling above `requestLocation()`'s internal ~10s self-timeout. On timeout the provider SHALL throw the **existing** `LocationUnavailableException` — NO new exception type is introduced. What the user then sees is each consumer's contract (`mobile-nearby-timeline` § "Fetch outcome mapping …", `mobile-post-creation` § "Outcome mapping …"); no consumer SHALL present it as a network failure.

#### Scenario: Android getCurrentLocation is duration-bounded
- **WHEN** inspecting `AndroidLocationProvider`
- **THEN** it builds a `CurrentLocationRequest` with `setDurationMillis(...)` and passes it to `getCurrentLocation` (NOT the 2-arg `getCurrentLocation(priority, token)` overload)

#### Scenario: iOS acquisition is timeout-bounded
- **WHEN** inspecting `IosLocationProvider`
- **THEN** the one-shot `requestLocation()` acquisition is wrapped in a coroutine timeout (e.g. `withTimeout`/`withTimeoutOrNull`) that resolves to `LocationUnavailableException` on expiry

#### Scenario: A delegate timeout surfaces as LocationUnavailableException through the decorator
- **GIVEN** the caching decorator wrapping a fake device source that throws `LocationUnavailableException` (the granted-but-no-fix path)
- **WHEN** `current()` is invoked with no valid warm fix held
- **THEN** `current()` throws `LocationUnavailableException` (the exception is propagated, not swallowed, and no stale/sentinel coordinate is returned)
