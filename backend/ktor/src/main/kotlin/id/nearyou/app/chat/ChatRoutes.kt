package id.nearyou.app.chat

import id.nearyou.app.auth.AUTH_PROVIDER_USER
import id.nearyou.app.auth.UserPrincipal
import id.nearyou.app.common.InvalidCursorException
import id.nearyou.app.core.domain.chat.ChatMessageBroadcast
import id.nearyou.app.core.domain.chat.ChatRealtimeClient
import id.nearyou.app.core.domain.chat.PublishResult
import id.nearyou.app.core.domain.chat.ReadReceiptBroadcast
import id.nearyou.app.guard.ContentEmptyException
import id.nearyou.app.guard.ContentLengthGuard
import id.nearyou.app.guard.ContentTooLongException
import id.nearyou.app.infra.otel.withSpan
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.text.Normalizer
import java.util.UUID

/**
 * `POST/GET /api/v1/conversations` + `GET/POST /api/v1/chat/{conversation_id}/messages`.
 *
 * Per `chat-foundation/specs/chat-conversations/spec.md`:
 *
 *  - **POST /api/v1/conversations** — create-or-return 1:1 conversation. 201 (new) / 200
 *    (existing) / 403 (block) / 400 (self-DM, malformed body) / 404 (recipient missing) /
 *    401 (unauth). The 201/200 differential is the ONLY observable difference between new
 *    and existing — the body shape is identical.
 *  - **GET /api/v1/conversations** — paginated active-participant list, ordered
 *    `last_message_at DESC NULLS LAST, created_at DESC`. Default 50, hard cap 100 (silent
 *    clamp, NOT 400). Malformed cursor → 400. `?q=` narrows it to partners whose username or display name
 *    contains the text (max 60 characters, else 400). Rows carry an optional `last_message` preview. A
 *    conversation without messages is listed only for its creator (chat-list-preview-search).
 *  - **GET /api/v1/conversations/{id}** — one active-participant conversation in the list-item shape;
 *    unknown or not-a-participant → bodiless 404 (no existence leak). Not block-filtered.
 *  - **PATCH /api/v1/chat/{id}/read** — marks the conversation read for the caller (their own
 *    `last_read_at`, and the shared `receipt_read_at` while their switch is on and no block exists).
 *    204 / bodiless 404 (unknown, never joined, or left — one shape, no existence leak) / 400
 *    (malformed UUID) / 401. Not rate-limited; a block never refuses it. May publish one
 *    `read_receipt` event after the commit (chat-read-receipts).
 *    Every list / by-id row carries the caller's `unread_count`.
 *  - **GET /api/v1/chat/{id}/messages** — paginated chat messages, `(created_at, id) DESC`
 *    composite cursor. Active-participant required (403 otherwise). Unknown conv → 404.
 *    Malformed UUID path → 400. Malformed cursor → 400. Default 50, hard cap 100. Carries
 *    `partner_read_through` when a read receipt applies (chat-read-receipts).
 *  - **POST /api/v1/chat/{id}/messages** — send message. 201 + canonical block (403) +
 *    length-guard (400) + active-participant (403) + unknown conv (404). Embed fields are
 *    silently ignored with a structured WARN log per ignored field.
 *
 * Block enforcement: send + create return 403 with body `{"error":"<canonical>"}`. List
 * endpoints DO NOT block-filter (per `docs/02-Product.md:234`).
 */
