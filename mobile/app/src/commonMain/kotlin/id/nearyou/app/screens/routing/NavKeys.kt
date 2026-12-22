package id.nearyou.app.screens.routing

import androidx.navigation3.runtime.NavKey
import id.nearyou.app.chat.PendingPostEmbed
import id.nearyou.app.followlist.FollowListTab
import kotlinx.serialization.Serializable

/*
 * The typed Navigation 3 route keys for :mobile:app — one NavKey per destination, mapped to its
 * screen composable by appEntryProvider. Routes are typed entities (not stringly-typed paths), per
 * the mobile-app-scaffold § "Typed navigation host with start destination" requirement.
 *
 * Every route is @Serializable and registered in navSavedStateConfiguration's polymorphic
 * SerializersModule so the back stack is saveable on non-JVM targets (iOS), where Nav3's
 * reflection-based serialization is unavailable (mobile-app-scaffold § "Back stack uses
 * serializable NavKey routes").
 *
 * AgeGateRoute is a parameterless marker carrying NO identity payload (design Decision 4 +
 * mobile-age-gate § "AgeGateRoute declares no identity property"): the verified Google id_token
 * lives only in the in-memory PendingSignupIdentity holder, never in the serialized back stack.
 */

/** Start destination. Reads token presence once, then `replaceAll`s to [HomeRoute] or [GuestHomeRoute]. */
@Serializable
data object RootRoute : NavKey

/** The read-only Global feed shown at cold start without a session (`mobile-guest-browse`). */
@Serializable
data object GuestHomeRoute : NavKey

/** Google Sign-In: pushed from [GuestHomeRoute], or the only entry after a sign-out or an expired session. */
@Serializable
data object SignInRoute : NavKey

/** Authenticated home surface — hosts the Nearby feed + the post-composer FAB. */
@Serializable
data object HomeRoute : NavKey

/**
 * Signup-new-user surface, reached when sign-in reports no existing account. A parameterless marker:
 * the verified `id_token` is read from [PendingSignupIdentity], never carried as a route field
 * (which would write it into the serialized back stack on iOS — design Decision 4).
 */
@Serializable
data object AgeGateRoute : NavKey

/**
 * The username page and the intro slides, shown once between [ConsentRoute] and [HomeRoute] after a sign-up
 * (`mobile-onboarding`). The username is read from `OnboardingStore`, never carried on the route.
 */
@Serializable
data object OnboardingRoute : NavKey

/** "Pertanyaan umum" (`mobile-faq`): a static page pushed from [SignInRoute] or [SettingsRoute]. */
@Serializable
data object FaqRoute : NavKey

/** Post-composer surface, opened by the home-surface FAB. */
@Serializable
data object PostCreationRoute : NavKey

/**
 * The Premium-gated search ("Cari") surface (the `mobile-search` capability), opened by the Home brand
 * app bar's search action icon and pushed onto the ROOT back stack (above [HomeRoute], overlaying the
 * section bar — the same mechanism [PostCreationRoute] / [PostDetailRoute] use). A **parameterless**
 * marker: unlike [PostDetailRoute] the search query is entered IN the screen, so the route carries NO
 * payload. Registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` so the back
 * stack is saveable on iOS.
 */
@Serializable
data object SearchRoute : NavKey

/**
 * The Premium username-customization ("Ganti Username") surface (the `mobile-premium-username` capability),
 * reached from the Settings AKUN "Ganti username" row and pushed onto the ROOT back stack above [HomeRoute]
 * (overlaying the section bar, the [SearchRoute] / [PostDetailRoute] mechanism); the row is disabled only
 * during the proactive 30-day cooldown. A **parameterless** marker — the current handle is fetched by the
 * screen's ViewModel (a self-profile read), never carried on the route, so no identity enters the serialized
 * back stack. The route-scoped screen owns the Free/Premium gate (an on-entry self-`isPremium` read + the
 * reactive `403` backstop); Settings never diverts to the paywall itself. Registered in the
 * `navSavedStateConfiguration` polymorphic `SerializersModule` for the iOS-saveable back stack.
 */
