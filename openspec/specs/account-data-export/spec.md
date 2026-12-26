# account-data-export Specification

## Purpose
The account-data-export capability provides the UU-PDP right to data portability: a user requests a copy of all their own personal data and receives it as a time-limited (24h) signed download link in the app, announced by an in-app notification, within a 7-day SLA. `POST` / `GET /api/v1/account/export` enqueue (idempotent — one active request per user, structurally enforced by a partial-UNIQUE index) and read status; an OIDC-authed worker (`/internal/data-export-worker`, Cloud Scheduler) optimistically claims pending requests, gathers the canonical Data Export Scope Matrix (`06-Security-Privacy.md` §350 — own-data only, peer ids keyed-HMAC-hashed per export owner, shadow-ban excluded for stealth), serializes a JSON+CSV ZIP, uploads it to object storage, then delivers via the shipped `data_export_ready` notification (the durable channel) plus a best-effort Resend email, which is skipped while the server stores no email address for a user (`reason=no_email`). The `data_export_requests` table (V30) backs the request lifecycle (`pending → processing → ready → expired|failed`). This is the producer half of the account-data-rights surface; erasure ships in `account-deletion` + `account-hard-delete-worker`. The admin Data Export Queue (operator monitoring + manual re-trigger) shipped separately as the `admin-data-export-queue` capability; the mobile Settings entry ("Unduh Data Saya") is owned by `mobile-settings` (shipped in `mobile-data-export-entry`). The moderation-actions category is an allowlist of enforcement actions, including report-queue enforcement under the direct-action labels. The chat category follows the chat data plane: a redacted message is exported empty with a `redacted` marker, and a currently shadow-banned peer's messages are withheld from the recipient. The follow list, the likes and the notifications show what their in-app lists show (every like on the user's own posts stays as well), while the block list keeps every block the user made, as the app does. The user's own chat read state is included, the receipt cursor (`receipt_read_at`, `chat-read-receipts`) as well, and the other participant's never is.
## Requirements
### Requirement: data_export_requests schema

Migration `V30__data_export_requests.sql` SHALL create the `data_export_requests` table and its three indexes (the migration number MAY be renumbered above V28 at rebase if a concurrent change lands first):

```sql
CREATE TABLE data_export_requests (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status VARCHAR(16) NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending','processing','ready','expired','failed')),
    requested_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    r2_object_key TEXT,
    download_expires_at TIMESTAMPTZ,
    attempt_count INT NOT NULL DEFAULT 0,
    error TEXT
);

CREATE INDEX data_export_requests_pending_idx ON data_export_requests(requested_at)
    WHERE status = 'pending';

CREATE UNIQUE INDEX data_export_requests_one_active_idx ON data_export_requests(user_id)
    WHERE status IN ('pending','processing');

CREATE INDEX data_export_requests_user_recent_idx ON data_export_requests(user_id, requested_at DESC);
```

Both partial-index `WHERE` clauses MUST be `NOW()`-free (the partial-index lint invariant). This change adds **no** migration to the `notifications` table — the `data_export_ready` type already ships in the V10 catalog.

#### Scenario: Table and indexes exist after migration
- **WHEN** the migration set is applied and `data_export_requests` is inspected via `information_schema`
- **THEN** the table exists with columns `id, user_id, status, requested_at, started_at, completed_at, r2_object_key, download_expires_at, attempt_count, error` AND the three indexes `data_export_requests_pending_idx`, `data_export_requests_one_active_idx`, `data_export_requests_user_recent_idx` exist

#### Scenario: status CHECK rejects an unknown value
- **WHEN** an `INSERT INTO data_export_requests (user_id, status) VALUES (..., 'queued')` is attempted
- **THEN** the database rejects it with a CHECK-constraint violation

#### Scenario: one-active partial unique index forbids a second active row per user
- **WHEN** a user already has a row with `status = 'pending'` and a second `INSERT` with `status = 'pending'` is attempted for the same user
- **THEN** the database rejects the second insert with a unique-violation on `data_export_requests_one_active_idx`

#### Scenario: a non-active row does not block a new request
- **WHEN** a user's only prior row has `status = 'ready'` (or `'expired'`/`'failed'`) and a new `status = 'pending'` row is inserted for that user
- **THEN** the insert succeeds (the partial unique index covers only `pending`/`processing`)

#### Scenario: Partial-index predicates are NOW()-free
- **WHEN** the `CREATE INDEX` statements for `data_export_requests_pending_idx` and `data_export_requests_one_active_idx` are read
- **THEN** neither `WHERE` clause contains `NOW()` (only `status`-predicate expressions), so Postgres accepts them as immutable partial indexes

### Requirement: User can request a personal-data export (idempotent, one active per user)

An authenticated endpoint `POST /api/v1/account/export` (Bearer JWT) SHALL enqueue a data export by inserting a `data_export_requests` row for the calling user with `status = 'pending'`, responding `202` with the request id + status. The operation MUST be **idempotent / single-active**: when the caller already has a row in `status IN ('pending','processing')`, the endpoint MUST NOT create a second row and MUST return the existing request (its id + status), relying on the `data_export_requests_one_active_idx` unique index as the structural guard (a unique-violation is caught and mapped to "return existing"). A caller whose prior requests are all `ready`/`expired`/`failed` MAY create a new request. An unauthenticated request MUST return `401`. Export is keyed strictly on the authenticated `user_id` — a caller can only ever enqueue an export of **their own** data.

#### Scenario: First request enqueues a pending export
- **WHEN** an authenticated user with no active request calls `POST /api/v1/account/export`
- **THEN** the response is `202` with the new request id and `status = 'pending'` AND exactly one `data_export_requests` row exists for that user in an active status

