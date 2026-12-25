## MODIFIED Requirements

### Requirement: PostDetailScreen renders the post-detail surface

The mobile app SHALL ship a composable `PostDetailScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/PostDetailScreen.kt`), mapped from the `PostDetailRoute` `NavKey` by the `appEntryProvider`, that renders the detail surface for a single post. As of `post-detail-vm-reply-delete-restyle`, the screen's sub-composables live in three sibling files in the same package (docs/11 §4 UI soft cap):

- `PostDetailHeader.kt` — top bar, post header, action row;
- `PostDetailReplies.kt` — subhead, reply rows, list states;
- `PostDetailComposer.kt` — the reply composer.

The post and reply delete confirmations render from `PostDetailScreen.kt` through the shared `ui/components/DeleteConfirmDialog` (`mobile-post-deletion`).

The screen SHALL render, per mockup frame 7 · "Detail postingan + balasan":

- **(0) A top app bar.** The shared 48 dp `NearYouTopBar` (`mobile-design-system` § "One 48 dp top bar for every screen") whose navigation icon is a back-arrow `IconButton` (`Res.drawable.ic_arrow_back`, `contentDescription = stringResource(Res.string.cta_back)`), whose title is `stringResource(Res.string.post_detail_title)` ("Postingan"), and whose actions are the Edit affordance (when eligible) and the post overflow kebab.
- **(a) The post header.** 12 dp from the screen's edges: the author identity (§ "The post header renders from nav args without a single-post re-fetch"), then the post `content` in 17/24 text, larger than a reply, plus a "Diposting dari {city_name}, {relative_time}" line via `stringResource(Res.string.post_detail_posted_from)`. The line is formatted with `cityName` + the **sentence-form** relative age of `createdAt` per `mobile-design-system` § "Post and notification times render as relative ages" ("Diposting dari Jakarta Selatan, 2 jam lalu"; an empty `cityName` renders `post_detail_posted_from_no_city`, "Diposting 2 jam lalu"). Frame 7 draws an absolute "09.36 · 11 Jun 2026" here; docs/03 fixes `{relative_time}`, and docs win on behavior. This follows `docs/03-UX-Design.md:14` / `docs/02-Product.md:129`, reusing the existing feed-card visual where practical. The line is led by a `locationPin`-tinted pin icon (frame 7's coral meta-line treatment).
- **(b) The attached image** below the content when the route payload carries a non-null `imageUrl`. It is rendered via the async image loader (Coil 3) with an aspect-ratio placeholder and graceful failure (no error chrome), per the docs/02 § 6 delivery rules. It carries a meaningful `contentDescription` via `stringResource` (accessibility alt text, not a literal). When `imageUrl` is null no image element is rendered.
- **(c) A like control** in the post's action row (per the § "Like toggle is optimistic and status-driven" requirement).
- **(d) A replies list** (per the § "Replies list mirrors the shipped snake_case wire" requirement).
- **(e) A reply composer** (per the § "Reply composer posts with a 280-code-point guard" requirement).
- **(f) The loading / empty / error / rate-limit states**, all copy via `stringResource`.

No hardcoded UI string literals SHALL appear in any of the four post-detail UI source files. The screen SHALL render under `NearYouTheme` (light/dark), and as a root-stack overlay SHALL own exactly one `Scaffold`. When `cityName` is the backend's empty-string convention (`""`), the header SHALL render without the city fragment (no crash, no literal `""`).

#### Scenario: Initial render shows the post content and posted-from header

- **WHEN** a test composes `PostDetailScreen` under `NearYouTheme` with a `FakePostDetailFlow` and a route payload carrying `content = "halo"`, `cityName = "Jakarta Selatan"`
- **THEN** the rendered tree contains a node whose text is `"halo"` AND a node whose text matches `stringResource(Res.string.post_detail_posted_from)` formatted with `"Jakarta Selatan"`

#### Scenario: The frame-7 top bar renders a titled back arrow

