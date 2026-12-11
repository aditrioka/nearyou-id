## ADDED Requirements

### Requirement: Soft-deleted account is treated as no account at sign-in

When the provider-subject lookup matches a `users` row whose `deleted_at IS NOT NULL`, `POST /api/v1/auth/signin` SHALL respond exactly as if no row matched: HTTP 404 with code `user_not_found`. The check SHALL run immediately after the lookup and BEFORE the ban check, so a soft-deleted account:
- receives no `appeal_token`, whether or not it is `is_banned` (the ban-exempt appeal realm refuses a soft-deleted principal, so such a token could never be used);
- receives no access/refresh token pair, and no `refresh_tokens` row is inserted;
- records no `login_events` row.

This matches what a tombstoned account already gets, because the account-deletion tombstone nulls the provider hashes.

#### Scenario: A soft-deleted banned account gets no appeal token
- **GIVEN** a `users` row matching the hashed provider id with `deleted_at IS NOT NULL` and `is_banned = TRUE`
- **WHEN** the client signs in with that identity
- **THEN** the response is HTTP 404 with code `user_not_found` and the body carries no `appeal_token`
- **AND** no row is inserted into `refresh_tokens`

#### Scenario: A soft-deleted non-banned account gets no token pair
- **GIVEN** a `users` row matching the hashed provider id with `deleted_at IS NOT NULL` and `is_banned = FALSE`
- **WHEN** the client signs in with that identity
- **THEN** the response is HTTP 404 with code `user_not_found`, no access or refresh token is issued, and no `refresh_tokens` or `login_events` row is inserted

## MODIFIED Requirements

### Requirement: Banned user blocked at sign-in

If the matched user is not soft-deleted (`deleted_at IS NULL`; a soft-deleted account is answered by "Soft-deleted account is treated as no account at sign-in" before this check) and has `is_banned = TRUE`, the response SHALL be HTTP 403 with code `account_banned`, and no normal access token or refresh token MUST be issued (no row is inserted into `refresh_tokens`). To preserve the user's right to contest the action (the `content-moderation-appeal` capability), the 403 response body SHALL additionally carry a short-lived **limited-scope appeal token**: an RS256 JWT bearing the user's `sub`, a `token_version` equal to the user's current `users.token_version`, a `scope` claim of `"appeal"`, and a TTL of at most 1 hour. This appeal token grants access ONLY to the ban-exempt appeal realm (per `auth-jwt`) — it is NOT a normal access token and confers no other authenticated access.

This requirement applies equally to a 7-day-suspended user (`is_banned = TRUE`, `suspended_until > NOW()`) and a permanently-banned user (`suspended_until IS NULL`); both receive the appeal token. To let the client route the two states differently (the suspension copy vs the permanent-ban copy, both paired with the in-app appeal form, per `mobile-appeal`), the 403 response body SHALL additionally carry a `suspended_until` field echoing the matched user's `users.suspended_until` column: the **ISO-8601 timestamp** of the suspension expiry for a suspended user, and **no value** for a permanently-banned user. Because the shared server JSON serializer omits null-valued fields (`explicitNulls = false`), a permanent ban's body has **no `suspended_until` key at all**; the field's **presence-with-a-value signals a suspension and its absence signals a permanent ban** (an explicit `null` is treated identically to absence). The response code stays `account_banned` for both states (the distinction is carried by `suspended_until`'s presence, not a separate code), preserving the appeal-token contract above. The `suspended_until` value is a moderation-action expiry already exposed to the actioned user via the appeal flow; it carries no other user's data and no spatial/PII payload.

#### Scenario: Banned user receives an appeal token, not normal tokens
- **WHEN** the matched user has `is_banned = TRUE`
- **THEN** the response is HTTP 403 code `account_banned`, no row is inserted into `refresh_tokens`, and the body carries an `appeal_token`

#### Scenario: Appeal token is limited-scope and current-version
- **WHEN** an `appeal_token` is issued to a banned or suspended user
- **THEN** it is an RS256 JWT carrying `scope = "appeal"`, a `token_version` equal to the user's current `users.token_version`, and a TTL of at most 1 hour

#### Scenario: Appeal token does not grant normal access
- **WHEN** an `appeal_token` is presented to any standard (non-appeal) authenticated route
- **THEN** the request is rejected with HTTP 401 (the standard realm refuses `scope = "appeal"` tokens — see `auth-jwt`), so the limited token confers no normal access

#### Scenario: Suspended user's 403 carries the suspension expiry
- **WHEN** the matched user has `is_banned = TRUE` AND `suspended_until > NOW()`
- **THEN** the 403 `account_banned` body's `suspended_until` field is the ISO-8601 timestamp of the user's `suspended_until`, and an `appeal_token` is present

#### Scenario: Permanently-banned user's 403 carries no suspension expiry
- **WHEN** the matched user has `is_banned = TRUE` AND `suspended_until IS NULL`
- **THEN** the 403 `account_banned` body has no `suspended_until` value (the field is absent — omitted by `explicitNulls = false` — or `null`), and an `appeal_token` is present
