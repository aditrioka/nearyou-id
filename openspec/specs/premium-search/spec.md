# premium-search Specification

## Purpose

The premium-search capability adds `GET /api/v1/search` as a Premium-only full-text + fuzzy search across post content and usernames. It builds the FTS stack V4 deferred — the `pg_trgm` extension, the `posts.content_tsv` GENERATED column, and the GIN indexes on `content_tsv`, `content gin_trgm_ops`, and `username gin_trgm_ops` — and ranks results from `visible_posts JOIN visible_users` with bidirectional block exclusion, auto-hide filtering, and the Premium-private-profile gate. Free users receive `403 premium_required` (mobile renders the upsell), the `search_enabled` Remote Config kill switch returns `503` when toggled off, query length is bounded `2..100` post-NFKC, OFFSET is capped at 10000, and a 60-queries-per-hour Redis rate limit per Premium user defends the GIN heap-fetch path against deep-OFFSET DoS. `GET /api/v1/search/usernames` adds a Premium-only username typeahead over the same trigram index: up to 5 `visible_users` rows (prefix matches first, the threshold pinned to 0.3 per transaction) under the same block and private-profile rules, never the viewer's own row, with the same gate order and its own 300-per-hour bucket.
## Requirements
### Requirement: Search endpoint exposes Premium full-text + fuzzy search

The system SHALL expose `GET /api/v1/search?q=<query>&offset=<n>` that returns ranked post results joined with author profile, available only to authenticated Premium users. The endpoint MUST be protected by the `rest` JWT authenticator (RS256). The handler MUST resolve the viewer's `subscription_status` and reject non-Premium callers with `403 { error: "premium_required", upsell: true }` per `docs/05-Implementation.md:1185`. Guests without a JWT MUST receive `401`.

#### Scenario: Premium user searches successfully
- **WHEN** an authenticated user with `subscription_status IN ('premium_active', 'premium_billing_retry')` issues `GET /api/v1/search?q=jakarta&offset=0`
- **THEN** the response is `200` with body `{ results: [...], next_offset: <number | null> }` containing posts ranked by `ts_rank(content_tsv, plainto_tsquery('simple', 'jakarta')) DESC, created_at DESC`

#### Scenario: Free user receives Premium gate
- **WHEN** an authenticated user with `subscription_status = 'free'` calls the endpoint with any valid `q`
- **THEN** the response is `403` with body `{ error: "premium_required", upsell: true }` and no DB query is executed

#### Scenario: Guest receives 401
- **WHEN** the endpoint is called without an `Authorization` header (or with an invalid JWT)
- **THEN** the response is `401` with the standard auth-error envelope from the `rest` authenticator

#### Scenario: Premium-to-Free mid-session downgrade
- **WHEN** a viewer was Premium AND the server's authoritative `users.subscription_status` for that user has just been updated to `'free'` by an out-of-band webhook (e.g., RevenueCat `EXPIRATION` past grace) AND the viewer's existing JWT has not yet expired
- **THEN** the very next request to the search endpoint MUST return `403 premium_required` — the auth-jwt plugin issues a fresh `users.findById(userId)` read at every authenticated request (see `backend/ktor/src/main/kotlin/id/nearyou/app/auth/AuthPlugin.kt:67` and the `UserPrincipal` kdoc at line 27), so `principal.subscriptionStatus` reflects the authoritative DB state at request time, NOT a stale JWT-claim snapshot
- **AND** the search handler trusts the principal's `subscription_status` (consistent with project convention — see `LikeService.like` precedent at `backend/ktor/src/main/kotlin/id/nearyou/app/engagement/LikeService.kt:88`), so no second DB read is needed in the search hot path
- **AND** if the webhook handler ALSO bumps `users.token_version` (per the `auth-jwt-spec-debt-userprincipal-subscription-status` follow-up, action item 3), the existing JWT additionally fails token-version validation at the auth plugin and returns `401 token_revoked`, forcing a fresh sign-in cycle — but the subscription_status downgrade is already enforced even WITHOUT the token-version bump because of the per-request `findById` read

