package id.nearyou.app.data.guest

import kotlinx.coroutines.CompletableDeferred

/** Returns [outcome] and counts the loads; a non-null [gate] holds a load until it completes. */
class FakeGuestFeedFlow(
    var outcome: GuestFeedOutcome = GuestFeedOutcome.Loaded(listOf(fakeGuestPost())),
    var gate: CompletableDeferred<Unit>? = null,
) : GuestFeedFlow {
    var loadCount: Int = 0
        private set

    override suspend fun load(): GuestFeedOutcome {
        loadCount++
        gate?.await()
        return outcome
    }
}

fun fakeGuestPost(
    id: String = "p1",
    content: String = "Halo dari Global",
    authorIsPremium: Boolean = false,
): GuestPostDto =
    GuestPostDto(
        id = id,
        authorUsername = "dewi.kuliner",
        authorDisplayName = "Dewi Lestari",
        content = content,
        cityName = "Jakarta",
        createdAt = "2026-12-01T10:00:00Z",
        replyCount = 2,
        likeCount = 12,
        authorIsPremium = authorIsPremium,
    )
