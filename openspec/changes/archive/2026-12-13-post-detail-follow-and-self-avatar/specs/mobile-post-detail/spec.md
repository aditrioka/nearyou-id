## MODIFIED Requirements

### Requirement: The post header renders from nav args without a single-post re-fetch

`PostDetailScreen` SHALL render the post header SOLELY from the `PostDetailRoute` payload. It SHALL NOT issue any single-post by-id GET **to source the initial header render**. A `GET /api/v1/posts/{post_id}` by-id endpoint exists as of the `single-post-read` capability, but the card-tap path deliberately does NOT block the first paint on it, because the nav-arg payload is already in hand.

The screen's outbound requests are:

- the like (`/like`, `/likes/count`) and reply (`/replies`) sub-resources, including the own-reply `DELETE /replies/{reply_id}`;
- the resume-time single-post **freshness read** (`mobile-post-editing`). It refreshes the displayed content and resolves `editedAt` / `isAuthor` / `authorUserId` / `followedByViewer`. It is issued by `PostDetailViewModel`, and a failure degrades silently to the payload;
- the header follow toggle's `POST` / `DELETE /api/v1/follows/{authorUserId}`, issued only on a tap (§ "Post header shows a follow toggle on another author's post");
- at most one self-identity read, `GET /api/v1/users/{selfUserId}`, issued only when the session's self-identity cache has no entry for the signed-in user (§ "Reply composer leads with the viewer's own avatar").

As of `mobile-timeline-card-redesign` the header SHALL render the author **display identity** from the payload:

- The letter avatar, then `authorDisplayName`, then the `authorUsername` handle.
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

### Requirement: Frame-7 elements outside the restyle are deferred

Post-detail SHALL NOT yet render two elements of mockup frame 7 (`dev/mockups/nearyou-screens-mockup.html` · "Detail postingan + balasan"). Each is tracked for a follow-up change that will MODIFY this requirement:

- **(b) Per-reply likes** (tracked: [#570](https://github.com/aditrioka/nearyou-id/issues/570)). Each reply row will show a heart + like count, backed by a future reply-likes capability.
- **(d) The Premium badge + name treatment on a reply author** (tracked: [#575](https://github.com/aditrioka/nearyou-id/issues/575)). A Premium author's identity will show the `workspace_premium` badge and the tinted name, once the reply wire carries an author-premium display flag.

Until then, post-detail SHALL render neither. Items (a), the post-header "Ikuti" follow button, and (c), the reply composer's leading self-avatar, shipped with `post-detail-follow-and-self-avatar` (issue [#569](https://github.com/aditrioka/nearyou-id/issues/569)); they are specified by § "Post header shows a follow toggle on another author's post" and § "Reply composer leads with the viewer's own avatar".

#### Scenario: Reply rows carry no like control

- **GIVEN** a loaded replies list
- **WHEN** a reply row is inspected
- **THEN** it renders no like / heart affordance and no per-reply like count

#### Scenario: Reply identities carry no Premium badge

- **WHEN** a reply row with a wire identity renders
- **THEN** it renders the avatar, the display name and the date only — no Premium badge node

## ADDED Requirements

### Requirement: Post header shows a follow toggle on another author's post

The post header SHALL render a follow toggle after the author identity (mockup frame 7 `.head` · `btn tonal sm`) when, and only when, the single-post freshness read has resolved all of:

- `isAuthor = false` (never on the viewer's own post);
- a non-null `authorUserId`;
- a non-null `followedByViewer` (`single-post-read`).

While the read is in flight, after it degrades to `Unavailable`, or against a backend that omits `followedByViewer`, the toggle SHALL be absent (the graceful absence of the Edit, Block and identity-tap affordances). A post whose author is blocked in either direction never resolves (the read answers the constant `404`), so it never shows the toggle.

The toggle SHALL have exactly two states, using the shipped profile copy: `stringResource(Res.string.profile_follow)` ("Ikuti", a `FilledTonalButton`) when the viewer does not follow the author, and `stringResource(Res.string.profile_unfollow)` ("Mengikuti", an `OutlinedButton`) when they do. There is no pending state: follows are immediate (`follow-system`) and a private profile gates reads only (`private-profile`). The button SHALL be the shared `ui/components/FollowToggle` that the follow-list rows use (34 dp tall, 16 dp horizontal padding, bold label, the M3 48 dp minimum touch target), separated from the identity by 12 dp. The identity itself stays the profile tap target (§ "Post header identity row opens the author profile"); the toggle is a separate target.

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

The reply composer row SHALL lead with the signed-in viewer's own `LetterAvatar` (mockup frame 7 `.chatinput` · `avatar sm`: 32 dp, then the row's 10 dp gap before the field), rendered with the viewer's `displayName` (initials) and `username` (tone): the same shared component and initials fallback as every other identity. The avatar is decorative: it SHALL expose no announced semantics content (it keeps a test tag only).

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

### Requirement: The follow toggle and composer avatar are covered by tests

The change SHALL ship:

1. `PostDetailViewModelTest` (commonTest): toggle visibility inputs (own post, unresolved, resolved); the optimistic follow and unfollow; the revert on `NetworkError` / `RateLimited` (+ message) / `TargetGone` (+ message); the in-flight double-tap guard; the write completing after the `ViewModelStore` is cleared mid-flight; the freshness read not clobbering an in-flight, newer or just-settled toggle; the self identity from the cache (no read), from one read on a miss, absent on a failed / non-self read, absent with a null self id, ignoring another account's cached identity, following the cache when the identity changes elsewhere, and a failed read not repeated while other state moves.
2. `SelfProfileCache` and `ProfileRepository` write-through tests (commonTest): the keyed read, the self-only write.
3. A wire test that `SinglePostDto` decodes `followedByViewer` from the shipped camelCase key and defaults it to `null` when absent.
4. `PostDetailScreenTest` (Robolectric): "Ikuti" on another author's post, "Mengikuti" when followed, no toggle on an own post or an unresolved read, the tap → optimistic "Mengikuti" + one follow call, a failed follow → "Ikuti" again, a rate-limited follow → the snackbar copy, the composer avatar present when the identity resolves and absent when it does not.
5. Backend: `JdbcSinglePostRepositoryTest` (follow true / false / own post false), `SinglePostRoutesTest` (the route body carries `followedByViewer` for both a follower and a non-follower), `SinglePostResponseSerializationTest` (the camelCase key, no snake_case variant).

`PostDetailFlowIosTest` SHALL stay green under `:mobile:app:iosSimulatorArm64Test`.

#### Scenario: The new tests pass in every gate

- **WHEN** running `./gradlew :backend:ktor:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- **THEN** the listed backend, VM, cache, wire and screen tests are discovered and pass AND `PostDetailScreenTest` stays in the Release-variant `*ScreenTest` exclude
