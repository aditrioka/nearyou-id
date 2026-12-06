package id.nearyou.app.data.profile

/** Status → outcome over [ProfilePostsApiClient]. MUST NOT reimplement token refresh or the 401 re-route. */
class ProfilePostsRepository(
    private val apiClient: ProfilePostsApiClient,
    private val diagnosticLog: (String) -> Unit = {},
) : ProfilePostsFlow {
    override suspend fun loadUserPosts(
        userId: String,
        cursor: String?,
    ): ProfilePostsOutcome = apiClient.fetchUserPosts(userId, cursor).toOutcome()

    override suspend fun loadLikedPosts(cursor: String?): ProfilePostsOutcome = apiClient.fetchLikedPosts(cursor).toOutcome()

    private fun ProfilePostsApiResult.toOutcome(): ProfilePostsOutcome =
        when (this) {
            is ProfilePostsApiResult.Success -> ProfilePostsOutcome.Loaded(body.posts, body.nextCursor)
            is ProfilePostsApiResult.NetworkError -> {
                // Type only, never cause.message.
                diagnosticLog("profile_posts_network_error: ${cause::class.simpleName}")
                ProfilePostsOutcome.NetworkError
            }
            is ProfilePostsApiResult.HttpError ->
                when {
                    status == 401 -> ProfilePostsOutcome.SessionExpired
                    status == 404 -> ProfilePostsOutcome.NotFound
                    status == 403 && errorCode == PROFILE_PRIVATE -> ProfilePostsOutcome.Private
                    status == 400 -> {
                        diagnosticLog("profile_posts_invalid_request: status=400")
                        ProfilePostsOutcome.Error
                    }
                    else -> ProfilePostsOutcome.NetworkError
                }
        }

    private companion object {
        const val PROFILE_PRIVATE = "profile_private"
    }
}