### Requirement: Canonical FTS query reads visible_posts joined with visible_users

The repository SHALL execute the canonical query from `docs/05-Implementation.md` § Search Implementation (PostgreSQL FTS + pg_trgm) verbatim. It MUST read `FROM visible_posts p JOIN visible_users u ON p.author_id = u.id` (per the `docs/05-Implementation.md` § Shadow Ban Implementation rule), and MUST include all of: the FTS-or-trigram match clause `p.content_tsv @@ plainto_tsquery('simple', :query) OR p.content % :query OR u.username % :query`, the auto-hide filter `p.is_auto_hidden = FALSE`, the bidirectional block exclusion via two `NOT IN (SELECT ... FROM user_blocks ...)` clauses, the Premium-private-profile gate, and `ORDER BY rank DESC, p.created_at DESC LIMIT 20 OFFSET :offset`. Reading raw `FROM posts` or `FROM users` is a CI lint violation and is forbidden.

The Premium-private-profile gate SHALL be `NOT (<canonical effective-private formula>) OR EXISTS (SELECT 1 FROM follows WHERE follower_id = :viewer_id AND followee_id = u.id)`. The formula is the shared fragment (`private-profile`), including the 72 h `privacy_flip_scheduled_at > now()` grace term, so search hides exactly the authors the other private read gates hide.

#### Scenario: Viewer-blocked-author exclusion
- **WHEN** viewer V has blocked author A AND V issues a search whose query matches one of A's posts
- **THEN** A's posts are excluded from V's results via the `author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)` clause

#### Scenario: Author-blocked-viewer exclusion
- **WHEN** author A has blocked viewer W AND W issues a search whose query matches one of A's posts
- **THEN** A's posts are excluded from W's results via the `author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)` clause

#### Scenario: Mutual block — both NOT-IN clauses fire idempotently
- **WHEN** viewer V and author A have blocked each other (two `user_blocks` rows: V→A and A→V) AND V issues a search whose query matches A's posts
- **THEN** A's posts are excluded from V's results AND the query plan does not error or double-count — the two NOT-IN clauses are independent set-membership checks, satisfying both is consistent

#### Scenario: Auto-hidden posts excluded
- **WHEN** a post P satisfies the FTS predicate AND `P.is_auto_hidden = TRUE`
- **THEN** P does NOT appear in any viewer's search results

#### Scenario: Shadow-banned authors excluded via visible_users
- **WHEN** an author A has `is_shadow_banned = TRUE` AND A's post matches the FTS predicate
- **THEN** the post does NOT appear in another viewer's search results because `JOIN visible_users` filters A out

#### Scenario: Shadow-banned viewer searches their own posts
- **WHEN** a viewer V has `is_shadow_banned = TRUE` AND V issues a search whose query matches one of V's own posts
- **THEN** V does NOT see their own posts in the search results — the canonical FTS query reads `JOIN visible_users` and `visible_posts`, both of which filter out V's own author rows; the own-content bypass documented in `docs/05-Implementation.md` § Shadow Ban Implementation is for the Repository-layer "my posts" path, NOT the search endpoint
- **AND** this is intentional: search is a discovery surface, not a self-archive surface; shadow-banned users still access their own posts via the user-profile own-content path which is NOT in scope of this capability

#### Scenario: Premium private-profile gate hides posts from non-followers
- **WHEN** an author A has `subscription_status IN ('premium_active', 'premium_billing_retry')` AND `private_profile_opt_in = TRUE` AND a viewer V does NOT follow A
- **THEN** A's posts do NOT appear in V's search results

#### Scenario: Premium private-profile gate exempts followers
- **WHEN** an author A has `subscription_status IN ('premium_active', 'premium_billing_retry')` AND `private_profile_opt_in = TRUE` AND a viewer V follows A
- **THEN** A's posts DO appear in V's search results when they match the FTS predicate