fun Application.chatRoutes(
    service: ChatService,
    contentGuard: ContentLengthGuard,
    chatRealtimeClient: ChatRealtimeClient,
) {
    routing {
        authenticate(AUTH_PROVIDER_USER) {
            post("/api/v1/conversations") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@post
                    }
                val body =
                    try {
                        call.receive<CreateConversationRequest>()
                    } catch (_: Exception) {
                        call.respondInvalidRequest("Request body must be JSON with `recipient_user_id`.")
                        return@post
                    }
                val recipientId =
                    parseUuid(body.recipientUserId) ?: run {
                        call.respondInvalidUuid("recipient_user_id must be a UUID.")
                        return@post
                    }
                when (val result = service.createConversation(principal.userId, recipientId)) {
                    is ChatService.CreateConversationResult.Created ->
                        call.respond(HttpStatusCode.Created, result.outcome.toResponse())
                    is ChatService.CreateConversationResult.Returned ->
                        call.respond(HttpStatusCode.OK, result.outcome.toResponse())
                    ChatService.CreateConversationResult.Blocked ->
                        call.respondBlocked()
                    ChatService.CreateConversationResult.SelfDm ->
                        call.respondInvalidRequest("recipient_user_id must differ from caller.")
                    ChatService.CreateConversationResult.RecipientNotFound ->
                        call.respond(HttpStatusCode.NotFound)
                }
            }

            get("/api/v1/conversations") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                val cursor: ConversationsCursor? =
                    try {
                        call.parameters["cursor"]?.let { decodeConversationsCursor(it) }
                    } catch (_: InvalidCursorException) {
                        call.respondInvalidCursor()
                        return@get
                    }
                val limit = clampLimit(call.parameters["limit"])
                // Postgres text cannot store U+0000, so a name never holds one (the ContentLengthGuard rule). The length
                // is checked before NFKC, which can lengthen a string.
                val rawQuery = call.parameters["q"]?.replace("\u0000", "")?.trim()
                if (rawQuery != null && rawQuery.codePointCount(0, rawQuery.length) > CONVERSATION_SEARCH_MAX) {
                    call.respondInvalidRequest("q must be at most $CONVERSATION_SEARCH_MAX characters.")
                    return@get
                }
                val query =
                    rawQuery
                        ?.let { Normalizer.normalize(it, Normalizer.Form.NFKC).trim().removePrefix("@").trim() }
                        ?.ifEmpty { null }
                val rows =
                    service.listMyConversations(
                        viewerId = principal.userId,
                        cursor = cursor,
                        limit = limit + 1,
                        query = query,
                    )
                val (page, next) =
                    if (rows.size > limit) {
                        val truncated = rows.take(limit)
                        val last = truncated.last()
                        truncated to
                            encodeConversationsCursor(
                                lastMessageAt = last.conversation.lastMessageAt,
                                createdAt = last.conversation.createdAt,
                                id = last.conversation.id,
                            )
                    } else {
                        rows to null
                    }
                call.respond(
                    ConversationListResponse(
                        conversations = page.map { it.toListItemDto() },
                        nextCursor = next,
                    ),
                )
            }

            // The Pesan nav badge (chat-bottom-nav-section). Not rate-limited, like the list and the notifications count:
            // one bounded read the app makes only at fixed moments (construction, push arrival, resume, leaving Pesan).
            // The constant segment wins over {conversation_id} below in Ktor's routing.
            get("/api/v1/conversations/unread-count") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                call.respond(UnreadConversationCountResponse(service.countUnreadConversations(principal.userId)))
            }

            // Single conversation by id (the actor-less chat_message_redacted deep-link resolves its thread
            // partner here). Unknown conversation and not-an-active-participant collapse to the same bodiless
            // 404 on THIS route (the messages route's 403-vs-404 split is chat-foundation's own contract). Not
            // block-filtered (history stays readable after a block, like the list).
            get("/api/v1/conversations/{conversation_id}") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                val conversationId =
                    parseUuid(call.parameters["conversation_id"]) ?: run {
                        call.respondInvalidUuid("conversation_id must be a UUID.")
                        return@get
                    }
                val row =
                    service.getMyConversation(viewerId = principal.userId, conversationId = conversationId) ?: run {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    }
                call.respond(row.toListItemDto())
            }

            patch("/api/v1/chat/{conversation_id}/read") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@patch
                    }
                val conversationId =
                    parseUuid(call.parameters["conversation_id"]) ?: run {
                        call.respondInvalidUuid("conversation_id must be a UUID.")
                        return@patch
                    }
                val marked =
                    service.markRead(viewerId = principal.userId, conversationId = conversationId) ?: run {
                        call.respond(HttpStatusCode.NotFound)
                        return@patch
                    }
                // After the commit, like the send route; a shadow-banned reader's reads stay hidden (design D5).
                val readThrough = marked.readThroughToPublish
                if (readThrough != null && !principal.isShadowBanned) {
                    publishReadReceipt(
                        chatRealtimeClient,
                        ReadReceiptBroadcast(conversationId, readerId = principal.userId, readThrough = readThrough),
                    )
                }
                call.respond(HttpStatusCode.NoContent)
            }

            get("/api/v1/chat/{conversation_id}/messages") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@get
                    }
                val conversationId =
                    parseUuid(call.parameters["conversation_id"]) ?: run {
                        call.respondInvalidUuid("conversation_id must be a UUID.")
                        return@get
                    }
                val cursor: MessagesCursor? =
                    try {
                        call.parameters["cursor"]?.let { decodeMessagesCursor(it) }
                    } catch (_: InvalidCursorException) {
                        call.respondInvalidCursor()
                        return@get
                    }
                val limit = clampLimit(call.parameters["limit"])
                val listed =
                    try {
                        service.listMessages(
                            conversationId = conversationId,
                            viewerId = principal.userId,
                            cursor = cursor,
                            limit = limit + 1,
                        )
                    } catch (_: ConversationNotFoundException) {
                        call.respond(HttpStatusCode.NotFound)
                        return@get
                    } catch (_: NotParticipantException) {
                        call.respond(HttpStatusCode.Forbidden)
                        return@get
                    }
                val rows = listed.rows
                val (page, next) =
                    if (rows.size > limit) {
                        val truncated = rows.take(limit)
                        val last = truncated.last()
                        truncated to encodeMessagesCursor(last.createdAt, last.id)
                    } else {
                        rows to null
                    }
                call.respond(
                    MessageListResponse(
                        messages = page.map { it.toJson() },
                        nextCursor = next,
                        // Formatted like a row's created_at, so the client compares the two directly.
                        partnerReadThrough = listed.partnerReadThrough?.toString(),
                    ),
                )
            }

            post("/api/v1/chat/{conversation_id}/messages") {
                val principal =
                    call.principal<UserPrincipal>() ?: run {
                        call.respond(HttpStatusCode.Unauthorized)
                        return@post
                    }
                val conversationId =
                    parseUuid(call.parameters["conversation_id"]) ?: run {
                        call.respondInvalidUuid("conversation_id must be a UUID.")
                        return@post
                    }
                // Rate limit gate (chat-rate-limit § Daily send-rate cap). MUST run BEFORE
                // JSON body parse / content guard / sendMessage so a Free attacker spamming
                // oversized payloads / non-existent conversation UUIDs / blocked recipients
                // still consumes daily slots and hits 429 at the cap (design.md Decision 5).
                when (val outcome = service.tryRateLimit(principal.userId, principal.subscriptionStatus)) {
                    is ChatService.RateLimitOutcome.RateLimited -> {
                        call.response.headers.append("Retry-After", outcome.retryAfterSeconds.toString())
                        call.respond(
                            HttpStatusCode.TooManyRequests,
                            mapOf("error" to mapOf("code" to "rate_limited")),
                        )
                        return@post
                    }
                    ChatService.RateLimitOutcome.Allowed -> Unit
                }
                val body =
                    try {
                        call.receive<SendMessageRequest>()
                    } catch (_: Exception) {
                        call.respondInvalidRequest("Request body must be JSON with a `content` string.")
                        return@post
                    }
                // chat-embedded-posts: an optional `embedded_post_id` accompanies the content. A
                // present-but-malformed value is a client bug → 400 (distinct from a valid-but-
                // unresolvable post-id, which the service maps to the constant 404 below).
                val embeddedPostId: UUID? =
                    body.embeddedPostId?.let {
                        parseUuid(it) ?: run {
                            call.respondInvalidUuid("embedded_post_id must be a UUID.")
                            return@post
                        }
                    }
                // Content is OPTIONAL when an embed is present (at-least-one-of guard). NFKC-
                // normalize + length-check when content is supplied; absent content and content
                // with no visible character (whitespace-only or invisible-only, per the guard)
                // become `null` (embed-only), whatever their length. Over-length content with a
                // visible character is rejected (400) even alongside a valid embed.
                val content: String? =
                    if (body.content.isNullOrBlank()) {
                        null
                    } else {
                        try {
                            contentGuard.enforce(CHAT_CONTENT_KEY, body.content)
                        } catch (_: ContentEmptyException) {
                            null
                        } catch (ex: ContentTooLongException) {
                            call.respondInvalidRequest("content exceeds the maximum of ${ex.limit} characters.")
                            return@post
                        }
                    }
                if (content == null && embeddedPostId == null) {
                    call.respondInvalidRequest("content or embedded_post_id is required.")
                    return@post
                }
                val row =
                    try {
                        service.sendMessage(
                            conversationId = conversationId,
                            senderId = principal.userId,
                            content = content,
                            embeddedPostId = embeddedPostId,
                            senderShadowBanned = principal.isShadowBanned,
                        )
                    } catch (_: ConversationNotFoundException) {
                        call.respond(HttpStatusCode.NotFound)
                        return@post
                    } catch (_: NotParticipantException) {
                        call.respond(HttpStatusCode.Forbidden)
                        return@post
                    } catch (_: BlockedException) {
                        call.respondBlocked()
                        return@post
                    } catch (_: EmbeddedPostNotFoundException) {
                        // Constant-404: a post the sender cannot see (blocked / shadow-banned /
                        // soft-deleted / non-existent) is indistinguishable from absent.
                        call.respondPostNotFound()
                        return@post
                    }
                // `embedded_post_snapshot` / `embedded_post_edit_id` are SERVER-derived — a
                // well-behaved client sends only `embedded_post_id`. Warn (don't reject) if a
                // client supplied either server-controlled field; the server's own values win.
                logClientSuppliedServerControlledEmbedFields(body, row.id)
                // Post-commit broadcast publish per `chat-realtime-broadcast` spec (design § D1
                // — await-inline on the request's coroutine context, NOT fire-and-forget).
                // Sender-side shadow-ban skip per spec § Publish-side shadow-ban skip: read
                // `viewer.isShadowBanned` from the request principal (auth-time SELECT;
                // mid-request staleness is design-accepted per § D2).
                //
                // @chat-shadow-ban-skip-couples: realtime-broadcast+notification-emit
                // Both ChatRealtimeClient.publish and NotificationEmitter.emit MUST skip
                // together when viewer.isShadowBanned is true. The emit-side skip lives
                // inside ChatService.sendMessage; this is the publish-side skip. Removing
                // one without the other breaks the symmetric privacy guarantee — see
                // chat-conversations spec § "Send-message endpoint" and chat-realtime-
                // broadcast spec § "Publish-side shadow-ban skip".
                if (!principal.isShadowBanned) {
                    publishBroadcast(chatRealtimeClient, conversationId, row)
                }
                call.respond(HttpStatusCode.Created, row.toJson())
            }
        }
    }
}

