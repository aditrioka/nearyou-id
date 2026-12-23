package id.nearyou.app.search

import id.nearyou.app.post.PostTargetResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

/**
 * Test-only [SearchFlow] for the ViewModel + screen tests (mirrors `FakeGlobalTimelineFlow`). Returns a
 * pre-programmed [SearchOutcome] per call — [firstOutcome] for an `offset == 0` fetch and [loadMoreOutcome]
 * (when set) for any `offset > 0` — and records the (query, offset) of every call so a test can assert
 * the debounce/submit/load-more wiring. With [suspendForever] = true, `search` never returns (the screen
 * stays Loading). [calls] exposes the captured arguments; [invocationCount] is their size.
 *
 * `resolvePostTarget` (the result-tap by-id read, #255) returns [resolutions]`[postId]` (default
 * [PostTargetResolution.Unavailable]), suspends first on [resolveGates]`[postId]` when one is set, throws
 * [resolveThrows] when set, and records every requested id in [resolvedIds].
 *
 * `suggestUsernames` (the typeahead, #252) records every prefix in [suggestedPrefixes], suspends first on
 * [suggestGates]`[prefix]` when one is set, then returns [suggestOutcomes]`[prefix]` or [suggestOutcome].
 */
class FakeSearchFlow(
    // A var so a test can change the server's answer mid-test (e.g. a rate limit that lifts).
    var firstOutcome: SearchOutcome = SearchOutcome.Results(emptyList(), null),
    private val loadMoreOutcome: SearchOutcome? = null,
    private val suspendForever: Boolean = false,
) : SearchFlow {
    data class Call(val query: String, val offset: Int)

    val calls: MutableList<Call> = mutableListOf()
    val invocationCount: Int get() = calls.size

    val resolutions: MutableMap<String, PostTargetResolution> = mutableMapOf()
    val resolveGates: MutableMap<String, CompletableDeferred<Unit>> = mutableMapOf()
    var resolveThrows: Throwable? = null
    val resolvedIds: MutableList<String> = mutableListOf()

    var suggestOutcome: UsernameSuggestOutcome = UsernameSuggestOutcome.Suggestions(emptyList())
    val suggestOutcomes: MutableMap<String, UsernameSuggestOutcome> = mutableMapOf()
    val suggestGates: MutableMap<String, CompletableDeferred<Unit>> = mutableMapOf()
    val suggestedPrefixes: MutableList<String> = mutableListOf()

    override suspend fun search(
        query: String,
        offset: Int,
    ): SearchOutcome {
        calls += Call(query, offset)
        if (suspendForever) awaitCancellation()
        return if (offset > 0 && loadMoreOutcome != null) loadMoreOutcome else firstOutcome
    }

    override suspend fun resolvePostTarget(postId: String): PostTargetResolution {
        resolvedIds += postId
        resolveGates[postId]?.await()
        resolveThrows?.let { throw it }
        return resolutions[postId] ?: PostTargetResolution.Unavailable
    }

    override suspend fun suggestUsernames(prefix: String): UsernameSuggestOutcome {
        suggestedPrefixes += prefix
        suggestGates[prefix]?.await()
        return suggestOutcomes[prefix] ?: suggestOutcome
    }
}

/** Shared fixture: one username suggestion as the wire carries it. */
fun fakeSuggestion(
    userId: String = "22222222-2222-2222-2222-222222222222",
    username: String = "adi_kopi",
    displayName: String = "Adi Saputra",
    isPremium: Boolean = false,
): UsernameSuggestionDto = UsernameSuggestionDto(userId = userId, username = username, displayName = displayName, isPremium = isPremium)

/** Shared fixture: a fully-populated search hit (incl. the PII `authorId` + `rank`) for parsing /
 *  projection / render tests. */
fun fakeSearchHit(
    postId: String = "p1",
    authorId: String = "11111111-1111-1111-1111-111111111111",
    authorUsername: String = "dewi.kuliner",
    authorDisplayName: String = "Dewi Lestari",
    content: String = "Halo dari Jakarta",
    createdAt: String = "2026-05-31T10:00:00Z",
    rank: Float = 0.83f,
    authorIsPremium: Boolean = false,
): SearchResultDto =
    SearchResultDto(
        postId = postId,
        authorId = authorId,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        content = content,
        createdAt = createdAt,
        rank = rank,
        authorIsPremium = authorIsPremium,
    )
