## Context

- `users.display_name VARCHAR(50) NOT NULL` and `users.bio VARCHAR(160)` exist since V2. Signup fills `display_name` (`UsernameGenerator`, from the identity provider or the handle); nothing ever writes `bio`, so it is `NULL` for every account today.
- The profile read (`GET /api/v1/users/{id}`, `user-profile-read`) already returns `displayName` + `bio` (camelCase). Every other read of these fields (timelines, replies, search, chat lists, notifications) joins `users` live, so a write is visible everywhere on the next read. Chat embedded-post snapshots freeze the author's display name at share time on purpose (`chat-embedded-posts`); they are not updated.
- Profile reads are uncached (`docs/05` § Cache, #332 invariant), so there is no cache to bust.
- The username half shipped as `premium-username-customization` (Settings → Ganti username). Mockup frame 8 keeps the username out of Edit Profil by design.
- Mockup: frame 8 "Edit profil" (full-screen dialog) and frame 3's "Edit Profil" tonal button on the self profile. The Settings AKUN "Edit profil" row (frame 16) is a "Segera hadir" stub today.

## Goals / Non-Goals

**Goals:**
- Any signed-in user can change their display name and bio from the app, with the same length + keyword-moderation rails as other user text.
- The Edit Profil screen matches frame 8 and is reachable from both the self profile and Settings.
- An operator can read a user's bio on the admin user page.

**Non-Goals:**
- Avatar upload (the frame-8 camera badge). Image upload is deferred by operator decision (scope cut 2026-12-03); the screen renders the letter avatar only.
- Username editing (already shipped, Settings → Ganti username).
- An admin "reset profile text" action. It is not on the admin board (frame 6 lists warning / suspend / ban / shadow ban / unban), and the moderation posture below stores no keyword hit. A profile reported for text that passed the lists is handled with the existing report → account actions.
- Layer 3 (OpenAI) moderation of profile text. Its only remedy is auto-hiding a post; a profile field has no hide state. The username field set the same precedent (Layer 1 + 2 only).
- A rate limit. `docs/05` lists none for profile edits, the write is one row, and the same moderation oracle is already exposed by post create.

## Decisions

### D1 — Wire: `PATCH /api/v1/user/profile`, both editable fields per call

Body `{ "displayName": "<string>", "bio": "<string>" | null }`, camelCase (the profile read's casing, and the `hide-distance` / `private-profile` PATCH precedent). `displayName` is required; `bio` absent, `null` or blank stores `NULL` (the app-wide `Json { explicitNulls = false }` decodes an absent nullable key as `null`). The client always sends both fields, so the call replaces the editable pair. `200` echoes the stored values `{ "displayName", "bio"? }` (bio omitted when `NULL`).

*Alternative:* field-level optional patch (only present keys change). Rejected: distinguishing "absent" from "null" needs a `JsonElement` body, and the only client edits both fields together.

### D2 — Validation through the shared guard, with field sanitizing first

1. Body cap: a route-local `contentLength() > 4096` guard → `413` (docs/11 § 3.3: a route that needs less than the 64 KiB default keeps its own tighter guard). Unparseable / wrong-typed body → `400 {"error":{"code":"invalid_request"}}`.
2. Sanitize (server-authoritative; the client mirrors it only for its counter):
   - `displayName` is single-line: every run of ISO control characters (`\p{Cc}`, which includes `\n`, `\r`, `\t`) becomes one space.
   - `bio` keeps line breaks: `\r\n` / `\r` become `\n`; other `\p{Cc}` characters are removed; runs of 3+ newlines collapse to 2.
3. `ContentLengthGuard.enforce` with two new registry keys, `user.display_name` = 50 and `user.bio` = 160 (the guard's own KDoc reserved them). It NFKC-normalizes, trims, and counts code points. A blank display name → `400 content_empty`; over-limit → `400 content_too_long`. Bio is passed to the guard only when non-blank after sanitizing; otherwise it is `NULL`.

The DB `VARCHAR(n)` limits count characters, so a guard-passing value always fits.

### D3 — Moderation: any keyword hit rejects the save

`TextModerator.moderate(displayName + "\n" + bio)` runs once on the normalized text, outside any DB connection (docs/11 § 3.2, the `PostEditService` ordering). `Verdict.Reject` (profanity) **and** `Verdict.Flag` (UU ITE) both throw `ContentModeratedProfanityException` → the existing `400 content_moderated_profanity` envelope with the canonical Bahasa message; nothing is written and no `moderation_queue` row is created.

Why reject on Flag (posts soft-flag instead): a profile field has no hidden/queued state — a soft-flagged bio would be published to every viewer while waiting for review, and the admin has no action that clears it. The Premium username flow made the same call for the same reason (`docs/06` § Premium Username Moderation). No queue row: nothing is stored, so there is nothing for an admin to review; the matched keywords stay out of the response (bypass-oracle discipline). The `ContentWriteRequiresModerationRule` Detekt rule fences `INSERT … content` for posts/replies/chat only; it is not widened (an `UPDATE users` arm would need new PSI shapes). A route-level test asserts that a moderated save leaves the row unchanged instead.

### D4 — Backend layering

`UserProfileUpdateRoutes` (parse, body cap, principal) → `UserProfileUpdateService` (sanitize, guard, moderate) → `UserProfileUpdateRepository` (`UPDATE users SET display_name = ?, bio = ? WHERE id = ?` on the bounded JDBC dispatcher). Identity is the JWT principal only (no IDOR surface). Neither column is on the username or privacy-flag write allowlist, so no `@allow-*-write` annotation applies. Suspended / banned callers never reach the handler (the auth-boundary 403). A shadow-banned caller may edit; only they see the result.

### D5 — Mobile data seam

New `data/profile/ProfileEditApiClient` (DTOs colocated; value-typed `ProfileEditApiResult`) + `ProfileEditRepository` implementing a `ProfileEditFlow` seam, mapping each status to exactly one `ProfileEditOutcome`:
- `200` → `Saved(displayName, bio)`
- `400 content_moderated_profanity` → `Moderated`
- `400 content_empty` / `content_too_long` / `invalid_request`, `413` → `Invalid`
- `5xx`, transport, parse failure, any other status → `NetworkError` (a terminal `401` is handled by the `Auth` plugin's re-route; it also lands here).

The prefill read reuses the shipped `ProfileFlow.loadProfile(selfId)` + `SelfUserIdProvider` (the `UsernameCustomizationViewModel` precedent) — no second profile read client. New code goes under `data/profile/` and `screens/profileedit/` per docs/11 § 2.1.

### D6 — Mobile screen + VM

`EditProfileViewModel` (androidx `ViewModel`, `viewModel { }` in the Nav3 entry) exposes one `StateFlow<EditProfileUiState>`; a pure `editProfileUiState(...)` projection computes counters (code points via the shared `codePointLength()`), over-limit flags and `saveEnabled` (display name non-blank and ≤ 50, bio ≤ 160, changed from the loaded values, not saving). Phases: `Loading` → `Editing` (or `LoadError` with retry). The save claims the in-flight flag synchronously and runs the PATCH under `withContext(NonCancellable)` (docs/11 § 2.2 must-complete writes). `Saved` raises a one-shot `saved` flag; the screen shows nothing extra and calls `onSaved` (the host pops). Failures keep the typed text and show one inline message per outcome.

Layout per frame 8 (annex numbers applied at implementation): own `Scaffold`; top bar with ✕ (`IconButton`, close icon) + title "Edit Profil" + a filled "Simpan" button; centered 84 dp `LetterAvatar` (no camera badge); `OutlinedTextField` "Nama tampilan" (single line, counter `n/50` as supporting text), `OutlinedTextField` "Bio" (multi-line, supporting "Ceritakan dirimu singkat" + counter `n/160`), and the privacy note row. The screen scrolls and pads for the IME.

### D7 — Navigation

New parameterless `EditProfileRoute : NavKey` (registered in `AppNavSerialization` for iOS), pushed onto the root back stack above the shell — the `UsernameCustomizationRoute` precedent. Two entry points: the self `ProfileScreen` "Edit Profil" `FilledTonalButton` (full width, below the counts; self only) via a new `onEditProfile` callback threaded `AppEntryProvider` → `AppShellScreen` → `ProfileScreen`, and the Settings AKUN "Edit profil" row via `onOpenEditProfile`. On return, the self profile's existing `ON_RESUME` silent re-read shows the new values (docs/11 § 2.3, "data the overlay itself edited").

### D8 — Admin

`UserProfileRepository.loadProfile` selects `bio`; `UserProfile.bio: String?`; `user-profile.peb` adds a "Bio" row to the Profile card (autoescaped, `—` when null, `white-space: pre-wrap` so line breaks show; `<br>` not needed since the value is a single print tag).

### Standards conformance

- **State holder (docs/11 § 2.2):** androidx `ViewModel` + one `StateFlow` + pure projection; one-shots as state fields; must-complete write under `NonCancellable`.
- **Navigation (§ 2.3):** `@Serializable` NavKey registered in the polymorphic module; refresh-after-overlay via the existing `ON_RESUME` re-read.
- **Data layer (§ 2.6):** `ApiClient` + `Repository` + sealed `Outcome`, shared `HttpClient`, wire-truth DTOs.
- **Backend layering (§ 3.1–3.3):** Routes → Service → Repository, bounded dispatcher, StatusPages envelope, route-local tighter body cap.
- **Shared components:** `LetterAvatar`, `codePointLength()`, the `ContentLengthGuard` registry, `TextModerator`, `ContentModeratedProfanityException`.
- No deviation from the Pattern Registry.

### Cross-layer scope (docs/12)

| Layer | Ships here |
|---|---|
| Backend | `PATCH /api/v1/user/profile` + wire contract |
| Mobile | Edit Profil screen, both entry points, client DTOs, strings |
| Admin | Bio row on `/admin/users/{id}` |
| Read paths | None change: every read of `display_name` / `bio` joins `users` live; the profile read already carries both fields |

No layer is deferred. iOS is verified on the simulator (no apple-paid dependency).

## Risks / Trade-offs

- [NFKC can expand a code point (e.g. U+FDFA → 18 characters), so a client-side count ≤ 50 can still fail the server guard] → the server answer is authoritative; the client maps `content_too_long` to the `Invalid` message.
- [PR #602 rewrites the same `mobile-settings` "Backed rows…" requirement] → at archive time, rebase onto `origin/main` and re-base the MODIFIED block on the then-live text.
- [A UU ITE false positive blocks a legitimate bio] → the user can rephrase; the same trade-off is accepted for usernames. The lists are admin-editable.

## Migration Plan

No migration. Deploy order is free: the new route is additive, and an older app never calls it. Rollback = revert the PR (no data shape change).

## Open Questions

None.
