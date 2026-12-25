# profile-edit Specification

## Purpose
The `profile-edit` capability is the self-profile text write: a signed-in user changes their own display name and bio. The backend ships `PATCH /api/v1/user/profile` `{displayName, bio?}`, keyed to the JWT `sub` only. It sanitizes both fields: control characters, line separators and invisible format characters, with bio line breaks kept and collapsed. Lengths are enforced through the shared `ContentLengthGuard` keys `user.display_name` = 50 and `user.bio` = 160 code points. Both fields run Layer 1 + Layer 2 keyword moderation on an ignorable-free copy, and any hit rejects the whole save with `400 content_moderated_profanity`, writes nothing and creates no queue row. Before that, a display name that imitates the brand, our staff or the deleted-account label is rejected with `400 display_name_reserved`; the short list lives in code, and a name that is already stored stays usable. Failed saves are capped at 10 per user per hour, and a request racing the hard-delete tombstone writes nothing. On mobile, the Edit Profil screen (mockup frame 8) is reachable from the self profile's "Edit Profil" button and the Settings AKUN "Edit profil" row. It prefills from the profile read, gates "Simpan" on a real, valid change, keeps typed text on every failure, shows a reserved name's own message with the name field marked, and pops back on success. There is no Flyway migration (the columns exist since V2). Avatar upload is out of scope (image upload is deferred), and the username stays with `premium-username-customization`.
## Requirements
### Requirement: PATCH /api/v1/user/profile writes the caller's display name and bio

