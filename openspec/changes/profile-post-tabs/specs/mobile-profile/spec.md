## MODIFIED Requirements

### Requirement: ProfileScreen renders a user's profile from the shipped profile read

The mobile app SHALL ship a composable `ProfileScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/profile/ProfileScreen.kt`, replacing `ProfilePlaceholderScreen.kt`) that renders a user's profile from `GET /api/v1/users/{user_id}` (`user-profile-read`) under `NearYouTheme` (light/dark).

**Header layout (mockup frame 3).** As of `profile-post-tabs` the header SHALL follow frame 3 ("Profil — profil sendiri"), top to bottom:

- **Identity row:** the **letter avatar** (84 dp) on the left. To its right, the **display name** with an actively-**Premium badge** when `isPremium = true` (an M3 icon + a `stringResource` label — never a color-only signal), over the **`@username` handle**. The avatar derivation, the deterministic-color mapping and the @-handle `stringResource` format reuse `mobile-post-card`, so the identity treatment cannot drift.
- **Bio**, when non-null. It is omitted with no empty row when null.
- **Location and join date row:** a `location_on` icon tinted with the `locationPin` color, then `locationCity` when non-null, then a `·` separator, then "Gabung {bulan} {tahun}" formatted from `joinedAt` in the device time zone with Indonesian month abbreviations (Jan, Feb, Mar, Apr, Mei, Jun, Jul, Agu, Sep, Okt, Nov, Des).
  - When `locationCity` is null, the icon, the city and the separator SHALL be omitted, and only the join date renders.
  - When `joinedAt` is absent or unparseable, the join part SHALL be omitted.
- **Stat row:** three columns, each a count over a `stringResource` label: **Postingan** (`postCount`, not tappable), **Pengikut** and **Mengikuti** (tappable, per § "Follower and following counts are tappable entries to the member lists"). Counts render with the Indonesian `.` thousands separator (`1204` → "1.204").

No hardcoded UI string literals SHALL appear in the screen source.

**Self and other-user use.** The screen SHALL be usable for both:

- the **self** read, rendered in the shell's Profil section: inset-free, with no own `Scaffold`/`TopAppBar`;
- an **other-user** read: a root-stack overlay owning its own back-bar chrome.

It is the same composable, parameterized by the resolved profile and the endpoint's `isSelf`. The post tabs below the header are specified by `mobile-profile-post-tabs`.

**Out of scope.** The frame's Premium tenure chip and tier-coloured name shimmer are NOT part of this requirement (Premium tenure is deferred by the 2026-12-03 scope cut).

#### Scenario: Profile renders identity, bio, and counts

- **GIVEN** a loaded profile with `displayName = "Raka Pratama"`, `username = "raka.jkt"`, `bio = "Penyuka kopi"`, `postCount = 1204`, `followerCount = 12`, `followingCount = 34`
- **WHEN** `ProfileScreen` is rendered
- **THEN** the tree contains "Raka Pratama", the handle format applied to "raka.jkt" (rendering "@raka.jkt"), "Penyuka kopi", the post count "1.204" with the "Postingan" label, and the follower/following count numbers 12 and 34

#### Scenario: Null bio renders no bio row

- **GIVEN** a loaded profile whose `bio` is null (absent on the wire)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no empty bio row is rendered (no blank text node, no crash)

#### Scenario: Premium badge reflects isPremium

- **WHEN** `ProfileScreen` is rendered with `isPremium = true` and again with `isPremium = false`
- **THEN** the Premium badge (M3 icon + `stringResource` label) is present in the first render and absent in the second, AND the badge state is carried by more than color alone

#### Scenario: Location and join date render from the profile read

- **GIVEN** a loaded profile with `locationCity = "Jakarta Selatan"` and `joinedAt = "2026-02-14T03:00:00Z"`, rendered in the `Asia/Jakarta` time zone
- **WHEN** `ProfileScreen` is rendered
- **THEN** the tree contains "Jakarta Selatan" AND "Gabung Feb 2026"

#### Scenario: A null location renders only the join date

- **GIVEN** a loaded profile with no `locationCity`
- **WHEN** `ProfileScreen` is rendered
- **THEN** the join date renders AND no location icon, city or separator is rendered

### Requirement: ProfileApiClient parses the SHIPPED camelCase profile wire with null tolerance

