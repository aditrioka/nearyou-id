## 1. Backend — profile read fields

- [ ] 1.1 `core/data` `UserProfileRow`: add `postCount: Long`, `joinedAt: Instant`, `locationCity: String?`.
- [ ] 1.2 `JdbcUserProfileReader`:
  - Self SQL: `postCount` over own non-deleted `posts`, `u.created_at`, and the newest own non-deleted post's `NULLIF(city_name, '')`.
  - Other SQL: `postCount` over `visible_posts`, `vu.created_at`, and the newest visible post's city, `NULL` when effectively private (canonical formula incl. grace) and not followed.
  - Keep the existing allowlist annotations and reasons.
- [ ] 1.3 `UserProfileService` / `UserProfileResponse`: map `postCount`, `joinedAt` (`Instant.toString()`) and `locationCity` (omitted when null).
- [ ] 1.4 DB integration tests (extend the existing profile-read spec): post count (other excludes auto-hidden/deleted, self includes auto-hidden, shown for gated private), `joinedAt` round-trip, location from the newest post, null city → absent key, gated private → absent / follower → present, no posts → `postCount = 0` with no location.

## 2. Backend — profile post lists

- [ ] 2.1 Extract `internal fun TimelineRow.toGlobalPostDto(imageUrls)` in `TimelineRoutes.kt`; `globalTimelineRoutes` uses it (no wire change).
- [ ] 2.2 `infra/supabase` `JdbcProfilePostsRepository` (+ `ProfilePostsRepository` interface):
  - `authorAccess(viewer, target)`: `visible_users` + bidirectional block → `NotFound | Private | Allowed`. Effective-private formula incl. grace; follows EXISTS.
  - `ownPosts(viewer, cursor, limit)`: raw `posts` self arm, `deleted_at IS NULL`, `@AllowRawPostsRead` + `@AllowMissingBlockJoin` with reasons.
  - `authorPosts(viewer, target, cursor, limit)`: `visible_posts JOIN users` + block NOT-INs.
  - `likedPosts(viewer, cursor, limit)`: the two-arm shape keyed on `(pl.created_at, p.id)`, with the private gate on the visible arm.
  - All of them: `liked_by_viewer` via a PK-scoped `LEFT JOIN post_likes` (constant TRUE for liked), the Global lateral reply counter, `display_location` coordinates, `image_id`.
- [ ] 2.3 `ProfilePostsService` (`backend/ktor/.../user/` or `.../profile/`): page 30 + probe → `nextCursor`; the self / other / access decision; runs on `DbDispatchers.db`.
- [ ] 2.4 `ProfilePostsRoutes`:
  - `GET /api/v1/users/{user_id}/posts` and `GET /api/v1/user/liked-posts`;
  - `400 invalid_request` (non-UUID), `400 invalid_cursor`, `401`;
  - the constant `404 user_not_found` body via `respondText`, byte-identical to `UserProfileRoutes`;
  - `403 {"error":{"code":"profile_private"}}`;
  - response `{posts: [GlobalPostDto], nextCursor}`; no rate limiter, no `upsell`.
- [ ] 2.5 Wire the repository, service and routes in `Application.kt`.
- [ ] 2.6 DB integration tests (`ProfilePostsRoutesTest`, `autoClose` pools): every `profile-post-lists` scenario, plus the cross-route constant-404 byte equality.
  - Author list: ordering, 35-post pagination, `liked_by_viewer`, malformed cursor, block both directions, shadow-banned / deleted / unknown target, auto-hidden / deleted exclusion, bad UUID / no auth, own list (shadow-banned, auto-hidden, deleted, private self), private gate (non-follower 403, follower 200, grace, stale Free).
  - Liked list: like-time order, 32-like pagination, the seven-way exclusion matrix, shadow-banned own like, unlike.
  - No limiter: hard-capped Free still 200, no `upsell`.
