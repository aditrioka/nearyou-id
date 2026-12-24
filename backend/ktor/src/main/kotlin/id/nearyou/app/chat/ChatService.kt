package id.nearyou.app.chat

import id.nearyou.app.config.RemoteConfig
import id.nearyou.app.core.domain.ratelimit.RateLimiter
import id.nearyou.app.core.domain.ratelimit.computeTTLToNextReset
import id.nearyou.app.infra.repo.EmbeddedPostResolver
import id.nearyou.app.infra.repo.ResolvedEmbeddedPost
import id.nearyou.app.moderation.TextModerator
import id.nearyou.app.moderation.Verdict
import id.nearyou.app.notifications.NotificationEmitter
import id.nearyou.app.post.ContentModeratedProfanityException
import id.nearyou.app.subscription.PREMIUM_STATES
import id.nearyou.data.repository.ModerationQueueRepository
import id.nearyou.data.repository.NotificationDispatcher
import id.nearyou.data.repository.NotificationType
import id.nearyou.data.repository.ReportTargetType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.UUID

/**
 * Thin orchestrator over [ChatRepository]. Surfaces a sealed result type for create-or-return
 * so the route handler can map exception cases (block / self-DM / recipient-missing) to the
 * canonical 403 / 400 / 404 responses without coupling to the repository's exception classes.
 *
 * **Rate-limit ordering on `POST /api/v1/chat/{conversation_id}/messages`** (see
 * `chat-rate-limit` change § chat-conversations spec):
 *  1. Auth (route-layer).
 *  2. UUID validation on `conversation_id` (route-layer).
 *  3. **Daily limiter** (Free only — Premium skips entirely): `{scope:rate_chat_send_day}:{user:U}`,
 *     capacity = `premium_chat_send_cap_override` Remote Config flag (default 50), ttl =
 *     `computeTTLToNextReset(userId)` (per-user WIB stagger). Implemented by [tryRateLimit].
 *     The route MUST call this BEFORE JSON body parse + content guard + [sendMessage] so a
 *     Free attacker spamming oversized payloads / non-existent conversation UUIDs / blocked
 *     recipients still consumes slots and hits 429 at the cap rather than burning unlimited
 *     `invalid_request` / `404` / `403` responses (design.md Decision 5).
 *  4. JSON body parse + chat-foundation 2000-char content-length guard + empty-content guard
 *     (route-layer; runs AFTER limiter).
 *  5. [sendMessage]: conversation lookup → participant check → block check → INSERT +
 *     `last_message_at` UPDATE in one transaction. 404 / 403 (non-participant) / 403 (blocked)
 *     paths all leave the slot consumed — slot consumption is anti-abuse-positive (a Free
 *     attacker probing conversation UUIDs gets exactly 50 attempts per day).
 *  6. Return 201.
 *
 * **No `releaseMostRecent` on any path.** Unlike `LikeService.like`, the chat send handler has
 * no idempotent re-action equivalent (no `INSERT ... ON CONFLICT DO NOTHING` no-op). Every
 * successful POST is a real new row in `chat_messages`. 404 / 403 / 400 / 5xx all keep the
 * slot consumed (anti-abuse). Mirrors `ReplyService.post` byte-for-byte on this point.
 *
 * Send/list-messages/list-conversations otherwise pass through to the repository directly.
 * `POST /api/v1/conversations`, `GET /api/v1/conversations`, and
 * `GET /api/v1/chat/{id}/messages` are NOT rate-limited at the per-endpoint layer — read-side
 * throttling lives at the timeline session/hourly layer; conversation-create is rare and
 * already serialized by the user-pair advisory lock from chat-foundation.
 *
 * Lettuce's sync API blocks the calling thread on Netty I/O; per the `RateLimiter` contract
 * (interface non-suspending to preserve V9 compatibility), the wrap belongs at this call
 * site. [tryRateLimit] runs `tryAcquire` inside `withContext(Dispatchers.IO)`.
 */