#### Scenario: Re-request while one is active returns the existing request
- **WHEN** a user who already has a `pending` (or `processing`) request calls the endpoint again
- **THEN** no second row is inserted AND the response returns the existing request's id and status

#### Scenario: Re-request after delivery creates a fresh export
- **WHEN** a user whose only prior request is `ready` (or `expired`/`failed`) calls `POST /api/v1/account/export`
- **THEN** a NEW `pending` row is inserted and returned

#### Scenario: Unauthenticated request rejected
- **WHEN** a caller without a valid Bearer JWT calls `POST /api/v1/account/export`
- **THEN** the response is `401` and no row is written

### Requirement: Export status is readable so the client can show progress and the download deadline

An authenticated read `GET /api/v1/account/export` SHALL report the caller's latest export request: its `status` and, when `status = 'ready'`, the `download_expires_at` deadline (and a way to obtain the current signed download URL). When the caller has never requested an export it MUST report a no-export state. It MUST NOT leak any other user's export state or expose another user's `r2_object_key` / signed URL.

#### Scenario: Status reflects a pending export
- **WHEN** a user with a `pending`/`processing` request reads the export status
- **THEN** the response indicates an in-progress export with the matching status

#### Scenario: Status reflects a ready export with its deadline
- **WHEN** a user whose latest request is `ready` reads the export status
- **THEN** the response indicates `ready` with the matching `download_expires_at`

#### Scenario: Status when nothing was requested
- **WHEN** a user who never requested an export reads the status
- **THEN** the response indicates no export

#### Scenario: No cross-user leak
- **WHEN** user A reads the export status
- **THEN** the response reflects only A's request and never another user's status, object key, or URL

### Requirement: The export worker packages and delivers the export

An OIDC-authed internal endpoint `POST /internal/data-export-worker` (verified per `internal-endpoint-auth`, invoked by Cloud Scheduler) SHALL process pending exports. For each claimed request the worker SHALL: optimistically claim the row (`UPDATE … SET status='processing', started_at=NOW() WHERE id=? AND status='pending'`, proceeding only if a row was affected — so concurrent invocations never double-process); gather the caller's data per the scope matrix; serialize it to a single archive (ZIP of JSON + CSV files per the scope-matrix Format column + a manifest + a Bahasa-Indonesia README); upload the archive to object storage; obtain a signed GET URL with a 24-hour TTL; set `status='ready'`, `r2_object_key`, `completed_at=NOW()`, `download_expires_at=NOW()+INTERVAL '24 hours'`; emit the `data_export_ready` notification (the **durable** delivery channel); and **then** send the best-effort Resend email. A request whose gather or upload cannot complete after retries MUST be set to `status='failed'` with a non-PII `error` and `attempt_count` incremented, never crashing the worker and never leaving a partial `ready`. Because the in-app notification is the durable delivery, a Resend failure on an **already-`ready`** export does NOT revert it to `failed` (the notification already carries the signed URL) — the email failure is logged (no PII) and independently retryable. An invalid/absent OIDC token MUST be rejected per `internal-endpoint-auth` (no processing). One invocation SHALL process at most `DataExportWorker.MAX_EXPORTS_PER_RUN` (5) requests, oldest `requested_at` first (claim-race skips do not count); the remainder stays `pending` for the next scheduled run and is reported as `remaining` in the run's response and log (no silent truncation).

#### Scenario: Worker rejects an unauthenticated invocation
- **WHEN** `POST /internal/data-export-worker` is called without a valid Google-OIDC bearer token
- **THEN** the request is rejected (`401`/`403`) and no export is processed

#### Scenario: Pending export is processed end-to-end
- **WHEN** the worker runs with one `pending` request whose object storage + email are configured and whose user has a stored email address
- **THEN** the request ends `status='ready'` with a non-null `r2_object_key` and `download_expires_at ≈ NOW()+24h`, a `data_export_ready` notification row exists for the user, and one delivery email was sent

#### Scenario: Concurrent invocations do not double-process
- **WHEN** two worker invocations run against the same single `pending` request
- **THEN** exactly one claims it (transitions it to `processing`) and produces exactly one archive/notification/email; the other claims nothing for that row

#### Scenario: Fail-soft when object storage is unavailable (nothing delivered)
- **WHEN** the worker processes a request while object storage is unconfigured/erroring after retries (Resend may be healthy)
- **THEN** the request is set to `status='failed'` with a non-PII `error` and `attempt_count` incremented, the worker does not crash, and NO `ready` state, signed URL, notification, or email is produced

#### Scenario: Email failure after a ready export does not break delivery
- **WHEN** the archive uploads successfully, the export is set `ready`, and the `data_export_ready` notification is emitted, but the subsequent Resend email fails after retries (e.g. Resend unconfigured while R2 is healthy)
- **THEN** the export REMAINS `ready` (the in-app notification is the durable channel carrying the signed URL), the email failure is logged without PII and is independently retryable, and the request is NOT reverted to `failed`

#### Scenario: A run processes at most the per-run cap, oldest first
- **WHEN** the worker runs with `MAX_EXPORTS_PER_RUN + 1` `pending` requests
- **THEN** the oldest `MAX_EXPORTS_PER_RUN` (by `requested_at`) are processed, the newest stays `pending` and is reported as `remaining = 1`, and the next run processes it

### Requirement: Export scope matrix matches the canonical Data Export Scope Matrix

The export archive — a ZIP of **JSON + CSV** files per the canonical Format column — SHALL include exactly the categories marked **Included** in `docs/06-Security-Privacy.md` § Data Export Scope Matrix (the canonical authority for this contract) and SHALL exclude those marked out of scope.

