## Why

A user cannot change their display name or write a bio. The profile is read-only: no backend writer exists for `users.display_name` / `users.bio`, and the Settings "Edit profil" row still says "Segera hadir". The username half of profile editing already shipped (`premium-username-customization`); this change ships the other half so every user can present themselves. Tracked by [#259](https://github.com/aditrioka/nearyou-id/issues/259).

## What Changes

- **Backend:** new `PATCH /api/v1/user/profile` with body `{ "displayName": "…", "bio": "…" }` (camelCase, matching the profile read wire). It writes the caller's own `users.display_name` + `users.bio` (identity from the JWT `sub` only, no `user_id` parameter).
  - Display name is required: 1–50 code points after NFKC + trim. Bio is optional: up to 160 code points; absent / null / blank clears it to `NULL`.
  - Length checks go through the shared `ContentLengthGuard` (new keys `user.display_name` = 50, `user.bio` = 160), so the existing `content_empty` / `content_too_long` 400 envelope applies.
  - Both fields pass the Layer 1 (profanity) + Layer 2 (UU ITE) keyword moderation. Any hit rejects the whole save with the existing 400 `content_moderated_profanity` and writes nothing (the username moderation precedent; profile fields have no hide surface).
  - `200` echoes the stored values. A 4 KiB request-body cap answers `413`; an unparseable body answers `400 invalid_request`.
- **Mobile:** a new **Edit Profil** screen (mockup frame 8). It's a full-screen dialog: ✕ close + **Simpan** in the top bar, letter avatar, an outlined "Nama tampilan" field with a `/50` counter, an outlined "Bio" field with the "Ceritakan dirimu singkat" supporting text and a `/160` counter, and the location privacy note.
  - It prefills from the self profile read and saves through a new `ProfileEditRepository` (sealed outcome).
  - On success it closes; the self profile already re-reads on resume.
  - Entry points: a full-width "Edit Profil" tonal button on the **self** profile (mockup frame 3), and the Settings AKUN "Edit profil" row (replacing "Segera hadir").
  - No camera badge or avatar upload: image upload is deferred by operator decision (scope cut 2026-12-03).
- **Admin:** the per-user page `/admin/users/{id}` shows the user's **bio** in the Profile card, so an operator triaging a report about profile text can read it.
- **Docs:** `docs/06` § Content Moderation gains a "Profile text moderation" paragraph; `docs/02` § profile content limits notes the edit endpoint.

## Capabilities

### New Capabilities
- `profile-edit`: the self-profile write — `PATCH /api/v1/user/profile` (validation, moderation, response contract) and the mobile Edit Profil screen with its two entry points.

### Modified Capabilities
- `mobile-profile`: the "Edit-profile and suspension countdown are deferred" requirement drops the edit-profile deferral (the self profile now renders the "Edit Profil" button); the suspension-countdown deferral stays.
- `mobile-settings`: the AKUN "Edit profil" row opens the Edit Profil screen instead of the "coming soon" notice.
- `admin-user-management`: the Profile card also renders `bio`.

## Impact

- **Backend:** new `user/UserProfileUpdateRoutes.kt` + service + repository; `guard/ContentLengthGuard.kt` registry; `Application.kt` wiring. No Flyway migration (`display_name VARCHAR(50)` and `bio VARCHAR(160)` exist since V2).
- **Admin:** `admin/usermanagement/UserProfileRepository.kt`, `templates/admin/user-profile.peb`.
- **Mobile:** new `data/profile/` edit client + repository, new `screens/profileedit/` screen + VM + UiState, a new `EditProfileRoute` NavKey (registered for iOS serialization), `ProfileScreen` self button, `SettingsScreen` row, `AppShellScreen` + `AppEntryProvider` wiring, Koin bindings, `:shared:resources` strings.
- **Invariants:** content-length guard (new keys); neither field is on the username or privacy-flag write allowlist, so no annotation. Profile reads are uncached, so there is no cache to bust.
- **Overlap:** PRs #602 / #603 also touch `SettingsScreen.kt` (different rows).
