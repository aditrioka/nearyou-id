package id.nearyou.app.screens.notifications

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * `mobile-push-message-handling` task 4.3 — the lifted PURE resolver
 * ([resolveNotificationNavIntent], shared by the notifications list AND the
 * push tap): post → post-detail, `followed` → profile, `chat_message` →
 * chat-thread by `body_data.conversation_id`, reply-target → the parent post via
 * the by-id reply read, actor-less `chat_message_redacted` → the by-id
 * conversation read (`notification-reply-and-redaction-deep-link`; mirrors the
 * `NotificationsViewModelNavTest` intent coverage, exercised here without a ViewModel so the push path's usage is pinned).
 */
class NotificationNavIntentTest {
    private val emptyBody = JsonObject(emptyMap())

    private fun convBody(id: String) = buildJsonObject { put("conversation_id", id) }

    @Test
    fun postTarget_mapsToOpenPost() {
        val intent = resolveNotificationNavIntent("post", "p1", "actor-1", emptyBody)
        assertEquals(NotificationNavIntent.OpenPost("p1"), intent)
    }

    @Test
    fun postTargetMissingId_mapsToNone() {
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("post", null, "actor-1", emptyBody))
    }

    @Test
    fun followed_nullTargetWithActor_mapsToOpenProfile() {
        val intent = resolveNotificationNavIntent(null, null, "actor-1", emptyBody)
        assertEquals(NotificationNavIntent.OpenProfile("actor-1"), intent)
    }

    @Test
    fun chatMessage_mapsToOpenChatByConversationId() {
        val intent = resolveNotificationNavIntent("message", null, "actor-1", convBody("conv-1"))
        val chat = assertIs<NotificationNavIntent.OpenChat>(intent)
        assertEquals("conv-1", chat.conversationId)
        assertEquals("actor-1", chat.actorUserId)
    }

    @Test
    fun postReplied_carriesBodyReplyIdAsFocus() {
        val body = buildJsonObject { put("reply_id", "r9") }
        assertEquals(
            NotificationNavIntent.OpenPost("p1", focusReplyId = "r9"),
            resolveNotificationNavIntent("post", "p1", "actor-1", body),
        )
    }

    @Test
    fun postTarget_blankOrNonStringReplyId_hasNoFocus() {
        val blank = buildJsonObject { put("reply_id", " ") }
        val numeric = buildJsonObject { put("reply_id", 7) }
        assertEquals(NotificationNavIntent.OpenPost("p1"), resolveNotificationNavIntent("post", "p1", "a", blank))
        assertEquals(NotificationNavIntent.OpenPost("p1"), resolveNotificationNavIntent("post", "p1", "a", numeric))
    }

    @Test
    fun chatMessageRedacted_actorless_mapsToOpenRedactedChat() {
        assertEquals(
            NotificationNavIntent.OpenRedactedChat("conv-1"),
            resolveNotificationNavIntent("message", null, null, convBody("conv-1")),
        )
    }

    @Test
    fun chatMessageRedacted_missingConversationId_mapsToNone() {
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("message", null, null, emptyBody))
    }

    @Test
    fun messageMissingConversationId_mapsToNone() {
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("message", null, "actor-1", emptyBody))
    }

    @Test
    fun appealTarget_mapsToOpenAppeal_ignoringTheTargetId() {
        val body = buildJsonObject { put("decision", "rejected") }
        assertEquals(NotificationNavIntent.OpenAppeal, resolveNotificationNavIntent("appeal", "appeal-1", null, body))
        assertEquals(NotificationNavIntent.OpenAppeal, resolveNotificationNavIntent("appeal", null, null, emptyBody))
    }

    @Test
    fun replyTarget_mapsToOpenReply() {
        assertEquals(NotificationNavIntent.OpenReply("r1"), resolveNotificationNavIntent("reply", "r1", null, emptyBody))
    }

    @Test
    fun replyTargetMissingId_mapsToNone() {
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("reply", null, null, emptyBody))
    }

    // A push tap can deliver an arbitrary payload: a path-unsafe id never reaches a by-id read's URL.
    @Test
    fun pathUnsafeIds_mapToNone() {
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("reply", "../users/me", null, emptyBody))
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("post", "p1/../x", "a", emptyBody))
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent("message", null, null, convBody("%2e%2e")))
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent(null, null, "a.b", emptyBody))
        assertEquals(
            NotificationNavIntent.None,
            resolveNotificationNavIntent("message", null, "a/b", convBody("conv-1")),
            "a present-but-unsafe actor never falls through to the redacted (actor-less) path",
        )
        assertEquals(
            NotificationNavIntent.OpenPost("p1"),
            resolveNotificationNavIntent("post", "p1", "a", buildJsonObject { put("reply_id", "..") }),
            "an unsafe reply_id only drops the focus",
        )
    }

    @Test
    fun informationalActorlessNullTarget_mapsToNone() {
        assertEquals(NotificationNavIntent.None, resolveNotificationNavIntent(null, null, null, emptyBody))
    }
}
