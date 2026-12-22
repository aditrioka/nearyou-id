package id.nearyou.app.chat

import id.nearyou.app.core.domain.chat.ChatMessageBroadcast
import id.nearyou.app.core.domain.chat.ChatRealtimeClient
import id.nearyou.app.core.domain.chat.PublishResult
import id.nearyou.app.core.domain.chat.ReadReceiptBroadcast
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Recording test double for [ChatRealtimeClient], shared by the broadcast and mark-read suites. Records every
 * `publish` and `publishReadReceipt` call. Per call kind it can return [PublishResult.Failure], throw, or run a hook
 * (the after-commit check reads the database from a separate connection inside the hook; the cancellation test
 * suspends in it).
 */
internal class FakeChatRealtimeClient(
    private val failureReason: String? = null,
    private val throwOnPublish: Throwable? = null,
    private val onPublish: (UUID, ChatMessageBroadcast) -> Unit = { _, _ -> },
    private val receiptFailureReason: String? = null,
    private val throwOnReceipt: Throwable? = null,
    private val onReceipt: suspend (UUID, ReadReceiptBroadcast) -> Unit = { _, _ -> },
) : ChatRealtimeClient {
    private val collected = ConcurrentLinkedQueue<Pair<UUID, ChatMessageBroadcast>>()
    private val receipts = ConcurrentLinkedQueue<Pair<UUID, ReadReceiptBroadcast>>()

    val invocations: List<Pair<UUID, ChatMessageBroadcast>>
        get() = collected.toList()

    val receiptInvocations: List<Pair<UUID, ReadReceiptBroadcast>>
        get() = receipts.toList()

    override suspend fun publish(
        conversationId: UUID,
        message: ChatMessageBroadcast,
    ): PublishResult {
        collected.add(conversationId to message)
        onPublish(conversationId, message)
        throwOnPublish?.let { throw it }
        return failureReason?.let { PublishResult.Failure(it) } ?: PublishResult.Success
    }

    override suspend fun publishReadReceipt(
        conversationId: UUID,
        receipt: ReadReceiptBroadcast,
    ): PublishResult {
        receipts.add(conversationId to receipt)
        onReceipt(conversationId, receipt)
        throwOnReceipt?.let { throw it }
        return receiptFailureReason?.let { PublishResult.Failure(it) } ?: PublishResult.Success
    }
}
