## Why

Authenticated admin pages are sent without a `Cache-Control` header (issue #660, found by the security-lens review of #610).

- `AdminSecurityHeaders` sets CSP, `X-Frame-Options`, `nosniff`, `Referrer-Policy` and HSTS host-wide. It sets no `Cache-Control`, and no admin route sets one either.
- On a shared workstation, an owner views a page with personal data or private content: the audit log with chat-redaction state, a user profile or the CSAM log. The owner logs out (a POST, then a redirect to login). The next person presses Back.
- The browser can restore the owner's page from its back/forward cache or HTTP cache, without asking the server. That bypasses the role masking added for #610 and every role gate.

`admin-panel-scaffold` owns the panel's response-header contract ("Every response carries the admin security response headers"). So a header the panel must send on its authenticated responses is a spec requirement, and this ships as an OpenSpec change, like the header set itself (#605).

## What Changes

- **`Cache-Control: no-store` on every authenticated admin response.** `AdminAuthProvider` appends it on the session middleware's success path, right after the session validates. That path runs for exactly the `authenticate(ADMIN_AUTH_NAME)` subtree:
  - full pages and HTMX fragments;
  - the CSRF, role-gate and validation 4xx responses;
  - the `POST /admin/logout` redirect.
- **Back/forward-cache backstop** (design D5). The vendored `admin.js` reloads any admin page the browser restores from its back/forward cache, so the session gate answers it again. This covers browsers that keep `no-store` pages in that cache, and a session revoked on the server. `admin.js` is re-pinned in `htmx.min.js.SHA256SUMS`.
- **Unchanged caching** (design D3):
  - the bare `/admin` redirect, the login page (GET and POST) and the vendored `/admin/static/*` assets;
  - the JWKS endpoint's `public, max-age=3600` and the JSON API. The header is not added to the host-wide `ADMIN_SECURITY_HEADERS` set, which would reach both.
- **Route-walk test.** A new `AdminCacheControlTest` reads the live routing tree:
  - It requests every route inside the session gate (GETs as page and HTMX fragment, state-changing routes stopped at the CSRF 403) and asserts exactly one `Cache-Control: no-store`. A role-gate 403 is checked too.
  - It asserts that the routes outside the gate are exactly the four reviewed ones, so a new route cannot land outside the gate unnoticed.
  - It asserts that the bare redirect and the static assets carry no `no-store`, that the served `admin.js` has the `pageshow` reload, and that `AdminAuthPlugin.kt` is the only admin source that references `Cache-Control`.
- **Docs.** `docs/07` § Security Layer 2 gains the header. `docs/11` § 3.6 says the session gate owns `Cache-Control` for the panel, and § 3.3 keeps `CachingHeaders` off the authenticated admin subtree.

No migration. No mobile change. No new route, secret or wire field.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-panel-scaffold`: ADDED "Authenticated admin responses are never stored by the browser". It covers the `no-store` header on the authenticated subtree, the closed list of routes outside the session gate, the `pageshow` reload backstop, and the unchanged caching of the bare redirect, the static assets and the JWKS.

## Impact

- **Backend:** `admin/auth/AdminAuthPlugin.kt` (the success-path header and a `NO_STORE` constant); `admin/static/admin.js` (the `pageshow` reload) and its `SHA256SUMS` line.
- **Tests:** new `AdminCacheControlTest`. The existing `JwksControllerTest` already pins the JWKS header.
- **Cross-layer (docs/12):** admin + backend only. The header is a transport hardening with no wire-contract change. The mobile app never calls `/admin/*`.
- **Behaviour:** Back after logout now refetches the page, and the server answers 302 to `/admin/login`. Back/forward navigation inside a live session also refetches instead of restoring (design § Risks).
