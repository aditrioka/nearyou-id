## 0. Preflight

- [x] 0.1 Re-validate #660 against `origin/main` 1f87cc26. Still live: no `Cache-Control` in `ADMIN_SECURITY_HEADERS` or in any admin route; `JwksController` sends `public, max-age=3600`. No open PR touches the admin auth plugin.
- [x] 0.2 Confirm the login page renders no per-admin data: `login.peb` has no `value=` on its inputs, and the POST re-renders the same empty form (design D3).

## 1. Header

- [x] 1.1 `admin/auth/AdminAuthPlugin.kt`: append `Cache-Control: no-store` on the success path of `onAuthenticate`, after `refreshLastActive` and before the principal is set. Add the `NO_STORE` constant and the KDoc step.

- [x] 1.2 `admin/static/admin.js`: a `pageshow` listener that reloads when `persisted` (design D5); re-pin `admin.js` in `htmx.min.js.SHA256SUMS` and re-verify every line (`shasum -a 256 -c`).

## 2. Tests (`AdminCacheControlTest`; every scenario has one)

- [x] 2.1 "Every authenticated admin route answers no-store": walk `RoutingRoot.getAllRoutes()`. Request each gated route with a valid session (GET as page + HTMX fragment, state-changing verbs without a CSRF token, asserted `403`, or `404` for a path id rejected first) and assert exactly `["no-store"]`. Unknown selectors fail the walk.
- [x] 2.2 "The logout redirect carries no-store": `POST /admin/logout` with a valid CSRF token gets a 302 to `/admin/login` with `no-store`.
- [x] 2.3 "Only the reviewed admin routes sit outside the session gate": the ungated set equals `GET /admin`, `GET /admin/login`, `POST /admin/login`, `GET /admin/static/{...}`.
- [x] 2.4 "The bare redirect and the static assets keep their caching": `GET /admin` and `/admin/static/admin.js` carry no `no-store`.
- [x] 2.5 "The JWKS endpoint is not marked no-store": pinned by the existing `JwksControllerTest` (`public, max-age=3600`).
- [x] 2.6 "The panel script reloads a page restored from the back/forward cache": the served `admin.js` has the `pageshow` / `persisted` / `reload()` listener. (`AdminSecurityHeadersTest` already pins the served bytes to `SHA256SUMS`.)
- [x] 2.7 "Only the session gate sets Cache-Control in the admin module": a scan of the code lines (comments excluded) of `src/main/kotlin/id/nearyou/app/admin` for any Ktor `Cache-Control` form matches only `AdminAuthPlugin.kt`.
- [x] 2.8 "A role-gate rejection carries no-store": a `read_only` session's `GET /admin/appeals` and `GET /admin/chat-messages/<id>` answer `403` with `no-store`.
- [x] 2.9 Mutation check: with the header line removed, the walk (2.1), the logout redirect (2.2) and the source scan (2.7) fail (3/5 at the time; 2.8 was added later). So the tests are not vacuous.

## 3. Docs

- [x] 3.1 `docs/07-Operations.md` § Security Layer 2: the `no-store` header on authenticated admin responses and its exemptions.
- [x] 3.2 `docs/11-Engineering-Standards.md` § 3.6: the session gate owns `Cache-Control` for the panel; handlers never set it. § 3.3: `CachingHeaders` never on the authenticated admin subtree.

## 4. Verification

- [x] 4.1 Local gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (Gradle turn from the orchestrator).
- [x] 4.2 Local admin E2E on slot C, `main` (SEBELUM) vs this branch (SESUDAH):
  - `curl -s -D - -o /dev/null` (GET: the admin routes answer no HEAD) on several authenticated pages, the login page, a static asset and the JWKS;
  - Back after logout in a real browser.
  Annotated evidence goes in the shared notes folder and is never committed.
- [x] 4.3 Staging branch deploy (orchestrator staging slot) + read-only smoke with one smoke-admin login: `Cache-Control` on authenticated pages, the login page and the JWKS.

## 5. Archive

- [x] 5.1 `openspec archive admin-authenticated-no-store`, then `openspec validate admin-panel-scaffold --type spec --strict`.
