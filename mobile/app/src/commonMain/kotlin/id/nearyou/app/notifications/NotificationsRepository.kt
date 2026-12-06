package id.nearyou.app.notifications

import id.nearyou.app.chat.ConversationByIdResult
import id.nearyou.app.chat.ConversationsApiClient
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.post.SinglePostApiClient
import id.nearyou.app.post.toPostTargetResolution
import id.nearyou.app.profile.ProfileApiClient
import id.nearyou.app.profile.ProfileReadApiResult

/**
 * Orchestrates a notifications fetch: call `GET /api/v1/notifications` (NO cursor on the first page; the
 * opaque `next_cursor` sent back verbatim on [loadMore], reusing the first page's `unread=false` filter) →
 * map the HTTP **status** to exactly one [NotificationsOutcome] (design D8). There is no generic "load
 * failed" fallthrough; `401` is delegated to the shipped `Auth` plugin (this repository MUST NOT
 * reimplement token refresh / re-route). The unread-count / mark-read / mark-all-read pass-throughs back
 * the badge + the optimistic read mutations.
 *
 * The diagnostic sink ([diagnosticLog]) carries **only** the HTTP status and/or the outcome type — NEVER
 * `actor_user_id`, `target_id`, `body_data`, the response body, or any token (mirroring the shipped
 * `GlobalTimelineRepository` log discipline, design D8). It is wired to Sentry / OTel when that lands;
 * no-op for now.
 */
