## ADDED Requirements

### Requirement: The post header shows the Premium badge next to a Premium author's name

The post header SHALL render the shared `PremiumBadgeIcon` ("Akun Premium") directly after the author's display name when the author's Premium flag is `true`, with the same spacing, plain `onSurface` name and long-name behaviour as `mobile-post-card` § "The card shows the Premium badge next to a Premium author's name". The badge is part of the identity row: when that row is omitted (an empty identity payload), so is the badge.

The flag SHALL first come from `PostDetailRoute.authorIsPremium`, so the header paints with the badge and waits for no request. The existing resume-time freshness read SHALL then replace it with the `single-post-read` `authorIsPremium`. A failed read, or a body without the key (an older backend), SHALL keep the current value. Every entry that knows the flag SHALL pass it: a feed card, a profile list card, a search result and a notification. An entry that does not know it (a post opened from chat) starts without the badge and gets it from the freshness read.

#### Scenario: The badge is there on the first paint

- **GIVEN** a Premium author's feed card, and a freshness read that has not answered yet
- **WHEN** the card is tapped and post detail opens
- **THEN** the header shows the badge

#### Scenario: The freshness read corrects the flag

- **GIVEN** post detail open with `authorIsPremium = false`, and another with `true`
- **WHEN** the freshness read answers with `authorIsPremium = true` for the first and `false` for the second
- **THEN** the first header gains the badge AND the second loses it

#### Scenario: A failed or older read keeps the badge

- **GIVEN** post detail open with `authorIsPremium = true`
- **WHEN** the freshness read fails, or answers without the `authorIsPremium` key
- **THEN** the header still shows the badge

#### Scenario: A long name keeps the badge and the follow toggle

- **GIVEN** a Premium author with a 50-character display name whose header shows the follow toggle, at 320 dp width and a font scale of 2
- **WHEN** the header renders
- **THEN** the badge and the follow toggle are both displayed inside the screen's bounds AND the name stays on one line

### Requirement: Reply rows show the Premium badge next to a Premium author's name

The client `ReplyDto` SHALL decode `@SerialName("author_is_premium") authorIsPremium: Boolean = false`, so a body from an older backend still decodes. When it is `true` and the row shows an identity, the row SHALL render the shared `PremiumBadgeIcon` at 14 dp between the author's name and the `·` separator. The name SHALL end in an ellipsis before the badge or the time is pushed out. The name's colour SHALL stay `onSurface`. The badge is part of the row's existing profile tap target and adds none of its own.

The viewer's own new reply SHALL show the badge as soon as it appears, from the `201` body's `author_is_premium`.

#### Scenario: Only Premium repliers have the badge

- **GIVEN** a loaded replies list with a reply carrying `"author_is_premium": true`, one carrying `false`, and one without the key
- **WHEN** the list renders
- **THEN** exactly one reply row shows a node with the content description "Akun Premium", the first reply's, between its name and its time

#### Scenario: A Premium viewer's new reply has the badge at once

- **GIVEN** a Premium viewer
- **WHEN** they send a reply and the `201` body has `author_is_premium = true`
- **THEN** the new row at the top of the list shows the badge without a reload

#### Scenario: A long name keeps the badge and the time

- **WHEN** a reply row renders at 320 dp width and a font scale of 2 with a 50-character display name and `author_is_premium = true`
- **THEN** the badge and the time are both displayed inside the row's bounds

## MODIFIED Requirements

### Requirement: PostDetailRoute is a payload-carrying, serializable, polymorphic-registered route that excludes PII

The change SHALL introduce a `PostDetailRoute` `NavKey` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt`) — the first payload-carrying route (existing routes are parameterless `data object`s). It SHALL be `@Serializable` AND registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native per `mobile-app-scaffold` § "Back stack uses serializable NavKey routes"). `PostDetailRoute` SHALL carry exactly the non-PII display fields needed to render the post header: `postId: String`, `content: String`, `cityName: String`, `distanceM: Double?` (Nearby-origin only; `null` from Global), `createdAtIso: String`, `likedByViewer: Boolean`, `replyCount: Int`, and — as of `mobile-timeline-card-redesign` — `authorUsername: String = ""` and `authorDisplayName: String = ""` (the author **display** identity; defaulted so a back stack serialized before this change still decodes — an empty value degrades gracefully per § "The post header renders from nav args without a single-post re-fetch") — plus, as of `mobile-inline-post-actions`, `focusReplyComposer: Boolean = false` (the feed reply-shortcut intent; defaulted so payloads serialized before this change still decode, the same compatibility precedent as the identity fields; behavior per § "Reply composer autofocuses on reply-shortcut entry") — plus, as of `image-attached-posts`, `imageUrl: String? = null` (the public, coordinate-independent image delivery URL; defaulted so payloads serialized before this change still decode; not PII) — plus, as of `notification-reply-and-redaction-deep-link`, `focusReplyId: String? = null` (the reply a notification deep-link targets, behavior per § "Post detail scrolls to a focused reply once"; defaulted so payloads serialized before this change still decode; a reply UUID route key in the same class as `postId` — never rendered or logged, not an author identifier) — plus, as of `content-author-premium-badge`, `authorIsPremium: Boolean = false` (the author's Premium display flag, so the header paints with the badge at once; defaulted so payloads serialized before this change still decode; a display fact, not PII). `PostDetailRoute` MUST NOT declare a `latitude` or `longitude` property (raw coordinates MUST NOT enter the serialized back stack — the same PII discipline `AgeGateRoute` applies to the `id_token`) and MUST NOT declare the author UUID.

#### Scenario: PostDetailRoute carries display fields but no coordinates

- **WHEN** inspecting the `PostDetailRoute` declaration in `NavKeys.kt`
- **THEN** it declares `postId`, `content`, `cityName`, `distanceM`, `createdAtIso`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`, `focusReplyComposer`, `imageUrl`, `focusReplyId`, `authorIsPremium` AND declares NO `latitude` / `longitude` (or any raw-coordinate) property AND no author-UUID property

