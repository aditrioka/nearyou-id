## ADDED Requirements

### Requirement: PATCH /api/v1/user/profile writes the caller's display name and bio

The backend SHALL expose `PATCH /api/v1/user/profile` behind the user JWT (`AUTH_PROVIDER_USER`). The body SHALL be camelCase JSON `{ "displayName": <string>, "bio": <string | null> }`. The route SHALL write `users.display_name` and `users.bio` of the authenticated caller only — the row is identified solely by the verified JWT `sub`; the route accepts no `user_id` path, query or body parameter. `displayName` is required. `bio` absent, `null`, or blank after sanitizing (§ "Profile text is sanitized and length-guarded") SHALL store `NULL`. On success the route SHALL respond `200` with `{ "displayName": <stored>, "bio": <stored> }`, where `bio` is omitted when `NULL` (the app-wide `explicitNulls = false`). Neither column is on the username or privacy-flag write allowlist, so the write carries no `@allow-*-write` annotation. A missing or invalid token SHALL be answered `401` by the auth provider.

#### Scenario: A valid save writes both fields and echoes them

- **GIVEN** an authenticated user whose `display_name` is "Raka" and whose `bio` is `NULL`
- **WHEN** the client sends `PATCH /api/v1/user/profile` with `{ "displayName": "Raka Pratama", "bio": "Penyuka kopi" }`
- **THEN** the response is `200` with `{ "displayName": "Raka Pratama", "bio": "Penyuka kopi" }` AND the caller's row holds those values

#### Scenario: An absent, null, or blank bio clears it

- **GIVEN** an authenticated user whose `bio` is "lama"
- **WHEN** the client sends the PATCH three times with `bio` absent, `"bio": null`, and `"bio": "   "` (each with a valid `displayName`)
- **THEN** each response is `200` without a `bio` key AND the caller's `bio` is `NULL` after each

#### Scenario: Only the caller's row changes

- **GIVEN** two users A and B
- **WHEN** A sends a valid PATCH carrying an extra `"userId": "<B's id>"` key
- **THEN** A's row is updated AND B's `display_name` and `bio` are unchanged

#### Scenario: No token is rejected

- **WHEN** the client sends the PATCH without an `Authorization` header
- **THEN** the response is `401` AND no row changes

### Requirement: Profile text is sanitized and length-guarded

Before any check the route SHALL sanitize the fields: in `displayName` every run of ISO control characters (`\p{Cc}`, including `\n`, `\r`, `\t`) SHALL become one space; in `bio`, `\r\n` and `\r` SHALL become `\n`, every other `\p{Cc}` character SHALL be removed, and runs of three or more `\n` SHALL collapse to two. The sanitized values SHALL then pass the shared `ContentLengthGuard` (NFKC normalization + trim + Unicode code-point count) under two registry keys, `user.display_name` = 50 and `user.bio` = 160; the stored values are the guard's normalized output. A blank `displayName` SHALL be rejected `400 content_empty`; an over-limit field SHALL be rejected `400 content_too_long` (the existing StatusPages envelope). A request whose `Content-Length` exceeds 4096 bytes SHALL be rejected `413` before the body is read. A body that cannot be parsed into the request shape (malformed JSON, missing or non-string `displayName`) SHALL be rejected `400` with `{ "error": { "code": "invalid_request" } }`. No rejected request SHALL change the row.

#### Scenario: A blank display name is rejected

- **WHEN** the caller sends `{ "displayName": "   ", "bio": "halo" }`
- **THEN** the response is `400` with code `content_empty` AND the row is unchanged

#### Scenario: Limits count code points, not UTF-16 units

- **WHEN** the caller sends a `displayName` of 50 emoji code points (100 UTF-16 units) and, separately, one of 51 code points
- **THEN** the first is `200` and stored as 50 code points AND the second is `400 content_too_long` with the row unchanged

#### Scenario: An over-limit bio is rejected

- **WHEN** the caller sends a valid `displayName` with a `bio` of 161 code points
- **THEN** the response is `400 content_too_long` AND the row is unchanged

#### Scenario: Line breaks in the display name become spaces

