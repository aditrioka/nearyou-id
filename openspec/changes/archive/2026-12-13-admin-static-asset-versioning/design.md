## Context

The admin layout loads three vendored files from `/admin/static/`. `staticResources` serves them from the classpath with no `Cache-Control`. On staging they pass through Cloudflare, which caches static file extensions at the edge and gives browsers `max-age=14400` by default (#671). A deploy changes the bytes behind the same URL, so a browser or the edge can keep the old copy for hours.

`htmx.min.js.SHA256SUMS` pins the bytes of every file in the directory, and CI checks it.

## Goals / Non-Goals

**Goals:**
- A deploy that changes an asset reaches every admin on their next page load.
- An unchanged asset stays cached across deploys.
- A template cannot add an unversioned asset link without a test failing.

**Non-Goals:**
- No change to the served bytes or the `SHA256SUMS` check. The static route only gains the D5 `modify` hook.
- No versioning of the font. `admin.css` loads it with a plain URL (see D4).
- No Cloudflare dashboard rule (issue option 2). It would need an operator change in every environment and would turn the edge cache off.

## Decisions

### D1: The version is a hash of the classpath bytes, computed at startup

`AdminStaticAssets.load()` reads each asset from the classpath once, when the admin module starts, and keeps `file → <first 12 hex digits of SHA-256>` plus the derived `file → /admin/static/<file>?v=<version>` URLs. The digest reuses `HashUtil.sha256`.

- The version is a pure function of the bytes the route serves, so the URL changes exactly when the content does, on every instance and in every environment. 48 bits make an accidental repeat after an edit negligible.
- A missing asset fails startup, instead of rendering a broken link.

Rejected alternatives:
- **Read the hash from `htmx.min.js.SHA256SUMS`.** It would reuse the pin, but a local edit that is not re-pinned yet would keep the old version. Hashing three small files at startup costs about a millisecond.
- **The build or deploy id.** Every deploy would bust every asset, including the 50 KB htmx that never changes.

### D2: A Pebble global, used only by the layout

The URL map is registered as the `adminAssets` global through a Pebble extension on the admin `Pebble` install. `layout.peb` renders `{{ adminAssets['admin.js'] }}`. Every full page, the login page included, extends the layout, so it is the one place that loads assets. No route model changes, and the login route, which builds no shell model, is covered too.

`AdminStaticAssetsTest` scans every admin template: none may contain `/admin/static/`, and the set of names looked up in `adminAssets` must equal the versioned list. A typo or a new asset that is not in the list fails there, instead of rendering an empty `href` (Pebble renders a missing map key as empty).

### D3: No long-lived `Cache-Control` on a current or absent version

The issue suggests `Cache-Control: public, max-age=31536000, immutable` on versioned requests. It is not added.

- The versioned URL alone fixes the defect. A changed file has a new cache key at the edge and in the browser.
- The gain would be small. Cloudflare's default 4-hour browser TTL means a returning admin re-fetches each asset about every 4 hours, mostly from the edge. Those fetches ride a page load that already reaches Cloud Run, because admin pages are `no-store`.
- `admin-panel-scaffold` makes the session gate the only `Cache-Control` setter in the admin module (#660), and a test scans for it. D5 carves exactly one narrow exception, for correctness; a cache-lifetime header is not worth a second one.

What each request gets:
- **Matching `v`:** the current bytes, no app `Cache-Control`; the edge and the browser cache them under that URL.
- **Other `v`** (D5): the current bytes with `Cache-Control: no-store`. The server has no other copy to serve, and no cache keeps the mismatch.
- **No `v`** (an old cached page, or a manual request): the current bytes, no app `Cache-Control`, as today.

If the 4-hour revalidation ever matters, `immutable` on a matching `v` can be added in the static route's `modify` hook, together with an amendment of the #660 single-setter rule.

### D4: The font stays unversioned

`admin.css` loads `plus-jakarta-sans-latin.woff2` with `url('/admin/static/...')`. Versioning it would mean rewriting the CSS when it is served, which changes the served bytes and breaks the `SHA256SUMS` pin. The font is vendored once and not edited. If it ever changes, give it a new file name; the CSS edit that points at it changes the CSS version.

### D5: A mismatched `v` is answered `no-store`

During a Cloud Run rollout, the HTML from the new revision can reference `?v=<new>` while the asset request lands on an old revision that is still serving. Without a guard, the old revision answers with the old bytes and no `Cache-Control`, and Cloudflare stores them under the new URL for its edge TTL. That is #671 again, with no attacker involved. The reverse happens too: a page rendered just before a deploy asks the new revision for `?v=<old>`, and the edge would store the new bytes under the old URL, which a rollback then serves.

So the static route's `modify` hook calls `AdminStaticAssets.markVersionMismatch`: when the request carries a `v` that is not the served file's current version, the response gets `Cache-Control: no-store`. A file without a version (the font) has no current version, so any `v` on it counts as a mismatch. The bytes are the same; only storage is refused, by the edge and by the browser.

This is a deliberate, narrow exception to the #660 rule that the session gate is the only `Cache-Control` setter in the admin module. The MODIFIED requirement names it, and the source-scan scenario now admits exactly `AdminAuthPlugin.kt` and `AdminStaticAssets.kt`.

Rejected alternative: answer a mismatched `v` with `404`. Cloudflare caches a `404` for a few minutes by default, so a mismatch would break the panel for every admin instead of serving a working older asset, and pages rendered just before a deploy would lose their assets.

### Rollout

Cloud Run moves traffic to a new revision once it is ready, but an old revision can still answer requests for a short time. D5 keeps a request that lands on the wrong revision out of every cache, in both directions. The guard only runs on revisions that have it: the first rollout of this change, and a rollback to a revision from before it, involve a revision without it, so those are the documented purge cases below.

## Risks / Trade-offs

- **[Template typo]** → `AdminStaticAssetsTest` fails on a name outside the list, and the route walk fails on any page whose asset links are not the current versioned URLs.
- **[Rollout or rollback race]** → a request that lands on the other revision gets `no-store` (D5), so no cache keeps the mismatch.
- **[First rollout of this change, or a rollback past it]** → a revision from before this change has no guard, so a race in that deploy or rollback can leave a mismatched copy cached. Remedy: purge `/admin/static/*` in Cloudflare if an admin sees a stale asset after it.
- **[Predictable versions]** → the repository is public, so versions can be computed in advance. D5 keeps a mismatched request from being cached, and the bytes served are always the app's own, so this is not an integrity risk.
- **[Old pages after the deploy of this change]** → pages cached before this change keep their unversioned links. They are admin pages served `no-store` since #660, so the next page load renders versioned links.
