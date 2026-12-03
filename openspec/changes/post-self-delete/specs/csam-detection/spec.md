## MODIFIED Requirements

### Requirement: `POST /internal/csam-webhook` executes the fixed-policy takedown

The backend SHALL expose `POST /internal/csam-webhook` which, on a verified invocation carrying the matched image identifier (Cloudflare `image_id`/delivery URL) plus the match metadata (`image_hash`, optional `cf_match_id`, `ncmec_reference`), SHALL execute a **fixed, non-configurable** takedown sequence in a single database transaction:

1. **Resolve** the offending uploader and the affected post from the matched image via the `image_uploads` ledger (`cf_image_id → uploader_user_id`).
2. **Tombstone the affected post** — set `posts.deleted_at` so it leaves every `visible_*` view immediately, and write an audit row. A post already soft-deleted (for example by its author through `post-deletion`) SHALL still resolve as the affected post and SHALL keep its original `deleted_at`, so the archive metadata, the audit row and step 6 still name it.
3. **Permanently ban the uploader** — set `users.is_banned = TRUE`, leave `suspended_until` NULL (permanent), and increment `users.token_version` (invalidating live sessions).
4. **Cascade-tombstone the uploader's other posts** — set `deleted_at` on all of the uploader's remaining posts (abundance of caution).
5. **Archive** the match metadata into `csam_detection_archive` (plaintext essentials + AES-256-GCM `encrypted_metadata`), with `expires_at = created_at + 90 days` and `kominfo_reported_at = NULL` (pending).
6. **Enqueue admin awareness** — insert a `moderation_queue` row with `trigger = 'csam_detected'` (the enum value reserved at V9; no schema change) for the affected post (`target_type = 'post'`, `target_id` = the affected post id), idempotent via the `(target_type, target_id, trigger)` UNIQUE (`ON CONFLICT DO NOTHING`).

The endpoint SHALL be **idempotent**: a re-trigger for an already-actioned image MUST NOT create duplicate archive rows, re-ban an already-banned user destructively, or error — it converges on the same end state and returns success.

#### Scenario: Admin-trigger end-to-end takedown
- **WHEN** a verified `POST /internal/csam-webhook` (admin-manual path) supplies a matched `image_id` that resolves via `image_uploads` to uploader U and post P
- **THEN** P's `deleted_at` is set AND U is `is_banned = TRUE` with `suspended_until` NULL and `token_version` incremented AND all of U's other posts have `deleted_at` set AND one `csam_detection_archive` row is written with `source = 'admin_manual'`, `expires_at = created_at + 90 days`, `kominfo_reported_at = NULL` AND a `moderation_queue` row with `trigger = 'csam_detected'` exists AND audit rows are written

#### Scenario: Re-trigger is idempotent
- **WHEN** `POST /internal/csam-webhook` is invoked twice for the same matched image
- **THEN** the second invocation creates no second `csam_detection_archive` row (UNIQUE(image_hash)), enqueues no duplicate `moderation_queue` row (the `(target_type, target_id, 'csam_detected')` UNIQUE / `ON CONFLICT DO NOTHING` collapses it), leaves the already-banned uploader banned (no destructive re-ban), and returns success

#### Scenario: Matched image not resolvable in the ledger
- **WHEN** the matched `image_id` has no `image_uploads` row (already-cleaned or stale) AND the request still carries a valid `image_hash`
- **THEN** the handler still archives the match metadata (so the Kominfo record exists) AND returns success without throwing (the takedown steps that require an uploader are skipped, the archive is not)

#### Scenario: Malformed payload is rejected before any mutation
- **WHEN** a verified invocation supplies a body missing the required `image_hash`
- **THEN** the response status is `400` AND no post is tombstoned, no user is banned, and no archive row is written

#### Scenario: An image post its author already deleted still resolves as the affected post
- **GIVEN** A's post P carries image I AND A deleted P via `DELETE /api/v1/posts/{P}` at time T1
- **WHEN** the CSAM takedown runs for image I
- **THEN** the takedown's affected post is P AND P's `deleted_at` still equals T1 AND exactly one `moderation_queue` row with `trigger = 'csam_detected'` targets P AND the `csam_takedown` audit row's `after_state.affected_post_id` is P
