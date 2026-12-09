## RENAMED Requirements

- FROM: `### Requirement: Broader read-hiding is out of scope (deferred)`
- TO: `### Requirement: Private-profile read-hiding is limited to the listed gates`

## MODIFIED Requirements

### Requirement: private_profile_opt_in is effective only while the user is Premium (canonical formula, unchanged)

A user's private-profile preference SHALL be **effective** if and only if `private_profile_opt_in = TRUE AND subscription_status IN ('premium_active','premium_billing_retry')`, OR the 72h privacy-flip grace short-circuit applies (`privacy_flip_scheduled_at IS NOT NULL AND privacy_flip_scheduled_at > now()`). This is the canonical effective-private formula (`docs/05-Implementation.md` § Effective private).

- **Where it is implemented:** in `JdbcUserProfileReader` (the self `is_private` projection) and in every private read gate: the `premium-search` Premium private-profile gate, and the profile post lists, header location and liked list (`profile-post-lists`, `user-profile-read`).
- **Shared fragment:** the gates SHALL share one SQL fragment for the formula, so a gate cannot drift from it, as the search gate once did by dropping the grace term.
- **Scope of this capability:** it does NOT alter the formula; it adds the user-facing writer that sets the opt-in.

A Free user with a stale `private_profile_opt_in = TRUE` is treated as NOT effectively private.

#### Scenario: Premium-active user with the opt-in is effective
- **WHEN** a user has `private_profile_opt_in = TRUE` AND `subscription_status = 'premium_active'`
- **THEN** the user's private-profile preference is effective

#### Scenario: Free user with a stale opt-in is not effective
- **WHEN** a user has `private_profile_opt_in = TRUE` AND `subscription_status = 'free'` AND no future `privacy_flip_scheduled_at`
- **THEN** the user's private-profile preference is NOT effective

#### Scenario: The existing search gate is the read enforcement (unchanged)
- **WHEN** an effectively-private Premium author A's posts are searched by a viewer V who does NOT follow A
- **THEN** A's posts are excluded from V's search results (the shipped `premium-search` Premium private-profile gate). The other read gates are listed in § "Private-profile read-hiding is limited to the listed gates"

#### Scenario: Every gate honours the grace window
- **GIVEN** a Free author A whose `privacy_flip_scheduled_at` is in the future, a post P by A that viewer V liked, and V does not follow A
- **WHEN** V searches for P, lists A's profile posts, reads A's profile, and lists V's own liked posts
- **THEN** the search excludes P, the profile list answers `403 profile_private`, the profile read omits `locationCity`, AND the liked list excludes P

### Requirement: Private-profile read-hiding is limited to the listed gates

This capability SHALL add ONLY the user-facing opt-in writer and the Settings toggle. The private-profile read effect SHALL be exactly:

- the shipped `premium-search` follower-only gate;
- the follower-only gate on the profile post surfaces added by `profile-post-tabs` (operator decision 2026-12-06):
  - the other-user profile post list (`GET /api/v1/users/{user_id}/posts` → `403 profile_private` for a non-follower, `profile-post-lists`);
  - the profile header location (`locationCity` omitted for a non-follower, `user-profile-read`);
  - other authors' posts in the caller's liked list (`GET /api/v1/user/liked-posts`).

Every gate uses the canonical effective-private formula, including the 72 h grace term. The `premium-search` gate gains that term in this change: it previously omitted it, which `profile-post-tabs` fixed as a found-while divergence.

It SHALL NOT add private-profile read-hiding to any other surface. These SHALL be unchanged:

- the Nearby / Following / Global timelines;
- the profile identity and raw counts (`user-profile-read`: identity, follower / following / post counts);
- post-detail and the single-post read;
- the chat embedded-post card;
- notification bodies.

Their continued non-hiding is intentional (declared per docs/12 §3), not a gap this change fills. A future change MAY MODIFY this requirement to broaden private-profile semantics further.

#### Scenario: Timelines and profile identity are unaffected by the opt-in
- **WHEN** an effectively-private Premium user A's profile and posts are read via `GET /api/v1/users/{A}` and the Nearby/Following/Global timelines by a non-follower V
- **THEN** A's profile identity, raw follower/following/post counts, and timeline posts are returned exactly as before (no new private-hiding). The gated reads are `premium-search`, A's profile post list, A's profile header location, and A's posts in V's liked list.

#### Scenario: The profile post list gates non-followers
- **WHEN** a non-follower V lists effectively-private A's posts via `GET /api/v1/users/{A}/posts`, and a follower F does the same
- **THEN** V receives `403 profile_private` AND F receives `200` with A's visible posts

#### Scenario: No other new private-hiding field or endpoint is introduced
- **WHEN** this change ships
- **THEN** no read endpoint other than the profile post list, the profile-read `locationCity` field and the liked list gains a private-hiding behavior AND the self-only `is_private` projection in `user-profile-read` is unchanged