#### Scenario: Free private-profile (legacy) does not hide posts
- **WHEN** an author A has `subscription_status = 'free'` AND `private_profile_opt_in = TRUE` AND no future `privacy_flip_scheduled_at` (a stale opt-in)
- **THEN** A's posts DO appear in any viewer's search results, because A is not effectively private

#### Scenario: The privacy-flip grace window hides posts from non-followers
- **WHEN** an author A has `subscription_status = 'free'` AND `privacy_flip_scheduled_at` in the future (the 72 h grace after a downgrade) AND a viewer V does NOT follow A
- **THEN** A's posts do NOT appear in V's search results, AND they DO appear for a viewer who follows A

#### Scenario: Username fuzzy match via pg_trgm
- **WHEN** the query string is `aditrioka` AND a user has `username = 'aditrioka_id'` AND that user has at least one matching post
- **THEN** the post is included in the result set via the `u.username % :query` trigram predicate

### Requirement: search_enabled Remote Config flag acts as kill switch

The handler MUST consult the `search_enabled` Firebase Remote Config boolean flag (declared in `docs/05-Implementation.md:1413`, default `TRUE`) before executing the FTS query. When the flag is `FALSE`, the response MUST be `503 { error: "search_disabled" }` with no DB query executed AND no rate-limit slot consumed (the kill-switch path short-circuits before the rate-limit gate to prevent probe-polling from burning user quota during incidents). The flag value is read through the shared 30-second Redis cache (`remote-config-flag-reads`), so a flip takes effect within 30 seconds. While Remote Config cannot be read, a search that was last read as `FALSE` SHALL stay off. A flag that is not set, or that cannot be read and was not last read as `FALSE`, uses the default `TRUE`.

#### Scenario: Kill switch returns 503 without DB or rate-limit hit
- **WHEN** `search_enabled` is `FALSE` AND a Premium user calls the endpoint
- **THEN** the response is `503` with body `{ error: "search_disabled" }` AND no Postgres query is issued AND no Redis rate-limit increment is performed

#### Scenario: Default TRUE permits queries
- **WHEN** `search_enabled` is `TRUE` (default per Remote Config declaration)
- **THEN** the handler proceeds to authentication + Premium gate + rate limit + DB query

#### Scenario: Search stays off while Remote Config gives no answer
- **GIVEN** the last value read from Remote Config is `search_enabled = FALSE` AND the cached value has expired
- **WHEN** Remote Config cannot be read AND a Premium user calls the endpoint
- **THEN** the response is `503` with body `{ error: "search_disabled" }`

### Requirement: Query length guard 2..100 chars (post-trim)

The handler MUST validate the `q` query parameter before any DB or Redis call. Validation MUST occur in this order:

1. URL-decode the parameter
2. Apply NFKC normalization (matches the post-content normalization rule in `docs/02-Product.md` § Post System) and trim leading/trailing Unicode whitespace
3. Reject post-normalization queries with `q.length < 2` or `q.length > 100` Unicode code-points with `400 { error: "invalid_query_length" }`

The lower bound is `2` (not `1`) because a single-character query against `pg_trgm`'s default `similarity_threshold = 0.3` matches near-arbitrary content and forces a near-full-table trigram bitmap scan — adversarial DoS surface even within the 60/hour cap. The upper bound is `100` to bound `pg_trgm` cost on long inputs. URL-decoded code-point count is authoritative (not byte length).

#### Scenario: Empty query rejected
- **WHEN** the request URL is `GET /api/v1/search?q=`
- **THEN** the response is `400` with body `{ error: "invalid_query_length" }`

#### Scenario: Single-char query rejected
- **WHEN** the request URL has `q=a` (post-normalization length 1)
- **THEN** the response is `400` with body `{ error: "invalid_query_length" }`

