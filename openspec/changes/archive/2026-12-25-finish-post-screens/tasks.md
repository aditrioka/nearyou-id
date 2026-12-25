## 1. The editor's focus (spec `mobile-post-editing`, design D1)

- [x] 1.1 `EditPostScreenTest`: the field has the focus, the cursor stands behind the text, the screen has its name; `PlainTextField` tells of every changed text and not of a moved cursor.
- [x] 1.2 `rememberWritingFocus` in `PostWriting.kt`, used by `PostCreationScreen` (its tests unchanged) and `EditPostScreen`; the cursor position in `PlainTextField`.
- [x] 1.3 With a screen reader on, the field waits for the name of the screen: `rememberWritingFocus`, one test for each writing screen.

## 2. A post on its way (spec `mobile-post-creation`, design D2)

- [x] 2.1 `PostCreationViewModelTest`: the submit runs to its end after the ViewModel is cleared, and only a success calls `onPosted`, the one of the current composition; an image upload stops; `HomeTabHostScreenTest`: the Nearby feed loads once more when the post arrives, after the composer closed and while it slides away.
- [x] 2.2 `NonCancellable` in `PostCreationViewModel`, `onPosted` through `PostCreationScreen` to `AppEntryProvider.kt`.

## 3. Post detail (spec `mobile-post-detail`, design D3 and D4)

- [x] 3.1 `PostDetailViewModelTest`, `PostDetailScreenTest`, `PostDetailApiTest`, `SinglePostApiClientTest`: the city from the freshness read, no `/likes/count` request; the tests of the removed request go.
- [x] 3.2 `cityName` from the freshness read into the UI state; the count request and its types removed.
- [x] 3.3 The composer paragraph of `docs/03-UX-Design.md`.

## 4. Gates

- [x] 4.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the three mobile unit test variants.
- [x] 4.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 5. Verification

- [x] 5.1 On Android with a local backend and invented accounts: the focus and the keyboard in the editor, light and dark; the composer closed while a post is on its way, and the feed after it; the editor closed while a save is on its way; a search result whose read failed gets its city; the server log shows no `/likes/count`. TalkBack: the name of the editor and the question about unsaved changes.
- [x] 5.2 Independent review of the diff, findings applied.
