# Auth — JWT

## Purpose

Defines the RS256 access-token format issued by the backend, the JWKS publication contract, the `kid` rotation slot, and the `token_version`-based instant-revocation check applied on every request in the user and appeal realms. It also defines the guest realm, which accepts anonymous guest tokens on the guest feed only, reads no user row and has no revocation check.

See `docs/05-Implementation.md § Authentication Implementation` for background.
## Requirements
### Requirement: RS256 access tokens

The backend SHALL issue access tokens signed with RS256. Each token MUST have a `kid` header identifying the signing key, and a payload containing at minimum `sub` (user UUID), `iat`, `exp`, and `token_version` (integer matching `users.token_version` at issuance time). Access-token TTL MUST be 15 minutes.

#### Scenario: Token round-trip
- **WHEN** the issuer mints a token for user `u` with version `v`, then the verifier reads it
- **THEN** verification succeeds and the parsed claims include `sub == u`, `token_version == v`, `exp - iat == 900`

#### Scenario: kid header present
- **WHEN** any access token is decoded
- **THEN** the JOSE header contains a non-empty `kid` field

#### Scenario: Expired token rejected
- **WHEN** a token whose `exp` is in the past is verified
- **THEN** verification fails with an expiration error and the call is treated as 401

### Requirement: JWKS endpoint

`GET /.well-known/jwks.json` SHALL return a JSON document listing the public key(s) currently configured for signing, in JWKS format. Each key MUST include `kty`, `kid`, `use = "sig"`, `alg = "RS256"`, `n`, and `e`. The endpoint MUST be public (no auth) and SHOULD be cacheable (`Cache-Control` set).

#### Scenario: Endpoint returns valid JWKS
- **WHEN** an unauthenticated client calls `GET /.well-known/jwks.json`
- **THEN** the response is HTTP 200, `Content-Type: application/json`, and the body parses as `{ "keys": [ { ... } ] }` with at least one key

#### Scenario: kid in response matches token header
- **WHEN** an access token is minted and the JWKS is fetched
- **THEN** the token's `kid` header matches the `kid` of one key in the JWKS response

### Requirement: Token-version revocation check

Every authenticated request SHALL re-validate the token's `token_version` claim against `users.token_version` for the same `sub`. A mismatch MUST produce HTTP 401 with error code `token_revoked`.

#### Scenario: Same version accepted
- **WHEN** a request arrives with a JWT whose `token_version` equals `users.token_version` for that user
- **THEN** the request reaches the route handler and `call.principal()` returns a `UserPrincipal` with the user's id

#### Scenario: Stale version rejected
- **WHEN** `users.token_version` has been incremented after the JWT was issued and a request arrives with the old `token_version`
- **THEN** the response is HTTP 401 with body `{ "error": { "code": "token_revoked", ... } }`

### Requirement: Banned and suspended users blocked

The same middleware SHALL also reject requests whose subject user has `is_banned = TRUE` (HTTP 403, code `account_banned`) or whose `suspended_until` is in the future (HTTP 403, code `account_suspended`).

**Single carve-out — the ban-exempt appeal realm.** The backend SHALL also provide one dedicated, separately-named authenticated realm (the "appeal" realm) that performs the full JWT signature and `token_version` revocation check, rejects a soft-deleted (`deleted_at IS NOT NULL`) or unknown subject, and populates the `UserPrincipal`, but does NOT apply the `is_banned` / `suspended_until` 403 short-circuit. This realm MUST be mounted on ONLY the appeal-submission and own-appeal-status routes (per the `content-moderation-appeal` capability), so an actioned user can contest the action. The shared per-request `users`-row SELECT and `token_version` check are factored so both realms reuse them, differing only in whether the `is_banned` / `suspended_until` gate short-circuits.

**Limited-scope tokens are confined to the appeal realm.** The limited-scope appeal token issued at sign-in (per `auth-signin`) and on a refused refresh (per `auth-session`) carries `scope = "appeal"`. Every standard (non-appeal) authenticated realm MUST reject any token bearing `scope = "appeal"` with HTTP 401 `token_revoked`, so a limited appeal token can never reach a normal authenticated route. The appeal realm itself does not require a particular `scope` (a normal-scope token reaching it simply authenticates and is then handled by the route — e.g. a non-banned caller receives `409 no_actionable_moderation`); the confinement is enforced on the standard side. As before, missing/invalid-signature requests never reach either validate block (the underlying JWT provider rejects them with 401, no `UserPrincipal`).

