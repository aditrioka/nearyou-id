package id.nearyou.app.push

import id.nearyou.app.notifications.FakeNotificationsFlow
import id.nearyou.app.notifications.PartnerResolution
import id.nearyou.app.post.PostTargetResolution
import id.nearyou.app.screens.notifications.NotificationNavTargetResolver
import id.nearyou.app.screens.notifications.UnavailableTarget
import id.nearyou.app.screens.notifications.resolveNotificationNavIntent
import id.nearyou.app.screens.routing.ChatThreadRoute
import id.nearyou.app.screens.routing.PostDetailRoute
import id.nearyou.app.screens.routing.parseBodyData
import id.nearyou.app.screens.routing.toNavKey
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * `notification-reply-and-redaction-deep-link` task 7.3 — the push-tap path (the SAME pipeline
 * `PushTapNavigationEffect` runs: wire routing → [parseBodyData] → [resolveNotificationNavIntent] → the shared
 * [NotificationNavTargetResolver] → [toNavKey]) for the two newly-navigable types: a reply-target
 * `post_auto_hidden` push lands on the PARENT post focused on the reply, an actor-less `chat_message_redacted`
 * push lands on the thread with the conversation read's partner, and a failed read pushes nothing.
 */
class PushTapDeepLinkResolutionTest {
    private val parent =
        PostTargetResolution.Resolved(
            postId = "p-parent",
            authorUsername = "budi",
            authorDisplayName = "Budi",
            content = "halo",
            cityName = "Jakarta",
            createdAtIso = "2026-12-01T10:00:00Z",
            likedByViewer = false,
            replyCount = 2,
            likeCount = 12,
            imageUrl = null,
            authorIsPremium = false,
        )

    private suspend fun resolve(
        routing: PushTapRouting,
        flow: FakeNotificationsFlow,
    ): NotificationNavTargetResolver.Resolution =
        NotificationNavTargetResolver(flow).resolve(
            resolveNotificationNavIntent(routing.targetType, routing.targetId, routing.actorUserId, parseBodyData(routing)),
        )

    @Test
    fun replyTargetPush_resolvesToTheParentPostRouteFocusedOnTheReply() =
        runTest {
            val flow = FakeNotificationsFlow(replyParentResolution = parent)
            val routing = PushTapRouting.fromWire("post_auto_hidden", "reply", "r-1", "", "{\"reason\":\"auto\"}")

            val res = assertIs<NotificationNavTargetResolver.Resolution.Target>(resolve(routing, flow))

            val route = assertIs<PostDetailRoute>(res.target.toNavKey())
            assertEquals("p-parent", route.postId)
            assertEquals("r-1", route.focusReplyId)
            assertEquals(listOf("r-1"), flow.resolveReplyParentIds)
        }

    @Test
    fun redactedChatPush_resolvesToTheThreadWithTheConversationReadPartner() =
        runTest {
            val flow = FakeNotificationsFlow(conversationPartnerResolution = PartnerResolution.Resolved("sari", "Sari", true))
            val routing = PushTapRouting.fromWire("chat_message_redacted", "message", "", "", "{\"conversation_id\":\"c-1\"}")

            val res = assertIs<NotificationNavTargetResolver.Resolution.Target>(resolve(routing, flow))

            assertEquals(ChatThreadRoute("c-1", "sari", "Sari", partnerIsPremium = true), res.target.toNavKey())
            assertEquals(listOf("c-1"), flow.resolveConversationPartnerIds)
        }

    @Test
    fun failedReads_produceNoNavigation() =
        runTest {
            val flow =
                FakeNotificationsFlow(
                    replyParentResolution = PostTargetResolution.Unavailable,
                    conversationPartnerResolution = PartnerResolution.Unavailable,
                )
            val reply = PushTapRouting.fromWire("post_auto_hidden", "reply", "r-1", "", "{}")
            val redacted = PushTapRouting.fromWire("chat_message_redacted", "message", "", "", "{\"conversation_id\":\"c-1\"}")

            assertEquals(
                NotificationNavTargetResolver.Resolution.Unavailable(UnavailableTarget.POST),
                resolve(reply, flow),
            )
            assertEquals(
                NotificationNavTargetResolver.Resolution.Unavailable(UnavailableTarget.CONVERSATION),
                resolve(redacted, flow),
            )
        }
}
