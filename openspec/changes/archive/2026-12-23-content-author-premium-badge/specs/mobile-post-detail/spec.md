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

### Requirement: The post header renders from nav args without a single-post re-fetch

`PostDetailScreen` SHALL render the post header's first paint SOLELY from the `PostDetailRoute` payload. It SHALL NOT issue any single-post by-id GET **to source the initial header render**. A `GET /api/v1/posts/{post_id}` by-id endpoint exists as of the `single-post-read` capability, but the card-tap path deliberately does NOT block the first paint on it, because the nav-arg payload is already in hand.

The screen's outbound requests are:

- the like (`/like`, `/likes/count`) and reply (`/replies`) sub-resources, including the own-reply `DELETE /replies/{reply_id}`;
- the resume-time single-post **freshness read** (`mobile-post-editing`). It refreshes the displayed content and the author's Premium flag (§ "The post header shows the Premium badge next to a Premium author's name"), and resolves `editedAt` / `isAuthor` / `authorUserId` / `followedByViewer`. It is issued by `PostDetailViewModel`, and a failure degrades silently to the payload;
- the header follow toggle's `POST` / `DELETE /api/v1/follows/{authorUserId}`, issued only on a tap (§ "Post header shows a follow toggle on another author's post");
- at most one self-identity read, `GET /api/v1/users/{selfUserId}`, issued only when the session's self-identity cache has no entry for the signed-in user (§ "Reply composer leads with the viewer's own avatar").

As of `mobile-timeline-card-redesign` the header SHALL render the author **display identity** from the payload:

- The letter avatar, then `authorDisplayName` (with the Premium badge after it when `authorIsPremium` is `true`), then the `authorUsername` handle.
- The header uses the same avatar derivation and handle treatment as `mobile-post-card`. It is not the shared card composable, but it reuses the card's avatar / identity sub-components so the treatments cannot drift.
- Mockup frame 7 also shows a distance in this meta line. Post-detail SHALL NOT render it: `hide-distance` § "Scope is Nearby only — every other surface stays distance-free" governs (spec over mockup), even though the payload may carry the Nearby-origin `distanceM`.
- When `authorUsername` / `authorDisplayName` are empty (a legacy restored payload), the identity row SHALL be omitted gracefully: no empty "@" handle, no crash.

As of `post-detail-tap-to-profile`, the identity row IS a tap target once the single-post freshness read has resolved an `authorUserId` (per § "Post header identity row opens the author profile"). It renders non-tappable while/if that read has not resolved one.

#### Scenario: No single-post GET is issued

- **GIVEN** a Ktor `MockEngine` capturing all outbound requests, wired into the composed `PostDetailScreen`
- **WHEN** the screen loads and renders its header
- **THEN** the header paints from the route payload without waiting on any single-post GET; the captured post-scoped requests are limited to `/like`, `/likes/count`, `/replies`, and the resume-time freshness read `GET /api/v1/posts/{id}` (`mobile-post-editing`) — the follow toggle and the self-identity read are not post-scoped and do not delay the header

#### Scenario: Header renders the author display identity from the payload

- **GIVEN** a `PostDetailRoute` with `authorUsername = "raka.jkt"`, `authorDisplayName = "Raka Pratama"`
- **WHEN** the detail surface renders
- **THEN** the header contains the "Raka Pratama" display-name node, the "@raka.jkt" handle node, and the letter avatar — with no additional network request for them

#### Scenario: Post-detail renders no distance even with a Nearby payload

- **GIVEN** a `PostDetailRoute` with `distanceM = 5000.0` (a Nearby-origin card tap)
- **WHEN** the detail surface renders
- **THEN** no node's text equals `DistanceRenderer.render(5000.0)` (post-detail stays distance-free)

#### Scenario: Empty identity payload renders without an identity row

- **GIVEN** a `PostDetailRoute` with `authorUsername = ""` and `authorDisplayName = ""`
- **WHEN** the detail surface renders
- **THEN** the header renders the post content/meta normally AND contains no empty handle node (no literal "@") and no empty avatar

