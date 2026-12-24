package id.nearyou.app.screens.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.chat.ChatFlow
import id.nearyou.app.chat.ChatThreadOutcome
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.chat.SendOutcome
import id.nearyou.app.chat.ThreadPartner
import id.nearyou.app.chat.ThreadPartnerOutcome
import id.nearyou.app.chat.ViewerIdProvider
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.data.report.ReportTargetType
import id.nearyou.app.infra.supabaserealtime.ChatMessageInbound
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeRejoined
import id.nearyou.app.infra.supabaserealtime.ChatRealtimeSubscriber
import id.nearyou.app.infra.supabaserealtime.ReadReceiptInbound
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.post.PostRefreshOutcome
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * `ChatThreadRoute`-scoped ViewModel (design D4). It owns the merge of three message sources into one
 * ordered, id-deduplicated list (the pure [mergeChatMessages] + [chatMessageRows] + [markDayStarts]):
 *  1. **REST history** — first page on entry + a REST resync on every (re)subscribe (no-outbox recovery);
 *     older pages on scroll-up via [loadOlder].
 *  2. **Optimistic sends** — appended locally on [send]; the temp client id is reconciled to the server
 *     id from the 201 so a realtime echo collapses by id (no duplicate).
 *  3. **Realtime inbound** — [chatRealtimeSubscriber] collected in [viewModelScope]; each message merged
 *     by id (a redaction inbound flips an existing row's content to null IN PLACE).
 *
 * A realtime/token failure NEVER breaks the screen: the collector loop logs + retries, and the thread
 * stays usable in REST-only mode (send still maps via REST; pull-to-refresh / [retry] resyncs). The
 * subscription is cold — collection starts on construction and is torn down when the VM is cleared.
 *
 * Shadow-ban is server-authoritative (design D6): the client carries NO ban signal; an own-message echo
 * collapses via the id-dedupe, not a client-side filter.
 *
 * Each live shared-post card's edit state is read once per thread visit via [postEditFlow] (`single-post-read`
 * `editedAt`, `chat-embed-live-edit-banner` D2) and projected onto [ChatMessageRow.editedSinceShared].
 *
 * Mark-read runs only while the thread is shown (`mobile-chat` § "An open thread marks the conversation read"): the
 * screen forwards [onScreenShown] / [onScreenHidden]; a trigger while hidden sets one pending flag, and the next show
 * loads the first page before the mark (or sends it at once on the very first show). The partner read-through
 * (`chat-read-receipts`) comes from each first-page load and from the partner's `read_receipt` events, and is folded
 * into [ChatMessageRow.isRead] by [foldReadThrough].
 *
 * The header reads its partner from the conversation (`chat-thread-header-menu`): the route's display fields first,
 * then [ChatFlow.loadPartner] on creation, on [retry], after a block from the menu and, while no read has succeeded,
 * after each loaded first page; the latest read wins. The menu blocks / reports through the shared [BlockSubmitter] /
 * [reportSubmitter]. All of it is the one [chrome] signal.
 */
