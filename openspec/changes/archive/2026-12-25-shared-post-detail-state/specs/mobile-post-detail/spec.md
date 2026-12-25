## ADDED Requirements

### Requirement: The freshness read brings the like state, the counts and the image

Two entries do not know the state of the post they open: a shared-post card in a chat (`mobile-chat-embedded-posts`) and a search result whose by-id read failed (`mobile-search`). They open with defaults: not liked, no like count, `replyCount = 0`, no image. The resume-time freshness read SHALL replace these values from its one answer (`liked_by_viewer`, `like_count`, `reply_count`, `imageUrl`), for every entry and without a further request:

- **Like state.** The read's state SHALL be shown only when the route payload brought no `likeCount`, which means that the entry does not know the like state, AND the viewer has not pressed like here. A press that failed does not count. In every other case the shown state SHALL stay, because a like pressed on a feed card may still be on its way to the server.
- **Like count.** The read's count SHALL be shown, changed by one when the shown like state differs from the read's own. So the heart and the number always belong together, whether the answer was made before or after a tap.
- **Reply count.** The read's count SHALL be shown, unless a reply or a reply delete of the viewer was on its way at any time while the read ran. Then the shown number SHALL stay until the next read.
- **Image.** The read's image SHALL be shown. An answer without one SHALL keep the image that is shown.

A failed read, and a key that an older server does not send, SHALL keep the current value. Neither SHALL show an error.

#### Scenario: A post opened without its state gets it from the read

- **GIVEN** a route payload with `likedByViewer = false`, `likeCount = null`, `replyCount = 0` and `imageUrl = null`
- **WHEN** the freshness read answers liked, 13 likes, 3 replies and an image
- **THEN** the detail shows a filled heart with "13", "3 balasan" and the image

#### Scenario: A tap on the default heart does not raise the number

- **GIVEN** the same payload, for a post the viewer already likes, with 13 likes on the server
- **WHEN** the viewer taps the empty heart before the read has answered, AND the read then answers liked and 13
- **THEN** the heart is filled AND the number is 13

#### Scenario: A late answer does not undo a like or an unlike

- **GIVEN** a read that started before the viewer's tap and answers after it, with the state before the tap
- **WHEN** the viewer likes a post with 12 likes, or unlikes a liked post with 13 likes
- **THEN** the first shows a filled heart with 13 AND the second an empty heart with 12

#### Scenario: A like from the feed card is not undone

- **GIVEN** a route payload from a feed card with `likedByViewer = true` and `likeCount = 13`, whose like has not reached the server
- **WHEN** the freshness read answers not liked and 12
- **THEN** the detail still shows a filled heart with 13

#### Scenario: A failed tap leaves the state to the next read

- **GIVEN** a post opened without a like count whose like request failed, so the heart is empty again
- **WHEN** the next freshness read answers liked and 13
- **THEN** the heart is filled AND the number is 13

#### Scenario: A late answer does not undo a reply or a reply delete

- **GIVEN** a detail that shows 2 replies, and a freshness read in flight that will answer 2
- **WHEN** the viewer's reply is sent, or their own reply is deleted, before the read answers
- **THEN** the detail shows 3, or 1 AND the next freshness read shows the server's count

#### Scenario: A read that starts during a reply does not count it twice

- **GIVEN** a detail that shows 2 replies, and the viewer's reply on its way
- **WHEN** a freshness read starts and answers 3, with the new reply, AND the reply is then confirmed
- **THEN** the detail shows 3

#### Scenario: A failed or older answer changes nothing

- **GIVEN** a detail that shows a filled heart with 13, 3 replies and an image
- **WHEN** the freshness read fails, or answers without these four keys
- **THEN** the detail still shows them AND no error state is rendered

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
- **(b) The attached image** below the content when the post has one: the `imageUrl` of the route payload, then the one of the freshness read (§ "The freshness read brings the like state, the counts and the image"). It is rendered via the async image loader (Coil 3) with an aspect-ratio placeholder and graceful failure (no error chrome), per the docs/02 § 6 delivery rules. It carries a meaningful `contentDescription` via `stringResource` (accessibility alt text, not a literal). When neither has an `imageUrl`, no image element is rendered.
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

### Requirement: The post header renders from nav args without a single-post re-fetch

