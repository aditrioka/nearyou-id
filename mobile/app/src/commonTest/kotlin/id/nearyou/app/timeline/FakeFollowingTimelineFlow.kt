package id.nearyou.app.timeline

import kotlinx.coroutines.awaitCancellation

/**
 * Test-only [FollowingTimelineFlow] for screen tests (mirrors `FakeGlobalTimelineFlow`). Returns a
 * pre-programmed [FollowingTimelineOutcome] and counts invocations so a test can assert pull-to-refresh /
 * retry / tab-switch re-invokes (or does NOT re-invoke) the fetch. With [suspendForever] = true,
 * `loadFirstPage` never returns — the screen stays in-flight, so the Loading state can be asserted.
 * With [suspendFromCall] = N, only the Nth (and later) call suspends forever — so the FIRST load can
 * complete and a subsequent `reload()` can be observed mid-flight (`isRefreshing = true`, prior outcome
 * retained). With [failWith] set, `loadFirstPage` throws it after counting the invocation — the
 * ViewModel maps that to the existing retryable error state.
 */
class FakeFollowingTimelineFlow(
    private val outcome: FollowingTimelineOutcome = FollowingTimelineOutcome.Loaded(emptyList(), null, null),
    private val suspendForever: Boolean = false,
    private val suspendFromCall: Int = Int.MAX_VALUE,
    private val failWith: Throwable? = null,
    loadMorePages: List<FollowingTimelineOutcome> = emptyList(),
) : FollowingTimelineFlow {
    var loadInvocationCount: Int = 0
        private set

    private val pages = ArrayDeque(loadMorePages)

    /** Records the cursor of each [loadMore] call (Following is cursor-only — no anchor to record). */
    val loadMoreCalls: MutableList<String> = mutableListOf()

    /** Runs while a [loadMore] is in flight, before its page is returned. */
    var onLoadMore: () -> Unit = {}

    override suspend fun loadFirstPage(): FollowingTimelineOutcome {
        loadInvocationCount++
        if (suspendForever || loadInvocationCount >= suspendFromCall) awaitCancellation()
        failWith?.let { throw it }
        return outcome
    }

    override suspend fun loadMore(cursor: String): FollowingTimelineOutcome {
        loadMoreCalls += cursor
        onLoadMore()
        // Default to an end page (empty + null cursor) so a test that programs no pages still terminates.
        return if (pages.isEmpty()) FollowingTimelineOutcome.Loaded(emptyList(), null, null) else pages.removeFirst()
    }
}

/** Shared fixture: a fully-populated Following post (incl. PII fields, no distance) for projection / parsing / render tests. */
fun fakeFollowingPost(
    id: String = "p1",
    authorUserId: String = "11111111-1111-1111-1111-111111111111",
    authorUsername: String = "fajar.r",
    authorDisplayName: String = "Fajar Ramadhan",
    content: String = "Halo dari yang kamu ikuti",
    cityName: String = "Jakarta",
    createdAt: String = "2026-06-13T10:00:00Z",
    likedByViewer: Boolean = false,
    replyCount: Int = 2,
    likeCount: Int? = 12,
    editedAt: String? = null,
    authorIsPremium: Boolean = false,
): FollowingPostDto =
    FollowingPostDto(
        id = id,
        authorUserId = authorUserId,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        content = content,
        cityName = cityName,
        createdAt = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        likeCount = likeCount,
        editedAt = editedAt,
        authorIsPremium = authorIsPremium,
    )
