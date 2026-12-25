## MODIFIED Requirements

### Requirement: The post header renders from nav args without a single-post re-fetch

`PostDetailScreen` SHALL render the post header's first paint SOLELY from the `PostDetailRoute` payload. It SHALL NOT issue any single-post by-id GET **to source the initial header render**. A `GET /api/v1/posts/{post_id}` by-id endpoint exists as of the `single-post-read` capability, but the card-tap path deliberately does NOT block the first paint on it, because the nav-arg payload is already in hand.

The screen's outbound requests are:

- the like (`/like`) and reply (`/replies`) sub-resources, including the own-reply `DELETE /replies/{reply_id}`;
- the resume-time single-post **freshness read** (`mobile-post-editing`). It refreshes the displayed content and the author's Premium flag (§ "The post header shows the Premium badge next to a Premium author's name"), brings the like state, both counts and the image (§ "The freshness read brings the like state, the counts and the image") and a missing city (§ "The freshness read brings a missing city"), and resolves `editedAt` / `isAuthor` / `authorUserId` / `followedByViewer`. It is issued by `PostDetailViewModel`, and a failure degrades silently to the payload;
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
- **THEN** the header paints from the route payload without waiting on any single-post GET; the captured post-scoped requests are limited to `/like`, `/replies`, and the resume-time freshness read `GET /api/v1/posts/{id}` (`mobile-post-editing`) — the follow toggle and the self-identity read are not post-scoped and do not delay the header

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

The like count SHALL start as the `likeCount` of the route payload, so it is there on the first paint. After that only the freshness read brings it (§ "The freshness read brings the like state, the counts and the image"). The screen SHALL NOT ask for the count in a request of its own (`GET /api/v1/posts/{post_id}/likes/count`), because the freshness read already carries the same number, together with the like state it belongs to. Without a known number no number is shown, and the toggle stays functional.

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

- **GIVEN** a route payload with `likeCount = 12` AND a freshness read that has not answered yet
- **WHEN** the detail surface renders
- **THEN** the like affordance shows "12" and is announced as "Suka, 12 suka"

#### Scenario: The like count needs no request of its own

- **GIVEN** a `MockEngine` that captures every request
- **WHEN** the screen loads, with and without a `likeCount` in the route payload
- **THEN** no request goes to `/api/v1/posts/{post_id}/likes/count`

#### Scenario: The like works without a known count

- **GIVEN** a freshness read that fails
- **WHEN** the screen loads with `likeCount = 12`, and again with `likeCount = null`
- **THEN** the first shows "12" AND the second shows no number AND the like toggle works in both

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

### Requirement: Test coverage for the screen, projection, wire, and iOS flow

The change SHALL ship: (1) a Robolectric `PostDetailScreenTest` (`mobile/app/src/androidUnitTest/...`) covering the header render (no PII / no coordinates), the replies list states, the like toggle (optimistic + 429 upsell + count), and the reply composer (counter, 280-disable, 201 local-append, 429 upsell, error banners) via a `FakePostDetailFlow` — ADDED to the `mobile/app/build.gradle.kts` Release-variant `*ScreenTest` test-exclude list (the `ui-test-manifest` host activity is debug-only); (2) commonTest tests for the pure `PostDetailUiState` projection, the reply code-point counter, and the `PostDetailRoute` serialized round-trip; (3) MockEngine-backed ApiClient/Repository tests verifying the like POST/DELETE→204 mapping, the reply POST `201`→`ReplyDto` parse against the shipped snake_case wire, the camelCase `nextCursor` negative-guard, the replies-list parse + retained-not-consumed cursor, and each status→outcome; (4) an iosTest flow test mirroring `NearbyTimelineFlowIosTest`.

#### Scenario: Test classes exist and are discoverable

- **WHEN** running `./gradlew :mobile:app:testDevDebugUnitTest`
- **THEN** `PostDetailScreenTest`, the `PostDetailUiState` projection test, the `PostDetailRoute` round-trip test, and the ApiClient/Repository MockEngine tests are discovered AND each documented state / mapping corresponds to at least one `@Test`