The backend SHALL expose `PATCH /api/v1/user/profile` behind the user JWT (`AUTH_PROVIDER_USER`). The body SHALL be camelCase JSON `{ "displayName": <string>, "bio": <string | null> }`. The route SHALL write `users.display_name` and `users.bio` of the authenticated caller only — the row is identified solely by the verified JWT `sub`; the route accepts no `user_id` path, query or body parameter. `displayName` is required. `bio` absent, `null`, or blank after sanitizing (§ "Profile text is sanitized and length-guarded") SHALL store `NULL`. On success the route SHALL respond `200` with `{ "displayName": <stored>, "bio": <stored> }`, where `bio` is omitted when `NULL` (the app-wide `explicitNulls = false`). Neither column is on the username or privacy-flag write allowlist, so the write carries no `@allow-*-write` annotation. A missing or invalid token SHALL be answered `401` by the auth provider. The write SHALL only touch a live row (`deleted_at IS NULL`): a save that races the hard-delete worker SHALL NOT write the name and bio back onto a tombstoned account, and is answered `401` with code `token_revoked` (the auth boundary's own answer for a deleted account).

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

#### Scenario: A tombstoned row is never rewritten

- **GIVEN** a user row the hard-delete worker has tombstoned (`deleted_at` set, `display_name = 'Akun Dihapus'`, `bio = NULL`)
- **WHEN** the profile write runs for that user id
- **THEN** it updates no row AND the row still reads `'Akun Dihapus'` / `NULL`

### Requirement: Profile text is sanitized and length-guarded

Before any check the route SHALL sanitize the fields. In both fields every Unicode format character (`\p{Cf}`: zero-width space, bidi controls, BOM, soft hyphen, …) except the zero-width joiner U+200D (which emoji sequences need) SHALL be removed. In `displayName` every run of ISO control characters (`\p{Cc}`, including `\n`, `\r`, `\t`) and of U+2028 / U+2029 SHALL become one space; in `bio`, `\r\n`, `\r`, U+2028 and U+2029 SHALL become `\n`, every other `\p{Cc}` character SHALL be removed, spaces (`\p{Zs}`) and default-ignorable code points directly before a `\n` SHALL be removed, and runs of three or more `\n` SHALL collapse to two. The sanitized values SHALL then pass the shared `ContentLengthGuard` (the guard rule in `backend-bootstrap`: NUL removal, NFKC normalization, trim, the `visibleText` emptiness check, then the Unicode code-point count) under two registry keys, `user.display_name` = 50 and `user.bio` = 160; the stored values are the guard's normalized output. A blank `displayName` — including one with no visible character, made only of Unicode `Default_Ignorable_Code_Point`s (ZWJ, variation selectors, Hangul fillers, …), braille pattern blanks (U+2800) and spaces — SHALL be rejected `400 content_empty`; a `bio` with no visible character SHALL be stored as `NULL`; both hold whatever the field's length; a field with a visible character over its limit SHALL be rejected `400 content_too_long` (the existing StatusPages envelope). A request whose `Content-Length` exceeds 4096 bytes SHALL be rejected `413` before the body is read. A body that cannot be parsed into the request shape (malformed JSON, missing or non-string `displayName`) SHALL be rejected `400` with `{ "error": { "code": "invalid_request" } }`. No rejected request SHALL change the row.

#### Scenario: A blank display name is rejected

- **WHEN** the caller sends `{ "displayName": "   ", "bio": "halo" }`
- **THEN** the response is `400` with code `content_empty` AND the row is unchanged

#### Scenario: Limits count code points, not UTF-16 units

- **WHEN** the caller sends a `displayName` of 50 emoji code points (100 UTF-16 units) and, separately, one of 51 code points
- **THEN** the first is `200` and stored as 50 code points AND the second is `400 content_too_long` with the row unchanged

#### Scenario: An over-limit bio is rejected

- **WHEN** the caller sends a valid `displayName` with a `bio` of 161 visible code points
- **THEN** the response is `400 content_too_long` AND the row is unchanged

#### Scenario: A field with no visible character is empty whatever its length

- **WHEN** the caller sends a `displayName` of 51 Hangul fillers (U+3164)
- **THEN** the response is `400 content_empty` AND the row is unchanged
- **AND WHEN** the caller sends a valid `displayName` with a `bio` of 161 Hangul fillers
- **THEN** the response is `200` AND the stored `bio` is `NULL`

#### Scenario: Line breaks in the display name become spaces

- **WHEN** the caller sends `{ "displayName": "Raka\nPratama\t", "bio": "baris1\r\nbaris2\u0007" }`
- **THEN** the stored `display_name` is "Raka Pratama" AND the stored `bio` is "baris1\nbaris2"

#### Scenario: Invisible format characters are removed before the checks

- **WHEN** the caller sends a `displayName` with a zero-width space inside a profanity keyword, separately a `displayName` made only of zero-width characters, and separately `{ "displayName": "Raka\u202E\u2028P", "bio": "a\u2029\u2029\u2029b 👩\u200D💻" }`
- **THEN** the first is `400 content_moderated_profanity` AND the second is `400 content_empty` AND the third stores `display_name = "Raka P"` and `bio = "a\n\nb 👩\u200D💻"` (the ZWJ kept)

#### Scenario: Default-ignorable characters cannot hide a keyword or fake a non-empty name

- **WHEN** the caller sends a profanity keyword split by a ZWJ, a combining grapheme joiner, a variation selector, or a Hangul filler; separately a `displayName` made only of ZWJs, variation selectors or Hangul fillers (optionally with spaces); and separately a `bio` made only of such characters
- **THEN** each keyword is `400 content_moderated_profanity` AND each invisible name is `400 content_empty` AND the invisible bio is stored as `NULL`

#### Scenario: Blank lines padded with spaces still collapse

- **WHEN** the caller sends `bio = "a\n \n \n \nb"`
- **THEN** the stored bio is `"a\n\nb"`

#### Scenario: An oversized or malformed body is rejected

- **WHEN** the caller sends a body with `Content-Length` 5000, and separately a body `{ "bio": "x" }` with no `displayName`, and separately `{ "displayName": 123 }`, and separately the text `not json`
- **THEN** the first is `413` AND the other three are `400` with code `invalid_request` AND the row is unchanged

### Requirement: Any keyword-moderation hit rejects the whole save

After length-guarding, the service SHALL run `TextModerator.moderate` once over the normalized `displayName` and `bio` (joined by a newline) — the stored text keeps ZWJ for emoji sequences, and the matcher removes every invisible character before matching (`content-moderation-keyword-lists` § Requirement: `KeywordMatcher` is a pure-Kotlin Aho-Corasick engine in `:core:domain`, **Invisible-character-blind** bullet) — outside any database connection. A Layer 1 profanity hit (`Verdict.Reject`) AND a Layer 2 UU ITE hit (`Verdict.Flag`) SHALL both reject the request with the existing `400 content_moderated_profanity` envelope (Bahasa message, no matched keyword in the body). A rejected save SHALL write nothing: the row stays unchanged and no `moderation_queue` row is inserted. Layer 3 (OpenAI) moderation SHALL NOT run for profile text (a profile field has no hide state; the username-field precedent).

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

### Requirement: Failed saves are rate-limited so moderation cannot be probed

The service SHALL cap FAILED saves per caller at 10 per rolling hour on the shared `RateLimiter` (sliding window, key `{scope:rate_profile_edit_fail}:{user:<uuid>}`). A slot SHALL be taken after the body is parsed and before sanitizing, length-guarding, the reserved-name check and moderation, and SHALL be handed back when the save commits or a database read or write of the save fails on a server fault (a `5xx` is not the caller's failure), so only failed attempts (length, blank, reserved name, moderation) accumulate. When the cap is reached the request SHALL be answered `429` with a `Retry-After` header and `{ "error": { "code": "rate_limited" } }` before any check runs, and the row SHALL be unchanged. Rationale: the reject names neither the list nor the word, but without a cap it would still be an unlimited, silent oracle for rebuilding the hidden keyword lists (posts soft-flag UU ITE hits silently; the username flow caps failures the same way).

#### Scenario: The failed-save cap returns 429 and successes do not count

- **GIVEN** a cap of 2 failed saves
- **WHEN** the caller makes three successful saves, then one moderated and one over-limit save, then a clean save
- **THEN** the three successes are `200` AND the two failures are `400` AND the clean save is `429` with a `Retry-After` header and code `rate_limited` AND the row holds the third success's values

#### Scenario: A server fault in the write does not spend a slot

- **GIVEN** a cap of 2 and a write that fails with a database error
- **WHEN** the caller's save hits that fault three times and then the database recovers
- **THEN** the next save commits (not `429`)

#### Scenario: A reserved name spends a slot

- **GIVEN** a cap of 1 failed save
- **WHEN** the caller sends a reserved name and then a clean save
- **THEN** the first is `400 display_name_reserved` AND the second is `429` with code `rate_limited`

#### Scenario: A server fault in the stored-name read does not spend a slot

- **GIVEN** a cap of 1 and a database that fails
- **WHEN** the caller's save with a reserved name hits that fault and then the database recovers
- **THEN** the next clean save commits (not `429`)

### Requirement: The mobile profile-edit data seam maps every status to one outcome

`:mobile:app` SHALL ship `data/profile/ProfileEditApiClient` (request/response DTOs colocated, camelCase `displayName` / `bio`, the shared `HttpClient`; it MUST NOT reimplement token attachment) and `ProfileEditRepository` implementing a `ProfileEditFlow` seam whose `save(displayName, bio)` returns exactly one `ProfileEditOutcome`: `200` → `Saved(displayName, bio)` (from the response body); `400` with code `content_moderated_profanity` → `Moderated`; `400` with code `display_name_reserved` → `NameReserved`; `400` with any other code and `413` → `Invalid`; `429` → `RateLimited`; `5xx`, transport failure, a `200` that fails to parse, and any other status → `NetworkError`. A blank `bio` SHALL be sent as `null`. `CancellationException` SHALL be rethrown. The client SHALL NOT log bodies.

#### Scenario: Request body is camelCase and a blank bio is sent as null

- **GIVEN** a MockEngine recording the request
- **WHEN** `save("Raka", "")` runs
- **THEN** the request is `PATCH /api/v1/user/profile` with JSON `displayName = "Raka"` and no non-null `bio`

#### Scenario: Statuses map to exactly one outcome

- **GIVEN** a MockEngine answering in turn `200 {"displayName":"Raka"}`, `400 {"error":{"code":"content_moderated_profanity"}}`, `400 {"error":{"code":"display_name_reserved"}}`, `400 {"error":{"code":"content_too_long"}}`, `413`, `429`, `500`, and a transport exception
- **WHEN** `save` runs against each
- **THEN** the outcomes are `Saved("Raka", null)`, `Moderated`, `NameReserved`, `Invalid`, `Invalid`, `RateLimited`, `NetworkError`, `NetworkError` respectively

### Requirement: The Edit Profil screen edits display name and bio (mockup frame 8)

`:mobile:app` SHALL ship `screens/profileedit/EditProfileScreen` with a route-scoped `EditProfileViewModel` exposing one `StateFlow<EditProfileUiState>`. On entry it SHALL resolve the self id via `SelfUserIdProvider` and prefill both fields from `ProfileFlow.loadProfile(selfId)`; while that read is in flight it shows a loading state, and a failed read shows an error with a retry control (no editor); retry SHALL be a no-op unless the read failed (a double tap loads once). The screen SHALL render, under `NearYouTheme` light/dark, per frame 8: a 48 dp `NearYouTopBar` with a close (✕) icon button, the title "Edit Profil" and a filled "Simpan" `PillButton`, with a 1 dp line below it; the 68 dp letter avatar of the current name on the left (no camera badge — avatar upload is out of scope); a single-line "Nama tampilan" field with a live `n/50` counter; a multi-line "Bio" field with a live `n/160` counter that shows the hint "Ceritakan dirimu singkat" inside it while it is empty; and the location privacy note. Both fields are flat: the label on the left and the counter on the right above the text, no outline, and a 1 dp line below, which is `primary` while the field has the focus and `error` while it is in its error state. The label is part of the field for a screen reader, and a tap anywhere on the field's block SHALL give it the focus. A label and its counter SHALL NOT overlap or be cut at any text size. It SHALL NOT render a username field. Counters SHALL count the Unicode code points of the trimmed text (what the server measures), so edge whitespace never counts toward a limit. "Simpan" SHALL be enabled only when the display name is non-blank and ≤ 50 code points, the bio is ≤ 160 code points, at least one field differs from the loaded values once both are trimmed (the server trims, so an edge-whitespace-only edit is a no-op), and no save is in flight. A save SHALL claim the in-flight flag synchronously (a double tap issues one PATCH) and run its network leg under `withContext(NonCancellable)`. `Saved` SHALL invoke the hoisted `onSaved` (the host pops the route); `Moderated`, `NameReserved`, `Invalid`, `RateLimited`, and `NetworkError` SHALL each show one inline Bahasa message while keeping the typed text. `NameReserved` SHALL also put the name field in its error state until the text is edited. Close SHALL never send a request: it invokes `onBack`, with an unsaved change only after the question below ("Leaving the Edit Profil screen asks before unsaved changes are lost"). All copy SHALL come from `:shared:resources`.

#### Scenario: The fields prefill from the self profile

- **GIVEN** a self profile with `displayName = "Raka Pratama"` and `bio = "Penyuka kopi"`
- **WHEN** the screen opens
- **THEN** the name field shows "Raka Pratama" with counter "12/50" AND the bio field shows "Penyuka kopi" with counter "12/160" AND "Simpan" is disabled (nothing changed)

#### Scenario: Save is gated on blank, over-limit, and unchanged input

- **GIVEN** the prefilled screen
- **WHEN** the name is cleared, then set to 51 code points, then set back to the loaded value, then set to the loaded value plus trailing spaces, then changed to "Raka P"
- **THEN** "Simpan" is disabled for the first four AND enabled for the last

#### Scenario: A successful save closes the screen

- **GIVEN** a fake flow answering `Saved`
- **WHEN** the name is edited and "Simpan" is tapped twice quickly
- **THEN** exactly one save is issued AND `onSaved` is invoked once

#### Scenario: A moderated save keeps the text and shows the moderation message

- **GIVEN** a fake flow answering `Moderated`
- **WHEN** "Simpan" is tapped
- **THEN** the canonical moderation message is shown AND both fields keep the typed text AND `onSaved` is not invoked

#### Scenario: Invalid, rate-limited and network failures show their own messages

- **GIVEN** a fake flow answering `Invalid`, separately `RateLimited`, and separately `NetworkError`
- **WHEN** "Simpan" is tapped
- **THEN** the invalid-input message, the too-many-attempts message, respectively the connection message, is shown with the text kept

#### Scenario: A failed prefill read offers retry

- **GIVEN** a self read answering `NetworkError` then `Loaded`
- **WHEN** the screen opens and retry is tapped (twice, quickly)
- **THEN** the error with a retry control shows first AND the prefilled editor shows after retry AND the retry read runs once

#### Scenario: No username field and no avatar upload control

- **WHEN** the screen is rendered
- **THEN** it contains no username input AND no camera / change-photo control

#### Scenario: A reserved name shows its own message and marks the name field

- **GIVEN** a fake flow answering `NameReserved`
- **WHEN** the name is set to "NearYou Official" and "Simpan" is tapped
- **THEN** the reserved-name message is shown AND the name field is in its error state AND both fields keep the typed text AND `onSaved` is not invoked
- **AND WHEN** the name is edited
- **THEN** the message and the error state are gone

#### Scenario: The bio hint shows only while the bio is empty

- **GIVEN** a self profile without a bio
- **WHEN** the screen opens, and then "Suka kopi" is typed in the bio field
- **THEN** "Ceritakan dirimu singkat" is shown at first AND not after typing

#### Scenario: The editor fits large text

- **WHEN** the editor is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Simpan", both labels and both counters are shown in full AND every part of the form can be scrolled into view

### Requirement: The Edit Profil screen is reachable from the self profile and Settings

`:mobile:app` SHALL add a parameterless `@Serializable EditProfileRoute : NavKey`, registered in the `AppNavSerialization` polymorphic `SerializersModule`, pushed onto the root back stack above the shell. It SHALL be reached from (a) the self profile's "Edit Profil" button (per `mobile-profile`) — both the Profil section and a `ProfileRoute` overlay that names the caller (their own card's identity tap) — and (b) the Settings AKUN "Edit profil" row (per `mobile-settings`). The `EditProfileRoute` entry SHALL pop on close and on save, each only while `EditProfileRoute` is still the top entry: a save that commits after a close (the ViewModel outlives the pop during the exit transition) SHALL NOT pop the screen underneath. After a save, the self profile SHALL show the new values through its existing `ON_RESUME` silent re-read (no event bus, no navigation result).

#### Scenario: The route round-trips through the nav serialization

- **WHEN** a back stack containing `EditProfileRoute` is encoded and decoded with the app's `SavedStateConfiguration`
- **THEN** it decodes to `EditProfileRoute`

#### Scenario: A self ProfileRoute overlay opens the editor

- **GIVEN** a back stack `[HomeRoute, ProfileRoute(<self id>)]`
- **WHEN** "Edit Profil" is activated
- **THEN** the back stack is `[HomeRoute, ProfileRoute(<self id>), EditProfileRoute]`

#### Scenario: Saving pops back to the screen that opened it

- **GIVEN** a back stack `[HomeRoute, EditProfileRoute]`
- **WHEN** the screen reports `onSaved`
- **THEN** the back stack is `[HomeRoute]`

#### Scenario: The Profil section opens the editor and shows the saved values

- **GIVEN** the Profil section of the shell (`[HomeRoute]`)
- **WHEN** "Edit Profil" is activated, the name is changed, and the save commits
- **THEN** the back stack is `[HomeRoute, EditProfileRoute]` and then `[HomeRoute]` AND the self profile re-reads and shows the new name

#### Scenario: A close during a save pops once

- **GIVEN** a back stack `[HomeRoute, EditProfileRoute]` and a save in flight
- **WHEN** close is activated and then the save commits
- **THEN** the back stack is `[HomeRoute]` AND the save still committed

### Requirement: Reserved display names are rejected

After length-guarding and before keyword moderation, the service SHALL compare the normalized `displayName` with a reserved list kept in one place in code (`ReservedDisplayNames`). The list SHALL have three groups:

- **Brand** (`nearyou`, `nearyouid`): the name is reserved when a brand word appears anywhere in it, also glued to other letters, or as a whole word whose letters have gaps between them.
- **Staff words and the deleted-account placeholder** (`admin`, `admins`, `superadmin`, `administrator`, `moderator`, `moderators`, `tim moderasi`, `staf`, `customer service`, `customer care`, `customer support`, `akun dihapus`, `deleted user`, `deleted account`): the name is reserved when it contains one as a whole word. A longer word that only contains a list word SHALL NOT match. A word becomes longer by a Latin, Greek or Cyrillic letter next to it, also with digits between the word and a letter that follows; a letter of another script next to it is decoration.
- **General words** (`official`, `official account`, `official team`, `akun official`, `tim official`, `akun resmi`, `tim resmi`, `support`, `tim support`, `team support`, `support team`, `layanan pelanggan`, `pusat bantuan`, `help desk`, `system`, `sistem`, `akun sistem`): the name is reserved only when all its letters belong to reserved words of any group. Here a letter of any script counts as part of another name.

The comparison SHALL ignore letter case, Unicode compatibility variants, combining marks, invisible characters, characters other than letters and digits between the letters of a word, repeated letters, and digits at the edge of a word. It SHALL read enclosed letters as the plain letter, and SHALL treat a fixed set of look-alike characters (digits, symbols, and Cyrillic, Greek and small-capital letters) as the letter they resemble.

A reserved name SHALL reject the whole save with `400` and `{ "error": { "code": "display_name_reserved" } }` plus a Bahasa message, and SHALL write nothing. The rejection counts as a failed save (§ "Failed saves are rate-limited so moderation cannot be probed"). A name equal to the caller's stored `display_name` SHALL NOT be rejected by this check, so a user who already has such a name can still change the bio. The check SHALL apply to the display name only, never to the bio. Existing names SHALL NOT be changed. The list has no admin surface and is separate from `reserved_usernames`.

#### Scenario: Names that imitate the brand, staff or the placeholder are reserved

- **WHEN** the check runs on "NearYou Official", "N3arYou Offic1al", "TeamNearYou", "Near You ID", "Admin NearYou", "a d m i n", "Admin123", "Ádmin", "Moderator", "Staff", "Customer Service", "Akun Dihapus", "AKUN  DIHAPUS", "Official", "Akun Resmi", "Tim Support", "Tim Moderasi", "Adminツ" and "🅐🅓🅜🅘🅝"
- **THEN** every one of them is reserved

#### Scenario: Ordinary names and words are not reserved

- **WHEN** the check runs on "Raka Pratama", "Sari Administrasi", "Adminto", "Resmi Wulandari", "Raka Official", "Toko Kue Official", "Supporter Persija", "Tim", "Stafford", "Mustafa", "Linear Youth", "Akun Cadangan", "Siti Nur'aini", "أحمد" and "👩‍💻"
- **THEN** none of them is reserved

#### Scenario: A reserved name rejects the whole save with its own code

- **GIVEN** a caller whose `display_name` is "Raka" and whose `bio` is "lama"
- **WHEN** the caller sends `{ "displayName": "NearYou Official", "bio": "baru" }`
- **THEN** the response is `400` with code `display_name_reserved` AND the row still reads "Raka" / "lama" AND no `moderation_queue` row exists for the caller

#### Scenario: An invisible character does not hide a reserved name

- **WHEN** the caller sends a `displayName` of "Ad\u200Bmin", and separately one of "Ad\u200Dmin"
- **THEN** both are `400 display_name_reserved`

#### Scenario: A user who already has a reserved name can still change the bio

- **GIVEN** a caller whose stored `display_name` is "Admin Toko"
- **WHEN** the caller sends `{ "displayName": "Admin Toko", "bio": "Buka jam 8" }`
- **THEN** the response is `200` AND the row reads "Admin Toko" / "Buka jam 8"
- **AND WHEN** the caller then sends the `displayName` "Admin Toko Baru"
- **THEN** the response is `400 display_name_reserved` AND the row is unchanged

#### Scenario: Reserved words in the bio are allowed

- **WHEN** the caller sends `{ "displayName": "Raka", "bio": "Admin NearYou fans" }`
- **THEN** the response is `200` AND the bio is stored

#### Scenario: Hostile input is checked in bounded time

- **WHEN** the check runs on 50-character names made of repeated look-alike characters and unfinished list words
- **THEN** each check finishes within a small fixed time bound

### Requirement: Leaving the Edit Profil screen asks before unsaved changes are lost

When the name or the bio differs from its loaded value, both trimmed, leaving the screen SHALL first ask. An emptied field and a text that cannot be saved are differences too. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the screen. It is the shared question of the post editor (`mobile-post-editing`): the title `stringResource(Res.string.post_edit_discard_title)` ("Buang perubahan ini?"), the text `stringResource(Res.string.post_edit_discard_body)`, and two buttons below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang") closes the screen. No save is sent and the profile stays as it was.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis") closes the dialog. The changed text stays. A tap outside and system back on the dialog do the same.

