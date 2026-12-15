## ADDED Requirements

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
