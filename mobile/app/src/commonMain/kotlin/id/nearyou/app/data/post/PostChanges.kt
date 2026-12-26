package id.nearyou.app.data.post

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What is now known about [postId]. A null field says nothing about that part of the post. */
data class PostChange(
    val postId: String,
    val content: String? = null,
    val editedAt: String? = null,
    val likedByViewer: Boolean? = null,
    val likeCount: Int? = null,
    val replyCount: Int? = null,
)

/**
 * The app-wide record of what happened to posts in this process (docs/11 §2.3): a confirmed like, reply or edit,
 * and every fresh single-post read. The Beranda feeds apply it to the rows they hold, so a card is right when the
 * viewer comes back from post detail, with no refetch and no lost scroll position. A Koin `single`.
 *
 * A list, not a map per post: each entry is applied once and in order, so an old count can never return over a
 * page that was read after it.
 * ponytail: append-only until the process ends (one small entry per action or post opened); trim if it ever shows.
 */
class PostChanges {
    private val log = MutableStateFlow<List<PostChange>>(emptyList())

    val changes: StateFlow<List<PostChange>> = log.asStateFlow()

    fun record(change: PostChange) = log.update { it + change }
}