#### Scenario: PostDetailRoute survives a serialized back-stack round-trip

- **GIVEN** a `PostDetailRoute` instance encoded + decoded via the `navSavedStateConfiguration` polymorphic serializer (the iOS-safe saved-state path)
- **THEN** the decoded route equals the original (no `SerializationException`), proving it is registered in the polymorphic module

#### Scenario: A payload predating the identity fields still decodes

- **GIVEN** a serialized `PostDetailRoute` payload that lacks the `authorUsername` / `authorDisplayName` properties (produced before `mobile-timeline-card-redesign`)
- **WHEN** it is decoded via the polymorphic serializer
- **THEN** decoding succeeds with `authorUsername = ""` and `authorDisplayName = ""` (the defaults), no `SerializationException`

#### Scenario: A payload predating focusReplyComposer still decodes

- **GIVEN** a serialized `PostDetailRoute` payload that lacks the `focusReplyComposer` property (produced before `mobile-inline-post-actions`)
- **WHEN** it is decoded via the polymorphic serializer
- **THEN** decoding succeeds with `focusReplyComposer = false` (the default), no `SerializationException`

#### Scenario: A payload predating imageUrl still decodes

- **GIVEN** a serialized `PostDetailRoute` payload that lacks the `imageUrl` property (produced before `image-attached-posts`)
- **WHEN** it is decoded via the polymorphic serializer
- **THEN** decoding succeeds with `imageUrl = null` (the default), no `SerializationException`

#### Scenario: A payload predating focusReplyId still decodes

- **GIVEN** a serialized `PostDetailRoute` payload that lacks the `focusReplyId` property (produced before `notification-reply-and-redaction-deep-link`)
- **WHEN** it is decoded via the polymorphic serializer
- **THEN** decoding succeeds with `focusReplyId = null` (the default), no `SerializationException`

#### Scenario: A payload predating authorIsPremium still decodes

- **GIVEN** a serialized `PostDetailRoute` payload that lacks the `authorIsPremium` property (produced before `content-author-premium-badge`)
- **WHEN** it is decoded via the polymorphic serializer
- **THEN** decoding succeeds with `authorIsPremium = false` (the default), no `SerializationException`

### Requirement: Frame-7 elements outside the restyle are deferred

Post-detail SHALL NOT yet render one element of mockup frame 7 (`dev/mockups/nearyou-screens-mockup.html` · "Detail postingan + balasan"). It is tracked for a follow-up change that will MODIFY this requirement:

- **(b) Per-reply likes** (tracked: [#570](https://github.com/aditrioka/nearyou-id/issues/570)). Each reply row will show a heart + like count, backed by a future reply-likes capability.

The other frame-7 elements have shipped. Items (a), the post-header "Ikuti" follow button, and (c), the reply composer's leading self-avatar, shipped with `post-detail-follow-and-self-avatar` (issue [#569](https://github.com/aditrioka/nearyou-id/issues/569)); they are specified by § "Post header shows a follow toggle on another author's post" and § "Reply composer leads with the viewer's own avatar". Item (d), the Premium badge on a reply author, shipped with `content-author-premium-badge` (issue [#575](https://github.com/aditrioka/nearyou-id/issues/575)); it is specified by § "Reply rows show the Premium badge next to a Premium author's name". The tinted name that frame 7 draws beside the badge is the tenure-tier colour, so it belongs to the tenure tiers and not to this list.

#### Scenario: Reply rows carry no like control

- **GIVEN** a loaded replies list
- **WHEN** a reply row is inspected
- **THEN** it renders no like / heart affordance and no per-reply like count
