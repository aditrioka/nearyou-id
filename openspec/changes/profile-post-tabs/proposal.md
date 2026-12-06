## Why

The profile screen shows identity and follower counts but none of the user's content: there is no way to see what someone has posted, and a user cannot review the posts they liked or delete an old post from their own profile. Mockup frame 3 ("Profil — profil sendiri") specifies a "Postingan" / "Disukai" tab row plus a header carrying a post count, a location and a join date; all of these are tagged "Usulan" (no backend yet). This is STG-1 of the staging feature-complete push (gate #556).

## What Changes

- **Backend — two new read endpoints** (new capability `profile-post-lists`):
  - `GET /api/v1/users/{user_id}/posts?cursor=` — the author's posts, newest first, keyset-paginated on `(created_at, id)` (page 30 + probe). Other-user reads go through `visible_posts` with the bidirectional block exclusion. A self read uses the own-content arm, so a shadow-banned or auto-hidden author still sees their own posts. Unknown, deleted, shadow-banned or blocked targets get the same constant `404 user_not_found` as the profile read. An **effectively private** target whom the viewer does not follow returns `403 profile_private`.
  - `GET /api/v1/user/liked-posts?cursor=` — the caller's liked posts, most recently liked first, keyset on `(post_likes.created_at, post_id)`. It uses the viewer-aware two-arm shape (visible arm + own-content self arm), the bidirectional block exclusion and the private-profile follower gate. It is self-only by construction, and there is no other-user likes list.
  - Both reuse the Global post wire shape (`GlobalPostDto`) and are **not** charged to the timeline read limiter (operator decision 4A).
- **Backend — profile read gains three fields** (`user-profile-read`):
  - `postCount`: the target's visible posts; on the self read, own non-deleted posts.
  - `joinedAt`: `users.created_at`.
  - `locationCity`: the `city_name` of the target's newest visible post. It is omitted when absent, and omitted when the private gate hides the posts.
- **Private-profile gate on the new surface** (`private-profile`): the "broader read-hiding is deferred" requirement is MODIFIED so that the profile post list, its header location, and the liked list are follower-gated for effectively-private authors (operator decision 2A). Timelines, post-detail, chat embeds and notifications stay unchanged.
- **Mobile — frame-3 profile** (`mobile-profile`, new `mobile-profile-post-tabs`):
  - the header is re-laid-out to frame 3: avatar left, name/handle/Premium badge, bio, a location · "Gabung {bulan} {tahun}" row, and a Postingan / Pengikut / Mengikuti stat row;
  - the self profile gets a `SecondaryTabRow` "Postingan" / "Disukai"; another user's profile shows only the Postingan list ("Disukai" is self-only, operator decision 1A);
  - each list is the shared `PostFeedList` with the canonical loading / empty / error / end states plus a "Profil ini privat" state; the header scrolls with it;
  - own posts offer "Hapus postingan" through the shared `TimelineDeleteController` + `PostDeleteRepository`, and session-deleted posts are filtered at projection time;
  - like, reply and open-detail reuse the shared feed controllers.
- **Mobile post deletion** (`mobile-post-deletion`): the profile lists move from "later" to "today" in the session-deleted-filter requirement.
- No Flyway migration: `posts_author_idx` and `post_likes_user_idx` already serve both lists. No admin change.

## Capabilities

### New Capabilities
- `profile-post-lists`: the backend profile post list (`GET /api/v1/users/{user_id}/posts`) and the self-only liked-post list (`GET /api/v1/user/liked-posts`). Covers shadow-ban, block, private-gate, keyset-pagination, wire-shape and no-rate-limit contracts.
- `mobile-profile-post-tabs`: the mobile Postingan / Disukai tabs and lists on the profile screen. Covers the per-list ViewModel, the state contract, the card actions (own-post delete, report, block), the session-deleted filter and the refresh behaviour.

### Modified Capabilities
- `user-profile-read`: the response shape adds `postCount`, `joinedAt` and `locationCity`, with their visibility rules.
- `private-profile`: the deferred read-hiding requirement is narrowed so the profile post list, header location and liked list are follower-gated for effectively-private authors.
  - The canonical-formula requirement now names every read gate, which share one SQL fragment.
- `mobile-profile`: the profile renders the frame-3 header (post count, location, join date), and the API client parses the new fields. The self profile's "no block/report kebab" rule is scoped to the header, since the Disukai cards carry their own kebab.
- `mobile-post-deletion`: the profile Postingan and Disukai lists join the surfaces that drop session-deleted posts and offer own-post delete.
- `mobile-global-timeline`: `GlobalPostDto.latitude` / `longitude` become optional, because the profile lists reuse the element and omit coordinates (data minimisation).
- `premium-search` (found-while): the private gate gains the canonical formula's 72 h grace term it was missing.

## Impact

- **Backend** (`backend/ktor`, `core/data`, `infra/supabase`):
  - new `ProfilePostsRoutes` / `ProfilePostsService` / `JdbcProfilePostsRepository`;
  - `JdbcUserProfileReader` SQL plus `UserProfileRow` / `UserProfileResponse` fields;
  - `Application.kt` wiring;
  - a shared `TimelineRow → GlobalPostDto` mapping extracted in `TimelineRoutes.kt`.
- **Mobile** (`mobile/app`, `shared/resources`):
  - new `data/profile/ProfilePostsApiClient` + `ProfilePostsRepository` (`ProfilePostsFlow`);
  - new `screens/profile/ProfilePostsViewModel` + `ProfilePostsUiState`;
  - `ProfileScreen` header and tab rework, plus a `header` slot on `PostFeedList`;
  - `localMonthYear` + `monthShortLabel` date helpers and a `groupedCount` helper;
  - Koin bindings, and host wiring in `AppShellScreen` + `AppEntryProvider` (open post / reply / author profile / like-cap paywall);
  - new Indonesian strings.
- **Tests**:
  - backend route and repository integration tests (DB);
  - mobile commonTest (API client, repository, UI-state projection, ViewModel);
  - Robolectric `ProfileScreenTest` and the iOS flow harness Koin defaults.
- **APIs:** two additive GET endpoints and three additive response fields. Nothing is breaking: old clients ignore unknown keys.
- **No** migration, Redis key, secret, vendor SDK or admin surface.
