## 1. Reproduce first

- [x] 1.1 `NearbyTimelineRepositoryTest`: `current()` throws and `lastKnown()` is `null` → `PositionUnavailable`, zero requests; `current()` throws and `lastKnown()` returns a position → `Loaded` with `fromLastKnownPosition = true`, one request with that position. Replaces "a position failure is Loaded wrapping NetworkError". Write them against the smallest compiling seam and keep the red output for the PR
- [x] 1.2 `AndroidLocationProviderTest` (Robolectric, fake `FusedLocationProviderClient`): a system position of 12 minutes and no new one → `current()` throws `LocationUnavailableException`, `lastKnown()` returns it

## 2. Position

- [x] 2.1 `LocationProvider.lastKnown(): LatLng?` without a default body; `StubLocationProvider` and the three test doubles return what their tests need; `LocationTuning.maxLastKnownFixAge = 24.hours` (design D1, D2)
- [x] 2.2 `CachingLocationProvider.lastKnown()`: pass through, keep nothing
- [x] 2.3 `AndroidLocationProvider.lastKnown()`: `lastLocation` with the existing age check taking the limit as a parameter; the client becomes a constructor parameter so that 1.2 can replace it
- [x] 2.4 `IosLocationProvider.lastKnown()` on the main dispatcher: `CLLocationManager.location` with the existing age check taking the limit as a parameter and accepting an age equal to it, as Android does, extracted so that `iosTest` can call it with a `CLLocation`
- [x] 2.5 KDoc in `LocationTuning`, `LocationProvider`, `LocationUnavailableException` and both providers says the new rule

## 3. Nearby

- [x] 3.1 `NearbyTimelineOutcome.PositionUnavailable` and `Loaded.fromLastKnownPosition` (default `false`)
- [x] 3.2 `NearbyTimelineRepository.loadFirstPage`: fresh, then older, then `PositionUnavailable`; a cancellation is rethrown from both reads; any other failure of `lastKnown()` counts as `null`; the diagnostic stays type-only
- [x] 3.3 `nearbyTimelineUiState`: the new state, and the mark on `Content`, `SoftLimit` and `Empty`
- [x] 3.4 Strings `position_unavailable` and `nearby_last_position_notice` in `strings.xml`
- [x] 3.5 `NearbyTimelineScreen`: the missing-position state through the shared text-plus-button layout, and the line under the radius slider (design D3, D4)
- [x] 3.6 Comments that call a missing position the network error: `NearbyTimelineViewModel`, `NearbyTimelineScreen`, `NearbyTimelineFlow`, and in the tests `NearbyTimelineViewModelTest` (two places) and `FakeNearbyTimelineFlow`

## 4. Composer

- [x] 4.1 `PostCreationOutcome.PositionUnavailable`, `PostCreationBanner.POSITION_UNAVAILABLE`, the mapping in `CreatePostRepository` and the banner with "Coba lagi" in `PostCreationScreen` (design D5)

## 5. Tests

- [x] 5.1 `NearbyTimelineRepositoryTest`: a fresh position → not marked and `lastKnown()` not called; `lastKnown()` throws → `PositionUnavailable`; a cancellation from either read propagates; `loadMore` reads no position
- [x] 5.2 `CachingLocationProviderTest`: `lastKnown()` returns the wrapped provider's value; a `current()` after it still asks the device; a held warm position stays as it is
- [x] 5.3 `AndroidLocationProviderTest`: exactly 24 hours → returned; a moment older → `null`; a timestamp in the future → `null`; nothing held → `null`; a failed platform read → `null`; `lastKnown()` starts no `getCurrentLocation`
- [x] 5.4 `iosTest`: a `CLLocation` of 12 minutes is refused at the 90-second limit and accepted at 24 hours; older than 24 hours and in the future are refused
- [x] 5.5 `LocationSourceGuardTest`: the no-logging scan covers the older position; no file other than the Nearby repository, the interface and the providers calls `lastKnown()`
- [x] 5.6 `NearbyTimelineUiStateTest`: `PositionUnavailable` → its state; the mark on `Content`, `SoftLimit` and `Empty`, and `false` by default
- [x] 5.7 `NearbyTimelineViewModelTest`: a refresh that gets a fresh position removes the mark; appending a page and removing a card keep it; retry from the missing-position state fetches again at the selected radius, and a 403 on that retry still raises the upsell (`mobile-nearby-radius-slider`)
- [x] 5.8 `NearbyTimelineScreenTest` and `NearbyLocationGateScreenTest`: the missing-position text and "Coba lagi", without the network text, and the tap and the pull gesture each fetch again; the gate test gets the outcome `PositionUnavailable` from its fake flow instead of an exception, which only reaches the ViewModel's catch-all; the line with cards, with the soft limit and with the empty state; no line with a fresh position
- [x] 5.9 `CreatePostRepositoryTest`: granted and no fresh position, while the provider holds an older one → `PositionUnavailable`, zero requests, `lastKnown()` called zero times; another exception → `LocationUnavailable`
- [x] 5.10 `PostCreationUiStateTest` and `PostCreationScreenTest`: the new banner, its text and "Coba lagi", which submits again; the permission banner keeps its text and "Buka Pengaturan"
- [x] 5.11 `NearbyTimelineFlowIosTest` and `PostCreationFlowIosTest`: the missing-position text on iOS
- [x] 5.12 iOS limit for a delivered position (design D7): `LocationTuning.maxDeliveredFixAge`, `CLLocation.isOlderThan` and the check in the one-shot delegate. `IosLocationAgeTest`: exactly 30 minutes and 5 seconds in the future → accepted, a millisecond over → refused; the delegate refuses 31 minutes and uses 12 minutes and 5 seconds in the future. `LocationSourceGuardTest` pins the check

## 6. Docs

- [x] 6.1 docs/03 § Location Permission: no fresh position → the older one with the line; none → the message; a post needs a fresh one
- [x] 6.2 At archive: the Purpose text of `mobile-nearby-timeline` says "six explicit states"; it becomes seven, with the missing position

## 7. Verification

- [x] 7.1 Local gate: `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` on throwaway containers, and `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [x] 7.2 iOS locally: `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 7.3 Implementation review by one general reviewer
- [x] 7.4 Android emulator against a local backend, old and new build: location on with a position older than 90 seconds and no new one, and location switched off, in Nearby and in the composer; light and dark. Images stay outside the repository
- [x] 7.5 iOS simulator: a position older than 90 seconds and no new one, and no position held. If the older position is not readable there, say so in design § Risks
- [x] 7.6 After 5.12: the local gate, the mobile tests and the iOS tests again, and a short review of that change
