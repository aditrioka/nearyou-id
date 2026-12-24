## 1. Shared pieces

- [ ] 1.1 `PillButtonTest` first (height at 100% and 200%, touch target, both looks), then `ui/components/PillButton.kt`; `FollowToggle` drawn with it
- [ ] 1.2 `PostFeedList`: optional list state and vertical arrangement; `LetterAvatar`: optional size of the initials. Defaults leave every other caller unchanged

## 2. Profil

- [ ] 2.1 `ProfileScreenTest`: header order, one name, star without the word, counts in one line, bar after scrolling, gear in every state, kebab in the bar, actions and counts at 200% on 320 dp, states centered and reachable
- [ ] 2.2 Header in two list items, inline counts, actions beside the avatar
- [ ] 2.3 Bars of the own and of another user's profile; dialogs hoisted to the screen
- [ ] 2.4 Tabs with the look of the feed tabs; states with icons, centered in the space below the header

## 3. Edit Profil

- [ ] 3.1 `EditProfileScreenTest`: bar, hint only while empty, labels and counters at 200%
- [ ] 3.2 Bar with "Simpan", 68 dp avatar, flat fields

## 4. Pengikut and Mengikuti

- [ ] 4.1 `FollowListViewModelTest` and `FollowListScreenTest`: owner's name, failed name read, states from the kit, button look
- [ ] 4.2 Owner's name in the ViewModel, `NearYouTopBar`, tab look, states from the kit

## 5. Cari

- [ ] 5.1 `SearchScreenTest`: field inside the bar, flat rows, centered states, gate with icon, empty copy
- [ ] 5.2 Field in `NearYouTopBar`, flat result rows, states from the kit, block of users without a second line

## 6. Copy, docs and mockup board

- [ ] 6.1 `strings.xml`: remove `follow_list_title` and `profile_premium_badge`, reword `search_empty_results`
- [ ] 6.2 `docs/02` § Profile screen, `docs/03` § Profile Tabs and § Search UX, `docs/11` § 2.1 / § 4 (`PillButton`)
- [ ] 6.3 Mockup board: the frames of Profil (own and other), Edit Profil, Pengikut and Cari

## 7. Gates

- [ ] 7.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [ ] 7.2 Mobile unit tests (dev debug, dev release, staging debug)
- [ ] 7.3 `iosSimulatorArm64Test` and `linkDebugFrameworkIosSimulatorArm64`

## 8. Verification

- [ ] 8.1 Emulator: before and after of the four screens in light and dark, at 100% and 200%, with loading, empty, failed, private and gate states; results as text in the PR body
- [ ] 8.2 One general review, findings applied
