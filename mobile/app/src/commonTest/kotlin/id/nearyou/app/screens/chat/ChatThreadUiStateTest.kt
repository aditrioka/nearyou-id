package id.nearyou.app.screens.chat

import id.nearyou.app.chat.ChatThreadOutcome
import id.nearyou.app.chat.SendOutcome
import id.nearyou.app.data.report.ReportOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun msg(
    id: String,
    sender: String = "other",
    content: String? = "c",
    createdAt: String = "2026-06-01T10:00:00Z",
    redacted: Boolean = false,
) = ChatMessage(id = id, senderId = sender, content = content, createdAtIso = createdAt, isRedacted = redacted)

/**
 * Pure projection + merge coverage (tasks 7.2 / 7.3 / 12.1). Deterministic; no wall-clock / platform.
 */
class ChatThreadUiStateTest {
    private val viewer = "viewer-1"

    // ---- message merge branches (a)–(e) ----

    @Test
    fun `a new id appends`() {
        val merged = mergeChatMessages(rest = listOf(msg("m1")), optimistic = emptyList(), realtime = listOf(msg("m2")))
        assertEquals(listOf("m1", "m2"), merged.map { it.id })
    }

    @Test
    fun `rest plus optimistic plus realtime sharing one id collapses to one row`() {
        val merged =
            mergeChatMessages(
                rest = listOf(msg("m1")),
                optimistic = listOf(msg("m1")),
                realtime = listOf(msg("m1")),
            )
        assertEquals(1, merged.size)
        assertEquals("m1", merged.single().id)
    }

    @Test
    fun `temp client-id reconciled to a server id then a realtime echo of that server id stays one row`() {
        // The VM reconciles temp→server before merge; here both optimistic + realtime carry the server id.
        val merged =
            mergeChatMessages(
                rest = emptyList(),
                optimistic = listOf(msg("server-9", sender = viewer)),
                realtime = listOf(msg("server-9", sender = viewer)),
            )
        assertEquals(1, merged.size)
    }

    @Test
    fun `a later redaction inbound flips content to null in place with no second row`() {
        val merged =
            mergeChatMessages(
                rest = listOf(msg("m1", content = "secret")),
                optimistic = emptyList(),
                realtime = listOf(msg("m1", content = null, redacted = true)),
            )
        assertEquals(1, merged.size)
        val row = merged.single()
        assertTrue(row.isRedacted)
        assertNull(row.content)
    }

    @Test
    fun `two messages sharing an identical createdAt order deterministically by id`() {
        val merged =
            mergeChatMessages(
                rest = listOf(msg("b", createdAt = "2026-06-01T10:00:00Z"), msg("a", createdAt = "2026-06-01T10:00:00Z")),
                optimistic = emptyList(),
                realtime = emptyList(),
            )
        assertEquals(listOf("a", "b"), merged.map { it.id }, "tiebreak on id ascending")
    }

    // ---- projection: own/other + redacted + NO PII ----

    @Test
    fun `projection resolves own-vs-other by sender id and drops sender from the row`() {
        val rows =
            chatMessageRows(
                listOf(msg("m1", sender = viewer), msg("m2", sender = "other")),
                viewerId = viewer,
            )
        assertTrue(rows[0].isOwn)
        assertFalse(rows[1].isOwn)
        // ChatMessageRow exposes NO senderId / coordinate — PII cannot leak (structural). Content + a
        // boolean + the message's own id are all that render.
        assertEquals(listOf("m1", "m2"), rows.map { it.id })
    }

    @Test
    fun `a redacted message projects to a null-content row for the placeholder`() {
        val rows = chatMessageRows(listOf(msg("m1", content = "x", redacted = true)), viewerId = viewer)
        assertTrue(rows.single().isRedacted)
        assertNull(rows.single().content)
    }

    // ---- mobile-chat-message-report: affordance-visibility projection + outcome mapping ----

    @Test
    fun `a received non-redacted message is reportable`() {
        val rows = chatMessageRows(listOf(msg("m1", sender = "other")), viewerId = viewer)
        assertTrue(rows.single().isReportable, "the other party's non-redacted message is reportable")
    }

    @Test
    fun `the viewer's own message is not reportable`() {
        val rows = chatMessageRows(listOf(msg("m1", sender = viewer)), viewerId = viewer)
        assertFalse(rows.single().isReportable, "you cannot report your own message")
    }

    @Test
    fun `an optimistic own send is not reportable`() {
        // An optimistic send carries the viewer's own id (senderId == viewer) → isOwn → not reportable,
        // so an un-persisted temp id can never reach the report target_id.
        val rows = chatMessageRows(listOf(msg("temp-0", sender = viewer)), viewerId = viewer)
        assertFalse(rows.single().isReportable)
    }

    @Test
    fun `a redacted received message is not reportable`() {
        val rows = chatMessageRows(listOf(msg("m1", sender = "other", redacted = true)), viewerId = viewer)
        assertFalse(rows.single().isReportable, "an already-moderated message is not reportable")
    }

