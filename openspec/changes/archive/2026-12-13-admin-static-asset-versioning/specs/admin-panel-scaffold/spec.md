## ADDED Requirements

### Requirement: Admin static asset URLs carry a content version

The system SHALL link every vendored asset that an admin template loads (`admin.css`, `htmx.min.js` and `admin.js`) by a URL of the form `/admin/static/<file>?v=<version>`.

`<version>` SHALL be the first 12 lowercase hex digits of the SHA-256 of the asset's bytes, as the static route serves them. It SHALL be computed from the classpath resource when the admin module starts, so equal bytes give an equal version and a change to the bytes changes it. A template asset missing from the classpath SHALL fail startup.

The versioned URLs SHALL reach the templates only through the `adminAssets` Pebble global. No admin template SHALL contain a literal `/admin/static/` URL. Wherever another requirement of this capability or of `admin-login` names an asset `src` or `href` as `/admin/static/<file>`, the rendered attribute carries this `?v=<version>` query on the same path.

The served bytes SHALL NOT change, so the `htmx.min.js.SHA256SUMS` pin of every file in `admin/static/` still holds. The font that `admin.css` loads is not a template asset and stays unversioned.

A request for an asset SHALL be answered with the asset's current bytes whatever its `v` value. A request with the current `v`, or with no `v`, SHALL get no `Cache-Control` header from the app. A request whose `v` differs from the file's current version SHALL carry exactly one `Cache-Control: no-store`; a file without a version (the font) has no current version, so any `v` on it differs. Without that, during a rollout the HTML from a new revision can send its `?v=<new>` request to an old revision, and Cloudflare would keep the old bytes under the new URL. This guard is the one deliberate exception to the session gate being the only `Cache-Control` setter in the admin module.

#### Scenario: Every rendered admin page links its assets by the current versioned URL

- **GIVEN** an authenticated session
- **WHEN** the client requests every GET route inside the `authenticate(ADMIN_AUTH_NAME)` block, as a full page and as an HTMX fragment, and `GET /admin/login` without a session
- **THEN** every `/admin/static/` reference in each response body SHALL be one of `/admin/static/admin.css?v=<v1>`, `/admin/static/htmx.min.js?v=<v2>` or `/admin/static/admin.js?v=<v3>`, where each version is computed from that asset's served bytes
- **AND** the login page SHALL reference all three

#### Scenario: The version follows the asset bytes

- **WHEN** the version of a byte sequence is computed twice, and again after one byte is changed
- **THEN** the first two versions SHALL be equal 12-hex-digit strings
- **AND** the version of the changed bytes SHALL differ

#### Scenario: No template hard-codes a static asset URL

- **WHEN** every template under `templates/admin/` is scanned
- **THEN** none SHALL contain the substring `/admin/static/`
- **AND** the set of asset names the templates look up in `adminAssets` SHALL equal `admin.css`, `htmx.min.js` and `admin.js`

#### Scenario: A missing template asset fails startup

- **WHEN** the versioned URLs are computed against a classpath without the admin assets
- **THEN** the computation SHALL fail, naming the missing file

#### Scenario: A current or absent version stays cacheable; an outdated one is answered no-store

- **WHEN** a client requests each template asset with its current `v`, with an outdated `v`, and with no `v`
- **THEN** each response SHALL be `200` with the same bytes
- **AND** the current-`v` and no-`v` responses SHALL carry no `Cache-Control` header
- **AND** the outdated-`v` response SHALL carry exactly one `Cache-Control` header, with the value `no-store`

#### Scenario: Any version on an unversioned file is answered no-store

- **WHEN** a client requests the font `plus-jakarta-sans-latin.woff2` with a `v` query
- **THEN** the response SHALL carry `Cache-Control: no-store`

## MODIFIED Requirements

### Requirement: Authenticated admin responses are never stored by the browser

The system SHALL send `Cache-Control: no-store` on every response served by a route inside the `authenticate(ADMIN_AUTH_NAME)` block. That includes:
- full pages and HTMX fragments;
- 4xx responses from the CSRF gate, the role gates and input validation;
- the `POST /admin/logout` redirect.

Each such response SHALL carry exactly one `Cache-Control` header, with the value `no-store`. No admin handler SHALL set its own `Cache-Control`. The header is attached on the success path of the `admin-login` session middleware, after the session validates, so it covers exactly the authenticated subtree.

Without it, a browser can restore a previous admin's page from its back/forward or HTTP cache after logout, without asking the server, which bypasses every role gate.

The admin routes mounted outside the session gate SHALL be exactly these four:
- `GET /admin`, the redirect to `/admin/`, which carries no content;
- `GET /admin/login` and `POST /admin/login`, whose form renders no per-admin data;
- `GET /admin/static/{...}`, the public vendored assets.

None of them is required to carry `no-store`. The bare redirect and the static assets SHALL NOT carry it, so the assets stay cacheable. The one exception is a static asset request that names an asset version other than the current one: it is answered `no-store` per "Admin static asset URLs carry a content version". A new admin route outside the gate SHALL be added to this list deliberately. The unauthenticated 302 to `/admin/login` carries no content and is not required to carry the header.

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
- **THEN** the routes outside the `authenticate(ADMIN_AUTH_NAME)` block SHALL be exactly `GET /admin`, `GET /admin/login`, `POST /admin/login` and `GET /admin/static/{...}`

#### Scenario: The bare redirect and the static assets keep their caching

- **WHEN** a client without a session sends `GET /admin` (answered `302` to `/admin/`) and `GET /admin/static/admin.js` (answered `200`)
- **THEN** neither response SHALL carry `Cache-Control: no-store`

#### Scenario: The panel script reloads a page restored from the back/forward cache

- **WHEN** a client fetches `/admin/static/admin.js`
- **THEN** the script SHALL register a `pageshow` listener that reloads the page when the event's `persisted` flag is true

#### Scenario: Only the session gate and the asset-version guard set Cache-Control in the admin module

- **WHEN** the admin module's main sources are scanned, outside comments, for a `Cache-Control` reference (e.g. `HttpHeaders.CacheControl`, a header literal, `cacheControl(...)`, `caching =`, `CachingOptions`, the `CachingHeaders` plugin)
- **THEN** the only matches SHALL be the admin session middleware (`AdminAuthPlugin.kt`) and the static asset version guard (`AdminStaticAssets.kt`)

#### Scenario: The JWKS endpoint is not marked no-store

- **WHEN** a client sends `GET /.well-known/jwks.json`
- **THEN** the response SHALL NOT carry `Cache-Control: no-store` (its cacheable header stays as `auth-jwt` sets it)
