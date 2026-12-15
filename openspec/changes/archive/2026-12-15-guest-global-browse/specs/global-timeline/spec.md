## MODIFIED Requirements

### Requirement: GET /api/v1/timeline/global endpoint exists

A Ktor route SHALL be registered at `GET /api/v1/timeline/global`. The route MUST require Bearer JWT authentication via the existing `auth-jwt` plugin; an unauthenticated request MUST receive HTTP 401 with error code `token_revoked` (the shared `auth-jwt` challenge body). The route handler MUST live under `backend/ktor/src/main/kotlin/id/nearyou/app/timeline/` alongside `NearbyTimelineService` and `FollowingTimelineService`. This route has no guest variant: a guest token is rejected with HTTP 401, and guests read the separate `GET /api/v1/guest/timeline/global` route owned by `guest-global-feed`.

#### Scenario: Unauthenticated rejected
- **WHEN** `GET /api/v1/timeline/global` is called with no `Authorization` header
- **THEN** the response is HTTP 401 with `error.code = "token_revoked"`

#### Scenario: Guest token rejected
- **WHEN** the request carries a valid guest token, as `Authorization: Guest` or `Authorization: Bearer`
- **THEN** the response is HTTP 401 AND the Global query does not run

#### Scenario: Authenticated routed to handler
- **WHEN** the same request is made with a valid Bearer JWT
- **THEN** the request reaches the handler (HTTP status is not 401)

### Requirement: Global route delegates read-rate-limit accounting to `timeline-read-rate-limit`

The `GET /api/v1/timeline/global` route handler SHALL delegate read-side rate-limit accounting (rolling 150-posts/hour hard cap + 50-posts/session soft cap, Free-tier only, Premium exempt) to the `timeline-read-rate-limit` capability per its full contract — for AUTHENTICATED callers only. Guest reads do not use this route. They use `GET /api/v1/guest/timeline/global`, whose cap is defined in `timeline-read-rate-limit` § "Guest feed reads are capped per guest token".

The route handler MUST:

- Run the rolling pre-check + session pre-check BEFORE the canonical Global SQL query (per `timeline-read-rate-limit` § "Limiter ordering and pre-execution before DB"). Pre-check key shapes are `{scope:rate_timeline_rolling}:{user:<user_id>}` and `{scope:rate_timeline_session}:{session:<user_id>__<sanitized_session_id>}`.
- On rolling-cap `RateLimited`: return HTTP 200 with `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }`. Do NOT execute the canonical Global SQL query. The existing Global query (FROM visible_posts, no follows filter, no spatial filter, bidirectional block exclusion, V7 likes LEFT JOIN, V8 reply-count LEFT JOIN LATERAL, V11 `city_name` projection from the trigger-populated column) and response shape requirements remain unchanged for the non-cap-hit path.
- On a successful response (rolling pre-check admitted, query executed, returning `N` posts where `0 ≤ N ≤ 30`): bump both buckets via `(N - 1).coerceAtLeast(0)` additional best-effort `tryAcquire` calls (1 already consumed at pre-check). Build the response per the existing Global response shape PLUS the optional `upsell` object per the `timeline-read-rate-limit` contract.
- Validate the `X-Session-Id` header per `timeline-read-rate-limit` § "X-Session-Id header validation"; substitute with `no-session` on missing or malformed values.
- For Premium callers (`subscription_status IN ('premium_active', 'premium_billing_retry')`): SKIP both pre-checks and post-increment entirely. Run the canonical Global query and respond per the existing shape; never include the `upsell` field.

The existing Global requirements (route + auth, query parameters, canonical query reading FROM visible_posts with bidirectional `user_blocks` NOT-IN exclusion + V7 likes LEFT JOIN + V8 reply-count LEFT JOIN LATERAL + V11 `city_name` projection from the trigger-populated column, keyset pagination, per-page cap of 30, response shape including `city_name` and excluding `distance_m`, and the existing integration test coverage) remain unchanged. The rate-limit gate is a NEW pre-DB short-circuit; it does NOT alter the SQL query, the response post shape, the cursor format, or any of the existing invariants.

#### Scenario: Free Global read at rolling cap returns empty + upsell.hard
- **WHEN** Free-tier caller A's rolling bucket holds 150 entries AND A issues `GET /api/v1/timeline/global`
- **THEN** the response is HTTP 200 with body `{ "posts": [], "nextCursor": null, "upsell": { "hard": true } }` AND zero `posts` SELECTs were issued to Postgres for the request

#### Scenario: Free Global read at session-soft-cap still returns posts with city_name
- **WHEN** Free-tier caller A's session bucket (under `X-Session-Id: SID`) is at 50/50 capacity AND the rolling bucket holds 80/150 entries AND A issues a Global read
- **THEN** the response is HTTP 200 with `posts.length > 0` (DB-permitting) AND `upsell.soft = true` AND every post in the response carries the `city_name` field per V11 invariant

#### Scenario: Premium Global read bypasses rate limit
- **WHEN** Premium caller A (`subscription_status = 'premium_active'`) issues a Global read after having read 500 posts in the last hour
- **THEN** the response is HTTP 200 with the Global content AND no `upsell` field AND zero rate-limit Redis calls were issued for this request (verified via Redis-counter spy)

#### Scenario: Cross-tab accumulation — Global read at cap-after-mixed-reads
- **WHEN** Free-tier caller A has read 60 posts on Nearby (2 pages of 30) + 60 on Following (2 pages of 30) + 30 on Global (1 page of 30) within the current hour AND A issues a 6th request on Global
- **THEN** the 6th Global response is HTTP 200 with `posts = []` AND `upsell.hard = true` (the rolling cap aggregates across all three tabs per the `timeline-read-rate-limit` capability contract)

#### Scenario: Guest reads never touch the signed-in buckets
- **WHEN** a guest reads `GET /api/v1/guest/timeline/global`
- **THEN** no key with scope `rate_timeline_rolling` or `rate_timeline_session` is written, only the guest key

#### Scenario: Global below caps — response shape unchanged
- **WHEN** Free caller A is below both caps AND issues a Global read returning 18 posts
- **THEN** the response body matches the existing Global response shape exactly (the `upsell` key is NOT present, `distance_m` is absent, `city_name` is present per V11) AND all per-post fields are present

#### Scenario: Global per-page cap and post-increment math
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND issues a Global read returning the page-cap of 30 posts
- **THEN** the rolling bucket holds exactly 30 entries after the response (1 from pre-check + `(30-1) = 29` best-effort additional `tryAcquire` calls all admitted) AND every post carries `city_name` per V11 AND no `distance_m` field on any post

#### Scenario: Global empty-result-set on a fresh-region query still consumes 1 rolling slot
- **WHEN** Free-tier caller A is at slot 0/150 rolling AND issues a Global read at a moment when no visible posts exist (an empty test-DB scenario)
- **THEN** the response is HTTP 200 with `posts = []` AND `next_cursor = null` AND no `upsell` field (below caps) AND the rolling bucket holds exactly 1 entry after the response