`PostDetailScreen` SHALL render the post header's first paint SOLELY from the `PostDetailRoute` payload. It SHALL NOT issue any single-post by-id GET **to source the initial header render**. A `GET /api/v1/posts/{post_id}` by-id endpoint exists as of the `single-post-read` capability, but the card-tap path deliberately does NOT block the first paint on it, because the nav-arg payload is already in hand.

The screen's outbound requests are:

- the like (`/like`, `/likes/count`) and reply (`/replies`) sub-resources, including the own-reply `DELETE /replies/{reply_id}`;
- the resume-time single-post **freshness read** (`mobile-post-editing`). It refreshes the displayed content and the author's Premium flag (§ "The post header shows the Premium badge next to a Premium author's name"), brings the like state, both counts and the image (§ "The freshness read brings the like state, the counts and the image"), and resolves `editedAt` / `isAuthor` / `authorUserId` / `followedByViewer`. It is issued by `PostDetailViewModel`, and a failure degrades silently to the payload;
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

### Requirement: Like toggle is optimistic and status-driven, with count and cap upsell

The like control's initial state SHALL come from the `likedByViewer` route payload; § "The freshness read brings the like state, the counts and the image" says when the server's state replaces it. Activating it SHALL flip the state **optimistically** and call `POST /api/v1/posts/{post_id}/like` (when liking) or `DELETE /api/v1/posts/{post_id}/like` (when unliking) via the shipped `HttpClient`:

- Bearer + 401 refresh are owned by the `Auth` plugin and MUST NOT be reimplemented.
- There is NO `X-Session-Id` header; the like endpoints are not session-soft-capped.
- Both verbs return `204 No Content` on the happy path. `DELETE` is a pure no-op that NEVER returns 404.

The toggle, its in-flight guard, the optimistic flip and the revert SHALL be owned by `PostDetailViewModel` (per § "PostDetailViewModel owns all post-detail work with cancel-safe writes").

The repository SHALL map results to a sealed `LikeOutcome`:
- `204` → `Liked` / `Unliked`;
- `429` → `RateLimited(retryAfterSeconds)`;
- `404` → `PostGone`;
- `5xx`/network-IO → `NetworkError`.

On any non-`204`/network failure the optimistic flip SHALL be reverted, restoring the pre-tap like state and the like count that belongs to it.

The like control SHALL sit in the post's **action row** (mockup frame 7), between two dividers below the header: the upper one inside the header's 12 dp margins, the lower one over the full width. The row SHALL use the shared card's action (`mobile-post-card` § "Action row renders interactive reply, send and like affordances per mockup frame 1"), with the same three fixed places and 14/20 text for the numbers. From left to right:

1. The read-only reply indicator: the reply icon + the live reply count. It is not a button. Its spoken label is `stringResource(Res.string.post_detail_replies_header)` with the count ("9 balasan").
2. The like affordance, in the middle. It shows a `locationPin`-tinted filled heart when liked and a muted outlined heart otherwise, with the like count next to it in the same color. It announces its liked state via `stateDescription`, and the count as part of its label ("Suka, 12 suka"), said once.
3. A share affordance at the right edge (`Res.drawable.ic_send`, `contentDescription = stringResource(Res.string.chat_share_to_chat_action)`) that invokes the same hoisted `onShareToChat(postId)` as the kebab's "Bagikan ke chat" item.

A count of zero, and a like count that is not known, SHALL show no number. Every button of the row SHALL be ≥48dp.

A `RateLimited` like SHALL surface the Free like-cap upsell as the shared `DailyCapUpsellDialog` (`mobile-cap-upsell-dialog`, mockup frame 18) — NOT an inline banner. The body is `stringResource(Res.string.post_detail_likes_cap_upsell)` (`docs/03-UX-Design.md` § Rate Limit Communication), formatted with the dialog's live per-minute countdown derived from `retryAfterSeconds`. The dialog's CTAs:
- "Tutup" / scrim / back / the countdown auto-dismiss SHALL clear the rate-limited state.
- "Aktifkan Premium" SHALL clear it AND invoke the screen's hoisted `onActivatePremium(PaywallEntry.LIKE_CAP)`, which `appEntryProvider` wires to push `PaywallRoute(LIKE_CAP)` onto the root back stack. The screen stays navigation-free.

The like count SHALL start as the `likeCount` of the route payload, so it is there on the first paint. The ViewModel SHALL also fetch it once via `GET /api/v1/posts/{post_id}/likes/count` (`{ "count": <Long> }`), with two limits:

- The answer SHALL be shown only while no number is known and the viewer has not pressed like. It comes without a like state, so it may be older than the viewer's like. A known number is corrected by the freshness read (§ "The freshness read brings the like state, the counts and the image").
- A failed fetch SHALL keep the number it has; without one, no number is shown and the toggle stays functional.

A flip SHALL change the number by one, and the revert of a failed toggle SHALL change it back, also when a count arrived in between.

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

#### Scenario: The fetched like count fills in a missing number

- **GIVEN** a `MockEngine` returning `200 { "count": 42 }` for `GET /api/v1/posts/{post_id}/likes/count`
- **WHEN** the screen loads without a `likeCount` in the route payload, and again with `likeCount = 12`
- **THEN** the like affordance shows "42" in the first AND "12" in the second, until the freshness read answers

#### Scenario: A failed count fetch keeps what is known

- **GIVEN** a count fetch that fails
- **WHEN** the screen loads with `likeCount = 12`, and again with `likeCount = null`
- **THEN** the first shows "12" AND the second shows no number AND the like toggle works in both

#### Scenario: A late count does not undo the tap

- **GIVEN** a route payload with `likeCount = 12`, not liked, AND a count fetch in flight
- **WHEN** the viewer taps like and the fetch then answers 12
- **THEN** the like affordance shows "13"

#### Scenario: A count that arrives during a failing tap leaves the right number

- **GIVEN** a post opened without a like count, with 12 likes on the server and none from the viewer
- **WHEN** the viewer taps like, the freshness read answers not liked and 12, AND the like then fails
- **THEN** the heart is empty AND the number is 12

#### Scenario: The actions stand in the card's order

- **WHEN** the action row renders at 411 dp width
- **THEN** the order from left to right is reply, like, share AND the distance from the reply icon to the like icon equals the distance from the like icon to the share icon

#### Scenario: The inline share affordance opens share-to-chat

- **WHEN** the action row's share affordance is activated
- **THEN** the hoisted `onShareToChat` fires with the route's `postId` (the same action as the kebab's "Bagikan ke chat")

### Requirement: By-id post reads never gate the header's first paint

The post-detail surface SHALL be fed by the `single-post-read` capability (`GET /api/v1/posts/{post_id}`; the backend half of GitHub issue [#202](https://github.com/aditrioka/nearyou-id/issues/202), now closed) in exactly the three shipped ways below — the screen's own resume read, the deep-link lookup done before the push, and the search-result lookup done before the push — and none SHALL block the header's first paint — the header is always first built from the `PostDetailRoute` nav args (per § "The post header renders from nav args without a single-post re-fetch"):

- **Resume-time freshness read** (owned by `mobile-post-editing` § "Post-detail reads edit state from a single-post-read refresh"): on each resume the screen fetches the minimal projection via `SinglePostApiClient.fetchPost` to refresh the displayed content and the author's Premium flag, to bring the like state, both counts and the image (§ "The freshness read brings the like state, the counts and the image"), and to resolve `editedAt` / `isAuthor` / `authorUserId`; a non-200 or transport failure degrades silently to the payload (no error state).
- **No-card entry** (owned by `mobile-notifications-list` § "A post-target notification resolves to a PostDetailTarget via the full-projection single-post fetch"): a notification tap into a post — from the in-app list or a push tap, both via the shared notification target resolver — resolves the FULL projection via `SinglePostApiClient.fetchFullPost` BEFORE `PostDetailRoute` is pushed (the screen itself does not call it), so the pushed route still carries every display field and the header renders from it exactly as on a card tap; a resolution failure pushes nothing.
- **Search-result entry** (owned by `mobile-search` § "A result tap opens PostDetailRoute hydrated from the by-id post read"): a search result tap resolves the FULL projection via `SinglePostApiClient.fetchFullPost` BEFORE `PostDetailRoute` is pushed (the screen itself does not call it), so the pushed route carries the real city, like state, like and reply count, image, and author Premium flag, and the header renders from it exactly as on a card tap. Unlike the notification entry, a search hit already carries a renderable payload, so a resolution failure still pushes: the hit's own fields with the documented defaults (`cityName = ""`, `likedByViewer = false`, `likeCount = null`, `replyCount = 0`, `imageUrl = null`), which the freshness read then replaces. `distanceM` is `null` on both paths.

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
