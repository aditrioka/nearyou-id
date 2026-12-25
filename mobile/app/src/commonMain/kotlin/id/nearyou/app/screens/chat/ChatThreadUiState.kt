package id.nearyou.app.screens.chat

import id.nearyou.app.chat.ChatMessageDto
import id.nearyou.app.chat.ChatThreadOutcome
import id.nearyou.app.chat.SendOutcome
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.report.ReportOutcome
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import id.nearyou.app.screens.post.codePointLength
import id.nearyou.app.ui.components.localDateLabel
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The chat message length cap — 2000 code points (`chat-conversations` content guard, docs/02 §319).
 *  The client gate is a UX nicety; the server NFKC-normalizes + length-guards authoritatively. */
const val MAX_CHAT_CONTENT_CODE_POINTS: Int = 2000

/**
 * The Compose-free internal merge model for one chat message — the common shape REST history, optimistic
 * sends, and realtime inbound all normalize to before the id-dedupe merge. [senderId] is used ONLY for
 * the own-vs-other decision; it is dropped at the [ChatMessageRow] projection so it never renders.
 * [content] is null when [isRedacted].
 */
data class ChatMessage(
    val id: String,
    val senderId: String,
    val content: String?,
    val createdAtIso: String,
    val isRedacted: Boolean,
    // chat-embedded-posts: the shared-post context (null for a plain message). [embeddedPostId] is
    // null once the source post is deleted, hard (FK SET NULL) or soft (the list-read projection);
    // the snapshot is still present → "deleted" card state.
    val embeddedPostId: String? = null,
    val embeddedPostSnapshot: EmbeddedPostSnapshot? = null,
    // An optimistic send still carrying its client id (not yet confirmed by the server): never ticked.
    val isPending: Boolean = false,
)

/** Maps a REST/realtime DTO to the merge model — content is forced null when redacted (defensive; the
 *  backend already nulls it). A non-null `redacted_at` marks the message redacted. The embed fields are
 *  carried through (the redaction-precedence suppression happens at the row projection, not here). */
fun ChatMessageDto.toChatMessage(): ChatMessage =
    ChatMessage(
        id = id,
        senderId = senderId,
        content = if (redactedAt != null) null else content,
        createdAtIso = createdAt,
        isRedacted = redactedAt != null,
        embeddedPostId = embeddedPostId,
        embeddedPostSnapshot = embeddedPostSnapshot,
    )

/**
 * The display-only projection of a chat message — the PII-stripped model a bubble renders. Carries NO
 * sender UUID (the own-vs-other decision is resolved into [isOwn] at projection time). [content] is null
 * for a redacted message → the screen renders the neutral `chat_message_redacted` placeholder, never an
 * empty/`null` bubble. [id] is the message's own UUID (a stable `LazyColumn` key, not sender PII).
 */
data class ChatMessageRow(
    val id: String,
    val content: String?,
    val isOwn: Boolean,
    val isRedacted: Boolean,
    val createdAtIso: String,
    // chat-embedded-posts: the context-card data, present ONLY on a non-redacted embed message. A
    // redacted message carries NULL embed fields here (the redaction-precedence rule keys on
    // redacted_at, not on a null content — design D9) so the screen renders the placeholder, not the
    // card. [embeddedPostId] null + [embeddedPostSnapshot] present = the source post was deleted —
    // hard (FK SET NULL), soft (list-read projection) or in this session (`deletedPostIds`) —
    // ("Post ini sudah dihapus" state, not tappable).
    val embeddedPostId: String? = null,
    val embeddedPostSnapshot: EmbeddedPostSnapshot? = null,
    // The live post was edited after the share ([editedSinceShared] over the VM's live read) — the card's banner.
    val editedSinceShared: Boolean = false,
    // Frame 5: this row starts a local calendar day, so the thread draws a day chip above it ([markDayStarts]).
    val startsDay: Boolean = false,
    // An optimistic own send not yet confirmed by the server ([ChatMessage.isPending]).
    val isPending: Boolean = false,
    // chat-read-receipts: the partner has read this own message ([foldReadThrough]); draws the done_all tick below its group.
    val isRead: Boolean = false,
) {
    /** True when this row should render the shared-post context card (a non-redacted embed message). */
    val hasEmbeddedPost: Boolean get() = !isRedacted && embeddedPostSnapshot != null

    /**
     * The report-affordance gate (`mobile-chat-message-report`): a message is reportable only when it is
     * the OTHER party's ([isOwn] false) AND not already redacted ([isRedacted] false). Derived purely
     * from the PII-stripped projection fields — `senderId` never reaches this row, so the gate is the
     * row-level realization of the conceptual "other party's message" / post `!isAuthor` gate.
     */
    val isReportable: Boolean get() = !isOwn && !isRedacted
}

