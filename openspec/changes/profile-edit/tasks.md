## 1. Backend — profile write endpoint

- [x] 1.1 Register `user.display_name` = 50 and `user.bio` = 160 in `installContentLengthGuard()` (replace the "register in later changes" note)
- [x] 1.2 Add `UserProfileUpdateRequest` / `UserProfileUpdateResponse` DTOs (camelCase, `bio: String?`)
- [x] 1.3 Add `UserProfileUpdateRepository` — `UPDATE users SET display_name = ?, bio = ? WHERE id = ?` on the bounded JDBC dispatcher
- [x] 1.4 Add `UserProfileUpdateService` — sanitize (D2), guard both keys, moderate once outside the connection, map Reject/Flag to `ContentModeratedProfanityException`, then write
- [x] 1.5 Add `UserProfileUpdateRoutes` — `PATCH /api/v1/user/profile` under `AUTH_PROVIDER_USER`, 4096-byte `contentLength` guard → 413, unparseable body → `400 invalid_request`, principal-only identity, content-free logs
- [x] 1.6 Wire the service + routes in `Application.kt` (shared `TextModerator`, `ContentLengthGuard`, JDBC dispatcher)
- [x] 1.7 Backend tests (DB-tagged route spec): valid save + echo; bio absent/null/blank → NULL; extra `userId` key ignored (other row unchanged); 401 without token; blank name → `content_empty`; 50 vs 51 emoji code points; 161-code-point bio; control-char sanitizing; 413 / missing field / non-JSON → row unchanged; profanity in name → 400 + no queue row + keyword absent from body; UU ITE flag in bio → 400 + no queue row; clean text → 200
- [x] 1.8 Unit tests for the sanitizer (display-name whitespace runs, bio CRLF/CR, control-char removal, newline-run collapse)
- [x] 1.9 Review fix: the `UPDATE` only touches a live row (`deleted_at IS NULL`); no row → `401 token_revoked`; test the tombstoned row is not rewritten
- [x] 1.10 Review fix (D9): failed-save cap 10/h on the shared `RateLimiter` (slot before checks, released on success) → `429` + `Retry-After` + `rate_limited`; route test with a small cap
- [x] 1.11 Review fix: sanitizers strip `\p{Cf}` except ZWJ and treat U+2028 / U+2029 as line breaks; tests (ZWSP-split keyword caught, zero-width-only name → `content_empty`, bidi + separators, ZWJ kept); non-string `displayName` → `invalid_request`

## 2. Admin — bio on the user page

- [x] 2.1 `UserProfileRepository.loadProfile` selects `bio`; `UserProfile.bio: String?`
- [x] 2.2 `user-profile.peb` renders a "Bio" row in the Profile card (autoescaped, em dash when null, line breaks preserved via CSS `pre-wrap` in `admin.css` + re-pinned SHA256SUMS if the stylesheet is pinned)
- [x] 2.3 Admin test: bio rendered escaped; NULL bio shows the placeholder

## 3. Mobile — data seam

- [x] 3.1 `data/profile/ProfileEditApiClient` (+ DTOs, value-typed `ProfileEditApiResult`) and `ProfileEditFlow` / `ProfileEditOutcome` / `ProfileEditRepository`
- [x] 3.2 Koin bindings (`single<ProfileEditFlow>`) in the app module
- [x] 3.3 commonTest: camelCase request body + blank bio sent as null; status → outcome table (200, 400 moderated, 400 too-long, 413, 429, 500, transport)
- [x] 3.4 `429` → `ProfileEditOutcome.RateLimited` → its own inline message (`profile_edit_error_rate_limited`); VM + screen tests

## 4. Mobile — Edit Profil screen