#### Scenario: Banned user
- **WHEN** the subject user has `is_banned = TRUE` and a request with an otherwise-valid JWT arrives
- **THEN** the response is HTTP 403, code `account_banned`

#### Scenario: Active suspension
- **WHEN** the subject user has `is_banned = FALSE` AND `suspended_until > NOW()` (a suspension by an admin also sets `is_banned`, so it is answered with `account_banned`)
- **THEN** the response is HTTP 403, code `account_suspended`

#### Scenario: Ban-exempt appeal realm authenticates a banned subject
- **GIVEN** a route mounted under the appeal realm
- **WHEN** a request arrives from a subject with `is_banned = TRUE` and a JWT whose `token_version` matches `users.token_version`
- **THEN** authentication succeeds (no `account_banned` / `account_suspended` short-circuit) and `call.principal()` returns the populated `UserPrincipal`

#### Scenario: Ban-exempt realm still enforces token revocation
- **WHEN** a request to an appeal-realm route arrives with a JWT whose `token_version` is older than `users.token_version`
- **THEN** the response is HTTP 401, code `token_revoked` (the realm relaxes ONLY the ban gate, not the revocation check)

#### Scenario: Standard realm rejects a limited appeal-scope token
- **WHEN** a token bearing `scope = "appeal"` is presented to any standard (non-appeal) authenticated route
- **THEN** the response is HTTP 401, code `token_revoked`, and no normal access is granted

#### Scenario: Appeal realm rejects an unauthenticated request
- **WHEN** a request to an appeal-realm route arrives with no `Authorization` header, or a JWT whose signature does not verify
- **THEN** the response is HTTP 401 and no `UserPrincipal` is populated (the realm authenticates a *valid* token; it does not authenticate an absent or forged one)

#### Scenario: Appeal realm rejects a soft-deleted subject
- **WHEN** a request to an appeal-realm route arrives from a subject whose `users.deleted_at IS NOT NULL`, even with a matching `token_version`
- **THEN** the request is rejected (a deleted account cannot submit or read appeals; the `deleted_at` gate is retained, only the ban gate is relaxed)

### Requirement: `UserPrincipal.subscriptionStatus` field

The `UserPrincipal` returned by the auth-jwt plugin's validate block SHALL carry a `subscriptionStatus: String` field populated from the authenticated user's `users.subscription_status` column at JWT validation time. The string value MUST be one of the three CHECK-enforced tiers per [`V2__auth_foundation.sql:23-24`](../../../../backend/ktor/src/main/resources/db/migration/V2__auth_foundation.sql): `'free'`, `'premium_active'`, or `'premium_billing_retry'` (the 7-day Premium billing-retry grace state). The auth plugin SHALL pass through whatever value `users.subscription_status` carries without transformation; tier-mapping logic (e.g., "treat `premium_billing_retry` as Premium for daily-cap purposes") lives in each consumer handler, not in the auth plugin.

Consumers of this field include the rate-limit handlers in `post-likes` (Free 10/day cap), `post-replies` (Free 20/day cap), and `chat-conversations` (Free 50/day chat-send cap). Each consumer treats both `premium_active` and `premium_billing_retry` as Premium (skip the daily limiter entirely) per the canonical [`PREMIUM_STATES = setOf("premium_active", "premium_billing_retry")`](../../../../backend/ktor/src/main/kotlin/id/nearyou/app/engagement/LikeService.kt) pattern.

#### Scenario: `premium_active` subscription reflected on principal

- **GIVEN** caller A has `users.subscription_status = 'premium_active'`
- **WHEN** A presents an otherwise-valid JWT and the auth-jwt validate block runs
- **THEN** `call.principal()` returns a `UserPrincipal` whose `subscriptionStatus = "premium_active"`

