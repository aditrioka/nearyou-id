## 1. Backend — profile read fields

- [x] 1.1 `core/data` `UserProfileRow`: add `postCount: Long`, `joinedAt: Instant`, `locationCity: String?`.
- [x] 1.2 `JdbcUserProfileReader`:
  - Self SQL: `postCount` over own non-deleted `posts`, `u.created_at`, and the newest own non-deleted post's `NULLIF(city_name, '')`.
  - Other SQL: `postCount` over `visible_posts`, `vu.created_at`, and the newest visible post's city, `NULL` when effectively private and not followed. The gate interpolates the shared `effectivePrivateSql("vu")` fragment (task 2.2), and the self `is_private` projection moves onto `effectivePrivateSql("u")` too (design D9).
  - Keep the existing allowlist annotations and reasons. `SQL_SELF` gains `@AllowRawPostsRead` (own-content reason, scoped `author_id = u.id`) for its new raw `posts` subqueries.
- [x] 1.3 `UserProfileService` / `UserProfileResponse`: map `postCount`, `joinedAt` (`Instant.toString()`) and `locationCity` (omitted when null).
- [x] 1.4 DB integration tests (extend the existing profile-read spec):
  - post count: other excludes auto-hidden/deleted, self includes auto-hidden, shown for gated private; the modified public-profile test asserts `postCount` and `joinedAt`;
  - `joinedAt` round-trip;
  - location: from the newest post; a newer auto-hidden post with a different city → another viewer gets the older visible city, the author gets the hidden post's city; NULL and `''` city → absent key; gated private → absent / follower → present; grace → absent, stale Free opt-in → present; no posts → `postCount = 0` with no location.
  - Cleanup: `posts.author_id` is `ON DELETE RESTRICT`, so `cleanup()` deletes `posts` (and `post_likes`) before `users`, per test in `try/finally`. Seed posts at deep-ocean coordinates with explicit MICROS-truncated `created_at` (the Global/Nearby suites assert exact sizes).

## 2. Backend — profile post lists

- [x] 2.1 Extract `internal fun TimelineRow.toGlobalPostDto(imageUrls, withCoordinates)` in `TimelineRoutes.kt`; `globalTimelineRoutes` uses it with coordinates (no Global wire change). `GlobalPostDto.latitude` / `longitude` become nullable (omitted when null). Hoist `USER_NOT_FOUND_BODY` to one `internal const` used by `UserProfileRoutes`, `FollowRoutes` and the new routes.
- [x] 2.2 `infra/supabase` `JdbcProfilePostsRepository` (+ `ProfilePostsRepository` interface):
  - `authorAccess(viewer, target)`: `visible_users` + bidirectional block → `NotFound | Private | Allowed`. Effective-private formula incl. grace; follows EXISTS.
  - `ownPosts(viewer, cursor, limit)`: raw `posts` self arm, `deleted_at IS NULL`, `@AllowRawPostsRead` + `@AllowMissingBlockJoin` with reasons.
  - `authorPosts(viewer, target, cursor, limit)`: `visible_posts JOIN users` + block NOT-INs.
  - `likedPosts(viewer, cursor, limit)`: the two-arm shape keyed on `(pl.created_at, p.id)`, with the private gate on the visible arm. Returns `LikedPostRow(row, likedAt)`.
  - All of them: `liked_by_viewer` via a PK-scoped `LEFT JOIN post_likes` (constant TRUE for liked), the Global lateral reply counter, `image_id`. No coordinates are selected (design D8).
  - The effective-private formula comes from one shared `effectivePrivateSql(alias)` fragment (design D9).
