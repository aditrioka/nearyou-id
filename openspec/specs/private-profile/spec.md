# private-profile Specification

## Purpose

The user-facing side of the Premium private-profile perk: `PATCH` / `GET /api/v1/user/private-profile` — the sanctioned `@allow-privacy-write: user_settings` writer of `users.private_profile_opt_in` (the reserved Settings-flow entry on the privacy-flag-write lint allowlist) and the state read that seeds the mobile Settings "Profil privat" toggle. The write is permitted for any tier ("write-anytime + read-gated", mirroring `hide-distance`); effectiveness is governed by the canonical effective-private formula, which this capability references but does not alter. The write reaches live accounts only; for a deleted account the opt-in is the outcome the tombstone recorded. An opt-out additionally clears any pending `privacy_flip_scheduled_at` — the docs/03 "confirm switch public" action — so toggling public mid-grace takes effect immediately. Read-hiding is limited to listed follower-only gates: the shipped `premium-search` gate and, since `profile-post-tabs` (operator decision 2026-12-06), the other-user profile post list, the profile header location, and other authors' posts in the caller's liked list, since `guest-global-browse`, the guest feed, which leaves out every effectively private author because a guest follows nobody, and, since `private-profile-timeline-gate` (operator decision 2026-12-16), the signed-in Nearby and Global timelines, and, since `read-surface-visibility-alignment` (operator decision 2026-12-23), `likes.csv` in the data export. Following needs no gate, because it lists only followed authors. Profile identity and counts, post detail, chat and notifications stay unhidden.
## Requirements
### Requirement: PATCH /api/v1/user/private-profile writes the opt-in for the authenticated caller

The backend SHALL expose `PATCH /api/v1/user/private-profile` (Bearer JWT via `AUTH_PROVIDER_USER`) accepting a body `{"privateProfile": <boolean>}` and persisting it to the caller's `users.private_profile_opt_in`. A successful write SHALL return HTTP `200` echoing the stored value. Because `private_profile_opt_in` IS on the privacy-flag-write lint allowlist, the repository `UPDATE` SHALL carry the `// @allow-privacy-write: user_settings` annotation (the reserved Settings-flow writer named in `openspec/project.md` § Coding Conventions). The write SHALL be permitted for any caller regardless of `subscription_status` (the flag's *effect* is read-gated by the canonical effective-private formula; storing intent is harmless and mirrors how a downgraded user holds a stale `private_profile_opt_in = TRUE` — the `hide-distance` "write-anytime + read-gated" posture). The endpoint SHALL require a valid JWT and reject an unauthenticated request with `401`. The target user is the JWT principal (`principal.userId`) ONLY — the endpoint accepts NO user-id path or body parameter, so it has no IDOR surface — and it enforces the standard request-body transport cap (mirroring the `ConsentRoutes` / `HideDistanceRoutes` precedent). PII discipline: the handler SHALL log only the content-free event name (and, on failure, the exception class) — never the bearer token, the JWT `sub`, or the body.

#### Scenario: Enabling persists the opt-in
- **WHEN** an authenticated user sends `PATCH /api/v1/user/private-profile` with `{"privateProfile": true}`
- **THEN** the response is `200` AND the user's `private_profile_opt_in` is `TRUE`

#### Scenario: Disabling persists the opt-in
- **WHEN** an authenticated user whose `private_profile_opt_in` is `TRUE` sends `{"privateProfile": false}`
- **THEN** the response is `200` AND the user's `private_profile_opt_in` is `FALSE`

#### Scenario: Unauthenticated request is rejected
- **WHEN** `PATCH /api/v1/user/private-profile` is sent with no valid JWT
- **THEN** the response is `401` AND no `users` row is modified

#### Scenario: A Free user may store the opt-in (no read effect)
- **WHEN** a `free` user sends `{"privateProfile": true}`
- **THEN** the response is `200` AND `private_profile_opt_in` is `TRUE` AND (per the effectiveness requirement) the opt-in has no effect on any read surface while the user is `free`

