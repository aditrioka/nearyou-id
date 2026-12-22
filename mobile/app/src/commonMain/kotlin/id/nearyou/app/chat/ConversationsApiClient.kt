package id.nearyou.app.chat

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

/**
 * One conversation row, mirroring the SHIPPED backend `ConversationDto`
 * (`backend/ktor/.../chat/ChatDtos.kt`). **Casing pinned to the wire (design D9):** `id` is bare;
 * `created_at` / `last_message_at` are `@SerialName` snake_case (verified 2026-06-13 against the
 * deployed handler — see PR body wire-verification note). `last_message_at` is nullable (a freshly
 * created conversation with no messages yet).
 */
@Serializable
data class ConversationDto(
    val id: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("last_message_at") val lastMessageAt: String? = null,
)

/**
 * The OTHER participant's profile, mirroring the shipped `PartnerProfileDto`. A shadow-banned or
 * deleted partner is masked server-side via `LEFT JOIN visible_users` + COALESCE placeholders
 * (`username = 'akun_dihapus'`, `display_name = 'Akun Dihapus'`, `is_premium = FALSE`) — the row still
 * surfaces, only the identity is hidden. [id] is the partner's user UUID (PII) and MUST NOT be rendered
 * or carried into UI state / the back stack, with two exceptions (`chat-thread-header-menu`): the thread's one-shot
 * profile target, and `ProfileRoute`, whose resource key it already is.
 */
@Serializable
data class PartnerProfileDto(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("is_premium") val isPremium: Boolean,
    /** The partner's public city, only on the by-id read (`chat-thread-header-menu`); null when absent. */
    @SerialName("location_city") val locationCity: String? = null,
)

/**
 * One conversation-list item, mirroring the shipped `ConversationListItemDto` — a **NESTED** shape
 * (`{ "conversation": {…}, "partner": {…}, "unread_count": n }`), NOT a flattened row. A test asserts the nesting
 * parses field-by-field (the Nearby D10 casing trap). [unreadCount] is the caller's item-level unread count
 * (`chat-unread-badge`; capped at 100 server-side), 0 when absent.
 */
@Serializable
data class ConversationListItemDto(
    val conversation: ConversationDto,
    val partner: PartnerProfileDto,
    @SerialName("unread_count") val unreadCount: Int = 0,
    /** The newest message the caller may see (`chat-list-preview-search`); null when there is none. */
    @SerialName("last_message") val lastMessage: LastMessageDto? = null,
)

/**
 * A row's last-message preview, mirroring the shipped `LastMessageDto`. [content] is cut to 100 characters server-side
 * and absent for a redacted message and for a shared post without text, so "no content and not redacted" means a
 * shared post.
 */
@Serializable
data class LastMessageDto(
    val content: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("is_own") val isOwn: Boolean,
    @SerialName("is_redacted") val isRedacted: Boolean,
)

/**
 * The list-conversations envelope, mirroring the shipped `ConversationListResponse`: `conversations`
 * + a `@SerialName("next_cursor")` snake_case cursor (UNLIKE the timelines' bare camelCase
 * `nextCursor` — the same wire that bit Nearby). `next_cursor` tolerates absence/null.
 */
@Serializable
data class ConversationListResponseDto(
    val conversations: List<ConversationListItemDto>,
    @SerialName("next_cursor") val nextCursor: String? = null,
)

/** `GET /api/v1/conversations/unread-count`: conversations with unread messages, capped at 100 ("100 or more"). */
@Serializable
data class UnreadConversationCountDto(
    val count: Int,
)

/** `POST /api/v1/conversations` body — `{ "recipient_user_id": "<uuid>" }` (shipped `recipient_user_id`). */
@Serializable
data class CreateConversationRequestDto(
    @SerialName("recipient_user_id") val recipientUserId: String,
)

/**
 * The create-or-return 201/200 body, mirroring the shipped `CreateConversationResponse`
 * (`{ "conversation": {…}, "participants": [...] }`). Only the conversation [id] is load-bearing for
 * the mobile flow (navigate to the thread); `participants` is tolerated-and-ignored via the shared
 * `Json`'s `ignoreUnknownKeys`.
 */
@Serializable
data class CreatedConversationDto(
    val conversation: ConversationDto,
)

/** Low-level result of a list-conversations fetch (mirrors `GlobalApiResult`). Non-2xx is a VALUE. */
sealed interface ConversationsApiResult {
    data class Success(val body: ConversationListResponseDto) : ConversationsApiResult

    data class HttpError(val status: Int) : ConversationsApiResult

    data class NetworkError(val cause: Throwable) : ConversationsApiResult
}

/**
 * Low-level result of `GET /api/v1/conversations/{id}` (one conversation + its partner, the list-item shape).
 * `200` → [Success]; the server's bodiless 404 (unknown, or the caller is not an active participant), any other
 * non-200, a transport failure, or an unparseable body → [Unavailable]. Non-2xx is a VALUE.
 */
