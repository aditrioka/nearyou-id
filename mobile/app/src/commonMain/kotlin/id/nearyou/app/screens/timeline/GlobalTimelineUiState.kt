package id.nearyou.app.screens.timeline

import id.nearyou.app.timeline.GlobalPostDto
import id.nearyou.app.timeline.GlobalTimelineOutcome

/**
 * The display-only projection of a Global post — the PII-stripped model the cards render. It carries
 * ONLY the fields a card shows: there is deliberately NO `authorUserId` (UUID), NO
 * `latitude`/`longitude`, and (Global has no spatial filter) **NO distance** — so the rendered state
 * STRUCTURALLY cannot leak the author identifier, raw coordinates, or a distance. As of
 * `mobile-timeline-card-redesign` it carries the author **display** identity ([authorUsername] +
 * [authorDisplayName]) — display data, not the banned UUID. [id] is the post's own UUID (not author
 * PII), kept as a stable `LazyColumn` key.
 */
data class GlobalTimelinePost(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge.
    val authorIsPremium: Boolean = false,
    val content: String,
    val cityName: String,
    val createdAt: String,
    val likedByViewer: Boolean,
    val replyCount: Int,
    val likeCount: Int?,
    // image-attached-posts: the public image delivery URL (null = text-only). NOT PII (coordinate-free).
    val imageUrl: String?,
    // timeline-card-edited-badge: the most recent edit (ISO-8601), null = never edited. NOT PII.
    val editedAt: String? = null,
)

internal fun GlobalPostDto.toUi(): GlobalTimelinePost =
    GlobalTimelinePost(
        id = id,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        content = content,
        cityName = cityName,
        createdAt = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        likeCount = likeCount,
        imageUrl = imageUrl,
        editedAt = editedAt,
    )

/**
 * Pure, Compose-free projection of the Global screen UI state, mirroring [NearbyTimelineUiState]. The
 * six states are deterministic functions of the [GlobalTimelineOutcome] + in-flight flag (no
 * wall-clock / platform dependency), and carry NO PII — the [Content] / [SoftLimit] posts are
 * [GlobalTimelinePost] (author id already dropped; no distance exists).
 */
sealed interface GlobalTimelineUiState {
    /** Initial load (no content yet) → skeleton + loading copy. NOT used during a refresh of loaded
     *  content (that keeps rendering [Content]; the refresh indicator is the `PullToRefreshBox` only). */
    data object Loading : GlobalTimelineUiState

    /**
     * `Loaded`, non-empty posts. The screen draws [Content] and [SoftLimit] as ONE list: with a branch for each, a
     * reload that crosses the soft cap would start a new list at the top (keep-section-position).
     */
    sealed interface WithPosts : GlobalTimelineUiState {
        val posts: List<GlobalTimelinePost>
    }

    /** `Loaded`, non-empty posts, no soft upsell → the post-card list. */
    data class Content(override val posts: List<GlobalTimelinePost>) : WithPosts

    /**
     * `Loaded`, empty posts, no `upsell` → reuses the loading-skeleton presentation (the existing
     * `timeline_loading` copy), since Global is effectively never empty (design / spec § "Screen
     * state mapping"). Kept DISTINCT from [Loading] at the projection level even though both render
     * the same skeleton — so the mapping stays exhaustive + testable.
     */
    data object Empty : GlobalTimelineUiState

    /** `Loaded`, empty posts, `upsell.hard` → the hourly read-cap copy (distinct from [Empty]). */
    data object HardLimit : GlobalTimelineUiState

    /** `Loaded`, non-empty posts, `upsell.soft` → the post list PLUS a non-blocking soft-cap banner. */
    data class SoftLimit(override val posts: List<GlobalTimelinePost>) : WithPosts

    /** `NetworkError` or retryable `Error` → network copy + a retry control. */
    data object Error : GlobalTimelineUiState

    /** `SessionExpired` (terminal 401) → a neutral redirect placeholder (NO retry, NOT the connectivity
     *  copy) for the sub-second window before the `SessionInvalidator` re-route reaches `SignInScreen`. */
    data object SessionRedirect : GlobalTimelineUiState
}

/**
 * Maps the current [outcome] (null = not yet loaded) + [isInitialLoad] to the screen state. Exhaustive
 * over [GlobalTimelineOutcome] — no generic fallthrough (design D4). The rate-limit presentation is
 * derived from the parsed `upsell` flags on a `Loaded` outcome. The [isInitialLoad] flag (NOT a generic
 * in-flight flag) distinguishes the initial skeleton from a refresh: during a refresh of loaded content
 * [isInitialLoad] is false and the retained `Loaded` outcome projects to [Content] (the list stays
 * mounted); the refresh indicator is conveyed separately via the `PullToRefreshBox` `isRefreshing`
 * value, never by flipping back to [Loading] (design D3):
 *
 * - initial load (or not-yet-loaded) ⇒ [Loading].
 * - `Loaded` empty + `upsell.hard` ⇒ [HardLimit]; `Loaded` empty otherwise ⇒ [Empty] (skeleton copy).
 * - `Loaded` non-empty + `upsell.soft` ⇒ [SoftLimit]; `Loaded` non-empty otherwise ⇒ [Content].
 * - `NetworkError` / `Error` ⇒ [Error]; `SessionExpired` ⇒ [SessionRedirect] (neutral, no retry).
 *
 * [deletedPostIds] (`mobile-post-deletion`) are filtered out at projection time; the hourly-cap copy is
 * decided from the RAW page, so a page emptied only by session deletions is [Empty], never [HardLimit].
 */
fun globalTimelineUiState(
    outcome: GlobalTimelineOutcome?,
    isInitialLoad: Boolean,
    deletedPostIds: Set<String> = emptySet(),
): GlobalTimelineUiState {
    if (isInitialLoad) return GlobalTimelineUiState.Loading
    return when (outcome) {
        null -> GlobalTimelineUiState.Loading
        is GlobalTimelineOutcome.Loaded -> {
            val posts = outcome.posts.filterNot { it.id in deletedPostIds }.map { it.toUi() }
            when {
                outcome.posts.isEmpty() && outcome.upsell?.hard == true -> GlobalTimelineUiState.HardLimit
                posts.isEmpty() -> GlobalTimelineUiState.Empty
                outcome.upsell?.soft == true -> GlobalTimelineUiState.SoftLimit(posts)
                else -> GlobalTimelineUiState.Content(posts)
            }
        }
        GlobalTimelineOutcome.NetworkError, GlobalTimelineOutcome.Error -> GlobalTimelineUiState.Error
        GlobalTimelineOutcome.SessionExpired -> GlobalTimelineUiState.SessionRedirect
    }
}
