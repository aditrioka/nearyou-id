package id.nearyou.app.notifications

import id.nearyou.app.post.PostTargetResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

/**
 * Test-only [NotificationsFlow] for screen / ViewModel / shell tests (mirrors `FakeGlobalTimelineFlow`).
 * Returns a pre-programmed [NotificationsOutcome] + unread count + mark-read / mark-all-read results, and
 * counts invocations so a test can assert (re-)invocation. With [suspendForever] = true `loadFirstPage`
 * never returns (the screen stays in-flight → the Loading state is assertable). With [suspendFromCall] = N,
 * only the Nth (and later) call suspends forever — so the FIRST load can complete and a subsequent
 * `reload()` can be observed mid-flight (`isRefreshing = true`, the prior outcome retained), letting a test
 * assert load-more is suppressed during a refresh. With [failWith] set, `loadFirstPage` throws it after
 * counting (the VM maps that to the retryable error state).
 *
 * [loadMorePages] is the queue of pages `loadMore` returns in order (each [NotificationsOutcome.Loaded]
 * appends; a non-`Loaded` raises the error footer); it defaults to an end page (empty + null cursor) so a
 * test that programs no pages still terminates. [loadMoreCalls] records each load-more cursor so a test can
 * assert the retained cursor is fetched. [responder], when set, answers both reads instead, per cursor (`null` = page 1).
 *
 * [markReadResult] / [markReadThrows] drive the optimistic-mark-read paths (204 keep / 404 keep / explicit
 * Failed revert / transport-throw revert); [markAllReadResult] drives mark-all-read (success keep / Failed
 * revert).
 */
class FakeNotificationsFlow(
    /** What `loadFirstPage` returns; a `var` so a test can change the server's answer between loads (STG-45). */
    var outcome: NotificationsOutcome = NotificationsOutcome.Loaded(emptyList(), null),
    private val suspendForever: Boolean = false,
    private val suspendFromCall: Int = Int.MAX_VALUE,
    private val failWith: Throwable? = null,
    var unreadCountValue: Long? = 0L,
    private val markReadResult: MarkReadResult = MarkReadResult.Acknowledged,
    private val markReadThrows: Throwable? = null,
    private val markAllReadResult: MarkAllReadResult = MarkAllReadResult.Success(0),
    private val postTargetResolution: PostTargetResolution =
        PostTargetResolution.Resolved(
            postId = "22222222-2222-2222-2222-222222222222",
            authorUsername = "budi",
            authorDisplayName = "Budi",
            content = "halo dunia",
            cityName = "Jakarta",
            createdAtIso = "2026-05-31T10:00:00Z",
            likedByViewer = false,
            replyCount = 3,
            likeCount = 12,
            imageUrl = null,
            authorIsPremium = false,
        ),
    private val partnerResolution: PartnerResolution =
        PartnerResolution.Resolved(username = "budi", displayName = "Budi"),
    /** What `resolveReplyParent` returns (the reply-target parent read); defaults to the post fixture. */
    private val replyParentResolution: PostTargetResolution? = null,
    /** What `resolveConversationPartner` returns (the actor-less redacted-chat partner read). */
    private val conversationPartnerResolution: PartnerResolution =
        PartnerResolution.Resolved(username = "sari", displayName = "Sari", isPremium = true),
    /** When non-null, the `resolvePostTarget` call with THIS 1-based index suspends forever (the
     *  supersede/cancel test taps a second row while the first resolution is in flight). */
    private val suspendResolveOnCall: Int? = null,
    loadMorePages: List<NotificationsOutcome> = emptyList(),
) : NotificationsFlow {
    var loadInvocationCount: Int = 0
        private set

    var unreadCountInvocationCount: Int = 0
        private set

    /** When set, [unreadCount] suspends on it after counting the call (an in-flight read a test controls). */
    var unreadCountGate: CompletableDeferred<Unit>? = null

    /** When set, [loadFirstPage] suspends on it after counting the call (an in-flight load a test releases). */
    var loadGate: CompletableDeferred<Unit>? = null

    val markReadIds: MutableList<String> = mutableListOf()

    var markAllReadInvocationCount: Int = 0
        private set

    private val pages = ArrayDeque(loadMorePages)

    /** Records the cursor of each [loadMore] call so a test can assert the retained cursor is fetched. */
    val loadMoreCalls: MutableList<String> = mutableListOf()

    var responder: (suspend (cursor: String?) -> NotificationsOutcome)? = null

    /** Answers like the server from now on: [rows] (newest first) in pages of 20, the last row's time as the cursor. */
    fun serve(rows: List<NotificationDto>) {
        responder = { cursor -> pageOf(rows, cursor) }
    }

    override suspend fun loadFirstPage(): NotificationsOutcome {
        loadInvocationCount++
        responder?.let { return it(null) }
        if (suspendForever || loadInvocationCount >= suspendFromCall) awaitCancellation()
        loadGate?.await()
        failWith?.let { throw it }
        return outcome
    }

    override suspend fun loadMore(cursor: String): NotificationsOutcome {
        loadMoreCalls += cursor
        responder?.let { return it(cursor) }
        // Default to an end page (empty + null cursor) so a test that programs no pages still terminates.
        return if (pages.isEmpty()) NotificationsOutcome.Loaded(emptyList(), null) else pages.removeFirst()
    }

    override suspend fun unreadCount(): Long? {
        unreadCountInvocationCount++
        unreadCountGate?.await()
        return unreadCountValue
    }

    override suspend fun markRead(id: String): MarkReadResult {
        markReadIds.add(id)
        markReadThrows?.let { throw it }
        return markReadResult
    }

    /** When set, [markAllRead] suspends on it after counting the call: the server has done it, the answer is on its way. */
    var markAllReadGate: CompletableDeferred<Unit>? = null

    override suspend fun markAllRead(): MarkAllReadResult {
        markAllReadInvocationCount++
        markAllReadGate?.await()
        return markAllReadResult
    }

    /** Records each resolved post id so a test can assert the fetch fired for the tapped row's target. */
    val resolvePostTargetIds: MutableList<String> = mutableListOf()

    /** Records each resolved partner (actor) id so a test can assert the chat partner fetch fired. */
    val resolvePartnerIds: MutableList<String> = mutableListOf()

    /** How many hung (`suspendResolveOnCall`) resolutions were CANCELLED — proves a supersede cancels the job. */
    var cancelledResolves: Int = 0
        private set

    override suspend fun resolvePostTarget(postId: String): PostTargetResolution {
        resolvePostTargetIds += postId
        if (resolvePostTargetIds.size == suspendResolveOnCall) {
            try {
                awaitCancellation()
            } finally {
                cancelledResolves++
            }
        }
        return postTargetResolution
    }

    override suspend fun resolvePartner(userId: String): PartnerResolution {
        resolvePartnerIds += userId
        return partnerResolution
    }

    /** Records each reply id whose parent was resolved (the reply-target deep-link read). */
    val resolveReplyParentIds: MutableList<String> = mutableListOf()

    /** Records each conversation id whose partner was resolved (the actor-less redacted-chat read). */
    val resolveConversationPartnerIds: MutableList<String> = mutableListOf()

    override suspend fun resolveReplyParent(replyId: String): PostTargetResolution {
        resolveReplyParentIds += replyId
        return replyParentResolution ?: postTargetResolution
    }

    override suspend fun resolveConversationPartner(conversationId: String): PartnerResolution {
        resolveConversationPartnerIds += conversationId
        return conversationPartnerResolution
    }
}