#### Scenario: A malformed body is rejected
- **WHEN** an authenticated user sends a body with the `privateProfile` key missing or non-boolean
- **THEN** the response is `400` AND no `users` row is modified

#### Scenario: The write targets the JWT principal only (no IDOR)
- **WHEN** an authenticated user calls `PATCH /api/v1/user/private-profile`
- **THEN** the `UPDATE` targets the principal's own `users` row only AND the endpoint exposes no user-id path/body parameter that could target another user's row

### Requirement: Opting out switches the profile public immediately, clearing any pending privacy-flip

When the `PATCH` sets `private_profile_opt_in = FALSE`, the same single `UPDATE` SHALL ALSO set `privacy_flip_scheduled_at = NULL`. This realizes the "confirm switch public" action (`docs/03-UX-Design.md` § Downgrade flow privacy flip): a user inside the 72h privacy-flip grace window (downgraded, `private_profile_opt_in` still `TRUE`, `privacy_flip_scheduled_at` in the future) is effectively private via the grace short-circuit (`privacy_flip_scheduled_at > now()`), so clearing it is required for the opt-out to take effect — otherwise the toggle would be visibly broken during grace. An opt-IN write (`{"privateProfile": true}`) SHALL touch ONLY `private_profile_opt_in` (it MUST NOT set or clear `privacy_flip_scheduled_at`). The whole statement remains own-row (`WHERE id = :principal`) and is covered by the single `@allow-privacy-write: user_settings` annotation. This change does NOT modify `PrivacyFlipWorker` or the RevenueCat webhook.

#### Scenario: Opt-out during the grace window clears the scheduled flip
- **GIVEN** a user with `private_profile_opt_in = TRUE` AND `privacy_flip_scheduled_at` set to a future instant (mid-grace after a downgrade)
- **WHEN** they send `PATCH /api/v1/user/private-profile` with `{"privateProfile": false}`
- **THEN** the response is `200` AND `private_profile_opt_in` is `FALSE` AND `privacy_flip_scheduled_at` is `NULL` (so the effective-private formula resolves `FALSE` — the profile is public immediately)

#### Scenario: Opt-in does not touch the scheduled flip
- **GIVEN** a user with `privacy_flip_scheduled_at = NULL`
- **WHEN** they send `{"privateProfile": true}`
- **THEN** the response is `200` AND `private_profile_opt_in` is `TRUE` AND `privacy_flip_scheduled_at` remains `NULL` (the opt-in write writes only the opt-in column)

### Requirement: GET /api/v1/user/private-profile returns the toggle state for the Settings screen

The backend SHALL expose `GET /api/v1/user/private-profile` (Bearer JWT via `AUTH_PROVIDER_USER`) returning `{"privateProfile": <boolean>, "premium": <boolean>}` for the authenticated caller. `privateProfile` is the stored `users.private_profile_opt_in`; `premium` is whether the caller is **effectively Premium** (`subscription_status IN ('premium_active','premium_billing_retry')`, derived from the JWT principal with no extra read). The mobile Settings screen reads this on open to seed the toggle's checked state AND to decide interactive-toggle (Premium) vs Premium-upsell (Free). An unauthenticated request MUST be rejected with `401`.

#### Scenario: Returns the stored opt-in and premium status
- **WHEN** an authenticated `premium_active` user whose `private_profile_opt_in` is `TRUE` calls `GET /api/v1/user/private-profile`
- **THEN** the response is `200` with body `{"privateProfile": true, "premium": true}`

#### Scenario: Free caller reads premium=false regardless of the stored opt-in
- **WHEN** an authenticated `free` user (with any stored `private_profile_opt_in`) calls `GET /api/v1/user/private-profile`
- **THEN** the response is `200` AND `premium` is `false`

