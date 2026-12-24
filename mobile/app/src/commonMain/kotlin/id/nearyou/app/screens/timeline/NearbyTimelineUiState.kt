package id.nearyou.app.screens.timeline

import id.nearyou.app.timeline.NearbyPostDto
import id.nearyou.app.timeline.NearbyTimelineOutcome

/**
 * The display-only projection of a Nearby post — the PII-stripped model the cards render. It carries
 * ONLY the fields a card shows: there is deliberately NO `authorUserId` (UUID) and NO
 * `latitude`/`longitude`, so the rendered state STRUCTURALLY cannot leak the author identifier or raw
 * coordinates (spec § "No author identifier or coordinate is rendered or logged"). As of
 * `mobile-timeline-card-redesign` it carries the author **display** identity ([authorUsername] +
 * [authorDisplayName]) — the product-spec'd card header — which is display data, not the banned UUID.
 * [id] is the post's own UUID (not author PII), kept as a stable `LazyColumn` key. The user-facing
 * distance is produced from [distanceM] via `DistanceRenderer.render` at the card level WHEN non-null;
 * [distanceM] is null when the backend suppressed it under the hide-distance rule (city renders alone).
 */
data class NearbyTimelinePost(
    val id: String,
    val authorUsername: String,
    val authorDisplayName: String,
    // content-author-premium: whether the author shows the Premium badge.
    val authorIsPremium: Boolean = false,
    val content: String,
    val cityName: String,
    val distanceM: Double?,
    val createdAt: String,
    val likedByViewer: Boolean,
    val replyCount: Int,
    val likeCount: Int?,
    // image-attached-posts: the public image delivery URL (null = text-only). NOT PII (coordinate-free).
    val imageUrl: String?,
    // timeline-card-edited-badge: the most recent edit (ISO-8601), null = never edited. NOT PII.
    val editedAt: String? = null,
)

private fun NearbyPostDto.toUi(): NearbyTimelinePost =
    NearbyTimelinePost(
        id = id,
        authorUsername = authorUsername,
        authorDisplayName = authorDisplayName,
        authorIsPremium = authorIsPremium,
        content = content,
        cityName = cityName,
        distanceM = distanceM,
        createdAt = createdAt,
        likedByViewer = likedByViewer,
        replyCount = replyCount,
        likeCount = likeCount,
        imageUrl = imageUrl,
        editedAt = editedAt,
    )

/**
 * Pure, Compose-free projection of the Nearby screen UI state, mirroring `mobile-age-gate`'s
 * `AgeGateUiState`. The states are deterministic functions of the [NearbyTimelineOutcome] +
 * in-flight flag (no wall-clock / platform dependency), and carry NO PII — the [Content] / [SoftLimit]
 * posts are [NearbyTimelinePost] (author id already dropped).
 */
sealed interface NearbyTimelineUiState {
    /** True when the shown page was loaded with the phone's older position → the screen shows the notice line. */
    val fromLastKnownPosition: Boolean get() = false

    /** Initial load (no content yet) → skeleton + loading copy. NOT used during a refresh of loaded
     *  content (that keeps rendering [Content]; the refresh indicator is the `PullToRefreshBox` only). */
    data object Loading : NearbyTimelineUiState

    /**
     * `Loaded`, non-empty posts. The screen draws [Content] and [SoftLimit] as ONE list: with a branch for each, a
     * reload that crosses the soft cap would start a new list at the top (keep-section-position).
     */
    sealed interface WithPosts : NearbyTimelineUiState {
        val posts: List<NearbyTimelinePost>
    }

    /** `Loaded`, non-empty posts, no soft upsell → the post-card list. */
    data class Content(
        override val posts: List<NearbyTimelinePost>,
        override val fromLastKnownPosition: Boolean = false,
    ) : WithPosts

    /** `Loaded`, empty posts, no `upsell` → the sparse-area copy. */
    data class Empty(override val fromLastKnownPosition: Boolean = false) : NearbyTimelineUiState

    /** `Loaded`, empty posts, `upsell.hard` → the hourly read-cap copy (distinct from [Empty]). */
    data object HardLimit : NearbyTimelineUiState

