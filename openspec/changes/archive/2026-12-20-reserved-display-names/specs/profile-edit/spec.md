## ADDED Requirements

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

## MODIFIED Requirements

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

`:mobile:app` SHALL ship `screens/profileedit/EditProfileScreen` with a route-scoped `EditProfileViewModel` exposing one `StateFlow<EditProfileUiState>`. On entry it SHALL resolve the self id via `SelfUserIdProvider` and prefill both fields from `ProfileFlow.loadProfile(selfId)`; while that read is in flight it shows a loading state, and a failed read shows an error with a retry control (no editor); retry SHALL be a no-op unless the read failed (a double tap loads once). The screen SHALL render, under `NearYouTheme` light/dark, per frame 8: a top bar with a close (✕) icon button, the title "Edit Profil" and a filled "Simpan" button; the letter avatar of the current name (no camera badge — avatar upload is out of scope); an outlined single-line "Nama tampilan" field with a live `n/50` counter; an outlined multi-line "Bio" field with the supporting text "Ceritakan dirimu singkat" and a live `n/160` counter; and the location privacy note. It SHALL NOT render a username field. Counters SHALL count the Unicode code points of the trimmed text (what the server measures), so edge whitespace never counts toward a limit. "Simpan" SHALL be enabled only when the display name is non-blank and ≤ 50 code points, the bio is ≤ 160 code points, at least one field differs from the loaded values once both are trimmed (the server trims, so an edge-whitespace-only edit is a no-op), and no save is in flight. A save SHALL claim the in-flight flag synchronously (a double tap issues one PATCH) and run its network leg under `withContext(NonCancellable)`. `Saved` SHALL invoke the hoisted `onSaved` (the host pops the route); `Moderated`, `NameReserved`, `Invalid`, `RateLimited`, and `NetworkError` SHALL each show one inline Bahasa message while keeping the typed text. `NameReserved` SHALL also put the name field in its error state until the text is edited. Close SHALL invoke `onBack` without a request. All copy SHALL come from `:shared:resources`.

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