#### Scenario: Whitespace-only query rejected post-trim
- **WHEN** the request URL has `q=%20%20%20` (URL-decodes to 3 spaces; post-trim length 0)
- **THEN** the response is `400` with body `{ error: "invalid_query_length" }` AND no rate-limit slot is consumed AND no `plainto_tsquery` call is issued

#### Scenario: Oversized query rejected
- **WHEN** the request URL has a `q` parameter whose post-normalization length exceeds 100 code points
- **THEN** the response is `400` with body `{ error: "invalid_query_length" }`

#### Scenario: 2-char boundary accepted
- **WHEN** the request URL has `q=ab` (post-normalization length 2)
- **THEN** the handler proceeds past the length guard

#### Scenario: 100-char boundary accepted
- **WHEN** the request URL has a `q` parameter whose post-normalization length is exactly 100 code points
- **THEN** the handler proceeds past the length guard

### Requirement: pg_trgm.similarity_threshold pinned to 0.3 per session

The repository SHALL execute `SET LOCAL pg_trgm.similarity_threshold = 0.3` (or equivalent connection-scoped pin) before each FTS query, OR the application SHALL include an integration-test assertion that `SHOW pg_trgm.similarity_threshold` returns `0.3` at query time. This pins the canonical default explicitly so a future Postgres GUC change or extension upgrade does not silently shift the `%` operator's match semantics.

#### Scenario: Similarity threshold is 0.3 at query time
- **WHEN** the FTS query path executes against a freshly-leased connection
- **THEN** `SHOW pg_trgm.similarity_threshold` returns `0.3`

### Requirement: Hourly Layer-2 rate limit at 60 queries per Premium user

The handler MUST enforce 60 queries per rolling 60-minute window per authenticated Premium user via the shared `RateLimiter` interface from the `rate-limit-infrastructure` capability.

#### Scenario: Redis key respects canonical hash-tag form
- **WHEN** the rate limiter constructs its Redis key for user `u123`
- **THEN** the key equals `{scope:rate_search}:{user:u123}` (two separate hash-tag segments matching the `ReportRateLimiter.keyFor` precedent at `backend/ktor/src/main/kotlin/id/nearyou/app/moderation/ReportRateLimiter.kt:92` — `RedisHashTagRule` accepts this form)

#### Scenario: Window is Duration.ofHours(1)
- **WHEN** the rate limiter constructs its `RateLimiter.tryAcquire(...)` call
- **THEN** the `window` argument is `Duration.ofHours(1)` (3600 seconds, sliding)

#### Scenario: Hourly cap is exempt from computeTTLToNextReset
- **WHEN** static analysis (`RateLimitTtlRule`) inspects the rate-limit call site
- **THEN** the rule does NOT fire — the helper `computeTTLToNextReset(user_id)` is reserved for daily WIB-stagger caps, not hourly Layer-2 caps

#### Scenario: 60 queries within an hour all succeed
- **WHEN** a Premium user issues 60 search queries within a 60-minute window
- **THEN** all 60 receive `200` AND no `429` is returned

#### Scenario: 61st query in the same hour returns 429
- **WHEN** a Premium user issues a 61st search query within the same 60-minute window
- **THEN** the response is `429` with a `Retry-After` header whose value equals `RateLimiter.Outcome.RateLimited.retryAfterSeconds` (seconds until the oldest entry in the window expires)

### Requirement: Pagination via OFFSET with next_offset cursor and bounded offset

The handler MUST accept an optional `offset` query parameter (default `0`, integer ≥ 0) and pass it as `OFFSET :offset` to the canonical query. The handler MUST reject `offset > 10000` with `400 { error: "invalid_offset" }` to defend against adversarial deep-OFFSET requests that force Postgres to materialize-and-discard a huge prefix from the GIN bitmap heap-fetch path (DoS surface even within the 60/hour cap; expensive per-query). The response body MUST include `next_offset`: the integer to use for the next page (typically `offset + results.length`), or `null` when fewer than 20 results were returned (signaling end of results).