- [x] 4.1 Generate the frame-8 and frame-3 measurement annexes (`dev/scripts/mockup-measure.sh`) and render the frames
- [x] 4.2 `:shared:resources` strings: title, field labels, bio supporting text, privacy note, close content description, edit-button label, moderated / invalid / load-error messages
- [x] 4.3 `screens/profileedit/EditProfileUiState.kt` — phases + pure `editProfileUiState(...)` projection (code-point counters, over-limit flags, dirty check, `saveEnabled`)
- [x] 4.4 `EditProfileViewModel` — self-id resolve + prefill read, retry, field handlers, synchronous in-flight claim, `NonCancellable` PATCH leg, `saved` one-shot, inline error state
- [x] 4.5 `EditProfileScreen` per frame 8 (top bar ✕ + title + filled "Simpan"; letter avatar, no camera badge; two outlined fields with counters + supporting text; privacy note; scroll + IME padding; light/dark)
- [x] 4.6 commonTest: projection gate table; VM prefill, retry after a failed read, double-tap → one save, each outcome's state
- [x] 4.7 Robolectric `EditProfileScreenTest` (add to the Release-variant exclude): prefill + counters, gate, success → `onSaved` once, moderated/invalid/network messages keep text, retry, no username / camera control

## 5. Mobile — navigation + entry points

- [x] 5.1 `EditProfileRoute` NavKey + `AppNavSerialization` registration + `AppEntryProvider` entry (pop on close / save)
- [x] 5.2 `ProfileScreen`: self-only full-width "Edit Profil" `FilledTonalButton` + `onEditProfile`; thread it through `AppShellScreen` and the `HomeRoute` entry
- [x] 5.3 `SettingsScreen`: AKUN "Edit profil" row → `onOpenEditProfile` (no longer `onComingSoon`); wire in `AppEntryProvider`
- [x] 5.4 Tests: `ProfileScreenTest` self shows button + invokes callback, other-user has none; `SettingsScreen` row pushes `EditProfileRoute` without "Segera hadir"; nav serialization round-trip; `[HomeRoute, EditProfileRoute]` pops to `[HomeRoute]` on save
- [x] 5.5 Update the existing tests that assert the old behaviour (self profile has no edit control; "Edit profil" is a deferred row) — none asserted either (the deferred-row test uses "Kelola langganan"); the new positive + other-user negative cases cover it
- [x] 5.6 Review fix: the "Edit Profil" button carries the frame-3 edit icon (`ic_edit`); the self-profile test asserts no suspension field; a self `ProfileRoute` overlay pushes `EditProfileRoute` (host test); the save gate compares trimmed values

## 6. Docs

- [x] 6.1 `docs/06` § Content Moderation: "Profile text moderation" paragraph (Layer 1 + 2 reject on any hit, no queue row, no Layer 3)
- [x] 6.2 `docs/02` § content limits: note the `PATCH /api/v1/user/profile` writer
- [x] 6.3 `docs/05`: list the endpoint where the user write routes are listed (if such a list exists)
- [x] 6.4 Mockup board captions: frame 8 tagged shipped (no camera badge), frame 16 no longer lists "Edit profil" as "Segera hadir"

## 7. Verification

- [x] 7.1 Gate with fresh throwaway DB containers: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [x] 7.2 Mobile gate: `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [x] 7.3 `:mobile:app:iosSimulatorArm64Test`
- [x] 7.4 Review per CLAUDE.md lens rules (security-touching: content moderation + a write path → four lenses, two waves of two) — 2 rounds: wave 1 general + security-and-invariant, wave 2 code-correctness + test-coverage; 33 findings, 29 applied, blocking 5/5
- [x] 7.5 verify-loop on the Android emulator: open from the self profile and from Settings, edit + save, see the profile update, moderated + over-limit paths; light + dark screenshots
- [x] 7.6 verify-loop on the iOS simulator: open + save; screenshot
- [x] 7.7 Admin page with a bio rendered locally; screenshot
- [x] 7.8 Staging smoke moved to post-merge (operator decision 2026-12-05: staging smokes run on the automatic `main` deploy so branch deploys do not clobber each other) — recorded in the PR body as a post-merge step: unauth PATCH → 401, then the authed round-trip

## 8. Archive

- [ ] 8.1 Hand-edit the Purpose of `mobile-settings` (Edit profil is a backed row, not "Segera hadir"), `mobile-profile` (the self profile's Edit Profil entry) and `admin-user-management` (the bio row); write the new `profile-edit` Purpose; grep for "TBD - created by archiving"