- **WHEN** the detail surface renders
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_detail_title)` AND the back affordance (test tag `postDetailBack`) carries the `contentDescription` `stringResource(Res.string.cta_back)` AND no node's text is "Tutup"

#### Scenario: Empty city_name is tolerated in the header

- **WHEN** the route payload carries `cityName = ""`
- **THEN** the header renders without the city fragment (no crash, no literal `""`)

#### Scenario: Attached image renders when imageUrl is present, and nothing when absent

- **WHEN** a test composes `PostDetailScreen` once with a route payload carrying a non-null `imageUrl` and once with `imageUrl = null`
- **THEN** the first render contains an async image node below the content AND the second render contains no image element

#### Scenario: No hardcoded UI strings in the post-detail UI sources

- **WHEN** inspecting `PostDetailScreen.kt`, `PostDetailHeader.kt`, `PostDetailReplies.kt` and `PostDetailComposer.kt` under `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/`
- **THEN** every `Text(...)` / placeholder / `contentDescription = ...` call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

#### Scenario: The posted-from line renders the sentence-form relative age

- **GIVEN** a route whose `createdAtIso` is 2 hours and 30 seconds before the device clock's now AND `cityName = "Jakarta Selatan"`
- **WHEN** the detail surface renders
- **THEN** it shows "Diposting dari Jakarta Selatan, 2 jam lalu" AND, for the same route with `cityName = ""`, "Diposting 2 jam lalu"

### Requirement: PostDetailRoute is a payload-carrying, serializable, polymorphic-registered route that excludes PII

The change SHALL introduce a `PostDetailRoute` `NavKey` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt`) — the first payload-carrying route (existing routes are parameterless `data object`s). It SHALL be `@Serializable` AND registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native per `mobile-app-scaffold` § "Back stack uses serializable NavKey routes"). `PostDetailRoute` SHALL carry exactly the non-PII display fields needed to render the post header: `postId: String`, `content: String`, `cityName: String`, `distanceM: Double?` (Nearby-origin only; `null` from Global), `createdAtIso: String`, `likedByViewer: Boolean`, `replyCount: Int`, and — as of `mobile-timeline-card-redesign` — `authorUsername: String = ""` and `authorDisplayName: String = ""` (the author **display** identity; defaulted so a back stack serialized before this change still decodes — an empty value degrades gracefully per § "The post header renders from nav args without a single-post re-fetch") — plus, as of `mobile-inline-post-actions`, `focusReplyComposer: Boolean = false` (the feed reply-shortcut intent; defaulted so payloads serialized before this change still decode, the same compatibility precedent as the identity fields; behavior per § "Reply composer autofocuses on reply-shortcut entry") — plus, as of `image-attached-posts`, `imageUrl: String? = null` (the public, coordinate-independent image delivery URL; defaulted so payloads serialized before this change still decode; not PII) — plus, as of `notification-reply-and-redaction-deep-link`, `focusReplyId: String? = null` (the reply a notification deep-link targets, behavior per § "Post detail scrolls to a focused reply once"; defaulted so payloads serialized before this change still decode; a reply UUID route key in the same class as `postId` — never rendered or logged, not an author identifier) — plus, as of `content-author-premium-badge`, `authorIsPremium: Boolean = false` (the author's Premium display flag, so the header paints with the badge at once; defaulted so payloads serialized before this change still decode; a display fact, not PII) — plus, as of `flat-post-screens`, `likeCount: Int? = null` (the public like count of the card that opened the post; `null` when the opener does not know it; defaulted so payloads serialized before this change still decode). `PostDetailRoute` MUST NOT declare a `latitude` or `longitude` property (raw coordinates MUST NOT enter the serialized back stack — the same PII discipline `AgeGateRoute` applies to the `id_token`) and MUST NOT declare the author UUID.

#### Scenario: PostDetailRoute carries display fields but no coordinates

- **WHEN** inspecting the `PostDetailRoute` declaration in `NavKeys.kt`
- **THEN** it declares `postId`, `content`, `cityName`, `distanceM`, `createdAtIso`, `likedByViewer`, `replyCount`, `authorUsername`, `authorDisplayName`, `focusReplyComposer`, `imageUrl`, `focusReplyId`, `authorIsPremium`, `likeCount` AND declares NO `latitude` / `longitude` (or any raw-coordinate) property AND no author-UUID property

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

#### Scenario: A payload predating likeCount still decodes

- **GIVEN** a serialized `PostDetailRoute` payload that lacks the `likeCount` property (produced before `flat-post-screens`)
- **WHEN** it is decoded via the polymorphic serializer
- **THEN** decoding succeeds with `likeCount = null` (the default), no `SerializationException`

### Requirement: Like toggle is optimistic and status-driven, with count and cap upsell

The like control's initial state SHALL come from the `likedByViewer` route payload. Activating it SHALL flip the state **optimistically** and call `POST /api/v1/posts/{post_id}/like` (when liking) or `DELETE /api/v1/posts/{post_id}/like` (when unliking) via the shipped `HttpClient`:

- Bearer + 401 refresh are owned by the `Auth` plugin and MUST NOT be reimplemented.
- There is NO `X-Session-Id` header; the like endpoints are not session-soft-capped.
- Both verbs return `204 No Content` on the happy path. `DELETE` is a pure no-op that NEVER returns 404.

The toggle, its in-flight guard, the optimistic flip and the revert SHALL be owned by `PostDetailViewModel` (per § "PostDetailViewModel owns all post-detail work with cancel-safe writes").

The repository SHALL map results to a sealed `LikeOutcome`:
- `204` → `Liked` / `Unliked`;
- `429` → `RateLimited(retryAfterSeconds)`;
- `404` → `PostGone`;
- `5xx`/network-IO → `NetworkError`.

On any non-`204`/network failure the optimistic flip SHALL be reverted, restoring the exact pre-tap like count.

The like control SHALL sit in the post's **action row** (mockup frame 7), between two dividers below the header: the upper one inside the header's 12 dp margins, the lower one over the full width. The row SHALL use the shared card's action (`mobile-post-card` § "Action row renders interactive reply, send and like affordances per mockup frame 1"), with the same three fixed places and 14/20 text for the numbers. From left to right:

1. The read-only reply indicator: the reply icon + the live reply count. It is not a button. Its spoken label is `stringResource(Res.string.post_detail_replies_header)` with the count ("9 balasan").
2. The like affordance, in the middle. It shows a `locationPin`-tinted filled heart when liked and a muted outlined heart otherwise, with the like count next to it in the same color. It announces its liked state via `stateDescription`, and the count as part of its label ("Suka, 12 suka"), said once.
3. A share affordance at the right edge (`Res.drawable.ic_send`, `contentDescription = stringResource(Res.string.chat_share_to_chat_action)`) that invokes the same hoisted `onShareToChat(postId)` as the kebab's "Bagikan ke chat" item.

A count of zero, and a like count that is not known, SHALL show no number. Every button of the row SHALL be ≥48dp.

A `RateLimited` like SHALL surface the Free like-cap upsell as the shared `DailyCapUpsellDialog` (`mobile-cap-upsell-dialog`, mockup frame 18) — NOT an inline banner. The body is `stringResource(Res.string.post_detail_likes_cap_upsell)` (`docs/03-UX-Design.md` § Rate Limit Communication), formatted with the dialog's live per-minute countdown derived from `retryAfterSeconds`. The dialog's CTAs:
- "Tutup" / scrim / back / the countdown auto-dismiss SHALL clear the rate-limited state.
- "Aktifkan Premium" SHALL clear it AND invoke the screen's hoisted `onActivatePremium(PaywallEntry.LIKE_CAP)`, which `appEntryProvider` wires to push `PaywallRoute(LIKE_CAP)` onto the root back stack. The screen stays navigation-free.

The like count SHALL start as the `likeCount` of the route payload, so it is there on the first paint. The ViewModel SHALL then fetch it once via `GET /api/v1/posts/{post_id}/likes/count` (`{ "count": <Long> }`) and show the answer, with two limits:

- A failed fetch SHALL keep the number it has; without one, no number is shown and the toggle stays functional.
- An answer that arrives after the viewer pressed like SHALL NOT replace a known number, because it may be older than the tap.

#### Scenario: Optimistic like issues POST and reflects the liked state

- **GIVEN** a `FakePostDetailFlow` whose `toggleLike(currentlyLiked = false)` returns `LikeOutcome.Liked` AND the route payload has `likedByViewer = false`
- **WHEN** the like control is activated
- **THEN** the control immediately reflects the liked state AND `toggleLike` was invoked

#### Scenario: A 429 reverts the optimistic flip and shows the cap dialog

- **GIVEN** the like control is in the not-liked state AND `toggleLike` returns `LikeOutcome.RateLimited(retryAfterSeconds = 3600)`
- **WHEN** the like control is activated
- **THEN** the optimistic flip is reverted to not-liked AND the `DailyCapUpsellDialog` is shown whose body matches `stringResource(Res.string.post_detail_likes_cap_upsell)` formatted with the countdown ("1 j 0 mnt") AND no inline cap banner is rendered

#### Scenario: The like cap CTA opens the paywall as LIKE_CAP

- **GIVEN** the like cap dialog shown on post-detail under the real `appEntryProvider`
- **WHEN** "Aktifkan Premium" is tapped
- **THEN** the dialog is dismissed AND the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.LIKE_CAP)`

#### Scenario: DELETE unlike maps to Unliked

- **GIVEN** a `MockEngine` returning `204` for `DELETE /api/v1/posts/{post_id}/like`
- **WHEN** the repository processes an unlike
- **THEN** the outcome is `LikeOutcome.Unliked` AND no crash occurs (DELETE never yields 404)

#### Scenario: The card's like count is there on the first paint

- **GIVEN** a route payload with `likeCount = 12` AND a count fetch that has not answered yet
- **WHEN** the detail surface renders
- **THEN** the like affordance shows "12" and is announced as "Suka, 12 suka"

#### Scenario: The fetched like count corrects the number

- **GIVEN** a `MockEngine` returning `200 { "count": 42 }` for `GET /api/v1/posts/{post_id}/likes/count` AND a route payload with `likeCount = 12` or without one
- **WHEN** the screen loads
- **THEN** the like affordance shows "42"

#### Scenario: A failed count fetch keeps what is known

- **GIVEN** a count fetch that fails
- **WHEN** the screen loads with `likeCount = 12`, and again with `likeCount = null`
- **THEN** the first shows "12" AND the second shows no number AND the like toggle works in both

#### Scenario: A late count does not undo the tap

- **GIVEN** a route payload with `likeCount = 12`, not liked, AND a count fetch in flight
- **WHEN** the viewer taps like and the fetch then answers 12
- **THEN** the like affordance shows "13"

#### Scenario: The actions stand in the card's order

- **WHEN** the action row renders at 411 dp width
- **THEN** the order from left to right is reply, like, share AND the distance from the reply icon to the like icon equals the distance from the like icon to the share icon

#### Scenario: The inline share affordance opens share-to-chat

- **WHEN** the action row's share affordance is activated
- **THEN** the hoisted `onShareToChat` fires with the route's `postId` (the same action as the kebab's "Bagikan ke chat")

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

The replies SHALL be introduced by a subhead `stringResource(Res.string.post_detail_replies_header)` formatted with the displayed reply count ("N balasan", bold), with a line below it over the full width. Each reply SHALL render as a **flat row** like a post of the feed (mockup frame 7 · "Detail postingan + balasan"): 12 dp padding at the sides, 10 dp at the top, and a 1 dp line (`surfaceContainerHighest`) below it over the full width. It holds:

- A leading shared `LetterAvatar` (rendered only with a wire identity).
- A text column, 10 dp to its right, holding:
  - the shared one-line identity without a handle: the `authorDisplayName` (bold; the `@handle` when the display name is blank), the Premium badge when `authorIsPremium` (§ "Reply rows show the Premium badge next to a Premium author's name"), then the separator and the compact relative age of `created_at`;
  - the reply `content` below it, as wide as the column.
- The overflow kebab in the row's top right corner, where the card has it: a 48 dp target with an 18 dp glyph level with the name.

When the identity fields are null/blank (an older-backend body), the avatar and name SHALL be omitted gracefully (no empty row, no crash — the post header's legacy-payload precedent), and the date + content still render. The reply `author_id` (a UUID) stays NEVER rendered.

States, drawn by the shared list-state kit (`mobile-design-system` § "List states share one centered look") below the subhead:
- a loading state (`stringResource(Res.string.loading)`);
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

#### Scenario: Replies are flat rows without gaps

- **WHEN** two one-line replies render at 411 dp width and text scale 1.0
- **THEN** each row is as wide as the screen AND the second starts where the first one ends AND a row is at most 72 dp high

#### Scenario: Reply row renders the display identity but never the author UUID

- **GIVEN** a reply with `author_id = "11111111-1111-1111-1111-111111111111"`, `author_username = "sinta.mhr"`, `author_display_name = "Sinta Maharani"`
- **WHEN** the reply row renders
- **THEN** the rendered tree contains a node whose text is `"Sinta Maharani"` (the identity line, mockup frame 7) AND NO node whose text contains `"11111111-1111-1111-1111-111111111111"`

#### Scenario: Viewer's own auto-hidden reply is parsed but rendered normally (v1)

- **GIVEN** a reply returned with `is_auto_hidden = true` (the only reachable case: it is the viewer's own reply, per the backend author-bypass)
- **WHEN** the reply row renders
- **THEN** parsing succeeds AND the row renders identically to a live reply (no "under review" badge, no dimming) — the flag is parsed but not surfaced in v1

### Requirement: Reply composer posts with a 280-code-point guard, local append, and cap upsell

The reply composer SHALL render at the bottom of the screen, below a 1 dp line, as a single row (mockup frame 7) holding one **pill** in `surfaceContainerHigh`: at least 48 dp high, 24 dp corner radius, and higher when the text grows, up to five lines. Inside the pill stand:

- **A multiline text field** without an indicator line. Placeholder `stringResource(Res.string.post_detail_reply_placeholder)`. Test tag `postDetailReplyField`.
- **The send icon button** at the right end (`Res.drawable.ic_send_filled`, 48 dp target). This is the "Balas" CTA, labelled via `contentDescription = stringResource(Res.string.cta_reply)`. It SHALL be disabled while content is empty / over-limit / in-flight. It is `primary` when it can send and muted otherwise.

While the draft is non-empty, a live `N/280` counter (`stringResource(Res.string.post_detail_reply_counter)`) SHALL render above the row. It is computed in **Unicode code points** (NOT UTF-16 units) and uses the `error` color when over the limit.

The composer SHALL keep itself above the navigation bar and the IME, directly on top of the keyboard. On Android this requires the activity to declare `android:windowSoftInputMode="adjustResize"`, so the IME insets reach Compose's `imePadding` instead of the system panning the whole window (edge-to-edge guidance; without it the window panned AND the padding applied, leaving a keyboard-tall gap and pushing the top bar off-screen).

**Empty-vs-over-limit is a CLIENT-side concern.** The pre-submit code-point projection disables the CTA, so the client never submits empty or >280 content. There is no server round-trip to distinguish "empty" from "too long", and the backend would not provide one (see below).

While a reply is on its way, the field SHALL NOT take the focus, so nothing can be typed into it: the draft is cleared when the server has the reply, and text typed in between would be lost.

Submitting SHALL call `POST /api/v1/posts/{post_id}/replies` with the body `{ "content": "<text>" }`, issued by `PostDetailViewModel` (cancel-safe per § "PostDetailViewModel owns all post-detail work with cancel-safe writes"). The request DTO declares `content: String` (non-null), **deliberately tightening** the shipped `ReplyCreateRequest(content: String? = null)`. The client always sends a non-null `content`; the wire's nullable+default is backend input-leniency, irrelevant to an outbound-only request DTO.

The repository SHALL map results to a sealed `ReplyPostOutcome`:
- `201` → `Success(reply)`. The returned `ReplyDto` is prepended to the in-memory list AND the displayed reply count is incremented; the list is NOT re-fetched. The composer draft is cleared.
- `429` → `RateLimited(retryAfterSeconds)`.
- `400 invalid_request` → a single `InvalidContent` outcome. The SHIPPED backend emits the **same** `invalid_request` code for both empty and >280 content (`backend/ktor/.../engagement/ReplyRoutes.kt` `respondInvalidRequest`, message-only difference), so the client MUST NOT assume a server empty-vs-too-long distinction. This is a defensive edge given the client guard: it maps to a retryable banner with a logged diagnostic, NOT a crash, NOT a silent no-op.
- `404` → `PostGone`.
- `5xx`/network-IO → `NetworkError`.

Bearer + 401 refresh are owned by the shipped `Auth` plugin.

A `RateLimited` reply SHALL surface the Free reply-cap upsell as the shared `DailyCapUpsellDialog` (`mobile-cap-upsell-dialog`, frame 18) — NOT an inline banner. The body is `stringResource(Res.string.post_detail_reply_cap_upsell)`, formatted with the live countdown. The composer text SHALL be preserved, so the user can send it after the reset or after upgrading. The dialog's CTAs:
- "Tutup" / scrim / back / auto-dismiss SHALL clear the rate-limited state.
- "Aktifkan Premium" SHALL clear it AND invoke `onActivatePremium(PaywallEntry.REPLY_CAP)`, which `appEntryProvider` wires to push `PaywallRoute(REPLY_CAP)`.

Replies can only be written on post-detail, so this is the Free reply cap's sole paywall path.

#### Scenario: 280 code points enabled, 281 over-limit and disabled

- **WHEN** the composer projection is invoked with a 280-code-point string and again with a 281-code-point string (not in-flight)
- **THEN** the 280 case enables the "Balas" CTA with over-limit false AND the 281 case disables it with over-limit true

#### Scenario: Multi-byte emoji counts as one code point

- **GIVEN** a string of 280 non-BMP emoji (one code point, two UTF-16 units each)
- **WHEN** the counter computes the count
- **THEN** the count is 280 (NOT 560) AND the CTA is enabled

#### Scenario: The counter shows only while the draft is non-empty

- **WHEN** the composer renders empty, and again after "halo" is typed
- **THEN** the empty composer shows no `N/280` counter node AND the typed composer shows the node whose text matches `stringResource(Res.string.post_detail_reply_counter)` formatted with `4`

#### Scenario: The send icon stands inside the pill

- **WHEN** the composer renders empty, and again with a text of five lines
- **THEN** the send button lies within the pill's bounds in both AND the pill is 48 dp high in the first and higher in the second

#### Scenario: Nothing can be typed while a reply is being sent

- **GIVEN** a draft "halo" in the focused field
- **WHEN** the user sends it, taps the field before the server answers, and taps it again after the `201`
- **THEN** the field is not focused after the first tap AND it is focused after the second

#### Scenario: The Android activity resizes for the IME

- **WHEN** inspecting `mobile/app/src/androidMain/AndroidManifest.xml`
- **THEN** the `MainActivity` entry declares `android:windowSoftInputMode="adjustResize"`

#### Scenario: 201 appends the new reply locally and bumps the count without re-fetch

- **GIVEN** a `FakePostDetailFlow` whose `postReply(...)` returns `ReplyPostOutcome.Success` with a new `ReplyDto` AND a displayed reply count of `2`
- **WHEN** a reply is submitted successfully via the send action (described "Balas")
- **THEN** the new reply appears in the list AND the displayed reply count becomes `3` AND no `GET /api/v1/posts/{post_id}/replies` re-fetch is issued AND the composer field is empty

#### Scenario: 429 on reply shows the reply-cap dialog and keeps the draft

- **WHEN** a reply "halo" is submitted and `postReply(...)` returns `ReplyPostOutcome.RateLimited(retryAfterSeconds = 3600)`
- **THEN** the `DailyCapUpsellDialog` is shown whose body matches `stringResource(Res.string.post_detail_reply_cap_upsell)` formatted with the countdown AND no inline cap banner is rendered AND the composer field still contains "halo"

#### Scenario: The reply cap CTA opens the paywall as REPLY_CAP

- **GIVEN** the reply cap dialog shown on post-detail under the real `appEntryProvider`
- **WHEN** "Aktifkan Premium" is tapped
- **THEN** the dialog is dismissed AND the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.REPLY_CAP)`

