## MODIFIED Requirements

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
