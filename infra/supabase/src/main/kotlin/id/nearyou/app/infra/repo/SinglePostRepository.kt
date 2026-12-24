package id.nearyou.app.infra.repo

import java.time.Instant
import java.util.UUID

/**
 * Single-post projection for `GET /api/v1/posts/{post_id}` (single-post-read capability).
 *
 * Deliberately carries no `latitude` / `longitude`, like [TimelineRow]: this read backs a
 * notification deep-link header (issue #202; the `PostDetailRoute` no-coordinates discipline).
 * As of `mobile-block-from-content` it DOES carry [authorUserId] at timeline-wire parity — never
 * rendered client-side, it exists solely to drive the post-context block action
 * (`POST /api/v1/blocks/{authorUserId}`); the #202 relaxation is deliberate and scoped (design D1).
 * `cityName` is nullable (legacy rows / polygon-coverage gaps) — the HTTP layer maps `null` to `""`.
 *
 * `editedAt` is the timestamp of the post's most recent `post_edits` row (`MAX(edited_at)`), or
 * `null` when the post has never been edited. It is the only edited-signal the mobile client uses to
 * render the "Diedit" label (`mobile-post-editing` capability); it carries no PII/coordinate and is
 * derived from edit-history existence, NOT from `posts.updated_at`.
 */
data class SinglePostRow(
    val id: UUID,
    // The author's user UUID, exposed at timeline-wire parity (mobile-block-from-content design D1):
    // never rendered, block-action-only. The same column already backs the isAuthor derivation.
    val authorUserId: UUID,
    // Author display identity (NOT NULL since V2): visible_users on the visible arm; raw users on
    // the own-content self arm, whose row is always the viewer's own (shadow-ban-feed-self-visibility).
    val authorUsername: String,
    val authorDisplayName: String,
    // Whether the author shows the Premium badge ([premiumBadgeSql]); no default, so the mapper cannot forget it.
    val authorIsPremium: Boolean,
    val content: String,
    val cityName: String?,
    val createdAt: Instant,
    val likedByViewer: Boolean,
    val replyCount: Int,
    // The public like count, via [VISIBLE_LIKE_COUNT_SQL]; no default, so the mapper cannot forget it.
    val likeCount: Long,
    // True iff the calling viewer authored this post (computed from author_id, which is NEVER projected as
    // a UUID) — gates the mobile-post-editing edit affordance. Defaulted for non-DB construction.
    val isAuthor: Boolean = false,
    // Most-recent post_edits.edited_at (NULL ⇒ never edited). Derived from the resolved post row, so an
    // invisible/blocked post never yields an edit-existence signal. Defaulted for non-DB construction.
    val editedAt: Instant? = null,
    // Cloudflare image id of an attached image (`posts.image_id`), or null for a text-only post
    // (image-attached-posts). Projected in BOTH UNION arms so an author reads their own image on the
    // self arm. The route maps it to the public delivery URL via the shared builder; the raw id never
    // reaches the wire. Defaulted for non-DB construction.
    val imageId: String? = null,
    // True iff the calling viewer follows this post's author (post-detail-follow-and-self-avatar): a PK-scoped
    // follows join on the RESOLVED row, so an invisible/blocked post yields no follow signal; always false on the
    // viewer's own post (follows_no_self_follow CHECK). Defaulted for non-DB construction.
    val followedByViewer: Boolean = false,
    // True iff the author's account is tombstoned (account-deletion-tombstone): V28 still surfaces the post,
    // anonymized as "Akun Dihapus", but the account cannot be followed. Defaulted for non-DB construction.
    val authorDeleted: Boolean = false,
)

interface SinglePostRepository {
    /**
     * Resolve one viewer-visible post by id, projecting the no-PII display fields. Returns `null`
     * for every "not visible to [viewerId]" cause — unknown / soft-deleted / author shadow-banned /
     * auto-hidden / blocked-either-direction — which the caller maps to a single constant
     * `404 post_not_found` (the leak-safe collapse; see the `single-post-read` spec). A shadow-banned
     * author still resolves their OWN non-deleted post via the own-content self arm.
     */
    fun findById(
        viewerId: UUID,
        postId: UUID,
    ): SinglePostRow?

    /**
     * Resolve a reply [viewerId] can see to its parent `post_id` (`GET /api/v1/replies/{reply_id}/post`,
     * the reply-target notification deep-link). The reply gate is the canonical reply-list predicate set
     * (not soft-deleted; shadow-ban + auto-hide exclusion with the own-reply bypass; bidirectional block
     * on the reply author). Returns `null` for every miss; the caller then reads the parent through
     * [findById], so the post's own visibility gate still applies.
     */
    fun findVisibleReplyParentId(
        viewerId: UUID,
        replyId: UUID,
    ): UUID?
}
