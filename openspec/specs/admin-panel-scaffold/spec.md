# admin-panel-scaffold Specification

## Purpose

The `admin-panel-scaffold` capability owns the in-process Ktor route subtree (`/admin/*`) that every admin-panel feature builds on. It wires the server-side templating engine (Pebble), HTMX as the client interaction layer (vendored under `/admin/static/`), the shared base layout (the mockup frame-2 app shell: a grouped sidebar of the shipped pages, a top bar with the environment chip, and the sidebar identity box), the `/admin/` landing page, classpath-served static assets (incl. the one vendored panel script `admin.js`), and the security response headers that let the panel run under a strict `'self'` CSP (no inline script/style, no eval) — all encapsulated behind an `Application.admin()` extension function so the eventual extraction to a separate Cloud Run service for `admin.nearyou.id` (per [`docs/07-Operations.md`](../../../docs/07-Operations.md) § Stack) is mechanical.

Authentication, sessions, and CSRF are owned by `admin-login`. Its `admin-login-argon2-totp` change replaced the original scaffold's `KTOR_ENV != "production"` mount guard and per-request WARN log with the session + CSRF gate. Each admin feature (report queue, user management, audit log, feature flags, …) extends this subtree as its own capability, rather than introducing a parallel route tree, and adds its nav item to the base layout's sidebar.

See [`docs/07-Operations.md` § Admin Panel § Stack](../../../docs/07-Operations.md) for the canonical admin-panel architecture; [`docs/08-Roadmap-Risk.md` § Phase 3.5](../../../docs/08-Roadmap-Risk.md) item 1 ("Ktor + HTMX admin panel") for the build-phase context.
## Requirements
### Requirement: Admin routes mount under `/admin/*` namespace

The system SHALL expose an admin-panel route subtree under the `/admin/*` URL namespace on the `:backend:ktor` deployable. The subtree SHALL be wired via an `Application.admin()` Kotlin extension function called from `Application.module()`, mirroring the shape of `Application.module()` so future extraction into a separate Cloud Run service for `admin.nearyou.id` (per [`docs/07-Operations.md`](../../../../../docs/07-Operations.md) § Stack) is mechanical. The subtree SHALL serve a `/admin/` index route (authenticated — see the `admin-login` capability) and the `/admin/login` + `/admin/logout` routes wired by the `admin-login` capability; additional admin routes land in subsequent admin changes. The bare path `/admin` (no trailing slash) SHALL redirect to `/admin/` so the panel is reachable without the operator remembering the trailing slash; the redirect handler itself is unauthenticated — the session gate is applied by the `/admin/` index route it redirects to. The mount runs in every environment including production — the production-safety posture is now provided by the auth gate from `admin-login` (Argon2id + TOTP + opaque-token session + CSRF), not by the structural mount guard that was REMOVED in the `admin-login` change.

#### Scenario: Index route returns 200 with rendered template content (authenticated)

- **GIVEN** an authenticated admin session (per the `admin-login` capability)
- **WHEN** the client sends `GET /admin/` to the `:backend:ktor` deployable carrying the valid `__Host-admin_session` cookie
- **THEN** the response status SHALL be 200
- **AND** the response body SHALL contain text identifying the page as the admin index (e.g., a "Admin Panel" heading or equivalent identifier — exact content authored at implementation time)
- **AND** the response body SHALL be rendered HTML produced by the templating engine chosen in `admin-panel-ktor-htmx-bootstrap` `design.md` Decision 1 (Pebble — not a raw string written via `respondText`)

#### Scenario: Bare /admin path redirects to /admin/

