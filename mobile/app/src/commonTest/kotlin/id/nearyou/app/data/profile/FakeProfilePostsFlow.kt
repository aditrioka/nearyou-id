package id.nearyou.app.data.profile

/**
 * Scriptable [ProfilePostsFlow] for the ViewModel + screen tests. Each call returns the head of its queue
 * (or the last-set default) and is recorded as `(userId, cursor)` / `cursor`.
 */
class FakeProfilePostsFlow(
    var userPosts: ProfilePostsOutcome = ProfilePostsOutcome.Loaded(emptyList(), null),
    var likedPosts: ProfilePostsOutcome = ProfilePostsOutcome.Loaded(emptyList(), null),
) : ProfilePostsFlow {
    val userPostsCalls = mutableListOf<Pair<String, String?>>()
    val likedPostsCalls = mutableListOf<String?>()
    val userPostsQueue = ArrayDeque<ProfilePostsOutcome>()
    val likedPostsQueue = ArrayDeque<ProfilePostsOutcome>()

    /** When set, every call suspends on it first (to observe in-flight states). */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** When true, every call yields once before answering, like a real HTTP read (screen tests). */
    var suspendLikeNetwork = false

    override suspend fun loadUserPosts(
        userId: String,
        cursor: String?,
    ): ProfilePostsOutcome {
        userPostsCalls += userId to cursor
        if (suspendLikeNetwork) kotlinx.coroutines.yield()
        gate?.await()
        return userPostsQueue.removeFirstOrNull() ?: userPosts
    }

    override suspend fun loadLikedPosts(cursor: String?): ProfilePostsOutcome {
        likedPostsCalls += cursor
        if (suspendLikeNetwork) kotlinx.coroutines.yield()
        gate?.await()
        return likedPostsQueue.removeFirstOrNull() ?: likedPosts
    }
}