- [x] 2.3 `ProfilePostsService` (`backend/ktor/.../user/`, beside `UserProfileService`): page 30 + probe → `nextCursor` (the liked list's cursor from `likedAt`); the self / other / access decision (block check before the private gate); runs on `DbDispatchers.db`.
- [x] 2.4 `ProfilePostsRoutes`:
  - `GET /api/v1/users/{user_id}/posts` and `GET /api/v1/user/liked-posts`;
  - `400 invalid_request` (non-UUID), `400 invalid_cursor`, `401`;
  - the constant `404 user_not_found` body via `respondText`, byte-identical to `UserProfileRoutes`;
  - `403 {"error":{"code":"profile_private"}}`;
  - response `{posts: [GlobalPostDto], nextCursor}`; no rate limiter, no `upsell`.
- [x] 2.5 Wire the repository, service and routes in `Application.kt`.
- [x] 2.6 DB integration tests (`ProfilePostsRoutesTest`, `autoClose` pools): every `profile-post-lists` scenario, plus the cross-route constant-404 byte equality.
  - Hygiene: per-test `try/finally` cleanup (`post_likes` → `posts` → `users`; never `afterTest` on an `autoClose`d DataSource); deep-ocean coordinates; explicit MICROS-truncated `created_at` on posts AND `post_likes`; assert exact id lists, not sizes.
  - Author list: ordering, 35-post pagination with two posts sharing a `created_at` at the 30/31 boundary (the `id` tie-break), `liked_by_viewer` (a third user's like on another of T's posts stays `false`, no duplicate rows), no coordinate keys, malformed cursor, block both directions, a block beating the private gate (404 not 403, both directions), shadow-banned / deleted / unknown target, auto-hidden / deleted exclusion, bad UUID / no auth, own list (shadow-banned, auto-hidden, deleted, private self, paginated), private gate (non-follower 403, follower 200, grace, stale Free).
  - Repository level: `authorPosts` after a block in each direction returns no rows (the route test stops at `authorAccess`), and for a gated private author it returns none to a non-follower and the rows to a follower.
  - Liked list: like-time order, 32-like pagination seeded in the reverse of creation order with 2–3 own-post likes straddling the page boundary, a non-shadow-banned V's like on their own visible post listed exactly once (the self arm's `author_id <> viewer` split), no coordinate keys, malformed cursor, the seven-way exclusion matrix, grace vs stale Free, shadow-banned own like, a liked own post leaving once deleted while a liked own auto-hidden post stays, two likes at one instant split across the 30/31 boundary by post id (one per arm), unlike.
  - `reply_count` on all three lists counts a visible reply and not a shadow-banned one; `liked_by_viewer` is per viewer on the author list.
  - Timelines unaffected (`private-profile`): an effectively-private author's post reaches a non-follower's Global and Nearby page 1 while the profile list answers 403, and the profile read still returns the post count.
  - No limiter: a test app with the Global routes plus `TimelineReadRateLimiter(InMemoryRateLimiter)` pre-filled to the Free cap; both profile endpoints answer 200 with no `upsell`, and the timeline bucket count is unchanged afterwards.
  - A SQL-literal test (like `TimelineSelfArmLiteralTest`): the profile-list SQL never names `display_location` / `actual_location`.
- [x] 2.7 Confirm Detekt `RawFromPostsRule` / `BlockExclusionJoinRule` pass on the new SQL without weakening any rule.
- [x] 2.8 Found-while (design D9): the `JdbcSearchRepository` private gate becomes `NOT (effectivePrivateSql("u")) OR EXISTS follows`, adding the grace term. Add a search test (extend `SearchEndpointsTest.seedUser` with `privacy_flip_scheduled_at`): a Free author in the grace window is hidden from a non-follower and shown to a follower; the stale Free opt-in still shows. Update the docs/05 search query. The PR body records it under `## Also fixed`.

## 3. Mobile — data layer

