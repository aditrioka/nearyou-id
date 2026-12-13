## Why

Mockup frame 7 ("Detail postingan + balasan") shows two post-detail elements that the `post-detail-vm-reply-delete-restyle` change deliberately did not build: a tonal **"Ikuti"** button beside the post author's identity, and the viewer's own **letter avatar** leading the reply composer. The deferral is an explicit requirement ("Frame-7 elements outside the restyle are deferred", items (a) and (c)), tracked by issue [#569](https://github.com/aditrioka/nearyou-id/issues/569).

Both were blocked on data the post-detail surface did not have:

- **"Ikuti"**: the single-post freshness read (`single-post-read`) does not say whether the viewer follows the author, so the button could not show its state.
- **Composer avatar**: the app has no cached self identity. `SelfUserIdProvider` decodes only the JWT `sub`, so the avatar would cost a profile GET on every detail open.

## What Changes

- **Backend wire (`single-post-read`)**: `GET /api/v1/posts/{post_id}` (and the reply-parent read that reuses it) gains one bare-camelCase boolean, `followedByViewer`: whether the calling viewer follows the post's author. It is a PK-scoped `LEFT JOIN follows` in the existing query (≤1 row). It is always `false` on the viewer's own post (self-follow is CHECK-impossible). Additive: no new endpoint, no migration, no change to visibility, blocking or the constant 404.
- **Mobile header "Ikuti" (`mobile-post-detail`)**: once the freshness read resolves the author (`authorUserId`) and `followedByViewer`, a non-authored post's header shows a follow toggle beside the identity: "Ikuti" (tonal) when not following, "Mengikuti" (outlined) when following. It is hidden on the viewer's own post and while the read has not resolved (graceful absence, like Edit and Block).
  - It reuses the shipped follow seam: `ProfileFlow.follow` / `unfollow` and the shared `settle` mapping, so it behaves exactly like the profile and follow-list toggles. The flip is optimistic, a failure reverts it, a 429 shows the follow rate-limit message, and the follow-POST constant 404 shows the neutral "user unavailable" message.
  - The write survives a screen pop (`NonCancellable`, docs/11 § 2.2). A resume-time freshness read never overwrites a toggle that is in flight or that settled after the read started.
  - There is no "pending" state: `follow-system` follows are immediate, and `private-profile` only gates reads, never the follow itself. A block in either direction already makes the single-post read 404, so a blocked author's post never shows the button.
- **Mobile composer avatar (`mobile-post-detail`)**: the reply composer leads with the viewer's own `LetterAvatar` (32 dp, decorative) once a self identity is known. The identity comes from a new app-wide `SelfProfileCache` (docs/11 § 2.3 "app-wide fact"): every self profile read (`ProfileRepository.loadProfile` with `isSelf = true`) writes it through. Post-detail reads the cache, and only on a miss issues ONE `GET /api/v1/users/{selfId}`, which fills it. The cache is keyed by the self user id, so another account never sees a previous account's identity. The detail observes the cache (no network), so an identity edit made elsewhere shows on an open detail. A tombstoned author's post ("Akun Dihapus") carries no follow state, so it shows no toggle.
- **Shared component**: the frame-7 inline follow button (`FollowToggle`, today private to the follow-list screen) moves to `ui/components/` now that it has a second host. No behavior change on the follow list.
- The `mobile-post-detail` deferral requirement keeps only the two still-deferred elements: per-reply likes (#570) and the reply-author Premium badge (#575).

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `single-post-read`: the header-projection requirement gains the `followedByViewer` field (with scenarios), and the wire-casing requirement lists it among the bare-camelCase keys.
- `mobile-post-detail`:
  - The header-render requirement lists `followedByViewer` among the freshness-read fields and names the new outbound requests (follow / unfollow, the self-identity read).
  - The frame-7 deferral requirement drops items (a) and (c).
  - New requirements cover the header follow toggle, the composer self-avatar, and their tests.

## Impact

- **Backend**: `infra/supabase/.../SinglePostRepository.kt` (`SinglePostRow.followedByViewer`), `JdbcSinglePostRepository.kt` (the `LEFT JOIN follows` + bind), `backend/ktor/.../post/SinglePostRoutes.kt` (`SinglePostResponse.followedByViewer`), `PostReadService.kt` (mapping). Tests: `JdbcSinglePostRepositoryTest`, `SinglePostRoutesTest`, `SinglePostResponseSerializationTest`.
- **Mobile**:
  - Data: `post/SinglePostApiClient.kt` (`SinglePostDto.followedByViewer`), `post/PostEditFlow.kt` + `PostEditRepository.kt` (`PostRefreshOutcome.Loaded.followedByViewer`), new `data/profile/SelfProfileCache.kt`, `profile/ProfileRepository.kt` (write-through), `di/MobileModule.kt`.
  - Screen: `screens/post/PostDetailViewModel.kt`, `PostDetailUiState.kt`, `PostDetailScreen.kt`, `PostDetailHeader.kt`, `PostDetailComposer.kt`, `PostDetailTestTags.kt`.
  - Shared: new `ui/components/FollowToggle.kt`; `screens/followlist/FollowListScreen.kt` uses it.
  - Tests: commonTest (VM, projection, cache, repository, DTO), Robolectric `PostDetailScreenTest`, source guard, iosTest flow test kept green.
- **Strings**: none new. The toggle reuses `profile_follow` / `profile_unfollow` / `profile_follow_rate_limited` / `profile_action_user_unavailable` via the shared `ProfileMessage.resource()`.
- **Admin**: not applicable. The admin panel has no viewer-relative follow surface (docs/12 § 3: no admin layer for a viewer-relative read flag).
- **Wire compatibility**: an additive response field. Older app builds ignore it (`ignoreUnknownKeys = true`). The new app treats an absent field as "unknown" and hides the button, so a new app on an older backend degrades gracefully. Backend + mobile ship in this one PR.
- No Flyway migration, no new route, no new dependency, no new string key.