class NotificationsRepository(
    private val apiClient: NotificationsApiClient,
    private val singlePostApiClient: SinglePostApiClient,
    private val profileApiClient: ProfileApiClient,
    private val conversationsApiClient: ConversationsApiClient,
    private val diagnosticLog: (String) -> Unit = {},
) : NotificationsFlow {
    override suspend fun loadFirstPage(): NotificationsOutcome =
        when (val result = apiClient.fetch(cursor = null)) {
            is NotificationsApiResult.Success ->
                NotificationsOutcome.Loaded(
                    items = result.body.items,
                    nextCursor = result.body.nextCursor,
                )
            is NotificationsApiResult.NetworkError -> {
                // Type only — never the cause message / body / any PII.
                diagnosticLog("notifications_network_error: outcome=NetworkError")
                NotificationsOutcome.NetworkError
            }
            is NotificationsApiResult.HttpError ->
                when {
                    // 400 invalid_cursor — not expected from the always-valid first page; surface as
                    // retryable WITH a logged diagnostic (NOT a silent no-op, NOT a crash).
                    result.status == 400 -> {
                        diagnosticLog("notifications_invalid_request: status=400")
                        NotificationsOutcome.Error
                    }
                    // Terminal 401 (survived the shipped Auth refresh) → SessionExpired, NOT a
                    // retryable error — mirrors GlobalTimelineRepository (session-expiry D4;
                    // 2026-06-10 audit, finding 06-#3).
                    result.status == 401 -> {
                        diagnosticLog("notifications_session_expired: status=401")
                        NotificationsOutcome.SessionExpired
                    }
                    result.status in 500..599 -> {
                        diagnosticLog("notifications_server_error: status=${result.status}")
                        NotificationsOutcome.NetworkError
                    }
                    // 401 is handled upstream by the shipped Auth plugin + SessionInvalidator (terminal
                    // 401 → store cleared → RootRouterScreen re-routes to SignInScreen). Any other
                    // unenumerated status maps to the DEFINED retryable NetworkError state rather than a
                    // generic "load failed" fallthrough (mirrors GlobalTimelineRepository).
                    else -> {
                        diagnosticLog("notifications_unexpected_status: status=${result.status}")
                        NotificationsOutcome.NetworkError
                    }
                }
        }

    override suspend fun loadMore(cursor: String): NotificationsOutcome =
        // Reuse the SAME unread filter the first page used (the default unread=false — the full inbox), so
        // paging never narrows mid-scroll. No spatial anchor (unlike Nearby). Same status→outcome mapping
        // as loadFirstPage, with load-more-specific diagnostic tags. The diagnostic carries ONLY the
        // status / outcome type — NEVER actor_user_id / target_id / body_data / the body / any token.
        when (val result = apiClient.fetch(cursor = cursor, unreadOnly = false)) {
            is NotificationsApiResult.Success ->
                NotificationsOutcome.Loaded(
                    items = result.body.items,
                    nextCursor = result.body.nextCursor,
                )
            is NotificationsApiResult.NetworkError -> {
                diagnosticLog("notifications_loadmore_error: outcome=NetworkError")
                NotificationsOutcome.NetworkError
            }
            is NotificationsApiResult.HttpError ->
                when {
                    result.status == 400 -> {
                        diagnosticLog("notifications_loadmore_invalid_request: status=400")
                        NotificationsOutcome.Error
                    }
                    result.status == 401 -> {
                        diagnosticLog("notifications_loadmore_session_expired: status=401")
                        NotificationsOutcome.SessionExpired
                    }
                    result.status in 500..599 -> {
                        diagnosticLog("notifications_loadmore_server_error: status=${result.status}")
                        NotificationsOutcome.NetworkError
                    }
                    else -> {
                        diagnosticLog("notifications_loadmore_unexpected_status: status=${result.status}")
                        NotificationsOutcome.NetworkError
                    }
                }
        }

    override suspend fun unreadCount(): Long? =
        when (val result = apiClient.unreadCount()) {
            is UnreadCountResult.Success -> result.count
            UnreadCountResult.Failure -> null
        }

    override suspend fun markRead(id: String): MarkReadResult = apiClient.markRead(id)

    override suspend fun markAllRead(): MarkAllReadResult = apiClient.markAllRead()

    override suspend fun resolvePostTarget(postId: String): PostTargetResolution =
        singlePostApiClient.fetchFullPost(postId).toPostTargetResolution().also {
            // Type only — never the post id / body / any PII.
            if (it == PostTargetResolution.Unavailable) diagnosticLog("notifications_post_target_unavailable")
        }

    override suspend fun resolveReplyParent(replyId: String): PostTargetResolution =
        singlePostApiClient.fetchReplyParentPost(replyId).toPostTargetResolution().also {
            // Type only — never the reply id / body / any PII.
            if (it == PostTargetResolution.Unavailable) diagnosticLog("notifications_reply_target_unavailable")
        }

    override suspend fun resolveConversationPartner(conversationId: String): PartnerResolution =
        when (val result = conversationsApiClient.getConversation(conversationId)) {
            // Display fields only — the partner's user UUID (`partner.id`) is dropped here, never carried on.
            is ConversationByIdResult.Success ->
                PartnerResolution.Resolved(
                    username = result.body.partner.username,
                    displayName = result.body.partner.displayName,
                    isPremium = result.body.partner.isPremium,
                )
            is ConversationByIdResult.Unavailable -> {
                // Status / outcome type only — never the conversation id.
                diagnosticLog(
                    "notifications_conversation_unavailable: " +
                        (result.status?.let { "status=$it" } ?: "outcome=NetworkError"),
                )
                PartnerResolution.Unavailable
            }
        }

    override suspend fun resolvePartner(userId: String): PartnerResolution =
        when (val result = profileApiClient.getProfile(userId)) {
            is ProfileReadApiResult.Success ->
                PartnerResolution.Resolved(
                    username = result.body.username,
                    displayName = result.body.displayName,
                    isPremium = result.body.isPremium,
                )
            // A failed partner lookup must NOT block the (valid) conversation — the caller still opens the
            // thread with blank partner fields. Diagnostic carries only the status / outcome type.
            is ProfileReadApiResult.HttpError -> {
                diagnosticLog("notifications_partner_unavailable: status=${result.status}")
                PartnerResolution.Unavailable
            }
            is ProfileReadApiResult.NetworkError -> {
                diagnosticLog("notifications_partner_unavailable: outcome=NetworkError")
                PartnerResolution.Unavailable
            }
        }
}