- [x] 3.0 `timeline/GlobalTimelineApiClient` `GlobalPostDto.latitude` / `longitude` → `Double? = null`; test a coordinate-less post decodes (`mobile-global-timeline` delta).
- [x] 3.1 `profile/ProfileApiClient` DTO: `postCount: Int = 0`, `joinedAt: String? = null`, `locationCity: String? = null`. Map them onto `UserProfile` in `ProfileRepository`. Update `ProfileApiClientTest` / `ProfileRepositoryTest` (full fixture + omitted-fields defaults).
- [x] 3.2 `data/profile/ProfilePostsApiClient` + `ProfilePostsRepository` implementing `ProfilePostsFlow` (`loadUserPosts`, `loadLikedPosts`) → sealed `ProfilePostsOutcome`. Status-keyed, with the 403 `profile_private` code split; `CancellationException` rethrown; `GlobalPostDto` reused.
- [x] 3.3 Koin: bind `ProfilePostsApiClient`, `ProfilePostsRepository`, `ProfilePostsFlow` in `di/MobileModule.kt`.
- [x] 3.4 commonTest: `ProfilePostsRepositoryTest`, which drives the real `ProfilePostsApiClient` over a `MockEngine`. Cover 200 decode, 403 private vs 403 account_banned, 404, 400, terminal 401, 500, transport, cancellation, the liked path + cursor, and no `X-Session-Id`. Add a `FakeProfilePostsFlow`.
- [x] 3.5 androidUnitTest `ProfilePostsKoinResolutionTest` (beside its precedent `LikeFlowKoinResolutionTest`): the real `MobileModule` resolves `ProfilePostsFlow`.

## 4. Mobile — list ViewModel + state

- [x] 4.1 `screens/profile/ProfilePostsUiState.kt`: `profilePostsUiState(outcome, isInitialLoad, deletedPostIds)` with the seven states, reusing the PII-free `GlobalTimelinePost` projection (its `toUi` / `toCardModel` / post-detail target mappers made `internal`).
- [x] 4.2 `screens/profile/ProfilePostsViewModel.kt` (source = `Authored(userId)` / `Liked`):
  - `uiState` via `combine(outcome, initialLoad, deletedPostIds)`; `deletedPostIds` is a REQUIRED param;
  - `isRefreshing`, `reload()` (indicator) and `refresh()` (silent, guarded);
  - a REQUIRED `viewerFollows: Flow<Boolean?>` constructor input = `ProfileViewModel.settledFollowedByViewer` (new; the follow state only while no toggle is in flight; `flowOf(null)` for the self lists), reloading on a change after the first non-null value;
  - the resume refresh skipped once load-more appended a page AND while a read is in flight; a pull / follow re-read requested mid-flight runs after it;
  - `onShown(epoch)` keyed on `ProfileViewModel.resumeEpoch` (new, bumped by `onResume()` on every screen `ON_RESUME`) via `initialResumeEpoch`: the shown list refreshes once per resume it has not read at, so Disukai shown after the section re-entered is never a stale cached list (found in the local E2E);
  - the shared `InlineLikeController` / `LoadMoreController` / `TimelineReportController` / `TimelineBlockController` / `TimelineDeleteController`;
  - `deleteActionFor` / `reportActionFor` / `blockActionFor` per surface, fail-closed;
  - `authorUserIdForPost`.
