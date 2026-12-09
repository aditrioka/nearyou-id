package id.nearyou.app.screens.profile

import id.nearyou.app.data.profile.ProfilePostsOutcome
import id.nearyou.app.screens.timeline.GlobalTimelinePost
import id.nearyou.app.screens.timeline.toUi

/**
 * The state of one profile post list ("Postingan" or "Disukai", `mobile-profile-post-tabs`). [Content] posts
 * reuse the PII-free Global card projection ([GlobalTimelinePost]: no author UUID, no coordinates, no
 * distance); the raw author ids stay on the ViewModel's outcome for the kebab gates.
 */
sealed interface ProfilePostsUiState {
    /** Initial load (or not yet loaded). A refresh of loaded content keeps projecting [Content]. */
    data object Loading : ProfilePostsUiState

    data class Content(val posts: List<GlobalTimelinePost>) : ProfilePostsUiState

    /** No posts left: the server returned none, or session deletions removed them all. */
    data object Empty : ProfilePostsUiState

    /** `403 profile_private`: the header stays, the list is replaced by the private state. */
    data object Private : ProfilePostsUiState

    data object NotFound : ProfilePostsUiState

    /** `NetworkError` / `Error` → the network copy + a retry that reloads the list only. */
    data object Error : ProfilePostsUiState

    /** Terminal 401 → a neutral placeholder while the `SessionInvalidator` re-routes to sign-in. */
    data object SessionRedirect : ProfilePostsUiState
}

/**
 * Pure projection of a profile list. [deletedPostIds] (`mobile-post-deletion`) are filtered at projection
 * time, so a page emptied only by session deletions projects [ProfilePostsUiState.Empty].
 */
fun profilePostsUiState(
    outcome: ProfilePostsOutcome?,
    isInitialLoad: Boolean,
    deletedPostIds: Set<String>,
): ProfilePostsUiState {
    if (isInitialLoad) return ProfilePostsUiState.Loading
    return when (outcome) {
        null -> ProfilePostsUiState.Loading
        is ProfilePostsOutcome.Loaded -> {
            val posts = outcome.posts.filterNot { it.id in deletedPostIds }.map { it.toUi() }
            if (posts.isEmpty()) ProfilePostsUiState.Empty else ProfilePostsUiState.Content(posts)
        }
        ProfilePostsOutcome.Private -> ProfilePostsUiState.Private
        ProfilePostsOutcome.NotFound -> ProfilePostsUiState.NotFound
        ProfilePostsOutcome.NetworkError, ProfilePostsOutcome.Error -> ProfilePostsUiState.Error
        ProfilePostsOutcome.SessionExpired -> ProfilePostsUiState.SessionRedirect
    }
}