- **WHEN** a client sends `GET /admin` (no trailing slash) to the `:backend:ktor` deployable, with or without a valid session
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/`
- **AND** no index-page content SHALL be served on this response (the session gate runs on the redirect target: an unauthenticated client then receives the existing `/admin/` → `/admin/login` redirect; an authenticated client receives the index)

#### Scenario: Index route without authenticated session redirects to /admin/login

- **WHEN** a client sends `GET /admin/` with no `__Host-admin_session` cookie (or with an invalid / expired / revoked / idle session)
- **THEN** the response status SHALL be 302
- **AND** the `Location` header SHALL be `/admin/login`
- **AND** no response body content for the admin index page SHALL be served

#### Scenario: Unmapped admin routes return 404 regardless of auth state

- **WHEN** a client sends `GET /admin/nonexistent-page` to the `:backend:ktor` deployable (with or without a valid session)
- **THEN** the response status SHALL be 404
- **AND** the route subtree SHALL be present (this 404 is a path-not-found result, not a "namespace doesn't exist" result that would surface as the API's 404 handler). The 404 is returned at the routing layer regardless of authentication state; the auth middleware does not gate path-not-found results. The bare `/admin` path is NOT an unmapped route — it is the explicit redirect wired by this requirement's "Bare /admin path redirects to /admin/" scenario.

#### Scenario: Non-GET methods on the admin index return 405

- **WHEN** a client sends `POST /admin/` (or any non-GET method on the bare index path) to the `:backend:ktor` deployable
- **THEN** the response status SHALL be 405 Method Not Allowed
- **AND** `POST /admin` (the bare path, no trailing slash) SHALL return 404 — the redirect is registered for GET only, and Ktor resolves a non-GET on that bare node as path-not-found (verified at implementation time), preserving the unmapped-route contract for every non-GET method on the bare path
- **AND** the route exists but only GET is wired on `/admin/` itself (the `/admin/login` + `/admin/logout` paths handle POST; subsequent admin changes will wire POST/PUT/DELETE handlers on their own paths as auth-gated business actions land)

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

### Requirement: HTMX is available as the client interaction layer

The system SHALL load the HTMX JavaScript library on every admin page. The delivery mechanism SHALL be the one chosen in `design.md` Decision 2 (vendored static asset OR CDN reference); the chosen mechanism SHALL be consistent across all admin pages.

#### Scenario: HTMX is loaded on the admin index page

- **WHEN** `GET /admin/` is served
- **THEN** the rendered HTML SHALL include a `<script>` tag whose `src` attribute references the HTMX library at the path chosen in `design.md` Decision 2 (either `/admin/static/htmx.min.js` for the vendored option or the official `htmx.org` CDN URL for the CDN option)

#### Scenario: Vendored HTMX asset is served via the static-resource handler

- **WHEN** a client sends `GET /admin/static/htmx.min.js` to the `:backend:ktor` deployable
- **THEN** the response status SHALL be 200
- **AND** the response `Content-Type` SHALL be either `application/javascript` OR `text/javascript` (per Ktor's `staticResources` default for `.js` extensions — the test SHALL accept either value as success)
- **AND** the response body SHALL be the vendored HTMX library contents

#### Scenario: Path-traversal attempts under the static prefix do not serve out-of-prefix resources

- **WHEN** a client sends a request whose path includes `..` segments that would escape the configured `admin/static` classpath prefix (e.g., `GET /admin/static/../../some-other-resource` raw OR `GET /admin/static/%2E%2E/config` URL-encoded)
- **THEN** the response status SHALL NOT be 2xx (i.e., a successful resource MUST NOT be served). The exact status depends on which layer rejects the request:
  - **Ktor `testApplication` in-process** (local test harness): 400 Bad Request for the encoded form (Ktor's URL parser rejects `%2E%2E` as malformed), 404 Not Found for the raw form (HTTP client normalizes `..` segments before sending).
  - **Production stack** (Cloudflare → Google Frontend → Cloud Run → Ktor): 302 redirect for the encoded form (Google Frontend normalizes `%2E%2E` upstream of Ktor, issues a 301/302 to the normalized URL, which then 404s at the destination), 404 for the raw form. Spec amended during pre-archive staging smoke verification when the encoded request returned 302+404 on staging while the local test returned 400. Both outcomes satisfy the security property: the redirect target `/admin/config` itself returns 404 (no resource served outside the prefix), and the test SHALL assert `status.value !in 200..299` to accept any non-success outcome consistently across both environments.
- **AND** no classpath resource outside the `admin/static` prefix SHALL be served (Ktor's `staticResources` handler uses classpath `getResource` lookups that do not resolve relative path segments, AND Ktor's URL parser rejects encoded-traversal attempts upstream of the static handler when the request reaches Ktor in-process)

### Requirement: Scaffold landing renders greeting and live stat cards

The `/admin/` index page SHALL render the Operational Dashboard (admin mockup board frame 3; the full operational-widget behavior is owned by the `admin-operational-dashboard` capability), whose first row retains, per frame 2: a greeting heading `Welcome back, {display name}` using the authenticated admin's display name; three quick-link stat cards populated with live values queried at request time — **Report queue** (count of pending reports + relative age of the oldest pending report, linking to `/admin/reports`), **Rejected identifiers** (count of rows created in the last 24 hours + the most frequent rejection reason over that window, ties broken deterministically, linking to `/admin/rejected-identifiers`), **Audit log** (count of `admin_actions_log` rows for the current UTC day + the `action_type` of the newest row, linking to `/admin/actions-log`); and an informational banner describing the shell's CSRF posture. Beyond these three quick-link cards the index page SHALL additionally render the widgets defined by the `admin-operational-dashboard` capability: the Moderation queue quick-link card in the same first row, next to Report queue, and the operational widgets (posts/signups/reports volume, top active cities, database size). The previous static description cards — including the "User moderation" card, which frame 2 drops from the landing — SHALL NOT be rendered. All time arithmetic SHALL use UTC. The last-action slot shows the newest row **all-time** (the operator wants to know the last thing that happened, even if it was yesterday); its placeholder renders only when the log is empty. Empty-state values (no pending reports, no rejections in 24 h, empty audit log) SHALL render as zero counts with a placeholder (e.g. `—`) for the age/reason/last-action slot, not error or omit the card.

#### Scenario: Stat cards show live values

- **GIVEN** an authenticated session
- **AND** the database contains 4 pending reports (oldest created 2 hours ago), 12 `rejected_identifiers` rows in the last 24 hours of which `age_under_18` is the most frequent reason, and 9 `admin_actions_log` rows today (UTC) with the newest having `action_type = 'user_suspended'`
- **WHEN** `GET /admin/` is served
- **THEN** the Report queue card SHALL show a pending count of 4 and an oldest-pending age derived from the 2-hour-old row
- **AND** the Rejected identifiers card SHALL show 12 and `age_under_18`
- **AND** the Audit log card SHALL show 9 and `user_suspended`

#### Scenario: Top-reason tie breaks deterministically

- **GIVEN** an authenticated session
- **AND** the last 24 hours contain an equal count of `rejected_identifiers` rows for two reasons (e.g. `age_under_18` and `duplicate_identifier`)
- **WHEN** `GET /admin/` is served
- **THEN** the Rejected identifiers card SHALL show the alphabetically-first of the tied reasons (per the deterministic `ORDER BY count DESC, reason ASC` tie-break)

#### Scenario: Empty database renders zero-state cards

- **GIVEN** an authenticated session against a database with no pending reports, no `rejected_identifiers` rows in the last 24 hours, and no `admin_actions_log` rows today
- **WHEN** `GET /admin/` is served
- **THEN** the response status SHALL be 200
- **AND** each of the three stat cards SHALL render with a zero count and a placeholder value in its secondary slot

#### Scenario: Audit card with only-yesterday rows shows zero count but the real last action

- **GIVEN** an authenticated session against a database whose `admin_actions_log` rows are all older than the current UTC day
- **WHEN** `GET /admin/` is served
- **THEN** the Audit log card SHALL show an actions-today count of 0
- **AND** the last-action slot SHALL show the newest row's `action_type` (not the placeholder)

#### Scenario: Landing drops the static User moderation card

- **GIVEN** an authenticated session
- **WHEN** `GET /admin/` is served
- **THEN** the rendered HTML SHALL NOT contain a "User moderation" quick-link card (the Users page remains reachable from the sidebar)

### Requirement: Every response carries the admin security response headers

The system SHALL add the following headers to every HTTP response the `:backend:ktor` deployable serves:

- `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'`
- `X-Frame-Options: DENY`
- `X-Content-Type-Options: nosniff`
- `Referrer-Policy: same-origin`
- `Strict-Transport-Security: max-age=31536000`