- [x] 4.3 commonTest `ProfilePostsUiStateTest` + `ProfilePostsViewModelTest`: every projection state; the deleted filter + emptied list; load-more appends; silent refresh never passes Loading; a resume after load-more issues no read; a resume during the initial load issues no second read; `onShown` refreshes once per newer epoch (never at the same or an older one, and a list created at the current epoch issues no extra read); `ProfileViewModel.onResume()` bumps `resumeEpoch` even when the header re-read is skipped; a settled follow re-reads the header once (the gated city appears, the follow stays settled) and a failed follow re-reads nothing; a settled follow change reloads (none while in flight), also end to end through a real `ProfileViewModel` with the follow POST held; the PII sentinel check on the projection; `ProfileViewModel.settledFollowedByViewer` (null before load, stays put while in flight); the kebab matrix (self posts delete-only, other posts report-only, liked own delete / others report+block); unresolved self id → no actions; delete optimistic + failure restore (the failure one-shot raised, then cleared once shown); the `headerStale` one-shot is raised only by a server-confirmed delete (not while in flight, not after a failure) and cleared once handled, and `TimelineDeleteControllerTest` covers the `onDeleted` hook; block in Disukai drops the author. (The card tap's `PostDetailTarget` with `distanceM = null` is asserted in the Robolectric `ProfileScreenTest`, task 5.7.)
- [x] 4.4 `PostDeletionCrossSurfaceTest`: a delete made elsewhere drops the post from a Postingan VM and a Disukai VM over one `FakePostDeleteBackend`, with no list refetch (`mobile-post-deletion` scenario).

## 5. Mobile — screen

- [x] 5.1 `PostFeedList`: add an optional `header: (LazyListScope.() -> Unit)? = null` slot rendered before the posts (feeds unchanged). Split the list-state kit into public in-list bodies (`ListLoadingContent` / `ListMessageContent` / `ListErrorContent`) that the existing wrappers call; existing list-state tests stay green.
- [x] 5.2 `ui/components/LocalDateLabel.kt`: `localMonthYear(instantIso)` + `monthShortLabel(month)` with `month_short_*` resources. Add the Indonesian `groupedCount` helper (`ui/components/CountLabel.kt`). commonTest both (zone seam: WIB month boundary; an unparseable `joinedAt` → null).
- [x] 5.3 `ProfileScreen` frame-3 header (consult mockup frame 3 + the `mockup-measure.sh` annex):
  - avatar 84 dp left + name / Premium badge / handle;
  - bio;
  - the location · Gabung row;
  - the Postingan / Pengikut / Mengikuti stat row (followers / following stay tappable);
  - the existing Edit Profil / follow / message / kebab rows.
- [x] 5.4 `ProfileScreen` tabs + list:
  - a `PullToRefreshBox`;
  - the self `SecondaryTabRow` (`rememberSaveable` selection);
  - `viewModel(key = …)` tab VMs, with Disukai created lazily;
  - the header passed via the `PostFeedList` header slot;
  - per-state items (skeleton / empty copy / private / not-found / error retry / session redirect);
  - `TimelineActionsOverlay`;
  - the like-cap dialog → `onActivatePremium(LIKE_CAP)`;
  - `ON_RESUME` → `ProfileViewModel.onResume()`; the shown list refreshes silently once per resume (`LaunchedEffect(list, epoch) { onShown(epoch) }`);
  - `ProfileViewModel.settledFollowedByViewer` passed as the Postingan VM's `viewerFollows` input;
  - the author-identity no-op for the shown profile.
- [x] 5.5 Hoist `onOpenPost` / `onOpenPostReply` / `onOpenProfile` / `onActivatePremium` on `ProfileScreen`. Wire them in `AppShellScreen` (Profil section) and the `ProfileRoute` entry in `AppEntryProvider`.
- [x] 5.6 Strings in `shared/resources` `strings.xml`: the tabs, the empty texts, private title/body, stat labels, `profile_joined`, `month_short_jan`…`month_short_des`. `SharedStringsCatalogTest` passes.
- [x] 5.7 Robolectric `ProfileScreenTest`:
  - self shows both tabs, other shows no Disukai, Disukai loads once;
  - the empty self copy, the private state, the location + join row (one "·"), the null-location row (no "·"), the "1.204" post count;
  - the no-UUID guard over the header and a listed post (post id, author id) and no raw `joinedAt` instant;
  - ON_RESUME with Disukai selected re-reads Disukai only, list kept mounted; a Disukai card tap opens post detail with the card fields and no distance;
  - own-post kebab → dialog → card gone + one DELETE.
  - a confirmed own-post delete → exactly one DELETE, exactly one silent profile header re-read (no pull indicator, the new count rendered from the re-read), and no further read when the section re-enters composition; delete dialog "Batal" → no DELETE, card stays; error state retry → the list's first page re-requested, the profile header not;
  - card tap pushes `PostDetailRoute` from both hosts (the shell's Profil section and an other-user `ProfileRoute`).
  - the Postingan call count stays 1 across Disukai → Postingan → Disukai switches.
  - Disukai shown after the section re-enters (its tab reset to Postingan) reads once and lists the new page; no read while hidden, none on a later plain tab switch.
  - Selectors by test tag: "Postingan" is both the stat label and the tab, the card kebab shares the header kebab's "Opsi lainnya" description, and the null-location row asserts the location icon's tag is absent.
  - Bind `FakeProfilePostsFlow` + `PostDeleteRepository` + the like/report/block seams in every test graph that composes `ProfileScreen`: `ProfileScreenTest`, both `AppShellScreenTest` graphs (the "Profil issues no new request" guard), `EditProfileScreenTest` (`ProfileRoute("self-id")`), and the instrumented `ProfileScreenInstrumentedTest` (`instrumented-test.yml`).
  - Any new `*ScreenTest` file joins `ProfileScreenTest` in the Release-variant exclude list.
- [x] 5.8 iOS: bind `ProfilePostsFlow` in `FlowTestKoin.flowTestDefaults`; keep `ProfileFlowIosTest` green.

## 6. Docs

- [x] 6.1 `docs/02-Product.md` § User Profiles: profile post tabs (Postingan for everyone, Disukai self-only), header post count / location (newest visible post's city) / join date, the private-profile follower gate on the profile post list.
- [x] 6.2 `docs/03-UX-Design.md`: § Profile / Account UX gets the tab, empty and private copy; § Post Delete UX's kebab bullet gains the profile lists; § Block User UX notes that another user's Postingan cards carry only "Laporkan" (blocking the owner stays on the profile header kebab).
- [x] 6.3 `docs/05-Implementation.md`:
  - the § Layer 2 rate-limit table row "Profile post list / liked list: no limit (operator decision 2026-12-06)";
  - the search query's private gate with the grace term (task 2.8);
  - the canonical author-list and liked-list SQL (beside the Global query);
  - the follows-gate note at § Follows made concrete (profile post list + header location + liked list + search);
  - § Effective private: the formula with the grace term, the list of gates, and the shared `effectivePrivateSql` fragment;
  - no new index.
- [x] 6.4 `docs/11-Engineering-Standards.md` § 2.1: register the list-state kit's in-list bodies (a list that renders a state below its own items uses the bodies, never a private copy).

## 7. Gate, review, verification

- [x] 7.1 Gate on fresh throwaway DB containers (`docs/13` § 5):
  - `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`;
  - `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`.
  - The iOS gate is the CI `ios-test` lane (Android-first staging push: no local iOS run).
- [x] 7.2 Sub-agent review, four lenses (shadow-ban / block / private-gate read paths): general + security-and-invariant, then OpenSpec + test-coverage. At most two agents in flight. Apply the findings and record the count in the PR body.
- [x] 7.3 Local E2E (`verify-loop`, an orchestrator-granted slot): local backend + Android emulator, main build vs branch build.
  - Flow: self profile header (count / location / join) → Postingan → delete own post → Disukai list → other-user profile Postingan → private gated profile → follow → list opens.
  - Annotated SEBELUM/SESUDAH evidence; never committed.
- [x] 7.4 Pre-archive staging check (docs/11 § 5 DoD #4): the backend is runtime-impacting (two endpoints + profile fields + the search gate). Default: a branch deploy to staging before archive, sequenced with the operator because sibling sessions share the one staging service. Then smoke both endpoints and the profile fields (and record the smoke log in the PR body). Post-merge smoke on the automatic `main` deploy only on a recorded operator opt-out.
- [ ] 7.5 At archive, write the Purposes for the new `profile-post-lists` and `mobile-profile-post-tabs` specs (the "TBD - created by archiving" gate), and refresh the `mobile-profile` / `user-profile-read` / `private-profile` / `mobile-post-deletion` Purposes for the new fields, tabs and gates (including the `mobile-post-deletion` "instantiated by the Nearby and Global feed ViewModels" wording).
- [x] 7.6 Review-verified (not unit-testable): `private-profile` "No other new private-hiding field or endpoint is introduced" is checked by the 7.2 security lens against the diff.
