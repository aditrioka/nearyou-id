## Context

The admin layout loads three vendored files from `/admin/static/`. `staticResources` serves them from the classpath with no `Cache-Control`. On staging they pass through Cloudflare, which caches static file extensions at the edge and gives browsers `max-age=14400` by default (#671). A deploy changes the bytes behind the same URL, so a browser or the edge can keep the old copy for hours.

`htmx.min.js.SHA256SUMS` pins the bytes of every file in the directory, and CI checks it.

## Goals / Non-Goals

**Goals:**
- A deploy that changes an asset reaches every admin on their next page load.
- An unchanged asset stays cached across deploys.
- A template cannot add an unversioned asset link without a test failing.

**Non-Goals:**
- No change to the served bytes, the static route or the `SHA256SUMS` check.
- No versioning of the font. `admin.css` loads it with a plain URL (see D4).
- No Cloudflare dashboard rule (issue option 2). It would need an operator change in every environment and would turn the edge cache off.

## Decisions

### D1: The version is a hash of the classpath bytes, computed at startup

`AdminStaticAssets.versionedUrls()` reads each asset from the classpath once, when the admin module starts, and keeps `file → /admin/static/<file>?v=<first 12 hex digits of SHA-256>`.

- The version is a pure function of the bytes the route serves, so the URL changes exactly when the content does, on every instance and in every environment. 48 bits make an accidental repeat after an edit negligible.
- A missing asset fails startup, instead of rendering a broken link.

Rejected alternatives:
- **Read the hash from `htmx.min.js.SHA256SUMS`.** It would reuse the pin, but a local edit that is not re-pinned yet would keep the old version. Hashing three small files at startup costs about a millisecond.
- **The build or deploy id.** Every deploy would bust every asset, including the 50 KB htmx that never changes.

### D2: A Pebble global, used only by the layout

The URL map is registered as the `adminAssets` global through a Pebble extension on the admin `Pebble` install. `layout.peb` renders `{{ adminAssets['admin.js'] }}`. Every full page, the login page included, extends the layout, so it is the one place that loads assets. No route model changes, and the login route, which builds no shell model, is covered too.

`AdminStaticAssetsTest` scans every admin template: none may contain `/admin/static/`, and the set of names looked up in `adminAssets` must equal the versioned list. A typo or a new asset that is not in the list fails there, instead of rendering an empty `href` (Pebble renders a missing map key as empty).

### D3: No `Cache-Control` from the app on any asset request

The issue suggests `Cache-Control: public, max-age=31536000, immutable` on versioned requests. It is not added.

- The versioned URL alone fixes the defect. A changed file has a new cache key at the edge and in the browser.
- The gain would be small. Cloudflare's default 4-hour browser TTL means a returning admin re-fetches each asset about every 4 hours, mostly from the edge. Those fetches ride a page load that already reaches Cloud Run, because admin pages are `no-store`.
- `admin-panel-scaffold` makes the session gate the only `Cache-Control` setter in the admin module (#660), and a test scans for it. An asset header would add a second setter and a query-dependent rule to that contract.

What each request gets:
- **Matching `v`:** the current bytes, cached by the edge and the browser under that URL.
- **Stale `v`** (a page rendered before a deploy): the current bytes. The server has no older copy to serve. The edge caches them under the stale URL, which only pages from before the deploy use.
- **No `v`** (an old cached page, or a manual request): the current bytes, as today.

If the 4-hour revalidation ever matters, `immutable` on a matching `v` can be added in the static route's `modify` hook, together with an amendment of the #660 single-setter rule.

### D4: The font stays unversioned

`admin.css` loads `plus-jakarta-sans-latin.woff2` with `url('/admin/static/...')`. Versioning it would mean rewriting the CSS when it is served, which changes the served bytes and breaks the `SHA256SUMS` pin. The font is vendored once and not edited. If it ever changes, give it a new file name; the CSS edit that points at it changes the CSS version.

### Rollout

Cloud Run moves all traffic to a new revision once it is ready. A page rendered by the new revision fetches its assets from the new revision, which serves the bytes that match the new version.

## Risks / Trade-offs

- **[Template typo]** → `AdminStaticAssetsTest` fails on a name outside the list, and the route walk fails on any page whose asset links are not the current versioned URLs.
- **[Rollback within the edge TTL]** → after a deploy, a page rendered just before it can fetch its old-`v` URL from the new revision, so the edge holds the newer bytes under the old URL. If that revision is rolled back, the restored pages get the newer asset until the edge copy expires. Remedy: purge `/admin/static/*` in Cloudflare as part of a rollback.
- **[Pre-seeded edge entry]** → the repository is public, so the next version can be computed from `main` before a deploy finishes. A request for `?v=<next>` that reaches the old revision stores the old bytes under the new URL at the edge, and brings #671 back for the edge TTL. The bytes are still the app's own older asset, not attacker content, so this is a staleness risk, not an integrity one. Same remedy: purge `/admin/static/*` if an admin reports a stale asset after a deploy.
  - Rejected hardening: answer a non-matching `v` with `404`. Cloudflare caches a `404` for a few minutes, so a seeded request would break the panel for every admin instead of serving an older asset. Pages rendered just before a deploy would also lose their assets. "Stale `v` gets the current bytes" stays the contract.
- **[Old pages after the deploy of this change]** → pages cached before this change keep their unversioned links. They are admin pages served `no-store` since #660, so the next page load renders versioned links.