    @Test
    fun `chatReportMessage folds Submitted and Duplicate into SUCCESS`() {
        assertEquals(ChatReportMessage.SUCCESS, chatReportMessage(ReportOutcome.Submitted))
        assertEquals(ChatReportMessage.SUCCESS, chatReportMessage(ReportOutcome.Duplicate))
    }

    @Test
    fun `chatReportMessage maps RateLimited and NetworkError distinctly`() {
        assertEquals(ChatReportMessage.RATE_LIMITED, chatReportMessage(ReportOutcome.RateLimited(retryAfterSeconds = 60)))
        assertEquals(ChatReportMessage.FAILED, chatReportMessage(ReportOutcome.NetworkError))
    }

    // ---- thread state projection ----

    @Test
    fun `initial load is Loading regardless of outcome`() {
        assertEquals(
            ChatThreadUiState.Loading,
            chatThreadUiState(ChatThreadOutcome.Loaded(emptyList(), null), isInitialLoad = true, rows = emptyList()),
        )
    }

    @Test
    fun `loaded projects to content even when empty`() {
        val state = chatThreadUiState(ChatThreadOutcome.Loaded(emptyList(), null), isInitialLoad = false, rows = emptyList())
        assertTrue(state is ChatThreadUiState.Content)
    }

    @Test
    fun `a history error with no rows is Error but with rows keeps content mounted`() {
        assertEquals(ChatThreadUiState.Error, chatThreadUiState(ChatThreadOutcome.NetworkError, isInitialLoad = false, rows = emptyList()))
        val rows = chatMessageRows(listOf(msg("m1")), viewer)
        assertTrue(chatThreadUiState(ChatThreadOutcome.NetworkError, isInitialLoad = false, rows = rows) is ChatThreadUiState.Content)
    }

    @Test
    fun `session expired maps to redirect`() {
        assertEquals(
            ChatThreadUiState.SessionRedirect,
            chatThreadUiState(ChatThreadOutcome.SessionExpired, isInitialLoad = false, rows = emptyList()),
        )
    }

    // Frame 5 day chips: a row starts a day when its local date differs from the previous row's; the first row
    // counts only once no older page remains. The two days are 24h apart, so they differ in every time zone.
    @Test
    fun `day starts mark each new local day and the first row only once no older page remains`() {
        val rows =
            chatMessageRows(
                listOf(
                    msg("m1", createdAt = "2026-06-01T10:00:00Z"),
                    msg("m2", createdAt = "2026-06-01T10:05:00Z"),
                    msg("m3", createdAt = "2026-06-02T10:00:00Z"),
                ),
                viewer,
            )
        assertEquals(listOf(false, false, true), markDayStarts(rows, hasOlder = true).map { it.startsDay })
        assertEquals(listOf(true, false, true), markDayStarts(rows, hasOlder = false).map { it.startsDay })
    }

    // ---- send-bar projection (7.3) ----

    @Test
    fun `send-bar maps each outcome and in-flight`() {
        assertEquals(SendBarState.Sending, sendBarState(outcome = null, inFlight = true))
        assertEquals(SendBarState.Idle, sendBarState(outcome = null, inFlight = false))
        assertEquals(SendBarState.Blocked, sendBarState(SendOutcome.Blocked, inFlight = false))
        assertEquals(SendBarState.TooLong, sendBarState(SendOutcome.TooLong, inFlight = false))
        assertEquals(SendBarState.NetworkRetry, sendBarState(SendOutcome.NetworkError, inFlight = false))
        assertEquals(SendBarState.NetworkRetry, sendBarState(SendOutcome.Error, inFlight = false))
        // cap-upsell-parity: the 50/day cap is surfaced by the cap dialog, so the bar stays Idle (usable).
        assertEquals(SendBarState.Idle, sendBarState(SendOutcome.RateLimited(retryAfterSeconds = 60), inFlight = false))
        // Sent + SessionExpired both project to Idle (no send chrome).
        assertEquals(SendBarState.Idle, sendBarState(SendOutcome.SessionExpired, inFlight = false))
    }

    // mobile-chat § "Over-length content blocked client-side": the bar shows too-long BEFORE any request.
    @Test
    fun `an over-limit input projects to TooLong and an at-cap input does not`() {
        val over = "a".repeat(MAX_CHAT_CONTENT_CODE_POINTS + 1)
        assertEquals(SendBarState.TooLong, sendBarState(outcome = null, inFlight = false, input = over))
        // The over-limit input outranks a stale failed-send outcome (the user is now editing).
        assertEquals(SendBarState.TooLong, sendBarState(SendOutcome.NetworkError, inFlight = false, input = over))
        assertEquals(
            SendBarState.Idle,
            sendBarState(outcome = null, inFlight = false, input = "a".repeat(MAX_CHAT_CONTENT_CODE_POINTS)),
        )
        // Code points, not UTF-16 units: 2000 emoji (4000 chars) are still within the cap.
        assertEquals(SendBarState.Idle, sendBarState(outcome = null, inFlight = false, input = "😀".repeat(MAX_CHAT_CONTENT_CODE_POINTS)))
    }

