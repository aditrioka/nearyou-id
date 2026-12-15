## MODIFIED Requirements

### Requirement: Shared base layout template exists and is extended by admin pages

The system SHALL provide a base layout template under `src/main/resources/templates/admin/` in the Pebble templating engine's format that admin pages extend. The layout SHALL render the app shell per the admin mockup board frame 2 (`dev/mockups/nearyou-admin-mockup.html` `#f02`, per [`docs/11-Engineering-Standards.md`](../../../../../docs/11-Engineering-Standards.md) § 3.6):

- a **grouped sidebar** containing the brand logo and the shipped pages only, each nav item with a leading vendored inline-SVG icon (every icon `<svg>` carries a `data-icon="<name>"` attribute identifying the glyph, so tests can assert icon identity): the sidebar SHALL render the nav items below under six group headings (eighteen for every role, plus the owner-only nineteenth) — group "Moderasi" → Dashboard (`/admin/`, icon `dashboard`), Reports (`/admin/reports`, `flag`), Moderation queue (`/admin/moderation-queue`, `gavel`), Appeals (`/admin/appeals`, `article`), Users (`/admin/users`, `group`); group "Anti-abuse & keamanan" → Rejected identifiers (`/admin/rejected-identifiers`, `block`), Block registry (`/admin/blocks`, `group`), CSAM detection log (`/admin/csam`, `gpp_maybe`); group "Lifecycle" → Privacy flips (`/admin/privacy-flips`, `timer`), Hard delete queue (`/admin/deletion-requests`, `auto_delete`), Data export queue (`/admin/data-exports`, `download`); group "Premium" → Subscription grace (`/admin/subscriptions/grace`, `credit_card`), Referral grants (`/admin/referral-grants`, `redeem`); group "Konfigurasi" → Feature flags (`/admin/feature-flags`, `toggle_on`), Reserved usernames (`/admin/reserved-usernames`, `badge`), Username oversight (`/admin/username-oversight`, `alternate_email`); group "Sistem" → Audit log (`/admin/actions-log`, `receipt_long`), then — rendered ONLY when the session's admin role is `owner` — Admin accounts (`/admin/admin-accounts`, `key`), then Account security (`/admin/security`, `security`), so an owner session renders nineteen nav items and every other role eighteen. A change that ships (or removes) an admin page's nav item SHALL carry a MODIFIED delta of this requirement updating this list. Unshipped ("Usulan") mockup menu items SHALL NOT be rendered (no dead links, no disabled placeholders), and the mockup's per-item status dots SHALL NOT be rendered (they are mockup-board annotations, not product UI). The nav item whose path matches the current page SHALL carry an active-state style.
- a **sidebar footer identity box** on authenticated pages showing the authenticated admin's role as an uppercase role chip, the admin's display name, a session line of the form `Session idle {idle-timeout} · expires {HH:mm} UTC` where the displayed expiry is the sooner of (last-activity + idle-timeout) and the session's absolute expiry, and the Logout control (existing POST + CSRF semantics unchanged).
- a **top bar** showing the current page title and an environment chip with the uppercased deployment environment name (e.g. `STAGING`), sourced from the existing deployment-environment configuration (tests assert the test-config value).

The previous layout's page footer SHALL NOT be rendered — mockup frame 2 has none (deliberate removal, recorded in the proposal).

The `/admin/` index page and the `/admin/login` page SHALL both extend this layout rather than inlining the layout markup.

On every page, the layout SHALL load the vendored panel script `/admin/static/admin.js` (after the vendored HTMX script) and a `<meta name="htmx-config">` tag carrying these settings:
- it turns off htmx's injected indicator `<style>` element (`includeIndicatorStyles: false`);
- it turns off htmx's eval-dependent features (`allowEval: false`);
- it stops htmx re-executing scripts found in swapped content (`allowScriptTags: false`);
- it stops htmx keeping page snapshots in `localStorage`, where admin data would outlive logout (`historyCacheSize: 0`, with `refreshOnHistoryMiss: true`, so back/forward navigation performs a full page load).

The layout SHALL contain no inline `<script>` block, since the panel runs under CSP `script-src 'self'` (see "Every response carries the admin security response headers").

The layout SHALL conditionally render a `<meta name="csrf-token" content="${csrfToken}">` tag in the `<head>`. The `htmx:configRequest` CSRF header injection that reads it lives in `admin.js`, per the `admin-login` capability. This conditional section SHALL render ONLY when the rendering context provides a CSRF token (i.e., authenticated pages); unauthenticated pages (including `/admin/login`) SHALL NOT render it.