#### Scenario: First page returns next_offset = 20 when full
- **WHEN** a query matches at least 21 posts AND the request omits `offset`
- **THEN** the response includes 20 results AND `next_offset = 20`

#### Scenario: Last page returns next_offset = null
- **WHEN** a query matches fewer than 20 posts at the requested offset
- **THEN** the response includes the available results AND `next_offset = null`

#### Scenario: Exactly-20-match boundary returns next_offset = 20 then empty page 2
- **WHEN** a query matches exactly 20 posts AND the request omits `offset`
- **THEN** page 1 returns 20 results AND `next_offset = 20`
- **AND** a follow-up request with `offset=20` returns `{ results: [], next_offset: null }`
- **AND** clients SHOULD treat `results = []` as a terminal signal even when `next_offset != null` was returned by the previous page

#### Scenario: Negative or non-integer offset rejected
- **WHEN** the request includes `offset=-1` or `offset=abc`
- **THEN** the response is `400` with body `{ error: "invalid_offset" }`

#### Scenario: Excessive offset rejected
- **WHEN** the request includes `offset=10001` (or any value greater than 10000)
- **THEN** the response is `400` with body `{ error: "invalid_offset" }` AND no DB query is executed

#### Scenario: Concurrent insert can shift offsets (documented limitation)
- **WHEN** a new matching post is inserted between the client's page-1 and page-2 requests
- **THEN** the page-2 OFFSET semantics MAY produce a duplicate or missing row at the page boundary — this is a known FTS+OFFSET limitation that the spec accepts; clients tolerating this are correct; clients requiring strict consistency MUST use a future cursor-based pagination (out of scope for this capability)

### Requirement: 'simple' tsvector configuration is the MVP choice

