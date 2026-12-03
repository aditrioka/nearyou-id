## 1. Backend — author self-delete endpoint

- [ ] 1.1 Add `softDeleteOwn(conn, postId, authorId): Boolean` to `PostRepository` and `JdbcPostRepository`: `UPDATE posts SET deleted_at = NOW() WHERE id = ? AND author_id = ? AND deleted_at IS NULL`. There is no `FROM posts`, so no lint annotation is needed (design D2).
- [ ] 1.2 Add `post/PostDeleteService.kt` (`softDelete(postId, authorId)` on the `dbDispatcher`, plus `postDeleteRoutes`) and wire both in `Application.kt` beside `postEditRoutes`.
- [ ] 1.3 `postDeleteRoutes` mounts `DELETE /api/v1/posts/{post_id}`: auth, then a UUID parse that answers `400 invalid_request`, then the service call, then `204` (design D1, D2).
- [ ] 1.4 Route and DB tests, `PostDeleteRoutesTest`, covering every scenario in `post-deletion` § "Author self-delete endpoint…":
  - own post → 204 with `deleted_at` set and other columns unchanged;
  - not-yours → 204 with the row untouched;
  - repeat → 204 keeping the first `deleted_at`;
  - non-existent → 204;
  - malformed → 400 `invalid_request` with no write;
  - unauthenticated → 401;
  - shadow-banned author → 204.
- [ ] 1.5 Tests for § "not rate-limited and writes no audit row": 30 deletes give no 429, and the `admin_actions_log` count is unchanged.
- [ ] 1.6 Tests for § "gone from every user-facing read and write path", using the DELETE endpoint and not a raw SQL update:
  - the author's `GET /api/v1/posts/{id}` → 404;
  - Global and Nearby timelines exclude the post, including the author self-arm;
  - like and reply POST, `GET …/replies` and `GET …/likes/count` → 404;
  - the edit history (`PostEditHistoryQuery`, behind `GET …/edits`) resolves nothing;
  - another viewer's Global timeline and single-post read exclude it.
- [ ] 1.7 Test for § "Moderation evidence survives a self-delete": a reported post deleted via the endpoint still lists in the admin report queue with action user = author.
- [ ] 1.8 Found-while (`## Also fixed`, design D8): `CsamRepository.tombstoneAffectedPost` → `SET deleted_at = COALESCE(deleted_at, now())` with no `deleted_at` guard, so an already-deleted image post still resolves. Tests: the repository returns the id and keeps the author's `deleted_at`; `CsamDetectionService` on a self-deleted image post yields `affectedPostId` and one `csam_detected` row; the existing re-trigger test now expects the same id back.
- [ ] 1.9 Found-while (`## Also fixed`, design D8, `referral-grant-worker` MODIFIED): `ReferralGrantRepository.countInviteePosts` adds `AND deleted_at IS NULL`. Test: 2 posts with one deleted leave the ticket `pending_activity`.

## 2. Backend — chat embed soft-delete projection

- [ ] 2.1 `ChatRepository.listMessages`: project `embedded_post_id` through `CASE WHEN EXISTS (SELECT 1 FROM posts p WHERE p.id = cm.embedded_post_id AND p.deleted_at IS NOT NULL) THEN NULL ELSE cm.embedded_post_id END`. Add `@AllowRawPostsRead` with the deleted_at-only rationale (design D3). `BlockExclusionJoinRule` is already scoped out of the function by its existing `// @allow-no-block-exclusion` marker.
- [ ] 2.2 Tests for each `chat-embedded-posts` § "Message list projects a soft-deleted source post…" scenario:
  - soft-deleted → null id, snapshot intact, stored id unchanged;
  - live → id kept;
  - auto-hidden and shadow-banned-author → id kept.

- [ ] 2.3 Mobile chat (design D3/D4):
  - `mergeChatMessages`: a copy with a snapshot and a null `embedded_post_id` wins over one that still carries the id.
  - `ChatThreadViewModel` takes `deletedPostIds: StateFlow<Set<String>>` and projects an embed whose id is in the set with a null id. Wire it in `AppEntryProvider`.