#### Scenario: Billing-retry caller reads premium=true
- **WHEN** an authenticated `premium_billing_retry` user calls `GET /api/v1/user/private-profile`
- **THEN** the response is `200` AND `premium` is `true` (billing-retry retains effective-Premium access)

#### Scenario: Unauthenticated read is rejected
- **WHEN** `GET /api/v1/user/private-profile` is called with no valid JWT
- **THEN** the response is `401`

### Requirement: Private-profile read-hiding is limited to the listed gates

This capability SHALL add ONLY the user-facing opt-in writer and the Settings toggle. The private-profile read effect SHALL be exactly:

- the shipped `premium-search` follower-only gate;
- the follower-only gate on the profile post surfaces added by `profile-post-tabs` (operator decision 2026-12-06):
  - the other-user profile post list (`GET /api/v1/users/{user_id}/posts` → `403 profile_private` for a non-follower, `profile-post-lists`);
  - the profile header location (`locationCity` omitted for a non-follower, `user-profile-read`);
  - other authors' posts in the caller's liked list (`GET /api/v1/user/liked-posts`);
- the guest feed (`GET /api/v1/guest/timeline/global`, `guest-global-feed`): a guest follows nobody, so posts by every effectively private author are excluded;
- the signed-in Nearby and Global timelines (`nearby-timeline`, `global-timeline`; operator decision 2026-12-16): posts by an effectively private author are listed only to the author and their followers;
- `likes.csv` in the data export (`account-data-export`; operator decision 2026-12-23): the rule of the caller's liked list.

The rule is one sentence for every list: **a private author's posts are listed only to the author and the people who follow them.** Following (`following-timeline`) carries no gate because it lists only followed authors.

Every gate uses the canonical effective-private formula, including the 72 h grace term. The `premium-search` gate gained that term in `profile-post-tabs`.

It SHALL NOT add private-profile read-hiding to any other surface. These SHALL be unchanged:

- the profile identity and raw counts (`user-profile-read`: identity, follower / following / post counts);
- the reads addressed by a post id the caller already holds: the single-post read, its edit history, its replies and its like count;
- the chat embedded-post card: sharing, the stored snapshot, and its live read;
- replies written by a private author under other people's posts;
- notification bodies, none of which carries another author's post.

Their continued non-hiding is intentional (declared per docs/12 §3), not a gap this change fills. A future change MAY MODIFY this requirement to broaden private-profile semantics further.

#### Scenario: Nearby and Global list a private author's posts only to followers
- **GIVEN** an effectively private author A with a visible post
- **WHEN** a non-follower V, a follower F and A each read the Nearby and Global timelines that would include the post
- **THEN** the post is absent for V AND present for F and for A

#### Scenario: Profile identity and counts are unaffected by the opt-in
- **WHEN** a non-follower V reads effectively private A via `GET /api/v1/users/{A}`
- **THEN** A's identity and raw follower, following and post counts are returned

#### Scenario: A post read by its id is not gated
- **GIVEN** an effectively private author A with a visible post P
- **WHEN** a non-follower V calls `GET /api/v1/posts/{P}`
- **THEN** the response is `200` with the post

#### Scenario: A guest never sees a private author's posts
- **GIVEN** an effectively private author A with a visible post that the signed-in Global timeline returns to a follower
- **WHEN** a guest reads `GET /api/v1/guest/timeline/global`
- **THEN** A's post is absent

#### Scenario: The profile post list gates non-followers
- **WHEN** a non-follower V lists effectively-private A's posts via `GET /api/v1/users/{A}/posts`, and a follower F does the same
- **THEN** V receives `403 profile_private` AND F receives `200` with A's visible posts

#### Scenario: No other new private-hiding field or endpoint is introduced
- **WHEN** this change ships
- **THEN** no read endpoint other than search, the profile post list, the profile-read `locationCity` field, the liked list, the guest feed, the Nearby and Global timelines, and `likes.csv` in the data export hides anything because of a private profile AND the self-only `is_private` projection in `user-profile-read` is unchanged