- [ ] 2.7 Confirm Detekt `RawFromPostsRule` / `BlockExclusionJoinRule` pass on the new SQL without weakening any rule.

## 3. Mobile — data layer

- [ ] 3.1 `profile/ProfileApiClient` DTO: `postCount: Int = 0`, `joinedAt: String? = null`, `locationCity: String? = null`. Map them onto `UserProfile` in `ProfileRepository`. Update `ProfileApiClientTest` / `ProfileRepositoryTest` (full fixture + omitted-fields defaults).
- [ ] 3.2 `data/profile/ProfilePostsApiClient` + `ProfilePostsRepository` implementing `ProfilePostsFlow` (`loadUserPosts`, `loadLikedPosts`) → sealed `ProfilePostsOutcome`. Status-keyed, with the 403 `profile_private` code split; `CancellationException` rethrown; `GlobalPostDto` reused.
- [ ] 3.3 Koin: bind `ProfilePostsApiClient`, `ProfilePostsRepository`, `ProfilePostsFlow` in `di/MobileModule.kt`.
- [ ] 3.4 commonTest: `ProfilePostsApiClientTest` / `ProfilePostsRepositoryTest`. Cover 200 decode, 403 private vs 403 account_banned, 404, 400, terminal 401, 500, transport, cancellation, the liked path + cursor, and no `X-Session-Id`. Add a `FakeProfilePostsFlow`.

## 4. Mobile — list ViewModel + state

- [ ] 4.1 `screens/profile/ProfilePostsUiState.kt`: PII-free `ProfilePost` card projection + `profilePostsUiState(outcome, isInitialLoad, deletedPostIds)` with the seven states.
- [ ] 4.2 `screens/profile/ProfilePostsViewModel.kt` (source = `Authored(userId)` / `Liked`):
  - `uiState` via `combine(outcome, initialLoad, deletedPostIds)`; `deletedPostIds` is a REQUIRED param;
  - `isRefreshing`, `reload()` (indicator) and `refresh()` (silent, guarded);
  - `onViewerFollowChanged(followed)` (reload on a change after the first value);
  - the shared `InlineLikeController` / `LoadMoreController` / `TimelineReportController` / `TimelineBlockController` / `TimelineDeleteController`;
  - `deleteActionFor` / `reportActionFor` / `blockActionFor` per surface, fail-closed;
  - `authorUserIdForPost`.
- [ ] 4.3 commonTest `ProfilePostsUiStateTest` + `ProfilePostsViewModelTest`: every projection state; the deleted filter + emptied list; load-more appends; silent refresh never passes Loading; follow change reloads; the kebab matrix (self posts delete-only, other posts report-only, liked own delete / others report+block); unresolved self id → no actions; delete optimistic + failure restore; block in Disukai drops the author; a card tap yields the `PostDetailTarget` with `distanceM = null`.

## 5. Mobile — screen

- [ ] 5.1 `PostFeedList`: add an optional `header: (LazyListScope.() -> Unit)? = null` slot rendered before the posts (feeds unchanged).
- [ ] 5.2 `ui/components/LocalDateLabel.kt`: `localMonthYearLabel(instantIso)` with `month_short_*` resources. Add an Indonesian grouped-count helper. commonTest both (zone seam: WIB month boundary).
- [ ] 5.3 `ProfileScreen` frame-3 header (consult mockup frame 3 + the `mockup-measure.sh` annex):
  - avatar 84 dp left + name / Premium badge / handle;
  - bio;
  - the location · Gabung row;
  - the Postingan / Pengikut / Mengikuti stat row (followers / following stay tappable);
  - the existing Edit Profil / follow / message / kebab rows.
