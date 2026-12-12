## MODIFIED Requirements

### Requirement: The capability adds only read routes; mutation methods are unmapped

The system SHALL expose only `GET` under the `/admin/actions-log` path. It SHALL NOT wire any `POST`, `PUT`, `PATCH`, or `DELETE` handler on that path. DB-level immutability of `admin_actions_log` (the V43 triggers that reject UPDATE, DELETE and TRUNCATE for every role, plus the `REVOKE UPDATE, DELETE, TRUNCATE … FROM admin_app` grants layer per `docs/07-Operations.md` § Data Access Pattern) is owned by the `admin-schema` capability and is OUT OF SCOPE for this capability — this requirement asserts only that the viewer introduces no mutation surface.

#### Scenario: POST on the actions-log path is not wired

- **GIVEN** an authenticated session (so the request passes the auth gate)
- **WHEN** the client sends `POST /admin/actions-log`
- **THEN** the response status SHALL be 405 Method Not Allowed (the route exists but only `GET` is wired; consistent with `admin-panel-scaffold`'s non-GET posture)

#### Scenario: Serving the viewer writes no audit row

- **GIVEN** an authenticated session AND a known count N of rows in `admin_actions_log`
- **WHEN** the client sends `GET /admin/actions-log` (one or more times)
- **THEN** the count of rows in `admin_actions_log` SHALL remain N (viewing the log is not itself an auditable action — no `admin_actions_log` insert occurs)
