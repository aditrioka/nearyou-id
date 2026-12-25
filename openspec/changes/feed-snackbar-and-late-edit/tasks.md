## 1. The snackbar (spec `mobile-home-tab-host`, design D1)

- [x] 1.1 `HomeTabHostScreenTest`: the message stands above the button on the three feeds at font scale 1.0, 1.3 and 2.0; seen failing on the old layout. In a tablet window it stays at the bottom.
- [x] 1.2 `LocalFeedButtonSpace` in `TimelineActionsOverlay.kt`, provided by `HomeScreen`.

## 2. The late save (spec `mobile-post-editing`, design D2)

- [x] 2.1 `PostChangesCrossSurfaceTest`: a save after the read, during the read, a failed second read, another post; seen failing on the old code.
- [x] 2.2 `PostDetailViewModel` follows `PostChanges`.

## 3. Gates

- [x] 3.1 `ktlintCheck detekt :lint:detekt-rules:test` and the mobile unit test variants.
- [x] 3.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 4. Verification

- [ ] 4.1 Before and after in the app, light and dark, font scale 1.0 and 2.0.
- [x] 4.2 Independent review of the diff, findings applied.
