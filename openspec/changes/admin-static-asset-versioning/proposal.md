## Why

After a deploy that changes an admin asset, an admin can keep running the previous `admin.js` or `admin.css` for up to about 4 hours (issue #671, found in the #660 staging smoke).

- `layout.peb` loads `/admin/static/admin.css`, `/admin/static/htmx.min.js` and `/admin/static/admin.js` from fixed, unversioned URLs.
- The app sends no `Cache-Control` on `/admin/static/*`. On staging, Cloudflare answers those URLs with its default browser TTL for static file extensions (`max-age=14400`) and serves them from its edge cache (`cf-cache-status: HIT`).
- So the new server-rendered pages can run against the old script. Today that only delays #660's back/forward-cache reload. A future `admin.js` change that the server depends on, such as how the CSRF header is attached to HTMX requests, would break for those admins until their cache expires.

`admin-panel-scaffold` owns how the layout loads the vendored assets and how the static assets are cached ("The bare redirect and the static assets keep their caching"). So a change to the asset URL contract of every admin page ships as an OpenSpec change, like #660 (`admin-authenticated-no-store`).

## What Changes

- **Content-versioned asset URLs.** At startup the admin module reads each template asset (`admin.css`, `htmx.min.js`, `admin.js`) from the classpath and takes the first 12 hex digits of its SHA-256 (`AdminStaticAssets`). The URLs are exposed to Pebble as the `adminAssets` global. `layout.peb`, the only template that loads assets, renders `/admin/static/<file>?v=<version>`.
  - Cloudflare's default cache key includes the query string, so a changed file gets a new URL and misses both the edge and the browser cache. An unchanged file keeps its URL and stays cached.
  - The served bytes are unchanged, so the `htmx.min.js.SHA256SUMS` pin and the CI inventory check are unaffected.
- **A mismatched version is answered `no-store`** (design D5). Every request gets the current bytes. A current `v` or no `v` gets no `Cache-Control` from the app, as today. A `v` that is not the file's current version gets `Cache-Control: no-store`, so a request that lands on the other revision during a rollout is never cached under the wrong URL. That is a deliberate, narrow exception to the #660 rule that the session gate is the only `Cache-Control` setter in the admin module. No long-lived `immutable` header is added (design D3).
- **Tests.** The version follows the bytes (with a known SHA-256 vector) and matches the CI-pinned `SHA256SUMS`. No template hard-codes a `/admin/static/` URL. The route walk in `AdminCacheControlTest` checks that every rendered admin page, and the login page, links assets only by their current versioned URL. A current or absent `v` gets no app `Cache-Control`; a mismatched one gets exactly `no-store`. The single-setter scan admits exactly the session gate and the guard.
- **Docs.** `docs/11` § 3.6 names the `adminAssets` global as the one way a template links a vendored asset, and the guard as the one exception to the session gate owning `Cache-Control`. `docs/07` § Security Layer 2 records the versioned URLs and the guard.

No migration. No mobile change. No new route, secret or wire field.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-panel-scaffold`:
  - ADDED "Admin static asset URLs carry a content version". It covers the `?v=<version>` URLs the layout renders, how the version is derived, the ban on hard-coded static URLs in templates, and the `no-store` answer to a mismatched version.
  - MODIFIED "Authenticated admin responses are never stored by the browser". The static assets keep their caching except for a mismatched version, and the single-setter scan admits the asset-version guard.

## Impact

- **Backend:** new `admin/AdminStaticAssets.kt` (versions, URLs, the mismatch guard); `admin/AdminModule.kt` (loads the versions at startup, registers the Pebble global, hooks the guard into the static route's `modify`); `templates/admin/layout.peb` (three asset references).
- **Tests:** new `AdminStaticAssetsTest`; `AdminCacheControlTest` (walk assertion, login page, request variants); the asset tag constants in `AdminAuthTestSupport` and the assertions that used the unversioned URLs.
- **Cross-layer (docs/12):** admin only. The mobile app never loads `/admin/*`.
- **Behaviour:** the first admin page load after a deploy that changed an asset fetches that asset once. Other assets stay cached.
