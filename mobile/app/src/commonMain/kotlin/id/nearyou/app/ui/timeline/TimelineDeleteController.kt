package id.nearyou.app.ui.timeline

import id.nearyou.app.data.post.PostDeleteOutcome
import id.nearyou.app.data.post.PostDeleteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The ONE shared feed own-post delete lifecycle (`mobile-post-deletion`) — the Nearby and Global feed
 * ViewModels each hold an instance, mirroring [TimelineBlockController]. Compose-free, commonTest-testable.
 *
 * One-shot state, never an event stream (docs/11 § 2.2):
 * - [deleteTarget] — the post id while the shared `DeleteConfirmDialog` is shown; cleared on dismiss/confirm.
 * - [deleteFailed] — the failure snackbar flag; cleared by [onMessageShown].
 *
 * The card disappears through the repository's session-deleted set (the host VM filters it at projection
 * time), so a failure needs no restore here: the repository unmarks the id and the card comes back at its
 * original index. Authorship gating lives in the host VM (only own posts are ever offered the action).
 */
class TimelineDeleteController(
    private val repository: PostDeleteRepository,
    private val scope: CoroutineScope,
    // Runs once the server confirms a delete (never on failure): the profile re-reads its header count.
    private val onDeleted: () -> Unit = {},
) {
    private val _deleteTarget = MutableStateFlow<String?>(null)

    /** Non-null while the delete confirmation dialog should be shown, carrying the target post id. */
    val deleteTarget: StateFlow<String?> = _deleteTarget.asStateFlow()

    private val _deleteFailed = MutableStateFlow(false)

    /** True while the one-shot failure snackbar should be shown. */
    val deleteFailed: StateFlow<Boolean> = _deleteFailed.asStateFlow()

    /** The card kebab's "Hapus postingan" tap — opens the dialog targeting [postId]. */
    fun onDeleteClicked(postId: String) {
        _deleteTarget.value = postId
    }

    /** "Batal" / scrim / back — closes the dialog with no request. */
    fun onDialogDismissed() {
        _deleteTarget.value = null
    }

    /** Confirms: closes the dialog, then issues the must-complete DELETE (NonCancellable). A no-op without
     *  a target. */
    fun onConfirmed() {
        val postId = _deleteTarget.value ?: return
        _deleteTarget.value = null
        scope.launch {
            val outcome = withContext(NonCancellable) { repository.delete(postId) }
            if (outcome == PostDeleteOutcome.NetworkError) _deleteFailed.value = true else onDeleted()
        }
    }

    /** Clears the one-shot [deleteFailed] after the host has shown it. */
    fun onMessageShown() {
        _deleteFailed.value = false
    }
}