    /** `Loaded`, non-empty posts, `upsell.soft` → the post list PLUS a non-blocking soft-cap banner. */
    data class SoftLimit(
        override val posts: List<NearbyTimelinePost>,
        override val fromLastKnownPosition: Boolean = false,
    ) : WithPosts

    /** `PositionUnavailable` → the missing-position copy + a retry control (NOT the network copy). */
    data object PositionUnavailable : NearbyTimelineUiState

    /** `OutsideRegion` → its own copy + "Lihat Global" (a retry from the same place cannot help). */
    data object OutsideRegion : NearbyTimelineUiState

    /** `NetworkError` or retryable `Error` → network copy + a retry control. */
    data object Error : NearbyTimelineUiState

    /** `SessionExpired` (terminal 401) → a neutral redirect placeholder (NO retry, NOT the connectivity
     *  copy) for the sub-second window before the `SessionInvalidator` re-route reaches `SignInScreen`. */
    data object SessionRedirect : NearbyTimelineUiState
}

/**
 * Maps the current [outcome] (null = not yet loaded) + [isInitialLoad] to the screen state. Exhaustive
 * over [NearbyTimelineOutcome] — no generic fallthrough (design D6). The rate-limit presentation is
 * derived from the parsed `upsell` flags on a `Loaded` outcome (design D7 / spec § "Screen state
 * mapping"). The [isInitialLoad] flag (NOT a generic in-flight flag) distinguishes the initial skeleton
 * from a refresh: during a refresh of loaded content [isInitialLoad] is false and the retained `Loaded`
 * outcome projects to [Content] (the list stays mounted) — the refresh indicator is conveyed separately
 * via the `PullToRefreshBox` `isRefreshing` value, never by flipping back to [Loading] (design D3):
 *
 * - initial load (or not-yet-loaded) ⇒ [Loading].
 * - `Loaded` empty + `upsell.hard` ⇒ [HardLimit]; `Loaded` empty otherwise ⇒ [Empty] (distinct copy).
 * - `Loaded` non-empty + `upsell.soft` ⇒ [SoftLimit]; `Loaded` non-empty otherwise ⇒ [Content].
 * - `PositionUnavailable` ⇒ [PositionUnavailable]; `OutsideRegion` ⇒ [OutsideRegion].
 * - `NetworkError` / `Error` ⇒ [Error]; `SessionExpired` ⇒ [SessionRedirect] (neutral, no retry).
 *
 * [deletedPostIds] (`mobile-post-deletion`) are filtered out at projection time; the hourly-cap copy is
 * decided from the RAW page, so a page emptied only by session deletions is [Empty], never [HardLimit].
 */
fun nearbyTimelineUiState(
    outcome: NearbyTimelineOutcome?,
    isInitialLoad: Boolean,
    deletedPostIds: Set<String> = emptySet(),
): NearbyTimelineUiState {
    if (isInitialLoad) return NearbyTimelineUiState.Loading
    return when (outcome) {
        null -> NearbyTimelineUiState.Loading
        is NearbyTimelineOutcome.Loaded -> {
            val older = outcome.fromLastKnownPosition
            val posts = outcome.posts.filterNot { it.id in deletedPostIds }.map { it.toUi() }
            when {
                outcome.posts.isEmpty() && outcome.upsell?.hard == true -> NearbyTimelineUiState.HardLimit
                posts.isEmpty() -> NearbyTimelineUiState.Empty(older)
                outcome.upsell?.soft == true -> NearbyTimelineUiState.SoftLimit(posts, older)
                else -> NearbyTimelineUiState.Content(posts, older)
            }
        }
        NearbyTimelineOutcome.PositionUnavailable -> NearbyTimelineUiState.PositionUnavailable
        NearbyTimelineOutcome.OutsideRegion -> NearbyTimelineUiState.OutsideRegion
        NearbyTimelineOutcome.NetworkError, NearbyTimelineOutcome.Error -> NearbyTimelineUiState.Error
        NearbyTimelineOutcome.SessionExpired -> NearbyTimelineUiState.SessionRedirect
    }
}