/**
 * Content-length guard key for the chat send path. Registered in
 * [id.nearyou.app.guard.installContentLengthGuard] with a 2000-char cap per
 * `docs/02-Product.md:319`.
 */
const val CHAT_CONTENT_KEY: String = "chat.content"

private const val MAX_PAGE: Int = 100
private const val DEFAULT_PAGE: Int = 50

/** Longest conversation search: the width of `users.username`, the wider of the two searched columns. */
private const val CONVERSATION_SEARCH_MAX: Int = 60

private val log = LoggerFactory.getLogger("id.nearyou.app.chat.ChatRoutes")

private fun parseUuid(raw: String?): UUID? = raw?.let { runCatching { UUID.fromString(it) }.getOrNull() }

private fun clampLimit(raw: String?): Int {
    val parsed = raw?.toIntOrNull() ?: DEFAULT_PAGE
    return parsed.coerceIn(1, MAX_PAGE)
}

private suspend fun ApplicationCall.respondInvalidUuid(message: String) {
    respond(
        HttpStatusCode.BadRequest,
        mapOf("error" to mapOf("code" to "invalid_uuid", "message" to message)),
    )
}

private suspend fun ApplicationCall.respondInvalidRequest(message: String) {
    respond(
        HttpStatusCode.BadRequest,
        mapOf("error" to mapOf("code" to "invalid_request", "message" to message)),
    )
}

