## MODIFIED Requirements

### Requirement: Authenticated admin responses are never stored by the browser

The system SHALL send `Cache-Control: no-store` on every response served by a route inside the `authenticate(ADMIN_AUTH_NAME)` block. That includes:
- full pages and HTMX fragments;
- 4xx responses from the CSRF gate, the role gates and input validation;
- the `POST /admin/logout` redirect.

Each such response SHALL carry exactly one `Cache-Control` header, with the value `no-store`. No admin handler SHALL set its own `Cache-Control`, except the enrollment routes below. The admin IP allowlist guard (`admin-ip-allowlist`) also sets `no-store`, on its own `403` only; it answers before the session gate and before any handler, so a refused request still carries exactly one `Cache-Control` header. The header is attached on the success path of the `admin-login` session middleware, after the session validates, so it covers exactly the authenticated subtree.

Without it, a browser can restore a previous admin's page from its back/forward or HTTP cache after logout, without asking the server, which bypasses every role gate.

The admin routes mounted outside the session gate SHALL be exactly these six:
- `GET /admin`, the redirect to `/admin/`, which carries no content;
- `GET /admin/login` and `POST /admin/login`, whose form renders no per-admin data;
- `GET /admin/static/{...}`, the public vendored assets;
- `GET /admin/enroll/{token}` and `POST /admin/enroll/{token}`, the single-use enrollment link (`admin-account-management`). Its page shows a TOTP secret, so these two handlers SHALL set their own `Cache-Control: no-store` on every response, the invalid-link 404 included.

None of the first four is required to carry `no-store`. The bare redirect and the static assets SHALL NOT carry it, so the assets stay cacheable. (A refusal by the IP allowlist guard is not a response of those routes.) The one exception is a static asset request that names an asset version other than the current one: it is answered `no-store` per "Admin static asset URLs carry a content version". A new admin route outside the gate SHALL be added to this list deliberately. The unauthenticated 302 to `/admin/login` carries no content and is not required to carry the header.

Some browsers can still restore a page from the back/forward cache despite `no-store`, and a session revoked on the server leaves the cookie in place. As a backstop, the vendored panel script SHALL reload any admin page the browser restores from its back/forward cache, so the session gate answers the page again.

`Cache-Control` is not part of the host-wide security header set. The JWKS endpoint's cache header, owned by `auth-jwt`, and the JSON API are unaffected.

#### Scenario: Every authenticated admin route answers no-store

- **GIVEN** an authenticated session
- **WHEN** the client requests every route registered inside the `authenticate(ADMIN_AUTH_NAME)` block: each GET as a full page and as an HTMX fragment (`HX-Request: true`), and each state-changing route without a CSRF token (answered `403` by the CSRF gate, or `404` where the handler rejects the placeholder path id first)
- **THEN** each response SHALL carry exactly one `Cache-Control` header, with the value `no-store`, whatever its status

#### Scenario: A role-gate rejection carries no-store

- **GIVEN** an authenticated `read_only` session
- **WHEN** the client sends `GET /admin/appeals` (an owner/admin-only page)
- **THEN** the response SHALL be `403`
- **AND** it SHALL carry `Cache-Control: no-store`

#### Scenario: The logout redirect carries no-store

- **GIVEN** an authenticated session
- **WHEN** the client sends `POST /admin/logout` with a valid CSRF token
- **THEN** the response SHALL be `302` with `Location: /admin/login`
- **AND** it SHALL carry `Cache-Control: no-store`

#### Scenario: Only the reviewed admin routes sit outside the session gate

- **WHEN** the registered `/admin` routes are enumerated
- **THEN** the routes outside the `authenticate(ADMIN_AUTH_NAME)` block SHALL be exactly `GET /admin`, `GET /admin/login`, `POST /admin/login`, `GET /admin/static/{...}`, `GET /admin/enroll/{token}` and `POST /admin/enroll/{token}`

#### Scenario: The enrollment routes answer no-store, including the invalid-link 404

- **WHEN** a client without a session sends `GET` and `POST /admin/enroll/<token>` for an unknown token, and `GET /admin/enroll/not-a-token`
- **THEN** each response SHALL be `404` and carry exactly one `Cache-Control` header, with the value `no-store`

#### Scenario: The bare redirect and the static assets keep their caching

- **WHEN** a client without a session sends `GET /admin` (answered `302` to `/admin/`) and `GET /admin/static/admin.js` (answered `200`)
- **THEN** neither response SHALL carry `Cache-Control: no-store`

#### Scenario: The panel script reloads a page restored from the back/forward cache

- **WHEN** a client fetches `/admin/static/admin.js`
- **THEN** the script SHALL register a `pageshow` listener that reloads the page when the event's `persisted` flag is true

#### Scenario: Only the reviewed files set Cache-Control in the admin module

- **WHEN** the admin module's main sources are scanned, outside comments, for a `Cache-Control` reference (e.g. `HttpHeaders.CacheControl`, a header literal, `cacheControl(...)`, `caching =`, `CachingOptions`, the `CachingHeaders` plugin)
- **THEN** the only matches SHALL be the admin session middleware (`AdminAuthPlugin.kt`), the static asset version guard (`AdminStaticAssets.kt`), the enrollment routes (`AdminEnrollmentRoutes.kt`) and the IP allowlist guard (`AdminIpAllowlist.kt`)

#### Scenario: The JWKS endpoint is not marked no-store

- **WHEN** a client sends `GET /.well-known/jwks.json`
- **THEN** the response SHALL NOT carry `Cache-Control: no-store` (its cacheable header stays as `auth-jwt` sets it)
