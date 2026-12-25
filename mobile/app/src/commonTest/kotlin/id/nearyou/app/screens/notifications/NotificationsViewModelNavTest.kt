package id.nearyou.app.screens.notifications

import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.PartnerResolution
import id.nearyou.app.notifications.fakeNotification
import id.nearyou.app.post.PostTargetResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit coverage of [NotificationsViewModel]'s deep-link resolution (`mobile-notifications-deep-link-targets`
 * task 6.2): the per-type intent mapping, the post-target full-projection fetch (→ `PostDetailTarget` with
 * `distanceM = null`; Unavailable → the non-blocking `targetUnavailable` POST signal, no nav), the chat
 * partner fetch (→ `ChatThread`; partner-fetch failure → empty partner fields), the reply-target parent read
 * (→ the parent `Post` focused on the reply; Unavailable → POST) and the actor-less `chat_message_redacted`
 * conversation read (→ `ChatThread`; Unavailable → CONVERSATION, no blank-partner thread) per
 * `notification-reply-and-redaction-deep-link`, the non-navigating cases (informational / missing
 * conversation_id), the supersede-in-flight behavior, that mark-read fires on every tap, and the consumed-once `onNavConsumed`.
 *
 * An [UnconfinedTestDispatcher] is installed as Main so the resolution coroutines run eagerly against the
 * (non-suspending) fake — `onRowTap` returns with `pendingNavTarget` already set (mirrors the sibling test).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsViewModelNavTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun vm(
        vararg items: id.nearyou.app.notifications.NotificationDto,
        postTargetResolution: PostTargetResolution =
            PostTargetResolution.Resolved(
                postId = "p-resolved",
                authorUsername = "budi",
                authorDisplayName = "Budi",
                content = "halo dunia",
                cityName = "Jakarta",
                createdAtIso = "2026-05-31T10:00:00Z",
                likedByViewer = true,
                replyCount = 5,
                likeCount = 12,
                imageUrl = "https://img.example.test/p1.jpg",
                authorIsPremium = true,
            ),
        partnerResolution: PartnerResolution = PartnerResolution.Resolved("budi", "Budi"),
        replyParentResolution: PostTargetResolution? = null,
        conversationPartnerResolution: PartnerResolution = PartnerResolution.Resolved("sari", "Sari", isPremium = true),
        suspendResolveOnCall: Int? = null,
    ): Pair<NotificationsViewModel, FakeNotificationsFlow> {
        val fake =
            FakeNotificationsFlow(
                outcome = NotificationsOutcome.Loaded(items.toList(), null),
                postTargetResolution = postTargetResolution,
                partnerResolution = partnerResolution,
                replyParentResolution = replyParentResolution,
                conversationPartnerResolution = conversationPartnerResolution,
                suspendResolveOnCall = suspendResolveOnCall,
            )
        return NotificationsViewModel(fake) to fake
    }

    private fun convBody(id: String) = buildJsonObject { put("conversation_id", id) }

    @Test
    fun postTargetTap_fetchesThenSetsPostNavTarget_withNullDistance() {
        val (viewModel, fake) =
            vm(fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1"))

        viewModel.onRowTap("n1")

        assertEquals(listOf("p1"), fake.resolvePostTargetIds, "the by-id fetch fired for the tapped row's target")
        val target = assertIs<NotificationNavTarget.Post>(viewModel.pendingNavTarget.value)
        assertNull(target.target.distanceM, "the by-id projection omits coordinates → distanceM is null")
        assertEquals("Jakarta", target.target.cityName)
        assertEquals(5, target.target.replyCount)
        assertTrue(target.target.likedByViewer)
        // #388: a notification-resolved image post carries its imageUrl into the PostDetailRoute payload.
        assertEquals("https://img.example.test/p1.jpg", target.target.imageUrl)
        assertTrue(target.target.authorIsPremium)
        assertNull(target.target.focusReplyId, "a plain post target carries no reply focus")
        assertNull(viewModel.targetUnavailable.value)
    }

    @Test
    fun postTargetTap_unavailable_setsAffordance_noNav_rowStillRead() {
        val (viewModel, _) =
            vm(
                fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1"),
                postTargetResolution = PostTargetResolution.Unavailable,
            )

        viewModel.onRowTap("n1")

        assertEquals(
            UnavailableTarget.POST,
            viewModel.targetUnavailable.value,
            "an unavailable post-target shows the non-blocking post affordance",
        )
        assertNull(viewModel.pendingNavTarget.value, "no navigation on an unavailable post-target")
        val loaded = viewModel.outcome.value as NotificationsOutcome.Loaded
        assertNotNull(loaded.items.first { it.id == "n1" }.readAt, "the row is still marked read")
    }

    @Test
    fun followedTap_setsProfileNavTarget_noFetch() {
        val (viewModel, fake) =
            vm(fakeNotification(id = "n1", type = "followed", targetType = null, actorUserId = "actor-1"))

        viewModel.onRowTap("n1")

        val target = assertIs<NotificationNavTarget.Profile>(viewModel.pendingNavTarget.value)
        assertEquals("actor-1", target.userId)
        assertTrue(fake.resolvePostTargetIds.isEmpty(), "followed does not fetch a post")
        assertTrue(fake.resolvePartnerIds.isEmpty(), "followed does not fetch a partner profile")
    }

    @Test
    fun appealDecidedTap_setsAppealNavTarget_noFetch_rowRead() {
        val (viewModel, fake) =
            vm(
                fakeNotification(
                    id = "n1",
                    type = "appeal_decided",
                    targetType = "appeal",
                    targetId = "appeal-1",
                    actorUserId = null,
                    bodyData = buildJsonObject { put("decision", "approved") },
                ),
            )

        viewModel.onRowTap("n1")

        assertEquals(NotificationNavTarget.Appeal, viewModel.pendingNavTarget.value)
        assertTrue(fake.resolvePostTargetIds.isEmpty(), "appeal_decided does not fetch a post")
        assertTrue(fake.resolvePartnerIds.isEmpty(), "appeal_decided does not fetch a partner profile")
        assertNull(viewModel.resolvingRowId.value, "no per-row resolving indicator for a fetch-free destination")
        val loaded = viewModel.outcome.value as NotificationsOutcome.Loaded
        assertNotNull(loaded.items.first { it.id == "n1" }.readAt, "the row is marked read")
    }

    @Test
    fun chatMessageTap_fetchesPartner_setsChatThreadNavTarget() {
        val (viewModel, fake) =
            vm(
                fakeNotification(
                    id = "n1",
                    type = "chat_message",
                    targetType = "message",
                    actorUserId = "actor-1",
                    bodyData = convBody("conv-1"),
                ),
                partnerResolution = PartnerResolution.Resolved("budi", "Budi", isPremium = true),
            )

        viewModel.onRowTap("n1")

        assertEquals(listOf("actor-1"), fake.resolvePartnerIds, "the partner profile is fetched via the actor (= 1:1 sender)")
        val target = assertIs<NotificationNavTarget.ChatThread>(viewModel.pendingNavTarget.value)
        assertEquals("conv-1", target.conversationId)
        assertEquals("budi", target.partnerUsername)
        assertEquals("Budi", target.partnerDisplayName)
        assertEquals(true, target.partnerIsPremium, "the partner's Premium flag reaches the thread header badge")
    }

    @Test
    fun chatMessageTap_partnerUnavailable_opensThreadWithBlankPartner() {
        val (viewModel, _) =
            vm(
                fakeNotification(
                    id = "n1",
                    type = "chat_message",
                    targetType = "message",
                    actorUserId = "actor-1",
                    bodyData = convBody("conv-1"),
                ),
                partnerResolution = PartnerResolution.Unavailable,
            )

        viewModel.onRowTap("n1")

        val target = assertIs<NotificationNavTarget.ChatThread>(viewModel.pendingNavTarget.value)
        assertEquals("conv-1", target.conversationId, "the conversation is reachable even when the partner lookup fails")
        assertEquals("", target.partnerUsername)
        assertEquals("", target.partnerDisplayName)
    }

    private fun redactedRow(id: String = "n1") =
        fakeNotification(
            id = id,
            type = "chat_message_redacted",
            targetType = "message",
            actorUserId = null,
            bodyData = convBody("conv-1"),
        )

    @Test
    fun chatMessageRedacted_noActor_opensThreadViaConversationRead() {
        val (viewModel, fake) = vm(redactedRow())

        viewModel.onRowTap("n1")

        assertEquals(listOf("conv-1"), fake.resolveConversationPartnerIds, "the partner comes from the conversation read")
        assertTrue(fake.resolvePartnerIds.isEmpty(), "no actor → no user-profile partner read")
        val target = assertIs<NotificationNavTarget.ChatThread>(viewModel.pendingNavTarget.value)
        assertEquals("conv-1", target.conversationId)
        assertEquals("sari", target.partnerUsername)
        assertEquals("Sari", target.partnerDisplayName)
        assertTrue(target.partnerIsPremium)
        assertNotNull((viewModel.outcome.value as NotificationsOutcome.Loaded).items.first { it.id == "n1" }.readAt)
    }

    @Test
    fun chatMessageRedacted_conversationUnavailable_setsConversationAffordance_noBlankThread() {
        val (viewModel, _) = vm(redactedRow(), conversationPartnerResolution = PartnerResolution.Unavailable)

        viewModel.onRowTap("n1")

        assertNull(viewModel.pendingNavTarget.value, "a failed conversation read opens NO blank-partner thread")
        assertEquals(UnavailableTarget.CONVERSATION, viewModel.targetUnavailable.value)
        assertNull(viewModel.resolvingRowId.value)
        assertNotNull((viewModel.outcome.value as NotificationsOutcome.Loaded).items.first { it.id == "n1" }.readAt)
    }

    @Test
    fun replyTargetAutoHidden_opensParentPostFocusedOnReply() {
        val (viewModel, fake) =
            vm(fakeNotification(id = "n1", type = "post_auto_hidden", targetType = "reply", targetId = "r1"))

        viewModel.onRowTap("n1")

        assertEquals(listOf("r1"), fake.resolveReplyParentIds, "the reply → parent read fired for the reply id")
        assertTrue(fake.resolvePostTargetIds.isEmpty(), "the reply id is never sent to the post-by-id read")
        val target = assertIs<NotificationNavTarget.Post>(viewModel.pendingNavTarget.value)
        assertEquals("p-resolved", target.target.postId, "navigates to the PARENT post")
        assertEquals("r1", target.target.focusReplyId, "the detail focuses the auto-hidden reply")
        assertNull(target.target.distanceM)
    }

    @Test
    fun replyTargetUnavailable_setsPostAffordance_noNav() {
        val (viewModel, _) =
            vm(
                fakeNotification(id = "n1", type = "post_auto_hidden", targetType = "reply", targetId = "r1"),
                replyParentResolution = PostTargetResolution.Unavailable,
            )

        viewModel.onRowTap("n1")

        assertNull(viewModel.pendingNavTarget.value)
        assertEquals(UnavailableTarget.POST, viewModel.targetUnavailable.value)
        assertNotNull((viewModel.outcome.value as NotificationsOutcome.Loaded).items.first { it.id == "n1" }.readAt)
    }

    @Test
    fun postRepliedTap_focusesBodyReplyId() {
        val (viewModel, fake) =
            vm(
                fakeNotification(
                    id = "n1",
                    type = "post_replied",
                    targetType = "post",
                    targetId = "p1",
                    bodyData = buildJsonObject { put("reply_id", "r7") },
                ),
            )

        viewModel.onRowTap("n1")

        assertEquals(listOf("p1"), fake.resolvePostTargetIds)
        val target = assertIs<NotificationNavTarget.Post>(viewModel.pendingNavTarget.value)
        assertEquals("r7", target.target.focusReplyId)
    }

    @Test
    fun targetUnavailable_namesTheKind_andIsConsumedOnce() {
        val (viewModel, _) =
            vm(
                fakeNotification(id = "n1", type = "post_auto_hidden", targetType = "reply", targetId = "r1"),
                redactedRow(id = "n2"),
                replyParentResolution = PostTargetResolution.Unavailable,
                conversationPartnerResolution = PartnerResolution.Unavailable,
            )

        viewModel.onRowTap("n1")
        assertEquals(UnavailableTarget.POST, viewModel.targetUnavailable.value)
        viewModel.onTargetUnavailableConsumed(UnavailableTarget.POST)
        assertNull(viewModel.targetUnavailable.value)

        viewModel.onRowTap("n2")
        assertEquals(UnavailableTarget.CONVERSATION, viewModel.targetUnavailable.value)
        viewModel.onTargetUnavailableConsumed(UnavailableTarget.CONVERSATION)
        assertNull(viewModel.targetUnavailable.value)
    }

    @Test
    fun targetUnavailable_aStaleConsumeOfTheOldKind_keepsTheNewerKind() {
        val (viewModel, _) =
            vm(
                fakeNotification(id = "n1", type = "post_auto_hidden", targetType = "reply", targetId = "r1"),
                redactedRow(id = "n2"),
                replyParentResolution = PostTargetResolution.Unavailable,
                conversationPartnerResolution = PartnerResolution.Unavailable,
            )

        viewModel.onRowTap("n1")
        viewModel.onRowTap("n2")
        // The POST message's auto-dismiss fires after CONVERSATION already landed: it must not clear it.
        viewModel.onTargetUnavailableConsumed(UnavailableTarget.POST)
        assertEquals(UnavailableTarget.CONVERSATION, viewModel.targetUnavailable.value)
    }

    @Test
    fun informationalNoTarget_doesNotNavigate() {
        val (viewModel, _) =
            vm(fakeNotification(id = "n1", type = "subscription_expired", targetType = null, actorUserId = null))

        viewModel.onRowTap("n1")

        assertNull(viewModel.pendingNavTarget.value, "an informational no-target row navigates nowhere")
    }

    @Test
    fun messageMissingConversationId_doesNotNavigate() {
        val (viewModel, _) =
            vm(
                fakeNotification(
                    id = "n1",
                    type = "chat_message",
                    targetType = "message",
                    actorUserId = "actor-1",
                    bodyData = buildJsonObject { },
                ),
            )

        viewModel.onRowTap("n1")

        assertNull(viewModel.pendingNavTarget.value, "a message row missing conversation_id navigates nowhere")
    }

    @Test
    fun secondTapSupersedesInFlightResolution() {
        val (viewModel, fake) =
            vm(
                fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1"),
                fakeNotification(id = "n2", type = "post_liked", targetType = "post", targetId = "p2"),
                // the first resolution hangs; the second resolves
                suspendResolveOnCall = 1,
            )

        // resolution #1 suspends (no nav yet)
        viewModel.onRowTap("n1")
        assertNull(viewModel.pendingNavTarget.value, "the first resolution is still in flight")
        viewModel.onRowTap("n2") // supersedes #1; #2 resolves

        assertEquals(listOf("p1", "p2"), fake.resolvePostTargetIds, "both fetches were attempted")
        assertEquals(1, fake.cancelledResolves, "the superseded resolution #1 was cancelled")
        assertIs<NotificationNavTarget.Post>(viewModel.pendingNavTarget.value)
    }

    @Test
    fun appealTapSupersedesAnInFlightPostResolution() {
        val (viewModel, fake) =
            vm(
                fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1"),
                fakeNotification(
                    id = "n2",
                    type = "appeal_decided",
                    targetType = "appeal",
                    targetId = "appeal-1",
                    actorUserId = null,
                    bodyData = buildJsonObject { put("decision", "rejected") },
                ),
                // the post resolution hangs
                suspendResolveOnCall = 1,
            )

        viewModel.onRowTap("n1")
        assertNull(viewModel.pendingNavTarget.value, "the post resolution is still in flight")
        viewModel.onRowTap("n2") // the fetch-free appeal tap cancels the in-flight post job

        assertEquals(1, fake.cancelledResolves, "the in-flight post resolution was cancelled")
        assertEquals(NotificationNavTarget.Appeal, viewModel.pendingNavTarget.value)
        assertNull(viewModel.resolvingRowId.value, "the superseded row's resolving indicator is cleared")
    }

    @Test
    fun onRowTap_alwaysMarksRead() {
        val (viewModel, _) =
            vm(fakeNotification(id = "n1", type = "post_liked", targetType = "post", targetId = "p1", readAt = null))

        viewModel.onRowTap("n1")

        assertNotNull(
            (viewModel.outcome.value as NotificationsOutcome.Loaded).items.first { it.id == "n1" }.readAt,
            "tapping marks the row read independently of navigation",
        )
    }

    @Test
    fun onNavConsumed_clearsPendingNavTarget() {
        val (viewModel, _) =
            vm(fakeNotification(id = "n1", type = "followed", targetType = null, actorUserId = "actor-1"))
        viewModel.onRowTap("n1")
        assertNotNull(viewModel.pendingNavTarget.value)

        viewModel.onNavConsumed()

        assertNull(viewModel.pendingNavTarget.value, "the consumed-once signal clears so it does not re-fire")
    }
}
