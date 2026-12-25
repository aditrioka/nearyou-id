package id.nearyou.app.chat

import kotlinx.coroutines.CompletableDeferred

/**
 * A configurable [ChatFlow] for ViewModel tests. [historyOutcomes] is a queue consumed one-per
 * [loadHistory] call (the last entry repeats once drained), so a test can script the initial load + a
 * resync. [sendOutcome] / [createOutcome] drive [send] / [createOrReturn]. Invocation counts let the
 * test assert resync-on-resubscribe + send-via-REST. [createGate], when set, suspends [createOrReturn]
 * until completed (the in-flight window a double-tap test needs); [createdRecipientIds] records each call.
 * [historyGate], when set, suspends [loadHistory] the same way (the in-flight window of a refresh).
 * [markReadConversationIds] records each [markRead] call; [markReadGate] holds one in flight.
 * [partnerOutcomes] is a queue consumed one-per [loadPartner] call (the last entry repeats); call n takes its outcome
 * first and then awaits `partnerGates[n-1]` when present, so a test can hold two reads and release them in any order.
 */
class FakeChatFlow(
    historyOutcomes: List<ChatThreadOutcome> = listOf(ChatThreadOutcome.Loaded(emptyList(), null)),
    var sendOutcome: SendOutcome =
        SendOutcome.Sent(
            ChatMessageDto(
                id = "server-1",
                conversationId = "c1",
                senderId = "viewer-1",
                content = "hi",
                createdAt = "2026-06-01T12:00:00Z",
            ),
        ),
    var createOutcome: CreateConversationOutcome = CreateConversationOutcome.Ready("c1"),
    var createGate: CompletableDeferred<Unit>? = null,
    var historyGate: CompletableDeferred<Unit>? = null,
    // chat-unread-badge: when set, suspends [markRead] until completed (the in-flight window a conflation test needs).
    var markReadGate: CompletableDeferred<Unit>? = null,
    // mobile-post-card-send-message: when set, suspends [send] until completed (observes the optimistic row).
    var sendGate: CompletableDeferred<Unit>? = null,
    partnerOutcomes: List<ThreadPartnerOutcome> = listOf(ThreadPartnerOutcome.Unavailable),
    val partnerGates: MutableList<CompletableDeferred<Unit>> = mutableListOf(),
) : ChatFlow {
    private val partnerQueue = ArrayDeque(partnerOutcomes)

    var loadPartnerCount: Int = 0
        private set

    override suspend fun loadPartner(conversationId: String): ThreadPartnerOutcome {
        loadPartnerCount++
        val outcome = if (partnerQueue.size > 1) partnerQueue.removeFirst() else partnerQueue.first()
        partnerGates.getOrNull(loadPartnerCount - 1)?.await()
        return outcome
    }

    private val queue = ArrayDeque(historyOutcomes)

    var loadHistoryCount: Int = 0
        private set
    var sendCount: Int = 0
        private set

    // Sends that ran to the end (past [sendGate]): proves the write survives a cleared VM.
    var sendCompletedCount: Int = 0
        private set
    val sentContents: MutableList<String?> = mutableListOf()

    // chat-embedded-posts: the send args captured so a test can assert an embed send carried the
    // expected conversation id + embedded_post_id (and no content).
    val sentConversationIds: MutableList<String> = mutableListOf()
    val sentEmbeddedPostIds: MutableList<String?> = mutableListOf()

    override suspend fun loadHistory(
        conversationId: String,
        cursor: String?,
    ): ChatThreadOutcome {
        loadHistoryCount++
        historyGate?.await()
        return if (queue.size > 1) queue.removeFirst() else queue.first()
    }

    override suspend fun send(
        conversationId: String,
        content: String?,
        embeddedPostId: String?,
    ): SendOutcome {
        sendCount++
        sentConversationIds.add(conversationId)
        sentContents.add(content)
        sentEmbeddedPostIds.add(embeddedPostId)
        sendGate?.await()
        sendCompletedCount++
        return sendOutcome
    }

    val createdRecipientIds: MutableList<String> = mutableListOf()

    override suspend fun createOrReturn(recipientUserId: String): CreateConversationOutcome {
        createdRecipientIds.add(recipientUserId)
        createGate?.await()
        return createOutcome
    }

    val markReadConversationIds: MutableList<String> = mutableListOf()

    // Runs at the start of each [markRead] call, so a test can see the thread's state when the mark is sent.
    var onMarkRead: () -> Unit = {}

    // Calls that ran to the end (past [markReadGate]): proves the must-complete write survives a cleared VM.
    var markReadCompletedCount: Int = 0
        private set

    override suspend fun markRead(conversationId: String): Boolean {
        markReadConversationIds.add(conversationId)
        onMarkRead()
        markReadGate?.await()
        markReadCompletedCount++
        return true
    }
}
