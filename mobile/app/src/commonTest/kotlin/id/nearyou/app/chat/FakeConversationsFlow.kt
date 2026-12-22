package id.nearyou.app.chat

import kotlinx.coroutines.CompletableDeferred

/**
 * A [ConversationsFlow] test double mirroring `FakeGlobalTimelineFlow`: returns a configurable
 * [ConversationListOutcome], counts invocations, and (optionally) suspends from a given call so the
 * screen test can observe the initial-load skeleton / refresh. [loadGate], when set, holds each call until
 * completed (the in-flight window of a read whose result lands later). [responder], when set, answers instead of
 * [outcome], per query and cursor. [calls] records each request as (query, cursor). [unreadCount] answers the
 * Pesan badge read (`null` = a failed read), [unreadCountCalls] counts those reads, and [unreadGate], when set, holds
 * each of them until completed.
 */
class FakeConversationsFlow(
    var outcome: ConversationListOutcome = ConversationListOutcome.Loaded(emptyList(), null),
    private val suspendForever: Boolean = false,
    private val suspendFromCall: Int = Int.MAX_VALUE,
    var loadGate: CompletableDeferred<Unit>? = null,
) : ConversationsFlow {
    var loadInvocationCount: Int = 0
        private set

    val calls: MutableList<Pair<String?, String?>> = mutableListOf()

    var responder: (suspend (query: String?, cursor: String?) -> ConversationListOutcome)? = null

    override suspend fun loadPage(
        query: String?,
        cursor: String?,
    ): ConversationListOutcome {
        loadInvocationCount++
        calls += query to cursor
        responder?.let { return it(query, cursor) }
        if (suspendForever || loadInvocationCount >= suspendFromCall) CompletableDeferred<Unit>().await()
        // Snapshot before the gate: the server answered with the state at request time.
        val answer = outcome
        loadGate?.await()
        return answer
    }

    var unreadCount: Int? = 0
    var unreadGate: CompletableDeferred<Unit>? = null
    var unreadCountCalls: Int = 0
        private set

    override suspend fun unreadConversationCount(): Int? {
        unreadCountCalls++
        val answer = unreadCount
        unreadGate?.await()
        return answer
    }
}
