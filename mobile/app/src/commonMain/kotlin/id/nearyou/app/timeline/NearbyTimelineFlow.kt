package id.nearyou.app.timeline

import id.nearyou.distance.LatLng

/**
 * The Nearby-timeline orchestration contract consumed by `NearbyTimelineScreen`. The production
 * binding is [NearbyTimelineRepository]; commonTest substitutes a `FakeNearbyTimelineFlow` so the
 * screen tests can drive a specific outcome / assert (re-)invocation without a backend — mirroring
 * `mobile-auth-signin`'s `AuthFlow` seam.
 */
interface NearbyTimelineFlow {
    /**
     * Loads the first page of the Nearby feed (≤ 30 posts) at [radiusM] (default [NEARBY_RADIUS_M] =
     * 20 km; `mobile-nearby-radius-slider`). The ONE page-1 fetch: the initial load, pull-to-refresh, the
     * error retry, and a radius selection all call this at the currently-selected radius. The returned
     * [NearbyTimelineOutcome.Loaded.nextCursor] drives [loadMore], and the resolved
     * [NearbyTimelineOutcome.Loaded.anchor] is the coordinate [loadMore] reuses.
     */
    suspend fun loadFirstPage(radiusM: Int = NEARBY_RADIUS_M): NearbyFetchResult

    /**
     * Loads a subsequent page for [cursor], **reusing the first-page [anchor] coordinate** rather than
     * re-acquiring a device fix (`mobile-nearby-timeline-infinite-scroll`, design D4). The backend
     * cursor is chronological (`createdAt`, `id`), so ordering is anchor-independent; reusing the anchor
     * keeps the selected [radiusM] stable across pages and avoids redundant GPS. [anchor] is request
     * state only — it is never rendered or logged.
     */
    suspend fun loadMore(
        cursor: String,
        anchor: LatLng,
        radiusM: Int = NEARBY_RADIUS_M,
    ): NearbyFetchResult
}

/**
 * The result of every Nearby fetch ([NearbyTimelineFlow.loadFirstPage] + [NearbyTimelineFlow.loadMore]).
 * Kept distinct from [NearbyTimelineOutcome] so the `radius_premium_only` 403 can be surfaced WITHOUT
 * adding a member to the frozen status→outcome mapping (`mobile-nearby-radius-slider`): the ViewModel
 * interprets [PremiumGated] (→ revert to 20 km + Premium upsell) vs [Loaded] itself. Both fetch methods
 * return it from the repository's ONE gate-aware mapping, so no fetch path can miss the gate (#518).
 */
sealed interface NearbyFetchResult {
    /** Any result but the gate; carries the normal fetch [outcome] (200 → `Loaded`, or the retryable
     *  `Error`/`NetworkError`/`SessionExpired` fallback for any other status — the unchanged mapping). */
    data class Loaded(val outcome: NearbyTimelineOutcome) : NearbyFetchResult

    /** HTTP 403 with `error.code = "radius_premium_only"` — the server-side Premium gate. A stale-tier
     *  backstop: the client gate normally prevents a Free session from ever issuing a non-20 km radius. */
    data object PremiumGated : NearbyFetchResult
}

/**
 * Every Nearby fetch maps to EXACTLY one member, keyed on having a position at all, then on the HTTP
 * **status** / transport-failure type, with no generic "load failed" fallthrough (design D6). Only [OutsideRegion]
 * needs a parsed `error.code`.
 *
 * The rate-limit hard cap is ALSO a `200` (empty `posts` + `upsell.hard`), so it is carried inside
 * [Loaded] (not a distinct member); the screen derives the hard/soft presentation from the parsed
 * [UpsellDto] flags. A terminal `401` (one that survived the shipped `Auth` `refreshTokens` because
 * the refresh or its retry failed) maps to [SessionExpired] (mobile-session-expiry-and-proactive-refresh
 * D4) — the shipped `Auth` plugin + `SessionInvalidator` still own the actual re-route to sign-in;
 * this member only guarantees the brief pre-re-route render is a neutral redirect placeholder, never
 * the connectivity copy.
 */
sealed interface NearbyTimelineOutcome {
    /**
     * HTTP 200. Carries the raw parsed [posts] (incl. the `authorUserId` that the
     * UI-state projection STRIPS — PII never reaches the rendered state), the bare
     * camelCase [nextCursor] (retained, not yet used for load-more), and the optional [upsell].
     */
    data class Loaded(
        val posts: List<NearbyPostDto>,
        val nextCursor: String?,
        val upsell: UpsellDto?,
        // The coordinate this page was fetched against — retained so load-more can reuse the first-page
        // anchor (design D4). VM-held request state ONLY: it is NEVER projected to the UI state, rendered,
        // or logged. Nullable + default so commonTest fakes that don't model the anchor still construct Loaded.
        val anchor: LatLng? = null,
        // True when [anchor] is the phone's older position, not a fresh one — the screen says so.
        val fromLastKnownPosition: Boolean = false,
    ) : NearbyTimelineOutcome

    /** No fresh and no older position, so no request was sent — retryable, with its own copy. MUST NOT map
     *  to [NetworkError]: the connection was never tried. */
    data object PositionUnavailable : NearbyTimelineOutcome

    /** HTTP 400 `location_out_of_bounds`: the position is outside Indonesia. A retry from the same place cannot help, so
     *  the screen offers Global instead. */
    data object OutsideRegion : NearbyTimelineOutcome

    /** HTTP 5xx, transport/IO failure, or any unenumerated non-2xx status — retryable (connectivity copy). */
    data object NetworkError : NearbyTimelineOutcome

    /** Any other HTTP 400 (`invalid_request` / `radius_out_of_bounds` / `invalid_cursor`) — retryable, logged. */
    data object Error : NearbyTimelineOutcome

    /** Terminal HTTP 401 (survived the `Auth` refresh) — session expired. The screen renders a neutral
     *  redirect placeholder (NO retry, NOT the connectivity copy); navigation is owned by the `Auth`
     *  plugin + `SessionInvalidator`. MUST NOT map to [NetworkError]/[Error]. */
    data object SessionExpired : NearbyTimelineOutcome
}