The query MUST use `plainto_tsquery('simple', :query)` (matching the `posts.content_tsv` GENERATED column's `to_tsvector('simple', content)` definition from `docs/05-Implementation.md:562`). The `'simple'` config performs no stemming and no Indonesian stopword removal — this is an explicit MVP limitation per `docs/05-Implementation.md:1159`. Any future upgrade to a custom Indonesian dictionary MUST update both the GENERATED column expression (Flyway migration) AND this requirement in lockstep.

#### Scenario: Lexeme-level matching, no stemming
- **WHEN** the query is `makanan` AND a post contains the word `makan` (and no other lexemes match the trigram threshold)
- **THEN** the post does NOT match the FTS predicate (the `'simple'` config does not stem `makanan` to `makan`)
- **AND** the post is NOT returned via the trigram `%` operator either when string similarity is below `pg_trgm.similarity_threshold` (0.3 per pinned default — the trigram clause is the fallback for fuzzy intent but does not bridge the stemming gap on short words)

#### Scenario: Case-insensitive matching via 'simple'
- **WHEN** the query is `JAKARTA` (uppercase) AND a post contains `jakarta` (lowercase)
- **THEN** the post matches via the FTS predicate — the `'simple'` config lowercases at lexeme generation, so `JAKARTA` → lexeme `jakarta` matches the stored `content_tsv` lexeme `jakarta`

### Requirement: Username suggestion endpoint returns up to five matching users

The system SHALL expose `GET /api/v1/search/usernames?q=<prefix>`, protected by the `rest` JWT authenticator, returning `200` with body `{ "users": [ { "user_id": <uuid string>, "username": <string>, "display_name": <string>, "is_premium": <boolean> } ] }` (snake_case, at most 5 entries). `is_premium` SHALL be `subscription_status = 'premium_active'` (the follow-list row projection). A user SHALL match when `username LIKE '<prefix>%'` (with `\`, `%` and `_` in the prefix escaped) OR `username % <prefix>`. Results SHALL be ordered prefix matches first, then `similarity(username, <prefix>) DESC`, then `username ASC`. Guests without a JWT SHALL receive `401`.

#### Scenario: Prefix matches are returned ranked first

- **WHEN** a Premium viewer calls `GET /api/v1/search/usernames?q=adi` AND users `adi_kopi`, `adinda.r` and `kadi_x` exist (no blocks, public)
- **THEN** the response is `200` AND `adi_kopi` and `adinda.r` appear before any non-prefix match AND each entry carries `user_id`, `username`, `display_name` and `is_premium`

#### Scenario: A fuzzy match is returned via pg_trgm

- **WHEN** the prefix is `aditrioak` AND a user `aditrioka` exists
- **THEN** `aditrioka` is returned via the `username % <prefix>` predicate

#### Scenario: At most five users are returned

- **WHEN** seven usernames start with the prefix
- **THEN** exactly 5 entries are returned

#### Scenario: Underscore in the prefix is literal

- **WHEN** the prefix is `ab_c` AND users `ab_cd` and `abxcdefghijklmnop` exist (the long distinct tail keeps the latter below the trigram threshold for `ab_c`)
- **THEN** `ab_cd` is returned AND `abxcdefghijklmnop` is not returned (the `_` is escaped, not a LIKE wildcard)

#### Scenario: is_premium reflects premium_active only

- **WHEN** matching users have `subscription_status` `premium_active`, `premium_billing_retry` and `free`
- **THEN** `is_premium` is `true` for the `premium_active` user only

#### Scenario: Guest receives 401

- **WHEN** the endpoint is called without a valid JWT
- **THEN** the response is `401`

### Requirement: Username suggestions honour shadow-ban, block and private-profile rules

The suggestion query SHALL read `FROM visible_users` (never raw `users`), SHALL exclude users in either direction of a `user_blocks` row with the viewer (two `NOT IN` clauses), and SHALL apply the shared effective-private fragment with the follower exemption: an effectively private user is returned only to a viewer who follows them. The viewer's own row SHALL never be returned, for any viewer (`u.id <> :viewer_id`), so the response cannot reveal whether the viewer is shadow-banned.

#### Scenario: The viewer's own row is never returned

- **WHEN** a Premium viewer types a prefix of their own username, once as a normal account and once while `is_shadow_banned = TRUE`
- **THEN** their own row is absent from both responses, while another matching user is returned in both

#### Scenario: Shadow-banned and deleted users never appear

- **WHEN** a user matching the prefix has `is_shadow_banned = TRUE`, and another has `deleted_at` set
- **THEN** neither appears in any viewer's suggestions

#### Scenario: Blocks exclude in both directions

- **WHEN** the viewer has blocked matching user A AND matching user B has blocked the viewer
- **THEN** neither A nor B appears

#### Scenario: A private profile appears only to followers

- **WHEN** a matching user P is effectively private (Premium + `private_profile_opt_in`, or inside the 72 h `privacy_flip_scheduled_at` grace)
- **THEN** P does not appear for a non-follower AND P appears for a viewer who follows P

#### Scenario: A stale Free opt-in does not hide the user

- **WHEN** a matching user has `subscription_status = 'free'`, `private_profile_opt_in = TRUE` and no future `privacy_flip_scheduled_at`
- **THEN** the user appears for any viewer

### Requirement: Username suggestion query guard, gates and order

The handler SHALL normalize `q` (NFKC, trim Unicode whitespace, drop one leading `@`, lowercase with `Locale.ROOT`) and SHALL reject any result not matching `^[a-z0-9_.]{2,60}$` with `400 { "error": "invalid_query" }`. The order SHALL be: guard → `search_enabled` kill switch (`503 { "error": "search_disabled" }`) → Premium gate (`403 { "error": "premium_required", "upsell": true }` for a `subscription_status` outside `premium_active` / `premium_billing_retry`) → rate limit → query. A request rejected before the rate limit SHALL consume no rate-limit slot and issue no DB query.

#### Scenario: Normalization accepts an @-prefixed mixed-case query

- **WHEN** `q` is `  @AdI ` for a Premium viewer
- **THEN** the query runs with the prefix `adi`

#### Scenario: Non-username queries are rejected before Redis and the DB

- **WHEN** `q` is empty, `a`, `ab cd`, a 61-character string, or contains an emoji
- **THEN** the response is `400 { "error": "invalid_query" }` AND no rate-limit slot is consumed AND no DB query is issued

#### Scenario: Kill switch returns 503 without a slot or DB call

- **WHEN** `search_enabled` is `false` AND a Premium viewer calls the endpoint with a valid prefix
- **THEN** the response is `503 { "error": "search_disabled" }` AND no slot is consumed AND no DB query is issued

#### Scenario: Free viewer receives the Premium gate

- **WHEN** a viewer with `subscription_status = 'free'` calls the endpoint with a valid prefix
- **THEN** the response is `403 { "error": "premium_required", "upsell": true }` AND no slot is consumed AND no DB query is issued

#### Scenario: premium_billing_retry is admitted

- **WHEN** a viewer with `subscription_status = 'premium_billing_retry'` calls the endpoint with a valid prefix
- **THEN** the response is `200`

### Requirement: Username suggestions have their own hourly rate limit of 300 per user

The handler SHALL enforce 300 requests per rolling 60-minute window per user through the shared `RateLimiter`, under the key `{scope:rate_search_suggest}:{user:<uuid>}` with `window = Duration.ofHours(1)`. The bucket SHALL be separate from the post-search `{scope:rate_search}` bucket in both directions. Being an hourly Layer-2 cap, it is exempt from `computeTTLToNextReset`. The 301st request in the window SHALL receive `429 { "error": "rate_limited" }` with `Retry-After` set to the limiter's `retryAfterSeconds`.

#### Scenario: Redis key respects the canonical hash-tag form

- **WHEN** the suggestion limiter builds its key for user `u123`
- **THEN** the key equals `{scope:rate_search_suggest}:{user:u123}`

#### Scenario: The 301st request in an hour returns 429

- **WHEN** a Premium viewer issues 300 suggestion requests within an hour AND then a 301st
- **THEN** the first 300 receive `200` AND the 301st receives `429` with a `Retry-After` header

#### Scenario: Suggestions do not spend the search budget

- **WHEN** a Premium viewer has exhausted the 300 suggestion slots
- **THEN** `GET /api/v1/search` still answers `200` AND, conversely, a viewer with 60 spent search slots still receives `200` from the suggestion endpoint

### Requirement: Username suggestion trigram threshold is pinned and index-backed

The repository SHALL execute `SET LOCAL pg_trgm.similarity_threshold = 0.3` in the transaction before the suggestion query. The match predicates SHALL be servable by `users_username_trgm_idx` (no migration).

#### Scenario: Threshold is 0.3 at query time

- **WHEN** the suggestion query runs on a connection whose session default is `pg_trgm.similarity_threshold = 0.9` AND a user's username has trigram similarity about 0.5 with the prefix (and is not a prefix match)
- **THEN** that user is still returned (the transaction-local `0.3` applies) AND the same `%` comparison outside the repository's transaction is false

#### Scenario: The match predicate uses the username trigram index

- **WHEN** `EXPLAIN` runs the suggestion match predicate with sequential scans disabled inside a rolled-back transaction
- **THEN** the plan scans `users_username_trgm_idx`

### Requirement: Search results carry the author Premium flag

Every element of the `GET /api/v1/search` response's `results` SHALL carry the snake_case boolean `author_is_premium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical FTS query SHALL project it from the `visible_users u` row it already joins. The match clause, the auto-hide filter, the block exclusion, the private-profile gate, the ordering and the paging SHALL be unchanged.

#### Scenario: Results carry each author's flag

- **GIVEN** posts that match a query by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** a Premium viewer searches for it
- **THEN** `author_is_premium` is `true` on the first author's result and `false` on the other three