/**
 * Pure id-deduplicated merge of the three message sources into one ordered list (design D4 / task 7.2).
 * The union of [rest] + [optimistic] + [realtime] is collapsed by message [ChatMessage.id]:
 *  - a new id appends;
 *  - the same id from multiple sources collapses to ONE row (the optimistic echo / realtime echo of a
 *    REST or optimistic row);
 *  - redaction is terminal — if ANY source for an id is redacted, the merged row is redacted with
 *    `content == null` (a later redaction inbound flips an existing row IN PLACE, no second row);
 *  - ordering is by `(createdAtIso, id)` ascending (oldest→newest); the [ChatMessage.id] secondary key
 *    is the deterministic tiebreak when two messages share an identical `createdAt` (the only case it
 *    matters).
 *
 * The temp-client-id → server-id reconcile (case where an optimistic row's id is replaced by the 201's
 * server id) happens in the ViewModel BEFORE this merge; here, once optimistic + realtime both carry the
 * server id, the dedupe collapses them. No PII beyond the merge model leaks (the result is projected by
 * [chatMessageRows], which drops `senderId`).
 */
fun mergeChatMessages(
    rest: List<ChatMessage>,
    optimistic: List<ChatMessage>,
    realtime: List<ChatMessage>,
): List<ChatMessage> {
    val byId = LinkedHashMap<String, ChatMessage>()
    for (message in rest + optimistic + realtime) {
        val existing = byId[message.id]
        byId[message.id] = if (existing == null) message else mergeOne(existing, message)
    }
    return byId.values.sortedWith(compareBy({ it.createdAtIso }, { it.id }))
}

/** Collapses two same-id versions: redaction wins (terminal); otherwise keep a non-null content; the
 *  earliest `createdAt` is kept (they agree in practice — `minOf` is just deterministic). A deleted embed
 *  (snapshot present, id null — the list read's soft-delete projection) wins the same way redaction does:
 *  a realtime copy still carrying the stored id never revives it (`mobile-chat-embedded-posts`). */
private fun mergeOne(
    a: ChatMessage,
    b: ChatMessage,
): ChatMessage {
    val redacted = a.isRedacted || b.isRedacted
    return a.copy(
        content = if (redacted) null else (b.content ?: a.content),
        isRedacted = redacted,
        createdAtIso = minOf(a.createdAtIso, b.createdAtIso),
        senderId = a.senderId,
        // Preserve the embed across a REST↔realtime collapse (both sources carry the same embed for
        // the same id); prefer whichever source populated it — unless either copy reports it deleted.
        embeddedPostId = if (a.embedDeleted() || b.embedDeleted()) null else a.embeddedPostId ?: b.embeddedPostId,
        embeddedPostSnapshot = a.embeddedPostSnapshot ?: b.embeddedPostSnapshot,
    )
}

private fun ChatMessage.embedDeleted(): Boolean = embeddedPostSnapshot != null && embeddedPostId == null

/** Projects merged messages to display rows: own-vs-other by `senderId == viewerId`; redacted rows carry
 *  null content (the screen substitutes the redacted placeholder). No `senderId` survives the projection.
 *  [liveEditedAt] maps a shared post id to its live `editedAt` (absent / null = unknown or never edited) and
 *  feeds each live card's [ChatMessageRow.editedSinceShared]. An embed whose post id is in [deletedPostIds]
 *  (deleted on this device, `mobile-post-deletion`) projects with a null id → the deleted card, no resync. */
