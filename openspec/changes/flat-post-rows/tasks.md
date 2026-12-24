Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`; a new test file with a Compose host goes into the Release exclude list.

## 1. Post row (spec `mobile-post-card`, design D1 to D4)

- [x] 1.1 `:shared:resources`: text styles `rowText`, `rowMeta`, `rowSmall` and `stateTitle`; string `post_card_action_like_count`.
- [x] 1.2 `PostCardTest`: one-line identity, the order in which handle and name give way at both text scales, badge and age in full, avatar and name open the profile, the free space beside the age opens the post. Then `PostIdentity.kt`.
- [x] 1.3 `PostCardTest`: full width without gaps, equal glyph distances at 360 and 411 dp with and without counts, target sizes, counts only above zero, `likeCount` null, the edited label in the location line and alone, the five spoken parts. Then `PostCard.kt`.
- [x] 1.4 Callers of the shared parts keep working: `SearchResultCard`, `EmbeddedPostCard`, post detail.

## 2. Feed list and states (spec `mobile-design-system`, design D5, D6)

- [x] 2.1 `ListStatesTest`: first sentence as title with one spoken string, own title, icon and rings, buttons, scrolling at 200% in a low space, loading rows without a spinner and as high as a post. Then `ListStates.kt`, the `ic_cloud_off` icon.
- [x] 2.2 `PostFeedListTest`: the first row starts at the top edge. Then `PostFeedList.kt`.
- [x] 2.3 The three feeds, the guest feed and the profile lists use icons, rings and buttons from the kit; the private state copies in the feed screens go. A test on Beranda measures the centering between tabs and bottom bar.

## 3. Sekitar outside Indonesia (spec `mobile-nearby-timeline`, design D7)

- [x] 3.1 `NearbyTimelineRepositoryTest` and `NearbyTimelineUiStateTest`: the code maps to `OutsideRegion`, other 400s to `Error`. Then repository, outcome and UI state.
- [x] 3.2 `NearbyTimelineScreenTest`: text, button to Global, pull to refresh. Then the screen, string `nearby_outside_region`, icon `ic_globe`.

## 4. User row, ad, login sheet, composer button (specs `mobile-design-system`, `mobile-ads`, `mobile-home-tab-host`, design D8)

- [x] 4.1 `UserRowTest`: long name at 200% keeps badge and control, one target. Then `UserRow.kt`.
- [x] 4.2 `TimelineAdsScreenTest`: the label on the headline's line, kept with a long headline. Then `NativeAdCard.kt` and `NativeAdSurface` for Android and iOS.
- [x] 4.3 `LoginWallSheet` on the shared bottom sheet, with the kit's text styles.
- [x] 4.4 The composer button as a `primary` circle.

## 5. Docs and mockup board

- [x] 5.1 `docs/03-UX-Design.md` (post row, empty states, loading), `docs/11-Engineering-Standards.md` § 2.1.
- [x] 5.2 `dev/mockups/nearyou-screens-mockup.html`: every frame with post rows or the composer button, a new frame 26 for list states; README inventory. The detail (7) and chat (5) frames keep the old card until their own changes.

## 6. Gates

- [x] 6.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the three mobile unit test variants.
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 7. Verification

- [ ] 7.1 Android emulator on a local backend with made-up users: before and after, light and dark, text at 100% and 200%, loading, empty, failed and outside Indonesia; the density targets of the mockup (first post at 144 dp, four whole posts); the other screens that use the shared pieces; the opening motion recorded from the second opening on.
- [ ] 7.2 iPhone simulator, once for both changes: bottom bar above the home indicator, bars that hide and return, the radius sheet, opening and going back.
- [ ] 7.3 One general review pass; `openspec validate --strict`; Purpose texts of the changed specs; archive with the TBD-Purpose grep empty.
