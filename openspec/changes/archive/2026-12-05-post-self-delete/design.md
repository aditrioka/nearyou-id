## Context

Posts are soft-delete only (`docs/02` § 2 Post System, `docs/05` `posts.deleted_at`, partial indexes `WHERE deleted_at IS NULL`). Every user-facing read path already treats a `deleted_at` post as gone:

- **Timelines, search, single-post read, likes and replies:** these resolve through `visible_posts` or carry `deleted_at IS NULL`. The shadow-ban own-content self-arm also keeps `deleted_at IS NULL` (`docs/05` § Viewer-aware feed self arms: own soft-deleted posts are deliberately not self-visible).
- **Report, edit and chat-embed send:** reporting a soft-deleted post answers `404 target_not_found` (`reports`). Editing one answers `404` (`post-editing` D7). Sharing one into chat answers `404` (`chat-embedded-posts`).
- **Admin:** the report queue and post-edit history read raw `posts`, so the row stays reviewable.
- **Non-feed readers:** three backend readers see the row on purpose or by accident, and each is settled here (D8):
  - The UU PDP data export includes the user's deleted posts with `deleted_at`. That is correct (it is the user's data) and stays as is.
  - The referral activity gate counted every authored post. It now excludes deleted ones.
  - The CSAM takedown skipped an already-deleted image post. It now still resolves it.