### Requirement: By-id post reads never gate the header's first paint

The post-detail surface SHALL be fed by the `single-post-read` capability (`GET /api/v1/posts/{post_id}`; the backend half of GitHub issue [#202](https://github.com/aditrioka/nearyou-id/issues/202), now closed) in exactly the three shipped ways below — the screen's own resume read, the deep-link lookup done before the push, and the search-result lookup done before the push — and none SHALL block the header's first paint — the header is always first built from the `PostDetailRoute` nav args (per § "The post header renders from nav args without a single-post re-fetch"):

- **Resume-time freshness read** (owned by `mobile-post-editing` § "Post-detail reads edit state from a single-post-read refresh"): on each resume the screen fetches the minimal projection via `SinglePostApiClient.fetchPost` to refresh the displayed content and the author's Premium flag, and to resolve `editedAt` / `isAuthor` / `authorUserId`; a non-200 or transport failure degrades silently to the payload (no error state).
- **No-card entry** (owned by `mobile-notifications-list` § "A post-target notification resolves to a PostDetailTarget via the full-projection single-post fetch"): a notification tap into a post — from the in-app list or a push tap, both via the shared notification target resolver — resolves the FULL projection via `SinglePostApiClient.fetchFullPost` BEFORE `PostDetailRoute` is pushed (the screen itself does not call it), so the pushed route still carries every display field and the header renders from it exactly as on a card tap; a resolution failure pushes nothing.
- **Search-result entry** (owned by `mobile-search` § "A result tap opens PostDetailRoute hydrated from the by-id post read"): a search result tap resolves the FULL projection via `SinglePostApiClient.fetchFullPost` BEFORE `PostDetailRoute` is pushed (the screen itself does not call it), so the pushed route carries the real city, like state, reply count, image, and author Premium flag, and the header renders from it exactly as on a card tap. Unlike the notification entry, a search hit already carries a renderable payload, so a resolution failure still pushes: the hit's own fields with the documented defaults (`cityName = ""`, `likedByViewer = false`, `replyCount = 0`, `imageUrl = null`). `distanceM` is `null` on both paths.

Replies cursor load-more is **no longer deferred** — it is implemented per the § "Replies list wires cursor load-more via PostDetailViewModel" requirement, which closes the replies half of GitHub issue [#188](https://github.com/aditrioka/nearyou-id/issues/188).

#### Scenario: A failed freshness read keeps the payload header

- **GIVEN** a `PostDetailScreen` composed from a `PostDetailRoute` whose resume-time `GET /api/v1/posts/{id}` returns `404` (or fails at transport)
- **WHEN** the screen renders
- **THEN** the header shows the route payload's content AND no error state is rendered

#### Scenario: A notification deep-link builds the route from the full projection

- **GIVEN** a `post`-target notification whose full-projection `GET /api/v1/posts/{target_id}` returns `200`
- **WHEN** the notification is tapped
- **THEN** the pushed `PostDetailRoute` carries the projection's display fields (content, city, like state, reply count, author identity) with `distanceM = null`, and the header renders from that payload

#### Scenario: Replies load-more is not deferred

- **WHEN** the replies list scrolls to its end while the last page carried a `next_cursor`
- **THEN** a `cursor=`-bearing follow-up `GET /replies` request is issued (the replies half of issue [#188](https://github.com/aditrioka/nearyou-id/issues/188) is implemented, not deferred)

#### Scenario: A search-result tap builds the route from the full projection

- **GIVEN** a search hit whose full-projection `GET /api/v1/posts/{post_id}` returns `200`
- **WHEN** the result is tapped
- **THEN** the pushed `PostDetailRoute` carries the projection's display fields (content, city, like state, reply count, author identity, image) with `distanceM = null`, and the header renders from that payload

#### Scenario: A failed search-result lookup still opens the detail from the hit

- **GIVEN** a search hit whose full-projection read returns `404` (or fails at transport)
- **WHEN** the result is tapped
- **THEN** a `PostDetailRoute` is pushed carrying the hit's content and author identity with `cityName = ""`, `likedByViewer = false`, `replyCount = 0`, `distanceM = null`, and no image

### Requirement: No author identifier or coordinate is rendered or logged

`PostDetailScreen`, its post header, and its reply cards SHALL render only non-PII display fields (the author **display identity** from the route payload — `authorDisplayName` + the Premium badge when `authorIsPremium` is `true` + the `authorUsername` handle, as of `mobile-timeline-card-redesign` — plus `content`, `cityName`, the `created_at` treatment, the like state/count, `reply_count`). The `author_id` (a UUID) and any raw `latitude`/`longitude` MUST NOT be rendered in any UI node. Tokens, raw coordinates, and response bodies MUST NOT be logged — `HttpClientFactory` SHALL remain at `LogLevel.HEADERS` (this change MUST NOT widen it to `BODY`/`ALL`), and the post-detail client/repository MUST NOT `println`/log coordinates or bodies.

#### Scenario: No author UUID or coordinate appears in the rendered tree while display identity does

- **GIVEN** a route payload + replies whose underlying data includes an `author_id` UUID, with payload `authorDisplayName = "Raka Pratama"`, `authorUsername = "raka.jkt"`
- **WHEN** the detail surface renders
- **THEN** the rendered tree contains NO node whose text is a UUID author identifier AND NO node whose text contains a raw coordinate AND contains the "Raka Pratama" and "@raka.jkt" nodes

#### Scenario: Logging level is unchanged

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/network/HttpClientFactory.kt` after this change
- **THEN** the `Logging` plugin level remains `LogLevel.HEADERS` (NOT `BODY`/`ALL`)

### Requirement: Replies list mirrors the shipped snake_case wire with loading, empty, and error states

`ReplyApiClient` SHALL issue `GET /api/v1/posts/{post_id}/replies` and parse `@Serializable` DTOs whose wire names match the SHIPPED backend serialization in `backend/ktor/.../engagement/ReplyRoutes.kt` (`ReplyDto` / `ReplyListResponse`). The wire is **snake_case**, NOT the timelines' camelCase.

`ReplyDto` fields:
- `id` (bare String);
- `@SerialName("post_id") postId`;
- `@SerialName("author_id") authorId`;
- `@SerialName("author_username") authorUsername: String? = null` + `@SerialName("author_display_name") authorDisplayName: String? = null` — the author **display identity**, added by `mobile-block-from-content` design D7; nullable-with-default so a body from an older backend still decodes;
- `@SerialName("author_is_premium") authorIsPremium: Boolean = false` — whether the author shows the Premium badge; the default covers a body from an older backend;
- `content` (bare);
- `@SerialName("is_auto_hidden") isAutoHidden` (Boolean);
- `@SerialName("created_at") createdAt`;
- `@SerialName("updated_at") updatedAt: String?`;
- `@SerialName("deleted_at") deletedAt: String?`.

`ReplyListResponse` fields:
- `replies: List<ReplyDto>` (bare);
- `@SerialName("next_cursor") nextCursor: String? = null`.

The `next_cursor` key is snake_case and MUST differ from the timelines' camelCase `nextCursor`.

As of `post-detail-vm-reply-delete-restyle` (mockup frame 7 · "Detail postingan + balasan"), the replies SHALL be introduced by a subhead `stringResource(Res.string.post_detail_replies_header)` formatted with the displayed reply count ("N balasan"). Each reply SHALL render as a **full-bleed list item**, not a card:

- A leading shared `LetterAvatar` (rendered only with a wire identity).
- A text column holding:
  - a first line with the `authorDisplayName` (bold; the `@handle` fallback when the display name is blank), the Premium badge when `authorIsPremium` (§ "Reply rows show the Premium badge next to a Premium author's name"), then the separator and the `created_at` treatment;
  - the reply `content` below it.
- The trailing overflow kebab.

When the identity fields are null/blank (an older-backend body), the avatar and name SHALL be omitted gracefully (no empty row, no crash — the post header's legacy-payload precedent), and the date + content still render. The reply `author_id` (a UUID) stays NEVER rendered.

States:
- a loading state (`stringResource(Res.string.timeline_loading)`);
- an empty state (`stringResource(Res.string.post_detail_replies_empty)`);
- the reply list;
- an error state (`stringResource(Res.string.signin_error_network)` + a `stringResource(Res.string.cta_retry)` control).

`next_cursor` SHALL be parsed + retained AND SHALL drive replies cursor load-more per the § "Replies list wires cursor load-more via PostDetailViewModel" requirement.

A returned reply MAY carry `is_auto_hidden = true` ONLY when it is the viewer's OWN reply. The backend's author-bypass `is_auto_hidden = FALSE OR author_id = :viewer` lives in the `PostReplyRepository.listByPost` query (impl in `core/data/.../repository/PostReplyRepository.kt`, surfaced via `engagement/ReplyService.list`), so no other reply with the flag set is ever returned. In v1 the `is_auto_hidden` flag SHALL be **parsed but NOT surfaced**: the viewer's own auto-hidden reply renders identically to a live reply, matching the backend's author-bypass intent. No "under review" badge or dimming is added in this change.

Similarly `deleted_at` is faithfully parsed (the DTO mirrors the wire) but is effectively dead on this list path, because the backend excludes `deleted_at IS NOT NULL` rows.

#### Scenario: Replies parse against the shipped snake_case wire

- **GIVEN** a `MockEngine` returning `200` with `{ "replies": [ { "id": "...", "post_id": "...", "author_id": "...", "author_username": "sinta.mhr", "author_display_name": "Sinta Maharani", "content": "hi", "is_auto_hidden": false, "created_at": "2026-06-06T00:00:00Z", "updated_at": null, "deleted_at": null } ], "next_cursor": "tok" }`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the reply exposes `content = "hi"`, `authorUsername = "sinta.mhr"`, `authorDisplayName = "Sinta Maharani"` AND `nextCursor = "tok"`

#### Scenario: A body without the identity fields still decodes — older-backend guard

- **GIVEN** a `MockEngine` returning a reply object WITHOUT `author_username` / `author_display_name` keys (an older backend)
- **WHEN** the response is parsed
- **THEN** parsing succeeds with null identity fields AND the reply row renders content + timestamp with NO avatar or name (graceful omission, no crash)

#### Scenario: camelCase next_cursor does NOT populate — negative guard against the timeline assumption

- **GIVEN** a `MockEngine` returning `{ "replies": [], "nextCursor": "tok" }` (the timelines' camelCase key, NOT the shipped reply wire)
- **THEN** `ReplyListResponse.nextCursor` is `null` (the camelCase key does not bind under the `@SerialName("next_cursor")` mapping) — a fixture MUST assert this so the casing regression cannot slip in

#### Scenario: Empty replies show the empty-state copy

- **WHEN** the replies outcome is `Loaded` with an empty list
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_detail_replies_empty)`

#### Scenario: The replies subhead shows the live count

- **GIVEN** a route payload with `replyCount = 4`
- **WHEN** the detail surface renders
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_detail_replies_header)` formatted with `4`

#### Scenario: Reply row renders the display identity but never the author UUID

- **GIVEN** a reply with `author_id = "11111111-1111-1111-1111-111111111111"`, `author_username = "sinta.mhr"`, `author_display_name = "Sinta Maharani"`
- **WHEN** the reply row renders
- **THEN** the rendered tree contains a node whose text is `"Sinta Maharani"` (the identity line, mockup frame 7) AND NO node whose text contains `"11111111-1111-1111-1111-111111111111"`

#### Scenario: Viewer's own auto-hidden reply is parsed but rendered normally (v1)

- **GIVEN** a reply returned with `is_auto_hidden = true` (the only reachable case: it is the viewer's own reply, per the backend author-bypass)
- **WHEN** the reply row renders
- **THEN** parsing succeeds AND the row renders identically to a live reply (no "under review" badge, no dimming) — the flag is parsed but not surfaced in v1
