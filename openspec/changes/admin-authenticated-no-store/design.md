## Context

Every response the host serves carries the `ADMIN_SECURITY_HEADERS` set, attached host-wide at `CallSetup` (#531). That set has no `Cache-Control`, and no admin route sets one. So an authenticated admin page is cacheable by the browser's default rules. After logout (a POST, then a 302 to `/admin/login`), Back can restore the previous admin's page from the back/forward cache or the HTTP cache without a server round-trip.

Pages at risk include the audit log, a user profile and the CSAM log. Role masking (#610) and role gates run on the server, so a restored page skips them.

htmx is already told not to keep page snapshots (`historyCacheSize: 0`, `refreshOnHistoryMiss: true` in `layout.peb`, #531). The browser's own caches are the remaining gap. Cloudflare does not cache extensionless HTML by default, so a shared cache is not the main risk.

## Goals / Non-Goals

**Goals:**
- Every response from the authenticated admin subtree carries `Cache-Control: no-store`, including HTMX fragments, 4xx responses and the logout redirect.
- The surfaces outside the gate keep their caching: the login page, the static assets and the JWKS.
- A test fails when a new admin route lands outside the gate unreviewed, or inside it without the header.

**Non-Goals:**
- No change to the host-wide security header set or the JSON API.
- No `Clear-Site-Data` on logout. It would also clear the static-asset cache, so every admin re-downloads htmx, the CSS and the font after each logout. The `pageshow` reload (D5) covers the back/forward-cache case at no such cost.
- No cache headers on the static assets. Their caching is unchanged.

## Decisions

### D1: Attach the header on the session middleware's success path

`AdminAuthProvider.onAuthenticate` appends `Cache-Control: no-store` right after the session validates, before the principal is handed to the route.

- That path runs for exactly the routes inside `authenticate(ADMIN_AUTH_NAME)`, and for nothing outside it. A new authenticated route is covered with no extra wiring.
- The header is on the response before any handler runs. So it is also present on the CSRF 403, the role-gate 403, validation 400s, the logout redirect and the StatusPages 500.

Rejected alternatives:
- **`ADMIN_SECURITY_HEADERS`.** That set goes on every response the host serves, and `JwksController` deliberately sends `public, max-age=3600`. The JSON API would lose cacheability too.
- **A route-pipeline intercept on the `authenticate` block.** `AdminModule` records that this pattern leaked across sibling routes (the CSRF-exempt login POST) and ran in the wrong order against the Authentication phase.
- **A per-handler call.** About 50 handlers would need it, and any new one could forget it. That is the failure the route-walk test exists to catch, so it is better avoided by construction.
- **Ktor's `CachingHeaders` plugin.** Its options callback could key on the admin principal, but it would add a host-wide plugin for one header, and it decides at send time, after the gate, instead of where the session is proven. A later host-wide install would also put a second `Cache-Control` on admin HTML, so `docs/11` § 3.3 now points at the § 3.6 rule.

### D2: The value is `no-store` alone

`no-store` (RFC 9111 § 5.2.2.5) forbids every cache from storing the response, which covers the HTTP cache. `no-cache`, `private`, `Pragma`, `Expires` and `Vary: Cookie` add nothing on top of it.

The back/forward cache is browser policy, not HTTP caching:
- Firefox keeps a `no-store` page out of it.
- Chrome admits a `no-store` page but evicts it when the site's cookies change, which logout does, and after 3 minutes.
- Safari has admitted `no-store` pages on HTTPS in some versions. Its current behaviour is checked in no test here.

Chrome's cookie rule also leaves one gap: a session revoked on the server (by another owner) keeps the cookie, so the page stays restorable for a while. D5 closes both gaps.

### D3: Exemptions

| Surface | Caching | Why |
|---|---|---|
| `GET /admin` (bare) | unchanged | A 302 to `/admin/` with no content. The target applies the gate. |
| `GET` / `POST /admin/login` | unchanged | The form renders no per-admin data: `login.peb` echoes no email (no `value=`), and the POST is CSRF-exempt, so there is no token to go stale. A failed or throttled POST re-renders the same empty form. |
| `/admin/static/*` | unchanged | Public vendored assets (htmx, `admin.js`, CSS), the same for every admin. |
| Unauthenticated 302 to `/admin/login` | unchanged | No content. The browser does not cache a 302 without explicit freshness. |
| `/.well-known/jwks.json` | unchanged (`public, max-age=3600` today) | Public keys, cacheable by design (`auth-jwt` owns the value). Not under `/admin`. |
| `/api/v1/*` | unchanged | Not served by the admin session gate. |

### D4: The route-walk test reads the live routing tree

`AdminCacheControlTest` enumerates the routing tree (`RoutingRoot.getAllRoutes()`). For each `/admin` endpoint it builds the path from the route selectors and checks for an ancestor `AuthenticationRouteSelector` naming `admin`.

- **Gated routes.** Each is requested with a valid session and a placeholder UUID for each `{param}`. GETs go as a full page and as an HTMX fragment. State-changing verbs go without a CSRF token; the test asserts their 403, or a 404 where a handler rejects the placeholder path id before the gate (the wordlist slug parse), so the walk provably changes no state. Every response must carry exactly `["no-store"]`, which also catches a handler that appends a second `Cache-Control`. Soft assertions report every failing route in one run.
- **Role gates.** A `read_only` session's 403 on two owner/admin-only GET pages must carry `no-store` too.
- **Ungated routes.** The set must equal the four reviewed routes in D3. A new route outside the gate fails the test until someone adds it to the list on purpose.
- **Exemptions.** A separate test asserts that the bare redirect and a static asset carry no `no-store`. The login page is neither required nor forbidden to carry it: its caching has no value, and nothing in this change depends on it. The existing `JwksControllerTest` pins the JWKS header.
- **Handlers.** A source scan asserts that `AdminAuthPlugin.kt` is the only admin file whose code (comments excluded) references `Cache-Control` in any of Ktor's forms. The route walk uses placeholder ids, so it does not reach deep success paths. A host-wide `CachingHeaders` install in `Application.kt` would sit outside both checks; `docs/11` § 3.3 rules it out for the authenticated admin subtree.
- **Unknown selectors.** A selector the walker does not know fails loudly instead of being skipped: an optional, wildcard or regex path segment, or a condition selector (header, param, accept, ...) that the walk would request without its condition. Only the root, method and authentication selectors and `staticResources`' own transparent child pass.

### D5: A `pageshow` reload backstop in `admin.js`

The vendored `admin.js`, loaded on every admin page including the login page, reloads any page the browser restores from its back/forward cache (`pageshow` with `persisted`). The reload goes to the server, where the session gate either serves the page again or answers 302 to `/admin/login`.

- It is browser-independent. It covers Safari and the server-revoked session from D2.
- It is CSP-`'self'`-safe.
- Unlike an `unload` handler, it does not disqualify the page from the back/forward cache. Inside a live session it only costs a refetch.
- `admin.js` is re-pinned in `htmx.min.js.SHA256SUMS`.

A restored login page reloads too, so a deep Back to it shows a fresh empty form.

## Risks / Trade-offs

- **Back after logout costs a round-trip.** It now reaches the server, which answers 302 to `/admin/login`. That is the intent.
- **No back/forward cache inside a session.** Browsing back within a live session also refetches each page instead of restoring it. The panel is server-rendered and its pages are small, and htmx already refetches on history navigation (`refreshOnHistoryMiss`).
- **Browser policy varies.** Back/forward-cache rules for `no-store` pages differ between browsers and versions (D2). The `pageshow` reload (D5) is the backstop, and the local E2E checks the actual behaviour in a real browser.
- **No-JS browser.** With scripts off, the D5 backstop is absent and D2's browser policy alone applies. The panel needs JS for htmx anyway.
