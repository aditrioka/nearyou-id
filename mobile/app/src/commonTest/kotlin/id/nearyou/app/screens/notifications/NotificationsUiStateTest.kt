package id.nearyou.app.screens.notifications

import id.nearyou.app.notifications.NotificationDto
import id.nearyou.app.notifications.NotificationsOutcome
import id.nearyou.app.notifications.fakeNotification
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure coverage of the [notificationsUiState] projection (design D8) — the outcome→state mapping the
 * screen renders, exercised without a Compose UI runner (mirroring `GlobalTimelineUiStateTest`).
 * Exhaustive over [NotificationsOutcome] + the in-flight flag; also asserts the projected rows carry no
 * PII (no `actor_user_id` / `target_id` UUID) while keeping the non-PII `body_data` excerpt.
 */
class NotificationsUiStateTest {
    private val oneRow = listOf(fakeNotification())

    @Test
    fun `in-flight maps to Loading and wins over any prior outcome`() {
        assertEquals(NotificationsUiState.Loading, notificationsUiState(outcome = null, isInitialLoad = true))
        assertEquals(
            NotificationsUiState.Loading,
            notificationsUiState(NotificationsOutcome.Loaded(oneRow, null), isInitialLoad = true),
        )
    }

    @Test
    fun `null outcome while not in-flight maps to Loading`() {
        assertEquals(NotificationsUiState.Loading, notificationsUiState(outcome = null, isInitialLoad = false))
    }

    @Test
    fun `loaded non-empty maps to Content`() {
        val state = notificationsUiState(NotificationsOutcome.Loaded(oneRow, "tok"), isInitialLoad = false)
        assertEquals(1, assertIs<NotificationsUiState.Content>(state).rows.size)
    }

    @Test
    fun `loaded empty maps to Empty`() {
        assertEquals(
            NotificationsUiState.Empty,
            notificationsUiState(NotificationsOutcome.Loaded(emptyList(), null), isInitialLoad = false),
        )
    }

    @Test
    fun `NetworkError and Error both map to the Error state`() {
        assertEquals(NotificationsUiState.Error, notificationsUiState(NotificationsOutcome.NetworkError, isInitialLoad = false))
        assertEquals(NotificationsUiState.Error, notificationsUiState(NotificationsOutcome.Error, isInitialLoad = false))
    }

    @Test
    fun `row read flag derives from read_at`() {
        val rows =
            assertIs<NotificationsUiState.Content>(
                notificationsUiState(
                    NotificationsOutcome.Loaded(
                        listOf(
                            fakeNotification(id = "unread", readAt = null),
                            fakeNotification(id = "read", readAt = "2026-05-31T11:00:00Z"),
                        ),
                        null,
                    ),
                    isInitialLoad = false,
                ),
            ).rows
        assertFalse(rows.first { it.id == "unread" }.read)
        assertTrue(rows.first { it.id == "read" }.read)
    }

    @Test
    fun `excerpt is extracted from body_data and absent when the key is missing`() {
        val withExcerpt = fakeNotification(id = "a", bodyData = buildJsonObject { put("post_excerpt", "halo dunia") })
        val noExcerpt = fakeNotification(id = "b", bodyData = buildJsonObject {})
        val rows =
            assertIs<NotificationsUiState.Content>(
                notificationsUiState(NotificationsOutcome.Loaded(listOf(withExcerpt, noExcerpt), null), isInitialLoad = false),
            ).rows
        assertEquals("halo dunia", rows.first { it.id == "a" }.excerpt)
        assertNull(rows.first { it.id == "b" }.excerpt, "a missing excerpt key yields no excerpt (base copy)")
    }

    @Test
    fun `the copy date is projected only for the types that name one and tolerates a missing key`() {
        val withDeadline =
            fakeNotification(
                id = "a",
                type = "privacy_flip_warning",
                bodyData = buildJsonObject { put("privacy_flip_scheduled_at", "2026-07-14T10:31:00Z") },
            )
        val noDeadline = fakeNotification(id = "b", type = "privacy_flip_warning", bodyData = buildJsonObject {})
        val otherType =
            fakeNotification(
                id = "c",
                type = "post_liked",
                bodyData = buildJsonObject { put("privacy_flip_scheduled_at", "2026-07-14T10:31:00Z") },
            )
        val usernameRelease =
            fakeNotification(
                id = "d",
                type = "username_release_scheduled",
                bodyData =
                    buildJsonObject {
                        put("old_username", "nama_lama")
                        put("released_at", "2027-01-23T10:44:33.171095Z")
                    },
            )
        val rows =
            assertIs<NotificationsUiState.Content>(
                notificationsUiState(
                    NotificationsOutcome.Loaded(listOf(withDeadline, noDeadline, otherType, usernameRelease), null),
                    isInitialLoad = false,
                ),
            ).rows
        assertEquals("2026-07-14T10:31:00Z", rows.first { it.id == "a" }.copyDateIso)
        assertNull(rows.first { it.id == "b" }.copyDateIso, "a missing date yields the dateless fallback")
        assertNull(rows.first { it.id == "c" }.copyDateIso, "a type whose copy names no date carries none")
        assertEquals("2027-01-23T10:44:33.171095Z", rows.first { it.id == "d" }.copyDateIso)
    }

