## MODIFIED Requirements

### Requirement: GET /api/v1/users/{user_id} returns a single user's profile

A Ktor route SHALL be registered at `GET /api/v1/users/{user_id}` requiring Bearer JWT auth via the `AUTH_PROVIDER_USER` provider. On success it MUST return `200 OK` with a JSON `UserProfileResponse` body projecting the target user. The response shape MUST be (camelCase keys, matching the repo's timeline-DTO wire convention):

```json
{
  "userId": "<uuid>",
  "username": "<string>",
  "displayName": "<string>",
  "bio": "<string|null>",
  "followerCount": 0,
  "followingCount": 0,
  "postCount": 0,
  "joinedAt": "<ISO-8601 instant>",
  "locationCity": "<string|null>",
  "isSelf": false,
  "followedByViewer": false,
  "isPremium": false,
  "isPrivate": null,
  "usernameLastChangedAt": null
}
```

**Null fields are omitted.** Null-valued fields are OMITTED from the serialized JSON, NOT emitted as `"key": null`: the app-wide `ContentNegotiation` uses `Json { explicitNulls = false }`. Concretely:

- `bio` is absent when the user has no bio;
- `locationCity` is absent when it is null (see "The header location is the newest visible post's city");
- `isPrivate` and `usernameLastChangedAt` are absent on every other-user read;
- `usernameLastChangedAt` is also absent on the self read of a user who never changed their username.

The JSON above shows the logical shape. A consuming client MUST treat an absent `bio` / `locationCity` / `isPrivate` / `usernameLastChangedAt` key as `null` (declare the client DTO field nullable-with-default).

**Field rules.**

- `isPremium` MUST be `true` if and only if the target's `subscription_status` is `premium_active` (`free` and `premium_billing_retry` both read as `false`).
- `followedByViewer` MUST reflect whether the calling viewer has a `follows` edge to the target, and MUST be `false` whenever `isSelf` is `true`.
- `isPrivate` and `usernameLastChangedAt` are self-only (see the self-only-state requirements below).
- `postCount`, `joinedAt` and `locationCity` follow their own requirements below.
- The response MUST NOT include a suspension field — see "Suspension state is NOT carried by this endpoint" below.

#### Scenario: Viewer reads another user's public profile
- **WHEN** an authenticated viewer V calls `GET /api/v1/users/{T}` for an existing, non-blocked, non-shadow-banned user T whom V does not follow
- **THEN** the response is `200` with `userId = T`, the target's `username` / `displayName` / `bio`, `isSelf = false`, `followedByViewer = false`, a numeric `postCount`, a `joinedAt` instant, `isPrivate` absent/`null` and `usernameLastChangedAt` absent (other-user read), and no `suspendedUntil` key

#### Scenario: followedByViewer reflects an existing follow edge
- **WHEN** an authenticated viewer V who follows T calls `GET /api/v1/users/{T}`
- **THEN** the response is `200` with `followedByViewer = true`

#### Scenario: isPremium reflects subscription status
- **WHEN** an authenticated viewer reads a target whose `subscription_status` is `premium_active`
- **THEN** the response `isPremium` is `true`
- **WHEN** the target's `subscription_status` is `free` or `premium_billing_retry`
- **THEN** the response `isPremium` is `false`

## ADDED Requirements

### Requirement: postCount counts the posts the profile's post list shows

`postCount` MUST count the target's posts in the same set the profile post list (`profile-post-lists`) shows:

- **Other-user read:** `COUNT(*)` over `visible_posts` where `author_id` is the target. Auto-hidden and soft-deleted posts are excluded.
- **Self read:** `COUNT(*)` over raw `posts` where `author_id` is the caller AND `deleted_at IS NULL`. This is the own-content path, so a shadow-banned caller's and an auto-hidden post still count for their author.

`postCount` is a viewer-independent aggregate over the list's visibility set:

- it MUST NOT be filtered per viewer;
- it MUST be returned even when the private gate hides the list from a non-follower (a blocked pair already gets the constant 404).

#### Scenario: Other-user postCount excludes hidden and deleted posts
- **GIVEN** T has 3 visible posts, 1 auto-hidden post and 1 soft-deleted post
- **WHEN** another viewer reads T's profile
- **THEN** `postCount = 3`

#### Scenario: Self postCount includes the author's auto-hidden post
- **GIVEN** the same T reads their own profile
- **WHEN** the response arrives
- **THEN** `postCount = 4` (the auto-hidden post counts for its author; the deleted one does not)

#### Scenario: postCount is shown for a gated private profile
- **GIVEN** T is effectively private with 2 visible posts and V does not follow T
- **WHEN** V reads T's profile
- **THEN** `postCount = 2`

### Requirement: joinedAt is the account creation instant

`joinedAt` MUST be the target's `users.created_at`, serialized as an ISO-8601 UTC instant string (`java.time.Instant.toString()`). It MUST be present on both self and other-user reads. The one exception: `users.created_at` has `DEFAULT NOW()` but no `NOT NULL`, so a row holding NULL omits the key instead of failing the read. Clients format it to a month and year in the device time zone.

#### Scenario: joinedAt round-trips the creation instant
- **GIVEN** T's `created_at` is `2026-02-14T03:00:00Z`
- **WHEN** any viewer reads T's profile
- **THEN** `joinedAt` parses back to the instant `2026-02-14T03:00:00Z`

### Requirement: The header location is the newest visible post's city

`locationCity` MUST be the `city_name` of the target's newest post in the same set the post list shows: newest by `(created_at DESC, id DESC)`, over `visible_posts` for an other-user read and over own non-deleted `posts` for a self read. An empty or NULL `city_name` MUST yield `null`.

It MUST be `null`, and therefore omitted on the wire, when any of these holds:

- the target has no such post;
- the newest such post has no city;
- on an other-user read, the target is effectively private (the canonical formula, including the 72-hour grace) AND the viewer does not follow them. This is the same gate as the post list, so the header never reveals a location the list hides.

#### Scenario: Location comes from the newest visible post
- **GIVEN** T's visible posts, newest first, have `city_name` "Jakarta Selatan" and "Bandung"
- **WHEN** a viewer reads T's profile
- **THEN** `locationCity = "Jakarta Selatan"`

#### Scenario: A newest post without a city yields no location
- **GIVEN** T's newest visible post has a NULL `city_name`
- **WHEN** a viewer reads T's profile
- **THEN** the `locationCity` key is absent

#### Scenario: A gated private profile hides the location
- **GIVEN** T is effectively private with visible posts, and V does not follow T
- **WHEN** V reads T's profile
- **THEN** the `locationCity` key is absent
- **WHEN** a follower of T reads the same profile
- **THEN** `locationCity` is the newest visible post's city

#### Scenario: The grace window hides the location; a stale Free opt-in does not
- **GIVEN** T is Free with a future `privacy_flip_scheduled_at` and visible posts, and separately T is Free with `private_profile_opt_in = TRUE` and no grace, and V does not follow T
- **WHEN** V reads T's profile each time
- **THEN** the `locationCity` key is absent in the grace case AND present in the stale-opt-in case

#### Scenario: A user with no posts has no location
- **WHEN** a viewer reads the profile of a user who has never posted
- **THEN** `postCount = 0` AND the `locationCity` key is absent