What is missing is a writer. Today only the CSAM handler sets `posts.deleted_at`. The shipped own-reply delete (`post-replies` DELETE, mobile #497 `post-detail-vm-reply-delete-restyle`) is the direct precedent for both layers.

Two consumers need a change so the newly reachable state renders correctly:

- **Chat embed.** The context card keys its deleted state off `embedded_post_id == null`, which only a hard delete produces today. `docs/02` § Embedded Post Behavior requires that soft-delete state too.
- **Client-side post lists.** These are already loaded when the author deletes from another screen: the feeds and search results behind a post-detail. They need to drop the post without a refetch.

Mockup frames consulted: frame 1 (Beranda feed card, the `.post .head .more` kebab), frame 7 (post-detail top-bar kebab) and frame 5 (chat context card). No frame draws an own-post menu. The new item reuses the existing kebab and `DropdownMenuItem` treatment and the shipped reply-delete `AlertDialog` look (title, body, error-tinted "Hapus", "Batal").

## Goals / Non-Goals

**Goals:**
- The author can delete their own post from a feed card and from post-detail. The post disappears from every surface that shows it, with no data loss on a failed request.
- The backend contract matches the reply-DELETE precedent: same status semantics, anti-enumeration, no rate limit, no audit.
- The chat embed of a soft-deleted post renders the deleted state.

**Non-Goals:**
- No undo/restore and no "recently deleted" view. Soft-deleted rows are kept for moderation evidence and the 30-day retention sweep (issue #548); they are not user-recoverable.
- No hard delete, and no image or Cloudflare cleanup. Images are covered by retention (#548); image upload itself is in the 2026-12-03 scope cut.
- No profile "Postingan" list. It does not exist yet; the separate profile-posts change inherits the `mobile-post-deletion` listing requirement.
- No admin indicator for "deleted by author" on report-queue rows. The queue already handles soft-deleted targets, and the shipped reply self-delete has none either.
- No bulk deletion of notifications that reference the post. Tapping one already resolves `Unavailable` and shows "tidak tersedia" (`mobile-notifications-list`).

## Decisions

### D1 — `DELETE /api/v1/posts/{post_id}` mirrors the reply DELETE: always 204, not rate-limited, no audit
- **Rule:** auth, then UUID parse, then one author-scoped `UPDATE … WHERE id = ? AND author_id = ? AND deleted_at IS NULL`, then `204`.
- **Why always 204:** not-yours, already-deleted and never-existed are indistinguishable. A `403` or `404` split would let any caller probe post-id existence or authorship, which is the anti-enumeration posture the project holds everywhere (`post-replies`, constant-404 idioms).
- **Why idempotent:** a repeat DELETE is a harmless `204` for a client retry.
- **Why no rate limit:** the reply DELETE precedent. The write can only ever touch the caller's own rows, so a spammed delete is a no-op. The daily post quota and the area-density cap are Redis creation counters, so deleting refunds neither and a create→delete loop does not evade them.
- **Why no audit:** a user self-action, same as reply delete. `admin_actions_log` is for admin and system actors.
- **Non-UUID `{post_id}`:** answers `400 invalid_request`, the code `GET` and `PATCH` on the **same path** already use. The reply DELETE path uses `invalid_uuid`; per-path consistency wins over cross-path.
- **Alternatives considered:**
  - `404` for not-yours: rejected, it is an enumeration oracle.
  - A rate limit: rejected, nothing to protect.
  - Returning the deleted row: rejected, the client needs nothing back.

### D2 — Backend layering: route → `PostDeleteService` → `PostRepository.softDeleteOwn`
- `softDeleteOwn(conn, postId, authorId): Boolean` joins the existing connection-taking `PostRepository` methods. The SQL has no `FROM posts`, so `RawFromPostsRule` does not fire, the same shape as `updateContent`.
- The service runs it on the pool-bounded `dbDispatcher` (`docs/11` § 3.2).
- `PostDeleteService.kt` holds the service and `postDeleteRoutes`, mounted beside `postEditRoutes`. Each verb on the item path already owns its own file (`SinglePostRoutes.kt` for GET, `PostEditRoutes.kt` for PATCH), so DELETE gets one too.
- A banned or suspended caller is already `403`'d at the auth boundary (`AuthPlugin`), and a shadow-banned author can still delete because the write is author-scoped.

### D3 — Chat message list nulls `embedded_post_id` for a soft-deleted source post
- **Change:** `listMessages` selects `CASE WHEN EXISTS (SELECT 1 FROM posts p WHERE p.id = cm.embedded_post_id AND p.deleted_at IS NOT NULL) THEN NULL ELSE cm.embedded_post_id END`.
- **Why null instead of a new field:** the shipped mobile card already defines "deleted" as snapshot present with `embedded_post_id` null. That state renders the snapshot with the deleted label, makes no `refreshPost` read, and cannot be tapped.
  - So null is the existing wire meaning of "no live post to navigate to". Reusing it gives the soft-delete banner with zero client change and keeps "source post gone" a single client concept.
  - A new `embedded_post_deleted` boolean would need a second client branch and a DTO change on both platforms, for the same rendering.
- **Why raw `posts` and only `deleted_at`:** a `LEFT JOIN visible_posts` would also null the id for auto-hidden posts and shadow-banned authors. That would leak moderation state to the recipient as "deleted". So the subquery reads raw `posts`, checks only `deleted_at IS NOT NULL`, and returns no column. It is annotated `@AllowRawPostsRead` with that rationale.
- **Block exclusion:** not applicable. Chat history stays readable after a block (`docs/02` chat), and the subquery reveals only the author's own delete. The function's existing `// @allow-no-block-exclusion: chat-history-readable-after-block` marker already scopes `BlockExclusionJoinRule` out of the whole function, so no second annotation is added.
- **Send response and realtime broadcast:** unchanged. A post must be live to be shared, because the send path already 404s a soft-deleted post.
- **Ordering edge:** a card already rendered live in an open thread turns deleted on the next REST resync (re-subscribe or next visit), and at once for a post this device deleted (D4).
  - The thread merges REST, optimistic and realtime copies of each message by id, and the merge preferred any non-null `embedded_post_id`. A realtime copy (which carries the stored id) would therefore revive a deleted card after the resync.
  - The merge now treats "snapshot present, id null" as terminal, like redaction: if any copy says the source post is gone, the merged message says so.
  - This is acceptable because the snapshot shown is the content the sender chose to share.

### D4 — Mobile session-deleted set: a Koin-single `PostDeleteRepository` exposing `StateFlow<Set<String>>`
- **Problem:** post-detail is a pushed screen, and its delete must also remove the post from the feeds and search results kept alive behind it.
- **Pattern:** `docs/11` § 2.3 registers exactly this kind of signal as "an app-wide fact → a Koin-single `StateFlow` the VM observes" (precedent `PremiumEntitlementSession.purchaseConfirmed`). A deleted post is gone everywhere, which is not a per-navigation outcome.
- **The repository:**
  - It is the single write seam. It wraps `DELETE /api/v1/posts/{id}` on the shared bearer `HttpClient` and maps `204` to `Deleted` and anything else to `NetworkError`. 401 refresh stays with the `Auth` plugin.
  - It adds the id to `deletedPostIds` **before** the request (optimistic) and removes it on `NetworkError`.
  - The Global and Nearby feed VMs project their `uiState` from `combine(outcome, …, deletedPostIds)` and filter at projection time. `SearchViewModel` instead folds the set into its own held state through a collector: under Robolectric a `combine` delayed the result-tap one-shot, and one `state.map` pipeline keeps the tap target and the filtered results together. Search still filters in its pure projection. In every case the raw outcome, the controllers and the paging cursors stay untouched.
  - Test seam: the repository's network call is an `internal` `send` constructor parameter. The commonTest `FakePostDeleteBackend` wraps it, so VM and screen tests need no MockEngine; only the repository's own test uses one.
  - The rate-limit copy is decided from the **raw** page, not the filtered one. A Global page emptied by deletion shows the empty state, never the hourly-cap copy that a server-empty `upsell.hard` page shows.
- **Other observers of the set:**
  - The chat thread VM renders an embed whose post id is in the set as the deleted card. This covers the author deleting from a post-detail they opened from that card.
  - A post-detail VM pops back when its own post id appears in the set while it is not the one deleting it. This covers a second post-detail of the same post lower on the back stack (Feed → Detail(P) → chat → card → Detail(P) → delete).
  - VMs that only observe take the set as a `StateFlow<Set<String>>` constructor parameter with no default, so a screen cannot silently drop the wiring (the `SearchViewModel` `premiumConfirmed` shape). Only the VMs that issue the delete take the repository.
- **Alternatives considered:**
  - A feed reload after an overlay returns: the `onFeedReloadKey` per-navigation pattern. Rejected: it costs a network refetch, it is not optimistic, and it does not reach search results.
  - Mutating each feed's outcome from a callback, as the block controller's `removeAuthorPosts` does: rejected because it does not cross screens.
  - A `SharedFlow` event bus: forbidden by `docs/11` § 2.2.
- **Lifetime:** the set lives for the process, cleared on process death. Every later fetch is server-side `deleted_at`-filtered, so a stale entry can only hide a post that is already gone.

### D5 — Feed cards: a shared `TimelineDeleteController` per feed VM; own-post kebab carries only "Hapus postingan"
- **Controller:** this mirrors `TimelineBlockController` and `TimelineReportController`, one shared Compose-free controller with an instance per feed VM.
  - `deleteTarget: StateFlow<String?>` holds the post id the dialog targets.
  - `deleteFailed: StateFlow<Boolean>` is the one-shot failure snackbar. A single-member enum would be ceremony.
  - Confirming closes the dialog and runs `repository.delete(id)` under `withContext(NonCancellable)` (`docs/11` § 2.2, must-complete writes).
- **Feed VM gate:** each feed VM gains `deleteActionFor(postId, selfUserId)`, the exact inverse of the shipped report and block gates. It is non-null only when the self id is resolved and the raw DTO's `authorUserId == selfUserId`, and fail-closed otherwise. The PII-free `PostCardModel` stays UUID-free.
- **Which feeds:** only Nearby and Global host it. Following never contains the viewer's own posts (`following-timeline` § no self-arm), so no delete action or filter is added there.
- **`PostCard`:** gains `onDelete: (() -> Unit)? = null`. The kebab renders when any of report, block or delete is non-null. "Hapus postingan" is listed first, which matches the reply kebab where the own-content destructive item leads.
- **Overlay:** `TimelineActionsOverlay` gains the delete dialog and the failure message. Its new parameters default to inert values, so the Following screen call site is unchanged.

### D6 — Post-detail: "Hapus postingan" in the post kebab; pop back after the server confirms
- **Visibility:** the kebab shows the item iff `isAuthor`, the server-authoritative freshness-read gate already used by Edit. The item leads the menu; "Bagikan ke chat" stays.
- **Flow:**
  - Confirming closes the dialog and claims an in-flight guard. `PostDeleteRepository.delete` runs under `NonCancellable`. Because the repository marks the id optimistically, the feeds behind detail have already dropped it.
  - On `Deleted` the screen pops back. The pop-back is derived in `uiState`, not stored as a one-shot: it is raised while the post id is in the session-deleted set, no delete is in flight, and the screen has not popped yet (`sessionDeleted && !postDeleteInFlight && !postDeletePoppedBack`). The repository un-marks a failed id before the VM clears its in-flight flag, so a failure never pops, even briefly. The same derivation covers the stale copies below.
  - `NetworkError` raises a `postDeleteFailed` snackbar and the post stays on screen. The repository has already un-marked it, so the feeds show it again.
- **Why detail waits for the result:** popping back optimistically would leave a failure with no screen on which to explain it. The feeds already give the optimistic feel, and detail stays honest.
- **Stale copies:** while its own delete is in flight, the deleting VM ignores the set (it is waiting for the result). Every other post-detail of the same post pops back as soon as the set contains the id (D4).

### D7 — One shared `DeleteConfirmDialog` (`ui/components/`)
- The reply-delete dialog (`DeleteReplyDialog`, `PostDetailReplies.kt`) is generalized to `DeleteConfirmDialog(title, body, testTag, onConfirm, onDismiss)`. The post-detail post dialog and the two feeds reuse it.
- That makes three uses: the `docs/11` § 4 rule of three, extract at the 2nd–3rd use.
- The reply dialog's test tag, copy and look are unchanged.

### D8 — Found-while: two backend readers that a self-delete makes reachable
- **Referral activity gate.** `ReferralGrantRepository.countInviteePosts` counted every post the invitee authored, deleted or not. Before this change only a CSAM takedown could delete a post, and it bans the author, so the gap was unreachable. With self-delete, an invitee could post twice and delete both posts at once to clear the "≥ 2 posts" leg (`docs/01` § 212) with content nobody ever saw. The count now adds `AND deleted_at IS NULL` (`referral-grant-worker` MODIFIED).
- **CSAM takedown.** `CsamRepository.tombstoneAffectedPost` ran `UPDATE … WHERE image_id = ? AND deleted_at IS NULL RETURNING id`. If the author self-deleted the image post before the match, the takedown got `null`: no `csam_detected` queue row, and `affected_post_id = null` in the encrypted Kominfo archive metadata and the audit row. The statement now sets `deleted_at = COALESCE(deleted_at, now())` with no `deleted_at` guard, so it always returns the affected post and keeps the first timestamp. A re-trigger stays idempotent: the queue insert is `ON CONFLICT DO NOTHING` and the archive upsert `COALESCE`s its mutable columns. `csam-detection` gets a MODIFIED delta for step 2; `post-deletion` keeps a cross-reference.
- Both are small, single-file, same-layer fixes with no migration, so they ship in this PR under `## Also fixed` (CLAUDE.md found-while rule).

### Standards conformance (`docs/11`)
- **State holder** (§ 2.2): `PostDetailViewModel` keeps its one `stateIn` `uiState`; the feed VMs keep their existing controller-passthrough shape (the §2.2 known debt, as the report/block controllers do) and add `deleteTarget` / `deleteFailed` beside them. One-shots as nullable/boolean state cleared by `onXxxShown()`, and the write leg under `NonCancellable`. No new state-holder shape.
- **Navigation** (§ 2.3): no new NavKey. Cross-screen refresh uses the registered "app-wide fact → Koin-single StateFlow" bullet (D4); the post-detail pop-back reuses the one-shot shape.
- **Data layer** (§ 2.6): new code goes in `data/post/` (the § 2.1 home for new data-layer code). It is one class wrapping the shared `HttpClient`, exposing a sealed `PostDeleteOutcome`, with no exceptions crossing into VMs. This follows the `data/block/BlockSubmitter` single-class precedent (no DTOs: `204` has no body).
- **Shared UI** (§ 2.1, § 4): it reuses `PostCard`, `TimelineActionsOverlay` and the per-feed controller pattern, and extracts `DeleteConfirmDialog` at its third use.
- **Backend layering** (§ 3.1, § 3.2): route → service → repository; JDBC on the `dbDispatcher`; one statement, so no transaction is needed.
- **No Pattern-Registry deviation.** No docs/11 amendment is needed.

### Cross-layer scope (`docs/12`)

| Layer | Ships here | Notes |
|---|---|---|
| Backend: the write | Yes | `DELETE /api/v1/posts/{post_id}`, D1/D2. |
| Backend: entity read paths | Yes | Timelines, search, single-post read, like count, replies list, likes, replies, reports, edits, edit history and chat-embed send already exclude `deleted_at`. This change's tests cover the single-post read, timelines, likes, replies, like count and edit history; reports, editing, chat-embed send and search are pinned by their own capability tests. The chat message-list embed is changed in D3. |
| Backend: non-feed readers | Yes | Referral activity gate excludes deleted posts; CSAM takedown resolves them (D8). The UU PDP data export deliberately keeps them, with `deleted_at`. |
| Mobile: feed cards | Yes | Nearby + Global, D5. |
| Mobile: post-detail | Yes | D6. |
| Mobile: other read surfaces | Yes | Search results (filter, D4). The chat card (D3, plus the thread observing the set). A stale post-detail pops back (D6). Notifications already resolve "tidak tersedia". |
| Admin | No new surface | Not a deferral. The admin read paths already see the soft-deleted row. Rationale under Non-Goals. |
| iOS | Yes | commonMain only; verified on the simulator. Nothing apple-paid. |

There is **no deferred layer**, so no `docs/12` § 3 requirement is needed. The profile "Postingan" list is not a layer of this capability: it does not exist yet. Its own change inherits the listing requirement in `mobile-post-deletion`.

## Risks / Trade-offs

- **[Risk] Optimistic removal masks a delete that never reached the server, for example on a transport timeout after the server applied it.** → The repository un-marks only on a definite non-204 or transport failure. A retry is idempotent (`204`), and the next refresh reconciles with the server either way.
- **[Risk] Process-lifetime `deletedPostIds` grows without bound.** → One UUID string per post the user deletes in a session, which is negligible. Cleared on process death.
- **[Risk] The `embedded_post_id: null` projection hides the post id from a client that might later want it.** → No consumer needs a navigable id for a deleted post. A future need would add a field; the null semantics ("no live post") stay valid.
- **[Risk] An author can post, be seen, and delete before anyone reports.** Reporting a soft-deleted post answers `404 target_not_found`, so a victim who acts after the delete cannot file a report on the post. → Self-delete refunds no creation quota, so the post-and-delete loop stays rate-limited. A post shared into chat stays reportable as the `chat_message`. The row and its edit history are kept for the retention window. This is the same posture every social product with self-delete has.
- **[Risk] A self-delete before the async Layer-3 dispatch would leave no Layer-3 trail.** `JdbcLayer3ModerationWriter.applyAutoHideAndQueue` used to skip the queue insert for an already soft-deleted target, and self-delete makes that branch reachable for posts. → Resolved after archive (operator decision on #617, option (b)): the guarded flip still skips the deleted row, but the queue row is written in the same transaction. That matches the FlagOnly path. A report against the deleted post itself still gets `404` (the `reports` target check is unchanged), so the evidence lives in the Layer-3 queue row. The admin report queue is report-driven and does not list a report-less queue row; a queue-driven admin view is #624. The retention sweep's exemption for posts with open reports or queue rows is noted on #548.
- **[Trade-off] Reported content can be self-deleted by its author.** → Soft delete keeps the row: the report queue, author actions and post-edit history keep working, and the 30-day retention preserves evidence. Hiding reported content sooner is also the user's own choice.
- **[Trade-off] An image-attached post's Cloudflare image stays reachable by its direct URL until the retention sweep (#548).** → The same posture as every other soft-deleted post. Image upload is currently out of scope anyway (scope cut 2026-12-03).

## Migration Plan

- No schema migration.
- Backend deploy order is free. The new route is additive, and the chat projection only nulls an id for rows whose post is already soft-deleted, which today are only CSAM takedowns.
- Old mobile builds never call DELETE, and they already render the null-id deleted card.
- Rollback = revert. Posts soft-deleted in the meantime stay soft-deleted, which is correct.

## Open Questions

None.