fun chatMessageRows(
    merged: List<ChatMessage>,
    viewerId: String,
    liveEditedAt: Map<String, String?> = emptyMap(),
    deletedPostIds: Set<String> = emptySet(),
): List<ChatMessageRow> =
    merged.map { message ->
        // Redaction precedence (design D9): a redacted message renders the neutral placeholder and
        // NEVER the context card, so the embed fields are dropped from the row when redacted.
        val redacted = message.isRedacted
        val snapshot = if (redacted) null else message.embeddedPostSnapshot
        val livePostId = if (redacted) null else message.embeddedPostId?.takeUnless { it in deletedPostIds }
        ChatMessageRow(
            id = message.id,
            content = if (redacted) null else message.content,
            isOwn = message.senderId == viewerId,
            isRedacted = redacted,
            createdAtIso = message.createdAtIso,
            embeddedPostId = livePostId,
            embeddedPostSnapshot = snapshot,
            editedSinceShared =
                snapshot != null && livePostId != null && editedSinceShared(snapshot.editedAt, liveEditedAt[livePostId]),
            isPending = message.isPending,
        )
    }

/**
 * chat-read-receipts: marks each row the partner has read. A row is read only when it is the viewer's own, confirmed
 * by the server (not [ChatMessageRow.isPending]), and its `createdAt <= readThrough`. A redacted own row follows the
 * same rule (the value is only a time bound). A null [readThrough] means no row is read. Pure, so it is unit-tested.
 */
fun foldReadThrough(
    rows: List<ChatMessageRow>,
    readThrough: Instant?,
): List<ChatMessageRow> =
    rows.map { row ->
        val read =
            readThrough != null && row.isOwn && !row.isPending &&
                Instant.parseOrNull(row.createdAtIso)?.let { it <= readThrough } == true
        if (read == row.isRead) row else row.copy(isRead = read)
    }

/**
 * Marks each row that starts a local calendar day ([localDateLabel] in the device time zone) — the frame-5 day
 * chip. The first row counts only when [hasOlder] is false: while an older page remains it is not known to start
 * its day, and a chip drawn there would have to move when an older page of the same day lands.
 */
fun markDayStarts(
    rows: List<ChatMessageRow>,
    hasOlder: Boolean,
): List<ChatMessageRow> =
    rows.mapIndexed { i, row ->
        val startsDay = if (i == 0) !hasOlder else localDateLabel(row.createdAtIso) != localDateLabel(rows[i - 1].createdAtIso)
        if (startsDay == row.startsDay) row else row.copy(startsDay = startsDay)
    }

/** Two messages of one person further apart than this do not share one time. */
private val MESSAGE_GROUP_GAP = 15.minutes

/**
 * True when [row] is the last message of its group, so the thread draws the time (and the read tick) below it. [newer] is
 * the message after it. A new day, another read state and a long gap end a group too, so the one time and the one tick
 * are true for every message above them.
 */
fun endsMessageGroup(
    row: ChatMessageRow,
    newer: ChatMessageRow?,
): Boolean {
    if (newer == null || newer.isOwn != row.isOwn || newer.startsDay || newer.isRead != row.isRead) return true
    val sent = Instant.parseOrNull(row.createdAtIso) ?: return true
    val next = Instant.parseOrNull(newer.createdAtIso) ?: return true
    return next - sent > MESSAGE_GROUP_GAP
}

/**
 * Pure, Compose-free projection of the chat-thread screen state. Driven by the history [outcome] +
 * [isInitialLoad] + the already-merged [rows]:
 *  - initial load (or not-yet-loaded) ⇒ [Loading];
 *  - `SessionExpired` ⇒ [SessionRedirect] (neutral, no retry);
 *  - `NetworkError`/`Error` with NO rows yet ⇒ [Error]; with rows already loaded ⇒ [Content] (a transient
 *    history error never blanks an already-rendered thread — realtime/optimistic rows stay visible);
 *  - `Loaded` ⇒ [Content] (an empty thread renders an empty list + the input bar, still usable to send).
 */
sealed interface ChatThreadUiState {
    data object Loading : ChatThreadUiState

    data class Content(val rows: List<ChatMessageRow>) : ChatThreadUiState

    data object Error : ChatThreadUiState

    data object SessionRedirect : ChatThreadUiState
}

