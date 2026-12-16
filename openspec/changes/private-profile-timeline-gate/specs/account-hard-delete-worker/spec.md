## MODIFIED Requirements

### Requirement: Tombstoned authors' content surfaces in feeds rendered as "Akun Dihapus"

A tombstoned (hard-deleted) author's non-hidden, non-soft-deleted **posts** SHALL remain visible in the post-listing read surfaces — the Nearby and Global timelines and post detail — with the author identity rendered as the server-set placeholder (`display_name = 'Akun Dihapus'`, `username = deleted_user_…`; the identity join reads raw `users`, since `visible_posts` already excludes shadow-banned authors). The shadow-ban, post-soft-delete, bidirectional-block and private-profile predicates on those surfaces MUST continue to apply (`visible_posts` V28 is the view-level mechanism; the timeline + single-post identity join switches from `visible_users` to `users`). Following does not list them: the cascade deletes every follow of the account, and that feed shows only followed authors. Profile read, search, and active-user metrics are deliberately NOT relaxed — a tombstoned user stays a `404` profile, non-discoverable in search, and uncounted as active. **Reply lists and reply/like counters are out of this surfacing's scope (design D10):** a tombstoned replier's reply is RETAINED in the DB but filtered from the public reply list + `reply_count` by the unchanged `visible_users` contributor-filter, exactly as a shadow-banned replier is — account deletion changes neither.

**Deletion alone does not make a private account's posts public.** The tombstone keeps `private_profile_opt_in`, `subscription_status` and `privacy_flip_scheduled_at`, and the cascade deletes every `follows` row of the account. While those columns still make the author effectively private (`private-profile`), no viewer passes the follower exemption, so the posts are listed to nobody in Nearby and Global. Once the formula stops applying (the Premium ends and its 72-hour window passes), the posts surface anonymized to every signed-in viewer, like any other deleted account's.

#### Scenario: A tombstoned author's post appears in each feed surface, anonymized
- **WHEN** an author who is not effectively private and has a visible post is hard-deleted, and a viewer loads the **Nearby** and **Global** timelines that would include that post
- **THEN** on each surface the post is present with the author identity anonymized (`display_name = 'Akun Dihapus'`, `username = deleted_user_…`) — rendered uniformly server-side (post detail is covered by `single-post-read`)

#### Scenario: A tombstoned sender's chat messages still render for the peer
- **WHEN** the sender of 1:1 messages is hard-deleted
- **THEN** the peer's message list still returns those messages (the sender is not row-deleted; the message-list query has no author-`deleted_at` exclusion), rendered with the sender anonymized

#### Scenario: A tombstoned conversation partner shows as Akun Dihapus
- **WHEN** a viewer's conversation partner is hard-deleted
- **THEN** the conversation list still shows the conversation with the partner display name as "Akun Dihapus" (the partner-list `LEFT JOIN visible_users` resolves to NULL → existing `COALESCE(…, 'Akun Dihapus')` — `visible_users` is intentionally unchanged, so this works with no new code)

#### Scenario: A shadow-banned-then-deleted author stays hidden (shadow-ban dominates, view AND raw feeds)
- **WHEN** an author who is shadow-banned (`is_shadow_banned = TRUE`) is also hard-deleted, on both the view-backed (Following) and raw-`posts` (Nearby/Global) feeds
- **THEN** their posts remain EXCLUDED on every surface (the shadow-ban predicate dominates over the tombstone-surfacing rule; deletion does not un-hide shadow-banned content)

#### Scenario: Relaxing the author-deletion exclusion does not weaken viewer block suppression
- **WHEN** viewer V has blocked a (non-deleted) author A, and a separate tombstoned author T also has posts in the same feed
- **THEN** A's posts stay suppressed for V (the bidirectional `user_blocks` NOT-IN join is intact) AND T's posts surface anonymized — the V28 author-deletion relaxation did not drop the block predicate

#### Scenario: The shadow-ban self-visibility arm is unaffected by the relaxation
- **WHEN** a shadow-banned (NOT deleted) author loads their own Nearby/Global feed after V28
- **THEN** they still see their own posts (the `shadow-ban-feed-self-visibility` UNION self-arm is byte-identical post-relaxation)

#### Scenario: A tombstoned replier is excluded from reply_count, like a shadow-banned one
- **WHEN** a post has 3 replies, one authored by a user who is then hard-deleted
- **THEN** the reply ROW is retained (not deleted) but the public `reply_count` is `2` — the `visible_users` contributor-filter excludes the tombstoned replier exactly as it excludes a shadow-banned replier (design D10); account deletion does not change the counter

#### Scenario: A tombstoned author's profile is still 404
- **WHEN** a viewer calls `GET /api/v1/users/{deleted_id}` for a hard-deleted user
- **THEN** the response is `404 user_not_found` (`visible_users` is unchanged; docs/06 permits the 404 form)

#### Scenario: A tombstoned user is not discoverable in search
- **WHEN** a search query that would have matched the user's former handle/identity runs after the user is hard-deleted
- **THEN** the tombstoned user is NOT returned (search reads `visible_users`, which is unchanged and still excludes `deleted_at IS NOT NULL`)

#### Scenario: A tombstoned user is not counted as active
- **WHEN** an active-user metric (e.g. the operational dashboard DAU/MAU, which filters `deleted_at IS NULL`) is computed after the user is hard-deleted
- **THEN** the tombstoned user is NOT counted (they are gone for "active user" purposes)

#### Scenario: A deleted private account's posts stay out of Nearby and Global
- **GIVEN** an effectively private author with a visible post, whose account is then hard-deleted
- **WHEN** any other viewer, including a former follower, requests Nearby and Global
- **THEN** the post appears in neither response
