## ADDED Requirements

### Requirement: Authenticated admin responses are never stored by the browser

The system SHALL send `Cache-Control: no-store` on every response served by a route inside the `authenticate(ADMIN_AUTH_NAME)` block. That includes:
- full pages and HTMX fragments;
- 4xx responses from the CSRF gate, the role gates and input validation;
- the `POST /admin/logout` redirect.

Each such response SHALL carry exactly one `Cache-Control` header, with the value `no-store`. No admin handler SHALL set its own `Cache-Control`. The header SHALL be attached on the admin session middleware's success path, after the session validates, so it covers exactly the authenticated subtree.

Without it, a browser can restore a previous admin's page from its back/forward or HTTP cache after logout, without asking the server, which bypasses every role gate.

The admin routes mounted outside the session gate SHALL be exactly these four:
- `GET /admin`, the redirect to `/admin/`, which carries no content;
- `GET /admin/login` and `POST /admin/login`, whose form renders no per-admin data;
- `GET /admin/static/{...}`, the public vendored assets.

They keep their current caching: none of them carries `no-store`. A new admin route outside the gate SHALL be added to this list deliberately. The unauthenticated 302 to `/admin/login` carries no content and is not required to carry the header.

`Cache-Control` is not part of the host-wide security header set. The JWKS endpoint keeps `Cache-Control: public, max-age=3600` (`auth-jwt`), and the JSON API is unaffected.

#### Scenario: Every authenticated admin route answers no-store

- **GIVEN** an authenticated session
- **WHEN** the client requests every route registered inside the `authenticate(ADMIN_AUTH_NAME)` block: each GET as a full page and as an HTMX fragment (`HX-Request: true`), and each state-changing route without a CSRF token (answered `403` by the CSRF gate)
- **THEN** each response SHALL carry exactly one `Cache-Control` header, with the value `no-store`, whatever its status

#### Scenario: The logout redirect carries no-store

- **GIVEN** an authenticated session
- **WHEN** the client sends `POST /admin/logout` with a valid CSRF token
- **THEN** the response SHALL be `302` with `Location: /admin/login`
- **AND** it SHALL carry `Cache-Control: no-store`

#### Scenario: Only the reviewed admin routes sit outside the session gate

- **WHEN** the registered `/admin` routes are enumerated
- **THEN** the routes outside the `authenticate(ADMIN_AUTH_NAME)` block SHALL be exactly `GET /admin`, `GET /admin/login`, `POST /admin/login` and `GET /admin/static/{...}`

#### Scenario: Unauthenticated admin surfaces keep their caching

- **WHEN** a client without a session sends `GET /admin/login` (answered `200`), `GET /admin` (answered `302` to `/admin/`) and `GET /admin/static/admin.js` (answered `200`)
- **THEN** none of the responses SHALL carry `Cache-Control: no-store`

#### Scenario: The JWKS endpoint keeps its public cache header

- **WHEN** a client sends `GET /.well-known/jwks.json`
- **THEN** the response SHALL carry `Cache-Control: public, max-age=3600`
