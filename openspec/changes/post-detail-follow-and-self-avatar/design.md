## Context

Post-detail (`mobile-post-detail`) renders its header from the `PostDetailRoute` nav payload, then runs a resume-time freshness read (`GET /api/v1/posts/{id}`, `single-post-read`). That read already resolves `isAuthor` (the Edit and Block gates) and `authorUserId` (the block target and the profile-tap argument). The follow toggle has shipped twice before with one shared behaviour: on the profile header (`mobile-profile`) and inline on follower/following rows (`mobile-follow-list-inline-follow`, PR #600). Both go through `ProfileFlow.follow` / `unfollow` and the shared `FollowToggleOutcome.settle` mapping.

Issue #569 names the two gaps: no follow state on the single-post wire, and no cached self identity for the composer avatar.

## Goals / Non-Goals

**Goals**

- Frame 7's header "Ikuti" on another author's post, with the same states, optimism, revert and messages as the profile and follow-list toggles.
- Frame 7's composer self-avatar, without a profile GET on every detail open.
- Close #569 with the full vertical slice (backend wire + mobile) in one PR (docs/12).

**Non-Goals**

- Per-reply likes (#570) and the reply-author Premium badge (#575): still deferred, unchanged.
- A follow toggle on reply rows: not in the mockup.
- The frame-6 composer self-avatar (post creation): the cache added here is shareable, but wiring frame 6 is its own change.
- Updating `followerCount` anywhere: post-detail shows no follower count.

## Decisions

### D1 — Wire: `followedByViewer` on the single-post read via a PK-scoped `LEFT JOIN follows`

`JdbcSinglePostRepository.findById` adds `LEFT JOIN follows f ON f.follower_id = :viewer AND f.followee_id = p.author_id` and projects `(f.follower_id IS NOT NULL) AS followed_by_viewer`. `(follower_id, followee_id)` is the `follows` primary key, so the join yields at most one row and uses the PK index. It sits in the same SQL literal as the visibility arms, joining on the RESOLVED post's `author_id`, so an invisible or blocked post never leaks a follow signal (it returns no row at all). On an own post the join can never match (`follows_no_self_follow` CHECK), so the value is `false`.

The key is bare camelCase `followedByViewer`, the vocabulary of `UserProfileResponse.followedByViewer` and of the follow-list rows (PR #600), and the casing of the other viewer-relative fields added to this DTO after the timeline-parity trio (`isAuthor`, `editedAt`, `authorUserId`). Only `city_name` / `liked_by_viewer` / `reply_count` are snake_case, for timeline parity, and the timeline wire has no follow flag to match.

*Alternative rejected*: a profile GET (`/api/v1/users/{authorUserId}`) per detail open. It doubles the requests on the hottest screen for one boolean, and it would race the freshness read that already runs.

### D2 — Toggle: reuse the `ProfileFlow` seam and the shared settlement; no new client

`PostDetailViewModel` takes `ProfileFlow` (as `FollowListViewModel` does) and calls `follow` / `unfollow` with the freshness read's `authorUserId`. The result goes through `FollowToggleOutcome.settle(previouslyFollowed)`, the single mapping that `ProfileViewModel` and `FollowListViewModel` share:

| Outcome | Shown state | Message |
|---|---|---|
| `Followed` / `Unfollowed` | the server-confirmed value | none |
| `RateLimited` | reverted | `FOLLOW_RATE_LIMITED` |
| `TargetGone` | reverted | `TARGET_UNAVAILABLE` |
| `NetworkError` | reverted | none (the snap-back is the feedback) |

The message is a nullable `ProfileMessage` one-shot field, shown in the existing snackbar through the shared `ProfileMessage.resource()` and cleared by `onFollowMessageShown()` (docs/11 § 2.2: one-shots are state, not a bus). No new string, no new outcome type, no second follow pattern.

### D3 — Must-complete write and the in-flight guard (docs/11 § 2.2)

The tap claims `followInFlight` and flips the shown state synchronously, before the launch. A second tap while in flight is a no-op. The network leg runs under `withContext(NonCancellable)`, the registered precedent for every post-detail write, so popping the screen mid-request still completes the follow.

### D4 — A freshness read never clobbers the toggle

`refreshPost()` runs on every `ON_RESUME`. Its response could carry a follow value from before a toggle (the read started first) or land while the toggle is in flight. The VM keeps a `followVersion` counter that each tap increments, and each settle increments again (a read that started while the write was in flight may carry the pre-write value). A refresh captures the counter when it starts and applies its `followedByViewer` only if the counter is unchanged and no toggle is in flight. Its other fields (content, `editedAt`, `isAuthor`, `authorUserId`) always apply.

*Alternative rejected*: cancelling the running refresh on tap (the `ProfileViewModel` idiom). Here the refresh also carries the content edit and the "Diedit" signal, which a cancel would drop until the next resume.

### D5 — Visibility and states

The toggle renders iff `!isAuthor`, `authorUserId != null` and `followedByViewer != null`, all from the freshness read. Until the read resolves, or when it degrades (`Unavailable`, an older backend without the field), there is no button: the same graceful absence as Edit, Block and the identity tap.

There are two states only, "Ikuti" and "Mengikuti". `follow-system` has no request/approval flow, and `private-profile` gates reads (posts, header city), not the follow itself, so there is no pending state to model. A block in either direction makes the single-post read `404`, so the refresh is `Unavailable` and the button is absent. A block issued from this screen pops it. A target that became unresolvable after the read (deleted, or blocked from the other side) answers the follow POST with the constant `404`, which surfaces as `TARGET_UNAVAILABLE` with a revert.

### D6 — The button is the shared frame-7 `FollowToggle`

The follow-list screen already renders frame 7's `btn tonal sm` exactly: `FilledTonalButton` "Ikuti" / `OutlinedButton` "Mengikuti", 34 dp tall, 16 dp side padding, bold label, with M3's 48 dp minimum touch target around it. With a second host it moves to `ui/components/FollowToggle.kt` (docs/11 § 4 reuse-first; § 2.1 "shared by ≥2 screens"). The post header becomes an outer row: the identity (avatar + names, `weight(1f)`, still the profile tap target) and then the toggle, with a 12 dp gap (annex: `gapPrev: 12`).

### D7 — Self identity: an app-wide cache written through by every self profile read

The composer needs the viewer's `displayName` (initials) and `username` (tone). The access token carries only `sub`.

- `data/profile/SelfProfileCache.kt` is a Koin single holding the latest self identity (`userId`, `username`, `displayName`) in a `MutableStateFlow` (thread-safe on both platforms). It is an app-wide fact in the docs/11 § 2.3 sense.
- `ProfileRepository.loadProfile` writes it through whenever a read returns `isSelf = true`. That covers the Profil tab's first read and its silent `ON_RESUME` re-read after Edit Profil or a username change.
- The cache exposes its identity as a `StateFlow` (the registered docs/11 § 2.3 shape); `PostDetailViewModel` combines it into `uiState`, using it only when its `userId` matches the self id.
- `PostDetailViewModel` resolves the self id (it already does, for the reply gates), then reads `cache.identityFor(selfId)`. Only on a miss does it call `ProfileFlow.loadProfile(selfId)` once, which fills the cache for every later detail open. A failure, or a response that is not the self profile, leaves the avatar absent; the next detail open retries.
- `identityFor` returns the cached identity only when its `userId` equals the current self id, so a sign-out and sign-in as another account can never show the previous identity, with no logout wiring.
- Because the VM observes the cache, an identity edited while this screen sat on the back stack is already shown when the user returns; no resume re-read is needed. The one-off miss read resolves before it updates the state (never inside `MutableStateFlow.update`, whose compare-and-set loop could re-run a network read).

*Alternative rejected*: a per-open self GET (one extra request per detail open, the cost #569 names), or JWT claims (the backend mints `sub` + `token_version` only; adding name claims would make the token stale after every profile edit).

### D8 — Composer avatar is decorative

A 32 dp `LetterAvatar` leads the composer row (annex: `avatar sm`, 32 × 32, then the 10 dp gap the row already has). It repeats the viewer's own identity next to their own input, so it carries no information for TalkBack/VoiceOver: it is `clearAndSetSemantics { testTag = … }` (decorative → no announced content, `mobile-design-system` a11y rule) and stays testable.

### Standards conformance (docs/11)

- § 2.2: one `uiState`, one-shots as state, the `NonCancellable` write; no work launched from composition.
- § 2.3: the cache is an app-wide fact (Koin single); the follow state refreshes through the existing `ON_RESUME` freshness read.
- § 2.6: VM → `ProfileFlow` / `PostEditFlow` → ApiClient; the DTO matches the route (`SinglePostRoutes.kt`).
- § 4 Pattern Registry: no new pattern. The follow seam, the settlement, the button, the freshness read and the app-wide-fact single are all existing patterns.

## Risks / Trade-offs

- **Stale follow state on a back-stacked detail**: a follow changed on the author's profile shows on return, through the resume freshness read. Accepted (already the profile-return behaviour).
- **First detail open costs one self GET** when the Profil tab was never opened this session. Accepted, once per process.
- **Concurrent first opens** could issue two self GETs. Negligible (needs two detail screens resolving the self id at once).

## Migration Plan

Additive wire field; backend and mobile ship in one PR. A pre-archive staging branch deploy carries the backend field for the stagingDebug check (docs/11 § 5 DoD #4).

## Open Questions

None.