- [ ] 5.4 `ProfileScreen` tabs + list:
  - a `PullToRefreshBox`;
  - the self `SecondaryTabRow` (`rememberSaveable` selection);
  - `viewModel(key = …)` tab VMs, with Disukai created lazily;
  - the header passed via the `PostFeedList` header slot;
  - per-state items (skeleton / empty copy / private / not-found / error retry / session redirect);
  - `TimelineActionsOverlay`;
  - the like-cap dialog → `onActivatePremium(LIKE_CAP)`;
  - `ON_RESUME` → silent list refresh;
  - `followedByViewer` → `onViewerFollowChanged`;
  - the author-identity no-op for the shown profile.
- [ ] 5.5 Hoist `onOpenPost` / `onOpenPostReply` / `onOpenProfile` / `onActivatePremium` on `ProfileScreen`. Wire them in `AppShellScreen` (Profil section) and the `ProfileRoute` entry in `AppEntryProvider`.
- [ ] 5.6 Strings in `shared/resources` `strings.xml`: the tabs, the empty texts, private title/body, stat labels, `profile_joined`, `month_short_jan`…`month_short_des`. `SharedStringsCatalogTest` passes.
- [ ] 5.7 Robolectric `ProfileScreenTest`:
  - self shows both tabs, other shows no Disukai, Disukai loads once;
  - the empty self copy, the private state, the location + join row, the null-location row, the "1.204" post count;
  - own-post kebab → dialog → card gone + one DELETE.
  - delete dialog "Batal" → no DELETE, card stays; error state retry → the list's first page re-requested, the profile header not;
  - card tap pushes `PostDetailRoute` from both hosts (the shell's Profil section and an other-user `ProfileRoute`).
  - Bind `FakeProfilePostsFlow` + `PostDeleteRepository` + the like/report/block seams in every Robolectric test graph that composes `ProfileScreen` (incl. the app-shell tests).
- [ ] 5.8 iOS: bind `ProfilePostsFlow` in `FlowTestKoin.flowTestDefaults`; keep `ProfileFlowIosTest` green.

## 6. Docs

- [ ] 6.1 `docs/02-Product.md` § User Profiles: profile post tabs (Postingan for everyone, Disukai self-only), header post count / location (newest visible post's city) / join date, the private-profile follower gate on the profile post list.
- [ ] 6.2 `docs/03-UX-Design.md` § Profile / Account UX: the tab, empty and private copy, plus the own-post "Hapus postingan" on the profile lists (extend the kebab bullet).
- [ ] 6.3 `docs/05-Implementation.md`:
  - the canonical author-list and liked-list SQL (beside the Global query);
  - the follows-gate note at § Follows made concrete (profile post list + liked list + search);
  - no new index.

## 7. Gate, review, verification

- [ ] 7.1 Gate on fresh throwaway DB containers (`docs/13` § 5):
  - `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`;
  - `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`.
  - The iOS gate is the CI `ios-test` lane (Android-first staging push: no local iOS run).
- [ ] 7.2 Sub-agent review, four lenses (shadow-ban / block / private-gate read paths): general + security-and-invariant, then OpenSpec + test-coverage. At most two agents in flight. Apply the findings and record the count in the PR body.
- [ ] 7.3 Local E2E (`verify-loop`, an orchestrator-granted slot): local backend + Android emulator, main build vs branch build.
  - Flow: self profile header (count / location / join) → Postingan → delete own post → Disukai list → other-user profile Postingan → private gated profile → follow → list opens.
  - Annotated SEBELUM/SESUDAH evidence; never committed.
- [ ] 7.4 Pre-archive staging check: the backend is runtime-impacting (two endpoints + profile fields). Smoke the endpoints on the automatic `main` staging deploy post-merge, or on a branch deploy if the operator wants one before merge; record the operator's choice in the PR body.
- [ ] 7.5 At archive, write the Purposes for the new `profile-post-lists` and `mobile-profile-post-tabs` specs (the "TBD - created by archiving" gate), and refresh the `mobile-profile` / `user-profile-read` / `private-profile` Purposes for the new fields, tabs and gate.
