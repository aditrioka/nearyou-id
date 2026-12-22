## ADDED Requirements

### Requirement: A refused refresh is recognisable as the server's own answer

`POST /api/v1/auth/refresh` SHALL refuse a session only with HTTP 401 or 403 and a JSON body (`Content-Type: application/json`) that carries a non-empty string `error.code`: `401 refresh_token_invalid` (the token is unknown, revoked or expired), `401 token_reuse_detected`, `401 token_revoked` (the owner is deleted or gone) or `403 account_banned`. The mobile app ends the session on a 401 or 403 that carries this body, and keeps it on one that does not, because Cloudflare or Google's front end can send one before the request reaches the server (`mobile-auth-signin`, #677). The route SHALL therefore NOT use 401 or 403 for anything other than a refused session, and SHALL NOT refuse a session with any other status or without that body. A request the server cannot read is not a refusal and gets HTTP 400 `invalid_request`. The route SHALL keep accepting a body that holds only `refresh_token` for as long as installed apps send one, because an app whose request is not accepted keeps a dead session.

The edge in front of the server is bound by the same contract: a Cloudflare rule for the API host SHALL NOT replace the server's 401 and 403 answers, and SHALL NOT answer with a body of this shape.

A new refusal code MAY be added with status 401 or 403 and the same body: installed apps end the session on a code they do not know.

#### Scenario: Every refusal carries the status and the error body
- **WHEN** a refresh is refused because the token is unknown, revoked or expired; because it was replayed outside the overlap; because the owner is soft-deleted or no longer exists; or because the owner is banned
- **THEN** the response is respectively 401 `refresh_token_invalid`, 401 `token_reuse_detected`, 401 `token_revoked`, 403 `account_banned` AND its `Content-Type` is `application/json` AND `error.code` is a JSON string with that code

#### Scenario: An unreadable request is not a refusal
- **WHEN** `POST /api/v1/auth/refresh` receives a body without a readable `refresh_token`
- **THEN** the response is HTTP 400 with code `invalid_request`, not 401 or 403

#### Scenario: A body with only the refresh token is accepted
- **WHEN** `POST /api/v1/auth/refresh` receives exactly `{"refresh_token":"<active token>"}`
- **THEN** the response is HTTP 200 with a new token pair
