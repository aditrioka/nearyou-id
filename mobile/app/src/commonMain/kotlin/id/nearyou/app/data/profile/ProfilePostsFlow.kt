package id.nearyou.app.data.profile

import id.nearyou.app.timeline.GlobalPostDto

/**
 * The profile post lists seam (`mobile-profile-post-tabs`): an author's posts ("Postingan") and the caller's
 * liked posts ("Disukai", self-only). Production binds [ProfilePostsRepository]; tests bind a fake.
 */
interface ProfilePostsFlow {
    suspend fun loadUserPosts(
        userId: String,
        cursor: String?,
    ): ProfilePostsOutcome

    suspend fun loadLikedPosts(cursor: String?): ProfilePostsOutcome
}

/** Every list read maps to EXACTLY one member, keyed on the HTTP status (no wildcard into [Loaded]). */
sealed interface ProfilePostsOutcome {
    /** `200`. Raw posts (the UI projection strips `authorUserId` + coordinates); `nextCursor == null` ⇒ end. */
    data class Loaded(
        val posts: List<GlobalPostDto>,
        val nextCursor: String?,
    ) : ProfilePostsOutcome

    /** The constant `404 user_not_found` (unknown / deleted / shadow-banned / blocked either way). */
    data object NotFound : ProfilePostsOutcome

    /** `403 profile_private`: the author is effectively private and the caller does not follow them. */
    data object Private : ProfilePostsOutcome

    /** `400` (`invalid_request` / `invalid_cursor`) — retryable. */
    data object Error : ProfilePostsOutcome

    /** A terminal `401` that survived the `Auth` refresh; the `Auth` plugin owns the re-route. */
    data object SessionExpired : ProfilePostsOutcome

    /** `5xx`, transport, an unparseable `200`, or any other status (incl. the auth-boundary `403 account_*`). */
    data object NetworkError : ProfilePostsOutcome
}