Session-derived sections (sidebar nav, identity box) SHALL likewise render only on authenticated pages; the login page renders the shell-less centered layout per mockup frame 1.

#### Scenario: Authenticated page extends the base layout and renders all structural sections

- **GIVEN** an authenticated `moderator` session
- **WHEN** `GET /admin/` is served
- **THEN** the rendered HTML SHALL contain the grouped sidebar with exactly the eighteen shipped nav items under their six group headings (Moderasi, Anti-abuse & keamanan, Lifecycle, Premium, Konfigurasi, Sistem), each with an inline-SVG icon identified by its `data-icon` attribute per the list above
- **AND** the rendered HTML SHALL NOT contain nav items for unshipped pages (e.g. no "Post edit history", "Attestation review") and no board-annotation status dots
- **AND** the rendered HTML SHALL contain the identity box with the admin's role chip, display name, and a `Session idle … · expires … UTC` line
- **AND** the rendered HTML SHALL contain the top bar with the page title and the environment chip
- **AND** the rendered HTML SHALL contain the index-page-specific content block
- **AND** template rendering SHALL complete without throwing a template-engine exception (asserted indirectly by the 200 status on the request)

#### Scenario: Session expiry display shows the absolute cap when it is the sooner bound

- **GIVEN** an authenticated session whose absolute expiry (`expiresAt`) is sooner than (last-activity + idle-timeout) — e.g. a session within 30 minutes of its 8 h cap
- **WHEN** `GET /admin/` is served
- **THEN** the identity box session line SHALL render the expiry as the session's absolute expiry, formatted `HH:mm` UTC
- **AND** for a fresh session (idle deadline sooner than the cap) the same line renders the idle deadline instead

#### Scenario: Active nav item reflects the current page

- **GIVEN** an authenticated session
- **WHEN** `GET /admin/reports` is served
- **THEN** the rendered HTML SHALL mark the Reports nav item with the active-state class
- **AND** the top bar page title SHALL identify the Reports page

#### Scenario: Unauthenticated login page extends the base layout but omits the CSRF block

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the rendered HTML SHALL contain the login-form-specific content block in the centered shell-less layout (no sidebar, no identity box, no top bar environment chip)
- **AND** the rendered HTML SHALL NOT contain the `<meta name="csrf-token" ...>` tag (no session context)
- **AND** the rendered HTML SHALL NOT contain the `htmx:configRequest` JS hook (no session context)

#### Scenario: Every admin page loads the vendored panel script and the htmx CSP config

- **WHEN** `GET /admin/login` (unauthenticated) and `GET /admin/` (authenticated) are served
- **THEN** each rendered page SHALL contain a `<script src="/admin/static/admin.js" ...>` tag after the `/admin/static/htmx.min.js` script tag
- **AND** each SHALL contain `<meta name="htmx-config" ...>` whose JSON content sets `includeIndicatorStyles`, `allowEval` and `allowScriptTags` to `false`, `historyCacheSize` to `0` and `refreshOnHistoryMiss` to `true`
- **AND** neither SHALL contain an inline `<script>` block (a `<script` tag without `src=`)

#### Scenario: Admin accounts nav item renders for owners only

- **GIVEN** an authenticated `owner` session and, separately, an authenticated `admin` session
- **WHEN** each requests `GET /admin/`
- **THEN** the owner's sidebar SHALL contain the Admin accounts item (`/admin/admin-accounts`, icon `key`) under the Sistem group after Audit log
- **AND** the admin's sidebar SHALL NOT contain any link to `/admin/admin-accounts`

#### Scenario: Account security nav item renders for every role

- **GIVEN** authenticated sessions of the roles `owner`, `admin`, `moderator` and `read_only`
- **WHEN** each requests `GET /admin/`
- **THEN** each sidebar SHALL contain the Account security item (`/admin/security`, icon `security`) last in the Sistem group

### Requirement: Authenticated admin responses are never stored by the browser

The system SHALL send `Cache-Control: no-store` on every response served by a route inside an admin `authenticate(…)` block: `ADMIN_AUTH_NAME`, or the second provider that also admits a session still missing its required passkey (`admin-account-security`). Below, "the `authenticate(ADMIN_AUTH_NAME)` block" means both. That includes the 302 to `/admin/security` that a session without its required passkey receives, and:
- full pages and HTMX fragments;
- 4xx responses from the CSRF gate, the role gates and input validation;
- the `POST /admin/logout` redirect.

