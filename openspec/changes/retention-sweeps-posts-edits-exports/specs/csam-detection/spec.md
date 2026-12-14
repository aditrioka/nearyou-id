## MODIFIED Requirements

### Requirement: `POST /internal/csam-webhook` executes the fixed-policy takedown

The backend SHALL expose `POST /internal/csam-webhook`. On a verified invocation carrying the matched image identifier (Cloudflare `image_id`/delivery URL) plus the match metadata (`image_hash`, optional `cf_match_id`, `ncmec_reference`), it SHALL execute a **fixed, non-configurable** takedown sequence in a single database transaction:

1. **Resolve** the offending uploader and the affected post from the matched image via the `image_uploads` ledger (`cf_image_id → uploader_user_id`).
2. **Tombstone the affected post.** Set `posts.deleted_at` so it leaves every `visible_*` view immediately, and write an audit row. A post already soft-deleted (for example by its author through `post-deletion`) SHALL still resolve as the affected post and SHALL keep its original `deleted_at`, so the archive metadata, the audit row and step 6 still name it, as long as the `scheduled-retention-cleanup` soft-deleted post purge has not yet removed it (30 days after `deleted_at`, unless under moderation). After the purge, no affected post resolves: `affected_post_id` is NULL and step 6 has no post to name. The uploader still resolves through the `image_uploads` ledger, which the purge leaves in place.
3. **Permanently ban the uploader with the CSAM origin.**
   - Read the uploader's prior state under a row lock.
   - Unless the uploader is already a CSAM-origin permanent ban (`is_banned = TRUE AND suspended_until IS NULL AND ban_origin = 'csam'`), set `users.is_banned = TRUE`, `suspended_until = NULL` (permanent), `banned_at = NOW()` and `ban_origin = 'csam'`, and increment `users.token_version` (invalidating live sessions).
   - This applies equally to a non-banned uploader, a suspended uploader (escalated to permanent), and an admin-origin permanent ban (re-stamped as CSAM-origin, a new action).
   - Supersede the uploader's `pending` appeal in the same transaction (`content-moderation-appeal` § "A new moderation action supersedes the pending appeal").
   - The `csam_takedown` audit row's `before_state` SHALL carry the uploader's true prior `is_banned` and `suspended_until`.
4. **Cascade-tombstone the uploader's other posts.** Set `deleted_at` on all of the uploader's remaining posts (abundance of caution).
5. **Archive** the match metadata into `csam_detection_archive` (plaintext essentials + AES-256-GCM `encrypted_metadata`), with `expires_at = created_at + 90 days` and `kominfo_reported_at = NULL` (pending).
6. **Enqueue admin awareness.** Insert a `moderation_queue` row with `trigger = 'csam_detected'` (the enum value reserved at V9; no schema change) for the affected post (`target_type = 'post'`, `target_id` = the affected post id), idempotent via the `(target_type, target_id, trigger)` UNIQUE (`ON CONFLICT DO NOTHING`).

The endpoint SHALL be **idempotent**. A re-trigger for an already-actioned image MUST NOT:
- create duplicate archive rows;
- re-ban an already CSAM-banned user destructively (no second `token_version` bump, no new `banned_at`, no supersede);
- error.

It converges on the same end state and returns success.

#### Scenario: Admin-trigger end-to-end takedown
- **WHEN** a verified `POST /internal/csam-webhook` (admin-manual path) supplies a matched `image_id` that resolves via `image_uploads` to uploader U and post P
- **THEN** P's `deleted_at` is set
- **AND** U is `is_banned = TRUE` with `suspended_until` NULL, `ban_origin = 'csam'`, a non-NULL `banned_at`, and `token_version` incremented
- **AND** all of U's other posts have `deleted_at` set
- **AND** one `csam_detection_archive` row is written with `source = 'admin_manual'`, `expires_at = created_at + 90 days`, `kominfo_reported_at = NULL`
- **AND** a `moderation_queue` row with `trigger = 'csam_detected'` exists AND audit rows are written

#### Scenario: Re-trigger is idempotent
- **WHEN** `POST /internal/csam-webhook` is invoked twice for the same matched image
- **THEN** the second invocation creates no second `csam_detection_archive` row (UNIQUE(image_hash))
- **AND** enqueues no duplicate `moderation_queue` row (the `(target_type, target_id, 'csam_detected')` UNIQUE / `ON CONFLICT DO NOTHING` collapses it)
- **AND** leaves the already-banned uploader banned with an unchanged `token_version` and `banned_at` (no destructive re-ban)
- **AND** returns success

#### Scenario: A suspended uploader is escalated to a permanent ban
- **GIVEN** uploader U is suspended (`is_banned = TRUE`, `suspended_until > NOW()`) and has a `pending` suspension appeal
- **WHEN** the takedown runs for U's image
- **THEN** U is `is_banned = TRUE` with `suspended_until IS NULL`, `ban_origin = 'csam'`, and `token_version` incremented
- **AND** U's pending appeal has `status = 'superseded'`
- **AND** the `csam_takedown` audit row's `before_state` records `is_banned = true` and U's prior `suspended_until`

#### Scenario: An admin-banned uploader is re-stamped with the CSAM origin
- **GIVEN** uploader U is permanently banned with `ban_origin = 'admin'`
- **WHEN** the takedown runs for U's image
- **THEN** U stays permanently banned with `ban_origin = 'csam'` and a new `banned_at`

#### Scenario: Matched image not resolvable in the ledger
- **WHEN** the matched `image_id` has no `image_uploads` row (already-cleaned or stale) AND the request still carries a valid `image_hash`
- **THEN** the handler still archives the match metadata (so the Kominfo record exists) AND returns success without throwing (the takedown steps that require an uploader are skipped, the archive is not)

#### Scenario: Malformed payload is rejected before any mutation
- **WHEN** a verified invocation supplies a body missing the required `image_hash`
- **THEN** the response status is `400` AND no post is tombstoned, no user is banned, and no archive row is written

#### Scenario: An image post its author already deleted still resolves as the affected post
- **GIVEN** A's post P carries image I AND A deleted P via `DELETE /api/v1/posts/{P}` at time T1
- **WHEN** the CSAM takedown runs for image I
- **THEN** the takedown's affected post is P AND P's `deleted_at` still equals T1
- **AND** exactly one `moderation_queue` row with `trigger = 'csam_detected'` targets P
- **AND** the `csam_takedown` audit row's `after_state.affected_post_id` is P

#### Scenario: A post the retention purge already removed resolves no affected post
- **GIVEN** A's post P carried image I AND the `scheduled-retention-cleanup` purge hard-deleted P AND I's `image_uploads` row remains
- **WHEN** the CSAM takedown runs for image I
- **THEN** no affected post resolves AND no `csam_detected` queue row is written for P
- **AND** the uploader A is still banned with the CSAM origin AND the match is archived
- **AND** the `csam_takedown` audit row's `after_state.affected_post_id` is null
