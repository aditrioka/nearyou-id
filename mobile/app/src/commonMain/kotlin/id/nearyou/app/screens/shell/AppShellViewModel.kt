package id.nearyou.app.screens.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.chat.ConversationsFlow
import id.nearyou.app.notifications.NotificationsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The authenticated app shell's state holder (docs/11 §2.2), owning the two nav **badges**: the Notifikasi unread
 * count and the Pesan unread-conversation count (chat-bottom-nav-section).
 * Resolved via `viewModel { … }` inside [AppShellScreen] — which IS the `HomeRoute` `NavEntry` — so the VM
 * binds to that store and the count survives **configuration changes (rotation)** AND bottom-nav **section
 * switches**, mirroring the `HomeRoute`-scoped feed / notifications ViewModels (audit 05-#9 moved the fetch off
 * the composable).
 *
 * Each count is re-read from the server (never derived locally) at exactly these triggers
 * (`mobile-home-tab-host`, `mobile-notifications-live-unread-badge`):
 * - once in [init] (shell composition);
 * - [refreshUnreadCount] when the user leaves the Notifikasi section, [refreshChatUnreadCount] when they leave Pesan and,
 *   on a wide tablet, when a conversation opens beside the list, is read there, or gets a message there;
 * - each **push arrival** on [pushArrivals] after construction — the value current at construction is
 *   dropped (the [init] read covers it), and the read runs inline in the collector so a burst during an
 *   in-flight read conflates to one trailing read (the `StateFlow` keeps only the latest value);
 * - each [onResumed] except the first (the silent `ON_RESUME` re-read, docs/11 §2.3).
 *
 * Never polled: no timer, loop or repeating delay. A failed/absent read changes nothing: the count keeps its
 * last value (0 before the first successful read, so no badge and never an error). The two counts read
 * independently, each arrival collector its own, so a stalled or failing read of one never holds the other.
 * Overlapping reads of one count are not ordered: the last to finish wins, as before (design D5).
 */
class AppShellViewModel(
    private val flow: NotificationsFlow,
    private val conversations: ConversationsFlow,
    pushArrivals: StateFlow<Long> = MutableStateFlow(0L),
) : ViewModel() {
    private val unreadCount = MutableStateFlow(0L)
    private val chatUnreadCount = MutableStateFlow(0)

    // The first ON_RESUME arrives with the shell's first composition, which the init read already covers.
    // ponytail: keyed to the first resume, not to construction. If the entry leaves before ever reaching
    // RESUMED (a cancelled predictive back over a restored stack), the next real resume is skipped; any later
    // trigger corrects it.
    private var resumedOnce = false

    /**
     * The single shell UI state (docs/11 §2.2): both counts folded into [AppShellUiState] via [stateIn]
     * — computed in the VM, not re-derived in the composable. Each badge is shown only above 0.
     */
    val uiState: StateFlow<AppShellUiState> =
        combine(unreadCount, chatUnreadCount) { notifications, chats -> AppShellUiState(notifications, chats) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppShellUiState())

    init {
        refreshUnreadCount()
        refreshChatUnreadCount()
        viewModelScope.launch {
            pushArrivals.drop(1).collect { readUnreadCount() }
        }
        viewModelScope.launch {
            pushArrivals.drop(1).collect { readChatUnreadCount() }
        }
    }

    /** Re-reads the unread count once (construction, leaving the Notifikasi section, a non-first resume). */
    fun refreshUnreadCount() {
        viewModelScope.launch { readUnreadCount() }
    }

    /** Re-reads the Pesan count once (construction, leaving the Pesan section, a non-first resume). */
    fun refreshChatUnreadCount() {
        viewModelScope.launch { readChatUnreadCount() }
    }

    /** The shell forwards every `ON_RESUME`; the first one is skipped (see [resumedOnce]). */
    fun onResumed() {
        if (resumedOnce) {
            refreshUnreadCount()
            refreshChatUnreadCount()
        } else {
            resumedOnce = true
        }
    }

    private suspend fun readUnreadCount() {
        flow.unreadCount()?.let { unreadCount.value = it }
    }

    private suspend fun readChatUnreadCount() {
        conversations.unreadConversationCount()?.let { chatUnreadCount.value = it }
    }
}

/** The shell's single UI state (docs/11 §2.2): the Notifikasi unread count and the Pesan unread-conversation count. */
data class AppShellUiState(
    val unreadCount: Long = 0L,
    val chatUnreadCount: Int = 0,
) {
    /** The bottom-nav Notifikasi badge is shown only when there are unread notifications (count > 0). */
    val showBadge: Boolean get() = unreadCount > 0
}
