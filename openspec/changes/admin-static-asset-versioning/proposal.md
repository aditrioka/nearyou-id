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
- **No new caching headers** (design D3). Versioned, stale-version and unversioned requests all get the current bytes, with no `Cache-Control` from the app, as today. The session gate stays the only `Cache-Control` setter in the admin module (#660).
- **Tests.** The version follows the bytes. No template hard-codes a `/admin/static/` URL. The route walk in `AdminCacheControlTest` checks that every rendered admin page, and the login page, links assets only by their current versioned URL. Versioned, stale and unversioned requests get the same bytes and no app `Cache-Control`.
- **Docs.** `docs/11` § 3.6 names the `adminAssets` global as the one way a template links a vendored asset. `docs/07` § Security Layer 2 records that the asset URLs are content-versioned.

No migration. No mobile change. No new route, secret or wire field.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-panel-scaffold`: ADDED "Admin static asset URLs carry a content version". It covers the `?v=<version>` URLs the layout renders, how the version is derived, the ban on hard-coded static URLs in templates, and the unchanged caching of the asset responses.

## Impact

- **Backend:** new `admin/AdminStaticAssets.kt`; `admin/AdminModule.kt` (computes the URLs at startup and registers the Pebble global); `templates/admin/layout.peb` (three asset references).
- **Tests:** new `AdminStaticAssetsTest`; `AdminCacheControlTest` (walk assertion, login page, request variants); the asset tag constants in `AdminAuthTestSupport` and the assertions that used the unversioned URLs.
- **Cross-layer (docs/12):** admin only. The mobile app never loads `/admin/*`.
- **Behaviour:** the first admin page load after a deploy that changed an asset fetches that asset once. Other assets stay cached.