class ChatService(
    private val repository: ChatRepository,
    private val notifications: NotificationEmitter,
    private val dispatcher: NotificationDispatcher,
    private val rateLimiter: RateLimiter,
    private val remoteConfig: RemoteConfig,
    private val textModerator: TextModerator,
    private val moderationQueue: ModerationQueueRepository,
    // chat-embedded-posts: resolves an `embedded_post_id` to the coordinate-free snapshot +
    // version anchor, applying the sender's visibility rules (block / shadow-ban / fuzzing).
    // Defaulted to a null-returning resolver (mirrors PostReadService's `imageUrls` default)
    // so plain-chat tests that never send an embed construct ChatService unchanged; production
    // (Application.kt) and the embed tests pass a real JdbcEmbeddedPostResolver.
    private val embeddedPostResolver: EmbeddedPostResolver = EmbeddedPostResolver { _, _ -> null },
    private val clock: () -> Instant = Instant::now,
    // Pool-bounded JDBC/Redis-sync dispatcher (docs/11 §3.2); production passes
    // DbDispatchers.db — the default keeps direct-construction tests working.
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    sealed interface CreateConversationResult {
        data class Created(val outcome: CreateConversationOutcome) : CreateConversationResult

        data class Returned(val outcome: CreateConversationOutcome) : CreateConversationResult

        data object Blocked : CreateConversationResult

        data object SelfDm : CreateConversationResult

        data object RecipientNotFound : CreateConversationResult
    }

    /**
     * Outcome of [tryRateLimit]. Mirrors `ReplyService.RateLimitOutcome` shape for HTTP-layer
     * mapping consistency. The route handler maps [RateLimitOutcome.RateLimited] → HTTP 429 +
     * `Retry-After` header; [Allowed] advances to JSON parse + content guard + [sendMessage].
     */
    sealed interface RateLimitOutcome {
        data object Allowed : RateLimitOutcome

        data class RateLimited(val retryAfterSeconds: Long) : RateLimitOutcome
    }

    /**
     * Runs the daily limiter for the chat send endpoint. MUST be invoked by the route
     * BEFORE JSON body parsing + content-length guard + [sendMessage]. Premium tiers
     * (`premium_active`, `premium_billing_retry`) skip the limiter entirely — the bucket
     * is never written for Premium.
     *
     * **Defensive null-tier fallback:** if `subscriptionStatus` is unexpectedly null /
     * empty (auth-path defect), the handler treats the caller as Free and applies the
     * cap (per spec § Daily send-rate cap "Defect-mode behavior"). The underlying defect
     * MUST be fixed in the auth-jwt path; this is a guardrail.
     */
    suspend fun tryRateLimit(
        userId: UUID,
        subscriptionStatus: String?,
    ): RateLimitOutcome {
        if (subscriptionStatus in PREMIUM_STATES) {
            return RateLimitOutcome.Allowed
        }
        if (subscriptionStatus.isNullOrBlank()) {
            log.warn(
                "event=chat_send_rate_limit_null_tier user_id={} fallback=apply_free_cap",
                userId,
            )
        }
        val cap = withContext(dbDispatcher) { resolveDailyCap(userId) }
        val outcome =
            withContext(dbDispatcher) {
                rateLimiter.tryAcquire(
                    userId = userId,
                    key = dailyKey(userId),
                    capacity = cap,
                    ttl = computeTTLToNextReset(userId, clock()),
                )
            }
        return when (outcome) {
            is RateLimiter.Outcome.RateLimited ->
                RateLimitOutcome.RateLimited(retryAfterSeconds = outcome.retryAfterSeconds)
            is RateLimiter.Outcome.Allowed -> RateLimitOutcome.Allowed
        }
    }

    suspend fun createConversation(
        callerId: UUID,
        recipientId: UUID,
    ): CreateConversationResult {
        return try {
            val outcome = withContext(dbDispatcher) { repository.findOrCreate1to1(callerId, recipientId) }
            if (outcome.wasCreated) {
                CreateConversationResult.Created(outcome)
            } else {
                CreateConversationResult.Returned(outcome)
            }
        } catch (_: SelfDmException) {
            CreateConversationResult.SelfDm
        } catch (_: RecipientNotFoundException) {
            CreateConversationResult.RecipientNotFound
        } catch (_: BlockedException) {
            CreateConversationResult.Blocked
        }
    }

    suspend fun listMyConversations(
        viewerId: UUID,
        cursor: ConversationsCursor?,
        limit: Int,
        query: String? = null,
    ): List<ConversationListRow> = withContext(dbDispatcher) { repository.listMyConversations(viewerId, cursor, limit, query) }

    /** The Pesan badge number (`GET /api/v1/conversations/unread-count`), capped at [UNREAD_COUNT_CAP]. */
    suspend fun countUnreadConversations(viewerId: UUID): Int = withContext(dbDispatcher) { repository.countUnreadConversations(viewerId) }

    /** One of the viewer's active conversations (`GET /api/v1/conversations/{id}`); `null` → 404. */
    suspend fun getMyConversation(
        viewerId: UUID,
        conversationId: UUID,
    ): ConversationListRow? = withContext(dbDispatcher) { repository.findMyConversation(viewerId, conversationId) }

    /**
     * Marks one of the viewer's active conversations read (`PATCH /api/v1/chat/{id}/read`); `null` → 404. No rate
     * limiter and no notification. A block never refuses the call; it only keeps the shared cursor still. The route
     * publishes [MarkReadResult.readThroughToPublish] after the commit (`chat-read-receipts`).
     */
    suspend fun markRead(
        viewerId: UUID,
        conversationId: UUID,
    ): MarkReadResult? = withContext(dbDispatcher) { repository.markRead(conversationId, viewerId) }

    suspend fun listMessages(
        conversationId: UUID,
        viewerId: UUID,
        cursor: MessagesCursor?,
        limit: Int,
    ): MessagePage = withContext(dbDispatcher) { repository.listMessages(conversationId, viewerId, cursor, limit) }

    /**
     * Inserts a chat message + emits the V10 `chat_message` notification + updates
     * `conversations.last_message_at`, all in one transaction (chat-foundation atomicity
     * contract + chat-message-notification design § D5 ordering: INSERT → emit → UPDATE
     * last_message_at → COMMIT). Throws [ConversationNotFoundException] (404),
     * [NotParticipantException] (403), or [BlockedException] (403 with the canonical
     * "Tidak dapat mengirim pesan ke user ini" body) on the corresponding rejection paths.
     *
     * Sender-shadow-ban skip per design § D3: when [senderShadowBanned] is true, the emit
     * step is skipped entirely (the `chat_messages` row still persists per the invisible-
     * actor contract). The flag is read from `UserPrincipal.isShadowBanned` at the route
     * layer — this method does NOT issue any `SELECT is_shadow_banned FROM users` for the
     * decision. Self-action suppression is structurally a no-op (1:1 chat: sender ≠
     * recipient — chat-foundation slot-race serialization rejects single-participant
     * conversations); block-suppression is delegated to [NotificationEmitter] (per design
     * § D6 — the emitter's bidirectional `user_blocks` query is the canonical check).
     *
     * After the transaction commits successfully, the FCM dispatcher fires post-commit
     * (fire-and-forget on `Dispatchers.IO` inside the dispatcher impl). A `null` emittedId
     * (e.g., suppressed by emitter-internal block-check on a race) skips dispatch.
     *
     * Caller MUST have already invoked [tryRateLimit] and observed [RateLimitOutcome.Allowed]
     * (the limiter is route-orchestrated to satisfy the spec's "limiter BEFORE all DB reads
     * AND before content guard" ordering). [sendMessage] does NOT consult the limiter and the
     * limiter does NOT call `releaseMostRecent` on any path — once a slot is acquired, it
     * stays consumed even if this method throws or rolls back the transaction.
     */
    suspend fun sendMessage(
        conversationId: UUID,
        senderId: UUID,
        content: String?,
        embeddedPostId: UUID?,
        senderShadowBanned: Boolean,
    ): ChatMessageRow {
        // chat-embedded-posts: resolve the shared post for the SENDER as viewer (block /
        // shadow-ban / spatial-fuzzing) and serialize the coordinate-free snapshot + version
        // anchor BEFORE opening the chat send transaction. A post the sender cannot see
        // (unknown / soft-deleted / blocked / shadow-banned-author-not-self / auto-hidden)
        // throws EmbeddedPostNotFoundException → the route's constant-404 (design D1/D3/D4).
        // Ordering note (deliberate): this runs BEFORE the participant/block tx checks, so a
        // sender posting an UNresolvable embed to a conversation they're not in gets the
        // post-404 rather than the not-participant-403. Not a leak — the resolver applies the
        // sender's OWN visibility (which they already know), revealing nothing about
        // conversation membership; and it avoids opening a tx for a post that can't resolve.
        val embed: EmbeddedPostData? =
            if (embeddedPostId != null) {
                val resolved =
                    withContext(dbDispatcher) { embeddedPostResolver.resolveForSender(senderId, embeddedPostId) }
                        ?: throw EmbeddedPostNotFoundException()
                EmbeddedPostData(
                    postId = resolved.postId,
                    snapshotJson = buildEmbeddedPostSnapshotJson(resolved),
                    editId = resolved.latestEditId,
                    authorId = resolved.authorId,
                )
            } else {
                null
            }
        var emittedId: UUID? = null
        // @chat-shadow-ban-skip-couples: realtime-broadcast+notification-emit
        // Both ChatRealtimeClient.publish and NotificationEmitter.emit MUST skip together
        // when viewer.isShadowBanned is true. Removing one without the other breaks the
        // symmetric privacy guarantee — see chat-conversations spec § "Send-message endpoint"
        // and chat-realtime-broadcast spec § "Publish-side shadow-ban skip".
        val emitInTx: ((java.sql.Connection, ChatMessageRow, UUID) -> Unit)? =
            if (senderShadowBanned) {
                null
            } else {
                { conn, row, recipientId ->
                    emittedId =
                        notifications.emit(
                            conn = conn,
                            recipientId = recipientId,
                            actorUserId = senderId,
                            type = NotificationType.CHAT_MESSAGE,
                            targetType = "message",
                            targetId = row.id,
                            bodyData = buildChatMessageBodyData(conversationId, row.content),
                        )
                }
            }

        // Moderation pipeline (per `content-moderation-keyword-lists` chat-conversations spec):
        // - preInsertHookInTx runs the moderator AFTER block check + length guard, BEFORE INSERT.
        //   On Verdict.Reject, throwing ContentModeratedProfanityException rolls back the
        //   whole transaction (no INSERT, no last_message_at bump, no broadcast — broadcast
        //   is post-COMMIT in ChatRoutes).
        // - afterInsertHookInTx writes the moderation_queue row for Verdict.Flag in the SAME
        //   transaction as the chat_messages INSERT. The Flag verdict produced by the
        //   pre-INSERT hook is captured in the `verdictForFlag` variable so the after-INSERT
        //   hook can read it.
        // Moderation stays INSIDE the pre-INSERT hook: the chat-conversations
        // spec pins "blocked sender does NOT invoke the TextModerator"
        // (ChatFoundationRouteTest 7.16.a) — the in-tx block check must run
        // first, so the verdict cannot be precomputed. The 04-#2 dispatcher
        // concern is solved by the withContext(dbDispatcher) wrap around
        // repository.sendMessage below (the hook runs on the bounded
        // dispatcher). 03-#1's residual risk — moderate()'s Redis read while
        // holding the tx connection — is bounded by the boot prime + 5-min
        // cache and is AUDIT-FLAGGED for a spec amendment (move the block
        // check pre-tx) rather than silently reordered here.
        var verdictForFlag: Verdict.Flag? = null
        // Moderate the user-typed `content` only. An embed-only send (content == null) carries
        // no new free text — the snapshot copies post content that already passed Layer 1/2
        // moderation at post-creation time — so the hook is omitted entirely (null) and no
        // TextModerator call is made.
        val preInsertHookInTx: ((java.sql.Connection) -> Unit)? =
            content?.let { typed ->
                { _: java.sql.Connection ->
                    when (val verdict = textModerator.moderate(typed)) {
                        is Verdict.Reject -> throw ContentModeratedProfanityException(verdict.matchedKeywords)
                        is Verdict.Flag -> verdictForFlag = verdict
                        Verdict.Allow -> Unit
                    }
                }
            }
        val afterInsertHookInTx: ((java.sql.Connection, ChatMessageRow) -> Unit)? =
            { conn, row ->
                if (verdictForFlag != null) {
                    moderationQueue.upsertUuIteKeywordMatchRow(
                        conn = conn,
                        targetType = ReportTargetType.CHAT_MESSAGE,
                        targetId = row.id,
                    )
                }
            }

        val row =
            withContext(dbDispatcher) {
                repository.sendMessage(
                    conversationId = conversationId,
                    senderId = senderId,
                    content = content,
                    embed = embed,
                    emitInTx = emitInTx,
                    preInsertHookInTx = preInsertHookInTx,
                    afterInsertHookInTx = afterInsertHookInTx,
                )
            }
        emittedId?.let(dispatcher::dispatch)
        return row
    }

    /**
     * Serialize a resolved post into the `embedded_post_snapshot` JSONB. The key set is EXACTLY
     * `{authorUsername, authorDisplayName, content, cityName, createdAt, editedAt}` (camelCase) —
     * an allowlist, NOT a denylist: no `latitude` / `longitude` / `display_location` / author UUID
     * is ever emitted (spatial-fuzzing critical invariant; the snapshot is a new serialization
     * path). `cityName` is the empty string for a legacy/polygon-gap null (mirrors single-post-read);
     * `editedAt` is present-with-null when the post has never been edited.
     */
    private fun buildEmbeddedPostSnapshotJson(resolved: ResolvedEmbeddedPost): String =
        buildJsonObject {
            put("authorUsername", JsonPrimitive(resolved.authorUsername))
            put("authorDisplayName", JsonPrimitive(resolved.authorDisplayName))
            put("content", JsonPrimitive(resolved.content))
            put("cityName", JsonPrimitive(resolved.cityName.orEmpty()))
            put("createdAt", JsonPrimitive(resolved.createdAt.toString()))
            put("editedAt", resolved.editedAt?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
        }.toString()

    private fun buildChatMessageBodyData(
        conversationId: UUID,
        content: String?,
    ): JsonObject =
        buildJsonObject {
            put("conversation_id", JsonPrimitive(conversationId.toString()))
            if (content == null) {
                put("preview", JsonNull)
            } else {
                put("preview", JsonPrimitive(content.firstCodePoints(CHAT_PREVIEW_MAX_CODE_POINTS)))
            }
        }

    /**
     * Resolves the daily cap for a Free-tier caller. Reads
     * `premium_chat_send_cap_override` from Remote Config; coerces unset / null /
     * non-positive / oversized integers and SDK errors all to the default 50.
     * Mirrors `ReplyService.resolveDailyCap` byte-for-byte semantics — same fallback
     * ladder, same audit-log shape, same upper-bound clamp threshold at 10,000.
     *
     * The clamp threshold (10,000) prevents accidental cap removal via a typo
     * (e.g., `5000000000` instead of `50`). No abuse signal supports a Free user
     * sending >10,000 chat messages/day. 10,000 is the threshold that triggers the
     * fallback, not a clamp value applied to the override.
     */
    private fun resolveDailyCap(userId: UUID): Int {
        val raw =
            try {
                remoteConfig.getLong(PREMIUM_CHAT_SEND_CAP_OVERRIDE_KEY)
            } catch (t: Throwable) {
                log.warn(
                    "event=remote_config_error key={} fallback=default_50 user_id={} message={}",
                    PREMIUM_CHAT_SEND_CAP_OVERRIDE_KEY,
                    userId,
                    t.message,
                )
                return DEFAULT_DAILY_CAP
            }
        if (raw == null) {
            return DEFAULT_DAILY_CAP
        }
        if (raw <= 0L || raw > MAX_OVERRIDE_CAP) {
            log.warn(
                "event=remote_config_invalid key={} value={} fallback=default_50 reason={}",
                PREMIUM_CHAT_SEND_CAP_OVERRIDE_KEY,
                raw,
                if (raw <= 0L) "non_positive" else "above_clamp_threshold",
            )
            return DEFAULT_DAILY_CAP
        }
        val cap = raw.toInt()
        log.info(
            "event=remote_config_override_applied key={} value={} user_id={}",
            PREMIUM_CHAT_SEND_CAP_OVERRIDE_KEY,
            cap,
            userId,
        )
        return cap
    }

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 50
        const val MAX_PAGE_SIZE: Int = 100
        const val DEFAULT_DAILY_CAP: Int = 50
        const val PREMIUM_CHAT_SEND_CAP_OVERRIDE_KEY: String = "premium_chat_send_cap_override"

        /**
         * Code-point ceiling for `body_data.preview` per `chat-message-notification` spec
         * § "body_data.preview shape" — matches the `post_excerpt` / `reply_excerpt` 80-cp
         * truncation precedent. Truncation is on Unicode code points (NOT chars / bytes)
         * so a 4-byte emoji at the boundary either fits whole or is excluded whole.
         */
        const val CHAT_PREVIEW_MAX_CODE_POINTS: Int = 80

        /**
         * Upper-bound clamp threshold for the override flag — values above this fall
         * back to [DEFAULT_DAILY_CAP] (anti-typo guard; spec § Flag oversized integer
         * scenario). 10,000 chosen because no abuse signal supports a Free user
         * sending >10,000 chat messages/day.
         */
        private const val MAX_OVERRIDE_CAP: Long = 10_000L

        private val log = LoggerFactory.getLogger(ChatService::class.java)

        internal fun dailyKey(userId: UUID): String = "{scope:rate_chat_send_day}:{user:$userId}"
    }
}

/**
 * Surrogate-pair-safe code-point truncation, mirroring the `ReplyService.firstCodePoints`
 * helper. Code-point counted (NOT char-counted via `String.length`) so a non-BMP emoji
 * (`String.codePointCount > 1`-position by Java char semantics) is treated as a single
 * code point. A 4-byte emoji whose code point would be position 81 is excluded whole;
 * an emoji whose code point is exactly position 80 is included whole.
 */
internal fun String.firstCodePoints(n: Int): String {
    if (n <= 0) return ""
    var cpCount = 0
    var i = 0
    while (i < length && cpCount < n) {
        val cp = codePointAt(i)
        i += Character.charCount(cp)
        cpCount++
    }
    return substring(0, i)
}