Without a difference the screen SHALL close at once, and the back gesture SHALL keep its normal preview. While a save is in flight it SHALL also close at once, because the server may already have the text, and the save SHALL still run to its end. A successful save SHALL never ask. After a failed save, leaving SHALL ask again. The question SHALL be asked, and SHALL take system back, only while `EditProfileRoute` is the last entry of the root back stack.

#### Scenario: Closing with a change asks first

- **GIVEN** the prefilled screen with a changed name, and again with an emptied name, with a changed bio, and with an emptied bio
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the screen is still open

#### Scenario: System back with a change asks first

- **GIVEN** the back stack `[HomeRoute, EditProfileRoute]` and a changed bio
- **WHEN** system back is pressed
- **THEN** the dialog is shown AND the back stack is unchanged

#### Scenario: Throwing the change away closes the screen

- **GIVEN** the dialog over a changed text
- **WHEN** "Buang" is tapped
- **THEN** the screen closes once AND no save is sent

#### Scenario: Going on keeps the changed text

- **GIVEN** the dialog over a changed text
- **WHEN** "Lanjut menulis" is tapped, or system back is pressed on the dialog
- **THEN** the dialog is gone AND the field still contains the changed text

#### Scenario: Without a change there is nothing to ask

- **GIVEN** the prefilled screen not touched, and again with the name changed and changed back, and again with only a space added at the end
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the screen closes without a dialog

#### Scenario: A save in flight does not ask

- **GIVEN** a changed name, "Simpan" tapped, and no answer from the server yet
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the screen closes without a dialog AND the save is not cancelled

#### Scenario: A saved change does not ask

- **GIVEN** a changed name that the server accepted, and the screen still sliding away
- **WHEN** the close ✕ is tapped
- **THEN** no dialog is shown

#### Scenario: A failed save still asks

- **GIVEN** a changed name and a save that failed
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the screen is still open

#### Scenario: A screen that is sliding away does not ask

- **GIVEN** "Buang" was tapped and the screen is still sliding away
- **WHEN** the close ✕ is tapped again
- **THEN** no dialog is shown AND no other screen closes

#### Scenario: Back belongs to the screen over the editor

- **GIVEN** a changed bio and the profile of another account over the editor, opened from a notification
- **WHEN** system back is pressed
- **THEN** only that profile closes AND no dialog is shown AND the field still contains the changed bio