**Included** (the requester's own data): user profile (name/bio/username, current state — JSON); username change history (own — CSV: old + new + changed_at); date of birth (JSON); hashed Google/Apple ID (JSON, self-reference); analytics-consent history (JSON); posts active (CSV — incl. the user's own `actual_location`, `city_name`, timestamp); posts soft-deleted in grace (CSV, marked `deleted_at`); post edit history (own — CSV, all versions); likes given (CSV — the likes the in-app liked list shows, plus every like on the requester's own posts, see "Likes export mirrors the in-app liked list"); replies given (CSV); follow list (CSV, peer id hashed — only the relationships the in-app follow lists show, see "Follow list export mirrors the in-app follow lists"); block list (CSV, blocked id hashed — every block the requester made, see "Block list export keeps every block the requester made"); chat messages **sent and received** (CSV: conversation_id + content + timestamp + **peer_id hashed** + `redacted` marker — an admin-redacted message is masked and a shadow-banned peer's messages are withheld, see "Chat export applies the chat data plane redaction and shadow-ban rules"); **own** chat read state (CSV: conversation_id + last_read_at, see "Chat read state export carries only the requester's own read state"); reports submitted by the user (CSV: target hashed + reason + timestamp); notifications received (CSV: type + target + timestamp + read state — the rows the in-app notification list shows, see "Notifications export mirrors the in-app notification list"); moderation actions applied to the user (CSV: action_type + timestamp, admin_id omitted — an allowlist of enforcement actions incl. report-queue enforcement, see "Moderation actions are an enforcement allowlist that includes report-queue enforcement"); session history (CSV: fingerprint, IP — 90-day window only); premium subscription history (CSV: tier + start/end + source paid|referral).

**Excluded** (MUST NOT appear): reports received about the user (affects third parties), attestation verdicts, admin audit log about the user, CSAM detection archive, `rejected_identifiers` hash, another participant's chat read state, the `users.is_shadow_banned` column itself, and — overriding the "moderation actions applied" inclusion — any **shadow-ban** status or shadow-ban moderation entry, including the lift of a shadow ban (the shadow-ban stealth invariant wins: the export MUST NOT reveal that the user is or was shadow-banned).

Every included peer reference (follow / block / chat / report target) MUST be a **server-keyed HMAC** — `HMAC-SHA256(export-peer-hash-secret, "<requester_id>:<peer_id>")`, the secret resolved via the bare-slot `secrets.resolve("export-peer-hash-secret")` (the invite-code-HMAC precedent; the deploy binds the env-namespaced slot) — NOT a bare digest of the raw id. A bare `SHA256(uuid)` is brute-forceable over enumerable user ids AND identical across every user's export, which would let two colluding users confirm a shared counterparty; the secret key makes peer references non-reversible, and the requester id in the input makes them non-correlatable across exports, so no other user's identity is exposed. Within one export a peer SHALL have the same hash in every file, so the follow, block, chat and report files link up.

Scope-matrix reads are own-content raw reads — they intentionally read the user's real data, including the user's own `actual_location` (NOT the HMAC-fuzzed `display_location`) and the user's own block list — so the repository sites carry the own-content allowlist annotations: `@AllowRawPostsRead`, `@AllowMissingBlockJoin`, and **`@AllowActualLocationRead`** for the own-`actual_location` read (the specific token `CoordinateJitterRule` requires to exempt a non-admin `actual_location` read — naming only the first two would fail the detekt lane). Besides the chat messages, three reads carry the visibility rule of their in-app list instead of a plain own-row read: the follow list (`visible_users`), the likes (`visible_posts`) and the notifications (the shared chat visibility rule).

#### Scenario: Archive contains the canonical Included categories
- **WHEN** a user's export archive is produced
- **THEN** it contains files for profile, username-change history, DOB, hashed Google/Apple ID, analytics-consent history, posts (active + soft-deleted-in-grace), post edit history, likes given, replies given, follow list, block list, chat messages, own chat read state, reports submitted, notifications received, moderation actions applied, session history, and subscription history

