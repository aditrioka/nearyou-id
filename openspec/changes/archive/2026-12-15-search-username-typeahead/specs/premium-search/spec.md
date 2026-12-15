## ADDED Requirements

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