### Requirement: When an account is effectively private (canonical formula)

A user's private-profile preference SHALL be **effective** if and only if `private_profile_opt_in = TRUE AND (subscription_status IN ('premium_active','premium_billing_retry') OR deleted_at IS NOT NULL)`, OR the 72h privacy-flip grace short-circuit applies (`privacy_flip_scheduled_at IS NOT NULL AND privacy_flip_scheduled_at > now()`). This is the canonical effective-private formula (`docs/05-Implementation.md` § Effective private).

**A deleted account needs no subscription.** That is the `deleted_at` term. The deletion records in that column whether the account was effectively private at that moment (`account-hard-delete-worker`). No subscription event, timer, admin action or settings write SHALL change it afterwards.

- **Where it is implemented:** in `JdbcUserProfileReader` (the self `is_private` projection) and in every private read gate: the `premium-search` Premium private-profile gate, the profile post lists, header location and liked list (`profile-post-lists`, `user-profile-read`), the guest feed (`guest-global-feed`), the signed-in Nearby and Global timelines (`nearby-timeline`, `global-timeline`), and the likes in the data export (`account-data-export`).
- **Shared fragment:** the gates SHALL share one SQL fragment for the formula, so a gate cannot drift from it, as the search gate once did by dropping the grace term.
- **Scope of this capability:** it adds the user-facing writer that sets the opt-in. That write SHALL leave a deleted account's row unchanged.

**The window is held while a deletion is pending.** While the account has a pending deletion request, the 72-hour window SHALL NOT run out before the deletion does: its deadline is moved to 30 days after the planned deletion (`account-deletion`).

A live Free user with a stale `private_profile_opt_in = TRUE` is treated as NOT effectively private.

#### Scenario: Premium-active user with the opt-in is effective
- **WHEN** a user has `private_profile_opt_in = TRUE` AND `subscription_status = 'premium_active'`
- **THEN** the user's private-profile preference is effective

#### Scenario: Free user with a stale opt-in is not effective
- **WHEN** a live user has `private_profile_opt_in = TRUE` AND `subscription_status = 'free'` AND no future `privacy_flip_scheduled_at`
- **THEN** the user's private-profile preference is NOT effective

#### Scenario: The existing search gate is the read enforcement (unchanged)
- **WHEN** an effectively-private Premium author A's posts are searched by a viewer V who does NOT follow A
- **THEN** A's posts are excluded from V's search results (the shipped `premium-search` Premium private-profile gate). The other read gates are listed in § "Private-profile read-hiding is limited to the listed gates"

#### Scenario: Every gate honours the grace window
- **GIVEN** a Free author A whose `privacy_flip_scheduled_at` is in the future, a post P by A that viewer V liked, and V does not follow A
- **WHEN** V searches for P, lists A's profile posts, reads A's profile, lists V's own liked posts, and reads Nearby and Global
- **THEN** the search excludes P, the profile list answers `403 profile_private`, the profile read omits `locationCity`, AND the liked list, Nearby and Global exclude P

#### Scenario: A deleted account stays private without a subscription
- **GIVEN** a deleted account with `private_profile_opt_in = TRUE`, `subscription_status = 'free'` and no future `privacy_flip_scheduled_at`
- **WHEN** Nearby, Global or a viewer's liked list would include one of its posts
- **THEN** the account is effectively private AND the post is not listed

#### Scenario: A settings write that races the deletion changes nothing
- **GIVEN** an account that was effectively private when it was deleted
- **WHEN** an opt-out or opt-in write for that account reaches the database after the deletion
- **THEN** its `users` row is unchanged

#### Scenario: Only the known writers touch the opt-in
- **WHEN** the backend sources are scanned for writes to `private_profile_opt_in`
- **THEN** exactly the settings writer, the privacy-flip worker, the admin resolve and the hard-delete worker are found

