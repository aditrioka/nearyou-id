## MODIFIED Requirements

### Requirement: Private-profile read-hiding is limited to the listed gates

This capability SHALL add ONLY the user-facing opt-in writer and the Settings toggle. The private-profile read effect SHALL be exactly:

- the shipped `premium-search` follower-only gate;
- the follower-only gate on the profile post surfaces added by `profile-post-tabs` (operator decision 2026-12-06):
  - the other-user profile post list (`GET /api/v1/users/{user_id}/posts` → `403 profile_private` for a non-follower, `profile-post-lists`);
  - the profile header location (`locationCity` omitted for a non-follower, `user-profile-read`);
  - other authors' posts in the caller's liked list (`GET /api/v1/user/liked-posts`);
- the guest feed (`GET /api/v1/guest/timeline/global`, `guest-global-feed`): a guest follows nobody, so posts by every effectively private author are excluded.

Every gate uses the canonical effective-private formula, including the 72 h grace term. The `premium-search` gate gains that term in this change: it previously omitted it, which `profile-post-tabs` fixed as a found-while divergence.

It SHALL NOT add private-profile read-hiding to any other surface. These SHALL be unchanged:

- the signed-in Nearby / Following / Global timelines;
- the profile identity and raw counts (`user-profile-read`: identity, follower / following / post counts);
- post-detail and the single-post read;
- the chat embedded-post card;
- notification bodies.

Their continued non-hiding is intentional (declared per docs/12 §3), not a gap this change fills. A future change MAY MODIFY this requirement to broaden private-profile semantics further.

#### Scenario: Timelines and profile identity are unaffected by the opt-in
- **WHEN** an effectively-private Premium user A's profile and posts are read via `GET /api/v1/users/{A}` and the Nearby/Following/Global timelines by a non-follower V
- **THEN** A's profile identity, raw follower/following/post counts, and timeline posts are returned exactly as before (no new private-hiding). The gated reads are `premium-search`, A's profile post list, A's profile header location, A's posts in V's liked list, and the guest feed.

#### Scenario: A guest never sees a private author's posts
- **GIVEN** an effectively private author A with a visible post that the signed-in Global timeline returns to a non-follower
- **WHEN** a guest reads `GET /api/v1/guest/timeline/global`
- **THEN** A's post is absent

#### Scenario: The profile post list gates non-followers
- **WHEN** a non-follower V lists effectively-private A's posts via `GET /api/v1/users/{A}/posts`, and a follower F does the same
- **THEN** V receives `403 profile_private` AND F receives `200` with A's visible posts

#### Scenario: No other new private-hiding field or endpoint is introduced
- **WHEN** this change ships
- **THEN** no read endpoint other than the profile post list, the profile-read `locationCity` field, the liked list and the guest feed gains a private-hiding behavior AND the self-only `is_private` projection in `user-profile-read` is unchanged
