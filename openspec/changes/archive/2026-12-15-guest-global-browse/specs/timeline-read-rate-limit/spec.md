## RENAMED Requirements

- FROM: `### Requirement: Guest timeline read rate limit is explicitly NOT in scope`
- TO: `### Requirement: Guest feed reads are capped per guest token`

## MODIFIED Requirements

### Requirement: Guest feed reads are capped per guest token

`GET /api/v1/guest/timeline/global` SHALL enforce a rolling **hard** cap of 30 post deliveries per 1-hour sliding window per guest token. The key SHALL be `{scope:rate_timeline_rolling_guest}:{jti:<jti>}`, where `<jti>` is the UUID from the verified guest token, acquired through `RateLimiter.tryAcquireByKey`. The per-user rolling and session buckets above apply to signed-in callers only and MUST NOT be consulted for a guest.

Accounting SHALL follow the signed-in order: one pre-check slot before the feed query, then `(N - 1).coerceAtLeast(0)` best-effort increments for a response of `N` posts. When the pre-check is rate limited, the route SHALL return HTTP 200 with `{ "posts": [], "upsell": { "hard": true } }` and SHALL NOT run the query. Over-admission is bounded by 9 posts for one request and by 30 concurrent reads per token, the same shape as § "Concurrent same-user request bound".

The 10-posts-per-session soft cap SHALL be enforced by the endpoint's fixed single page (`guest-global-feed`), so there is no guest session bucket, `X-Session-Id` is ignored, and `upsell.soft` is never set for a guest.

Every other requirement in this capability covers the three signed-in timeline routes only. In particular § "Upsell response object shape" (its `next_cursor` rule included) does not apply to the guest response, whose shape is defined in `guest-global-feed`.

Without Redis the cap SHALL admit, matching the signed-in caps.

#### Scenario: Cap reached
- **GIVEN** a guest token whose bucket holds 30 entries
- **WHEN** it reads the guest feed
- **THEN** the response is HTTP 200 with `posts = []` and `upsell.hard = true` AND the feed query does not run

#### Scenario: A full page takes ten slots
- **GIVEN** a fresh guest token
- **WHEN** it reads a page of 10 posts
- **THEN** its bucket holds exactly 10 entries AND the response has no `upsell` key

#### Scenario: Fourth full page in an hour is refused
- **WHEN** a fresh guest token reads a 10-post page four times within an hour
- **THEN** the first three responses hold posts AND the fourth has `upsell.hard = true`

#### Scenario: An empty page takes one slot
- **WHEN** a guest reads the feed and no post is eligible
- **THEN** the bucket grows by exactly one entry

#### Scenario: Tokens do not share a bucket
- **GIVEN** one guest token at its cap
- **WHEN** a different guest token reads the feed
- **THEN** the response holds posts

#### Scenario: Signed-in buckets are untouched
- **WHEN** a guest reads the feed
- **THEN** no key with scope `rate_timeline_rolling` or `rate_timeline_session` is acquired
