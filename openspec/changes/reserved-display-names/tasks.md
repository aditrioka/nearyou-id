## 1. Backend: the check

- [x] 1.1 New `user/ReservedDisplayNames.kt`: the three lists, the look-alike table and `isReserved(name)` (design D1-D3).
- [x] 1.2 `UserProfileUpdateRepository.storedDisplayName(userId)`: own-row read, used only after a match (D4).
- [x] 1.3 `UserProfileUpdateService`: the check after the length guard and before moderation, `Result.NameReserved`, and the slot handed back when the read or the write fails on a server fault (D4, D5).
- [x] 1.4 `UserProfileUpdateRoutes`: `400 display_name_reserved` with a Bahasa message, content-free log event.

## 2. Backend: signup

- [x] 2.1 `UsernameGenerator`: remove the unused `displayNameOverride`; the display name is always the generated username (D7).

## 3. Mobile

- [x] 3.1 `ProfileEditOutcome.NameReserved` and its mapping in `ProfileEditRepository`.
- [x] 3.2 `EditProfileError.NAME_RESERVED`, the view-model branch, the inline message and the name field's error state. One string in `:shared:resources`.

## 4. Tests (one per spec'd scenario)

- [x] 4.1 `ReservedDisplayNamesTest`: the table of names that must fail, the table of names that must pass, every look-alike, the time bound, and every word combination of the signup word list.
- [x] 4.2 `UserProfileUpdateRoutesTest`: own code and no write; the order against the length guard and moderation; invisible characters; bio-only edit with a reserved stored name, then a new reserved name; reserved words in the bio; a reserved name spends a slot; a read fault does not.
- [x] 4.3 `SignupFlowTest`: display name equals username, also with an extra `display_name` key in the body.
- [x] 4.4 `ProfileEditRepositoryTest`, `EditProfileViewModelTest` and `EditProfileScreenTest`: the new outcome, the message, the field error state, and both cleared on edit.

## 5. Docs

- [x] 5.1 `docs/02` § Content limits, `docs/05` (`display_name` note) and `docs/06` § Profile Text Moderation: one sentence each.

## 6. Verification

- [ ] 6.1 Local gate per `docs/13` § 4 and § 5 on fresh containers, Android unit tests, and the iOS tests plus framework link.
- [ ] 6.2 Local end-to-end check on the Android emulator against a local backend, before and after. Evidence goes to the session notes folder and is never committed.
- [x] 6.3 `openspec validate reserved-display-names --strict`.
- [ ] 6.4 At archive: refresh the Purpose of `openspec/specs/profile-edit/spec.md` by hand.