The set exists for the admin panel. It is applied host-wide rather than keyed on an `/admin` path prefix, because the router decodes and collapses path segments: `//admin/users` and `/%61dmin/login` reach the admin handlers while a raw-path prefix check would miss them. The headers are inert on the JSON API, which the backend serves without any other HTML surface, and `nosniff` + HSTS also benefit it.

The headers SHALL be attached before any other plugin can reject the call, so every response carries them. That includes:
- full pages, HTMX fragments and the vendored static assets under `/admin/static/`;
- redirects, including the unauthenticated 302 to `/admin/login`;
- error, throttle and routing-layer 404/405 responses;
- early transport rejections such as the request-body-limit 413.

The panel SHALL work under this policy with no `'unsafe-inline'`, nonce, hash or `'unsafe-eval'` source:
- no admin template contains an inline `<script>` block (a `<script>` without a `src` attribute) or an inline style attribute (the existing #525/#585 guard);
- no admin template contains an inline event-handler attribute (`on<event>=`) or an eval-dependent htmx feature: `hx-on`, `hx-vars`, a `js:` / `javascript:` value, or an `hx-trigger` event filter (`[...]`);
- all panel behaviour lives in the vendored same-origin static files;
- `admin.js` is pinned in `admin/static/htmx.min.js.SHA256SUMS` beside the other vendored assets.

#### Scenario: Login page carries the security header set

- **WHEN** an unauthenticated client sends `GET /admin/login`
- **THEN** the response SHALL carry each of the five headers with exactly the values listed above

#### Scenario: Authenticated page and HTMX fragment carry the header set

- **GIVEN** an authenticated session
- **WHEN** the client sends `GET /admin/` and an HTMX fragment request (`HX-Request: true`) to an admin list route
- **THEN** both responses SHALL carry the five headers with the values listed above

#### Scenario: Redirects, static assets and unmapped admin paths carry the header set

- **WHEN** a client without a session sends `GET /admin/users` (answered `302` to `/admin/login`), `GET /admin` (answered `302` to `/admin/`), `GET /admin/static/admin.js` (answered `200`) and `GET /admin/nonexistent-page` (answered `404`)
- **THEN** each response SHALL carry the five headers with the values listed above

#### Scenario: Router-normalised admin paths carry the header set

- **WHEN** a client sends `GET //admin/users` (answered `302` to `/admin/login`) and `GET /%61dmin/login` (answered `200` with the login form)
- **THEN** both responses SHALL carry the five headers with the values listed above

#### Scenario: An early transport rejection carries the header set

- **WHEN** a client POSTs a body over the request-body limit to an admin path (answered `413` by the request-body limit before routing)
- **THEN** the `413` response SHALL carry the five headers with the values listed above

#### Scenario: Non-admin paths carry the same header set

- **WHEN** a client sends a request outside the `/admin` prefix (e.g. `GET /administrator` or an `/api/v1/*` path)
- **THEN** the response SHALL carry the same five headers (the set is host-wide)

#### Scenario: No admin template carries an inline script, inline handler or eval-dependent htmx feature

- **WHEN** the test suite scans every `templates/admin/*.peb` source file
- **THEN** no file SHALL contain a `<script` tag without a `src=` attribute
- **AND** no file SHALL contain an inline event-handler attribute (whitespace followed by `on<letters>=`), `hx-on`, `hx-vars`, a `js:` or `javascript:` value, or an `hx-trigger` value containing `[`

#### Scenario: The vendored panel script is served and pinned

- **WHEN** a client sends `GET /admin/static/admin.js`
- **THEN** the response status SHALL be 200 with `Content-Type` `application/javascript` or `text/javascript`
- **AND** `admin/static/htmx.min.js.SHA256SUMS` SHALL list `admin.js`, with the SHA-256 of the served bytes

### Requirement: The admin module connects as the scoped `admin_app` role on its own pool

`Application.module()` SHALL mount `admin(...)` on a dedicated connection pool that connects as the scoped `admin_app` Postgres role, separate from the main API pool. The pool SHALL be built from the secret resolved via `SecretResolver.resolve("admin-app-db-connection-string")` (env `ADMIN_APP_DB_CONNECTION_STRING`; the deploy binds it from `staging-admin-app-db-connection-string` in staging and `admin-app-db-connection-string` in production). The secret holds a libpq URI (`postgresql://user:password@host:port/db?params`). It SHALL be parsed into a JDBC URL plus a separate user and password, and parse errors SHALL NOT echo the value. The pool SHALL hold at most 3 connections.

When the secret is unresolved:

- in the local environments (`test`, `dev`, `development`), `admin(...)` SHALL fall back to the main pool and log `event=admin_pool_fallback` at WARN;
- in every other environment (`staging`, `production`, an unset `ktor.environment`, which defaults to `production`, or a typo), startup SHALL fail with an error naming the missing slot and the `ADMIN_APP_DB_CONNECTION_STRING` env var.

Collaborators that `Application.module()` builds and passes into `admin(...)` SHALL keep the main pool: the CSAM repository and takedown service, and the data-export worker. (The RevenueCat granter it also passes holds no data source.)

The `admin_app` privileges SHALL be single-sourced in `dev/scripts/admin-app-grants.sql`. The staging/production provisioning script SHALL apply that file. The file SHALL grant only `SELECT` and `INSERT` on `admin_actions_log` and SHALL `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app`.

The backend test harness SHALL create an `admin_app` role on the test database from the same file. The shared admin route test harness (`withAdminApp`) SHALL mount `admin(...)` on that role's pool by default, so every admin route suite fails when the admin module touches a table the file does not grant.

#### Scenario: Staging refuses to boot without the admin connection string
- **GIVEN** `KTOR_ENV=staging` (or `production`, or an environment name outside `test`/`dev`/`development`) AND `ADMIN_APP_DB_CONNECTION_STRING` unset
- **WHEN** the application starts
- **THEN** startup SHALL fail with an error naming the `admin-app-db-connection-string` slot and `ADMIN_APP_DB_CONNECTION_STRING`

#### Scenario: Local and test runs fall back to the main pool
- **GIVEN** `KTOR_ENV=test` (or `dev`, `development`) AND `ADMIN_APP_DB_CONNECTION_STRING` unset or blank
- **WHEN** the application starts
- **THEN** the admin module SHALL mount on the main pool AND a WARN log `event=admin_pool_fallback` SHALL be emitted

#### Scenario: The connection string parses into JDBC credentials without leaking
- **WHEN** `postgresql://admin_app:<password>@db.example.test:5432/postgres?sslmode=require` is parsed
- **THEN** the JDBC URL SHALL be `jdbc:postgresql://db.example.test:5432/postgres?sslmode=require`, the user `admin_app`, and the password the (percent-decoded) `<password>`
- **AND** a malformed value SHALL be rejected with an error message that does not contain it
- **AND** the parsed config's string form SHALL NOT contain the password

#### Scenario: Admin actions write audit rows through the admin_app role
- **GIVEN** the admin module mounted on the `admin_app` pool
- **WHEN** an admin logs in and performs a state-changing action whose audit row the admin module writes itself (e.g. suspending a user)
- **THEN** the corresponding `admin_actions_log` rows SHALL be inserted over the `admin_app` connection
- **AND** audit rows written by a collaborator that keeps the main pool (the CSAM takedown service) are out of this scenario

#### Scenario: The admin_app role cannot rewrite or erase audit rows
- **GIVEN** a connection as `admin_app`
- **WHEN** it runs `UPDATE`, `DELETE` or `TRUNCATE` on `admin_actions_log`, or `SET session_replication_role = replica`
- **THEN** each statement SHALL fail with SQLSTATE `42501`

#### Scenario: Admin route suites run under the scoped grants
- **GIVEN** the test harness has applied `dev/scripts/admin-app-grants.sql` to the test database's `admin_app` role
- **WHEN** any admin route suite boots the admin module through `withAdminApp` without overriding the admin data source
- **THEN** every admin repository query SHALL execute as `admin_app`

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

### Requirement: A refused or failed HTMX request shows its reason in one live error area

On authenticated pages the shared layout SHALL render exactly one error area at the start of `<main>`: a container with `role="alert"` that is present in every full page response, holding a banner that is hidden while there is no message. Pages without a session SHALL NOT render it.

`admin.js` SHALL write the reason of every HTMX request that is answered with a `4xx` or `5xx` status, or not answered at all, into this area and make it visible. This SHALL be the panel's only mechanism for that case: HTMX SHALL NOT be configured to swap error answers, and no surface SHALL add an error handler of its own. It SHALL also work when another answer has removed the form from the page while its request was running.

The reason SHALL be chosen as follows:
- a `4xx` answer with a `text/plain` body: the body;
- a `4xx` answer with a `text/html` body: the text of its first `.outcome-message` element;
- a `4xx` answer without such a reason (empty, JSON, or an HTML page without that element): a fixed sentence for its status;
- a `5xx` answer, or no answer: a fixed sentence that asks the admin to reload the page to see whether the change was made, or, for a `GET` request, to reload the page and try again. The body SHALL NOT be shown.

The reason SHALL be written as text only (`textContent`), never as HTML. Every `403` with an empty body SHALL show the same sentence, whether the CSRF gate, a role gate or a missing session caused it.

When an HTMX request starts, the area SHALL be cleared and the outcome messages of earlier actions SHALL be removed from the page. The area SHALL stay in view while the page is scrolled. The refused form and its typed values SHALL stay as they are. When the refused form is a passkey form, the message SHALL tell the admin to reload the page, because its button and its challenge cannot be used again.

Status codes, response bodies, the session and CSRF gates, the content security policy and the behaviour of the forms without JavaScript are not changed by this requirement.

#### Scenario: Plain-text refusal

- **GIVEN** a signed-in owner on the reserved-usernames page
- **WHEN** the add form is sent through HTMX with an invalid username
- **THEN** the response SHALL be `400` with content type `text/plain`
- **AND** the error area SHALL show the body of the response
- **AND** the form SHALL still hold the typed values

#### Scenario: Fragment refusal

- **GIVEN** a signed-in owner on the feature-flags page
- **WHEN** a flag form is sent through HTMX with an invalid value
- **THEN** the response SHALL be `400` with content type `text/html` and exactly one `.outcome-message` element
- **AND** the error area SHALL show the text of that element, and the flags table SHALL stay as it was

#### Scenario: HTML characters in the input stay text

- **GIVEN** a signed-in owner in the wordlist editor
- **WHEN** a list with an over-long entry that starts with `<img src=x onerror=a()>` is published through HTMX
- **THEN** the response SHALL be `400` and SHALL contain the echoed start of the entry in escaped form only
- **AND** when a refusal with a complete `img` or `script` tag arrives, in a `text/plain` body or in an `.outcome-message` element, the error area SHALL show it as text, SHALL contain no element made from it, and no script SHALL run

#### Scenario: Empty 403

- **GIVEN** a signed-in admin
- **WHEN** an HTMX request without a valid CSRF token is sent, and separately an HTMX request that the admin's role does not allow
- **THEN** both responses SHALL be `403` with an empty body, as before
- **AND** the error area SHALL show the same sentence for both, which names neither the token nor the role as the cause

#### Scenario: Server error or no answer

- **WHEN** an HTMX form post is answered with a `5xx`, or the server cannot be reached
- **THEN** the error area SHALL ask the admin to reload the page to see whether the change was made
- **AND** for a filter or pager link (`GET`) it SHALL ask to reload the page and try again, without speaking of a change
- **AND** the area SHALL NOT say that no change was made, and SHALL NOT show the response body

#### Scenario: The next request clears the area

- **GIVEN** an error area that shows a reason
- **WHEN** the admin corrects the form and sends it again
- **THEN** the area SHALL be empty and hidden once the request starts, and SHALL stay so when the request succeeds

#### Scenario: An old outcome line does not stand next to a refusal

- **GIVEN** a page that shows the outcome message of an earlier action
- **WHEN** the next HTMX request is refused
- **THEN** the earlier outcome message SHALL be gone and the error area SHALL show the new reason

#### Scenario: The form left the page before its answer came

- **GIVEN** a row form whose request is still running
- **WHEN** the answer of another request replaces the table, and the first request is then refused
- **THEN** the error area SHALL show the reason of the refusal
- **AND** the outcome message of the other request SHALL still be there

#### Scenario: The reason is visible from a row far down the page

- **GIVEN** a table that is longer than the window, scrolled to a row near its end
- **WHEN** the form in that row is refused
- **THEN** the error area SHALL be inside the visible part of the window without scrolling

#### Scenario: Refused passkey registration

- **GIVEN** an admin who has answered the browser's passkey prompt on the account-security page
- **WHEN** the finishing request is refused
- **THEN** the error area SHALL show the reason and SHALL tell the admin to reload the page

#### Scenario: Only signed-in pages have the area

- **WHEN** `GET /admin/` is served to a signed-in admin and `GET /admin/login` to a visitor
- **THEN** the first page SHALL contain exactly one `role="alert"` error area, hidden and without text
- **AND** the login page SHALL contain none

#### Scenario: The script writes text only

- **WHEN** the source of `admin.js` is scanned
- **THEN** it SHALL have exactly one hook that writes into the error area, and no `htmx:responseError` or `htmx:sendError` handler
- **AND** it SHALL contain no `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `createContextualFragment`, `importNode`, `adoptNode`, `document.write` or `htmx.swap`
- **AND** the layout's `htmx-config` SHALL contain no `responseHandling` entry

### Requirement: An expired session opens the sign-in page in the window

When the final address of an HTMX answer is `/admin/login`, `admin.js` SHALL NOT let HTMX swap that answer into the page and SHALL send the whole window there. The same SHALL hold for the two other whole pages at which a request can end after a redirect of the session gate: `/admin/` (the session is valid again when the sign-in page is asked for) and `/admin/security` (a passkey is missing). This is page behaviour only: the session gate SHALL keep answering `302` to `/admin/login`, and the session, cookie and CSRF rules SHALL stay as they are.

#### Scenario: A form is sent after the session ended

- **GIVEN** a page of the panel whose session has ended in the meantime
- **WHEN** a form on it is sent through HTMX
- **THEN** the gate SHALL answer `302` to `/admin/login`, as before
- **AND** the window SHALL show the sign-in page at `/admin/login`, and the sign-in form SHALL NOT appear inside the earlier page

#### Scenario: The session is valid again before the sign-in page is asked for

- **GIVEN** a form post that the gate answered with `302` to `/admin/login` because of a short database failure
- **WHEN** the browser follows it and the sign-in page answers `302` to `/admin/`, because the session is still valid
- **THEN** the window SHALL show the dashboard, and the dashboard SHALL NOT appear inside the earlier page

#### Scenario: The script checks the final address

- **WHEN** the source of `admin.js` is scanned
- **THEN** it SHALL have exactly one `htmx:beforeSwap` hook, which compares the final address with these three fixed addresses, cancels the swap and sends the window there

### Requirement: Outcome messages show a refusal in the neutral style

Every in-page outcome message of the admin panel SHALL be rendered by one shared template, as an element with the class `outcome-message` and `role="status"`. The template SHALL add the class `muted` (neutral style) when the message says that nothing was changed or that the action failed, that is, when it contains "No change", "Nothing was" or "failed", or when the including surface marks its messages as refusals. All other messages SHALL keep the success style.

A message that reports a refusal or a failure SHALL either contain one of these phrases or be marked by its surface. It SHALL say that nothing was changed only when that is certain; a failed publish to Remote Config SHALL ask the admin to reload instead.

#### Scenario: Refusals are neutral

- **WHEN** a feature flag is set to the value it already has, and separately a chat message that is already redacted is redacted again
- **THEN** each response SHALL be `200` and its outcome message SHALL carry the classes `outcome-message muted`

#### Scenario: Successes stay green

- **WHEN** a feature flag is changed, and separately a chat message is redacted
- **THEN** the outcome message SHALL carry the class `outcome-message` without `muted`

#### Scenario: Failures and marked surfaces are neutral

- **WHEN** a referral grant is recorded but rejected by RevenueCat, separately a flag publish fails, and separately the profile page of an unknown user id is requested
- **THEN** each outcome message SHALL carry the classes `outcome-message muted`
- **AND** the message of the failed publish SHALL NOT say that no change was made

#### Scenario: One template renders the line

- **WHEN** the admin templates are scanned
- **THEN** only the shared template SHALL contain an element with the class `outcome-message`