    // ---- client send guard ----

    @Test
    fun `empty or whitespace-only content is rejected before any request`() {
        assertFalse(canSubmitChat(""))
        assertFalse(canSubmitChat("   "))
        assertFalse(canSubmitChat("\n\t "))
    }

    @Test
    fun `content at the cap is allowed and over the cap is rejected`() {
        assertTrue(canSubmitChat("a".repeat(MAX_CHAT_CONTENT_CODE_POINTS)))
        assertFalse(canSubmitChat("a".repeat(MAX_CHAT_CONTENT_CODE_POINTS + 1)))
    }

    // mobile-post-card-send-message: a pending post embed makes blank input sendable (embed-only), never over the cap.
    @Test
    fun `a pending embed allows blank content but not over-limit content`() {
        assertTrue(canSubmitChat("", hasEmbed = true))
        assertTrue(canSubmitChat("  \n", hasEmbed = true))
        assertTrue(canSubmitChat("Halo", hasEmbed = true))
        assertFalse(canSubmitChat("a".repeat(MAX_CHAT_CONTENT_CODE_POINTS + 1), hasEmbed = true))
    }

    // ---- chat-read-receipts: "The fold is pure and tested" ----

    @Test
    fun theReadThroughFoldTicksOnlyConfirmedOwnRowsUpToTheValue() {
        val at = "2026-06-01T10:00:00.123456Z"
        val rows =
            chatMessageRows(
                listOf(
                    msg("own-before", sender = viewer, createdAt = "2026-06-01T09:00:00Z"),
                    msg("own-at-a", sender = viewer, createdAt = at),
                    msg("own-at-b", sender = viewer, createdAt = at),
                    msg("own-redacted", sender = viewer, content = null, createdAt = "2026-06-01T09:30:00Z", redacted = true),
                    msg("partner", sender = "other", createdAt = "2026-06-01T09:45:00Z"),
                    msg("own-after", sender = viewer, createdAt = "2026-06-01T10:00:01Z"),
                    msg("temp-0", sender = viewer, createdAt = "2026-06-01T09:50:00Z").copy(isPending = true),
                ),
                viewer,
            )
        val value = kotlin.time.Instant.parse(at)

        val folded = foldReadThrough(rows, value)
        assertEquals(
            listOf("own-before", "own-at-a", "own-at-b", "own-redacted"),
            folded.filter { it.isRead }.map { it.id },
            "own + confirmed + createdAt <= value: the row exactly at the value, both same-time rows, a redacted own row",
        )
        assertEquals(emptyList(), foldReadThrough(rows, null).filter { it.isRead }, "no value, no tick")
        // The same optimistic row once the server confirms it (no longer pending) is ticked.
        val confirmed = rows.map { if (it.id == "temp-0") it.copy(isPending = false) else it }
        assertTrue(foldReadThrough(confirmed, value).single { it.id == "temp-0" }.isRead)
        // Pure: a later null value unticks the same rows, and the input is unchanged.
        assertEquals(emptyList(), foldReadThrough(folded, null).filter { it.isRead })
        assertTrue(rows.none { it.isRead })
    }

    // ---- "Messages of one person form a group with one time" ----

    @Test
    fun aGroupEndsAtTheLastMessageAndAtEveryCause() {
        fun row(
            sender: String,
            createdAt: String,
        ) = chatMessageRows(listOf(msg("m-$createdAt", sender = sender, createdAt = createdAt)), viewer).single()

        val sent = row("other", "2026-06-01T09:10:00Z")
        val quarterLater = row("other", "2026-06-01T09:25:00Z").copy(startsDay = false)
        assertFalse(endsMessageGroup(sent, quarterLater), "same person and day, 15 minutes later")

        assertTrue(endsMessageGroup(sent, newer = null), "the last message")
        assertTrue(endsMessageGroup(sent, row(viewer, "2026-06-01T09:11:00Z").copy(startsDay = false)), "the other person")
        assertTrue(endsMessageGroup(sent, quarterLater.copy(startsDay = true)), "a new day")
        assertTrue(endsMessageGroup(sent, row("other", "2026-06-01T09:26:00Z").copy(startsDay = false)), "16 minutes later")
        assertTrue(endsMessageGroup(sent, quarterLater.copy(createdAtIso = "x")), "a time that cannot be read")

        val read = row(viewer, "2026-06-01T09:10:00Z").copy(isRead = true)
        val unread = row(viewer, "2026-06-01T09:11:00Z").copy(startsDay = false)
        assertTrue(endsMessageGroup(read, unread), "the tick is true for its whole group")
        assertFalse(endsMessageGroup(read, unread.copy(isRead = true)))
    }
}