- [ ] 2.4 Mobile tests for the `mobile-chat-embedded-posts` MODIFIED scenarios: the deleted card for a null `embedded_post_id` (snapshot present) with the canonical copy; no `refreshPost` read for it; a realtime copy does not revive it; a session-deleted id renders deleted without a resync. Extend the existing merge / `ChatThreadViewModel` tests.

## 3. Mobile — shared deletion seam, strings, dialog

- [ ] 3.1 Add strings to `:shared:resources` `values/strings.xml`: `post_delete_action` "Hapus postingan", `post_delete_title` "Hapus postingan ini?", `post_delete_body` "Postingan akan dihapus dan tidak bisa dikembalikan.", `post_delete_failed` "Gagal menghapus postingan. Coba lagi."
- [ ] 3.2 Add `data/post/PostDeleteRepository.kt` and `PostDeleteOutcome`:
  - `DELETE /api/v1/posts/{id}`: 204 → `Deleted`, anything else or a transport failure → `NetworkError`;
  - `deletedPostIds` StateFlow, marked before the request and unmarked on `NetworkError`;
  - bound as a Koin `single` in `MobileModule`.
- [ ] 3.3 Extract `ui/components/DeleteConfirmDialog.kt` (title, body, testTag, onConfirm, onDismiss) from `DeleteReplyDialog`. Re-point the reply dialog to it, keeping its copy and tag (design D7).
- [ ] 3.4 Found-while (`## Also fixed`): align `chat_shared_post_deleted` from "Postingan telah dihapus" to the canonical `docs/02` § Embedded Post Behavior / `docs/03` copy "Post ini sudah dihapus". The deleted card now shows for soft-deletes too, so the canonical copy should be the one rendered.
- [ ] 3.5 commonTest `PostDeleteRepositoryTest` (MockEngine): 204 maps to Deleted and marks the id; 500 and a transport failure map to NetworkError and unmark it; the id is marked while the request is in flight.

## 4. Mobile — feed cards (Nearby + Global)

- [ ] 4.1 `PostCard`: add `onDelete: (() -> Unit)? = null` and the "Hapus postingan" kebab item, listed first with a test tag. The kebab renders when any action is non-null. `PostFeedList` (the `PostCard` host) threads a `deleteActionOf` beside `reportActionOf` / `blockActionOf`.
- [ ] 4.2 Add `ui/timeline/TimelineDeleteController.kt`: `deleteTarget`, `deleteFailed`, `onDeleteClicked`, `onDialogDismissed`, `onConfirmed` (`NonCancellable` write) and `onMessageShown`.
- [ ] 4.3 `TimelineActionsOverlay`: add the delete dialog and the failure snackbar. The new params default to inert values, so the Following call site is unchanged.
- [ ] 4.4 `GlobalTimelineViewModel` + `GlobalTimelineScreen`:
  - inject `PostDeleteRepository`;
  - add `deleteActionFor` (own posts only, fail-closed) and the controller passthroughs;
  - filter `uiState` by `deletedPostIds` at projection time, deciding the cap copy from the raw page;
  - wire `onDelete` and the overlay, and the new VM constructor parameter in `AppEntryProvider` / the home route.
- [ ] 4.5 `NearbyTimelineViewModel` + `NearbyTimelineScreen`: the same as 4.4.
- [ ] 4.6 commonTest:
  - `TimelineDeleteController`: dismiss issues no request; confirm calls the repository; NetworkError raises `deleteFailed`, and `onMessageShown` clears it.
  - Global and Nearby VM tests: `deleteActionFor` is own-only and null while the self id is unresolved; optimistic removal; rollback to the original index; empty-state projection when the last post is deleted; a Global `upsell.hard` page emptied by deletion projects `Empty`, not `HardLimit`.