#### Scenario: 400 invalid_request maps to a single InvalidContent outcome (no server empty/too-long split)

- **GIVEN** a `MockEngine` returning `400 {"error":{"code":"invalid_request"}}` (the single code the backend emits for both empty and over-limit content)
- **WHEN** the repository processes the response
- **THEN** the outcome is the single `InvalidContent` (retryable, with a logged diagnostic) — NOT two distinct `ContentEmpty`/`ContentTooLong` server outcomes, and NOT a generic wildcard failure

#### Scenario: Empty/over-limit is gated client-side before any POST

- **GIVEN** the composer projection with empty content, and again with a 281-code-point string
- **THEN** in both cases the "Balas" CTA is disabled (the over-limit flag set for the 281 case) so no `POST /api/v1/posts/{post_id}/replies` is issued — the empty-vs-too-long UX is driven by the client projection, not a server response

### Requirement: By-id post reads never gate the header's first paint

The post-detail surface SHALL be fed by the `single-post-read` capability (`GET /api/v1/posts/{post_id}`; the backend half of GitHub issue [#202](https://github.com/aditrioka/nearyou-id/issues/202), now closed) in exactly the three shipped ways below — the screen's own resume read, the deep-link lookup done before the push, and the search-result lookup done before the push — and none SHALL block the header's first paint — the header is always first built from the `PostDetailRoute` nav args (per § "The post header renders from nav args without a single-post re-fetch"):

- **Resume-time freshness read** (owned by `mobile-post-editing` § "Post-detail reads edit state from a single-post-read refresh"): on each resume the screen fetches the minimal projection via `SinglePostApiClient.fetchPost` to refresh the displayed content and the author's Premium flag, and to resolve `editedAt` / `isAuthor` / `authorUserId`; a non-200 or transport failure degrades silently to the payload (no error state).
- **No-card entry** (owned by `mobile-notifications-list` § "A post-target notification resolves to a PostDetailTarget via the full-projection single-post fetch"): a notification tap into a post — from the in-app list or a push tap, both via the shared notification target resolver — resolves the FULL projection via `SinglePostApiClient.fetchFullPost` BEFORE `PostDetailRoute` is pushed (the screen itself does not call it), so the pushed route still carries every display field and the header renders from it exactly as on a card tap; a resolution failure pushes nothing.
- **Search-result entry** (owned by `mobile-search` § "A result tap opens PostDetailRoute hydrated from the by-id post read"): a search result tap resolves the FULL projection via `SinglePostApiClient.fetchFullPost` BEFORE `PostDetailRoute` is pushed (the screen itself does not call it), so the pushed route carries the real city, like state, like and reply count, image, and author Premium flag, and the header renders from it exactly as on a card tap. Unlike the notification entry, a search hit already carries a renderable payload, so a resolution failure still pushes: the hit's own fields with the documented defaults (`cityName = ""`, `likedByViewer = false`, `likeCount = null`, `replyCount = 0`, `imageUrl = null`). `distanceM` is `null` on both paths.

Replies cursor load-more is **no longer deferred** — it is implemented per the § "Replies list wires cursor load-more via PostDetailViewModel" requirement, which closes the replies half of GitHub issue [#188](https://github.com/aditrioka/nearyou-id/issues/188).

#### Scenario: A failed freshness read keeps the payload header

- **GIVEN** a `PostDetailScreen` composed from a `PostDetailRoute` whose resume-time `GET /api/v1/posts/{id}` returns `404` (or fails at transport)
- **WHEN** the screen renders
- **THEN** the header shows the route payload's content AND no error state is rendered

#### Scenario: A notification deep-link builds the route from the full projection

- **GIVEN** a `post`-target notification whose full-projection `GET /api/v1/posts/{target_id}` returns `200`
- **WHEN** the notification is tapped
- **THEN** the pushed `PostDetailRoute` carries the projection's display fields (content, city, like state, like and reply count, author identity) with `distanceM = null`, and the header renders from that payload

#### Scenario: Replies load-more is not deferred

- **WHEN** the replies list scrolls to its end while the last page carried a `next_cursor`
- **THEN** a `cursor=`-bearing follow-up `GET /replies` request is issued (the replies half of issue [#188](https://github.com/aditrioka/nearyou-id/issues/188) is implemented, not deferred)

#### Scenario: A search-result tap builds the route from the full projection

- **GIVEN** a search hit whose full-projection `GET /api/v1/posts/{post_id}` returns `200`
- **WHEN** the result is tapped
- **THEN** the pushed `PostDetailRoute` carries the projection's display fields (content, city, like state, like and reply count, author identity, image) with `distanceM = null`, and the header renders from that payload

#### Scenario: A failed search-result lookup still opens the detail from the hit

- **GIVEN** a search hit whose full-projection read returns `404` (or fails at transport)
- **WHEN** the result is tapped
- **THEN** a `PostDetailRoute` is pushed carrying the hit's content and author identity with `cityName = ""`, `likedByViewer = false`, `likeCount = null`, `replyCount = 0`, `distanceM = null`, and no image

### Requirement: Post header shows a follow toggle on another author's post

The post header SHALL render a follow toggle after the author identity (mockup frame 7 `.head` · `btn tonal sm`) when, and only when, the single-post freshness read has resolved all of:

- `isAuthor = false` (never on the viewer's own post);
- a non-null `authorUserId`;
- a non-null `followedByViewer` (`single-post-read`).

While the read is in flight, after it degrades to `Unavailable`, or against a backend that omits `followedByViewer`, the toggle SHALL be absent (the graceful absence of the Edit, Block and identity-tap affordances). A post whose author is blocked in either direction never resolves (the read answers the constant `404`), so it never shows the toggle.

The toggle SHALL have exactly two states, using the shipped profile copy: `stringResource(Res.string.profile_follow)` ("Ikuti", a `FilledTonalButton`) when the viewer does not follow the author, and `stringResource(Res.string.profile_unfollow)` ("Mengikuti", an `OutlinedButton`) when they do. There is no pending state: follows are immediate (`follow-system`) and a private profile gates reads only (`private-profile`). The button SHALL be the shared `ui/components/FollowToggle` that the follow-list rows use (34 dp tall at the normal text size and taller with larger text, 16 dp horizontal padding, bold label, the M3 48 dp minimum touch target), separated from the identity by 10 dp. The identity itself stays the profile tap target (§ "Post header identity row opens the author profile"); the toggle is a separate target.

Activating the toggle SHALL:

1. no-op while a previous toggle is in flight (the toggle renders disabled meanwhile);
2. flip the shown state optimistically and claim the in-flight slot synchronously, before any request;
3. call the shipped `ProfileFlow.follow(authorUserId)` (when not following) or `ProfileFlow.unfollow(authorUserId)` (when following) under `withContext(NonCancellable)`, so the write completes even if the screen is popped mid-request (docs/11 § 2.2);
4. settle through the shared `FollowToggleOutcome.settle(previouslyFollowed)` mapping: `Followed` / `Unfollowed` keep the confirmed value; `RateLimited` reverts and surfaces `ProfileMessage.FOLLOW_RATE_LIMITED`; `TargetGone` (the follow-POST constant `404`) reverts and surfaces `ProfileMessage.TARGET_UNAVAILABLE`; `NetworkError` reverts silently.

A surfaced message SHALL render in the screen's snackbar through the shared `ProfileMessage.resource()` mapping and SHALL be a nullable one-shot state field cleared by a callback (no event bus). The resume-time freshness read SHALL NOT overwrite the shown follow state while a toggle is in flight, nor with a value read before the most recent toggle; its other fields apply as before. The `authorUserId` remains a request argument only, never rendered or logged.

#### Scenario: Another author's post shows "Ikuti" once the freshness read resolves

- **GIVEN** a freshness read resolving `isAuthor = false`, `authorUserId = "A"`, `followedByViewer = false`
- **WHEN** the detail surface renders
- **THEN** the header shows a toggle labelled "Ikuti" beside the author identity

#### Scenario: A followed author shows "Mengikuti"

- **GIVEN** a freshness read resolving `isAuthor = false`, `authorUserId = "A"`, `followedByViewer = true`
- **WHEN** the detail surface renders
- **THEN** the header toggle is labelled "Mengikuti"

#### Scenario: The viewer's own post shows no follow toggle

- **GIVEN** a freshness read resolving `isAuthor = true`
- **WHEN** the detail surface renders
- **THEN** no node with text "Ikuti" or "Mengikuti" exists in the header AND no follow request is issued

#### Scenario: No toggle before or without a resolved freshness read

- **GIVEN** a freshness read that degraded to `Unavailable`, OR one that resolved `authorUserId` but no `followedByViewer`
- **WHEN** the detail surface renders
- **THEN** no follow toggle node exists

#### Scenario: Following is optimistic and settles

- **GIVEN** the toggle shows "Ikuti" for author "A"
- **WHEN** the toggle is tapped and `follow("A")` returns `Followed`
- **THEN** the toggle reads "Mengikuti" immediately (before the request completes) and stays "Mengikuti" AND exactly one `follow("A")` was issued

#### Scenario: Unfollowing is optimistic and settles

- **GIVEN** the toggle shows "Mengikuti" for author "A"
- **WHEN** the toggle is tapped and `unfollow("A")` returns `Unfollowed`
- **THEN** the toggle reads "Ikuti" AND exactly one `unfollow("A")` was issued

#### Scenario: A failed follow reverts

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `NetworkError`
- **THEN** the toggle reads "Ikuti" again AND no message is shown

#### Scenario: A rate-limited follow reverts with the rate-limit message

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `RateLimited`
- **THEN** the toggle reads "Ikuti" again AND a snackbar shows `stringResource(Res.string.profile_follow_rate_limited)`

#### Scenario: A gone target reverts with the neutral unavailable message

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `TargetGone`
- **THEN** the toggle reads "Ikuti" again AND a snackbar shows `stringResource(Res.string.profile_action_user_unavailable)`

#### Scenario: A second tap while in flight is ignored

- **GIVEN** a follow request in flight
- **WHEN** the toggle is activated again
- **THEN** no second follow / unfollow request is issued

#### Scenario: The follow write survives a pop

- **GIVEN** a follow request in flight
- **WHEN** the post-detail entry is popped (its `ViewModelStore` cleared) before the request returns
- **THEN** the follow request still runs to completion

#### Scenario: A resume read does not clobber a newer toggle

- **GIVEN** a freshness read that started while `followedByViewer = false`, then a tap that settled on `Followed`
- **WHEN** that read returns `followedByViewer = false`
- **THEN** the toggle still reads "Mengikuti" AND the read's content / `editedAt` are applied

#### Scenario: A read that started during the write does not undo the settled toggle

- **GIVEN** a follow tap whose request is in flight AND a freshness read that starts before the request settles
- **WHEN** the request settles on `Followed` AND the read then returns `followedByViewer = false`
- **THEN** the toggle still reads "Mengikuti"

### Requirement: Reply composer leads with the viewer's own avatar

The reply composer row SHALL lead with the signed-in viewer's own `LetterAvatar` (mockup frame 7 `.chatinput` · `avatar sm`: 32 dp, then the row's 8 dp gap before the pill), rendered with the viewer's `displayName` (initials) and `username` (tone): the same shared component and initials fallback as every other identity. The avatar is decorative: it SHALL expose no announced semantics content (it keeps a test tag only).

The identity SHALL come from an app-wide `SelfProfileCache` (a Koin single, docs/11 § 2.3 app-wide fact):

- Every profile read that returns the viewer's own profile (`ProfileRepository.loadProfile` with `isSelf = true`) SHALL write the cache through.
- `PostDetailViewModel` SHALL resolve the self user id, then use the cached identity for that id. Only when the cache has no identity for that id SHALL it issue ONE `ProfileFlow.loadProfile(selfUserId)`, which fills the cache. A failed read, or one that does not return the self profile, SHALL leave the avatar absent without error chrome.
- The cache SHALL return an identity only for the user id it was written for, so a different signed-in account never sees a previous account's identity.
- `PostDetailViewModel` SHALL observe the cache (its `StateFlow`), so an identity changed elsewhere in the session shows on an open detail without a new read. The cached identity, when it matches the self id, takes precedence over the one-off read's result.

When no identity is known (the self id is null, the read failed), the composer SHALL render without the avatar, with its field and send action unchanged.

#### Scenario: The composer shows the cached self avatar without a request

- **GIVEN** the cache holds the identity of self user "S" (`displayName = "Arya Nugraha"`, `username = "arya"`) AND the session's self id is "S"
- **WHEN** the detail surface renders
- **THEN** the composer leads with a letter avatar reading "AN" AND no `GET /api/v1/users/S` is issued

#### Scenario: A cache miss loads the self profile once and fills the cache

- **GIVEN** an empty cache AND a self profile read for "S" that returns the self profile
- **WHEN** the detail surface renders
- **THEN** exactly one self profile read is issued AND the composer shows the self avatar AND the cache now holds "S"'s identity

#### Scenario: A failed self read leaves the composer without an avatar

- **GIVEN** an empty cache AND a self profile read that returns `NetworkError`
- **WHEN** the detail surface renders
- **THEN** the composer renders its field and send action with no avatar node

#### Scenario: Another account never sees the previous identity

- **GIVEN** the cache holds the identity of user "S1" AND the session's self id is now "S2"
- **WHEN** the detail surface resolves its self identity
- **THEN** it does not use "S1"'s identity (it reads "S2"'s profile instead)

#### Scenario: A self profile read writes the cache through

- **WHEN** `ProfileRepository.loadProfile` returns a profile with `isSelf = true`
- **THEN** the cache holds that profile's `userId`, `username` and `displayName` AND a profile with `isSelf = false` leaves the cache unchanged

#### Scenario: An identity changed elsewhere shows without a new read

- **GIVEN** a detail surface showing the self avatar for "Arya Nugraha"
- **WHEN** a self profile read elsewhere writes "Budi Santoso" into the cache
- **THEN** the composer avatar reads "BS" with no extra request

#### Scenario: A failed self read is not repeated within one open

- **GIVEN** an empty cache AND a self profile read that is still in flight
- **WHEN** other detail state changes meanwhile (replies, the freshness read) AND the read then fails
- **THEN** exactly one self profile read was issued for this open

### Requirement: Reply rows show the Premium badge next to a Premium author's name

The client `ReplyDto` SHALL decode `@SerialName("author_is_premium") authorIsPremium: Boolean = false`, so a body from an older backend still decodes. When it is `true` and the row shows an identity, the row SHALL render the shared `PremiumBadgeIcon` between the author's name and the `·` separator. The name SHALL end in an ellipsis before the badge or the time is pushed out. The name's colour SHALL stay `onSurface`. The badge is part of the row's existing profile tap target and adds none of its own.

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

### Requirement: Post-detail ViewModel, delete, and restyle are covered by tests

The change SHALL ship:

1. `PostDetailViewModelTest` (commonTest) rewritten onto the single `uiState` (a background collector). It covers:
   - every previously-asserted VM behaviour;
   - the cancel-safety scenarios: reply, like and delete each complete after the `ViewModelStore` is cleared mid-flight;
   - the reply and like double-submit guards;
   - the like optimistic flip + exact-count revert, and the reply `replyPosted` one-shot;
   - own-reply delete: the optimistic removal + decrement, the keep on `Deleted`, the positional restore + count restore + failure message on `NetworkError`, the no-duplicate restore after a re-list, a no-op for a non-own reply, a null self id keeping both gates closed, and dismiss-without-request;
   - `onBlockPostClicked()` as a no-op without an `authorUserId` or on an own post.
2. `PostDetailUiStateTest` coverage of `ReplyUi.isOwn` (own / other / null self id).
3. `PostDetailApiTest` MockEngine coverage of the DELETE → `ReplyDeleteOutcome` mapping.
4. `PostDetailScreenTest` (Robolectric) coverage of:
   - the delete item present on the own reply and absent on another's;
   - dialog confirm → row removed + count decremented;
   - dialog cancel → no request;
   - a failed delete → row restored + failure snackbar;
   - the frame-7 chrome nodes (title "Postingan", the back arrow's "Kembali" description, the "N balasan" subhead, the like count in the like action's label, the send action described "Balas");
   - every pre-existing screen scenario migrated to the new selectors.
5. `PostDetailSourceGuardTest` scanning all four post-detail UI files (concatenated) for:
   - the no-literal guard and the existing `stringResource` presence checks;
   - the no-composition-launch guard, including the injected-dependency call pattern.

   It also scans `PostDetailViewModel.kt` for the single public `StateFlow` and no event bus, and adds it to the no-`println` / no-logging scan.
6. `PostDetailFlowIosTest` kept green under `:mobile:app:iosSimulatorArm64Test`. Only its selectors may change to follow the restyle; its scenarios are unchanged.

#### Scenario: The new and migrated tests pass in every gate

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- **THEN** the post-detail VM, projection, API, screen, source-guard and iOS flow tests are discovered and pass, AND `PostDetailScreenTest` stays in the Release-variant `*ScreenTest` exclude