/** The page of [rows] (newest first) after [cursor], as the server cuts it. */
fun pageOf(
    rows: List<NotificationDto>,
    cursor: String?,
): NotificationsOutcome.Loaded {
    val rest = rows.filter { cursor == null || it.createdAt < cursor }
    val page = rest.take(NOTIFICATIONS_PAGE)
    return NotificationsOutcome.Loaded(page, if (rest.size > page.size) page.last().createdAt else null)
}

/** The server's page size. */
const val NOTIFICATIONS_PAGE: Int = 20

/** A row of a long history by actor `NOTIF_<age>`; a higher [age] is older, so a row newer than row 0 has a negative one. */
fun agedNotification(
    age: Int,
    readAt: String? = null,
): NotificationDto =
    fakeNotification(
        id = "n$age",
        createdAt = Instant.fromEpochSeconds(1_780_000_000L - age * 60).toString(),
        readAt = readAt,
        actorDisplayName = "NOTIF_$age",
    )

/** Shared fixture: a fully-populated notification (incl. the PII fields + a `post_excerpt` body_data) for
 *  projection / row-render tests. Defaults to an UNREAD `post_liked` with the canonical excerpt. */
fun fakeNotification(
    id: String = "n1",
    type: String = "post_liked",
    actorUserId: String? = "11111111-1111-1111-1111-111111111111",
    targetType: String? = "post",
    targetId: String? = "22222222-2222-2222-2222-222222222222",
    bodyData: JsonElement = buildJsonObject { put("post_excerpt", "halo dunia") },
    createdAt: String = "2026-05-31T10:00:00Z",
    readAt: String? = null,
    actorUsername: String? = null,
    actorDisplayName: String? = null,
): NotificationDto =
    NotificationDto(
        id = id,
        type = type,
        actorUserId = actorUserId,
        targetType = targetType,
        targetId = targetId,
        bodyData = bodyData,
        createdAt = createdAt,
        readAt = readAt,
        actorUsername = actorUsername,
        actorDisplayName = actorDisplayName,
    )