fun chatThreadUiState(
    outcome: ChatThreadOutcome?,
    isInitialLoad: Boolean,
    rows: List<ChatMessageRow>,
): ChatThreadUiState {
    if (isInitialLoad) return ChatThreadUiState.Loading
    return when (outcome) {
        null -> ChatThreadUiState.Loading
        ChatThreadOutcome.SessionExpired -> ChatThreadUiState.SessionRedirect
        ChatThreadOutcome.NetworkError, ChatThreadOutcome.Error ->
            if (rows.isEmpty()) ChatThreadUiState.Error else ChatThreadUiState.Content(rows)
        is ChatThreadOutcome.Loaded -> ChatThreadUiState.Content(rows)
    }
}

/**
 * The input-bar state, projected from the last [SendOutcome] + the in-flight flag + the current input
 * (task 7.3):
 *  - in-flight ⇒ [Sending] (send disabled);
 *  - an over-limit [input] (> [MAX_CHAT_CONTENT_CODE_POINTS] code points) ⇒ [TooLong] — the client guard
 *    already disabled send; this surfaces WHY, before any request;
 *  - `Blocked` ⇒ [Blocked] (the canonical block banner);
 *  - `TooLong` ⇒ [TooLong] (the server's 400 — defensive; the client gate already blocks it);
 *  - `NetworkError`/`Error` ⇒ [NetworkRetry] (a retry affordance re-sends the kept input);
 *  - `RateLimited` ⇒ [Idle] (the Free 50/day cap is surfaced by the chat cap dialog, not the bar — the bar
 *    stays usable; cap-upsell-parity);
 *  - `SessionExpired` ⇒ [Idle] (the `SessionInvalidator` re-route owns the transition; no send chrome);
 *  - otherwise ⇒ [Idle].
 */
sealed interface SendBarState {
    data object Idle : SendBarState

    data object Sending : SendBarState

    data object Blocked : SendBarState

    data object TooLong : SendBarState

    data object NetworkRetry : SendBarState
}

fun sendBarState(
    outcome: SendOutcome?,
    inFlight: Boolean,
    input: String = "",
): SendBarState {
    if (inFlight) return SendBarState.Sending
    if (input.codePointLength() > MAX_CHAT_CONTENT_CODE_POINTS) return SendBarState.TooLong
    return when (outcome) {
        null, is SendOutcome.Sent, SendOutcome.SessionExpired -> SendBarState.Idle
        SendOutcome.Blocked -> SendBarState.Blocked
        SendOutcome.TooLong -> SendBarState.TooLong
        SendOutcome.NetworkError, SendOutcome.Error -> SendBarState.NetworkRetry
        is SendOutcome.RateLimited -> SendBarState.Idle
    }
}

/**
 * The edited-since-shared banner gate (`mobile-chat-embedded-posts`): the context card shows the
 * "diedit sejak dibagikan" banner when the live post's latest-edit timestamp ([liveEditedAt], from
 * `single-post-read`) is known and differs from the snapshot's share-time [sharedEditedAt]. Both are
 * `MAX(post_edits.edited_at)` and `(post_id, edited_at)` is unique, so they differ exactly when an edit
 * landed after the share. Compared as instants, not strings. A null (unknown / never edited) [liveEditedAt],
 * or an unparseable value on either side → no banner: never a false positive from missing data.
 */
fun editedSinceShared(
    sharedEditedAt: String?,
    liveEditedAt: String?,
): Boolean {
    val live = liveEditedAt?.let(Instant::parseOrNull) ?: return false
    val shared = sharedEditedAt ?: return true // unedited at share time, edited since
    return Instant.parseOrNull(shared)?.let { it != live } ?: false
}

/**
 * Client-side send guard (task 7.3): the trimmed content must have ≥1 non-blank code point AND ≤
 * [MAX_CHAT_CONTENT_CODE_POINTS] code points. An empty/whitespace-only or over-limit input is rejected
 * BEFORE any request (the send control is disabled). Counts RAW Unicode code points (no NFKC); the
 * server normalizes + guards authoritatively. With [hasEmbed] (a pending post, mobile-post-card-send-message) blank
 * content is allowed — the send is embed-only — but the code-point limit still applies.
 */
