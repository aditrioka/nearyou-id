## MODIFIED Requirements

### Requirement: PostDetailRoute is a payload-carrying, serializable, polymorphic-registered route that excludes PII

The change SHALL introduce a `PostDetailRoute` `NavKey` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt`) — the first payload-carrying route (existing routes are parameterless `data object`s). It SHALL be `@Serializable` AND registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native per `mobile-app-scaffold` § "Back stack uses serializable NavKey routes"). `PostDetailRoute` SHALL carry exactly the non-PII display fields needed to render the post header: `postId: String`, `content: String`, `cityName: String`, `distanceM: Double?` (Nearby-origin only; `null` from Global), `createdAtIso: String`, `likedByViewer: Boolean`, `replyCount: Int`, and — as of `mobile-timeline-card-redesign` — `authorUsername: String = ""` and `authorDisplayName: String = ""` (the author **display** identity; defaulted so a back stack serialized before this change still decodes — an empty value degrades gracefully per § "The post header renders from nav args without a single-post re-fetch") — plus, as of `mobile-inline-post-actions`, `focusReplyComposer: Boolean = false` (the feed reply-shortcut intent; defaulted so payloads serialized before this change still decode, the same compatibility precedent as the identity fields; behavior per § "Reply composer autofocuses on reply-shortcut entry") — plus, as of `image-attached-posts`, `imageUrl: String? = null` (the public, coordinate-independent image delivery URL; defaulted so payloads serialized before this change still decode; not PII) — plus, as of `notification-reply-and-redaction-deep-link`, `focusReplyId: String? = null` (the reply a notification deep-link targets, behavior per § "Post detail scrolls to a focused reply once"; defaulted so payloads serialized before this change still decode; a reply UUID route key in the same class as `postId` — never rendered or logged, not an author identifier). `PostDetailRoute` MUST NOT declare a `latitude` or `longitude` property (raw coordinates MUST NOT enter the serialized back stack — the same PII discipline `AgeGateRoute` applies to the `id_token`) and MUST NOT declare the author UUID.

#### Scenario: PostDetailRoute carries display fields but no coordinates

- **WHEN** inspecting the `PostDetailRoute` declaration in `NavKeys.kt`
- **THEN** it declares `postId`, `content`, `cityName`, `distanceM`, `createdAtIso`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`, `focusReplyComposer`, `imageUrl`, `focusReplyId` AND declares NO `latitude` / `longitude` (or any raw-coordinate) property AND no author-UUID property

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

## ADDED Requirements

### Requirement: Post detail scrolls to a focused reply once

When `PostDetailScreen` is entered with a `PostDetailRoute` carrying a non-null `focusReplyId`, the detail list SHALL scroll so that reply's row is in view. The `focusReplyId` comes from a notification deep-link (a `reply`-target `post_auto_hidden` or a `post_replied` with `body_data.reply_id`), carried through `PostDetailTarget.focusReplyId` by the host's `PostDetailTarget` → `PostDetailRoute` mapping.

The scroll SHALL be decided the first time the replies state is `Content`: if that state contains a reply whose `id` equals `focusReplyId`, the list scrolls to it. The decision SHALL happen exactly ONCE per entry: the consumed marker is saveable UI state, so recomposition, a later load-more page, or a configuration-change / process-death restore does NOT re-scroll.

Focus is best effort:
- If the focused reply is not in the first loaded page (deleted, hidden from the viewer, or further down the thread), the list stays at the top with no error, no auto-paging, and no later jump when a load-more page brings it in.
- No highlight style is applied (frame 7 defines none).
- A `null` `focusReplyId` (every feed, search, and profile entry) SHALL leave today's behavior unchanged.

The scroll is UI-local list state. It SHALL NOT launch any repository / flow work from composition, so the § "PostDetailViewModel owns all post-detail work" rule holds.

#### Scenario: A focused reply on the first page is scrolled into view

- **GIVEN** `PostDetailScreen` composed with a route carrying `focusReplyId = "<R>"` and a `FakePostDetailFlow` whose first replies page contains enough replies that `<R>` starts below the viewport
- **WHEN** the replies load
- **THEN** the reply row for `<R>` is displayed (scrolled into view)

#### Scenario: The focus scroll happens once

- **GIVEN** a detail entry whose focus scroll already ran
- **WHEN** the user scrolls back to the top and the surface recomposes (or a load-more page arrives)
- **THEN** the list is NOT scrolled back to the focused reply

#### Scenario: A missing focused reply leaves the list at the top

- **GIVEN** a route carrying a `focusReplyId` that matches no loaded reply
- **WHEN** the replies load
- **THEN** the post header is displayed at the top and no error is surfaced

#### Scenario: No focus id keeps the default entry behavior

- **GIVEN** a route with `focusReplyId = null`
- **WHEN** the replies load
- **THEN** the list stays at the top (the post header is displayed)
