## 0. Preflight

- [x] 0.1 Re-validate #671 against `origin/main` 06bbabdd. Still live: `layout.peb` loads the three assets from unversioned URLs, and no admin code sets `Cache-Control` on `/admin/static/*`. No open PR touches the admin layout or the static route.
- [x] 0.2 List every static reference in `templates/admin/**`: only `layout.peb` (three). `admin.css` loads the font itself (design D4).
- [x] 0.3 Human-required: the staging branch deploy and the Cloudflare `curl -sI` check use the orchestrator's staging slot. No migration, secret or dashboard change.

## 1. Versioned URLs

- [x] 1.1 `admin/AdminStaticAssets.kt`: `version(bytes)` (first 12 hex digits of SHA-256, via `HashUtil.sha256`) and `load()` over `TEMPLATE_ASSETS`, failing on a missing resource.
- [x] 1.2 `admin/AdminModule.kt`: compute the URLs once at startup and register them as the `adminAssets` Pebble global; the static route uses `AdminStaticAssets.RESOURCE_DIR`.
- [x] 1.3 `templates/admin/layout.peb`: the stylesheet and both scripts render `{{ adminAssets['<file>'] }}`.
- [x] 1.4 Mismatch guard (design D5): the static route's `modify` hook calls `AdminStaticAssets.markVersionMismatch`, which adds `Cache-Control: no-store` when the request's `v` is not the file's current version.

## 2. Tests (every scenario has one)

- [x] 2.1 "Every rendered admin page links its assets by the current versioned URL": the `AdminCacheControlTest` route walk checks every `/admin/static/` reference in every gated GET response (page + fragment); a new test checks the login page references all three.
- [x] 2.2 "The version follows the asset bytes": `AdminStaticAssetsTest`, with the FIPS `abc` SHA-256 vector; each asset URL carries the prefix of its CI-pinned `SHA256SUMS` hash.
- [x] 2.3 "No template hard-codes a static asset URL": `AdminStaticAssetsTest` scans `src/main/resources/templates/admin`.
- [x] 2.4 "A missing template asset fails startup": `AdminStaticAssetsTest` with an empty class loader.
- [x] 2.5 "A current or absent version stays cacheable; an outdated one is answered no-store" and "Any version on an unversioned file is answered no-store": `AdminCacheControlTest` requests each asset with the current, an outdated and no `v`, and the font with a `v`.
- [x] 2.5a MODIFIED "Only the session gate and the asset-version guard set Cache-Control in the admin module": the source scan admits exactly `AdminAuthPlugin.kt` and `AdminStaticAssets.kt`.
- [x] 2.6 Existing assertions that named the unversioned URLs (`AdminAuthTestSupport` tag constants, `AdminSecurityHeadersTest` script order, the login/scaffold stylesheet checks) use the versioned URLs.
- [x] 2.7 Mutation check (reasoned in the two independent reviews, not executed): a hard-coded `/admin/static/admin.js` in `layout.peb` fails 2.1 and 2.3; removing the guard call leaves the outdated-`v` response without `Cache-Control`, which fails 2.5's `listOf(no-store)` assertion.

## 3. Docs

- [x] 3.1 `docs/11-Engineering-Standards.md` § 3.6: templates link vendored assets only through the `adminAssets` global; the mismatch guard is the one exception to the session gate owning `Cache-Control`.
- [x] 3.2 `docs/07-Operations.md` § Security Layer 2: the static asset URLs are content-versioned, and a mismatched version is answered `no-store`.

## 4. Verification

- [x] 4.1 Local gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` green at e4d5c565 on fresh containers (3084 tests); after the D5 guard, `ktlintCheck detekt` + every `id.nearyou.app.admin` spec green (1151 tests). The CI `SHA256SUMS` check run locally (`docs/13` § 4): all OK.
- [x] 4.2 Local admin E2E on slot B, `main` (SEBELUM) vs this branch (SESUDAH): the login page HTML shows unversioned vs versioned asset URLs; a one-byte local edit to `admin.js` moves its version. Annotated evidence in the shared notes folder, never committed.
- [x] 4.3 Staging branch deploy (orchestrator staging slot): request the bare `/admin/static/admin.js` until it is a Cloudflare `HIT`, then GET each versioned URL with `curl -s -o /dev/null -D -` (not `curl -sI`: the static route answers no HEAD): first `MISS` (proving the query string is in the cache key), then `HIT`. An outdated `v` answers `cache-control: no-store` and is not cached by Cloudflare. The login page HTML references the versioned URLs. No admin writes. Done 2026-12-13 on 127faa1b (deploy run 49129937529): each versioned URL MISS then HIT with bytes equal to the pins; `v=000000000000` answered `no-store`, `BYPASS` three times; the bare URL still served a pre-deploy `HIT` (age 420), the masking this change avoids.

## 5. Archive

- [x] 5.1 `openspec archive admin-static-asset-versioning`, then `openspec validate admin-panel-scaffold --type spec --strict`.
