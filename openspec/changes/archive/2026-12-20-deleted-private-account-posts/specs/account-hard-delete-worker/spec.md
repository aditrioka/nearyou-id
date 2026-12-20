## MODIFIED Requirements

### Requirement: Hard-delete tombstones the user row

For each due request, the worker SHALL, in one transaction, tombstone the user: set `users.deleted_at = NOW()` and **erase the PII set**. Because the shipped V2 schema makes some PII columns `NOT NULL` (and `date_of_birth` carries a `>= 18y` CHECK), erasure uses NULL for the nullable columns and a placeholder/sentinel for the `NOT NULL` ones (the canonical tombstone pattern — you cannot violate `NOT NULL`):
- NULL the nullable PII columns: `bio`, `google_id_hash`, `apple_id_hash`, `device_fingerprint_hash`, `email`.
- Set `display_name = 'Akun Dihapus'` (the `NOT NULL` real-name column → the canonical docs/06 placeholder; replacing the real name erases the PII AND makes every server-rendered surface show "Akun Dihapus" with no client logic).
- Set `date_of_birth` to a CHECK-satisfying sentinel `DATE '1900-01-01'` (the `NOT NULL` + `>= 18y` CHECK forbids NULL; the sentinel erases the real DOB).
- Reset the residual Apple-identity flag `apple_relay_email = FALSE` (part of the Apple cluster; `docs/06:325`'s list omits it but the shipped schema carries it).
- Rotate `invite_code_prefix` (`NOT NULL UNIQUE`, the HMAC invite code the user shared with third parties) to `'0' || left(gen_random_uuid()::text, 7)`: the leading `'0'` is outside the base32 alphabet live codes use, so it never collides with a live code, and a known code no longer links to the tombstone (issue #347). A rare tombstone-vs-tombstone collision fails the row's transaction, which stays due and retries with a fresh value next run.
- Deliberately RETAIN `analytics_consent` — the consent record is lawful-basis evidence (docs/06 § Account Deletion), and nothing processes it after the tombstone.
- Record the privacy outcome: set `private_profile_opt_in` to whether the account is effectively private at that moment (the canonical formula of `private-profile`, including the 72-hour window), and set `privacy_flip_scheduled_at = NULL`. The stored opt-in alone is not enough: a Free account can hold an old opt-in that has no effect, and such an account is public.
- Rename `username = 'deleted_user_' || left(id::text, 8)` (collision-free, widened as needed to preserve the `username` UNIQUE constraint).

The `username` (and `display_name`) UPDATE site MUST carry the `// @allow-username-write: deletion` allowlist annotation (the username-write lint invariant) and MUST stay within the 60-char `username` ceiling. The `private_profile_opt_in` write MUST carry `// @allow-privacy-write: deletion`. The user ROW is NOT row-deleted — it persists as a tombstone so retained content (posts/replies/chat) can anonymize against it.

#### Scenario: Tombstone erases the PII set
- **WHEN** the worker hard-deletes a user
- **THEN** afterward that `users` row has `deleted_at` set, `bio / google_id_hash / apple_id_hash / device_fingerprint_hash / email` all NULL, `display_name = 'Akun Dihapus'`, `date_of_birth = DATE '1900-01-01'`, `apple_relay_email = FALSE`, `username` matching `^deleted_user_[0-9a-f]{8,}$` (the `deleted_user_` prefix + a unique id-derived suffix), and `invite_code_prefix` matching `^0[0-9a-f]{7}$` (rotated off the shared code)

#### Scenario: A tombstoned user cannot sign back in to the same account
- **WHEN** the (nulled) `google_id_hash` / `apple_id_hash` are searched for at a later sign-in
- **THEN** no account resolves (the identity hashes are gone) — consistent with Account-Recovery-None-by-design; a fresh sign-in creates a brand-new account

#### Scenario: The tombstone records whether the account was private
- **WHEN** the worker hard-deletes an account with the opt-in on and `premium_active`, one with the opt-in on and `premium_billing_retry`, and a `free` one inside its 72-hour window
- **THEN** each row has `private_profile_opt_in = TRUE` AND `privacy_flip_scheduled_at IS NULL`

#### Scenario: The tombstone records a public account as public
- **WHEN** the worker hard-deletes an account without the opt-in, a `free` one with an old opt-in and no window, and a `free` one whose window is over
- **THEN** each row has `private_profile_opt_in = FALSE` AND `privacy_flip_scheduled_at IS NULL`

### Requirement: Tombstoned authors' content surfaces in feeds rendered as "Akun Dihapus"

A tombstoned (hard-deleted) author's non-hidden, non-soft-deleted **posts** SHALL remain visible in the post-listing read surfaces — the Nearby and Global timelines and post detail — with the author identity rendered as the server-set placeholder (`display_name = 'Akun Dihapus'`, `username = deleted_user_…`; the identity join reads raw `users`, since `visible_posts` already excludes shadow-banned authors). The shadow-ban, post-soft-delete and bidirectional-block predicates on those surfaces, and the private-profile gate on Nearby and Global, MUST continue to apply (`visible_posts` V28 is the view-level mechanism; the timeline + single-post identity join switches from `visible_users` to `users`). Following does not list them: the cascade deletes every follow of the account, and that feed shows only followed authors. Profile read, search, and active-user metrics are deliberately NOT relaxed — a tombstoned user stays a `404` profile, non-discoverable in search, and uncounted as active. **Reply lists and reply/like counters are out of this surfacing's scope (design D10):** a tombstoned replier's reply is RETAINED in the DB but filtered from the public reply list + `reply_count` by the unchanged `visible_users` contributor-filter, exactly as a shadow-banned replier is — account deletion changes neither.

**The posts of an account that was private when it was deleted stay hidden for good** (operator decision 2026-12-18, [#718](https://github.com/aditrioka/nearyou-id/issues/718)). The tombstone records that the account was effectively private, and the cascade deletes every `follows` row of the account. The private gate therefore lists these posts to nobody in Nearby, Global and the liked list, whatever happens to the subscription or the 72-hour window afterwards. Reads by a post id the caller already holds are not affected (`private-profile`). An account deleted before this rule shipped, with `private_profile_opt_in = TRUE` still stored, counts as private.

#### Scenario: A tombstoned author's post appears in each feed surface, anonymized
- **WHEN** an author who is not effectively private and has a visible post is hard-deleted, and a viewer loads the **Nearby** and **Global** timelines that would include that post
- **THEN** on each surface the post is present with the author identity anonymized (`display_name = 'Akun Dihapus'`, `username = deleted_user_…`) — rendered uniformly server-side (post detail is covered by `single-post-read`)

#### Scenario: A tombstoned sender's chat messages still render for the peer
- **WHEN** the sender of 1:1 messages is hard-deleted
- **THEN** the peer's message list still returns those messages (the sender is not row-deleted; the message-list query has no author-`deleted_at` exclusion), rendered with the sender anonymized

#### Scenario: A tombstoned conversation partner shows as Akun Dihapus
- **WHEN** a viewer's conversation partner is hard-deleted
- **THEN** the conversation list still shows the conversation with the partner display name as "Akun Dihapus" (the partner-list `LEFT JOIN visible_users` resolves to NULL → existing `COALESCE(…, 'Akun Dihapus')` — `visible_users` is intentionally unchanged, so this works with no new code)

#### Scenario: A shadow-banned-then-deleted author stays hidden (shadow-ban dominates)
- **WHEN** an author who is shadow-banned (`is_shadow_banned = TRUE`) is also hard-deleted, and another viewer loads Nearby and Global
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
- **GIVEN** an author who is effectively private through Premium, billing retry or the 72-hour window, with a visible post, whose account is then hard-deleted
- **WHEN** any other viewer, including a former follower, requests Nearby and Global
- **THEN** the post appears in neither response

#### Scenario: The Premium of a deleted private account ends later
- **GIVEN** a private Premium author with a visible post, whose account is hard-deleted
- **WHEN** an `EXPIRATION` event arrives for the account, more than 72 hours pass, and the privacy-flip worker runs
- **THEN** the post is still absent from Nearby, Global, the guest feed and the liked list of a viewer who liked it

#### Scenario: A private account is deleted inside its 72-hour window
- **GIVEN** a `free` author with the opt-in on, inside the 72-hour window, whose account is hard-deleted
- **WHEN** the time at which the window would have ended has passed
- **THEN** the author's posts are still absent from Nearby, Global, the guest feed and the liked list

#### Scenario: A renewal after the deletion changes nothing
- **GIVEN** a deleted account that was private
- **WHEN** a `RENEWAL` event and then another `EXPIRATION` event arrive for it
- **THEN** its posts are still absent from Nearby and Global

#### Scenario: An account deleted before this rule is covered
- **GIVEN** a deleted account with `private_profile_opt_in = TRUE`, `subscription_status = 'free'` and an elapsed or missing window, with a visible post
- **WHEN** a viewer requests Nearby and Global
- **THEN** the post appears in neither response

#### Scenario: A deleted private account's post still opens by its id
- **WHEN** a viewer who holds the id of a post by a deleted private account calls `GET /api/v1/posts/{id}`
- **THEN** the response is `200` with the author shown as "Akun Dihapus"

### Requirement: Hard-delete worker publishes the deletion log off-site

After its deletions are committed, every worker run, and every immediate deletion that tombstoned an account, SHALL write the `deletion_log` rows of the last 30 days as one new JSONL object under `deletion-log/<yyyy>/<MM>/<dd>/` in the configured object store, one line per row with exactly `id`, `user_id`, `executed_at`, `source` and `private`. `private` is the privacy outcome the tombstone recorded (`private_profile_opt_in` of the deleted row); a restored backup cannot work it out again (`database-backup`). Each write MUST use a key that has not been used before, so that the bucket can forbid overwriting. A run with nothing due MUST still publish when such rows exist, so that a copy that failed earlier is made up for. With no rows in the window it writes nothing.

Publishing MUST NOT affect the deletions: a store that fails, hangs (bounded by a timeout) or is not configured MUST NOT fail the run, change its result, or change the response to Apple's server-to-server call. A failure SHALL be logged with a count and an error class, and no user id.

#### Scenario: A hard delete reaches the off-site log
- **WHEN** the worker hard-deletes a user
- **THEN** one new object under `deletion-log/` holds that deletion's row with the values stored in the table

#### Scenario: A failed copy is repaired by the next run
- **WHEN** the object store rejects the write AND the worker runs again later with nothing due
- **THEN** the first run still reports its deletion AND the second run writes an object that contains it

#### Scenario: The object store hangs
- **WHEN** the write does not return
- **THEN** the run ends after the timeout with the user tombstoned

#### Scenario: The object store is not configured
- **WHEN** no object store is configured
- **THEN** nothing is written AND the deletion succeeds

#### Scenario: An immediate deletion is published too
- **WHEN** an Apple account-deleted event tombstones a user
- **THEN** the off-site log receives that deletion without waiting for the daily run

#### Scenario: Old entries are not repeated forever
- **WHEN** a `deletion_log` row is older than 30 days
- **THEN** later runs do not include it

#### Scenario: The log says whether the account was private
- **WHEN** the worker hard-deletes an effectively private account, its Premium ends, and the worker runs again
- **THEN** the account's line has `"private": true` in both objects