fun canSubmitChat(
    content: String,
    hasEmbed: Boolean = false,
): Boolean = (hasEmbed || content.isNotBlank()) && content.codePointLength() <= MAX_CHAT_CONTENT_CODE_POINTS

/**
 * The one-shot report-result message for the chat surface (`mobile-chat-message-report`). The shared
 * [ReportOutcome] is mapped per-surface (see the [ReportOutcome] doc): the chat thread uses the
 * **post-detail posture** — [ReportOutcome.Submitted] AND [ReportOutcome.Duplicate] both map to [SUCCESS]
 * (the duplicate case is indistinguishable from a first report — anti-enumeration / anti-retaliation in a
 * 1:1 context, `docs/03`:234); [ReportOutcome.RateLimited] → [RATE_LIMITED] (no success claim);
 * [ReportOutcome.NetworkError] → [FAILED] (retryable). The screen maps each to a `:shared:resources`
 * string and shows it as a one-shot snackbar.
 */
enum class ChatReportMessage {
    SUCCESS,
    RATE_LIMITED,
    FAILED,
}

/** Pure, exhaustive (no wildcard) [ReportOutcome] → [ChatReportMessage] mapping (the post-detail posture). */
fun chatReportMessage(outcome: ReportOutcome): ChatReportMessage =
    when (outcome) {
        ReportOutcome.Submitted, ReportOutcome.Duplicate -> ChatReportMessage.SUCCESS
        is ReportOutcome.RateLimited -> ChatReportMessage.RATE_LIMITED
        ReportOutcome.NetworkError -> ChatReportMessage.FAILED
    }

/**
 * The thread's top-bar identity (`chat-thread-header-menu`): the route's display fields until the partner read returns,
 * then the server's. It never holds the partner's user id. [city] is the public city (null = show the `@username`);
 * [hasMenu] is true only for a loaded, unmasked partner.
 */
data class ThreadHeader(
    val displayName: String,
    val username: String,
    val isPremium: Boolean,
    val city: String? = null,
    val hasMenu: Boolean = false,
)

/** The header menu's one-shot result copy (design D4); the screen maps each to its profile string. */
enum class ThreadMenuMessage {
    BLOCK_SUCCESS,
    BLOCK_RATE_LIMITED,
    REPORT_SUCCESS,
    REPORT_DUPLICATE,
    REPORT_RATE_LIMITED,
    ACTION_FAILED,
}

/**
 * The thread's one chrome signal (design D7), separate from the content `uiState`: the [header], the menu's one-shots
 * ([menuMessage], [openProfileUserId] — the only user id here, cleared once the screen navigates), [reportOnly] (after a
 * block in this visit the menu lists only "Laporkan") and [hasStoredMessage] (REST history or realtime holds a message,
 * which triggers the notification prompt; an optimistic row does not count).
 */
data class ThreadChrome(
    val header: ThreadHeader,
    val menuMessage: ThreadMenuMessage? = null,
    val openProfileUserId: String? = null,
    val reportOnly: Boolean = false,
    val hasStoredMessage: Boolean = false,
)

/** Pure, exhaustive [BlockOutcome] → [ThreadMenuMessage] mapping. */
fun threadBlockMessage(outcome: BlockOutcome): ThreadMenuMessage =
    when (outcome) {
        BlockOutcome.Blocked -> ThreadMenuMessage.BLOCK_SUCCESS
        is BlockOutcome.RateLimited -> ThreadMenuMessage.BLOCK_RATE_LIMITED
        BlockOutcome.NetworkError -> ThreadMenuMessage.ACTION_FAILED
    }

/** Pure, exhaustive [ReportOutcome] → [ThreadMenuMessage] mapping for a user report (the profile's copy). */
fun threadReportMessage(outcome: ReportOutcome): ThreadMenuMessage =
    when (outcome) {
        ReportOutcome.Submitted -> ThreadMenuMessage.REPORT_SUCCESS
        ReportOutcome.Duplicate -> ThreadMenuMessage.REPORT_DUPLICATE
        is ReportOutcome.RateLimited -> ThreadMenuMessage.REPORT_RATE_LIMITED
        ReportOutcome.NetworkError -> ThreadMenuMessage.ACTION_FAILED
    }