    @Test
    fun `appeal decision is projected only for appeal_decided string values`() {
        val approved = fakeNotification(id = "a", type = "appeal_decided", bodyData = buildJsonObject { put("decision", "approved") })
        val rejected = fakeNotification(id = "b", type = "appeal_decided", bodyData = buildJsonObject { put("decision", "rejected") })
        val unknown = fakeNotification(id = "c", type = "appeal_decided", bodyData = buildJsonObject { put("decision", "foo") })
        val nonString = fakeNotification(id = "d", type = "appeal_decided", bodyData = buildJsonObject { put("decision", 1) })
        val absent = fakeNotification(id = "e", type = "appeal_decided", bodyData = buildJsonObject {})
        val otherType = fakeNotification(id = "f", type = "post_liked", bodyData = buildJsonObject { put("decision", "approved") })
        val rows =
            assertIs<NotificationsUiState.Content>(
                notificationsUiState(
                    NotificationsOutcome.Loaded(listOf(approved, rejected, unknown, nonString, absent, otherType), null),
                    isInitialLoad = false,
                ),
            ).rows.associateBy { it.id }
        assertEquals("approved", rows.getValue("a").appealDecision)
        assertEquals("rejected", rows.getValue("b").appealDecision)
        assertEquals("foo", rows.getValue("c").appealDecision, "an unknown string passes through → the neutral copy")
        assertNull(rows.getValue("d").appealDecision, "a non-string decision is dropped")
        assertNull(rows.getValue("e").appealDecision, "an absent decision yields null")
        assertNull(rows.getValue("f").appealDecision, "the decision projects for appeal_decided only")
        assertNull(rows.getValue("a").excerpt, "appeal_decided carries no excerpt")
    }

    @Test
    fun `actor name resolves display name first then username else null`() {
        val rows =
            assertIs<NotificationsUiState.Content>(
                notificationsUiState(
                    NotificationsOutcome.Loaded(
                        listOf(
                            fakeNotification(id = "both", actorUsername = "bob_x", actorDisplayName = "Bob Builder"),
                            fakeNotification(id = "blank", actorUsername = "bob_x", actorDisplayName = " "),
                            fakeNotification(id = "none"),
                            fakeNotification(id = "allBlank", actorUsername = " ", actorDisplayName = " "),
                        ),
                        null,
                    ),
                    isInitialLoad = false,
                ),
            ).rows.associateBy { it.id }
        assertEquals("Bob Builder", rows.getValue("both").actorName)
        assertEquals("bob_x", rows.getValue("blank").actorName)
        assertNull(rows.getValue("allBlank").actorName, "blank username is not a name either")
        assertNull(rows.getValue("none").actorName, "no identity (system / masked actor) → generic copy")
        assertEquals(
            listOf("bob_x", "bob_x", null, null),
            listOf("both", "blank", "none", "allBlank").map { rows.getValue(it).actorUsername },
            "the handle picks the avatar's color",
        )
    }

    @Test
    fun `projected content carries no actor or target UUID`() {
        val piiRow =
            fakeNotification(
                actorUserId = "ACTOR-SENTINEL",
                targetId = "TARGET-SENTINEL",
                bodyData = buildJsonObject { put("post_excerpt", "halo dunia") },
            )
        val rendered =
            notificationsUiState(NotificationsOutcome.Loaded(listOf(piiRow), null), isInitialLoad = false).toString()
        assertFalse(rendered.contains("ACTOR-SENTINEL"), "actor id must not reach the UI state: $rendered")
        assertFalse(rendered.contains("TARGET-SENTINEL"), "target id must not reach the UI state: $rendered")
        assertTrue(rendered.contains("halo dunia"), "the non-PII body_data excerpt is retained: $rendered")
    }