@Serializable
data object UsernameCustomizationRoute : NavKey

/**
 * The Edit Profil surface (`profile-edit`, mockup frame 8), pushed onto the root back stack above
 * [HomeRoute] from the self profile's "Edit Profil" button or the Settings AKUN "Edit profil" row. A
 * **parameterless** marker — the screen's ViewModel prefills from a self-profile read, so no identity or
 * profile text enters the serialized back stack. Registered in the `navSavedStateConfiguration`
 * polymorphic `SerializersModule` for the iOS-saveable back stack.
 */
@Serializable
data object EditProfileRoute : NavKey

/**
 * Analytics & Tracking Consent surface (the `mobile-analytics-consent` capability), reached after
 * age-gate signup success. A parameterless marker — the user identity lives in the persisted token,
 * never in the serialized back stack. The signup-success transition REPLACES `AgeGateRoute` with
 * this route (not a push), so back-press on the consent screen cannot return to the age gate.
 */
@Serializable
data object ConsentRoute : NavKey

/**
 * Post-detail surface, opened by tapping a feed card (pushed onto the ROOT back stack above [HomeRoute],
 * overlaying the tab bar — the same mechanism the composer FAB uses). The FIRST **payload-carrying**
 * route (the others are parameterless `data object`s), so it MUST be `@Serializable` AND registered in
 * the `navSavedStateConfiguration` polymorphic `SerializersModule` (the iOS-saveable back stack
 * requirement). It carries ONLY the non-PII display fields needed to render the post header from the
 * tapped card — there is NO single-post GET to re-fetch it (design D2). It MUST NOT declare a `latitude`
 * or `longitude` property: raw coordinates must never enter the serialized back stack (it persists to
 * disk on iOS — the same PII discipline [AgeGateRoute] applies to the `id_token`, design D3). [content]
 * is public post text, safe to serialize; [distanceM] is Nearby-origin only (`null` from Global) and is
 * carried per the spec'd payload but NOT rendered in the v1 header (the header reuses the card's
 * posted-from treatment, which shows no distance — `mobile-post-detail` § "post header").
 *
 * [authorUsername] / [authorDisplayName] (added by `mobile-timeline-card-redesign`) carry the author
 * DISPLAY identity to the header — display data, NOT the banned author UUID. Defaulted to `""` so a
 * back stack serialized BEFORE this change still decodes on process-death restore; an empty value
 * renders the header without the identity row (graceful, spec'd).
 *
 * [focusReplyComposer] (added by `mobile-inline-post-actions`) carries the feed cards' reply-shortcut
 * intent: `true` autofocuses the reply composer (IME up) once on the detail entry's first composition;
 * the whole-card open pushes the default `false` (today's behavior). Defaulted so payloads serialized
 * BEFORE this change still decode — the same compatibility precedent as the identity fields. A boolean
 * intent flag, no PII.
 *
 * [imageUrl] (added by `image-attached-posts`) is the public, coordinate-independent image delivery URL
 * the detail screen renders below the content (Coil `AsyncImage`) — supplied by the tapped feed card so
 * detail needs no by-id re-fetch (design D4/D6). A public URL, NOT PII (the same "no coordinate / no
 * author UUID in nav args" discipline holds). Defaulted to `null` so a back stack serialized BEFORE this
 * change still decodes on process-death restore (a detail reached without a card-supplied `imageUrl`
 * simply renders no image — the same graceful constraint the screen already has for its other fields).
 */
