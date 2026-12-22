package id.nearyou.app.chat

/**
 * Orchestrates the chat-thread operations (design D4/D9): delegates to [messagesApiClient] (history +
 * send) and [conversationsApiClient] (create-or-return), mapping each low-level `*ApiResult` to EXACTLY
 * one sealed outcome member, keyed on the HTTP **status**, with no generic "failed" wildcard. A
 * stateless Koin singleton (every method takes its ids), so `single<ChatFlow> { get<ChatRepository>() }`
 * is safe.
 *
 * `401` is delegated to the shipped `Auth` plugin (this repository MUST NOT reimplement token refresh /
 * re-route) — it only maps a terminal 401 to the neutral `SessionExpired` outcome. The [diagnosticLog]
 * sink is coordinate-free by construction — only status/code primitives are passed (never a body,
 * token, message content, or UUID).
 */
class ChatRepository(
    private val messagesApiClient: ChatMessagesApiClient,
    private val conversationsApiClient: ConversationsApiClient,
    private val diagnosticLog: (status: Int) -> Unit = {},
) : ChatFlow {
    override suspend fun loadHistory(
        conversationId: String,
        cursor: String?,
    ): ChatThreadOutcome =
        when (val result = messagesApiClient.getMessages(conversationId, cursor)) {
            is ChatMessagesApiResult.Success ->
                ChatThreadOutcome.Loaded(
                    messages = result.body.messages,
                    nextCursor = result.body.nextCursor,
                    partnerReadThrough = result.body.partnerReadThrough,
                )
            is ChatMessagesApiResult.NetworkError -> ChatThreadOutcome.NetworkError
            is ChatMessagesApiResult.HttpError ->
                when {
                    result.status == 401 -> ChatThreadOutcome.SessionExpired
                    // 400 (cursor/UUID) / 403 (not a participant) / 404 (unknown conv) — retryable, logged.
                    result.status == 400 || result.status == 403 || result.status == 404 -> {
                        diagnosticLog(result.status)
                        ChatThreadOutcome.Error
                    }
                    result.status in 500..599 -> ChatThreadOutcome.NetworkError
                    else -> ChatThreadOutcome.NetworkError
                }
        }

    override suspend fun send(
        conversationId: String,
        content: String?,
        embeddedPostId: String?,
    ): SendOutcome =
        when (val result = messagesApiClient.sendMessage(conversationId, content, embeddedPostId)) {
            is SendMessageApiResult.Created -> SendOutcome.Sent(result.message)
            is SendMessageApiResult.NetworkError -> SendOutcome.NetworkError
            is SendMessageApiResult.HttpError ->
                when {
                    result.status == 401 -> SendOutcome.SessionExpired
                    result.status == 403 -> SendOutcome.Blocked
                    result.status == 400 -> SendOutcome.TooLong
                    // The Free 50/day cap — mapped once here so every send caller (thread + share picker)
                    // surfaces the cap dialog, never the retryable fallthrough.
                    result.status == 429 -> SendOutcome.RateLimited(result.retryAfterSeconds ?: 0L)
                    // 404 unknown conversation / other non-2xx — retryable, logged.
                    result.status in 500..599 -> SendOutcome.NetworkError
                    else -> {
                        diagnosticLog(result.status)
                        SendOutcome.Error
                    }
                }
        }

    override suspend fun markRead(conversationId: String): Boolean {
        val status = messagesApiClient.markRead(conversationId)
        if (status == HTTP_NO_CONTENT) return true
        // 404 (left / unknown) / 5xx / transport (status -1) — logged by status only, no UI.
        diagnosticLog(status ?: -1)
        return false
    }

    override suspend fun loadPartner(conversationId: String): ThreadPartnerOutcome =
        when (val result = conversationsApiClient.getConversation(conversationId)) {
            is ConversationByIdResult.Success ->
                result.body.partner.let {
                    ThreadPartnerOutcome.Loaded(
                        ThreadPartner(it.id, it.username, it.displayName, it.isPremium, it.locationCity),
                    )
                }
            is ConversationByIdResult.Unavailable -> {
                // Status only (-1 = transport / unparseable body).
                diagnosticLog(result.status ?: -1)
                ThreadPartnerOutcome.Unavailable
            }
        }

    override suspend fun createOrReturn(recipientUserId: String): CreateConversationOutcome =
        when (val result = conversationsApiClient.createOrReturnConversation(recipientUserId)) {
            is CreateConversationApiResult.Created -> CreateConversationOutcome.Ready(result.body.conversation.id)
            is CreateConversationApiResult.Returned -> CreateConversationOutcome.Ready(result.body.conversation.id)
            CreateConversationApiResult.Blocked -> CreateConversationOutcome.Blocked
            CreateConversationApiResult.SelfConversation -> CreateConversationOutcome.SelfConversation
            CreateConversationApiResult.RecipientNotFound -> CreateConversationOutcome.RecipientNotFound
            is CreateConversationApiResult.NetworkError -> CreateConversationOutcome.NetworkError
            is CreateConversationApiResult.HttpError ->
                when {
                    result.status == 401 -> CreateConversationOutcome.SessionExpired
                    result.status in 500..599 -> CreateConversationOutcome.NetworkError
                    else -> {
                        diagnosticLog(result.status)
                        CreateConversationOutcome.Error
                    }
                }
        }

    private companion object {
        const val HTTP_NO_CONTENT: Int = 204
    }
}
