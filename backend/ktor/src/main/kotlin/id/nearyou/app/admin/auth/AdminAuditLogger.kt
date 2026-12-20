package id.nearyou.app.admin.auth

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.sql.Connection
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.sql.DataSource

/**
 * Audit log writer for admin auth events.
 *
 * Per `admin-login-argon2-totp` design.md D14 + spec Req "Login POST writes
 * audit row when an admin actor is identified" + Req "CSRF mismatch writes
 * admin_csrf_violation audit row" + Req "Logout POST revokes session, clears
 * cookie, and writes audit row":
 *
 *  - Successful login          → INSERT admin_actions_log (action_type=admin_login_success)
 *  - Failed login (matched)    → INSERT admin_actions_log (action_type=admin_login_failure, reason=∈{password_mismatch, totp_mismatch, inactive_admin, totp_secret_missing, passkey_failed, passkey_unavailable})
 *  - Password ok, passkey next → INSERT admin_actions_log (action_type=admin_login_passkey_pending)
 *  - Email-not-found attempt   → structured INFO log line at application logger (NOT admin_actions_log; V16 schema's admin_id NOT NULL forbids unowned rows — see D14)
 *  - Logout                    → INSERT admin_actions_log (action_type=admin_logout)
 *  - CSRF violation            → INSERT admin_actions_log (action_type=admin_csrf_violation, target_type='csrf', reason=∈{missing_token, header_mismatch, form_field_mismatch})
 *
 * Audit-row invariants enforced:
 *  - Plaintext password / TOTP code / CSRF token / session token NEVER reach
 *    a column. The method signatures don't accept them.
 *  - `after_state` JSON for success path contains session metadata only
 *    (session_id + expires_at + last_active_at); no token-derived value.
 *  - All INSERTs via `PreparedStatement` (parameterized; no string interpolation).
 *  - All rows carry IP + user_agent + created_at (via DEFAULT NOW()).
 */