private suspend fun ApplicationCall.respondInvalidCursor() {
    respond(
        HttpStatusCode.BadRequest,
        mapOf("error" to mapOf("code" to "invalid_cursor", "message" to "Cursor is malformed.")),
    )
}

private suspend fun ApplicationCall.respondBlocked() {
    respondText(
        text = """{"error":"$BLOCKED_BODY_TEXT"}""",
        contentType = ContentType.Application.Json,
        status = HttpStatusCode.Forbidden,
    )
}

/**
 * Constant-404 for an unresolvable `embedded_post_id` — the same body `GET /api/v1/posts/{id}`
 * returns for a non-existent post, so a forbidden post (blocked / shadow-banned author) is
 * indistinguishable from a non-existent one (`chat-embedded-posts` visibility requirement).
 */
private suspend fun ApplicationCall.respondPostNotFound() {
    respondText(
        text = """{"error":{"code":"post_not_found"}}""",
        contentType = ContentType.Application.Json,
        status = HttpStatusCode.NotFound,
    )
}

/**
 * Invoke [ChatRealtimeClient.publish] post-commit and translate the result into the
 * `chat-realtime-broadcast` spec's WARN-log contract on failure paths. Per design § D3,
 * a failed publish does NOT change HTTP semantics — the persisted `chat_messages` row +
 * `conversations.last_message_at` UPDATE remain; the response is still 201; mobile REST
 * resync recovers a missed broadcast.
 *
 * On [PublishResult.Failure], `error_class = result.reason` (the fully-qualified class
 * name of the last exception captured during the adapter's retry loop, per design § D12).
 * On a thrown `Throwable` that escapes the adapter, the catch block logs
 * `error_class = throwable::class.qualifiedName` for symmetry.
 */