@Serializable
data class PostDetailRoute(
    val postId: String,
    val content: String,
    val cityName: String,
    val distanceM: Double?,
    val createdAtIso: String,
    val likedByViewer: Boolean,
    val replyCount: Int,
    val authorUsername: String = "",
    val authorDisplayName: String = "",
    val focusReplyComposer: Boolean = false,
    val imageUrl: String? = null,
    // notification-reply-and-redaction-deep-link: reply id detail scrolls to once; defaulted for old payloads.
    val focusReplyId: String? = null,
    // content-author-premium: the header badge until the freshness read answers; defaulted for old payloads.
    val authorIsPremium: Boolean = false,
) : NavKey

/**
 * The edit-post surface (the `mobile-post-editing` editor), pushed onto the ROOT back stack above the
 * [PostDetailRoute] it was opened from (the same overlay mechanism). Carries the [postId] + the
 * [initialContent] (the current post text to prefill the editor); on a successful edit the entry pops and
 * post-detail refreshes its content + "Diedit" label on resume. No PII — the content is the post's own
 * text (already shown on detail); no author UUID, no coordinate.
 */
@Serializable
data class EditPostRoute(
    val postId: String,
    val initialContent: String,
) : NavKey

/**
 * Settings surface (the `mobile-settings` capability — mockup frame 16 "Pengaturan"), pushed onto the
 * ROOT back stack above [HomeRoute] so it overlays the section bar (the [PostDetailRoute] mechanism).
 * A parameterless marker carrying NO identity payload (the user identity lives in the persisted token,
 * never in the serialized back stack). The entry affordance is the settings gear on the self-profile
 * section ([id.nearyou.app.screens.profile.ProfileScreen]'s self variant), wired via
 * `AppShellScreen.onOpenSettings` → `ProfileScreen.onSettings` to a push here (#288).
 */
@Serializable
data object SettingsRoute : NavKey

/** Block-list management sub-surface (Settings › Privasi › "Pengguna diblokir"), pushed atop [SettingsRoute]. */
@Serializable
data object BlockedUsersRoute : NavKey

/** Analytics & data consent sub-surface (Settings › Privasi › "Privasi & data"), pushed atop [SettingsRoute]. */
@Serializable
data object ConsentSettingsRoute : NavKey

/**
 * Referral sub-surface (Settings › "Undang teman" → `ReferralScreen`, the `mobile-referral` capability),
 * pushed onto the ROOT back stack above [SettingsRoute] (overlaying the section bar — the
 * [BlockedUsersRoute] / [ConsentSettingsRoute] mechanism). A **parameterless** marker carrying NO
 * payload (the `UsernameCustomizationRoute` self-read precedent): the invite code + progress are fetched
 * by the screen's ViewModel from `GET /api/v1/user/referral`, never carried on the route — the back stack
 * persists to disk on iOS (the same PII discipline [AgeGateRoute] applies to the `id_token`). The surface
 * is open to all tiers (design D3) — it carries no `PaywallEntry`. Registered in the
 * `navSavedStateConfiguration` polymorphic `SerializersModule` for the iOS-saveable back stack.
 */
@Serializable
data object ReferralRoute : NavKey

/**
 * The ban/suspension appeal surface (`mobile-appeal`, `content-moderation-appeal`), reached from the
 * banned/suspended session state. A **parameterless** marker: the limited appeal token lives in the
 * in-memory [id.nearyou.app.appeal.AppealSession] holder, NEVER on the route — a credential must not enter
 * the serialized back stack (the [AgeGateRoute] `id_token` precedent). The screen's ViewModel reads the
 * token from the holder; a restored back stack on this route after process death (token gone) falls back to
 * re-sign-in. Registered in the `navSavedStateConfiguration` polymorphic `SerializersModule`.
 */
@Serializable
data object AppealRoute : NavKey