class AdminAuditLogger(
    private val dataSource: DataSource,
) {
    fun logSuccess(
        adminId: UUID,
        sessionId: UUID,
        method: SecondFactor,
        expiresAt: Instant,
        lastActiveAt: Instant,
        ip: String,
        userAgent: String?,
    ) {
        val afterState =
            buildJsonObject {
                put("session_id", JsonPrimitive(sessionId.toString()))
                put("expires_at", JsonPrimitive(expiresAt.toString()))
                put("last_active_at", JsonPrimitive(lastActiveAt.toString()))
                put("method", JsonPrimitive(method.code))
            }
        insert(
            actionType = "admin_login_success",
            adminId = adminId,
            targetType = null,
            targetId = null,
            reason = null,
            beforeState = null,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    fun logFailure(
        adminId: UUID,
        reason: LoginFailureReason,
        ip: String,
        userAgent: String?,
    ) {
        insert(
            actionType = "admin_login_failure",
            adminId = adminId,
            targetType = null,
            targetId = null,
            reason = reason.code,
            beforeState = null,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * A correct password for an account with a passkey: neither a success nor a
     * failure yet. Written so a leaked password stays visible when nobody completes
     * the passkey step.
     */
    fun logPasskeyPending(
        adminId: UUID,
        ip: String,
        userAgent: String?,
    ) {
        insert(
            actionType = "admin_login_passkey_pending",
            adminId = adminId,
            targetType = null,
            targetId = null,
            reason = null,
            beforeState = null,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /** A passkey step whose challenge is unknown, expired or used: no admin actor, so no audit row (design D14). */
    fun logPasskeyChallengeInvalid(
        ip: String,
        userAgent: String?,
    ) {
        log.info(
            "event=admin_login_passkey_challenge_invalid ip={} user_agent={}",
            logQuoted(ip),
            logQuoted(userAgent.orEmpty()),
        )
    }

    /**
     * Per design.md D14: the email-not-found path does NOT write to
     * `admin_actions_log` (the V16 schema's `admin_id NOT NULL` invariant
     * forbids it). Instead, emit a structured INFO log line at the
     * application logger so anomaly detection (per
     * `docs/08-Roadmap-Risk.md` Phase 1 §29) sees it at the same
     * observability surface as audit rows. The plaintext email NEVER
     * appears in the log line; only its SHA-256 hash (base64url-encoded).
     */
    fun logEmailNotFoundAttempt(
        submittedEmail: String,
        ip: String,
        userAgent: String?,
    ) {
        val emailHash = sha256Base64Url(submittedEmail)
        // Structured key=value pairs — matches the project's existing
        // logging convention (see AdminModule.kt for the WARN-line shape).
        log.info(
            "event=admin_login_attempt_email_not_found email_hash={} ip={} user_agent={}",
            emailHash,
            logQuoted(ip),
            logQuoted(userAgent.orEmpty()),
        )
    }

    /**
     * `event=admin_login_throttled` (#532): a login attempt rejected by the throttle
     * BEFORE any admin lookup, so — like [logEmailNotFoundAttempt] (design D14) — no
     * admin actor exists and V16's `admin_id NOT NULL` forbids an `admin_actions_log`
     * row. WARN, not INFO: a throttle is an abuse signal. Same `email_hash` as the
     * email-not-found line so the two correlate; never the plaintext email, password
     * or TOTP. One line per throttled request (ponytail: ~300 B each; sample or
     * first-per-window suppress if a flood ever makes the log volume matter).
     * The passkey step carries no email: its line has an empty `email_hash`.
     */
    fun logLoginThrottled(
        axis: String,
        submittedEmail: String?,
        ip: String,
        userAgent: String?,
        retryAfterSeconds: Long,
    ) {
        log.warn(
            "event=admin_login_throttled axis={} email_hash={} ip={} user_agent={} retry_after_s={}",
            axis,
            submittedEmail?.let(::sha256Base64Url).orEmpty(),
            logQuoted(ip),
            logQuoted(userAgent.orEmpty()),
            retryAfterSeconds,
        )
    }

    fun logLogout(
        adminId: UUID,
        ip: String,
        userAgent: String?,
    ) {
        insert(
            actionType = "admin_logout",
            adminId = adminId,
            targetType = null,
            targetId = null,
            reason = null,
            beforeState = null,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    fun logCsrfViolation(
        adminId: UUID,
        reason: CsrfViolationReason,
        ip: String,
        userAgent: String?,
    ) {
        insert(
            actionType = "admin_csrf_violation",
            adminId = adminId,
            targetType = "csrf",
            targetId = null,
            reason = reason.code,
            beforeState = null,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a successful admin-initiated user SUSPEND
     * (`admin-user-moderation` capability). Unlike the auth-event writers
     * above, this joins a CALLER-SUPPLIED [conn] so the audit INSERT commits
     * atomically with the `users` UPDATE + the suspend notification in the
     * `UserModerationRepository` transaction (design D4) — the connection is
     * NOT closed or committed here; the caller owns the transaction.
     *
     * `adminId` is the acting human admin's `AdminPrincipal` UUID — NEVER the
     * `system` sentinel owned by the worker (`system-actor` capability).
     */
    fun logUserSuspended(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "user_suspended",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a successful admin-initiated user UNBAN
     * (`admin-user-moderation` capability). Joins the caller's [conn] for
     * atomicity with the `users` UPDATE (design D4); unban writes no
     * notification. `adminId` is the acting human admin, never the `system`
     * sentinel.
     */
    fun logUserUnbanned(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "user_unbanned",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a successful admin-initiated user WARNING
     * (`admin-user-moderation` capability — the warning action). Joins the
     * caller's [conn] so the audit INSERT commits atomically with the sanitized
     * `account_action_applied` notification in the `UserModerationRepository`
     * warn transaction (design D5); the warning mutates no `users` moderation
     * column. The free-text [reason] is stored here (audit-only) and is NEVER
     * echoed to the warned user's notification. `adminId` is the acting human
     * admin, never the `system` sentinel.
     */
    fun logUserWarned(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "user_warned",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a successful admin-initiated standalone PERMANENT BAN
     * (`admin-user-moderation` capability). Joins the caller's [conn] so the
     * audit INSERT commits atomically with the `users` UPDATE + the sanitized
     * ban notification in the `UserModerationRepository.permanentBan`
     * transaction. The free-text [reason] is stored here (audit-only) and is
     * NEVER echoed to the banned user. `adminId` is the acting human admin,
     * never the `system` sentinel.
     */
    fun logUserBanned(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "user_banned",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a successful admin-initiated standalone SHADOW BAN
     * (`admin-user-moderation` capability). Joins the caller's [conn] for
     * atomicity with the `is_shadow_banned = TRUE` UPDATE; a shadow ban is
     * invisible to the offender, so no notification accompanies it. The free-text
     * [reason] is audit-only. `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logUserShadowBanned(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "user_shadow_banned",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a successful admin-initiated UN-SHADOW-BAN
     * (`admin-user-moderation` capability) — the restorative reversal of a shadow
     * ban. Joins the caller's [conn] for atomicity with the `is_shadow_banned =
     * FALSE` UPDATE; no notification (the reversal is silent, mirroring the
     * stealth shadow ban). Restorative, so it is NOT in the
     * `admin-destructive-action-rate-limit` destructive set. `adminId` is the
     * acting human admin, never the `system` sentinel.
     */
    fun logUserShadowUnbanned(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "user_shadow_unbanned",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a report-status resolution (`admin-report-queue-resolution-
     * actions` capability): `POST /admin/reports/{id}/resolve` transitioning a
     * `reports` row `pending → actioned | dismissed`. Joins the caller's [conn]
     * so the audit INSERT commits atomically with the `reports` UPDATE
     * ([id.nearyou.app.admin.reportqueue.ReportResolutionRepository], design D4).
     * `targetType = 'report'`, `targetId` = the report id; `beforeState` /
     * `afterState` record the status transition. `adminId` is the acting human
     * admin, never the `system` sentinel.
     */
    fun logReportResolved(
        conn: Connection,
        adminId: UUID,
        reportId: UUID,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "report_resolved",
            adminId = adminId,
            targetType = "report",
            targetId = reportId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a moderation-queue resolution that PERFORMED its enforcement
     * (`admin-report-queue-resolution-actions` capability): `POST
     * /admin/moderation-queue/{id}/resolve` transitioning a `moderation_queue`
     * row `pending → resolved` AND applying the named enforcement. Joins the
     * caller's [conn] so this audit INSERT commits atomically with the
     * enforcement write(s) + the queue UPDATE (+ any `account_action_applied`
     * notification) in ONE transaction (design D4). `targetType =
     * 'moderation_queue'`, `targetId` = the queue id; the [afterState] JSONB
     * records BOTH the `resolution` value AND the enforcement effect (e.g.
     * `{"resolution":"ban_author","is_banned":true,"suspended_until":null,"user_id":"<author>"}`) so
     * the audit trail is self-describing (design D9). An author resolution's
     * [afterState] also names the enforced author as `user_id` — the
     * `after_state.user_id` convention (a row keyed to another object names the
     * account it affected), which the admin profile history reads. `adminId` is
     * the acting human admin, never the `system` sentinel.
     */
    fun logModerationQueueResolved(
        conn: Connection,
        adminId: UUID,
        queueId: UUID,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "moderation_queue_resolved",
            adminId = adminId,
            targetType = "moderation_queue",
            targetId = queueId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for an admin flag (`admin-flag-for-review`): `POST
     * /admin/moderation-queue/flag` inserting or reopening an `admin_flag`
     * queue row. Joins the caller's [conn] so it commits with the queue write.
     * Keyed to the queue row like [logModerationQueueResolved]; the [note] is
     * the `reason`; [beforeState] is null for an insert and the prior
     * `{status, resolution}` for a reopen; [afterState] names the target and the
     * offending user as `user_id`, so the flag surfaces in that user's admin
     * profile history. Also the ledger for `ModerationQueueFlagRateLimiter`.
     */
    fun logModerationQueueFlagged(
        conn: Connection,
        adminId: UUID,
        queueId: UUID,
        note: String,
        beforeState: JsonElement?,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = MODERATION_QUEUE_FLAGGED,
            adminId = adminId,
            targetType = "moderation_queue",
            targetId = queueId.toString(),
            reason = note,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for an admin-initiated CHAT MESSAGE REDACTION
     * (`admin-chat-message-redaction` capability): `POST /admin/chat-messages/
     * {id}/redact` setting the redaction flags on a `chat_messages` row. Joins
     * the caller's [conn] so this audit INSERT commits atomically with the
     * `chat_messages` UPDATE + the participant `chat_message_redacted`
     * notifications in ONE transaction (mirrors [logModerationQueueResolved]).
     * `targetType = 'chat_message'`, `targetId` = the redacted message id; the
     * free-text [reason] is stored here (audit-only) and is NEVER serialized on
     * the chat data plane. `beforeState` captures the original row (content or
     * embedded-post snapshot); `afterState` records the redacted result.
     * `adminId` is the acting human admin, never the `system` sentinel.
     */
    fun logChatRedaction(
        conn: Connection,
        adminId: UUID,
        messageId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = ACTION_CHAT_REDACTION,
            adminId = adminId,
            targetType = "chat_message",
            targetId = messageId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a CSAM takedown (`csam-detection` capability): the
     * `POST /internal/csam-webhook` fixed-policy action — tombstone the affected post,
     * permanent-ban the uploader + bump `token_version`, cascade-tombstone the
     * uploader's other posts, and write the AES-256-GCM `csam_detection_archive` row.
     * Joins the caller's [conn] so this audit INSERT commits atomically inside the ONE
     * takedown transaction (mirrors [logModerationQueueResolved] / [logChatRedaction]).
     * `target_type = 'user'`, `target_id` = the offending uploader. [beforeState]/
     * [afterState] capture the full effect (ban transition, posts tombstoned, archive
     * source) — the sensitive uploader detail lives only in the encrypted archive blob,
     * never echoed here. [adminId] is the acting human admin on the admin-manual path,
     * or the `system` sentinel (`system-actor`) on the CF-Worker path.
     */
    fun logCsamTakedown(
        conn: Connection,
        adminId: UUID,
        uploaderId: UUID,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "csam_takedown",
            adminId = adminId,
            targetType = "user",
            targetId = uploaderId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a CSAM KOMINFO-REPORT filing (`admin-csam-detection-log` capability):
     * `POST /admin/csam/{id}/kominfo-report` recording `kominfo_report_id` +
     * `kominfo_reported_at = now()` on a `csam_detection_archive` row (which releases it
     * to the daily purge worker). Joins the caller's [conn] so this audit INSERT + the
     * idempotent Kominfo UPDATE + the rate-limit COUNT read/append the SAME ledger
     * snapshot and commit atomically inside the one filing transaction. `target_type =
     * 'csam_detection_archive'`, `target_id` = the archive row id; [beforeState]/
     * [afterState] record the filing transition (e.g. `{"kominfo_reported": false}` →
     * `{"kominfo_report_id": "KMF-…", "kominfo_reported": true}`). This same `action_type`
     * row is the rate-limit ledger entry counted by
     * [id.nearyou.app.admin.ratelimit.CsamKominfoReportRateLimiter]. `adminId` is the
     * acting human admin, never the `system` sentinel.
     */
    fun logCsamKominfoReported(
        conn: Connection,
        adminId: UUID,
        archiveId: UUID,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "csam_kominfo_reported",
            adminId = adminId,
            targetType = "csam_detection_archive",
            targetId = archiveId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a CSAM archived-metadata DECRYPT-ON-VIEW (`admin-csam-detection-log`
     * capability): `POST /admin/csam/{id}/decrypt` revealing the AES-256-GCM
     * `encrypted_metadata` (the pseudonymous uploader id + post id + source + cascade
     * count — NEVER image bytes) one row at a time. Joins the caller's [conn] so this
     * audit INSERT + the rate-limit COUNT read/append the same ledger snapshot atomically.
     * Written exactly once per AUTHORIZED invocation — after the `owner`/`admin` + CSRF
     * gate passes — INCLUDING the two fail-soft cases (key unset / `encrypted_metadata`
     * NULL); a 403 authZ/CSRF rejection writes NO such row (design D4), so a denied actor
     * neither pollutes this ledger nor consumes the counter. [afterState] records only the
     * outcome (`{"outcome": "decrypted" | "metadata_unavailable"}`) — never the decrypted
     * plaintext / uploader id, which lives only in the encrypted blob and is shown
     * transiently in the HTMX fragment. `target_type = 'csam_detection_archive'`,
     * `target_id` = the archive row id. This same `action_type` row is the rate-limit
     * ledger entry counted by
     * [id.nearyou.app.admin.ratelimit.CsamMetadataDecryptRateLimiter]. `adminId` is the
     * acting human admin, never the `system` sentinel.
     */
    fun logCsamMetadataDecrypted(
        conn: Connection,
        adminId: UUID,
        archiveId: UUID,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "csam_metadata_decrypted",
            adminId = adminId,
            targetType = "csam_detection_archive",
            targetId = archiveId.toString(),
            reason = null,
            beforeState = null,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a subscription-grace MANUAL EXPEDITE
     * (`admin-subscription-grace-monitor` capability): `POST
     * /admin/subscriptions/grace/{user_id}/expedite` recording a support-desk
     * bookkeeping resolution. Joins the caller's [conn] so the audit INSERT + the
     * rate-limit COUNT read the same ledger snapshot and append atomically inside
     * the expedite transaction. `target_type = 'user'`, `target_id` = the
     * billing-retry user's id. This action changes NO entitlement: it mutates no
     * `users` column and writes no `subscription_events` row — so [beforeState]
     * and [afterState] carry an IDENTICAL `subscription_status` (the snapshot
     * documents that expedite did not downgrade/grant); [afterState] additionally
     * records `{expedited: true, ticket_ref}`. The mandatory support-ticket
     * reference is carried in [reason]. `adminId` is the acting human admin,
     * never the `system` sentinel.
     */
    fun logSubscriptionGraceExpedite(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "subscription_grace_expedite",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a MANUAL REFERRAL GRANT (`admin-referral-manual-grant`
     * capability, admin board frame 19) — the AUTHORITATIVE "a human granted
     * this" record. Written regardless of the RC dispatch outcome (dispatched /
     * not-configured / failed), so the admin's attempt is always recorded.
     * [beforeState]/[afterState] carry the subscription snapshot (design D3);
     * activation + the `subscription_events` row stay owned by the GRANT webhook
     * echo, so this row never asserts the entitlement is live. The mandatory
     * support-ticket reference is carried in [reason]. `adminId` is the acting
     * human admin, never the `system` sentinel.
     */
    fun logReferralManualGrant(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "referral_manual_grant",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a privacy-flip-monitor RESOLVE (`admin-privacy-flip-resolve`):
     * `POST /admin/privacy-flips/{user_id}/resolve` settling one OVERDUE row. Joins
     * the caller's [conn] so this INSERT + the rate-limit COUNT read the same ledger
     * snapshot and the `users` UPDATE + audit row commit atomically. `target_type =
     * 'user'`, `target_id` = the user id. [beforeState] is the locked
     * `{private_profile_opt_in, privacy_flip_scheduled_at, subscription_status}`;
     * [afterState] adds the `resolution` branch (`applied` = the worker's flip,
     * `cleared` = schedule-only for a premium user or a deleted account). The mandatory [reason] is the
     * operator justification. `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logPrivacyFlipResolved(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "privacy_flip_resolved",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a hard-delete-queue MANUAL EXPEDITE (`admin-hard-delete-queue`
     * capability): `POST /admin/deletion-requests/{id}/expedite` advancing a
     * pending `deletion_requests` row's `scheduled_hard_delete_at` to `NOW()` so
     * the existing daily worker erases the account on its next run. Joins the
     * caller's [conn] so this audit INSERT + the rate-limit COUNT read the same
     * ledger snapshot and the deadline advance + audit row commit atomically inside
     * the expedite transaction (the atomicity requirement). `target_type =
     * 'deletion_request'`, `target_id` = the deletion-request id. Unlike the
     * subscription-grace expedite (a no-op), this action MUTATES — so [beforeState]
     * / [afterState] carry DIFFERING `scheduled_hard_delete_at` values (the prior
     * future deadline → `NOW()`) plus the affected `user_id`; the route itself never
     * tombstones or cascades (the worker does). The mandatory [reason] is the
     * operator justification. `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logDeletionRequestExpedited(
        conn: Connection,
        adminId: UUID,
        deletionRequestId: UUID,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "deletion_request_expedited",
            adminId = adminId,
            targetType = "deletion_request",
            targetId = deletionRequestId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a Data Export Queue MANUAL TRIGGER (`admin-data-export-queue`
     * capability): `POST /admin/data-exports/{id}/trigger` re-running a stalled or
     * failed export through the producer's single-request pipeline. Joins the
     * caller's [conn] so this audit INSERT + the rate-limit COUNT read the same
     * ledger snapshot and the state transition (re-enqueue `failed → pending`, or
     * confirming an already-`pending` row for the drive) + the audit row commit
     * atomically inside the trigger transaction (the in-tx cap-check requirement).
     * `target_type = 'data_export_request'`, `target_id` = the request id. The audit
     * is keyed on the trigger CAUSING the transition, NOT on the final delivery
     * outcome: if the scheduler races in and claims the re-enqueued row before the
     * synchronous drive (the drive then no-ops `SKIPPED`), this is still the one
     * audited action — so [beforeState]/[afterState] record the request `status`
     * transition (e.g. `{"status":"failed"}` → `{"status":"pending","triggered":true}`),
     * never the archive contents / object key / signed URL. The mandatory [reason]
     * is the operator justification. `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logDataExportTriggered(
        conn: Connection,
        adminId: UUID,
        requestId: UUID,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "data_export_triggered",
            adminId = adminId,
            targetType = "data_export_request",
            targetId = requestId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a feature-flag publish (`admin-feature-flags` capability):
     * exactly one immutable row per applied Server-template parameter write.
     * Joins the caller's [conn] so the rate-limit COUNT and this INSERT read +
     * append the same ledger snapshot on one connection (the count can't drift
     * from the ledger it gates — design D3). `action_type='feature_flag_toggled'`,
     * `target_type='feature_flag'`, `target_id`=the parameter name;
     * [beforeState]/[afterState] record the value transition (e.g.
     * `{"value":"false"}` → `{"value":"true"}`); [reason] is the mandatory
     * operator-supplied free text. `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logFeatureFlagToggled(
        conn: Connection,
        adminId: UUID,
        parameterName: String,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "feature_flag_toggled",
            adminId = adminId,
            targetType = "feature_flag",
            targetId = parameterName,
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a moderation WORDLIST EDIT (`admin-moderation-wordlist-editor`
     * capability): exactly one immutable row per applied Server-template wordlist
     * publish. Joins the caller's [conn] so the rate-limit COUNT and this INSERT
     * read + append the same ledger snapshot on one connection (the count can't
     * drift from the ledger it gates — design D2). `action_type =
     * 'moderation_wordlist_edited'`, `target_type = 'moderation_wordlist'`,
     * `target_id` = the list parameter name (`moderation_profanity_list` /
     * `moderation_uu_ite_list`); [beforeState]/[afterState] carry a DIFF SUMMARY
     * (counts + added/removed + bounded changed-entry samples + version pointer —
     * design D3), NOT the full 300+ entry arrays (recoverable from Remote Config
     * version history). [reason] is the mandatory operator-supplied free text.
     * `adminId` is the acting human admin, never the `system` sentinel.
     */
    fun logModerationWordlistEdited(
        conn: Connection,
        adminId: UUID,
        listParameterName: String,
        reason: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "moderation_wordlist_edited",
            adminId = adminId,
            targetType = "moderation_wordlist",
            targetId = listParameterName,
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a Premium username-flag RESOLUTION (`admin-premium-username-
     * oversight` capability): `POST /admin/username-oversight/flags/{queue_id}/
     * resolve` transitioning a `username_flagged` `moderation_queue` row
     * `pending → resolved`. Joins the caller's [conn] so this audit INSERT commits
     * atomically with the queue UPDATE AND — on `accept_flagged_username` — the
     * `username_flag_overrides` upsert in ONE transaction (design Decision 2). The
     * [afterState] records the chosen `resolution` and, on accept, the approved
     * candidate (e.g. `{"resolution":"accept_flagged_username","candidate":"…"}`)
     * so the audit trail is self-describing — it is the only record of WHICH handle
     * the operator whitelisted. `targetType = 'user'`, `targetId` = the flag's
     * `target_id` (the flagged user). `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logUsernameFlagResolved(
        conn: Connection,
        adminId: UUID,
        targetUserId: UUID,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "username_flag_resolved",
            adminId = adminId,
            targetType = "user",
            targetId = targetUserId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a Premium handle HOLD RELEASE (`admin-premium-username-
     * oversight` capability): `POST /admin/username-oversight/holds/{history_id}/
     * release` force-releasing a `username_history` 30-day hold (`released_at =
     * NOW()`). Joins the caller's [conn] so this audit INSERT commits atomically
     * with the `username_history` UPDATE in ONE transaction. The [beforeState]
     * records the prior `released_at` (e.g. `{"released_at":"…"}`) so the audit
     * trail captures the hold that was shortened. `targetType = 'username_history'`,
     * `targetId` = the history row id. `adminId` is the acting human admin, never
     * the `system` sentinel.
     */
    fun logUsernameHoldReleased(
        conn: Connection,
        adminId: UUID,
        historyId: UUID,
        beforeState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "username_hold_released",
            adminId = adminId,
            targetType = "username_history",
            targetId = historyId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a reserved-username editor ADD (`admin-reserved-usernames-
     * editor` capability): a single add or one inserted CSV bulk row. Joins the
     * caller's [conn] so the audit INSERT commits atomically with the
     * `reserved_usernames` INSERT in the repository transaction. `targetType =
     * 'reserved_username'`, `targetId` = the username (the `target_id` TEXT
     * column holds it directly); [afterState] records `{username, reason,
     * source}`. The action carries no separate free-text justification, so
     * `reason` is null (the reserved entry's own reason lives in [afterState]).
     * `adminId` is the acting human admin, never the `system` sentinel.
     */
    fun logReservedUsernameAdded(
        conn: Connection,
        adminId: UUID,
        username: String,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "reserved_username_added",
            adminId = adminId,
            targetType = "reserved_username",
            targetId = username,
            reason = null,
            beforeState = null,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a reserved-username editor REASON EDIT (`admin-reserved-
     * usernames-editor`). Joins the caller's [conn] so the audit INSERT commits
     * atomically with the `reserved_usernames` UPDATE. [beforeState]/[afterState]
     * record the old/new `{reason}`. `adminId` is the acting human admin.
     */
    fun logReservedUsernameEdited(
        conn: Connection,
        adminId: UUID,
        username: String,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "reserved_username_edited",
            adminId = adminId,
            targetType = "reserved_username",
            targetId = username,
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a reserved-username editor REMOVE (`admin-reserved-usernames-
     * editor`). Joins the caller's [conn] so the audit INSERT commits atomically
     * with the `reserved_usernames` DELETE. [beforeState] records the removed
     * `{username, reason, source}`. `adminId` is the acting human admin.
     */
    fun logReservedUsernameRemoved(
        conn: Connection,
        adminId: UUID,
        username: String,
        beforeState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "reserved_username_removed",
            adminId = adminId,
            targetType = "reserved_username",
            targetId = username,
            reason = null,
            beforeState = beforeState,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for a rejected-identifier manual CLEAR (`admin-rejected-
     * identifiers-clear-action`). Joins the caller's [conn] so the audit INSERT
     * commits atomically with the `rejected_identifiers` DELETE. [beforeState]
     * records the cleared `{identifier_hash, identifier_type, reason, rejected_at}`;
     * `after_state` is null (the row is gone — the audit trail is the retained
     * record). [reason] is the admin-supplied support justification. `adminId` is
     * the acting human admin; this same `action_type` row is also the rate-limit
     * ledger entry counted by [id.nearyou.app.admin.ratelimit.RejectedIdentifierClearRateLimiter].
     */
    fun logRejectedIdentifierCleared(
        conn: Connection,
        adminId: UUID,
        rejectedIdentifierId: UUID,
        reason: String,
        beforeState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "rejected_identifier_cleared",
            adminId = adminId,
            targetType = "rejected_identifier",
            targetId = rejectedIdentifierId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = null,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for an admin APPEAL APPROVAL (`admin-appeal-review` capability):
     * `POST /admin/appeals/{id}/approve` transitioning an `appeals` row
     * `pending → approved` AND lifting the appellant's moderation action (the
     * unban). Joins the caller's [conn] so this audit INSERT commits atomically
     * with the `appeals` UPDATE + the `users` unban in ONE transaction.
     * `targetType = 'appeal'`, `targetId` = the appeal id; [afterState] records the
     * approval + the lifted ban + the affected `user_id`. Approve is RESTORATIVE,
     * so it is NOT counted by the destructive-action cap (design D6). `adminId` is
     * the acting human admin, never the `system` sentinel.
     */
    fun logAppealApproved(
        conn: Connection,
        adminId: UUID,
        appealId: UUID,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "appeal_approved",
            adminId = adminId,
            targetType = "appeal",
            targetId = appealId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for an admin APPEAL REJECTION (`admin-appeal-review` capability):
     * `POST /admin/appeals/{id}/reject` transitioning an `appeals` row
     * `pending → rejected`, leaving the moderation action INTACT (no `users`
     * write). Joins the caller's [conn] for atomicity with the `appeals` UPDATE.
     * The optional free-text [reason] (the decision rationale) is stored here
     * (audit-only). `targetType = 'appeal'`, `targetId` = the appeal id;
     * [afterState] names the appellant as `user_id` (the `after_state.user_id`
     * convention, as on approve). `adminId` is the acting human admin, never the
     * `system` sentinel.
     */
    fun logAppealRejected(
        conn: Connection,
        adminId: UUID,
        appealId: UUID,
        reason: String?,
        beforeState: JsonElement,
        afterState: JsonElement,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = "appeal_rejected",
            adminId = adminId,
            targetType = "appeal",
            targetId = appealId.toString(),
            reason = reason,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for an admin-account action (`admin-account-management`): create,
     * enrollment re-issue, deactivate, reactivate, role change, sign-in reset, sign-out
     * everywhere — and enrollment completion, whose actor ([adminId]) is the enrolling account itself. Joins the
     * caller's [conn] so the row commits with the `admin_users` / `admin_sessions`
     * writes. `targetType = 'admin_user'`, `targetId` = the account UUID. The
     * states carry only `{email, display_name, role, is_active}` subsets plus
     * `sessions_revoked` / `passkeys_removed` / `enrollment_expires_at` — never a password, hash, TOTP
     * secret, enrollment token or token hash (the callers build them; design D13).
     */
    fun logAdminAccountAction(
        conn: Connection,
        action: AdminAccountAction,
        adminId: UUID,
        targetAdminId: UUID,
        beforeState: JsonElement?,
        afterState: JsonElement?,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = action.code,
            adminId = adminId,
            targetType = "admin_user",
            targetId = targetAdminId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Audit row for an admin's change to their own sign-in (`admin-account-security`):
     * passkey registered / removed, own session revoked. Joins the caller's [conn].
     * [targetId] is the row's UUID and the states carry only the passkey's label and a
     * session count: never a credential id, public key, challenge or token.
     */
    fun logAccountSecurityAction(
        conn: Connection,
        action: AccountSecurityAction,
        adminId: UUID,
        targetId: UUID,
        beforeState: JsonElement?,
        afterState: JsonElement?,
        ip: String,
        userAgent: String?,
    ) {
        insertWithConnection(
            conn = conn,
            actionType = action.code,
            adminId = adminId,
            targetType = action.targetType,
            targetId = targetId.toString(),
            reason = null,
            beforeState = beforeState,
            afterState = afterState,
            ip = ip,
            userAgent = userAgent,
        )
    }

    /**
     * Own-connection audit write for the standalone login / logout / CSRF
     * events — opens, writes, and (via `use`) closes its own connection.
     * There is nothing to be atomic against on those paths, so each is a
     * single self-contained INSERT (contrast [logUserSuspended] /
     * [logUserUnbanned], which join a repository transaction).
     */
    private fun insert(
        actionType: String,
        adminId: UUID,
        targetType: String?,
        targetId: String?,
        reason: String?,
        beforeState: JsonElement?,
        afterState: JsonElement?,
        ip: String,
        userAgent: String?,
    ) {
        dataSource.connection.use { conn ->
            insertWithConnection(
                conn = conn,
                actionType = actionType,
                adminId = adminId,
                targetType = targetType,
                targetId = targetId,
                reason = reason,
                beforeState = beforeState,
                afterState = afterState,
                ip = ip,
                userAgent = userAgent,
            )
        }
    }

    /**
     * Single canonical `admin_actions_log` INSERT, parameterized. Writes on
     * the supplied [conn] WITHOUT closing or committing it — so an own-
     * connection caller wraps it in `dataSource.connection.use { }` (see
     * [insert]) and a transactional caller passes its repository connection
     * (see [logUserSuspended] / [logUserUnbanned]). Sharing one statement
     * keeps the column list + the `?::jsonb` / `?::inet` casts + the IP
     * sanitization identical across both call shapes.
     */
    private fun insertWithConnection(
        conn: Connection,
        actionType: String,
        adminId: UUID,
        targetType: String?,
        targetId: String?,
        reason: String?,
        beforeState: JsonElement?,
        afterState: JsonElement?,
        ip: String,
        userAgent: String?,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO admin_actions_log (
                admin_id, action_type, target_type, target_id, reason,
                before_state, after_state, ip, user_agent
            ) VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::inet, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, adminId)
            ps.setString(2, actionType)
            ps.setString(3, targetType)
            ps.setString(4, targetId)
            ps.setString(5, reason)
            ps.setString(6, beforeState?.let { json.encodeToString(it) })
            ps.setString(7, afterState?.let { json.encodeToString(it) })
            // admin_actions_log.ip is nullable INET — sanitize so a
            // non-literal clientIp doesn't throw at the ?::inet cast
            // (would 500 the audit write, breaking no-enumeration on a
            // failure path). NULL when not an IP literal.
            ps.setString(8, InetSanitizer.orFallback(ip, null))
            ps.setString(9, userAgent)
            ps.executeUpdate()
        }
    }

    /**
     * Login failure reasons recorded on `admin_actions_log.reason` when a
     * matched admin row exists. The `email_not_found` reason is NOT in this
     * enum because that path does not write to `admin_actions_log` — see
     * [logEmailNotFoundAttempt].
     */
    enum class LoginFailureReason(val code: String) {
        PASSWORD_MISMATCH("password_mismatch"),
        TOTP_MISMATCH("totp_mismatch"),
        INACTIVE_ADMIN("inactive_admin"),
        TOTP_SECRET_MISSING("totp_secret_missing"),
        PASSKEY_FAILED("passkey_failed"),
        PASSKEY_UNAVAILABLE("passkey_unavailable"),
    }

    /** `after_state.method` of `admin_login_success`. */
    enum class SecondFactor(val code: String) {
        TOTP("totp"),
        PASSKEY("passkey"),
    }

    /** `admin_actions_log.action_type` values of `admin-account-management`. */
    enum class AdminAccountAction(val code: String) {
        CREATED("admin_account_created"),
        ENROLLMENT_REISSUED("admin_account_enrollment_reissued"),
        DEACTIVATED("admin_account_deactivated"),
        REACTIVATED("admin_account_reactivated"),
        ROLE_CHANGED("admin_account_role_changed"),
        SIGN_IN_RESET("admin_account_sign_in_reset"),
        SESSIONS_REVOKED("admin_account_sessions_revoked"),
        ENROLLED("admin_account_enrolled"),
    }

    /** `admin_actions_log.action_type` + `target_type` values of `admin-account-security`. */
    enum class AccountSecurityAction(val code: String, val targetType: String) {
        PASSKEY_REGISTERED("admin_passkey_registered", "admin_passkey"),
        PASSKEY_REMOVED("admin_passkey_removed", "admin_passkey"),
        SESSION_REVOKED("admin_session_revoked", "admin_session"),
    }

    enum class CsrfViolationReason(val code: String) {
        MISSING_TOKEN("missing_token"),
        HEADER_MISMATCH("header_mismatch"),
        FORM_FIELD_MISMATCH("form_field_mismatch"),
    }

    companion object {
        /** `admin_chat_redaction` — also keys the audit-log viewer's owner/admin-only
         *  state mask (`OWNER_ADMIN_STATE_ACTION_TYPES` in `AdminActionsLogRoute.kt`), so the
         *  writer and the mask cannot drift apart on a rename. */
        const val ACTION_CHAT_REDACTION = "admin_chat_redaction"

        /** `moderation_queue_flagged` — the flag writer and its rate limiter share it. */
        const val MODERATION_QUEUE_FLAGGED = "moderation_queue_flagged"

        private val log = LoggerFactory.getLogger("id.nearyou.app.admin.auth.AdminAuditLogger")
        private val json = Json { encodeDefaults = false }

        /**
         * A client-controlled value as one quoted, escaped log field. `user_agent` is
         * whatever the client sent, so a raw value carrying ` axis=email` or an embedded
         * `"` would forge fields in Cloud Logging queries. `ip` is quoted the same way as
         * defence in depth: since #530 `call.clientIp` is an IP literal, the test
         * engine's `localhost`, or `"unknown"`.
         */
        fun logQuoted(value: String): String =
            buildString {
                append('"')
                for (c in value) {
                    when (c) {
                        '\\', '"' -> append('\\').append(c)
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        else -> append(c)
                    }
                }
                append('"')
            }

        /**
         * SHA-256 of [input] (UTF-8 encoded) → base64url-encoded (no padding).
         * Used for the email_not_found INFO-log `email_hash` field so the
         * same email is correlatable across attempts without exposing the
         * plaintext.
         */
        fun sha256Base64Url(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }
    }
}