sealed interface ConversationByIdResult {
    data class Success(val body: ConversationListItemDto) : ConversationByIdResult

    /** [status] = the HTTP status of a non-200 (404 is the expected "left / unknown" case), or null for a
     *  transport failure or an unparseable body — so the caller's diagnostic can tell the two apart. */
    data class Unavailable(val status: Int?) : ConversationByIdResult
}

/**
 * Low-level result of a create-or-return call. The 201 (new) / 200 (existing) split is preserved as
 * two distinct members even though the mobile flow treats both as "navigate to the thread" — so the
 * MockEngine test can assert the differential. 400 → [SelfConversation], 404 → [RecipientNotFound]
 * (the distinct split per tasks 6.2/12.2), 403 → [Blocked]; other non-2xx → [HttpError]; transport →
 * [NetworkError]. A non-2xx is a VALUE, never a thrown exception.
 */
sealed interface CreateConversationApiResult {
    data class Created(val body: CreatedConversationDto) : CreateConversationApiResult

    data class Returned(val body: CreatedConversationDto) : CreateConversationApiResult

    data object Blocked : CreateConversationApiResult

    data object SelfConversation : CreateConversationApiResult

    data object RecipientNotFound : CreateConversationApiResult

    data class HttpError(val status: Int) : CreateConversationApiResult

    data class NetworkError(val cause: Throwable) : CreateConversationApiResult
}

/**
 * Thin wrapper over the shared [HttpClient] for `GET/POST /api/v1/conversations`. The Bearer
 * `Authorization` header + 401 refresh are owned by the shipped `Auth` plugin — this client MUST NOT
 * reimplement them. NO `X-Session-Id` header (the conversation endpoints are not session-soft-capped).
 * MUST NOT `println`/log bodies (they carry the partner's profile + the `recipient_user_id` UUID).
 */
class ConversationsApiClient(
    private val client: HttpClient,
) {
    /** One page of the caller's conversations; [query] narrows them to partners whose name contains it. */
    suspend fun getConversations(
        query: String? = null,
        cursor: String? = null,
    ): ConversationsApiResult {
        val response: HttpResponse =
            try {
                client.get("/api/v1/conversations") {
                    query?.let { parameter("q", it) }
                    cursor?.let { parameter("cursor", it) }
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                return ConversationsApiResult.NetworkError(cause)
            }
        if (response.status == HttpStatusCode.OK) {
            return try {
                ConversationsApiResult.Success(response.body<ConversationListResponseDto>())
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                ConversationsApiResult.NetworkError(cause)
            }
        }
        return ConversationsApiResult.HttpError(status = response.status.value)
    }

    /** The Pesan nav badge number; `null` on any failure (transport, non-200, undecodable body), so the shell keeps its value. */
    suspend fun getUnreadConversationCount(): Int? {
        val response: HttpResponse =
            try {
                client.get("/api/v1/conversations/unread-count")
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                return null
            }
        if (response.status != HttpStatusCode.OK) return null
        return try {
            response.body<UnreadConversationCountDto>().count
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Throwable) {
            null
        }
    }

    /** One of the caller's conversations by id (the actor-less `chat_message_redacted` deep-link's partner read). */
    suspend fun getConversation(conversationId: String): ConversationByIdResult {
        val response: HttpResponse =
            try {
                client.get("/api/v1/conversations/$conversationId")
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Throwable) {
                return ConversationByIdResult.Unavailable(status = null)
            }
        if (response.status != HttpStatusCode.OK) return ConversationByIdResult.Unavailable(response.status.value)
        return try {
            ConversationByIdResult.Success(response.body<ConversationListItemDto>())
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Throwable) {
            ConversationByIdResult.Unavailable(status = null)
        }
    }

    suspend fun createOrReturnConversation(recipientUserId: String): CreateConversationApiResult {
        val response: HttpResponse =
            try {
                client.post("/api/v1/conversations") {
                    contentType(ContentType.Application.Json)
                    setBody(CreateConversationRequestDto(recipientUserId = recipientUserId))
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Throwable) {
                return CreateConversationApiResult.NetworkError(cause)
            }
        return when (response.status.value) {
            201 -> parseCreated(response) { CreateConversationApiResult.Created(it) }
            200 -> parseCreated(response) { CreateConversationApiResult.Returned(it) }
            403 -> CreateConversationApiResult.Blocked
            400 -> CreateConversationApiResult.SelfConversation
            404 -> CreateConversationApiResult.RecipientNotFound
            else -> CreateConversationApiResult.HttpError(status = response.status.value)
        }
    }

    private suspend fun parseCreated(
        response: HttpResponse,
        wrap: (CreatedConversationDto) -> CreateConversationApiResult,
    ): CreateConversationApiResult =
        try {
            wrap(response.body<CreatedConversationDto>())
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Throwable) {
            // A 2xx whose body fails to parse is a transport/contract failure, not a success.
            CreateConversationApiResult.NetworkError(cause)
        }
}
