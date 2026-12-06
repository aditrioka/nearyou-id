## Context

`ProfileScreen` (`mobile-profile`) renders a centered identity header (avatar, name, Premium badge, handle, bio, follower and following counts) and the follow / "Kirim pesan" / block / report actions. It shows none of the user's posts. Mockup frame 3 adds:

- a left-aligned header;
- a location · "Gabung {bulan} {tahun}" row;
- a Postingan / Pengikut / Mengikuti stat row;
- a `SecondaryTabRow` "Postingan" / "Disukai" followed by post cards.

The frame tags these "Usulan": there is no backend for any of them.

On the backend, `GET /api/v1/users/{id}` (`user-profile-read`, `JdbcUserProfileReader`) has a self path (raw `users`, own-content) and an other-user path (`visible_users` + bidirectional block → constant 404). Neither a per-author post list nor a per-user liked list exists. The canonical keyset feed shape is the Global two-arm query (`docs/05` § Timeline queries; `JdbcPostsGlobalRepository`): a visible arm with the block NOT-INs, UNION ALL an own-content self arm, page 30 + probe, cursor `(created_at, id)`.

PR #615 shipped `PostDeleteRepository` (Koin single, the one `DELETE /api/v1/posts/{id}` call site, `deletedPostIds` session set) and `TimelineDeleteController`. `mobile-post-deletion` already names the profile Postingan list as a future adopter.

Operator decisions, 2026-12-06 (relayed by the orchestrator session; the docs were silent on all four):

1. **1A** — "Disukai" is self-only.
2. **2A** — another user's Postingan list is follower-gated when they are effectively private. The header plus "Profil ini privat" still show. Timelines are unchanged. Record it as a MODIFIED `private-profile` requirement.
3. **3A** — the header location is the `city_name` of the newest visible post, hidden when absent or gated.
4. **4A** — no rate limit on the new list reads.

## Goals / Non-Goals

**Goals**
- A full vertical slice for "see a user's posts / my liked posts on the profile": backend endpoints, profile-read fields, and the mobile tabs, lists, header and own-post delete.
- Every invariant held on the new reads: shadow-ban (`visible_posts` / `visible_users` + own-content self arm), bidirectional block exclusion, the canonical effective-private formula, and keyset pagination.
- Reuse the shipped seams (`PostFeedList`, `PostCard`, the four `ui/timeline` controllers, `PostDeleteRepository`, `GlobalPostDto`) with no second pattern.

**Non-Goals**
- The Premium tenure chip ("Premium · 91 hari") and the tier-coloured name shimmer from frame 3. Premium tenure is deferred by the 2026-12-03 scope cut (it needs `subscription_events` aggregation). The existing Premium badge stays.
- Profile photos (image upload is deferred by the same cut); the `LetterAvatar` stays.
- A public likes list for other users, or a likers list per post (decision 1A).
- Private-profile hiding on timelines, post-detail, chat embeds or notifications (unchanged, decision 2A).
- Admin surface: none is needed (see Cross-layer scope).

## Cross-layer scope (docs/12)

| Layer | Ships in this change |
|---|---|
| Backend | Two list endpoints and three profile-read fields (`profile-post-lists`, `user-profile-read`) |
| Mobile | Frame-3 header, tabs, lists, card actions and own-post delete (`mobile-profile`, `mobile-profile-post-tabs`, `mobile-post-deletion`) |
| Admin | **Not applicable.** The capability is a user-facing read view over existing entities (`posts`, `post_likes`). It adds no state, moderation lever or entity. Admins already see a user's posts and reports through the shipped user-management and report-queue surfaces. |

Every read path that returns these posts already exists (Global, Nearby, detail, search) and is unchanged. The new fields (`postCount`, `joinedAt`, `locationCity`) are consumed by the one mobile client in the same change.

## Decisions

### D1 — Two endpoints, Global wire shape, own service

