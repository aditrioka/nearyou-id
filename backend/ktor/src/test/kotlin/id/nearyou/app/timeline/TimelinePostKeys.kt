package id.nearyou.app.timeline

/**
 * Every key a timeline post carries when it has no image and no edit (`timeline-display-only-location`).
 * Nearby adds `distanceM`. A new field fails the tests on purpose: send only what the app shows.
 */
val TIMELINE_POST_KEYS: Set<String> =
    setOf(
        "id",
        "authorUserId",
        "authorUsername",
        "authorDisplayName",
        "authorIsPremium",
        "content",
        "city_name",
        "createdAt",
        "liked_by_viewer",
        "reply_count",
        "like_count",
    )