#### Scenario: Chat export includes sent and received with the peer hashed
- **WHEN** a user who participated in a conversation requests an export
- **THEN** the chat file contains the user's sent AND received messages for that conversation with `conversation_id`, content, timestamp, and the peer's id as a one-way **hash** (never the peer's raw id or username)

#### Scenario: Posts export the user's own actual location
- **WHEN** the posts file in a user's archive is inspected
- **THEN** it carries the user's own `actual_location` + `city_name` (own-data; NOT the fuzzed `display_location`)

#### Scenario: Out-of-scope categories are excluded
- **WHEN** a user's archive is inspected
- **THEN** it contains no reports-received-about-the-user, no attestation verdicts, no admin audit log, no CSAM archive, and no `rejected_identifiers` hash

#### Scenario: Shadow-ban stealth is preserved
- **WHEN** a shadow-banned user requests and receives an export
- **THEN** no file reveals the shadow-ban — the moderation-actions file omits any shadow-ban entry (queue `shadow_ban_author`, direct `user_shadow_banned`, and a later `user_shadow_unbanned`) AND the profile file omits the `is_shadow_banned` column (the stealth invariant overrides the "moderation actions applied" inclusion)

#### Scenario: No other user's personal data leaks into the archive
- **WHEN** user A's export is produced while user B also has data
- **THEN** no raw identifier or content of B appears (peer references are hashed; only A's own messages within A's own conversations are present)

#### Scenario: Peer ids are keyed-HMAC hashed, not bare digests
- **WHEN** the follow / block / chat / report peer references in the archive are inspected
- **THEN** each is a keyed HMAC (`HMAC-SHA256(export-peer-hash-secret, "<requester_id>:<peer_id>")`) — never a raw id and never a bare `SHA256` of the id — so it is neither reversible by id-enumeration nor identical to the same peer's hash in another user's export

#### Scenario: A peer hash links files of one export but not two exports
- **GIVEN** two users who each follow `P`, block `Q`, and have chatted with and reported both
- **WHEN** both users' exports are gathered
- **THEN** within each export `P` and `Q` each have one hash across the follow, block, chat and report files AND `P`'s and `Q`'s hashes differ between the two exports

### Requirement: Delivery reuses the shipped data_export_ready notification (no notifications migration)

The worker SHALL emit the export-ready notification via the existing `data_export_ready` type (V10 catalog) with `body_data = {signed_url, expires_at}` and NULL `target_type`/`target_id` — it MUST NOT introduce a new notification type and MUST NOT duplicate any id inside `body_data` (per the docs/05 §Notifications canonical rule). This change adds no migration to the `notifications` CHECK.

#### Scenario: Notification row has the canonical shape
- **WHEN** an export becomes `ready`
- **THEN** a `notifications` row is written with `type = 'data_export_ready'`, `body_data` carrying `signed_url` and `expires_at`, and NULL `target_type`/`target_id`

#### Scenario: No notifications schema change
- **WHEN** the change's migrations are reviewed
- **THEN** none alters the `notifications` `type` CHECK (the `data_export_ready` value already exists)

### Requirement: The download link is time-limited and the request expires

The signed download URL SHALL be valid for 24 hours; `download_expires_at` records the deadline. Once `download_expires_at` has passed, the export's effective status SHALL be reported as `expired` and the status read MUST NOT hand out a fresh URL for that request — the user must request a new export. While the request is still `ready`, the status read SHALL presign its fresh URL for `min(24 hours, download_expires_at − now)`, so no URL it hands out outlives the download window. With less than one second left, it SHALL return no URL. The export object SHALL be removed after the download window by the `scheduled-retention-cleanup` worker ("Scheduled expired export-archive removal"): the worker deletes the object, then persists `status = 'expired'` and clears `r2_object_key`. An expired or leaked URL therefore resolves to nothing, and no object-storage lifecycle rule is required. A `failed` row never reaches that sweep, so when the export worker has attempted to store an archive for a request it then marks `failed` (the upload, the presign or the `ready` update fails), it SHALL delete that key at once, best effort: an upload that errors may still have stored the object, and deleting a key that was never stored is harmless.

#### Scenario: Ready export carries a 24h deadline
- **WHEN** an export transitions to `ready`
- **THEN** `download_expires_at ≈ NOW() + 24 hours`

#### Scenario: Past-deadline export reads as expired
- **WHEN** a user reads the status of a `ready` request whose `download_expires_at` is in the past
- **THEN** the response reports `expired` and does not return a fresh durable download URL

#### Scenario: The status read's URL never outlives the window
- **GIVEN** a `ready` request whose `download_expires_at` is two hours ahead
- **WHEN** the user reads its status
- **THEN** the URL is presigned with a TTL of at most two hours

#### Scenario: A removed archive reads as expired with no URL
- **GIVEN** a request the retention worker already marked `expired` with `r2_object_key IS NULL`
- **WHEN** the user reads its status
- **THEN** the response reports `expired` with no download URL AND no presign is attempted

#### Scenario: An archive stored for a request that then fails is deleted
- **GIVEN** a `pending` export request
- **WHEN** the worker stores its archive but presigning the URL fails
- **THEN** the request is `failed` AND the stored archive has been deleted

#### Scenario: An upload that errors still has its key deleted
- **GIVEN** a `pending` export request
- **WHEN** the worker's upload of the archive errors
- **THEN** the request is `failed` AND a delete was issued for the archive's key

### Requirement: Session-history export is sourced from login_events with the IP included

The "session history" category of the personal-data export (the canonical Data Export Scope Matrix row "Session history (fingerprint, IP) — 90-day window only") SHALL be sourced from `login_events`, emitting — for each of the requester's own `login_events` rows whose `occurred_at` is within the last 90 days — a CSV record carrying `occurred_at`, `event_type`, `device_fingerprint_hash`, `ip`, and `ip_subnet_24`. This supersedes the prior best-effort emission (the `refresh_tokens`-sourced rows that omitted IP because that schema carried no IP column): the IP and /24 subnet are now included, fully satisfying the matrix row. The session-history read is the requester's own keyed read of their own login history (no peer references, so no peer-hashing applies); it carries the own-content lint annotations consistent with the other own-data export reads.

#### Scenario: Session-history export includes the IP from login_events
- **WHEN** a user with login history requests an export
- **THEN** the session-history CSV is sourced from `login_events` AND each row carries `occurred_at`, `event_type`, `device_fingerprint_hash`, `ip`, and `ip_subnet_24` for the user's own sessions (the IP is now present, no longer omitted)

#### Scenario: Session-history export is bounded to the 90-day window
- **WHEN** a user whose login history still contains rows older than 90 days (not yet purged) requests an export
- **THEN** only `login_events` rows within the last 90 days appear in the session-history CSV (matching the matrix's "90-day window only")

### Requirement: The mobile Settings data-export entry is owned by mobile-settings

The `account-data-export` capability is the user-facing export **producer** only — it SHALL ship the `POST` / `GET /api/v1/account/export` endpoints and SHALL add **no** Compose/mobile UI. The mobile "Unduh Data Saya" Settings row + confirm dialog + status banner SHALL be owned by the `mobile-settings` capability and ship in the `mobile-data-export-entry` change (no longer deferred); the mobile entry MUST drive the export entirely through these shipped endpoints with no further backend change for the happy path.

#### Scenario: account-data-export adds no mobile UI

- **WHEN** the modules touched by the `account-data-export` change are enumerated
- **THEN** `:mobile:app` is not modified (this capability is backend + `:infra:*` only); the mobile entry lives in `mobile-settings`

#### Scenario: The mobile entry drives the export through the shipped endpoints

- **WHEN** the mobile "Unduh Data Saya" Settings entry runs
- **THEN** it drives the export entirely through the shipped `POST` / `GET /api/v1/account/export` endpoints (no further backend change required for the happy path), and the previously-tracking `follow-up` issue is closed by the `mobile-data-export-entry` change

### Requirement: Worker exposes a reusable single-request processing seam

The data-export worker SHALL expose a **single-request processing seam** that drives one identified `data_export_requests` row through the **same** pipeline as the batch run — claim (`pending → processing`, affected-rows guard) → gather the scope matrix → serialize the ZIP → upload to object storage → set `ready` (+ `r2_object_key` + `download_expires_at`) → emit the durable `data_export_ready` notification → best-effort email — preserving the identical fail-soft, claim-race, and delivery semantics. The batch `/internal/data-export-worker` run SHALL process its pending set (up to the per-run cap, oldest first) **using this same seam** (one export path, two callers), so an out-of-band caller (e.g. an operator-triggered re-run) and the scheduler exercise identical behavior with no divergent second path. This seam adds no new external endpoint and does not change the batch worker's scan/claim/fail-soft behavior, the `/api/v1/account/export` contract, the `data_export_requests` schema, or delivery semantics.

#### Scenario: Single-request drive on a claimable request reaches ready
- **GIVEN** a request in `status = 'pending'` and object storage configured
- **WHEN** the single-request seam is invoked for that request id
- **THEN** the request is claimed, gathered, uploaded, and set `ready` (with `r2_object_key` + `download_expires_at`) AND the durable `data_export_ready` notification is emitted — the same outcome the batch run produces

#### Scenario: Single-request drive on a non-claimable request is a no-op
- **WHEN** the single-request seam is invoked for a request that is not in `status = 'pending'` (already `processing` or `ready`)
- **THEN** the claim guard skips it and no second processing occurs (consistent with the batch claim guard)

#### Scenario: Fail-soft is preserved on the single-request path
- **GIVEN** a gather/upload failure (including object storage unconfigured)
- **WHEN** the single-request seam processes the request
- **THEN** the row is set `failed` with a non-PII `error` and `attempt_count` incremented, and no `ready`/notification/email is produced — identical to the batch fail-soft path

#### Scenario: The batch worker uses the same seam
- **WHEN** the batch `/internal/data-export-worker` run processes its pending snapshot
- **THEN** each request it processes (at most `MAX_EXPORTS_PER_RUN` per run) goes through the same single-request seam (no separate batch-only export code path)

### Requirement: Moderation actions are an enforcement allowlist that includes report-queue enforcement

The "moderation actions applied to the user" category SHALL be read from `admin_actions_log` with two arms, both bound to the requester's id. Both arms are allowlists, so any audit type not named here stays out until deliberately added (operator decision 2026-12-13):

- **Direct**: `target_type = 'user' AND target_id = {id} AND action_type IN ('user_warned', 'user_suspended', 'user_banned', 'user_unbanned', 'system_unban_applied')`. A suspension that ends on its own (`system_unban_applied`, written by the suspension-unban worker) SHALL be exported as `user_unbanned`, the same lift an admin unban gives. Admin bookkeeping (`subscription_grace_expedite`, `referral_manual_grant`, `privacy_flip_resolved`, `username_flag_resolved`), the premium-lapse privacy flip (`system_privacy_flip_applied`), `csam_takedown`, `user_shadow_banned` and `user_shadow_unbanned` MUST NOT appear, even though they are logged against the user.
- **Report queue**: `action_type = 'moderation_queue_resolved' AND (after_state ->> 'user_id') = {id} AND (after_state ->> 'resolution') IN ('suspend_author_7d', 'ban_author')`. This arm uses the `after_state.user_id` convention: a queue author resolution names the enforced author in `after_state.user_id`.

The queue arm's resolution filter SHALL be an allowlist. `shadow_ban_author`, the content-only resolutions (`keep` / `hide`, which carry no `user_id`), and any resolution not on the list MUST NOT appear.

A queue row SHALL be exported under the label the equivalent direct admin action uses: `suspend_author_7d` → `user_suspended`, `ban_author` → `user_banned`. The moderation-actions file MUST NOT carry `moderation_queue_resolved`, a raw resolution value, or anything else that reveals that a report or the moderation queue triggered the enforcement.

Other audit rows that name the user in `after_state.user_id` are not moderation actions for the export: appeal decisions (`appeal_approved`, `appeal_rejected`) and `deletion_request_expedited` MUST NOT appear. The appeal decision reaches the user through their `appeal_decided` notification in the notifications file. A chat redaction (`admin_chat_redaction`) is logged against the message, not the user, and is not a moderation action here either: both participants see it as `redacted = true` in the chat file.

Shadow-ban stealth SHALL hold on every path: no shadow-ban entry appears, whether it is a queue `shadow_ban_author`, a direct `user_shadow_banned`, or the lift of a shadow ban (`user_shadow_unbanned`). As a backstop, the read SHALL also drop any row whose `action_type` contains `shadow`, so a shadow-ban type added to an allowlist by mistake still stays out.

Each audit row SHALL appear at most once (the two arms are disjoint on `action_type`). Rows are ordered oldest-first. `moderation_actions.csv` SHALL keep exactly the columns `action_type,created_at` (`admin_id` omitted).

The read SHALL be index-served: the direct arm by `admin_actions_target_idx` and the queue arm by the partial expression index `admin_actions_after_user_idx`. It MUST NOT require a sequential scan of `admin_actions_log`. Queue rows logged before `after_state.user_id` existed are not backfilled (the log is append-only).

#### Scenario: A suspension applied through the report queue appears as user_suspended
- **GIVEN** user `A` authored a post AND a `pending` `moderation_queue` row for that post
- **WHEN** an admin resolves the queue row with `resolution = suspend_author_7d` AND `A`'s export is gathered
- **THEN** the moderation actions contain exactly one row, with `action_type = 'user_suspended'`

#### Scenario: A ban applied through the report queue appears as user_banned
- **GIVEN** user `A` authored a post AND a `pending` `moderation_queue` row for that post
- **WHEN** an owner/admin resolves the queue row with `resolution = ban_author` AND `A`'s export is gathered
- **THEN** the moderation actions contain exactly one row, with `action_type = 'user_banned'`

#### Scenario: A shadow ban applied through the report queue never appears
- **WHEN** a queue row for `A`'s post is resolved with `resolution = shadow_ban_author` AND `A`'s export is gathered
- **THEN** the moderation actions are empty

#### Scenario: A direct shadow ban and its lift never appear
- **GIVEN** `admin_actions_log` rows `user_shadow_banned` and `user_shadow_unbanned` with `target_type = 'user'`, `target_id = A`
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are empty

#### Scenario: A content-only queue resolution does not appear
- **WHEN** a queue row for `A`'s post is resolved with `resolution = hide` AND `moderation_queue_resolved` rows with `resolution` `hide` and `keep` name `A` in `after_state.user_id` AND `A`'s export is gathered
- **THEN** the moderation actions are empty (the resolution allowlist, not the absent `user_id`, keeps them out)

#### Scenario: Another user's enforcement does not leak
- **GIVEN** user `B` was banned through the report queue AND warned directly
- **WHEN** user `A`'s export is gathered
- **THEN** `A`'s moderation actions are empty AND `B`'s own export contains `user_banned` and `user_warned`

#### Scenario: Direct and queue enforcement merge oldest-first without duplicates
- **GIVEN** `A` was warned directly, then suspended through the queue, then banned by a direct row that also names `A` in `after_state.user_id`
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are exactly `user_warned`, `user_suspended`, `user_banned` in that order

#### Scenario: CSAM takedown and admin bookkeeping are not exported
- **GIVEN** `admin_actions_log` rows with `target_type = 'user'`, `target_id = A` for `user_warned`, `csam_takedown`, `user_suspended`, `subscription_grace_expedite`, `referral_manual_grant`, `privacy_flip_resolved`, `username_flag_resolved`, `user_banned`, `user_unbanned` (in that order)
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are exactly `user_warned`, `user_suspended`, `user_banned`, `user_unbanned`

#### Scenario: A suspension that expires on its own appears as user_unbanned
- **GIVEN** `A` was suspended (`user_suspended`) AND the suspension elapsed
- **WHEN** the suspension-unban worker lifts it AND a `system_privacy_flip_applied` row is logged against `A` AND `A`'s export is gathered
- **THEN** the moderation actions are exactly `user_suspended`, `user_unbanned`

#### Scenario: Appeal decisions and deletion expedites are not moderation actions
- **GIVEN** `appeal_approved`, `appeal_rejected` and `deletion_request_expedited` rows whose `after_state.user_id` is `A`
- **WHEN** `A`'s export is gathered
- **THEN** the moderation actions are empty

#### Scenario: The moderation-actions file keeps its shape and carries the label
- **WHEN** `A`, banned through the queue, receives the archive
- **THEN** `moderation_actions.csv` has the header `action_type,created_at`, one data row starting with `user_banned`, and contains neither `moderation_queue` nor `ban_author`

#### Scenario: The moderation-actions read is index-served
- **WHEN** the production predicate is planned against `admin_actions_log` with sequential and plain index scans disabled AND the competing `admin_actions_type_idx` dropped inside the rolled-back transaction
- **THEN** the plan is a `BitmapOr` over `admin_actions_target_idx` and `admin_actions_after_user_idx`, with no `Seq Scan on admin_actions_log`

### Requirement: Chat export applies the chat data plane redaction and shadow-ban rules

A chat message an admin redacted (`chat_messages.redacted_at IS NOT NULL`) SHALL be exported with `content` empty (NULL in the gathered row) and a `redacted` marker set to `true`, in the archive of **both** participants: the sender and the recipient (operator decision 2026-12-13, matching the chat data plane, which returns `content = null` for a redacted message). The mask SHALL be applied in the gather query, so the redacted text never leaves the database on the export path. The redaction reason MUST NOT be exported. A message that is not redacted SHALL be exported with its content intact and `redacted = false`.

The chat category SHALL also apply the chat data plane's shadow-ban visibility rule: a message whose sender is currently shadow-banned is exported only to that sender (`cm.sender_id = {id} OR NOT EXISTS (shadow-banned sender)`), so a recipient's archive cannot reveal a peer's shadow ban. The rule reads raw `users`, not `visible_users`, so a tombstoned sender's messages stay exported, as they stay visible in-app.

`chat_messages.csv` SHALL have exactly the columns `conversation_id,peer_id_hash,direction,content,created_at,redacted`, where `redacted` is `true` or `false`. The archive README SHALL explain that a message removed by a moderator has empty content and `redacted = true`.

#### Scenario: A redacted message is masked in both participants' exports
- **GIVEN** a conversation between `S` and `R` with three messages, the second of which (sent by `S`) an admin redacted
- **WHEN** `S`'s and `R`'s exports are each gathered and serialized
- **THEN** in each, the chat rows' contents are the first message, NULL, the third message, AND their `redacted` values are `false`, `true`, `false`, AND neither the redacted text nor the redaction reason appears in any file of either archive, AND the README explains `redacted = true`

#### Scenario: A shadow-banned sender's messages reach only the sender's own export
- **GIVEN** a conversation between a shadow-banned user `S` and user `R`, with one message from each
- **WHEN** `R`'s and `S`'s exports are gathered
- **THEN** `R`'s chat rows contain only `R`'s own message (and `S`'s text appears in no file of `R`'s archive) AND `S`'s chat rows contain both messages

#### Scenario: The chat file carries the redaction marker column
- **WHEN** the archive of a participant in a conversation with one redacted message is inspected
- **THEN** `chat_messages.csv` has the header `conversation_id,peer_id_hash,direction,content,created_at,redacted`, the redacted row has an empty `content` field and `redacted = true`, and every other row ends with `redacted = false`

### Requirement: Follow list export mirrors the in-app follow lists

`follows.csv` SHALL contain the follow relationships the in-app follower and following lists show the requester (`follow-system`: `GET /api/v1/users/{requester}/followers` and `/following`, called by the requester), and no others (operator decision 2026-12-18, #668). For each `follows` edge the requester is part of, in either direction, the row SHALL be exported only when the OTHER account is in `visible_users` AND no `user_blocks` row exists between the pair in either direction. A shadow-banned or soft-deleted counterparty is therefore left out, as in the app. The rule is current state, like the app: once the counterparty is visible again, the row returns.

The rule SHALL test the other account only, never the requester. When the requester is shadow-banned, their own follow list SHALL stay complete.

The archive MUST NOT say that a relationship was left out, or why. Apart from the generation time, the README text SHALL be the same for every user. `follows.csv` SHALL keep exactly the columns `direction,peer_id_hash,created_at`, ordered oldest-first.

#### Scenario: A hidden account is absent in both directions and unrelated rows are unchanged
- **GIVEN** the requester follows `V` and `H1`, and is followed by `V` and `H2`, where `H1` and `H2` are shadow-banned and `V` is not
- **WHEN** the requester's export is gathered
- **THEN** the follow rows are exactly `following V` and `follower V`, with the edges' own timestamps

#### Scenario: Nothing in the archive points at the hidden account
- **GIVEN** the requester's only relationship with `H` is a follow edge, and `H` is shadow-banned
- **WHEN** the archive is serialized
- **THEN** neither `H`'s raw id nor `H`'s peer hash appears in any file AND the README and the manifest equal those of an archive without a hidden counterparty, apart from the user id and the generation time

#### Scenario: The row returns when the account is visible again
- **GIVEN** an export of the requester left out the shadow-banned account `H`
- **WHEN** `H`'s shadow ban is lifted AND the requester's export is gathered again
- **THEN** the follow rows contain `H` with the original edge timestamp

#### Scenario: A deleted account is absent in both directions
- **GIVEN** the requester follows `D` and is followed by `D`, and `D` is soft-deleted
- **WHEN** the requester's export is gathered
- **THEN** the follow rows contain no row for `D`

#### Scenario: A leftover edge between a blocked pair is absent
- **GIVEN** a `follows` row between the requester and `B1` where the requester blocked `B1`, and one between the requester and `B2` where `B2` blocked the requester
- **WHEN** the requester's export is gathered
- **THEN** the follow rows contain neither `B1` nor `B2`

#### Scenario: A hidden requester keeps a complete follow list
- **GIVEN** the requester is shadow-banned, follows `V` and is followed by `V`
- **WHEN** the requester's export is gathered
- **THEN** the follow rows contain both edges

#### Scenario: The export equals the in-app lists
- **GIVEN** the requester has edges in both directions with a normal, a shadow-banned, a soft-deleted, a suspended and a private account, plus a leftover edge with a blocked one
- **WHEN** the requester's export is gathered AND the in-app followers and following lists are read for the same requester
- **THEN** the `follower` rows equal the in-app followers list and the `following` rows equal the in-app following list, by account and timestamp

### Requirement: Block list export keeps every block the requester made

`blocks.csv` SHALL contain one row for every `user_blocks` row with the requester as blocker, whatever the blocked account's state. The in-app block list (`user-blocking`, `GET /api/v1/blocks`) keeps the row of every blocked account, whatever its state, and replaces the name only for a deleted one. `blocks.csv` carries no name (`blocked_id_hash,created_at`), so both show the same blocks, and the follow-list rule MUST NOT be applied here. A block someone else made against the requester MUST NOT appear.

#### Scenario: Hidden and deleted blocked accounts stay in the block list
- **GIVEN** the requester blocked a normal, a shadow-banned and a soft-deleted account, and a fourth account blocked the requester
- **WHEN** the requester's export is gathered AND the in-app block list is read for the same requester
- **THEN** the block rows are exactly the three accounts the requester blocked, equal to the in-app list by account and timestamp

### Requirement: Chat read state export carries only the requester's own read state

The archive SHALL contain `chat_read_state.csv` with exactly the columns `conversation_id,last_read_at,receipt_read_at`: one row per `conversation_participants` row of the requester, with the requester's own values. The first two columns are operator decision 2026-12-18 (#682); `receipt_read_at` was added by `chat-read-receipts`. `receipt_read_at` is how far the requester's reading was shown to the other person as read receipts. An unset value (`NULL`) SHALL be empty. The file SHALL be listed in `manifest.json`. The README SHALL explain both columns, the empty value, and that the other person's read state is not included.

The other participant's `last_read_at` and `receipt_read_at` MUST NOT be read by the export or appear in any file. This matches the chat API: neither cursor is ever in a response, and the message list carries only `partner_read_through`, the time of a message the requester sent (`chat-read-receipts`). The requester's `read_receipts_enabled` switch is not exported, like the other privacy switches. A conversation whose partner is shadow-banned or deleted SHALL keep the requester's row, as the in-app conversation list keeps the conversation.

#### Scenario: Own read state is exported, and a conversation never marked read is empty
- **GIVEN** the requester takes part in conversations `X` and `Y` AND marked `X` read through the chat read endpoint's repository AND never marked `Y` read
- **WHEN** the archive is serialized
- **THEN** `chat_read_state.csv` has the header `conversation_id,last_read_at,receipt_read_at`, a row for `X` with the requester's stored `last_read_at` and `receipt_read_at`, and a row for `Y` with both values empty AND `manifest.json` lists the file AND the README explains it

#### Scenario: The other person's read state is absent
- **GIVEN** a conversation where the other participant marked it read and the requester did not
- **WHEN** the requester's and the other participant's archives are serialized
- **THEN** the requester's `chat_read_state.csv` has one row for the conversation, with empty values AND neither of the other participant's timestamps appears in any file of the requester's archive AND they do appear in the other participant's own `chat_read_state.csv`

#### Scenario: A hidden or deleted partner, or leaving, does not drop the requester's row
- **GIVEN** the requester marked three conversations read: one with a shadow-banned partner, one with a deleted partner, and one the requester has left
- **WHEN** the requester's export is gathered
- **THEN** the read state contains all three conversations with the requester's `last_read_at` and `receipt_read_at`

#### Scenario: The shared read cursor is exported as the requester's own, and the switch is not
- **GIVEN** the requester and the other participant both have `receipt_read_at` set, at different times, and the requester's `read_receipts_enabled` is `FALSE`
- **WHEN** the requester's archive is serialized
- **THEN** the requester's row carries the requester's own `receipt_read_at` AND the other participant's `receipt_read_at` appears in no file AND no file carries the switch

### Requirement: Likes export mirrors the in-app liked list

`likes.csv` SHALL contain the likes the in-app liked list shows the requester (`profile-post-lists`, `GET /api/v1/user/liked-posts`), plus every like on the requester's own posts, and no others (operator decision 2026-12-23).

- **Posts by others.** The like SHALL be exported only when the liked list would show the post: it is in `visible_posts`, no `user_blocks` row exists between the requester and the author in either direction, and the author is not effectively private unless the requester follows them (the canonical formula, including the 72 h grace term). All of the list's rules apply, not a selection of them, so the file and the app never disagree about a post by someone else.
- **The requester's own posts.** A like on a post the requester authored SHALL always be exported, whatever the state of the post (deleted and auto-hidden included, as `posts.csv` includes them) and whatever the state of the requester.
- **Current state.** Like the app, the rule reads current state: when the liked list shows the post again, the row is back with its original timestamp.

The archive MUST NOT say that a like was left out, or why. Apart from the generation time, the README text SHALL be the same for every user; it says that the file matches the list in the app and also holds the likes on the user's own deleted posts. `likes.csv` SHALL keep exactly the columns `post_id,created_at`, ordered oldest-first.

#### Scenario: The export equals the in-app liked list
- **GIVEN** the requester liked posts by a normal, a suspended, a deleted, a shadow-banned, a followed private and an unfollowed private author, an author the requester blocked, an author who blocked the requester, an auto-hidden post and a soft-deleted post of a normal author, and an own post
- **WHEN** the requester's export is gathered AND the in-app liked list is read for the same requester
- **THEN** the like rows equal the in-app list, by post and like time: the posts of the normal, the suspended, the deleted and the followed private author, and the own post

#### Scenario: A row returns when the post is visible again
- **GIVEN** an export of the requester left out a like because the post's author was shadow-banned
- **WHEN** the author is not shadow-banned any more AND the requester's export is gathered again
- **THEN** the like is exported with its original timestamp

#### Scenario: Likes on own posts always stay
- **GIVEN** the requester is shadow-banned and has liked an own normal post, an own auto-hidden post and an own soft-deleted post, and a post by a visible author
- **WHEN** the requester's export is gathered
- **THEN** all four likes are exported

#### Scenario: The archive text does not depend on what was left out
- **GIVEN** a requester whose only like, whose only `chat_message` notification and whose only follow edge belong to one shadow-banned account, and a second user with no data
- **WHEN** both archives are serialized
- **THEN** neither the liked post's id, the message's id nor the account's id or peer hash appears in the likes, notifications or follows file AND the README and the manifest of the two archives are equal, apart from the user id and the generation time

### Requirement: Notifications export mirrors the in-app notification list

`notifications.csv` SHALL contain the notifications the in-app list shows the requester (`in-app-notifications`): it SHALL apply the same shared rule as `GET /api/v1/notifications` for `chat_message` and `chat_message_redacted` rows ("Chat notifications follow the visibility of the chat message"), so a chat notification and its message in `chat_messages.csv` follow the same sender rule. Every other row SHALL be exported as before. The columns `type,target_type,target_id,created_at,read` and the oldest-first order SHALL NOT change.

#### Scenario: The export equals the in-app notification list
- **GIVEN** the requester has `chat_message` rows from a normal, a shadow-banned and a deleted sender, a `chat_message_redacted` row about a shadow-banned sender's message and one about an own message, `post_liked` and `followed` rows from a shadow-banned actor, and a system row
- **WHEN** the requester's export is gathered AND the in-app notification list is read for the same requester
- **THEN** the exported rows equal the in-app list, by type, target, timestamp and read state AND the shadow-banned sender's `chat_message` row and the `chat_message_redacted` row about their message are in neither

#### Scenario: A hidden requester's notifications are complete
- **GIVEN** the requester is shadow-banned and has `chat_message` rows from a visible sender and a `chat_message_redacted` row about an own message
- **WHEN** the requester's export is gathered
- **THEN** all rows are exported