@OptIn(ExperimentalUuidApi::class)
class ChatThreadViewModel(
    private val conversationId: String,
    private val flow: ChatFlow,
    private val chatRealtimeSubscriber: ChatRealtimeSubscriber,
    private val viewerIdProvider: ViewerIdProvider,
    private val reportSubmitter: ReportSubmitter,
    private val postEditFlow: PostEditFlow,
    private val nowIso: () -> String = { Clock.System.now().toString() },
    private val resubscribeDelayMillis: Long = RESUBSCRIBE_DELAY_MILLIS,
    private val diagnosticLog: (String) -> Unit = {},
    // mobile-post-deletion: the app-wide session-deleted set; an embed of a post in it renders deleted.
    private val deletedPostIds: StateFlow<Set<String>>,
    // mobile-post-card-send-message: the post a card's send action opened this thread with (ChatThreadRoute.pendingEmbed).
    pendingEmbed: PendingPostEmbed? = null,
    // chat-thread-header-menu: the menu's block seam and the route's display fields (the header's first paint).
    private val blockSubmitter: BlockSubmitter,
    partnerDisplayName: String,
    partnerUsername: String,
    partnerIsPremium: Boolean,
) : ViewModel() {
    // The three id-keyed sources (a map = update-in-place dedupe; the pure merge unions their values).
    private val rest = LinkedHashMap<String, ChatMessage>()
    private val optimistic = LinkedHashMap<String, ChatMessage>()
    private val realtime = LinkedHashMap<String, ChatMessage>()

    // Shared post id → its live `editedAt`; a present-but-null entry is a claimed read whose result is unknown
    // (in flight / Unavailable / never edited) → no banner.
    private val liveEditedAt = HashMap<String, String?>()

    // The viewer's own id (JWT sub) for own-vs-other alignment; "" until resolved (optimistic sends still
    // mark own because they use this same value). Never rendered.
    private var viewerId: String = ""

    // The cursor to fetch yet-OLDER messages (from the first page; advanced by loadOlder, untouched by resync).
    // [olderCursorSet] tells "not loaded yet" from "paged to the end" (both null), so a resync after the last older
    // page cannot rewind paging to the second page.
    private var olderCursor: String? = null
    private var olderCursorSet: Boolean = false
    private var tempCounter: Int = 0

    private val _listChanges = MutableStateFlow(0)

    /** Counts up when the conversation list may be out of date: this conversation was marked read, or a message was sent. */
    val listChanges: StateFlow<Int> = _listChanges.asStateFlow()

    // chat-unread-badge (design D3): one mark-read in flight; triggers during it collapse into one trailing call.
    // All touched on viewModelScope's main dispatcher, so plain vars suffice.
    private var markReadInFlight = false
    private var markReadPending = false

    // mobile-chat § "An open thread marks the conversation read": shown between the screen's ON_RESUME and its next
    // ON_PAUSE (or leaving composition). [markReadWanted] is the one pending flag a trigger sets while hidden; it is
    // cleared only when markRead is actually called. [firstPageLoads] counts first-page loads in flight, so a show
    // with the flag set lets one of them mark read instead of starting another.
    private var shown = false
    private var everShown = false
    private var markReadWanted = false
    private var firstPageLoads = 0

    // chat-read-receipts: how far the partner has read the viewer's messages (never moves backwards on an event).
    // [receiptEvents] counts applied partner events, so a first-page load without the field clears the value only
    // when no event was applied after its request started.
    private var partnerReadThrough: Instant? = null
    private var receiptEvents = 0

    // Counts confirmed menu blocks: a first-page load that was in flight when one landed carries a stale value.
    private var blocksConfirmed = 0

    // The merged, day-marked rows ([markDayStarts]: the first loaded row's day chip waits until no older page remains).
    private val _rows = MutableStateFlow<List<ChatMessageRow>>(emptyList())
    val rows: StateFlow<List<ChatMessageRow>> = _rows.asStateFlow()

    private val _historyOutcome = MutableStateFlow<ChatThreadOutcome?>(null)
    val historyOutcome: StateFlow<ChatThreadOutcome?> = _historyOutcome.asStateFlow()

    private val initialLoad = MutableStateFlow(true)

    // The pull-to-refresh indicator over retained content (mobile-design-system § "Canonical list loading and
    // refresh pattern") — set ONLY by the user's [retry]; the realtime loop's background resync stays silent.
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    /**
     * The single content screen state (docs/11 §2.2): the pure [chatThreadUiState] projection folded into
     * the ViewModel via [stateIn] over the three message-state inputs — the raw history [historyOutcome] +
     * the private [initialLoad] flag + the realtime-merged [rows] — computed once per input change, NOT
     * re-derived in the composable. `Loading` until the first history outcome arrives; the initial-load flag
     * is subsumed here (no separate public flow). The send-bar (`sendBarState`) and the report one-shots are
     * orthogonal signals and are NOT folded into this content state.
     */
    val uiState: StateFlow<ChatThreadUiState> =
        combine(_historyOutcome, initialLoad, _rows) { outcome, isInitialLoad, rows ->
            chatThreadUiState(outcome, isInitialLoad, rows)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatThreadUiState.Loading)

    // The post the next send embeds (rendered as the input-bar preview). Cleared by a Sent or the preview's close.
    private val _pendingEmbed = MutableStateFlow(pendingEmbed)
    val pendingEmbed: StateFlow<PendingPostEmbed?> = _pendingEmbed.asStateFlow()

    private val _sendOutcome = MutableStateFlow<SendOutcome?>(null)
    val sendOutcome: StateFlow<SendOutcome?> = _sendOutcome.asStateFlow()

    private val _sendInFlight = MutableStateFlow(false)
    val sendInFlight: StateFlow<Boolean> = _sendInFlight.asStateFlow()

    // mobile-chat-message-report: the message id the report dialog targets (null = no dialog) + the
    // one-shot report-result message. Both nullable VM state cleared via callbacks (onReportDialogDismissed
    // / onReportMessageShown) — NOT a Channel/SharedFlow bus (docs/11 §2.2). The report target_id is the
    // message id ALONE; senderId never enters this path (PII discipline — the row already dropped it).
    private val _reportTargetMessageId = MutableStateFlow<String?>(null)
    val reportTargetMessageId: StateFlow<String?> = _reportTargetMessageId.asStateFlow()

    private val _reportMessage = MutableStateFlow<ChatReportMessage?>(null)
    val reportMessage: StateFlow<ChatReportMessage?> = _reportMessage.asStateFlow()

    // chat-thread-header-menu (design D3/D7). The partner id never enters [chrome] except as the one-shot profile target,
    // and is null for a masked partner or before the first successful read (every menu action is then a no-op).
    private var partnerId: String? = null
    private var partnerJob: Job? = null
    private var partnerLoaded = false
    private var blockInFlight = false

    private val _chrome =
        MutableStateFlow(ThreadChrome(header = ThreadHeader(partnerDisplayName, partnerUsername, partnerIsPremium)))
    val chrome: StateFlow<ThreadChrome> = _chrome.asStateFlow()

    init {
        readPartner()
        viewModelScope.launch {
            viewerId = viewerIdProvider.viewerId().orEmpty()
            recompute()
        }
        // A post deleted on this device (e.g. from a post-detail opened off a card) re-projects its cards.
        // recompute() is idempotent, so the replayed current value is harmless (and never lost).
        viewModelScope.launch { deletedPostIds.collect { recompute() } }
        // The realtime loop: each iteration does a REST first-page resync THEN (re)subscribes. The first
        // iteration's resync IS the initial load (drives the skeleton); a later iteration is the no-outbox
        // recovery on a failed subscription (design D4): a failed token, a refused join, a closed channel. The SDK
        // repairs a dropped socket itself. A realtime failure degrades to REST-only.
        viewModelScope.launch {
            var initial = true
            var pauseMillis = resubscribeDelayMillis
            while (isActive) {
                resyncFirstPage(initial = initial)
                initial = false
                try {
                    chatRealtimeSubscriber.subscribe(parseConversationId()).collect { event ->
                        // Any event (a message, a read receipt or a rejoin) proves the connection works: the next
                        // pause is short again.
                        pauseMillis = resubscribeDelayMillis
                        when (event) {
                            is ChatMessageInbound -> onRealtime(event)
                            is ReadReceiptInbound -> onReadReceipt(event)
                            // The SDK rejoined on its own after a drop: what was broadcast meanwhile is lost, so reload
                            // the first page beside the subscription (a load already in flight may predate the drop).
                            ChatRealtimeRejoined -> viewModelScope.launch { resyncFirstPage(initial = false) }
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    // Realtime transport/token failure — log (no content/token), degrade to REST-only.
                    diagnosticLog("chat_realtime_subscribe_failed")
                }
                // The flow failed (or completed). Back off before the next resync + re-subscribe so a persistent
                // failure cannot hot-loop (the thread stays usable in REST-only mode meanwhile). The pause doubles:
                // a failing turn can cost our server up to 12 refresh POSTs (mobile-chat § "Reconnect resyncs via REST …").
                delay(pauseMillis)
                pauseMillis = (pauseMillis * 2).coerceAtMost(RESUBSCRIBE_MAX_DELAY_MILLIS)
            }
        }
    }

    /** Pull-to-refresh + error-retry: re-fetch the newest page and merge (keeps the list mounted). */
    fun retry() {
        if (_isRefreshing.value || initialLoad.value) return
        _isRefreshing.value = true
        readPartner()
        viewModelScope.launch {
            try {
                resyncFirstPage(initial = false)
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    /** Load-older on scroll-up: fetch the next OLDER page via the cursor and merge by id. No-op at the end. */
    fun loadOlder() {
        val cursor = olderCursor ?: return
        viewModelScope.launch {
            when (val outcome = flow.loadHistory(conversationId, cursor = cursor)) {
                is ChatThreadOutcome.Loaded -> {
                    mergeRest(outcome.messages.map { it.toChatMessage() })
                    setOlderCursor(outcome.nextCursor)
                    recompute()
                }
                // A failed older-page fetch leaves the loaded thread intact (no error chrome for paging).
                else -> diagnosticLog("chat_load_older_failed")
            }
        }
    }

    /**
     * Optimistic send + POST, reconciling the server id; maps the result to a [SendOutcome]. A [pendingEmbed] rides
     * along (blank [content] → an embed-only message) and is cleared only by a `Sent`, so a retry still carries it.
     */
    fun send(content: String) {
        val embed = _pendingEmbed.value
        if (_sendInFlight.value || !canSubmitChat(content, hasEmbed = embed != null)) return
        val text = content.takeIf { it.isNotBlank() }
        val tempId = "temp-${tempCounter++}"
        val tempMessage =
            ChatMessage(
                id = tempId,
                senderId = viewerId,
                content = text,
                createdAtIso = nowIso(),
                isRedacted = false,
                embeddedPostId = embed?.postId,
                embeddedPostSnapshot = embed?.snapshot,
                isPending = true,
            )
        optimistic[tempId] = tempMessage
        _sendOutcome.value = null
        // Claim the in-flight slot synchronously (no same-frame double-send window). Recompute to render
        // the optimistic bubble immediately.
        _sendInFlight.value = true
        recompute()
        viewModelScope.launch {
            try {
                // docs/11 §2.2: a write runs to its end. Beside the list, a tap on another row closes this thread at once.
                when (val outcome = withContext(NonCancellable) { flow.send(conversationId, text, embed?.postId) }) {
                    is SendOutcome.Sent -> {
                        _pendingEmbed.value = null
                        // Reconcile temp id → server id IN PLACE so a realtime echo dedupes by id.
                        optimistic.remove(tempId)
                        val server = outcome.message.toChatMessage()
                        optimistic[server.id] = server
                        // Keep the Sent outcome so the screen can clear the input + run the first-send
                        // notification-permission prompt (task 9.4); sendBarState maps Sent → Idle.
                        _sendOutcome.value = outcome
                        _listChanges.value++
                        recompute()
                    }
                    else -> {
                        // Failed send: drop the optimistic bubble + surface the outcome's banner.
                        optimistic.remove(tempId)
                        _sendOutcome.value = outcome
                        recompute()
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                optimistic.remove(tempId)
                _sendOutcome.value = SendOutcome.NetworkError
                recompute()
            } finally {
                _sendInFlight.value = false
            }
        }
    }

    /** The preview's close control: the next send carries no embed. */
    fun dismissPendingEmbed() {
        _pendingEmbed.value = null
    }

    /** Clears the one-shot send outcome: a dismissed cap dialog, or a `Sent` the screen has consumed. */
    fun clearSendOutcome() {
        _sendOutcome.value = null
    }

    /**
     * mobile-chat-message-report: open the report dialog targeting a received chat message (the long-press
     * "Laporkan"; the screen gates this on `row.isReportable`). Carries ONLY [messageId] (the report
     * `target_id`) — never a sender identity (PII discipline).
     */
    fun onReportMessageClicked(messageId: String) {
        _reportTargetMessageId.value = messageId
    }

    /** Dismiss the report dialog without submitting (clears the target one-shot). */
    fun onReportDialogDismissed() {
        _reportTargetMessageId.value = null
    }

    /**
     * Submit the report for the currently-targeted chat message via the shared [reportSubmitter]
     * (`target_type = "chat_message"`, `target_id = <message id>`). Dismisses the dialog, then maps the
     * shared [id.nearyou.app.data.report.ReportOutcome] to the one-shot [ChatReportMessage] (Submitted AND
     * Duplicate → the SAME success — anti-enumeration, design D4). A no-op if no target is set (defensive).
     */
    fun onReportSubmitted(
        category: ReportReasonCategory,
        note: String?,
    ) {
        val messageId = _reportTargetMessageId.value ?: return
        // Close the dialog immediately (the submission result surfaces as the one-shot message).
        _reportTargetMessageId.value = null
        viewModelScope.launch {
            val outcome = reportSubmitter.submit(ReportTargetType.CHAT_MESSAGE, messageId, category, note)
            _reportMessage.value = chatReportMessage(outcome)
        }
    }

    /** Clears the one-shot [reportMessage] after the screen has shown it (so it does not re-fire on
     *  recomposition / config change). */
    fun onReportMessageShown() {
        _reportMessage.value = null
    }

    /** "Lihat profil": the one-shot profile target; the screen navigates, then calls [onProfileOpened]. */
    fun onViewProfileClicked() {
        val id = partnerId ?: return
        _chrome.update { it.copy(openProfileUserId = id) }
    }

    fun onProfileOpened() {
        _chrome.update { it.copy(openProfileUserId = null) }
    }

    /**
     * The menu's confirmed block (design D5). One block at a time; the write finishes even if the thread closes
     * (docs/11 § 2.2). A `Blocked` result keeps the thread open with the send-blocked banner, drops the city, re-reads
     * the partner, and leaves only "Laporkan" in the menu for this visit.
     */
    fun onBlockConfirmed() {
        val id = partnerId ?: return
        if (blockInFlight) return
        blockInFlight = true
        viewModelScope.launch {
            try {
                val outcome = withContext(NonCancellable) { blockSubmitter.submit(id) }
                if (outcome == BlockOutcome.Blocked) {
                    _sendOutcome.value = SendOutcome.Blocked
                    _chrome.update { it.copy(header = it.header.copy(city = null), reportOnly = true) }
                    // The server shares no read state across a block, so the ticks go now, not at the next load.
                    blocksConfirmed++
                    partnerReadThrough = null
                    recompute()
                    readPartner()
                }
                _chrome.update { it.copy(menuMessage = threadBlockMessage(outcome)) }
            } finally {
                blockInFlight = false
            }
        }
    }

    /** The menu's partner report: a `user` report, the profile's dialog and copy (not the message report). */
    fun onPartnerReportSubmitted(
        category: ReportReasonCategory,
        note: String?,
    ) {
        val id = partnerId ?: return
        viewModelScope.launch {
            val outcome = withContext(NonCancellable) { reportSubmitter.submit(ReportTargetType.USER, id, category, note) }
            _chrome.update { it.copy(menuMessage = threadReportMessage(outcome)) }
        }
    }

    /**
     * The screen is on screen: its lifecycle `ON_RESUME`, or coming back into composition while resumed. With a mark
     * pending, the very first show sends it at once (nothing was hidden yet); a later show first loads the first page
     * and marks read from that load's `Loaded` outcome, or lets a first-page load already in flight do it.
     */
    fun onScreenShown() {
        if (shown) return
        shown = true
        val firstShow = !everShown
        everShown = true
        if (!markReadWanted) return
        when {
            firstShow -> markRead()
            firstPageLoads == 0 -> viewModelScope.launch { resyncFirstPage(initial = false) }
            // else: the load in flight marks read from its Loaded outcome.
        }
    }

    /** The screen left the screen: its lifecycle `ON_PAUSE`, or it left composition (a screen pushed on top, popped). */
    fun onScreenHidden() {
        shown = false
        // A trailing call queued while shown becomes the pending flag, so the next show loads the first page before it
        // marks (it must not fire on resume ahead of that load).
        if (markReadPending) {
            markReadPending = false
            markReadWanted = true
        }
    }

    /** Clears the one-shot [ThreadChrome.menuMessage] after the snackbar showed it. */
    fun onMenuMessageShown() {
        _chrome.update { it.copy(menuMessage = null) }
    }

    // The latest read wins: a new read cancels the one in flight, so an older answer never lands after a newer one.
    // Only a Loaded writes the header; Unavailable keeps whatever it holds (the route fields, or the last partner).
    private fun readPartner() {
        val replaced = partnerJob
        partnerJob =
            viewModelScope.launch {
                val outcome = flow.loadPartner(conversationId)
                if (outcome is ThreadPartnerOutcome.Loaded) applyPartner(outcome.partner)
            }
        // Last: the cancel resumes [readMissingPartner] at once, and it must already see the newer read.
        replaced?.cancel()
    }

    /**
     * A loaded page proves the connection works, so a partner no read has returned yet is read once more: a thread opened
     * offline gets its city and menu by itself (section-back-to-home). A read still in flight is awaited, not repeated.
     */
    private fun readMissingPartner() {
        if (partnerLoaded) return
        val pending = partnerJob
        viewModelScope.launch {
            pending?.join()
            // A newer read (a pull) replaced the pending one: it speaks for itself.
            if (!partnerLoaded && partnerJob === pending) readPartner()
        }
    }

    private fun applyPartner(partner: ThreadPartner) {
        partnerLoaded = true
        val masked = isMaskedPartner(partner.username, partner.displayName)
        partnerId = if (masked) null else partner.userId
        _chrome.update { chrome ->
            chrome.copy(
                header =
                    ThreadHeader(
                        displayName = partner.displayName,
                        username = partner.username,
                        isPremium = partner.isPremium,
                        // After a block in this visit the city stays gone, whatever a read returns.
                        city = partner.locationCity.takeUnless { masked || chrome.reportOnly },
                        hasMenu = !masked,
                    ),
            )
        }
    }

    private fun setOlderCursor(cursor: String?) {
        olderCursor = cursor
        olderCursorSet = true
    }

    private suspend fun resyncFirstPage(initial: Boolean) {
        val eventsAtStart = receiptEvents
        val blocksAtStart = blocksConfirmed
        firstPageLoads++
        try {
            when (val outcome = flow.loadHistory(conversationId, cursor = null)) {
                is ChatThreadOutcome.Loaded -> {
                    mergeRest(outcome.messages.map { it.toChatMessage() })
                    // Set the older-page cursor only on the first successful load (resync must not rewind paging).
                    if (!olderCursorSet) setOlderCursor(outcome.nextCursor)
                    // A block that landed during this load makes its value stale: treat it as absent.
                    val server = outcome.partnerReadThrough?.takeIf { blocksConfirmed == blocksAtStart }
                    applyServerReadThrough(server?.let(Instant::parseOrNull), eventsAtStart)
                    _historyOutcome.value = outcome
                    recompute()
                    // This page (initial load, resubscribe resync, pull-to-refresh) is read once it is on screen.
                    requestMarkRead()
                    readMissingPartner()
                }
                else -> _historyOutcome.value = outcome
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            _historyOutcome.value = ChatThreadOutcome.NetworkError
        } finally {
            firstPageLoads--
            if (initial) initialLoad.value = false
        }
    }

    private fun mergeRest(messages: List<ChatMessage>) {
        for (message in messages) rest[message.id] = message
    }

    private fun onRealtime(inbound: ChatMessageInbound) {
        realtime[inbound.id.toString()] =
            ChatMessage(
                id = inbound.id.toString(),
                senderId = inbound.senderId.toString(),
                content = inbound.content,
                createdAtIso = inbound.createdAt.toString(),
                isRedacted = inbound.redactedAt != null,
                // chat-embedded-posts: carry the embed so a realtime-delivered share renders the card.
                embeddedPostId = inbound.embeddedPostId?.toString(),
                embeddedPostSnapshot = inbound.embeddedPostSnapshot,
            )
        recompute()
        // A partner message landing on the open thread is read on arrival (never left unread); the viewer's own
        // echo is not a trigger. Before the viewer id resolves ("") every inbound counts as the partner's: a spare
        // idempotent PATCH, never a missed one.
        if (inbound.senderId.toString() != viewerId) requestMarkRead()
    }

    // chat-read-receipts: only the partner's event, and only once the viewer id is known (the viewer's own event refers
    // to the partner's messages). Raises the value, never lowers it; sends no request.
    private fun onReadReceipt(event: ReadReceiptInbound) {
        if (viewerId.isEmpty() || event.readerId.toString() == viewerId) return
        receiptEvents++
        val held = partnerReadThrough
        if (held == null || event.readThrough > held) {
            partnerReadThrough = event.readThrough
            recompute()
        }
    }

    // A first-page value raises the held one (the server value never moves backwards, so an older answer cannot take
    // back a newer live tick). No value clears it (a switch was turned off), unless an event landed during the load.
    private fun applyServerReadThrough(
        server: Instant?,
        eventsAtStart: Int,
    ) {
        val held = partnerReadThrough
        partnerReadThrough =
            when {
                server != null -> if (held != null && held > server) held else server
                receiptEvents == eventsAtStart -> null
                else -> held
            }
    }

    // A trigger marks read only while the thread is shown; while hidden it sets the one pending flag (onScreenShown).
    private fun requestMarkRead() {
        if (shown) markRead() else markReadWanted = true
    }

    /**
     * `PATCH …/read` for this conversation (design D3), conflated: while one is in flight, further triggers set
     * [markReadPending] and the loop issues exactly one trailing call ([onScreenHidden] turns a queued one into the
     * pending flag, so it waits for the next show's first-page load). The network leg is a must-complete write
     * (docs/11 §2.2), so leaving the thread right after the load still lands it. A failure is silent (the repository
     * logs the status); the next load or partner message retries.
     */
    private fun markRead() {
        markReadWanted = false
        if (markReadInFlight) {
            markReadPending = true
            return
        }
        markReadInFlight = true
        viewModelScope.launch {
            try {
                do {
                    markReadPending = false
                    withContext(NonCancellable) { flow.markRead(conversationId) }
                    _listChanges.value++
                } while (markReadPending) // only set while shown; onScreenHidden turns it into the pending flag
            } finally {
                markReadInFlight = false
            }
        }
    }

    private fun recompute() {
        val merged = mergeChatMessages(rest.values.toList(), optimistic.values.toList(), realtime.values.toList())
        val rows = chatMessageRows(merged, viewerId, liveEditedAt, deletedPostIds.value)
        _rows.value = foldReadThrough(markDayStarts(rows, hasOlder = olderCursor != null), partnerReadThrough)
        // A stored message (REST or realtime, not an optimistic row) triggers the notification prompt (design D6).
        if (!_chrome.value.hasStoredMessage && (rest.isNotEmpty() || realtime.isNotEmpty())) {
            _chrome.update { it.copy(hasStoredMessage = true) }
        }
        // Only a live card is read: a redacted row has no card, and a deleted-source row carries a null post id.
        rows.forEach { row -> if (row.hasEmbeddedPost) row.embeddedPostId?.let(::readLiveEditState) }
    }

    // ponytail: one read per shared post per thread visit — an edit made while the thread stays open shows on the
    // next visit. A read, so it stays cancellable (docs/11 §2.2 reserves NonCancellable for writes).
    private fun readLiveEditState(postId: String) {
        if (postId in liveEditedAt) return
        liveEditedAt[postId] = null
        viewModelScope.launch {
            val outcome = postEditFlow.refreshPost(postId)
            if (outcome is PostRefreshOutcome.Loaded && outcome.editedAt != null) {
                liveEditedAt[postId] = outcome.editedAt
                recompute()
            }
        }
    }

    private fun parseConversationId(): Uuid = Uuid.parse(conversationId)

    private companion object {
        /** First pause between a dropped/ended realtime subscription and the next resync + re-subscribe. */
        const val RESUBSCRIBE_DELAY_MILLIS: Long = 3000L

        /** The pause doubles after every failed turn, up to this. */
        const val RESUBSCRIBE_MAX_DELAY_MILLIS: Long = 60_000L
    }
}
