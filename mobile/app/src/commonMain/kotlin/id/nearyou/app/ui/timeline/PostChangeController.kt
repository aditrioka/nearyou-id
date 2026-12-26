package id.nearyou.app.ui.timeline

import id.nearyou.app.data.post.PostChange
import id.nearyou.app.data.post.PostChanges
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The ONE way a feed's loaded rows follow [PostChanges]; each feed ViewModel holds its own instance, generic over
 * its post type [P] (the [InlineLikeController] shape). A change recorded before this instance existed is never
 * applied: the feed's own first page is newer.
 *
 * A page that was requested before a change and lands after it may hold the old values, so the host reads [mark]
 * before the request and passes the page through [since].
 */
class PostChangeController<P>(
    private val postChanges: PostChanges,
    scope: CoroutineScope,
    private val idOf: (P) -> String,
    private val applyChange: (P, PostChange) -> P,
    private val readPosts: () -> List<P>?,
    private val writePosts: (List<P>) -> Unit,
) {
    private var applied = mark()

    init {
        scope.launch {
            postChanges.changes.collect { log ->
                val from = applied
                applied = log.size
                if (from < log.size) readPosts()?.let { writePosts(since(from, it)) }
            }
        }
    }

    /** The current end of the record, for a later [since]. */
    fun mark(): Int = postChanges.changes.value.size

    /** [posts] with every change recorded after [mark] applied. */
    fun since(
        mark: Int,
        posts: List<P>,
    ): List<P> {
        val changes = postChanges.changes.value.drop(mark).groupBy { it.postId }
        if (changes.isEmpty()) return posts
        return posts.map { post -> changes[idOf(post)].orEmpty().fold(post, applyChange) }
    }
}

/** The like count of a row that showed [count] while its like state was [wasLiked]: the known one, else the old one
 *  moved by the viewer's own like. */
internal fun PostChange.likeCountAfter(
    count: Int?,
    wasLiked: Boolean,
): Int? = likeCount ?: count.afterLikeChange(wasLiked, likedByViewer ?: wasLiked)
