## MODIFIED Requirements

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