Each such response SHALL carry exactly one `Cache-Control` header, with the value `no-store`. No admin handler SHALL set its own `Cache-Control`, except the enrollment routes below. The admin IP allowlist guard (`admin-ip-allowlist`) also sets `no-store`, on its own `403` only; it answers before the session gate and before any handler, so a refused request still carries exactly one `Cache-Control` header. The header is attached by the `admin-login` session middleware once the session validates, before it decides whether to admit it, so it covers exactly the authenticated subtree and the 302 to `/admin/security`.

Without it, a browser can restore a previous admin's page from its back/forward or HTTP cache after logout, without asking the server, which bypasses every role gate.

The admin routes mounted outside the session gate SHALL be exactly these seven:
- `GET /admin`, the redirect to `/admin/`, which carries no content;
- `GET /admin/login` and `POST /admin/login`, whose form renders no per-admin data;
- `POST /admin/login/passkey`, the second step of a passkey sign-in (`admin-login`). The passkey page it follows carries a single-use 5-minute challenge and public credential ids, nothing secret, and browsers do not store a POST response without explicit freshness;
- `GET /admin/static/{...}`, the public vendored assets;
- `GET /admin/enroll/{token}` and `POST /admin/enroll/{token}`, the single-use enrollment link (`admin-account-management`). Its page shows a TOTP secret, so these two handlers SHALL set their own `Cache-Control: no-store` on every response, the invalid-link 404 included.

None of the first five is required to carry `no-store`. The bare redirect and the static assets SHALL NOT carry it, so the assets stay cacheable. (A refusal by the IP allowlist guard is not a response of those routes.) The one exception is a static asset request that names an asset version other than the current one: it is answered `no-store` per "Admin static asset URLs carry a content version". A new admin route outside the gate SHALL be added to this list deliberately. The unauthenticated 302 to `/admin/login` carries no content and is not required to carry the header.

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
- **THEN** the routes outside the `authenticate(ADMIN_AUTH_NAME)` block SHALL be exactly `GET /admin`, `GET /admin/login`, `POST /admin/login`, `POST /admin/login/passkey`, `GET /admin/static/{...}`, `GET /admin/enroll/{token}` and `POST /admin/enroll/{token}`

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

#### Scenario: The redirect to Account security carries no-store

- **GIVEN** a session without the passkey its environment requires
- **WHEN** it requests `GET /admin/`
- **THEN** the response SHALL be `302` with `Location: /admin/security` and exactly one `Cache-Control` header, with the value `no-store`

### Requirement: Admin static asset URLs carry a content version

The system SHALL link every vendored asset that an admin template loads (`admin.css`, `htmx.min.js` and `admin.js`) by a URL of the form `/admin/static/<file>?v=<version>`.

`<version>` SHALL be the first 12 lowercase hex digits of the SHA-256 of the asset's bytes, as the static route serves them. It SHALL be computed from the classpath resource when the admin module starts, so equal bytes give an equal version and a change to the bytes changes it. A template asset missing from the classpath SHALL fail startup.

The versioned URLs SHALL reach the templates only through the `adminAssets` Pebble global. No admin template SHALL contain a literal `/admin/static/` URL. Wherever another requirement of this capability or of `admin-login` names an asset `src` or `href` as `/admin/static/<file>`, the rendered attribute carries this `?v=<version>` query on the same path.

The served bytes SHALL NOT change, so the `htmx.min.js.SHA256SUMS` pin of every file in `admin/static/` still holds. The font that `admin.css` loads is not a template asset and stays unversioned.

A request for an asset SHALL be answered with the asset's current bytes whatever its `v` value. A request with the current `v`, or with no `v`, SHALL get no `Cache-Control` header from the app. A request whose `v` differs from the file's current version SHALL carry exactly one `Cache-Control: no-store`; a file without a version (the font) has no current version, so any `v` on it differs. Without that, during a rollout the HTML from a new revision can send its `?v=<new>` request to an old revision, and Cloudflare would keep the old bytes under the new URL. This guard and the enrollment routes' own `no-store` ("Authenticated admin responses are never stored by the browser") are the only exceptions to the session gate being the only `Cache-Control` setter in the admin module.

#### Scenario: Every rendered admin page links its assets by the current versioned URL

- **GIVEN** an authenticated session
- **WHEN** the client requests every GET route inside both admin `authenticate(…)` blocks, as a full page and as an HTMX fragment, and `GET /admin/login` and the passkey page of `POST /admin/login` without a session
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
