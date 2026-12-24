Order within a section: the test first, seen failing, then the code. "Screen tests" are Robolectric tests in `mobile/app/src/androidUnitTest`; a new test file with a Compose host goes into the Release exclude list.

## 1. Like count (specs `post-likes`, `mobile-post-card`, `mobile-post-detail`, design D1, D2)

- [x] 1.1 DTO tests for the three timelines, guest and single post: key present, zero, missing. Then the DTOs, UI models and card mappings.
- [x] 1.2 A common test for the shared like change: up, down, same state twice, not known, zero. Then the function and its four callers.
- [x] 1.3 ViewModel tests: the number follows a like and returns after a rate limit, a gone post and a network error.
- [x] 1.4 `PostDetailRoute.likeCount` with its old-payload test; every entry passes it (feeds, guest, profile, notification, search). Post detail: seed, failed request, late answer.

## 2. Shared pieces (spec `mobile-post-card`, design D3, D4, D8)

- [x] 2.1 `PostCardTest`: the location line at 200% text has no dot at the end or start of a line. Then `PostIdentity.kt`.
- [x] 2.2 `PostIdentityText` without a handle, the card's action usable by post detail.
- [x] 2.3 `:shared:resources`: two text styles, strings. `PlainTextField`, the bar button and the counter.

## 3. Post detail (spec `mobile-post-detail`)

- [x] 3.1 `PostDetailScreenTest`: action order and distances, spoken labels, counts. Then `PostDetailHeader.kt`.
- [x] 3.2 Reply rows: full width, name line, kebab in the corner, long name at 200%, states from the kit. Then `PostDetailReplies.kt`.
- [x] 3.3 Reply field: send icon inside the pill, grows with the text, counter. Then `PostDetailComposer.kt`.

## 4. Composer (specs `mobile-post-creation`, `mobile-image-attachment`, design D5, D6)

- [x] 4.1 `PostCreationScreenTest`: focus on entry, bar contents and order, image icon enabled and disabled, error scrolled into view. Then `PostCreationScreen.kt`.
- [x] 4.2 The question before a draft is lost: ✕ and system back, with and without text, both answers. Then the dialog.

## 5. Edit, edit history, Mengikuti text (specs `mobile-post-editing`, `mobile-following-timeline`, design D7)

- [x] 5.1 `EditPostScreenTest`: title, field, counter. Then `EditPostScreen.kt`.
- [x] 5.2 History as a sheet: rows, states, back closes only the sheet. Then `EditHistorySheet.kt`.
- [x] 5.3 "Lihat Sekitar atau Global dulu." in the string, its comment and the three tests.

## 6. Docs, mockup board, gates

- [x] 6.1 `docs/03-UX-Design.md`; frames 6 and 7 of `dev/mockups/nearyou-screens-mockup.html`; README if the inventory changes.
- [x] 6.2 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the three mobile unit test variants.
- [x] 6.3 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 7. Verification

- [x] 7.1 Android emulator on a local backend with made-up users: before and after, light and dark, text at 100% and 200%, loading, empty and failed; like and unlike with the number on a feed and on post detail, a failed like, the keyboard on entry, a draft kept and thrown away with ✕, the back button and the back gesture, back on the edit history.
- [x] 7.2 One general review pass; `openspec validate --strict`; Purpose texts of the changed specs; archive with the TBD-Purpose grep empty.