#### Scenario: `free` subscription reflected on principal

- **GIVEN** caller A has `users.subscription_status = 'free'`
- **WHEN** A presents an otherwise-valid JWT and the auth-jwt validate block runs
- **THEN** `call.principal()` returns a `UserPrincipal` whose `subscriptionStatus = "free"`

#### Scenario: `premium_billing_retry` subscription reflected on principal

- **GIVEN** caller A has `users.subscription_status = 'premium_billing_retry'` (within the 7-day Premium billing-retry grace window)
- **WHEN** A presents an otherwise-valid JWT and the auth-jwt validate block runs
- **THEN** `call.principal()` returns a `UserPrincipal` whose `subscriptionStatus = "premium_billing_retry"` (the auth plugin passes the value through verbatim; downstream rate-limit handlers SHALL apply their `PREMIUM_STATES` membership check to skip the limiter for this caller — that mapping is a handler concern, not an auth-plugin concern)

### Requirement: `UserPrincipal.isShadowBanned` field

The `UserPrincipal` returned by the auth-jwt plugin's validate block SHALL carry an `isShadowBanned: Boolean` field populated from the authenticated user's `users.is_shadow_banned` column at JWT validation time. `TRUE` indicates the user is shadow-banned per the project's invisible-actor moderation model; `FALSE` indicates a normal user.

The primary consumer of this field is the chat send handler's publish-side skip: per the canonical [`openspec/specs/chat-realtime-broadcast/spec.md`](../../../../openspec/specs/chat-realtime-broadcast/spec.md) § Publish-side shadow-ban skip, the chat send handler SHALL NOT invoke `ChatRealtimeClient.publish(...)` when `viewer.isShadowBanned = TRUE` (the `chat_messages` row still persists, preserving the invisible-actor model on the read path).

#### Scenario: Non-shadow-banned principal populated as FALSE

- **GIVEN** caller A has `users.is_shadow_banned = FALSE`
- **WHEN** A presents an otherwise-valid JWT and the auth-jwt validate block runs
- **THEN** `call.principal()` returns a `UserPrincipal` whose `isShadowBanned = false`

#### Scenario: Shadow-banned principal populated as TRUE

- **GIVEN** caller A has `users.is_shadow_banned = TRUE` (and is otherwise eligible — not banned, not suspended, token version match)
- **WHEN** A presents an otherwise-valid JWT and the auth-jwt validate block runs
- **THEN** `call.principal()` returns a `UserPrincipal` whose `isShadowBanned = true` (auth-jwt does NOT 401/403 a shadow-banned user — shadow ban is invisible-to-the-user; the actor still authenticates, but downstream handlers gate on the principal field per their own capability spec)

### Requirement: Single auth-time `users` row SELECT populates the principal

The auth-jwt validate block SHALL issue exactly ONE `users` row SELECT per authenticated request and populate the entire `UserPrincipal` (`userId`, `tokenVersion`, `subscriptionStatus`, `isShadowBanned`) from that single row. The same SELECT also evaluates the auth-rejection gates (`is_banned`, `suspended_until`); those gate values are NOT carried on the principal but are consumed inline by the validate block to short-circuit with HTTP 403 when applicable. Handlers downstream of the validate block MUST NOT issue a fresh `SELECT subscription_status FROM users` or `SELECT is_shadow_banned FROM users` for principal-driven decisions; the principal-loaded value is authoritative for the duration of the request.

This invariant is load-bearing for two consumer specs:

- `post-likes` § "Read-site constraint" — the rate limiter runs BEFORE any DB read; a fresh tier SELECT would violate the rate-limit-before-body-parse ordering.
- `chat-realtime-broadcast` § Publish-side shadow-ban skip § Scenario "No additional shadow-ban SELECT on publish path" — the chat send handler explicitly verifies that the only user-row read on the request path is the auth-time one already performed by the validate block (verifiable via JDBC statement spy).