internal suspend fun publishBroadcast(
    chatRealtimeClient: ChatRealtimeClient,
    conversationId: UUID,
    row: ChatMessageRow,
) {
    val broadcast =
        ChatMessageBroadcast(
            id = row.id,
            conversationId = row.conversationId,
            senderId = row.senderId,
            content = row.content,
            // chat-embedded-posts: populated for an embed message, present-with-null for a
            // plain message (the row's embed fields are NULL on a plain send).
            embeddedPostId = row.embeddedPostId,
            embeddedPostSnapshot = row.embeddedPostSnapshot,
            embeddedPostEditId = row.embeddedPostEditId,
            createdAt = row.createdAt,
            redactedAt = row.redactedAt,
        )
    // Per `chat-realtime-broadcast` spec § "Structured WARN log on publish
    // failure" (the OTel-foundation amendment): the publish call is wrapped
    // in `:infra:otel`'s `withSpan(...)` helper. On a `PublishResult.Failure`
    // OR a thrown Throwable post-tx-commit, the surrounding span is set to
    // ERROR + records a `chat_realtime_publish_failed` event whose
    // attributes match the WARN log's fields. The caller-provided
    // attributes carry conversation_id + message_id (UUIDs are primary
    // keys per spec § "Mandatory span attributes" — acceptable in attrs).
    // CancellationException remains re-thrown without a WARN log per the
    // existing crash-window contract.
    withSpan(
        name = "chat.realtime.publish",
        attributes =
            mapOf(
                "conversation_id" to conversationId.toString(),
                "message_id" to row.id.toString(),
                // Spec § Channel name format: the publisher channel identifier is
                // `realtime:conversation:<id>` — the attr must match what's on the wire
                // or trace debugging chases a channel that doesn't exist.
                "supabase.realtime.channel" to "realtime:conversation:$conversationId",
            ),
    ) {
        val result =
            try {
                chatRealtimeClient.publish(conversationId, broadcast)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // Coroutine cancellation (typically: client disconnected mid-publish) —
                // propagate so the request scope tears down per the standard
                // structured-concurrency contract. Per `chat-realtime-broadcast` spec
                // § "Coroutine cancellation behavior" the WARN log MUST NOT fire on
                // this path. withSpan's try/finally records exception + sets ERROR
                // status via its standard re-throw handler.
                throw ce
            } catch (t: Throwable) {
                log.warn(
                    "event=chat_realtime_publish_failed conversation_id={} message_id={} error_class={}",
                    conversationId,
                    row.id,
                    t.javaClass.name,
                )
                // Record the exception + status manually (rather than re-throwing
                // through withSpan) so HTTP semantics are unchanged: a publish
                // exception persists the row + returns 201 per design § D3.
                recordChatPublishFailureEvent(t.javaClass.name, recordException = t)
                return@withSpan
            }
        if (result is PublishResult.Failure) {
            log.warn(
                "event=chat_realtime_publish_failed conversation_id={} message_id={} error_class={}",
                conversationId,
                row.id,
                result.reason,
            )
            recordChatPublishFailureEvent(result.reason, recordException = null)
        }
    }
}

/**
 * Mark-read's post-commit `read_receipt` publish (`chat-realtime-broadcast` § "Read-receipt event on the conversation
 * channel"): the same span name and failure handling as [publishBroadcast], with `realtime.event = "read_receipt"` and
 * the `chat_read_receipt_publish_failed` WARN. The span carries no user id and no cursor value. The 204 stands.
 */