`GET /api/v1/users/{user_id}/posts` and `GET /api/v1/user/liked-posts`, routed by a new `ProfilePostsRoutes` → `ProfilePostsService` → `ProfilePostsRepository` (`JdbcProfilePostsRepository` in `infra/supabase`, beside `JdbcPostsGlobalRepository`).

- **Path.** The liked list lives under the self prefix `/api/v1/user/…`, the same prefix as `/user/profile`, `/user/private-profile` and `/user/username`. There is no target id, so decision 1A is enforced by the URL shape rather than by a 403 branch. Alternative considered: `/users/{id}/likes` with a self check → rejected, because it adds a reachable error branch for a list that must never exist for others.
- **Wire shape.** Both respond `{ "posts": [GlobalPostDto…], "nextCursor": "…" }`. Reusing `GlobalPostDto` keeps one card wire shape (mixed-case: `city_name` / `liked_by_viewer` / `reply_count`) and lets mobile reuse its `GlobalPostDto` decoder unchanged. The `TimelineRow → GlobalPostDto` mapping inlined in `globalTimelineRoutes` is extracted to one `internal fun TimelineRow.toGlobalPostDto(imageUrls)`, which both routes call. No `upsell` key: the read limiter does not apply (D5).

### D2 — Author list: access check, then a single-arm list

The service resolves access before listing:

1. **Self** (`user_id == viewer`) → the own-content arm. Raw `posts JOIN users` with `author_id = :viewer AND deleted_at IS NULL`, with no `is_auto_hidden` and no shadow-ban filter: the Global self-arm predicate, `@AllowRawPostsRead` + `@AllowMissingBlockJoin`. A shadow-banned or auto-hidden author sees their own list unchanged (ban-detectability).
2. **Other** → one access query on `visible_users` that carries the bidirectional `user_blocks` predicate. It returns `effectively_private` (the canonical formula including the 72 h grace) and `followed_by_viewer`.
   - No row → the constant `404 user_not_found` body, byte-identical to `UserProfileRoutes`.
   - Private and not followed → `403 {"error":{"code":"profile_private"}}`.
   - Otherwise → the visible arm: `visible_posts` joined to raw `users` for identity (the Global visible-arm choice, so a tombstoned identity renders anonymised), with the block NOT-INs repeated. The lint rule needs them, and they are defence in depth against a block landing between the two queries.

Alternative considered: one SQL statement with the gate folded in → rejected. It cannot tell "404" from "403" from "empty", and the client needs all three.

Keyset `(p.created_at, p.id) < (?, ?)`, `ORDER BY created_at DESC, id DESC`, `LIMIT 31`; the service trims to 30 and emits `nextCursor` (the `GlobalTimelineService` shape). `posts_author_idx (author_id, created_at DESC) WHERE deleted_at IS NULL` serves both arms. `liked_by_viewer` comes from a PK-scoped `LEFT JOIN post_likes`, and `reply_count` from the Global lateral counter (shadow-ban-excluded, viewer-block-independent, per post-replies Decision 5).

### D3 — Liked list: the Global two-arm shape keyed on like time

- **Visible arm:** `post_likes pl JOIN visible_posts p JOIN users u` with `pl.user_id = :viewer AND p.author_id <> :viewer`, the block NOT-INs, and the private gate `NOT effectively_private(u) OR EXISTS follows(viewer → author)`.
- **Self arm:** the viewer's likes on their own posts, from raw `posts` with `deleted_at IS NULL`. Self-likes are allowed (`post-likes`), and a shadow-banned liker must keep seeing their own liked post.
- **Ordering and cursor:** `(pl.created_at DESC, p.id DESC)`. The cursor carries the like time and the post id in the existing `Cursor(createdAt, id)` envelope (the cursor is opaque to clients). `post_likes_user_idx (user_id, created_at DESC)` serves it.
- `liked_by_viewer` is constant `TRUE`. A row disappears from the list once the like is removed.

### D4 — Profile-read fields

`UserProfileRow` and `UserProfileResponse` gain three fields:

- `postCount: Long`
  - other read: `COUNT(*) FROM visible_posts WHERE author_id = target`;
  - self read: `COUNT(*) FROM posts WHERE author_id = self AND deleted_at IS NULL`, which matches what each list renders.
  - Like the follower counts it is a raw aggregate: not viewer-block-filtered (a blocked pair 404s anyway), and also shown for a gated private profile.
- `joinedAt: String`: the ISO-8601 `users.created_at`. Client-formatted to "Gabung Feb 2026" in the device zone. Alternative considered: server-side month truncation → rejected. Post `createdAt` instants are already public at full precision, and the device-zone month must be computed client-side anyway.
- `locationCity: String?`: the `NULLIF(city_name, '')` of the newest post in the same set the list shows.
  - Other read: `NULL` when the target is effectively private and not followed. The gate expression is shared verbatim with D2.
  - Omitted on the wire when null (`explicitNulls = false`).

### D5 — No read rate limit (operator decision 4A)

Neither endpoint calls `TimelineReadRateLimiter`. That matches the other non-timeline list GETs (`/posts/{id}/replies`, `/users/{id}/followers|following`). Known trade-off: a Free user can read a single author's posts past the 150/h timeline cap. A per-author list is a narrow, author-scoped enumeration, not a feed. Recorded as accepted in Risks.

### D6 — Mobile: one list ViewModel per tab, the header as a `PostFeedList` slot