- [ ] 4.7 Robolectric:
  - `PostCard` screen test: the delete item routes and does not fire `onOpen`/`onOpenProfile`; the own-only menu has no Laporkan/Blokir; no kebab when all actions are null.
  - A feed screen test: own post kebab → dialog → confirm → card gone; Batal → card stays.
  - Keep both in the Release-variant `*ScreenTest` exclude.

## 5. Mobile — post-detail + search

- [ ] 5.1 `PostDetailViewModel`: inject `PostDeleteRepository`. Add `onDeletePostClicked` (gated `isAuthor`), `onDeletePostDialogDismissed`, `onDeletePostConfirmed` (in-flight guard, `NonCancellable`), `onPostDeleteFailedShown` and `onPostDeletedPoppedBack`. Add the UiState fields `postDeleteConfirm`, `postDeleteFailed` and `postDeletedPopBack`. Observe `deletedPostIds`: pop back when the own post id enters the set while this VM is not deleting it (stale copy lower on the back stack).
- [ ] 5.2 `PostDetailHeader` and `PostDetailScreen`: add a "Hapus postingan" item first in the post kebab iff `isAuthor` (with a test tag), the shared dialog, a pop-back `LaunchedEffect`, and the failure snackbar. Update the `AppEntryProvider` and Koin wiring for the new VM param.
- [ ] 5.3 `SearchViewModel`: combine `deletedPostIds` into the `uiState` projection so it filters the result list. Update the `AppEntryProvider` wiring.
- [ ] 5.4 commonTest:
  - `PostDetailViewModel`: the delete item is gated on `isAuthor`; Deleted → pop-back; NetworkError → the failure one-shot and no pop; a double confirm issues one request; the DELETE completes after the VM is cleared mid-flight; a stale copy pops when the id enters the set; the deleting VM does not pop while in flight.
  - `SearchViewModel`: a session-deleted id is filtered from the results.
- [ ] 5.5 Robolectric `PostDetailScreenTest`:
  - the own-post delete item is present and the non-authored one absent;
  - confirm → one DELETE, then pop-back;
  - the reply delete dialog still renders under `postDetailDeleteReplyDialog` with the reply copy.

## 6. Docs

- [ ] 6.1 `docs/02-Product.md`:
  - § 2 Post System "Soft delete only" → author self-delete via `DELETE /api/v1/posts/{post_id}` (204, idempotent, not rate-limited);
  - § Embedded Post Behavior: the soft-delete line → the list read projects `embedded_post_id` null, so the snapshot renders with the same "Post ini sudah dihapus" deleted state as a hard delete.
- [ ] 6.2 `docs/03-UX-Design.md`: post-delete UX copy (kebab item, dialog, failure) beside the existing kebab-menu bullets.
- [ ] 6.3 `docs/05-Implementation.md` § posts: the author soft-delete SQL and the chat list projection note.
- [ ] 6.4 `docs/01-Business.md` § Bonus Release Criteria: the "≥ 2 posts" leg counts only posts that are not deleted.

## 7. Gate, review, verification

- [ ] 7.1 Run the gate on fresh throwaway DB containers (`docs/13` § 5): `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, then `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`, then `:mobile:app:iosSimulatorArm64Test`.
- [ ] 7.2 Sub-agent review. Use four lenses, because the change touches a moderation-adjacent author-only write and a raw-`posts` read. Run them in two waves of two, and apply the findings.
- [ ] 7.3 Manual verification with `verify-loop` on the Android emulator and the iOS simulator. Cover: the own-post feed kebab → dialog → card gone; post-detail delete → pop-back with the feed updated; a non-authored post has no delete item; the chat embed of a deleted post shows the deleted card. Put screenshots in the PR body.
- [ ] 7.4 Pre-archive staging check. Runtime-impacting backend: a staging branch deploy + smoke, `DELETE` against a staging post via the real sign-in. If the gcloud mutation is classifier-blocked, hand the deploy to the operator in the PR body.