- **WHEN** the caller sends `{ "displayName": "Raka\nPratama\t", "bio": "baris1\r\nbaris2\u0007" }`
- **THEN** the stored `display_name` is "Raka Pratama" AND the stored `bio` is "baris1\nbaris2"

#### Scenario: An oversized or malformed body is rejected

- **WHEN** the caller sends a body with `Content-Length` 5000, and separately a body `{ "bio": "x" }` with no `displayName`, and separately the text `not json`
- **THEN** the first is `413` AND the other two are `400` with code `invalid_request` AND the row is unchanged

### Requirement: Any keyword-moderation hit rejects the whole save

After length-guarding, the service SHALL run `TextModerator.moderate` once over the normalized `displayName` and `bio` (joined by a newline), outside any database connection. A Layer 1 profanity hit (`Verdict.Reject`) AND a Layer 2 UU ITE hit (`Verdict.Flag`) SHALL both reject the request with the existing `400 content_moderated_profanity` envelope (Bahasa message, no matched keyword in the body). A rejected save SHALL write nothing: the row stays unchanged and no `moderation_queue` row is inserted. Layer 3 (OpenAI) moderation SHALL NOT run for profile text (a profile field has no hide state; the username-field precedent).

#### Scenario: Profanity in the display name is rejected

- **GIVEN** a profanity list containing "kasar"
- **WHEN** the caller sends `{ "displayName": "si kasar", "bio": null }`
- **THEN** the response is `400` with code `content_moderated_profanity` AND the body does not contain "kasar" AND the row is unchanged AND no `moderation_queue` row exists for the caller

#### Scenario: A UU ITE flag in the bio is rejected, not soft-flagged

- **GIVEN** a UU ITE list and threshold that the bio text meets
- **WHEN** the caller sends a valid `displayName` with that `bio`
- **THEN** the response is `400 content_moderated_profanity` AND the row is unchanged AND no `moderation_queue` row is inserted

#### Scenario: Clean text passes moderation

- **WHEN** the caller sends text that matches no list
- **THEN** the response is `200` AND the row is updated

### Requirement: The mobile profile-edit data seam maps every status to one outcome

`:mobile:app` SHALL ship `data/profile/ProfileEditApiClient` (request/response DTOs colocated, camelCase `displayName` / `bio`, the shared `HttpClient`; it MUST NOT reimplement token attachment) and `ProfileEditRepository` implementing a `ProfileEditFlow` seam whose `save(displayName, bio)` returns exactly one `ProfileEditOutcome`: `200` → `Saved(displayName, bio)` (from the response body); `400` with code `content_moderated_profanity` → `Moderated`; `400` with any other code and `413` → `Invalid`; `5xx`, transport failure, a `200` that fails to parse, and any other status → `NetworkError`. A blank `bio` SHALL be sent as `null`. `CancellationException` SHALL be rethrown. The client SHALL NOT log bodies.

#### Scenario: Request body is camelCase and a blank bio is sent as null

- **GIVEN** a MockEngine recording the request
- **WHEN** `save("Raka", "")` runs
- **THEN** the request is `PATCH /api/v1/user/profile` with JSON `displayName = "Raka"` and no non-null `bio`

#### Scenario: Statuses map to exactly one outcome

- **GIVEN** a MockEngine answering in turn `200 {"displayName":"Raka"}`, `400 {"error":{"code":"content_moderated_profanity"}}`, `400 {"error":{"code":"content_too_long"}}`, `413`, `500`, and a transport exception
- **WHEN** `save` runs against each
- **THEN** the outcomes are `Saved("Raka", null)`, `Moderated`, `Invalid`, `Invalid`, `NetworkError`, `NetworkError` respectively

### Requirement: The Edit Profil screen edits display name and bio (mockup frame 8)