- **ViewModel.** `ProfilePostsViewModel(source, flow, likeFlow, reportSubmitter, selfUserIdProvider, blockSubmitter, postDeleteRepository)`, where `source` is `Authored(userId?)` (null = self) or `Liked`. It mirrors `GlobalTimelineViewModel`: one `uiState` from `combine(outcome, initialLoad, deletedPostIds)`, `isRefreshing`, and the shared `InlineLikeController`, `LoadMoreController`, `TimelineReportController`, `TimelineBlockController` and `TimelineDeleteController`. These are per-surface instances of the shipped controllers, not copies.
  - `deletedPostIds` is a required constructor parameter (the PR #615 hand-over).
  - "Empty" is decided from the raw page, so a list emptied by session deletions shows its empty state.
  - The tab ViewModels are created with `viewModel(key = …)` inside the profile Nav3 entry, so they share the entry's `ViewModelStore` (docs/11 § 2.2; the per-tab feed VMs under `HomeRoute` are the precedent). Disukai is created lazily on first selection.
- **Header slot.** The header must scroll with the list, so `PostFeedList` gains one optional `header: (LazyListScope.() -> Unit)?` slot, rendered before the posts (null = unchanged for the three feeds). The profile passes the header, the tab row and the non-content state item (skeleton / empty / error / private) through it. The `posts` argument is empty unless the state is `Content`. This extends the one shared list (`ui/components`); it is not a second list.
- **Card actions** per surface, with authorship always resolved on the raw `GlobalPostDto.authorUserId` and failing closed while the self id is unresolved:
  - self Postingan → "Hapus postingan" only;
  - other-user Postingan → "Laporkan" only. Blocking the profile owner stays on the profile's own kebab, which pops back. A per-card block would just empty this list.
  - Disukai → the full feed kebab: delete for own posts; report and block for others, where block drops the author's loaded posts.
- **States.** Loading (skeleton), Content, Empty (per-surface copy), Private ("Profil ini privat"), NotFound (`profile_not_found`), Error (retry), SessionRedirect, plus the `LoadMoreFooter`.
  - The profile becomes a `PullToRefreshBox`: pull re-reads the header and reloads the selected list.
  - `ON_RESUME` re-reads the header (shipped) and silently refreshes the selected list (no indicator). A like given in Global therefore shows in Disukai on return.
  - A change in `followedByViewer` reloads the other-user Postingan list, so a follow opens a gated private list and an unfollow re-gates it.
- **Navigation.** `ProfileScreen` gains hoisted `onOpenPost` / `onOpenPostReply` (`PostDetailTarget`), `onOpenProfile`, and `onActivatePremium` (like-cap paywall). `AppShellScreen` (self section) and the `ProfileRoute` entry wire them to the existing `PostDetailTarget.toRoute()` / `ProfileRoute` / `openPaywall` pushes. An identity tap on a card whose author is the profile being shown is a no-op.

### D7 — Frame-3 header

The header switches from the centered column to frame 3:

- a row of `LetterAvatar` 84 dp + a column (name `titleLarge` bold + the existing Premium badge, `@handle`);
- bio;
- the `location_on` (`locationPin` colour) city · "Gabung {Mon} {yyyy}" row. The city part is hidden when `locationCity` is null; the join part is always shown;
- three stat columns (count `titleMedium` bold over a `bodySmall` label): Postingan (not tappable), Pengikut and Mengikuti (tappable, the shipped follow-list navigation);
- the shipped self "Edit Profil" button, or the other-user follow / message / kebab row;
- the tab row (self only).

Counts render with the Indonesian `.` thousands separator. Month abbreviations are new `month_short_*` resources (Jan … Des) via a new `localMonthYearLabel` in `ui/components/LocalDateLabel.kt`, the one date-label helper file.

## Standards conformance (docs/11 Pattern Registry)

- **State holder:** androidx `ViewModel` in commonMain, ONE `uiState` `StateFlow` via `stateIn(WhileSubscribed(5_000))`, one-shots as nullable state (§ 2.2). Sibling tab VMs live in the same Nav3 entry store.
- **Navigation:** Nav3 hoisted callbacks; the screen stays navigation-free (§ 2.3). No new `NavKey`.
- **Data layer:** `data/profile/ProfilePostsApiClient` (DTOs reused from `timeline/GlobalTimelineApiClient`) + `ProfilePostsRepository` behind a `ProfilePostsFlow` seam, with a sealed `ProfilePostsOutcome` keyed on HTTP status. 401 is left to the shared `Auth` plugin (§ 2.6). New data code goes under `data/<feature>/` (§ 2.1).
- **Shared UI seams:** `PostFeedList` / `PostCard` / `LoadMoreController` / `InlineLikeController` / `TimelineReportController` / `TimelineBlockController` / `TimelineDeleteController` / `TimelineActionsOverlay` (`ui/components`, `ui/timeline`). The `PostFeedList` header slot is an additive parameter of the existing seam, not a new pattern.
- **Backend layering:** Routes (parse, auth, respond) → Service (access decision, paging) → Repository (SQL) on the pool-bounded `DbDispatchers.db` (§ 3.1/3.2). Cursor pagination, no OFFSET (§ 3.3).
- **Deviation:** none. No Pattern-Registry amendment is needed.

## Risks / Trade-offs

- **Free read-cap bypass via per-author lists (D5)** → accepted by operator decision 4A. Revisit only if read telemetry shows scraping.
- **The location reveals the city of the newest post** → that city is already printed on that post's card for anyone who can see it. It is hidden whenever the list is gated, and absent when the newest post has no `city_name`.
- **The private state is observable by non-followers** (a `403 profile_private`) → inherent to decision 2A ("Profil ini privat"). The `user-profile-read` `isPrivate` field stays self-only.
- **Two-query author read (access, then list) races a block** → the list query repeats the block NOT-INs, so a block landing in between still excludes the rows.
- **Header location staleness after a follow** → the follow toggle does not re-read the profile (shipped contract), so a newly visible location appears on the next resume or pull-to-refresh. The list itself reloads on the follow change.
- **`COUNT(*)` per profile read** → index-served (`posts_author_idx`) per author; fine at MVP scale. A denormalised counter can come later if profiling shows a need.

## Migration Plan

Additive only. No Flyway migration: both indexes exist (`posts_author_idx` V20, `post_likes_user_idx` V7). Old clients ignore the new response keys (`ignoreUnknownKeys`). Rollback = revert the squash commit.

## Open Questions

None. The four product decisions were settled by the operator on 2026-12-06.
