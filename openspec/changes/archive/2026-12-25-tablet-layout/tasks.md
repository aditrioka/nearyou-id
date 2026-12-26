Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest` with a tablet window size; a new test file with a Compose host goes into the Release exclude list.

## 1. Navigation host and column (spec `mobile-app-scaffold`, design D1 to D4)

- [x] 1.1 `AppNavHost` in `screens/routing`: takes over `NavDisplay` from `App.kt`; `TestNavHost` calls it. No change of behavior, all existing tests pass.
- [x] 1.2 `ShellState` in `screens/shell`, created by the host once per session and used by the shell. The tests for kept sections, process death and back to Beranda pass unchanged.
- [x] 1.3 `AppNavHostTest`: tablet window yes and no (411x914, 914x411, 800x1280, 1280x800), column width and place on Beranda, a post and sign-in, a resized window keeps the page and a typed reply. Then the tablet rule and the column decorator.
- [x] 1.4 `NavTransitionsTest`: the fade on a tablet, there and back. Then `NavTransitions.kt`.

## 2. Side bar (specs `mobile-home-tab-host`, `mobile-guest-browse`, design D2, D5)

- [x] 2.1 `AppNavHostTest`: content and order, no bottom bar, logo bar or second button, 48 dp targets at both text sizes, the bar keeps its place while a post opens. Then `SideBar`, with the items of the bottom bar.
- [x] 2.2 Taps: a section closes the pages above, the selected section only closes them and then scrolls to the top, the button per section, no second copy of a page, no answer while a page is being written.
- [x] 2.3 Badges with a page open: push arrival and return to the foreground. A new session starts on Beranda.
- [x] 2.4 The feed tabs stay on a tablet; Beranda draws no button of its own.
- [x] 2.5 The guest home: `GuestHomeScreenTest` for the side bar and the login sheet from it.

## 3. Pesan in two columns (spec `mobile-chat`, design D6; after PR #762 is on `main`)

- [x] 3.1 Tests for every scenario of the requirement. Then the scene strategy, `ConversationListScreen` (marked row, no button of its own on a tablet) and `ChatThreadScreen` without a back button beside the list.
- [x] 3.2 The list and the count follow the open conversation.
- [x] 3.3 `:shared:resources`: string `chat_pane_empty`.

## 4. Docs and mockup board

- [x] 4.1 `docs/03-UX-Design.md` (tablet), `docs/11-Engineering-Standards.md` (navigation host, side bar).
- [x] 4.2 `dev/mockups/nearyou-screens-mockup.html`: a tablet frame for Beranda, a post and Pesan; README inventory.

## 5. Gates

- [x] 5.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the three mobile unit test variants.
- [x] 5.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 6. Verification (after PRs #759, #761 and #762 are on `main`)

- [x] 6.1 Android tablet emulator on a local backend with made-up users, before and after, lying and upright, light and dark, text at 100% and 200%: every page of the app, the loading, empty and failed states, the keyboard in the composer, a reply and a conversation, rotation.
- [x] 6.2 The phone layout on the emulator is unchanged.
- [x] 6.3 iPhone simulator: every screen of the redesign once.
- [x] 6.4 One general review pass; `openspec validate --strict`; Purpose texts of the changed specs; archive with the TBD-Purpose grep empty.