internal suspend fun publishReadReceipt(
    chatRealtimeClient: ChatRealtimeClient,
    receipt: ReadReceiptBroadcast,
) {
    val conversationId = receipt.conversationId
    withSpan(
        name = "chat.realtime.publish",
        attributes =
            mapOf(
                "conversation_id" to conversationId.toString(),
                "supabase.realtime.channel" to "realtime:conversation:$conversationId",
                "realtime.event" to "read_receipt",
            ),
    ) {
        val result =
            try {
                chatRealtimeClient.publishReadReceipt(conversationId, receipt)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // Client disconnected after the commit: the cursors stay moved, no WARN (as the send route).
                throw ce
            } catch (t: Throwable) {
                log.warn(
                    "event=chat_read_receipt_publish_failed conversation_id={} error_class={}",
                    conversationId,
                    t.javaClass.name,
                )
                recordChatPublishFailureEvent(t.javaClass.name, recordException = t, event = READ_RECEIPT_PUBLISH_FAILED)
                return@withSpan
            }
        if (result is PublishResult.Failure) {
            log.warn(
                "event=chat_read_receipt_publish_failed conversation_id={} error_class={}",
                conversationId,
                result.reason,
            )
            recordChatPublishFailureEvent(result.reason, recordException = null, event = READ_RECEIPT_PUBLISH_FAILED)
        }
    }
}

private const val CHAT_PUBLISH_FAILED = "chat_realtime_publish_failed"
private const val READ_RECEIPT_PUBLISH_FAILED = "chat_read_receipt_publish_failed"

/**
 * Best-effort span-event recording for publish failure. Sets the surrounding
 * span to ERROR status, records the exception when provided, and adds the
 * `chat_realtime_publish_failed` event with `error.type` matching the WARN
 * log's `error_class` field. Wrapped in a swallow try/catch so a degraded
 * SDK cannot block the surrounding return.
 */
private fun recordChatPublishFailureEvent(
    errorClass: String,
    recordException: Throwable?,
    event: String = CHAT_PUBLISH_FAILED,
) {
    try {
        val span = io.opentelemetry.api.trace.Span.current()
        if (recordException != null) {
            span.recordException(recordException)
        }
        span.addEvent(
            event,
            io.opentelemetry.api.common.Attributes.builder()
                .put("event", event)
                .put("error.type", errorClass)
                .build(),
        )
        span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR)
    } catch (_: Throwable) {
        // Observability failure MUST NOT block the publish path.
    }
}

/**
 * `embedded_post_snapshot` and `embedded_post_edit_id` are SERVER-derived (built from the
 * resolved post). A well-behaved client sends only `embedded_post_id`; if a client supplies
 * either server-controlled field we ignore it (the server's value wins) but log a structured
 * WARN per field so a misbehaving client is observable.
 */
private fun logClientSuppliedServerControlledEmbedFields(
    body: SendMessageRequest,
    messageId: UUID,
) {
    if (body.embeddedPostSnapshot != null) {
        log.warn(
            "event=chat_send_client_supplied_server_field field=embedded_post_snapshot message_id={}",
            messageId,
        )
    }
    if (body.embeddedPostEditId != null) {
        log.warn(
            "event=chat_send_client_supplied_server_field field=embedded_post_edit_id message_id={}",
            messageId,
        )
    }
}

// ---- DTO converters ----------------------------------------------------------

private fun CreateConversationOutcome.toResponse(): CreateConversationResponse =
    CreateConversationResponse(
        conversation = conversation.toDto(),
        participants = participants.map { it.toDto() },
    )

private fun ConversationRow.toDto(): ConversationDto =
    ConversationDto(
        id = id.toString(),
        createdAt = createdAt.toString(),
        lastMessageAt = lastMessageAt?.toString(),
    )

private fun ParticipantRow.toDto(): ParticipantDto =
    ParticipantDto(
        userId = userId.toString(),
        slot = slot,
        joinedAt = joinedAt.toString(),
        leftAt = leftAt?.toString(),
    )

private fun ConversationListRow.toListItemDto(): ConversationListItemDto =
    ConversationListItemDto(
        conversation = conversation.toDto(),
        partner =
            PartnerProfileDto(
                id = partnerId.toString(),
                username = partnerUsername,
                displayName = partnerDisplayName,
                isPremium = partnerIsPremium,
                locationCity = partnerLocationCity,
            ),
        unreadCount = unreadCount,
        lastMessage =
            lastMessage?.let {
                LastMessageDto(
                    content = it.content,
                    createdAt = it.createdAt.toString(),
                    isOwn = it.isOwn,
                    isRedacted = it.isRedacted,
                )
            },
    )

private fun ChatMessageRow.toJson(): JsonObject =
    chatMessageJson(
        id = id.toString(),
        conversationId = conversationId.toString(),
        senderId = senderId.toString(),
        content = content,
        createdAt = createdAt.toString(),
        redactedAt = redactedAt?.toString(),
        embeddedPostId = embeddedPostId?.toString(),
        embeddedPostSnapshot = embeddedPostSnapshot,
        embeddedPostEditId = embeddedPostEditId?.toString(),
    )
