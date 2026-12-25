package id.nearyou.app.screens.post

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.post.PostChange
import id.nearyou.app.data.post.PostChanges
import id.nearyou.app.data.post.PostDeleteOutcome
import id.nearyou.app.data.post.PostDeleteRepository
import id.nearyou.app.data.profile.SelfIdentity
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.data.report.ReportTargetType
import id.nearyou.app.post.LikeCountOutcome
import id.nearyou.app.post.LikeOutcome
import id.nearyou.app.post.PostDetailFlow
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.post.PostRefreshOutcome
import id.nearyou.app.post.RepliesOutcome
import id.nearyou.app.post.ReplyDeleteOutcome
import id.nearyou.app.post.ReplyDto
import id.nearyou.app.post.ReplyPostOutcome
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.profile.ProfileMessage
import id.nearyou.app.screens.profile.settle
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.ui.timeline.LoadMoreController
import id.nearyou.app.ui.timeline.LoadMorePage
import id.nearyou.app.ui.timeline.afterLikeChange
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The NavEntry-scoped state holder for the whole post-detail surface (docs/11 § 2.2), resolved via
 * `viewModel { PostDetailViewModel(route, …) }` keyed to the `PostDetailRoute` entry. As of
 * `post-detail-vm-reply-delete-restyle` it owns EVERY post-detail network operation — the replies list +
 * cursor paging (via the shared [LoadMoreController]), the like toggle + like count, the reply POST, the
 * own-reply DELETE, the resume-time freshness read ([refreshPost]), the session self-id read, and the
 * report / block submissions — and exposes ONE [uiState] (`stateIn(WhileSubscribed)`) over a single private
 * [VmState] (the `ProfileViewModel` shape). Nothing launches from the composable any more.
 *
 * **Cancel-safe writes (design D2).** The network leg of each write (like, reply, delete, report, block) runs under
 * [NonCancellable]: the VM survives rotation and a push-forward (the paywall), but popping the entry clears
 * it and cancels `viewModelScope` — an already-issued write must still complete (the server applies it
 * anyway; aborting it only loses the client's view of it). The state update after the write is skipped by
 * `withContext`'s prompt-cancellation check once the VM is gone. Reads stay cancellable.
 *
 * One-shots are nullable / boolean state fields cleared by callbacks — never a `Channel`/`SharedFlow` bus:
 * the report / block / delete messages, the post-block pop-back, the post-delete failure + pop-back, and
 * [PostDetailUiState.replyPosted] (the screen clears its saveable reply draft, then calls [onReplyPostedShown]).
 *
 * Own-post delete (`mobile-post-deletion`): confirmed via the shared [PostDeleteRepository], which marks the
 * id in its app-wide `deletedPostIds` set. The pop-back is derived from that set — raised when this post is
 * in it and THIS VM is not mid-delete — so the deleting VM pops only after a `Deleted` (a failure unmarks the
 * id first), and a stale copy of the same post lower on the back stack pops as soon as the id is marked.
 *
 * Header follow toggle + composer self-avatar (`post-detail-follow-and-self-avatar`): the toggle reuses the
 * `ProfileFlow` follow seam and the shared `settle` mapping (the profile / follow-list behaviour); a
 * [followVersion][VmState.followVersion] guard keeps a resume freshness read from overwriting a newer toggle.
 * The self identity is observed from the app-wide [SelfProfileCache] (docs/11 § 2.3), read once from the
 * profile on a miss.
 *
 * Counter semantics: a posted reply bumps [PostDetailUiState.replyCount]; an own-reply delete decrements it
 * (the public `reply_count` excludes soft-deleted replies); a reply **block** does NOT (the counter is the
 * public, viewer-independent aggregate — the documented post-replies-v8 tradeoff).
 */
class PostDetailViewModel(
    private val route: PostDetailRoute,
    private val flow: PostDetailFlow,
    private val editFlow: PostEditFlow,
    private val selfUserIdProvider: SelfUserIdProvider,
    private val reportSubmitter: ReportSubmitter,
    private val blockSubmitter: BlockSubmitter,
    private val postDeleteRepository: PostDeleteRepository,
    private val postChanges: PostChanges,
    private val profileFlow: ProfileFlow,
    private val selfProfileCache: SelfProfileCache,
) : ViewModel() {
    private val postId: String = route.postId

    private data class VmState(
        val content: String,
        val editedAtIso: String? = null,
        val isAuthor: Boolean = false,
        // The post author's UUID from the freshness read — the block target + profile nav arg only.
        val authorUserId: String? = null,
        val authorIsPremium: Boolean,
        // The session user id — stamps ReplyUi.isOwn; never projected itself.
        val selfUserId: String? = null,
        val liked: Boolean,
        // A count and the like state it was counted with. The shown number is derived from both and [liked], so a tap,
        // its undo and a late answer can never pull the heart and the number apart.
        val likeCount: Int?,
        val likeCountedAs: Boolean,
        // The viewer has pressed like here (and it did not fail): an answer that arrives later may be older.
        val likeTouched: Boolean = false,
        val likeInFlight: Boolean = false,
        val likeOutcome: LikeOutcome? = null,
        val replyCount: Int,
        // The viewer's own replies and reply deletes, sent and answered: a freshness read that overlapped one brings
        // a reply count that may or may not hold it.
        val replyWritesSent: Int = 0,
        val replyWritesAnswered: Int = 0,
        val imageUrl: String?,
        val repliesOutcome: RepliesOutcome? = null,
        val repliesInFlight: Boolean = true,
        val replyInFlight: Boolean = false,
        val replyOutcome: ReplyPostOutcome? = null,
        val replyPosted: Boolean = false,
        val reportTarget: ReportTarget? = null,
        val reportMessage: PostDetailReportMessage? = null,
        val blockTarget: BlockTarget? = null,
        val blockMessage: PostDetailBlockMessage? = null,
        val blockPopBack: Boolean = false,
        val deleteTarget: String? = null,
        val deleteFailed: Boolean = false,
        val postDeleteConfirm: Boolean = false,
        val postDeleteInFlight: Boolean = false,
        val postDeleteFailed: Boolean = false,
        val postDeletePoppedBack: Boolean = false,
        // The viewer's follow of the author: null until the freshness read resolves it (no toggle meanwhile).
        val followedByViewer: Boolean? = null,
        val followInFlight: Boolean = false,
        // Bumped by every toggle tap: a freshness read applies its follow value only if this is unchanged.
        val followVersion: Int = 0,
        val followMessage: ProfileMessage? = null,
        val selfIdentity: SelfIdentity? = null,
    )

    private val state =
        MutableStateFlow(
            VmState(
                content = route.content,
                authorIsPremium = route.authorIsPremium,
                liked = route.likedByViewer,
                likeCount = route.likeCount,
                likeCountedAs = route.likedByViewer,
                replyCount = route.replyCount,
                imageUrl = route.imageUrl,
            ),
        )

    // The reply count the server is known to have, for the feeds: no optimistic delete in it, unlike the shown count.
    // Null while unknown: an entry without a like count (a chat card, a search fallback) carries placeholder counts.
    private var confirmedReplyCount: Int? = route.replyCount.takeIf { route.likeCount != null }

    private val loadMoreController =
        LoadMoreController<ReplyDto>(
            scope = viewModelScope,
            currentCursor = { (state.value.repliesOutcome as? RepliesOutcome.Loaded)?.nextCursor },
            // No load-more while the first page (or a retry) is still loading; replies have no pull-to-refresh.
            canLoadMore = { !state.value.repliesInFlight },
            fetchPage = { cursor ->
                when (val outcome = flow.loadMoreReplies(postId, cursor)) {
                    is RepliesOutcome.Loaded -> LoadMorePage.Success(outcome.replies, outcome.nextCursor)
                    else -> LoadMorePage.Failure
                }
            },
            appendItems = { items, next ->
                state.update { s ->
                    val current = s.repliesOutcome
                    if (current is RepliesOutcome.Loaded) {
                        s.copy(
                            repliesOutcome = RepliesOutcome.Loaded(current.replies + items, next),
                        )
                    } else {
                        s
                    }
                }
            },
        )

    val uiState: StateFlow<PostDetailUiState> =
        combine(
            state,
            loadMoreController.isLoadingMore,
            loadMoreController.loadMoreError,
            postDeleteRepository.deletedPostIds,
            selfProfileCache.identity,
        ) { s, loadingMore, loadMoreError, deleted, cachedIdentity ->
            s.toUiState(loadingMore, loadMoreError, postId in deleted, cachedIdentity)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            state.value.toUiState(
                false,
                false,
                postId in postDeleteRepository.deletedPostIds.value,
                selfProfileCache.identity.value,
            ),
        )

    init {
        loadReplies()
        // Supplies a like count that is not known yet. A known one is corrected by the freshness read, whose count
        // comes with its like state; this one could be older than the viewer's like.
        viewModelScope.launch {
            val count = (flow.likeCount(postId) as? LikeCountOutcome.Available)?.count?.toInt() ?: return@launch
            state.update { if (it.likeTouched || it.likeCount != null) it else it.copy(likeCount = count) }
        }
        // A text this screen does not show yet: a save that ended after the editor was closed. "Diedit" comes with a new
        // read, of this screen or of another open one for the same post. A read of its own holds what is already shown.
        viewModelScope.launch {
            var applied = postChanges.changes.value.size
            postChanges.changes.collect { log ->
                val edit = log.drop(applied).lastOrNull { it.postId == postId && it.content != null }
                applied = log.size
                if (edit?.content != null) {
                    val unseen = edit.content != state.value.content
                    state.update { it.copy(content = edit.content, editedAtIso = edit.editedAt ?: it.editedAtIso) }
                    if (unseen && edit.editedAt == null) refreshPost()
                }
            }
        }
        // The session user id for the reply authorship gates. Null (resolving / malformed token) keeps every
        // gate CLOSED: no delete item anywhere, and the block item never shows on an own reply.
        viewModelScope.launch {
            val self = selfUserIdProvider.selfUserId()
            state.update { it.copy(selfUserId = self) }
            if (self != null) {
                // Resolve OUTSIDE update: its CAS loop may re-run the lambda, which would repeat a network read.
                val identity = resolveSelfIdentity(self)
                state.update { it.copy(selfIdentity = identity ?: it.selfIdentity) }
            }
        }
    }

    /** The composer avatar's identity: the app-wide cache, else ONE self profile read (which the repository
     *  writes through to the cache). A failed / non-self read leaves it null (no avatar), retried next open. */
    private suspend fun resolveSelfIdentity(self: String): SelfIdentity? =
        selfProfileCache.identityFor(self)
            ?: (profileFlow.loadProfile(self) as? ProfileOutcome.Loaded)
                ?.profile
                ?.takeIf { it.isSelf && it.userId == self }
                ?.let { SelfIdentity(it.userId, it.username, it.displayName) }

    // ---- freshness read (mobile-post-editing) ----

    /** The single-post freshness read, on every `ON_RESUME` (the screen forwards it, incl. the return from the
     *  editor) and after a save that ended later: freshens the content + reads `editedAt` (the "Diedit" label), `isAuthor` (the Edit
     *  gate) and `authorUserId` (the block target / profile arg), and brings the like state, the counts and the
     *  image that a chat card or a search fallback did not know. `Unavailable` degrades silently. */
    fun refreshPost() {
        val before = state.value
        val changesBefore = postChanges.changes.value.size
        viewModelScope.launch {
            when (val refresh = editFlow.refreshPost(postId)) {
                is PostRefreshOutcome.Loaded -> {
                    val repliesFresh =
                        before.replyWritesSent == before.replyWritesAnswered &&
                            state.value.replyWritesSent == before.replyWritesSent
                    val writtenMeanwhile = postChanges.changes.value.drop(changesBefore).filter { it.postId == postId }
                    // An edit saved while this read ran: the answer may still hold the old text.
                    val contentFresh = writtenMeanwhile.none { it.content != null }
                    state.update {
                        // A toggle in flight, or one tapped after this read started, outranks the read's value.
                        val followFresh = !it.followInFlight && it.followVersion == before.followVersion
                        // An entry without a like count does not know the like state. Any other one keeps its own:
                        // a like tapped on the feed card may still be on its way to the server.
                        val takesLikeState = route.likeCount == null && !it.likeTouched
                        val liked = if (takesLikeState) refresh.likedByViewer ?: it.liked else it.liked
                        it.copy(
                            content = if (contentFresh) refresh.content else it.content,
                            editedAtIso = if (contentFresh) refresh.editedAt else it.editedAtIso,
                            isAuthor = refresh.isAuthor,
                            authorUserId = refresh.authorUserId,
                            authorIsPremium = refresh.authorIsPremium ?: it.authorIsPremium,
                            followedByViewer = if (followFresh) refresh.followedByViewer else it.followedByViewer,
                            liked = liked,
                            likeCount = refresh.likeCount ?: it.likeCount,
                            likeCountedAs = if (refresh.likeCount == null) it.likeCountedAs else refresh.likedByViewer ?: liked,
                            replyCount = refresh.replyCount?.takeIf { repliesFresh } ?: it.replyCount,
                            imageUrl = refresh.imageUrl ?: it.imageUrl,
                        )
                    }
                    recordFreshPost(refresh, writtenMeanwhile, repliesFresh)
                }
                PostRefreshOutcome.Unavailable -> Unit
            }
        }
    }

    /** Tells the feeds what the server said, not what this screen shows: its like state may be an older one. A part
     *  that was written while the read ran is left out, since the answer may not hold it. */
    private fun recordFreshPost(
        refresh: PostRefreshOutcome.Loaded,
        writtenMeanwhile: List<PostChange>,
        repliesFresh: Boolean,
    ) {
        val likeFresh = writtenMeanwhile.none { it.likedByViewer != null }
        val contentFresh = writtenMeanwhile.none { it.content != null }
        val freshReplyCount = refresh.replyCount?.takeIf { repliesFresh }
        if (freshReplyCount != null) confirmedReplyCount = freshReplyCount
        postChanges.record(
            PostChange(
                postId = postId,
                content = refresh.content.takeIf { contentFresh },
                editedAt = refresh.editedAt.takeIf { contentFresh },
                likedByViewer = refresh.likedByViewer.takeIf { likeFresh },
                likeCount = refresh.likeCount.takeIf { likeFresh },
                replyCount = freshReplyCount,
            ),
        )
    }

    /** One reply write the server confirmed: +1 for a reply, -1 for a delete. Called inside the write, so the feeds
     *  learn of it also when this screen was closed meanwhile. */
    private fun recordReplyWrite(delta: Int) {
        val count = ((confirmedReplyCount ?: return) + delta).coerceAtLeast(0)
        confirmedReplyCount = count
        postChanges.record(PostChange(postId, replyCount = count))
    }

    // ---- header follow toggle (post-detail-follow-and-self-avatar) ----

    /**
     * The header "Ikuti" / "Mengikuti" toggle: a no-op on an own post, before the freshness read resolved the
     * author + follow state, or while a toggle is in flight. Claims the slot + flips optimistically BEFORE the
     * launch, then issues the cancel-safe write through the shared follow seam and settles via the shared
     * `settle` (success keeps the confirmed value; 429 / constant 404 revert with their message; a network
     * error reverts silently).
     */
    fun onToggleFollow() {
        val before = state.value
        val author = before.authorUserId ?: return
        val previouslyFollowed = before.followedByViewer ?: return
        if (before.isAuthor || before.followInFlight) return
        val wantFollow = !previouslyFollowed
        state.update {
            it.copy(
                followedByViewer = wantFollow,
                followInFlight = true,
                followVersion = it.followVersion + 1,
                followMessage = null,
            )
        }
        viewModelScope.launch {
            val outcome =
                withContext(NonCancellable) { if (wantFollow) profileFlow.follow(author) else profileFlow.unfollow(author) }
            val settled = outcome.settle(previouslyFollowed = previouslyFollowed)
            state.update {
                // The settle bumps the version too: a freshness read started while the write was in flight may
                // carry the pre-write value, and must not overwrite the settled one.
                it.copy(
                    followedByViewer = settled.followed,
                    followInFlight = false,
                    followVersion = it.followVersion + 1,
                    followMessage = settled.message,
                )
            }
        }
    }

    /** Clears the follow one-shot message after the snackbar has shown it. */
    fun onFollowMessageShown() {
        state.update { it.copy(followMessage = null) }
    }

    // ---- replies list + paging ----

    /** Retry control (the replies error state) — re-fetches page 1, resetting paging. */
    fun reloadReplies() = loadReplies()

    private fun loadReplies() {
        viewModelScope.launch {
            state.update { it.copy(repliesInFlight = true) }
            // A (re)load resets paging — the fresh first page replaces any appended tail; clear the footer.
            loadMoreController.reset()
            val outcome =
                try {
                    flow.loadReplies(postId)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    RepliesOutcome.NetworkError
                }
            state.update { it.copy(repliesOutcome = outcome, repliesInFlight = false) }
        }
    }

    /** Scroll-end trigger — appends the next replies page (no-op during the initial load or at end). */
    fun onLoadMore() = loadMoreController.loadMore()

    /** Retry control on the load-more error footer — re-issues for the still-current cursor. */
    fun onRetryLoadMore() = loadMoreController.retry()

    // ---- like ----

    /**
     * The like toggle: claims the in-flight slot + flips optimistically (the shown count follows the heart) BEFORE
     * the launch (no same-frame double-tap window, 05-#10), then issues the cancel-safe write. A non-`Liked`/
     * `Unliked` outcome flips back and surfaces the outcome (banner / cap dialog). It changed nothing on the
     * server, so the next freshness read may correct the state again.
     */
    fun onToggleLike() {
        val before = state.value
        if (before.likeInFlight) return
        val wasLiked = before.liked
        state.update {
            it.copy(
                liked = !wasLiked,
                likeTouched = true,
                likeOutcome = null,
                likeInFlight = true,
            )
        }
        viewModelScope.launch {
            val outcome = withContext(NonCancellable) { flow.toggleLike(postId, currentlyLiked = wasLiked) }
            state.update {
                when (outcome) {
                    LikeOutcome.Liked, LikeOutcome.Unliked -> it.copy(likeInFlight = false)
                    is LikeOutcome.RateLimited, LikeOutcome.PostGone, LikeOutcome.NetworkError ->
                        it.copy(
                            liked = wasLiked,
                            likeTouched = before.likeTouched,
                            likeOutcome = outcome,
                            likeInFlight = false,
                        )
                }
            }
        }
    }

    /** Clears the like-cap outcome (the cap dialog's dismiss / CTA). A post-gone / network banner is NOT a
     *  one-shot — it stays until the next toggle. */
    fun onLikeCapDismissed() {
        state.update { it.copy(likeOutcome = null) }
    }

    // ---- reply composer ----

    /**
     * Submits [content] (the screen's saveable draft) when the composer gate allows it: claims the in-flight
     * slot synchronously, then issues the cancel-safe POST. A `201` prepends the reply + bumps the count with
     * NO re-fetch (if replies never loaded, page 1 is re-fetched instead) and raises the
     * [PostDetailUiState.replyPosted] one-shot so the screen clears the draft; any other outcome surfaces as
     * [PostDetailUiState.replyOutcome] (banner / cap dialog) with the draft kept.
     */
    fun onSubmitReply(content: String) {
        if (!replyComposerUiState(content, state.value.replyInFlight).submitEnabled) return
        state.update { it.copy(replyInFlight = true, replyWritesSent = it.replyWritesSent + 1) }
        viewModelScope.launch {
            val outcome =
                withContext(NonCancellable) {
                    flow.postReply(postId, content).also {
                        if (it is ReplyPostOutcome.Success) recordReplyWrite(1)
                    }
                }
            state.update { it.copy(replyWritesAnswered = it.replyWritesAnswered + 1) }
            when (outcome) {
                is ReplyPostOutcome.Success -> {
                    prependPostedReply(outcome.reply)
                    state.update { it.copy(replyInFlight = false, replyOutcome = null, replyPosted = true) }
                }
                is ReplyPostOutcome.RateLimited,
                ReplyPostOutcome.PostGone,
                ReplyPostOutcome.InvalidContent,
                ReplyPostOutcome.NetworkError,
                -> state.update { it.copy(replyInFlight = false, replyOutcome = outcome) }
            }
        }
    }

    /** Clears the [PostDetailUiState.replyPosted] one-shot after the screen has cleared its draft. */
    fun onReplyPostedShown() {
        state.update { it.copy(replyPosted = false) }
    }

    /** Clears the reply-cap outcome (the cap dialog's dismiss / CTA). The draft is untouched; a post-gone /
     *  network banner stays until the next successful reply. */
    fun onReplyCapDismissed() {
        state.update { it.copy(replyOutcome = null) }
    }

    /** Prepends the posted reply (the list is newest-first, so it lands on top of page 1; appended later pages
     *  are undisturbed) + bumps the count. If replies never loaded the prepend has nowhere to land, so page 1
     *  is re-fetched instead — the fresh page includes the reply at its true position. */
    private fun prependPostedReply(reply: ReplyDto) {
        val loaded = state.value.repliesOutcome is RepliesOutcome.Loaded
        state.update { s ->
            val current = s.repliesOutcome
            s.copy(
                repliesOutcome =
                    if (current is RepliesOutcome.Loaded) {
                        RepliesOutcome.Loaded(
                            listOf(reply) + current.replies,
                            current.nextCursor,
                        )
                    } else {
                        current
                    },
                replyCount = s.replyCount + 1,
            )
        }
        if (!loaded) reloadReplies()
    }

    // ---- own-reply delete (#497) ----

    /** Opens the delete confirmation for one of the viewer's own replies (the row offers it only when own). */
    fun onDeleteReplyClicked(replyId: String) {
        state.update { it.copy(deleteTarget = replyId) }
    }

    /** "Batal" / scrim — closes the dialog with no request. */
    fun onDeleteReplyDialogDismissed() {
        state.update { it.copy(deleteTarget = null) }
    }

    /**
     * Confirms the delete: closes the dialog, removes the row + decrements the count optimistically, then
     * issues the cancel-safe DELETE. `Deleted` keeps the optimistic state (the backend `204` is idempotent).
     * `NetworkError` puts the row back at its index, restores the count, and raises [PostDetailUiState.deleteFailed].
     * Defence in depth: only a reply this session authored is ever deleted — the backend answers `204` for a
     * stranger's reply too (anti-enumeration), which would otherwise hide that reply locally for no reason.
     */
    fun onDeleteReplyConfirmed() {
        val before = state.value
        val replyId = before.deleteTarget ?: return
        state.update { it.copy(deleteTarget = null) }
        val replies = (before.repliesOutcome as? RepliesOutcome.Loaded)?.replies ?: return
        val index = replies.indexOfFirst { it.id == replyId }
        val reply = replies.getOrNull(index) ?: return
        if (before.selfUserId == null || reply.authorId != before.selfUserId) return
        val decremented = before.replyCount > 0
        state.update { s ->
            s.copy(
                repliesOutcome = s.repliesOutcome.withoutReply(replyId),
                replyCount = if (decremented) s.replyCount - 1 else s.replyCount,
                replyWritesSent = s.replyWritesSent + 1,
            )
        }
        viewModelScope.launch {
            val outcome =
                withContext(NonCancellable) {
                    flow.deleteReply(postId, replyId).also {
                        if (it == ReplyDeleteOutcome.Deleted) recordReplyWrite(-1)
                    }
                }
            state.update { it.copy(replyWritesAnswered = it.replyWritesAnswered + 1) }
            if (outcome == ReplyDeleteOutcome.NetworkError) {
                state.update { s ->
                    s.copy(
                        repliesOutcome = s.repliesOutcome.withReplyRestored(reply, index),
                        replyCount = if (decremented) s.replyCount + 1 else s.replyCount,
                        deleteFailed = true,
                    )
                }
            }
        }
    }

    /** Clears the [PostDetailUiState.deleteFailed] one-shot after the snackbar has shown it. */
    fun onDeleteMessageShown() {
        state.update { it.copy(deleteFailed = false) }
    }

    // ---- own-post delete (mobile-post-deletion) ----

    /** Opens the delete confirmation for this post — only when it is the viewer's own (`isAuthor`). */
    fun onDeletePostClicked() {
        if (!state.value.isAuthor) return
        state.update { it.copy(postDeleteConfirm = true) }
    }

    /** "Batal" / scrim / back — closes the dialog with no request. */
    fun onDeletePostDialogDismissed() {
        state.update { it.copy(postDeleteConfirm = false) }
    }

    /**
     * Confirms the delete: closes the dialog and claims the in-flight guard synchronously (a second confirm
     * while in flight is a no-op), then issues the cancel-safe DELETE. `Deleted` leaves the id marked, so the
     * derived pop-back fires; `NetworkError` (the id already unmarked) raises the failure one-shot and the
     * viewer stays here. Defence in depth: only an own post (`isAuthor`) is ever deleted.
     */
    fun onDeletePostConfirmed() {
        val before = state.value
        if (before.postDeleteInFlight || !before.isAuthor) {
            // Never leave a dead dialog open: a confirm while the first delete is in flight just closes it.
            state.update { it.copy(postDeleteConfirm = false) }
            return
        }
        state.update { it.copy(postDeleteConfirm = false, postDeleteInFlight = true) }
        viewModelScope.launch {
            val outcome = withContext(NonCancellable) { postDeleteRepository.delete(postId) }
            state.update {
                it.copy(postDeleteInFlight = false, postDeleteFailed = outcome == PostDeleteOutcome.NetworkError)
            }
        }
    }

    /** Clears the post-delete failure one-shot after the snackbar has shown it. */
    fun onPostDeleteFailedShown() {
        state.update { it.copy(postDeleteFailed = false) }
    }

    /** Clears the pop-back one-shot after the screen has popped, so a restored composition never re-pops. */
    fun onPostDeletedPoppedBack() {
        state.update { it.copy(postDeletePoppedBack = true) }
    }

    // ---- report (mobile-content-report) ----

    /** Opens the report dialog targeting the post (the screen gates this on `!isAuthor`); the post report
     *  `target_id` is this VM's post id. */
    fun onReportPostClicked() {
        state.update { it.copy(reportTarget = ReportTarget.Post) }
    }

    /** Opens the report dialog targeting a reply (ungated by authorship). Carries ONLY the reply id (the
     *  report `target_id`); no author identity is introduced. */
    fun onReportReplyClicked(replyId: String) {
        state.update { it.copy(reportTarget = ReportTarget.Reply(replyId)) }
    }

    /** Dismiss the report dialog without submitting. */
    fun onReportDialogDismissed() {
        state.update { it.copy(reportTarget = null) }
    }

    /**
     * Submits the report for the targeted content via the shared [reportSubmitter]: post → `target_type =
     * "post"`, `target_id = postId`; reply → `target_type = "reply"`, `target_id = <reply id>`. Dismisses the
     * dialog, then maps the outcome to the one-shot message (Submitted AND Duplicate → the SAME success message
     * — anti-enumeration). A no-op if no target is set.
     */
    fun onReportSubmitted(
        category: ReportReasonCategory,
        note: String?,
    ) {
        val target = state.value.reportTarget ?: return
        state.update { it.copy(reportTarget = null) }
        val (targetType, targetId) =
            when (target) {
                ReportTarget.Post -> ReportTargetType.POST to postId
                is ReportTarget.Reply -> ReportTargetType.REPLY to target.replyId
            }
        viewModelScope.launch {
            val outcome = withContext(NonCancellable) { reportSubmitter.submit(targetType, targetId, category, note) }
            state.update { it.copy(reportMessage = postDetailReportMessage(outcome)) }
        }
    }

    /** Clears the one-shot report message after the screen has shown it. */
    fun onReportMessageShown() {
        state.update { it.copy(reportMessage = null) }
    }

    // ---- block (mobile-block-from-content) ----

    /** Opens the block dialog targeting the POST author — only for a non-authored post whose freshness read
     *  resolved an `authorUserId` and whose payload carries a username (otherwise a no-op, matching the
     *  absent affordance). */
    fun onBlockPostClicked() {
        val current = state.value
        val target = current.authorUserId ?: return
        if (current.isAuthor || route.authorUsername.isEmpty()) return
        state.update { it.copy(blockTarget = BlockTarget.Post(targetUserId = target, username = route.authorUsername)) }
    }

    /** Opens the block dialog targeting a REPLY author (the row gates it on `!isOwn` + a non-blank wire
     *  username). [authorId] is used only as the block path param (never rendered). */
    fun onBlockReplyClicked(
        replyId: String,
        authorId: String,
        username: String,
    ) {
        state.update { it.copy(blockTarget = BlockTarget.Reply(replyId = replyId, targetUserId = authorId, username = username)) }
    }

    /** Dismiss the block dialog without blocking. */
    fun onBlockDialogDismissed() {
        state.update { it.copy(blockTarget = null) }
    }

    /**
     * Confirms the block via the shared [blockSubmitter]: `Blocked` on a POST target → success toast + the
     * pop-back one-shot (the just-blocked post 404s on any re-read); `Blocked` on a REPLY target → success
     * toast + local row removal WITHOUT touching the count (the public viewer-independent counter);
     * `RateLimited`/`NetworkError` → message only. A no-op if no target is set.
     */
    fun onBlockConfirmed() {
        val target = state.value.blockTarget ?: return
        state.update { it.copy(blockTarget = null) }
        viewModelScope.launch {
            val outcome = withContext(NonCancellable) { blockSubmitter.submit(target.targetUserId) }
            state.update { s ->
                val blocked = outcome == BlockOutcome.Blocked
                s.copy(
                    blockMessage = postDetailBlockMessage(outcome),
                    blockPopBack = s.blockPopBack || (blocked && target is BlockTarget.Post),
                    repliesOutcome =
                        if (blocked && target is BlockTarget.Reply) s.repliesOutcome.withoutReply(target.replyId) else s.repliesOutcome,
                )
            }
        }
    }

    /** Clears the one-shot block message after the screen has shown it. */
    fun onBlockMessageShown() {
        state.update { it.copy(blockMessage = null) }
    }

    /** Clears the one-shot pop-back after the screen has popped. */
    fun onBlockPoppedBack() {
        state.update { it.copy(blockPopBack = false) }
    }

    private fun VmState.toUiState(
        isLoadingMore: Boolean,
        loadMoreError: Boolean,
        sessionDeleted: Boolean,
        cachedIdentity: SelfIdentity?,
    ): PostDetailUiState =
        PostDetailUiState(
            content = content,
            editedAtIso = editedAtIso,
            isAuthor = isAuthor,
            authorUserId = authorUserId,
            authorIsPremium = authorIsPremium,
            liked = liked,
            likeCount = likeCount.afterLikeChange(likeCountedAs, liked),
            likeOutcome = likeOutcome,
            replyCount = replyCount,
            imageUrl = imageUrl,
            replies = repliesUiState(repliesOutcome, repliesInFlight, selfUserId),
            selfResolved = selfUserId != null,
            isLoadingMore = isLoadingMore,
            loadMoreError = loadMoreError,
            replyInFlight = replyInFlight,
            replyOutcome = replyOutcome,
            replyPosted = replyPosted,
            reportTarget = reportTarget,
            reportMessage = reportMessage,
            blockTarget = blockTarget,
            blockMessage = blockMessage,
            blockPopBack = blockPopBack,
            deleteTarget = deleteTarget,
            deleteFailed = deleteFailed,
            postDeleteConfirm = postDeleteConfirm,
            postDeleteFailed = postDeleteFailed,
            postDeletedPopBack = sessionDeleted && !postDeleteInFlight && !postDeletePoppedBack,
            followToggle = followToggleUi(isAuthor, authorUserId, followedByViewer, followInFlight),
            followMessage = followMessage,
            // The app-wide cache (observed, so an identity edited elsewhere shows at once) wins over the
            // one-off read's result; either only for the signed-in user.
            selfIdentity = cachedIdentity?.takeIf { it.userId == selfUserId } ?: selfIdentity,
        )
}

/** The loaded list minus [replyId] (cursor untouched); any non-loaded outcome is returned as-is. */
private fun RepliesOutcome?.withoutReply(replyId: String): RepliesOutcome? =
    if (this is RepliesOutcome.Loaded) RepliesOutcome.Loaded(replies.filterNot { it.id == replyId }, nextCursor) else this

/** The loaded list with [reply] back at [index] — unless a reload already re-listed it.
 *  ponytail: index clamp, so a reply prepended while the DELETE was in flight shifts the restore by one row;
 *  re-anchor on the neighbouring reply id if that ever matters (the next reload reconciles it anyway). */
private fun RepliesOutcome?.withReplyRestored(
    reply: ReplyDto,
    index: Int,
): RepliesOutcome? {
    if (this !is RepliesOutcome.Loaded || replies.any { it.id == reply.id }) return this
    val at = index.coerceIn(0, replies.size)
    return RepliesOutcome.Loaded(replies.take(at) + reply + replies.drop(at), nextCursor)
}