/**
 * Other-user profile surface ([id.nearyou.app.screens.profile.ProfileScreen]), opened by tapping a feed
 * card's author identity (pushed onto the ROOT back stack above [HomeRoute], overlaying the tab bar —
 * the same mechanism [PostDetailRoute] uses). The second **payload-carrying** route, so it MUST be
 * `@Serializable` AND registered in the `navSavedStateConfiguration` polymorphic `SerializersModule`.
 *
 * Carries ONLY [userId] — the resource key the keyed read (`GET /api/v1/users/{userId}`) structurally
 * requires (a profile route without it is impossible). The id is the target user's UUID, supplied by the
 * host from the timeline DTO's `author_user_id` (parsed but never rendered); it is NEVER rendered as a UI
 * string (only used as the API path param) and is distinct from coordinate-PII / token material — it is
 * already transmitted on the timeline wire to every client (design D4). It MUST NOT carry any
 * `latitude`/`longitude` or token. The SELF profile has no [ProfileRoute] — it is rendered in the shell's
 * Profil section, resolving the self id from the session (design D1).
 */
@Serializable
data class ProfileRoute(
    val userId: String,
) : NavKey

/**
 * Follower/following member-list surface ([id.nearyou.app.screens.followlist.FollowListScreen]), opened by
 * tapping the profile's follower/following counts (`mobile-follow-lists`). Pushed onto the ROOT back stack
 * above [HomeRoute] (overlaying the section bar — the [ProfileRoute] mechanism). A payload-carrying
 * `@Serializable data class`, so it MUST be registered in the `navSavedStateConfiguration` polymorphic
 * `SerializersModule` (the iOS-saveable back stack requirement).
 *
 * Carries ONLY [userId] — the profile whose lists to read (the `GET /api/v1/users/{userId}/followers` +
 * `/following` resource key) — plus [initialTab], the deep-link target tab (the tapped count's side:
 * follower count → [FollowListTab.Followers]; following count → [FollowListTab.Following]). [userId] is the
 * target's UUID, supplied by the host from the resolved profile id; it is NEVER rendered as a UI string
 * (only the API path param) and is distinct from coordinate-PII / token material. It MUST NOT carry any
 * `latitude`/`longitude` or token.
 */
@Serializable
data class FollowListRoute(
    val userId: String,
    val initialTab: FollowListTab,
) : NavKey

/**
 * Conversation-list surface (`mobile-chat-screen`), opened from the Home brand app-bar "Pesan" action
 * and pushed onto the ROOT back stack above [HomeRoute] (overlaying the section bar, like [PostDetailRoute]).
 * A parameterless `data object`: the list is always fetched fresh (design D3).
 */
@Serializable
data object ConversationListRoute : NavKey

/**
 * "Pesan baru" surface (`mobile-chat`), opened by the [ConversationListRoute] new-message button and pushed above it.
 * Parameterless: the people the caller follows are fetched fresh. Picking one pops this route and pushes
 * [ChatThreadRoute].
 */
@Serializable
data object NewMessageRoute : NavKey

/**
 * Chat-thread surface (`mobile-chat-screen`), reached from a [ConversationListRoute] row tap, the
 * [NewMessageRoute] pick and the other-user profile "Kirim pesan" create-or-return path (`profile-send-message`).
 * Pushed onto the ROOT back stack. A payload-carrying `@Serializable data class` (like [PostDetailRoute]), so it MUST be registered in the
 * `navSavedStateConfiguration` polymorphic `SerializersModule` for the iOS-saveable back stack.
 *
 * It carries ONLY the [conversationId] (a conversation identifier — NOT user PII; required to fetch
 * `GET /api/v1/chat/{id}/messages` + subscribe to the realtime channel) plus the partner's DISPLAY
 * identity for the thread top bar. It MUST NOT carry the partner's user UUID, message content, or any
 * coordinate — the back stack persists to disk on iOS (the same PII discipline [PostDetailRoute] /
 * [AgeGateRoute] follow). The display fields default to `""` / `false` so a back stack serialized before
 * they existed still decodes on restore (an empty name renders the `chat_account_deleted` placeholder; a
 * missing [partnerIsPremium] renders no header badge). [partnerIsPremium] is the display-only Premium badge
 * flag every route-builder already holds (the list row, the profile, the push-tap partner lookup).
 * [pendingEmbed] carries a post id (a resource key, as [PostDetailRoute] does) + that post's public display fields —
 * never a user UUID or coordinate.
 */