Mid-flight admin flips between the auth-time SELECT and the request-end handler step (e.g., a moderator flips `is_shadow_banned = TRUE` AFTER auth completed but BEFORE the handler reaches the publish step) are accepted: the in-flight request continues with the stale value, all subsequent requests pick up the new value at their own auth-time SELECT. This stale-state-acceptable property is documented per `chat-realtime-broadcast` design § D2; defense-in-depth at the data-read layer comes from the [`visible_users` view](../../../../docs/05-Implementation.md) (`docs/05-Implementation.md` § Server-Side Consistency via Database Views), which filters shadow-banned authors from `visible_posts` JOIN paths regardless of any single principal's stale state.

#### Scenario: Single SELECT at auth time

- **GIVEN** caller A is authenticating with a valid JWT
- **WHEN** the auth-jwt validate block runs
- **THEN** exactly ONE `users` row SELECT is issued by the validate block; the resulting `UserPrincipal` carries `userId`, `tokenVersion`, `subscriptionStatus`, and `isShadowBanned` populated from that single row

#### Scenario: Handler does not refresh principal-loaded fields

- **GIVEN** caller A has authenticated and a request is being handled (e.g., `POST /api/v1/posts/{post_id}/like` or `POST /api/v1/chat/{conversation_id}/messages`)
- **WHEN** the handler reads `subscriptionStatus` or `isShadowBanned` to gate behavior
- **THEN** the handler reads from `call.principal<UserPrincipal>()` directly; no additional `SELECT subscription_status` or `SELECT is_shadow_banned` SQL is executed against `users` for this request (verifiable via JDBC statement spy capturing all queries on the request path)

#### Scenario: Stale principal across an admin mid-flight flip

- **GIVEN** caller A's principal has `subscriptionStatus = "free"` and `isShadowBanned = false` at auth time AND a moderator flips `users.is_shadow_banned = TRUE` for A in a separate connection AFTER auth completed but BEFORE the request handler reaches its principal-reading step
- **WHEN** the handler reads `principal.isShadowBanned`
- **THEN** the handler reads `false` (stale, per the auth-time snapshot) AND the in-flight request proceeds with the stale value (e.g., the chat send handler invokes publish; the next request from A sees `isShadowBanned = true` at its own auth time and correctly skips publish)

### Requirement: Guest tokens are confined to the guest realm

The backend SHALL provide a dedicated, separately named guest realm that authenticates the anonymous tokens issued by `guest-global-feed`. It SHALL accept only the `Guest` authorization scheme (`Authorization: Guest <jwt>`), verify the RS256 signature and expiry, and require `scope = "guest"` and a `jti` that parses as a UUID. It SHALL populate a guest principal that holds only the `jti`. It MUST NOT read the database and MUST NOT populate a `UserPrincipal`. A guest token names no user, so § "Token-version revocation check" and § "Single auth-time `users` row SELECT populates the principal" cover the user and appeal realms only.

The guest realm SHALL be mounted on `GET /api/v1/guest/timeline/global` only. Every other authenticated realm SHALL reject a guest token with HTTP 401, whichever authorization scheme carries it, and the guest realm SHALL reject every user or appeal token. A rejected request SHALL get the standard 401 envelope with code `token_revoked`.

#### Scenario: Valid guest token

- **WHEN** a request to a guest-realm route carries `Authorization: Guest <valid guest token>`
- **THEN** authentication succeeds with a guest principal AND no `users` row is read

#### Scenario: Guest token on a signed-in route

- **WHEN** a guest token is sent to a user-realm route or an appeal-realm route, as `Bearer` or as `Guest`
- **THEN** the response is HTTP 401 and no `UserPrincipal` is populated

#### Scenario: Guest token with the wrong scheme

- **WHEN** a valid guest token is sent to a guest-realm route as `Authorization: Bearer`
- **THEN** the response is HTTP 401

#### Scenario: User token on the guest route

- **WHEN** a valid user access token or appeal token is sent to a guest-realm route, as `Guest` or as `Bearer`
- **THEN** the response is HTTP 401

#### Scenario: Expired, forged or malformed guest token

- **WHEN** a guest-realm route receives an expired guest token, one signed with another key, a correctly signed token whose `jti` is missing or not a UUID, or a correctly signed token with a UUID `jti` whose `scope` is missing or not `guest`
- **THEN** the response is HTTP 401

