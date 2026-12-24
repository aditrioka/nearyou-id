Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`; a new `*ScreenTest` file goes into the Release exclude list.

## 1. Shared pieces (spec `mobile-design-system`, design D6, D7)

- [ ] 1.1 `:shared:resources`: text styles `topBarTitle` and `feedTab`; strings `section_search`, `radius_sheet_title`, `radius_change_cd`; icons for the selected search item and the down arrow; remove strings that lose their last use.
- [ ] 1.2 `NearYouTopBarTest`: height at both font scales, title start with and without a button, insets once, long title keeps the action. Then `ui/components/NearYouTopBar.kt`.
- [ ] 1.3 `NearYouBottomSheetTest`: at rest after 250 ms, gone after 200 ms, back closes it. Then `ui/components/NearYouBottomSheet.kt`.

## 2. Cari as a section (specs `mobile-home-tab-host`, `mobile-search`, design D2)

- [ ] 2.1 `SectionSerializationTest` covers `Cari`; `NavKeySerializationTest` loses `SearchRoute`.
- [ ] 2.2 `SearchViewModelTest`: the tier is read again on each opening unless known Premium, a failed repeat keeps the gate, the countdown goes on. Then `SearchViewModel`.
- [ ] 2.3 `SearchScreenTest` without a route: no back button, no focus on opening, a new search starts at the top. Then `SearchScreen` as an inset-free body.
- [ ] 2.4 `AppShellScreenTest`: Cari renders the search field and pushes nothing; query and position return; a tap on the open item scrolls up; Android back selects Beranda. Then `AppShellScreen`, `AppEntryProvider`; delete `SearchRoute`, `onOpenSearch`.
- [ ] 2.5 `SearchFlowIosTest` and `AppShellFlowIosTest` follow.

## 3. Bottom bar and logo bar (specs `mobile-home-tab-host`, `mobile-design-system`, `mobile-guest-browse`)

- [ ] 3.1 `AppShellScreenTest`: five named items in order without visible labels, 48 dp at both font scales, filled glyph and selected state, contrast, dot and number with their spoken text; the logo bar has no action. Then `SectionBar`, `HomeBrandTopBar`.
- [ ] 3.2 `GuestHomeScreenTest`: same frame, Cari opens the login wall with the search title. Then `GuestHomeScreen`.

## 4. Feed tabs and radius sheet (specs `mobile-home-tab-host`, `mobile-nearby-radius-slider`, `mobile-nearby-timeline`, design D3, D4)

- [ ] 4.1 `HomeTabHostScreenTest`: whole labels and sideways scroll at 200%, no scroll at 360 dp with "Sekitar 100 km", the open tab comes into view, one semantics node per tab, the underline follows the pager. Then `HomeFeedTabRow`; the guest home passes no radius.
- [ ] 4.2 Screen tests for the radius: tab text with and without permission, first tap opens the feed and the second the sheet, a Premium selection updates the tab, a Free drag goes back and upsells, the sheet's own Premium button, nothing for Premium or unknown tier, back closes the sheet, the slider's spoken value. Then `NearbyTimelineScreen` and `HomeScreen`.

## 5. Bars that hide (spec `mobile-home-tab-host`, design D1)

- [ ] 5.1 `HidingBarsTest` (common): follow 1:1, reveal before the list moves, settle by last direction, a new touch stops it, nothing without scroll room or with a screen reader. Then `ui/components/HidingBars.kt`.
- [ ] 5.2 `AppShellScreenTest`: hidden bars give their room to the feed, the composer button stays on screen, the bars return on scroll up, pager move, tap on Beranda, section change and error state; kept positions do not depend on them; other sections keep the bar; sideways swipe and slanted scroll with hidden bars. Then the shell, `HomeScreen`, `PostFeedList`.
- [ ] 5.3 The guest home hides its bars the same way.
- [ ] 5.4 `rememberScreenReaderOn` for Android and iOS.

## 6. Transitions (spec `mobile-app-scaffold`, design D5)

- [ ] 6.1 `NavTransitionsTest`: push and pop at half time and at the end, a new root fades. Then `screens/routing/NavTransitions.kt` and `App.kt`.

## 7. Docs and mockup board

- [ ] 7.1 `docs/03-UX-Design.md` (foundation section, search, Pesan, login wall), `docs/11-Engineering-Standards.md` § 2.3, § 2.8 and Pattern Registry.
- [ ] 7.2 `dev/mockups/nearyou-screens-mockup.html`: the frames with a top bar of Beranda, a bottom bar or the radius; README inventory.

## 8. Gates and verification

- [ ] 8.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the three mobile unit test variants.
- [ ] 8.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [ ] 8.3 Android emulator on a local backend with made-up users: before and after, light and dark, text at 100% and 200%, loading, empty and error; hiding bars, sheet, transitions, predictive back, "remove animations", TalkBack on. The iPhone check follows once for the whole redesign, in the tablet stage.
- [ ] 8.4 One general review pass; `openspec validate --strict`; Purpose texts of the changed specs; archive with the TBD-Purpose grep empty.
