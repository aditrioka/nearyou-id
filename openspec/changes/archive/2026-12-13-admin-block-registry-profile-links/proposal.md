## Why

The Block Registry links each blocker and blocked username to the `/admin/users?q=<username>` lookup (issue #612, split from #279).

- That was deliberate when the registry shipped. The per-user profile page `GET /admin/users/{id}` was still in flight (PR #251), so the original change pointed at the shipped lookup to avoid coupling to unmerged work (`admin-block-registry` design D5). It named the re-point as a follow-up.
- The profile page has since shipped (`admin-user-management`, `AdminUserModerationRoute`). Any admin role may view it.
- A link by user id is also the correct target: a username can change, while the id cannot. The profile page shows the user's full moderation and username history, which is what a dispute review needs.

The spec pins the old target in a scenario ("the link SHALL NOT target `/admin/users/{id}`"), so the re-point is a spec change.

## What Changes

- **Block Registry deep-links.** The blocker and blocked usernames on `GET /admin/blocks` (full page and HTMX fragment) link to `/admin/users/{id}` with the user's id instead of `/admin/users?q=<username>`. The URLs are built in `AdminBlockRegistryRoute.toViewMap`. The template renders `row.blockerUrl` / `row.blockedUrl` and is unchanged.
- **Spec.** `admin-block-registry` MODIFIES two requirements:
  - "Authenticated GET /admin/blocks renders the block-pairs table": the deep-link scenario now targets the profile page by id, forbids the `?q=` lookup link, and requires each link to open that user's profile.
  - "Block relationships are surfaced for dispute-resolution context only": the one allowed cross-link is the profile page.
- **Docs.** `docs/07` § Block User Registry and the spec's Purpose name the profile page.

No migration, no new route, no new string, no mobile change. The profile route and its role access are unchanged.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-block-registry`: username deep-links target `/admin/users/{id}` (the per-user profile page) instead of the `/admin/users?q=` lookup.

## Impact

- **Backend:** `admin/routes/AdminBlockRegistryRoute.kt` (`toViewMap` URLs and KDoc).
- **Tests:** `AdminBlockRegistryRouteTest` 7.1a now asserts both profile links, the absence of any `?q=` link, and that following each link renders that user's profile.
- **Cross-layer (docs/12):** admin only. The mobile app never calls `/admin/*`.