@Serializable
data class ChatThreadRoute(
    val conversationId: String,
    val partnerUsername: String = "",
    val partnerDisplayName: String = "",
    val partnerIsPremium: Boolean = false,
    // mobile-post-card-send-message: the post a card's "kirim pesan" opened this thread with (null on every
    // other entry). Defaulted so a back stack saved before it existed still decodes.
    val pendingEmbed: PendingPostEmbed? = null,
) : NavKey

/**
 * Share-a-post-to-chat conversation picker surface (`mobile-chat-embedded-posts`), opened by the
 * post-detail "Bagikan ke chat" action and pushed onto the ROOT back stack above the [PostDetailRoute]
 * it came from (overlaying the section bar — the [PostDetailRoute] mechanism). A payload-carrying
 * `@Serializable data class`, so it MUST be registered in the `navSavedStateConfiguration` polymorphic
 * `SerializersModule` for the iOS-saveable back stack.
 *
 * Carries ONLY [postId] — the resource key of the post to embed (a post UUID, already on the public
 * timeline wire; the same non-PII discipline as [PostDetailRoute.postId]). It MUST NOT carry the
 * snapshot, message content, a recipient UUID, or any coordinate — the back stack persists to disk on
 * iOS. On a successful share the entry pops and pushes [ChatThreadRoute].
 */
@Serializable
data class ConversationPickerRoute(
    val postId: String,
) : NavKey

/**
 * The gated surface that opened the paywall — drives the contextual hero headline on the
 * [id.nearyou.app.screens.paywall.PaywallScreen]. A non-PII enum carried by [PaywallRoute] (safe to
 * serialize into the iOS-persisted back stack). kotlinx.serialization encodes it BY NAME, so a value must
 * never be renamed or removed, or a persisted iOS back stack stops decoding; add new values at the end.
 *
 * Every Free cap / Premium gate names its own entry (`mobile-paywall`, cap-upsell-parity #493); a surface
 * MUST NOT reuse another surface's entry.
 */
@Serializable
enum class PaywallEntry {
    /** The like-cap upsell dialog (the three feeds + post-detail). */
    LIKE_CAP,

    /** The search `403 premium_required` gate. */
    SEARCH_GATE,

    /** The premium-username customization gate. */
    USERNAME,

    /** The composer's proactive image-attach gate (a Free viewer tapping attach). */
    IMAGE_ATTACH,

    /** The chat 50/day cap dialog (the chat thread + the share-to-chat picker). */
    CHAT_CAP,

    /** The reply 20/day cap dialog (post-detail). */
    REPLY_CAP,

    /** The post 10/day cap dialog (the composer). */
    POST_CAP,

    /** The post-edit `403 premium_required` upsell. */
    EDIT_GATE,

    /** The Nearby Premium-radius upsell. */
    RADIUS_GATE,

    /** The Free timeline read cap: the soft-limit banner + the hard-limit state on the three feeds. */
    TIMELINE_CAP,
}

/**
 * Premium paywall surface (the `mobile-paywall` capability, mockup frame 17), opened from every Free cap
 * dialog and Premium gate ([PaywallEntry] names which). Pushed onto the ROOT back stack (overlaying the
 * section bar — the same mechanism [PostDetailRoute] / [SearchRoute] use). A payload-carrying
 * `@Serializable data class`, so it MUST be registered in the `navSavedStateConfiguration` polymorphic
 * `SerializersModule` for the iOS-saveable back stack.
 *
 * Carries ONLY the non-PII [entry] enum (which gated surface opened it) — NEVER a token, user id, or
 * coordinate (the back stack persists to disk on iOS; the same PII discipline [PostDetailRoute] /
 * [AgeGateRoute] follow).
 */
@Serializable
data class PaywallRoute(
    val entry: PaywallEntry,
) : NavKey