#### Scenario: Screen test is excluded from the Release variant

- **WHEN** inspecting `mobile/app/build.gradle.kts`
- **THEN** the Release-variant `tasks.withType<Test>()` exclude block lists `**/PostDetailScreenTest*` alongside the existing `*ScreenTest` exclusions, and `:mobile:app:testDevReleaseUnitTest` passes

### Requirement: Every fetch outcome maps to exactly one sealed member with no generic fallthrough

Each post-detail operation SHALL map every HTTP status + transport-failure type to exactly one member of its sealed outcome type. The operations are: like toggle, reply post, replies list, and — as of `post-detail-vm-reply-delete-restyle` — own-reply delete. The mapping is keyed on the HTTP **status code** (and the parsed `error.code` only where the backend distinguishes by code), with no generic "load failed" / "submit failed" wildcard branch.

The reply delete maps `204` → `ReplyDeleteOutcome.Deleted` and every other status + transport failure → the single retryable `ReplyDeleteOutcome.NetworkError`. The backend route never emits `403` / `404` / `429` by contract (`post-replies` § "DELETE replies — author-only soft-delete, idempotent 204"; § "DELETE … is NOT rate-limited"), so no member is invented for them.

HTTP `401` SHALL be delegated to the shipped `Auth` `refreshTokens` (terminal 401 → `SessionInvalidator` → `SignInScreen`) and MUST NOT be mapped here. `CancellationException` MUST be rethrown, never mapped to `NetworkError`.

#### Scenario: Each operation enumerates its statuses with no wildcard

- **WHEN** inspecting the repository's result mapping for the like, reply-post, replies-list, and reply-delete operations
- **THEN** each maps its happy status (`204`/`201`/`200`/`204`) and its failure statuses to exactly one sealed member with NO `else`/wildcard emitting a generic copy (the like / reply-post operations map `429`, `404`, and `5xx`/IO distinctly; the delete maps every non-`204` to its single retryable member, per the backend contract); `401` is delegated to the `Auth` plugin (not mapped)

#### Scenario: CancellationException is rethrown

- **GIVEN** an in-flight operation whose coroutine is cancelled (the HTTP call throws `CancellationException`)
- **WHEN** the client's catch handling runs
- **THEN** the `CancellationException` is rethrown (structured concurrency unwinds) and is NOT mapped to `NetworkError`

### Requirement: PostDetailViewModel owns all post-detail work with cancel-safe writes

Every post-detail network operation SHALL be launched by `PostDetailViewModel` (`viewModelScope`). This covers the like toggle, the reply POST, the own-reply DELETE, the resume-time single-post freshness read, the session self-id read (`SelfUserIdProvider`), the replies first page, the replies load-more, report submission, block submission and the own-post DELETE (`mobile-post-deletion`). `PostDetailScreen` and its split-out composable files SHALL NOT launch any of them from a composition scope: no `rememberCoroutineScope()`-launched repository call, and no `LaunchedEffect` whose body calls a repository / flow.