`ProfileApiClient` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/profile/`) SHALL issue `GET /api/v1/users/{user_id}` and parse a `@Serializable UserProfileResponse` whose field names match the SHIPPED backend serialization in `backend/ktor/.../user/` (`user-profile-read`), NOT a stale spec JSON example.

**DTO fields.** The DTO SHALL be **camelCase**:

- `userId: String`, `username: String`, `displayName: String`, `bio: String? = null`;
- `followerCount: Int`, `followingCount: Int`, `postCount: Int = 0`;
- `joinedAt: String? = null`, `locationCity: String? = null`;
- `isSelf: Boolean`, `followedByViewer: Boolean`, `isPremium: Boolean`;
- `isPrivate: Boolean? = null`, `usernameLastChangedAt: String? = null`.

**Null tolerance.** `bio`, `locationCity`, `isPrivate` and `usernameLastChangedAt` MUST be nullable-with-default, because the app-wide `Json { explicitNulls = false }` OMITS them from the JSON when null: an absent key MUST decode to `null`, not throw. `postCount` and `joinedAt` are defaulted so a response from a backend that predates `profile-post-tabs` still decodes.

**Domain mapping.** The repository maps:

- `postCount`, `joinedAt` and `locationCity` onto the domain `UserProfile`;
- `usernameLastChangedAt` to the domain `UserProfile.usernameLastChangedAt: Instant?`, fail-soft: an unparseable value maps to `null` (never a failed read), since the field only drives advisory UI and the server stays authoritative.

**Transport.**

- The Bearer `Authorization` header is attached by the shipped `HttpClient` `Auth` plugin; this capability MUST NOT reimplement token attachment.
- No `X-Session-Id` header (the profile read is not per-session soft-capped).
- `CancellationException` MUST be rethrown, never mapped to a failure.

#### Scenario: Parses the shipped camelCase wire with bio present and isPrivate omitted

- **GIVEN** a MockEngine returning `200` with `{ "userId": "...", "username": "raka.jkt", "displayName": "Raka Pratama", "bio": "halo", "followerCount": 3, "followingCount": 5, "postCount": 7, "joinedAt": "2026-02-14T03:00:00Z", "locationCity": "Bandung", "isSelf": false, "followedByViewer": true, "isPremium": false }` (no `isPrivate` key)
- **WHEN** the body is parsed
- **THEN** parsing succeeds AND `bio = "halo"`, `postCount = 7`, `joinedAt = "2026-02-14T03:00:00Z"`, `locationCity = "Bandung"`, `followedByViewer = true`, AND `isPrivate` decodes to `null` (absent tolerated)

#### Scenario: Omitted bio decodes to null

- **GIVEN** a `200` body with no `bio` key and all required fields present
- **WHEN** the body is parsed
- **THEN** parsing succeeds with `bio = null` (no `SerializationException`)

#### Scenario: Omitted header fields decode to their defaults

- **GIVEN** a `200` body with no `postCount`, `joinedAt` or `locationCity` key
- **WHEN** the body is parsed
- **THEN** parsing succeeds with `postCount = 0`, `joinedAt = null` and `locationCity = null`

#### Scenario: The self-only last-changed time maps to an Instant, absent or malformed to null

- **GIVEN** a self-read `200` body carrying `"usernameLastChangedAt": "2026-10-01T08:00:00Z"`, and separately one without the key, and separately one carrying `"usernameLastChangedAt": "not-a-date"`
- **WHEN** the repository loads each profile
- **THEN** each is `ProfileOutcome.Loaded` AND `usernameLastChangedAt` is `Instant.parse("2026-10-01T08:00:00Z")`, `null`, and `null` respectively

#### Scenario: snake_case body does not bind (negative guard)

- **GIVEN** a `200` body using snake_case `user_id` / `display_name` / `follower_count` (a stale-spec JSON shape, NOT the shipped wire)
- **WHEN** the body is parsed into `UserProfileResponse`
- **THEN** the camelCase fields are NOT populated from the snake_case keys (the casing-drift trap is guarded, per the PR #128 precedent)

### Requirement: Self vs other-user rendering is driven by isSelf

`ProfileScreen` SHALL show the follow/unfollow toggle, the **"Kirim pesan"** action, and the kebab (Blokir / Laporkan) **only when `isSelf = false`**. When `isSelf = true` (the self read) it SHALL render NO follow toggle, NO "Kirim pesan" action, and NO block/report kebab in the profile header (a user cannot follow, message, block, or report themselves; the backend rejects self-follow/self-DM/self-block/self-report anyway). These rules govern the **profile header** only. The post cards in the profile's lists carry their own per-post kebab (`mobile-profile-post-tabs`): on the self "Disukai" tab, another author's card offers Laporkan / Blokir against that author, never against the profile owner. The self profile is reached via the Profil bottom-nav section (its `userId` resolved from the session, per `mobile-home-tab-host`); an other-user profile is reached via `ProfileRoute(userId)`.

#### Scenario: Self read shows no actions

- **GIVEN** a loaded profile with `isSelf = true`
- **WHEN** `ProfileScreen` is rendered
- **THEN** no follow/unfollow control, no "Kirim pesan" action, and no profile-header Blokir/Laporkan kebab are present in the tree

#### Scenario: Other-user read shows the actions

- **GIVEN** a loaded profile with `isSelf = false`
- **WHEN** `ProfileScreen` is rendered
- **THEN** a follow/unfollow control AND a "Kirim pesan" action AND a kebab exposing Blokir + Laporkan are present

### Requirement: Profile rendering carries no PII and does not log bodies

`ProfileScreen` and its data layer SHALL render only display fields: the display name, @handle, bio, the counts (including the post count), the Premium badge, the header city (`locationCity`), the join month and year ("Gabung {bulan} {tahun}", formatted from `joinedAt`; the raw instant is never shown), and the post cards of the profile lists, whose fields are governed by `mobile-profile-post-tabs`. The target `userId` and the listed posts' ids and author ids (UUIDs) MUST NOT be rendered in any UI node. No raw coordinates exist on this surface: the profile lists carry none. Tokens and response bodies MUST NOT be logged (`HttpClientFactory` stays at `LogLevel.HEADERS` with `Authorization` sanitization; this capability MUST NOT widen logging).

#### Scenario: The userId UUID is not in the rendered tree and not logged

- **GIVEN** a profile reached via `ProfileRoute("11111111-1111-1111-1111-111111111111")` with `username = "raka.jkt"`
- **WHEN** the screen is rendered
- **THEN** no UI node contains the UUID `11111111-1111-1111-1111-111111111111` (the display identity is shown) AND `HttpClientFactory` remains at `LogLevel.HEADERS` (bodies not logged)

#### Scenario: The header and the post list render display fields only

- **GIVEN** that profile with `joinedAt = "2026-02-14T03:00:00Z"`, `locationCity = "Jakarta Selatan"`, and one listed post whose `id` is a UUID and whose `author_user_id` is the profile's UUID
- **WHEN** the screen is rendered
- **THEN** the header shows "Jakarta Selatan" and "Gabung Feb 2026" AND no UI node contains either UUID or the raw `2026-02-14T` instant
