package id.nearyou.app.screens.routing

import androidx.navigation3.runtime.NavKey
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.followlist.FollowListTab
import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * 7.1 — every declared [NavKey] route round-trips through the PRODUCTION polymorphic module
 * ([navSavedStateConfiguration]'s `serializersModule`, NOT a re-declared copy), so a missing
 * `subclass(...)` registration in `AppNavSerialization.kt` fails this test (`mobile-app-scaffold` §
 * "Every route key round-trips through the polymorphic module"). The polymorphic `SerializersModule`
 * is what makes the back stack saveable on non-JVM targets (iOS); JSON here is just the cross-platform
 * vehicle to exercise that module's registration completeness in commonTest.
 */
class NavKeySerializationTest {
    private val json = Json { serializersModule = navSavedStateConfiguration.serializersModule }
    private val navKeySerializer = PolymorphicSerializer(NavKey::class)

    @Test
    fun everyRouteKey_roundTripsThroughThePolymorphicModule() {
        val routes: List<NavKey> =
            listOf(
                RootRoute,
                GuestHomeRoute,
                SignInRoute,
                HomeRoute,
                AgeGateRoute,
                PostCreationRoute,
                ConsentRoute,
                OnboardingRoute,
                FaqRoute,
                // The parameterless Ganti Username route (mobile-premium-username) — a missing
                // subclass(...) registration in AppNavSerialization.kt would fail this round-trip.
                UsernameCustomizationRoute,
                // The parameterless Edit Profil route (profile-edit) — same missing-registration guard.
                EditProfileRoute,
                // The first payload-carrying route — a Nearby-origin instance (distanceM non-null) and a
                // Global-origin instance (distanceM null) both exercise the polymorphic serializer; the
                // reply-shortcut variant (focusReplyComposer = true, mobile-inline-post-actions) pins the
                // non-default boolean through the round-trip.
                samplePostDetailRoute(distanceM = 1234.5),
                samplePostDetailRoute(distanceM = null),
                samplePostDetailRoute(distanceM = null, focusReplyComposer = true),
                // notification-reply-and-redaction-deep-link: the deep-link focus variant.
                samplePostDetailRoute(distanceM = null, focusReplyId = "r9"),
                // mobile-settings — the three parameterless settings routes (no identity payload).
                SettingsRoute,
                BlockedUsersRoute,
                ConsentSettingsRoute,
                // mobile-referral — the parameterless referral route; a missing subclass(...) registration
                // in AppNavSerialization.kt would fail this round-trip (the iOS-saveable back stack).
                ReferralRoute,
                // The second payload-carrying route (mobile-profile) — a missing subclass(...) registration
                // for ProfileRoute would fail this round-trip.
                ProfileRoute("11111111-1111-1111-1111-555555555555"),
                // The follower/following list route (mobile-follow-lists) — both tab variants exercise the
                // @Serializable FollowListTab payload; a missing subclass(...) registration fails here.
                FollowListRoute("11111111-1111-1111-1111-666666666666", FollowListTab.Followers),
                FollowListRoute("11111111-1111-1111-1111-666666666666", FollowListTab.Following),
                // mobile-paywall-screen + cap-upsell-parity — the payload-carrying PaywallRoute, round-tripped for
                // EVERY PaywallEntry (the @Serializable enum payload; a missing subclass(...) fails here).
                *PaywallEntry.entries.map { PaywallRoute(it) }.toTypedArray(),
                // chat-embedded-posts — the payload-carrying share-to-chat picker route; a missing
                // subclass(...) registration in AppNavSerialization.kt would fail this round-trip.
                ConversationPickerRoute("11111111-1111-1111-1111-777777777777"),
                // chat-list-preview-search — the parameterless new-message route below the thread (the list itself is the
                // shell's Pesan section since chat-bottom-nav-section, with no route).
                NewMessageRoute,
                // mobile-post-card-send-message — the chat thread route, plain and with a card's pending post embed
                // (the nested @Serializable PendingPostEmbed + EmbeddedPostSnapshot payload).
                ChatThreadRoute("11111111-1111-1111-1111-888888888888", "raka.jkt", "Raka", partnerIsPremium = true),
                sampleChatThreadRouteWithPendingEmbed(),
            )
        for (route in routes) {
            val encoded = json.encodeToString(navKeySerializer, route)
            val decoded = json.decodeFromString(navKeySerializer, encoded)
            assertEquals(route, decoded, "route $route must round-trip via the polymorphic NavKey module")
        }
    }

    // chat-bottom-nav-section: the retired list route is not registered, so a saved back stack naming it does not decode.
    @Test
    fun theRetiredConversationListRoute_isNotRegistered() {
        val newMessage = json.encodeToString(navKeySerializer, NewMessageRoute)
        val retired = newMessage.replace("NewMessageRoute", "ConversationListRoute")
        assertEquals("{\"type\":\"id.nearyou.app.screens.routing.ConversationListRoute\"}", retired, "the shape of a saved entry")
        assertFailsWith<SerializationException> { json.decodeFromString(navKeySerializer, retired) }
    }

    /** cap-upsell-parity — `PaywallEntry` is serialized BY NAME, so its values are append-only: this pins
     *  the exact declared set + order (a rename/reorder would break a persisted iOS back stack). */
    @Test
    fun paywallEntryDeclaresExactlyTheWiredGatesInAppendOrder() {
        assertEquals(
            listOf(
                "LIKE_CAP",
                "SEARCH_GATE",
                "USERNAME",
                "IMAGE_ATTACH",
                "CHAT_CAP",
                "REPLY_CAP",
                "POST_CAP",
                "EDIT_GATE",
                "RADIUS_GATE",
                "TIMELINE_CAP",
            ),
            PaywallEntry.entries.map { it.name },
        )
    }

    /** 9.1 — the payload-carrying [PostDetailRoute] survives a serialized back-stack round-trip with all
     *  fields intact (the iOS-safe saved-state path); a missing `subclass(...)` registration would throw. */
    @Test
    fun postDetailRoute_roundTripsWithAllFieldsIntact() {
        val original = samplePostDetailRoute(distanceM = 1234.5)
        val decoded = json.decodeFromString(navKeySerializer, json.encodeToString(navKeySerializer, original))
        assertEquals(original, decoded)
        val typed = decoded as PostDetailRoute
        assertEquals("p1", typed.postId)
        assertEquals("halo", typed.content)
        assertEquals("Jakarta", typed.cityName)
        assertEquals(1234.5, typed.distanceM)
        assertEquals("2026-06-06T10:00:00Z", typed.createdAtIso)
        assertEquals(true, typed.likedByViewer)
        assertEquals(3, typed.replyCount)
        assertEquals("raka.jkt", typed.authorUsername)
        assertEquals("Raka Pratama", typed.authorDisplayName)
    }

    /** mobile-post-detail § "A payload predating the identity fields still decodes" — a back stack
     *  serialized BEFORE mobile-timeline-card-redesign lacks authorUsername/authorDisplayName; the
     *  defaults ("") keep process-death restore decoding instead of throwing. */
    @Test
    fun postDetailRoute_payloadWithoutIdentityFields_decodesWithEmptyDefaults() {
        val legacyEncoded = json.encodeToString(navKeySerializer, samplePostDetailRoute(distanceM = 1234.5))
        // Strip the identity fields from the serialized form to simulate a pre-change payload.
        val withoutIdentity =
            legacyEncoded
                .replace(Regex(""","authorUsername":"[^"]*""""), "")
                .replace(Regex(""","authorDisplayName":"[^"]*""""), "")
        val decoded = json.decodeFromString(navKeySerializer, withoutIdentity) as PostDetailRoute
        assertEquals("", decoded.authorUsername)
        assertEquals("", decoded.authorDisplayName)
        assertEquals("p1", decoded.postId)
    }

    /** content-author-premium-badge — the author's badge flag survives the round trip, and a back stack saved
     *  before the field existed restores without a badge. */
    @Test
    fun postDetailRoute_authorIsPremium_roundTrips_andDefaultsToFalse() {
        val premium = samplePostDetailRoute(distanceM = null).copy(authorIsPremium = true)
        val encoded = json.encodeToString(navKeySerializer, premium)
        assertEquals(premium, json.decodeFromString(navKeySerializer, encoded))
        val withoutFlag = encoded.replace(""","authorIsPremium":true""", "")
        assertEquals(false, (json.decodeFromString(navKeySerializer, withoutFlag) as PostDetailRoute).authorIsPremium)
    }

    /** mobile-post-detail § "A payload predating focusReplyComposer still decodes" — a back stack
     *  serialized BEFORE mobile-inline-post-actions lacks the field; the default (false) keeps
     *  process-death restore decoding instead of throwing, and a whole-card open stays autofocus-free. */
    @Test
    fun postDetailRoute_payloadWithoutFocusReplyComposer_decodesToFalse() {
        // The default-valued field is not encoded (encodeDefaults = false), so this serialized form IS
        // the pre-change payload shape; strip defensively anyway in case encoding defaults ever flips.
        val withoutFlag =
            json
                .encodeToString(navKeySerializer, samplePostDetailRoute(distanceM = 1234.5))
                .replace(Regex(""","focusReplyComposer":(true|false)"""), "")
        val decoded = json.decodeFromString(navKeySerializer, withoutFlag) as PostDetailRoute
        assertEquals(false, decoded.focusReplyComposer, "a pre-change payload decodes with the false default")
        assertEquals("p1", decoded.postId)
    }

    /** mobile-post-detail § "A payload predating focusReplyId still decodes" — a back stack serialized
     *  BEFORE notification-reply-and-redaction-deep-link lacks the field; the null default keeps process-death
     *  restore decoding (the detail simply does not scroll). The focus variant round-trips intact. */
    @Test
    fun postDetailRoute_payloadWithoutFocusReplyId_decodesToNull_andTheFocusVariantRoundTrips() {
        val withoutFocus =
            json
                .encodeToString(navKeySerializer, samplePostDetailRoute(distanceM = 1234.5))
                .replace(Regex(""","focusReplyId":("[^"]*"|null)"""), "")
        val decoded = json.decodeFromString(navKeySerializer, withoutFocus) as PostDetailRoute
        assertEquals(null, decoded.focusReplyId, "a pre-change payload decodes with the null default")
        assertEquals("p1", decoded.postId)

        val focused = samplePostDetailRoute(distanceM = null, focusReplyId = "r9")
        val roundTripped =
            json.decodeFromString(navKeySerializer, json.encodeToString(navKeySerializer, focused)) as PostDetailRoute
        assertEquals(focused, roundTripped)
    }

    /** The reply-shortcut variant survives the round-trip with the flag intact. */
    @Test
    fun postDetailRoute_replyShortcutVariant_roundTripsWithTheFlag() {
        val original = samplePostDetailRoute(distanceM = null, focusReplyComposer = true)
        val decoded =
            json.decodeFromString(navKeySerializer, json.encodeToString(navKeySerializer, original))
                as PostDetailRoute
        assertEquals(true, decoded.focusReplyComposer)
        assertEquals(original, decoded)
    }

    /** mobile-post-detail § "A payload predating imageUrl still decodes" — a back stack serialized BEFORE
     *  image-attached-posts lacks the imageUrl property; the default (null) keeps process-death restore
     *  decoding instead of throwing (the detail simply renders no image). */
    @Test
    fun postDetailRoute_payloadWithoutImageUrl_decodesToNull() {
        // The default-valued field is not encoded (encodeDefaults = false) for a null imageUrl, so the
        // serialized form of an image-less route IS the pre-change payload shape; strip defensively anyway.
        val withoutImage =
            json
                .encodeToString(navKeySerializer, samplePostDetailRoute(distanceM = 1234.5))
                .replace(Regex(""","imageUrl":("[^"]*"|null)"""), "")
        val decoded = json.decodeFromString(navKeySerializer, withoutImage) as PostDetailRoute
        assertEquals(null, decoded.imageUrl, "a pre-change payload decodes with the null default")
        assertEquals("p1", decoded.postId)
    }

    /** mobile-post-detail § "A payload predating likeCount still decodes" (flat-post-screens). */
    @Test
    fun postDetailRoute_likeCount_roundTrips_andAnOldPayloadDecodesToNull() {
        val original = samplePostDetailRoute(distanceM = null).copy(likeCount = 12)
        val encoded = json.encodeToString(navKeySerializer, original)
        assertEquals(original, json.decodeFromString(navKeySerializer, encoded))

        val legacy = encoded.replace(""","likeCount":12""", "")
        assertFalse(legacy.contains("likeCount"), "the legacy payload carries no likeCount key: $legacy")
        assertEquals(null, (json.decodeFromString(navKeySerializer, legacy) as PostDetailRoute).likeCount)
    }

    /** The image-bearing variant survives the round-trip with the URL intact. */
    @Test
    fun postDetailRoute_imageVariant_roundTripsWithTheUrl() {
        val original = samplePostDetailRoute(distanceM = null, imageUrl = "https://img.example/acct/p1/public")
        val decoded =
            json.decodeFromString(navKeySerializer, json.encodeToString(navKeySerializer, original))
                as PostDetailRoute
        assertEquals("https://img.example/acct/p1/public", decoded.imageUrl)
        assertEquals(original, decoded)
    }

    /** mobile-post-card-send-message — a back stack saved before `pendingEmbed` existed decodes with it null. */
    @Test
    fun chatThreadRoute_payloadWithoutPendingEmbed_decodesToNull_andTheEmbedVariantRoundTrips() {
        val legacy =
            json
                .encodeToString(navKeySerializer, ChatThreadRoute("11111111-1111-1111-1111-888888888888", "raka.jkt", "Raka"))
                .replace(Regex(",?\"pendingEmbed\":null"), "")
        assertFalse(legacy.contains("pendingEmbed"), "the legacy payload carries no pendingEmbed key: $legacy")
        assertEquals(null, (json.decodeFromString(navKeySerializer, legacy) as ChatThreadRoute).pendingEmbed)

        val original = sampleChatThreadRouteWithPendingEmbed()
        val decoded = json.decodeFromString(navKeySerializer, json.encodeToString(navKeySerializer, original))
        assertEquals(original, decoded)
    }

    private fun sampleChatThreadRouteWithPendingEmbed() =
        ChatThreadRoute(
            conversationId = "11111111-1111-1111-1111-888888888888",
            partnerUsername = "raka.jkt",
            partnerDisplayName = "Raka",
            pendingEmbed =
                PendingPostEmbed(
                    postId = "11111111-1111-1111-1111-999999999999",
                    snapshot =
                        EmbeddedPostSnapshot(
                            authorUsername = "raka.jkt",
                            authorDisplayName = "Raka",
                            content = "Kopi enak di Blok M",
                            cityName = "Jakarta Selatan",
                            createdAt = "2026-06-01T10:00:00Z",
                            editedAt = "2026-06-01T11:00:00Z",
                        ),
                ),
        )

    private fun samplePostDetailRoute(
        distanceM: Double?,
        focusReplyComposer: Boolean = false,
        imageUrl: String? = null,
        focusReplyId: String? = null,
    ): PostDetailRoute =
        PostDetailRoute(
            postId = "p1",
            content = "halo",
            cityName = "Jakarta",
            distanceM = distanceM,
            createdAtIso = "2026-06-06T10:00:00Z",
            likedByViewer = true,
            replyCount = 3,
            authorUsername = "raka.jkt",
            authorDisplayName = "Raka Pratama",
            focusReplyComposer = focusReplyComposer,
            imageUrl = imageUrl,
            focusReplyId = focusReplyId,
        )
}
