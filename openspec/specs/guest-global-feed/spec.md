# guest-global-feed Specification

## Purpose
Lets a visitor without an account read the newest posts of the Global timeline. The capability owns two endpoints: `POST /api/v1/guest/session`, which issues an anonymous 24-hour guest token, and `GET /api/v1/guest/timeline/global`, which returns one page of at most 10 posts and has no cursor. It also owns the rules that keep this open door narrow: limits on issuing tokens per network and in total, a feed that never shows more than a signed-in stranger sees (effectively private authors are left out), and a response shape without author ids, coordinates or photos.

The hourly read cap per token lives in `timeline-read-rate-limit`, the confinement of guest tokens in `auth-jwt`, and the app side in `mobile-guest-browse`. Device attestation and the fingerprint limit on issuance are a declared later step (#714).
## Requirements
### Requirement: Guest session endpoint issues an anonymous token

`POST /api/v1/guest/session` SHALL be reachable without authentication and SHALL respond HTTP 200 with `{ "guest_token": <string>, "expires_in": 86400 }` (snake_case, the auth-route convention). The endpoint SHALL NOT read a request body, SHALL NOT read or write the database, and SHALL NOT create any user-linked record.

The token SHALL be an RS256 JWT signed with the existing REST key and its `kid`. It SHALL carry `scope = "guest"`, a random UUID `jti`, `iat`, and an `exp` 24 hours after `iat`. It MUST NOT carry `sub`, `token_version`, or any value derived from the client (IP address, device, location).

#### Scenario: Session issued

- **WHEN** `POST /api/v1/guest/session` is called with no `Authorization` header and no body
- **THEN** the response is HTTP 200 with a non-empty `guest_token` AND `expires_in = 86400`

#### Scenario: Token carries only anonymous claims

- **WHEN** an issued guest token is decoded
- **THEN** its claims are exactly `scope`, `jti`, `iat` and `exp` AND `scope` is `"guest"` AND `jti` parses as a UUID AND `exp - iat` is 86400 seconds

#### Scenario: Each session has its own identity

- **WHEN** two guest sessions are issued
- **THEN** their `jti` values differ

### Requirement: Guest session issuance is rate limited

The endpoint SHALL evaluate three sliding-window limits through the shared `RateLimiter.tryAcquireByKey`, in this order, before any other work. The first exhausted limit SHALL end the request:

| Order | Key | Capacity | Window |
|---|---|---|---|
| 1 | `{scope:rate_guest_issue}:{ip:<hashed-ip>}` | 60 | 1 hour |
| 2 | `{scope:rate_guest_issue_sustained}:{ip:<hashed-ip>}` | 300 | 24 hours |
| 3 | `{scope:rate_guest_issue_global}:{global:1}` | 10,000 | 1 minute |

`<hashed-ip>` SHALL be `rateLimitIpHash(call.clientIp)`, so an IPv6 client is bucketed by its /64. The raw IP MUST NOT appear in a key, a log line, or a span.

An exhausted limit SHALL answer HTTP 429 with a positive `Retry-After` header in seconds and the standard error envelope with code `rate_limited`. No token SHALL be issued.

When the global limit rejects a request, the slots it took in the two per-IP buckets SHALL be released. Each rejection SHALL log one structured line that names the limit and carries no IP value.

When the limiter is the NoOp implementation or Redis is unreachable, the request SHALL be admitted, matching every shipped limiter.

#### Scenario: Hourly network limit

- **WHEN** 61 guest sessions are requested from one client IP within an hour
- **THEN** the first 60 return HTTP 200 AND the 61st returns HTTP 429 with code `rate_limited` and a positive `Retry-After`, and no token

#### Scenario: Sustained network limit

- **GIVEN** a client IP whose 24-hour bucket holds 300 entries and whose hourly bucket has room
- **WHEN** it requests a guest session
- **THEN** the response is HTTP 429

#### Scenario: Global limit

- **GIVEN** the global bucket is full
- **WHEN** a client IP with room in both of its own buckets requests a guest session
- **THEN** the response is HTTP 429 AND both per-IP buckets hold as many entries as before the request

#### Scenario: A blocked network does not use the global budget

- **WHEN** two requests in a row are rejected by a per-IP limit
- **THEN** both return HTTP 429 AND the global bucket is not consulted AND no slot is released

#### Scenario: A rejection is logged without the address

- **WHEN** any limit rejects a request
- **THEN** one log line names that limit AND it contains neither the raw IP nor its hash

#### Scenario: Addresses in one IPv6 /64 share a bucket

- **WHEN** the hourly capacity is used up from addresses inside one IPv6 /64 and another address in that /64 requests a session
- **THEN** the response is HTTP 429 AND a request from a different /64 is admitted

#### Scenario: Keys never carry a raw IP

- **WHEN** any issuance key is built
- **THEN** it has the two-segment hash-tag form above AND its `ip` value is the 16-hex hash

#### Scenario: No Redis admits

- **WHEN** the bound limiter is the NoOp implementation
- **THEN** every guest session request returns HTTP 200

### Requirement: Guest Global feed endpoint returns one page

`GET /api/v1/guest/timeline/global` SHALL be mounted only under the guest realm (`auth-jwt` § "Guest tokens are confined to the guest realm"). It SHALL return HTTP 200 with at most the 10 newest eligible posts, ordered by `(created_at DESC, id DESC)`.

The endpoint SHALL NOT page. The response MUST NOT contain a cursor, and query parameters (including `cursor`) SHALL be ignored. The page size SHALL NOT be configurable by the client. This is the 10-posts-per-session soft cap.

The page is identical for every guest. The backend SHALL serve it from an in-process copy that is at most 5 seconds old, and SHALL run at most one feed query at a time per instance. Authentication and the hourly cap SHALL still be evaluated on every request.

#### Scenario: No token

- **WHEN** the endpoint is called without an `Authorization` header
- **THEN** the response is HTTP 401 AND no query runs

#### Scenario: At most ten newest posts

- **GIVEN** 12 eligible posts
- **WHEN** a guest reads the feed
- **THEN** the response holds the 10 newest, newest first

#### Scenario: Same-instant posts have a stable order

- **GIVEN** several eligible posts with an identical `created_at`
- **WHEN** a guest reads the feed twice
- **THEN** both responses list them in the same order, by `id` descending

#### Scenario: A cursor changes nothing

- **WHEN** a guest calls the endpoint with `?cursor=<a valid signed-in cursor>` or any other query parameter
- **THEN** the response is the same first page AND it contains no cursor field

#### Scenario: Reads within five seconds share one query

- **WHEN** several guests read the feed at the same moment, and again within 5 seconds
- **THEN** one feed query runs AND every response holds the same posts

#### Scenario: The copy expires

- **GIVEN** a guest has read the feed
- **WHEN** a post on that page is auto-hidden and a guest reads the feed more than 5 seconds after the first read
- **THEN** the post is absent

#### Scenario: A cancelled or failed load does not affect others

- **GIVEN** several guests waiting for the same load
- **WHEN** the request that started it is cancelled, or the load fails once
- **THEN** the remaining requests get a page from a new load AND no failure is kept

#### Scenario: Empty feed

- **WHEN** no post is eligible
- **THEN** the response is HTTP 200 with `"posts": []` and no `upsell`

### Requirement: Guest feed never shows more than a signed-in stranger sees

The feed query SHALL read `FROM visible_posts` joined to `visible_users` on the author, and SHALL exclude every author whose profile is effectively private per the canonical `effectivePrivateSql` fragment, including the 72-hour grace window. It MUST NOT read raw `posts` or raw `users`, and MUST NOT read `actual_location`.

There is no viewer, so the query SHALL NOT read `user_blocks`, and SHALL read `post_likes` only to count a post's likes. The SQL-holding declaration SHALL carry `@AllowMissingBlockJoin` with that reason. `BlockExclusionJoinRule` itself MUST NOT be changed.

The reply count SHALL use the same expression as the signed-in feed: replies by shadow-banned or deleted repliers and deleted replies do not count. The like count SHALL be the signed-in one too (`post-likes` § "Post reads carry the public like count").

#### Scenario: Shadow-banned author

- **GIVEN** a post by an author with `is_shadow_banned = TRUE`
- **WHEN** a guest reads the feed
- **THEN** the post is absent

#### Scenario: Auto-hidden or deleted post

- **GIVEN** one post with `is_auto_hidden = TRUE` and one with `deleted_at` set
- **WHEN** a guest reads the feed
- **THEN** both are absent

#### Scenario: Premium author with a private profile

- **GIVEN** an author with `private_profile_opt_in = TRUE` whose `subscription_status` is `premium_active` or `premium_billing_retry`
- **WHEN** a guest reads the feed
- **THEN** the author's posts are absent

#### Scenario: Lapsed author inside the 72-hour flip window

- **GIVEN** an author whose Premium has ended and whose `privacy_flip_scheduled_at` is in the future
- **WHEN** a guest reads the feed
- **THEN** the author's posts are absent

#### Scenario: Lapsed author after the flip window

- **GIVEN** an author whose Premium has ended and whose `privacy_flip_scheduled_at` is in the past or null
- **WHEN** a guest reads the feed
- **THEN** the author's posts are present

#### Scenario: Opt-in without Premium does not hide

- **GIVEN** a Free author with `private_profile_opt_in = TRUE` and no scheduled flip
- **WHEN** a guest reads the feed
- **THEN** the author's posts are present

#### Scenario: Deleted account

- **GIVEN** a post whose author has `users.deleted_at` set
- **WHEN** a guest reads the feed
- **THEN** the post is absent

#### Scenario: Reply count skips hidden repliers

- **GIVEN** a post with one visible reply, one reply by a shadow-banned user, and one deleted reply
- **WHEN** a guest reads the feed
- **THEN** its `reply_count` is 1

#### Scenario: Like count skips hidden likers

- **GIVEN** a post liked by one visible user, one shadow-banned user and one deleted user
- **WHEN** a guest reads the feed
- **THEN** its `like_count` is 1

### Requirement: Guest post wire shape carries no author id or coordinates

Each post SHALL be serialized from a dedicated guest DTO with exactly these keys:

| Key | Value |
|---|---|
| `id` | Post UUID |
| `authorUsername`, `authorDisplayName` | Author identity as shown on the card |
| `authorIsPremium` | Boolean, always present: whether the author shows the Premium badge, per `content-author-premium` § "One rule decides the author Premium flag" |
| `content` | Post text |
| `city_name` | City name, `""` when unknown |
| `createdAt` | ISO-8601 |
| `reply_count` | Integer |
| `like_count` | Integer, always present: the public like count, per `post-likes` § "Post reads carry the public like count" |
| `editedAt` | ISO-8601; omitted when never edited |

The response MUST NOT contain the author's user id, latitude, longitude, any distance, any person's like state, or any sign that the post has a photo. Every post has text, so a post with a photo is served as its text. The names and casing of shared keys SHALL match the signed-in `GlobalPostDto`.

The response body SHALL be `{ "posts": [...] }`, plus `"upsell": { "hard": true }` only at the hourly cap.

#### Scenario: Exact key set

- **WHEN** a guest reads a feed that holds a text-only, never-edited post
- **THEN** that post object has exactly the keys `id`, `authorUsername`, `authorDisplayName`, `authorIsPremium`, `content`, `city_name`, `createdAt`, `reply_count`, `like_count`

#### Scenario: Optional keys appear when set

- **GIVEN** an edited post
- **WHEN** a guest reads the feed
- **THEN** the post also has `editedAt`

#### Scenario: A photo is never sent

- **GIVEN** a post with a photo
- **WHEN** a guest reads the feed
- **THEN** the post is listed AND the raw response body holds neither an `imageUrl` key nor the image id

#### Scenario: No identifiers in the raw body

- **WHEN** a guest reads a feed that holds posts with known authors and coordinates
- **THEN** the raw response body contains none of the author UUIDs AND none of the keys `authorUserId`, `latitude`, `longitude`, `distanceM`, `liked_by_viewer`

#### Scenario: Guests see the same flag as signed-in readers

- **GIVEN** posts on the feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** a guest reads the feed
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three

### Requirement: Guest issuance gains device attestation and a fingerprint limit later

Guest session issuance SHALL later require a verified device attestation payload (Play Integrity on Android, App Attest on iOS), SHALL answer HTTP 403 when verification fails, and SHALL add a per-device-fingerprint issuance limit of 5 tokens per hour together with the shared-network exception in `docs/05-Implementation.md` § CGNAT mitigation. With that exception in place the per-IP limits SHALL return to 10 per hour and 50 per 24 hours.

Until then the endpoint SHALL ignore any fingerprint or attestation value a client sends: an unverified fingerprint is chosen by the client and limits nobody.

This layer is deferred. Blocker categories (docs/12 §3): **(c)** attestation was set aside by operator decision on 2026-12-03; **(d)** App Attest belongs to the `apple-paid` lane. Tracking issue: [#714](https://github.com/aditrioka/nearyou-id/issues/714).

#### Scenario: Attestation is not checked yet

- **WHEN** `POST /api/v1/guest/session` is called without any attestation payload or device fingerprint, below the issuance limits
- **THEN** a guest token is issued

#### Scenario: A sent fingerprint has no effect yet

- **WHEN** six guest sessions are requested within an hour with the same fingerprint value in the body, below the issuance limits
- **THEN** all six are issued