One exception remains: the `mobile-post-editing` "Riwayat edit" overlay (`EditHistorySheet.kt`, its own file and capability) still loads the edit history from its own composition. Moving it into a ViewModel is tracked by [#576](https://github.com/aditrioka/nearyou-id/issues/576).

The screen MAY forward lifecycle triggers to the VM. Its `LifecycleEventEffect(ON_RESUME)` calls `viewModel.refreshPost()` (docs/11 §2.3 "silent re-read in the screen's VM").

The in-flight guards SHALL be VM state (`likeInFlight`, `replyInFlight`, the post-delete guard), claimed synchronously before the launch so a same-frame double tap cannot double-submit.

The VM SHALL expose exactly ONE `uiState: StateFlow<PostDetailUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)`, collected with `collectAsStateWithLifecycle()`. It SHALL NOT expose any other public `StateFlow`. One-shot events SHALL be nullable / boolean `uiState` fields cleared through `onXxxShown()` callbacks, never a `Channel` / `SharedFlow`. These are: the report / block / delete result messages, the post-block pop-back, the post-delete failure message, the post-deleted pop-back, and the reply-posted draft clear.

The network leg of every **write** (like toggle, reply POST, reply DELETE, report submission, block submission, post DELETE) SHALL run under `NonCancellable`. Once issued, a write SHALL complete even if the post-detail entry is popped and the VM cleared mid-flight. Reads SHALL remain cancellable.

The reply draft text SHALL remain composable-held saveable UI state. On a `201` the VM SHALL raise a one-shot `replyPosted` flag, and the screen clears the draft and acknowledges it.

#### Scenario: A reply POST completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` whose `PostDetailFlow.postReply` suspends on a gate
- **WHEN** a reply is submitted, the ViewModel is cleared (its `ViewModelStore` cleared, cancelling `viewModelScope`), and the gate is then released
- **THEN** the `postReply` call runs to completion (it is NOT cancelled)

#### Scenario: A like toggle completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` whose `toggleLike` suspends on a gate
- **WHEN** the like is toggled, the ViewModel is cleared, and the gate is released
- **THEN** the `toggleLike` call runs to completion (it is NOT cancelled)

#### Scenario: An own-reply DELETE completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` whose `deleteReply` suspends on a gate AND the viewer's own reply loaded
- **WHEN** the delete is confirmed, the ViewModel is cleared, and the gate is released
- **THEN** the `deleteReply` call runs to completion (it is NOT cancelled)

#### Scenario: A post DELETE completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` for the viewer's own post whose `PostDeleteRepository.delete` suspends on a gate
- **WHEN** the post delete is confirmed, the ViewModel is cleared, and the gate is released
- **THEN** the `delete` call runs to completion (it is NOT cancelled)

#### Scenario: A double submit issues one reply POST

- **GIVEN** a reply submission in flight
- **WHEN** `onSubmitReply` is invoked a second time before the first resolves
- **THEN** exactly one `postReply` call is issued

#### Scenario: The screen launches no repository work from composition

- **WHEN** inspecting the post-detail UI source files (`PostDetailScreen.kt`, `PostDetailHeader.kt`, `PostDetailReplies.kt`, `PostDetailComposer.kt`) with comments stripped
- **THEN** none contains `rememberCoroutineScope`; none references `PostDetailFlow`, `PostEditFlow`, `SelfUserIdProvider`, `ReportSubmitter`, `BlockSubmitter` or `PostDeleteRepository` outside the injections that construct the ViewModel in `PostDetailScreen`; AND none calls a member of those injected dependencies (no `flow.…(`, `editFlow.…(`, `selfUserIdProvider.…(`, `reportSubmitter.…(`, `blockSubmitter.…(`, `postDeleteRepository.…(`)

#### Scenario: The ViewModel exposes one state stream and no event bus

- **WHEN** inspecting `PostDetailViewModel.kt` with comments stripped
- **THEN** exactly one public `StateFlow` property (`uiState`) is declared AND no `Channel` / `SharedFlow` is used

#### Scenario: A 201 clears the draft through a one-shot

- **GIVEN** the composer holds "halo" AND `postReply` returns `Success`
- **WHEN** the reply is submitted
- **THEN** the composer field becomes empty AND `uiState.replyPosted` is cleared after the screen acknowledges it

## ADDED Requirements

### Requirement: The freshness read brings a missing city

A search result whose by-id read failed (`mobile-search`) opens without a city (`cityName = ""`). When the freshness read answers with a `city_name` that is not empty, the header SHALL show it ("dari <kota>"), without a further request. A failed read, and an answer without a city, SHALL keep the city that is shown.

#### Scenario: A post opened without its city gets it from the read

- **GIVEN** a route payload with `cityName = ""`
- **WHEN** the freshness read answers with the city "Bandung"
- **THEN** the header shows "dari Bandung"

#### Scenario: A known city stays

- **GIVEN** a detail that shows the city "Bandung"
- **WHEN** the freshness read fails, or answers without a city or with an empty one
- **THEN** the header still shows "Bandung"