    // ---- mobile-notifications-grouping-and-freshness: frame-4 groups + type icon families ----

    private fun contentOf(vararg items: NotificationDto): NotificationsUiState.Content =
        assertIs(notificationsUiState(NotificationsOutcome.Loaded(items.toList(), null), isInitialLoad = false))

    @Test
    fun `groups put unread rows under Baru then read rows under Sebelumnya keeping server order`() {
        val content =
            contentOf(
                fakeNotification(id = "u1"),
                fakeNotification(id = "r1", readAt = "2026-05-31T09:00:00Z"),
                fakeNotification(id = "u2"),
                fakeNotification(id = "r2", readAt = "2026-05-30T09:00:00Z"),
            )
        assertEquals(listOf(NotificationGroupKind.NEW, NotificationGroupKind.EARLIER), content.groups.map { it.kind })
        assertEquals(listOf("u1", "u2"), content.groups[0].rows.map { it.id })
        assertEquals(listOf("r1", "r2"), content.groups[1].rows.map { it.id })
    }

    @Test
    fun `an old unread row sits above newer read rows`() {
        // Server order is newest-first; the unread row is the oldest, yet Baru (read state) comes first.
        val content =
            contentOf(
                fakeNotification(id = "r-new", createdAt = "2026-05-31T10:00:00Z", readAt = "2026-05-31T10:05:00Z"),
                fakeNotification(id = "r-mid", createdAt = "2026-05-30T10:00:00Z", readAt = "2026-05-30T10:05:00Z"),
                fakeNotification(id = "u-old", createdAt = "2026-05-25T10:00:00Z"),
            )
        assertEquals(listOf("u-old", "r-new", "r-mid"), content.groups.flatMap { group -> group.rows.map { it.id } })
        assertEquals(NotificationGroupKind.NEW, content.groups.first().kind)
    }

    @Test
    fun `an empty group gets no header`() {
        assertEquals(listOf(NotificationGroupKind.NEW), contentOf(fakeNotification(id = "u1")).groups.map { it.kind })
        assertEquals(
            listOf(NotificationGroupKind.EARLIER),
            contentOf(fakeNotification(id = "r1", readAt = "2026-05-31T09:00:00Z")).groups.map { it.kind },
        )
    }

    @Test
    fun `a row marked read moves from Baru to Sebelumnya on the next projection`() {
        val before = contentOf(fakeNotification(id = "n1"), fakeNotification(id = "n2"))
        val after = contentOf(fakeNotification(id = "n1", readAt = "optimistic"), fakeNotification(id = "n2"))
        assertEquals(listOf("n1", "n2"), before.groups.single().rows.map { it.id })
        assertEquals(listOf("n2"), after.groups[0].rows.map { it.id })
        assertEquals(listOf("n1"), after.groups[1].rows.map { it.id })
    }

    @Test
    fun `the row carries the created_at instant for its time label`() {
        val row = contentOf(fakeNotification(createdAt = "2026-05-31T10:00:00Z")).rows.single()
        assertEquals("2026-05-31T10:00:00Z", row.createdAt)
    }

    @Test
    fun `every frame 4 type maps to its icon family and unknown types to the generic one`() {
        val expected =
            mapOf(
                "post_liked" to NotificationIconKind.LIKE,
                "post_replied" to NotificationIconKind.REPLY,
                "followed" to NotificationIconKind.FOLLOW,
                "chat_message" to NotificationIconKind.CHAT,
                "chat_message_redacted" to NotificationIconKind.CHAT,
                "post_auto_hidden" to NotificationIconKind.HIDDEN,
                "account_action_applied" to NotificationIconKind.MODERATION,
                "privacy_flip_warning" to NotificationIconKind.PRIVACY,
                "subscription_billing_issue" to NotificationIconKind.PREMIUM,
                "subscription_expired" to NotificationIconKind.PREMIUM,
                "appeal_decided" to NotificationIconKind.GENERIC,
                "data_export_ready" to NotificationIconKind.GENERIC,
                "some_future_type" to NotificationIconKind.GENERIC,
                "" to NotificationIconKind.GENERIC,
            )
        expected.forEach { (type, kind) -> assertEquals(kind, notificationIconKind(type), "type '$type'") }
        assertEquals(NotificationIconKind.REPLY, contentOf(fakeNotification(type = "post_replied")).rows.single().iconKind)
    }
}