`:mobile:app` SHALL ship `screens/profileedit/EditProfileScreen` with a route-scoped `EditProfileViewModel` exposing one `StateFlow<EditProfileUiState>`. On entry it SHALL resolve the self id via `SelfUserIdProvider` and prefill both fields from `ProfileFlow.loadProfile(selfId)`; while that read is in flight it shows a loading state, and a failed read shows an error with a retry control (no editor). The screen SHALL render, under `NearYouTheme` light/dark, per frame 8: a top bar with a close (✕) icon button, the title "Edit Profil" and a filled "Simpan" button; the letter avatar of the current name (no camera badge — avatar upload is out of scope); an outlined single-line "Nama tampilan" field with a live `n/50` counter; an outlined multi-line "Bio" field with the supporting text "Ceritakan dirimu singkat" and a live `n/160` counter; and the location privacy note. It SHALL NOT render a username field. Counters SHALL count Unicode code points. "Simpan" SHALL be enabled only when the display name is non-blank and ≤ 50 code points, the bio is ≤ 160 code points, at least one field differs from the loaded values, and no save is in flight. A save SHALL claim the in-flight flag synchronously (a double tap issues one PATCH) and run its network leg under `withContext(NonCancellable)`. `Saved` SHALL invoke the hoisted `onSaved` (the host pops the route); `Moderated`, `Invalid`, and `NetworkError` SHALL each show one inline Bahasa message while keeping the typed text. Close SHALL invoke `onBack` without a request. All copy SHALL come from `:shared:resources`.

#### Scenario: The fields prefill from the self profile

- **GIVEN** a self profile with `displayName = "Raka Pratama"` and `bio = "Penyuka kopi"`
- **WHEN** the screen opens
- **THEN** the name field shows "Raka Pratama" with counter "12/50" AND the bio field shows "Penyuka kopi" with counter "12/160" AND "Simpan" is disabled (nothing changed)

#### Scenario: Save is gated on blank, over-limit, and unchanged input

- **GIVEN** the prefilled screen
- **WHEN** the name is cleared, then set to 51 code points, then set back to the loaded value, then changed to "Raka P"
- **THEN** "Simpan" is disabled for the first three AND enabled for the last

#### Scenario: A successful save closes the screen

- **GIVEN** a fake flow answering `Saved`
- **WHEN** the name is edited and "Simpan" is tapped twice quickly
- **THEN** exactly one save is issued AND `onSaved` is invoked once

#### Scenario: A moderated save keeps the text and shows the moderation message

- **GIVEN** a fake flow answering `Moderated`
- **WHEN** "Simpan" is tapped
- **THEN** the canonical moderation message is shown AND both fields keep the typed text AND `onSaved` is not invoked

#### Scenario: Invalid and network failures show their own messages

- **GIVEN** a fake flow answering `Invalid`, and separately `NetworkError`
- **WHEN** "Simpan" is tapped
- **THEN** the invalid-input message, respectively the connection message, is shown with the text kept

#### Scenario: A failed prefill read offers retry

- **GIVEN** a self read answering `NetworkError` then `Loaded`
- **WHEN** the screen opens and retry is tapped
- **THEN** the error with a retry control shows first AND the prefilled editor shows after retry

#### Scenario: No username field and no avatar upload control

- **WHEN** the screen is rendered
- **THEN** it contains no username input AND no camera / change-photo control

### Requirement: The Edit Profil screen is reachable from the self profile and Settings

`:mobile:app` SHALL add a parameterless `@Serializable EditProfileRoute : NavKey`, registered in the `AppNavSerialization` polymorphic `SerializersModule`, pushed onto the root back stack above the shell. It SHALL be reached from (a) the self profile's "Edit Profil" button (per `mobile-profile`) and (b) the Settings AKUN "Edit profil" row (per `mobile-settings`). The `EditProfileRoute` entry SHALL pop on close and on save. After a save, the self profile SHALL show the new values through its existing `ON_RESUME` silent re-read (no event bus, no navigation result).

#### Scenario: The route round-trips through the nav serialization

- **WHEN** a back stack containing `EditProfileRoute` is encoded and decoded with the app's `SavedStateConfiguration`
- **THEN** it decodes to `EditProfileRoute`

#### Scenario: Saving pops back to the screen that opened it

- **GIVEN** a back stack `[HomeRoute, EditProfileRoute]`
- **WHEN** the screen reports `onSaved`
- **THEN** the back stack is `[HomeRoute]`
