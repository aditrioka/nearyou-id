## 0. Preflight

- [x] 0.1 Re-validate #671 against `origin/main` 06bbabdd. Still live: `layout.peb` loads the three assets from unversioned URLs, and no admin code sets `Cache-Control` on `/admin/static/*`. No open PR touches the admin layout or the static route.
- [x] 0.2 List every static reference in `templates/admin/**`: only `layout.peb` (three). `admin.css` loads the font itself (design D4).
- [x] 0.3 Human-required: the staging branch deploy and the Cloudflare `curl -sI` check use the orchestrator's staging slot. No migration, secret or dashboard change.

## 1. Versioned URLs

- [x] 1.1 `admin/AdminStaticAssets.kt`: `version(bytes)` (first 12 hex digits of SHA-256) and `versionedUrls()` over `TEMPLATE_ASSETS`, failing on a missing resource.
- [x] 1.2 `admin/AdminModule.kt`: compute the URLs once at startup and register them as the `adminAssets` Pebble global; the static route uses `AdminStaticAssets.RESOURCE_DIR`.
- [x] 1.3 `templates/admin/layout.peb`: the stylesheet and both scripts render `{{ adminAssets['<file>'] }}`.

## 2. Tests (every scenario has one)

- [ ] 2.1 "Every rendered admin page links its assets by the current versioned URL": the `AdminCacheControlTest` route walk checks every `/admin/static/` reference in every gated GET response (page + fragment); a new test checks the login page references all three.
- [ ] 2.2 "The version follows the asset bytes": `AdminStaticAssetsTest`, plus the URL of each asset equals the version of its classpath bytes.
- [ ] 2.3 "No template hard-codes a static asset URL": `AdminStaticAssetsTest` scans `src/main/resources/templates/admin`.
- [ ] 2.4 "A missing template asset fails startup": `AdminStaticAssetsTest` with an empty class loader.
- [ ] 2.5 "Asset requests get the current bytes and no app Cache-Control": `AdminCacheControlTest` requests each asset with the current, an outdated and no `v`.
- [ ] 2.6 Existing assertions that named the unversioned URLs (`AdminAuthTestSupport` tag constants, `AdminSecurityHeadersTest` script order, the login/scaffold stylesheet checks) use the versioned URLs.
- [ ] 2.7 Mutation check: a hard-coded `/admin/static/admin.js` in `layout.peb` fails 2.1 and 2.3, so the tests are not vacuous.

## 3. Docs

- [ ] 3.1 `docs/11-Engineering-Standards.md` § 3.6: templates link vendored assets only through the `adminAssets` global.
- [ ] 3.2 `docs/07-Operations.md` § Security Layer 2: the static asset URLs are content-versioned.

## 4. Verification

- [ ] 4.1 Local gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (Gradle turn from the orchestrator), plus the CI `SHA256SUMS` check run locally (`docs/13` § 4).
- [ ] 4.2 Local admin E2E on slot B, `main` (SEBELUM) vs this branch (SESUDAH): the login page HTML shows unversioned vs versioned asset URLs; a one-byte local edit to `admin.js` moves its version. Annotated evidence in the shared notes folder, never committed.
- [ ] 4.3 Staging branch deploy (orchestrator staging slot): request the bare `/admin/static/admin.js` until it is a Cloudflare `HIT`, then `curl -sI` each versioned URL: first `MISS` (proving the query string is in the cache key), then `HIT`. The login page HTML references the versioned URLs. No admin writes.

## 5. Archive

- [ ] 5.1 `openspec archive admin-static-asset-versioning`, then `openspec validate admin-panel-scaffold --type spec --strict`.
