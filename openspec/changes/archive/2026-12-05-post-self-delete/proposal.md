## Why

An author cannot delete their own post. `docs/02-Product.md` § 2 says posts are "Soft delete only" and every read path already hides a `deleted_at` post, but no endpoint or client affordance lets the author set it, so the only post removal today is moderation. Found on staging 2026-12-03 as one of the gaps blocking "every feature running on staging except payments".

## What Changes

- **Backend:** new `DELETE /api/v1/posts/{post_id}`. It is author-only and soft-deletes: `UPDATE posts SET deleted_at = NOW() WHERE id = :post_id AND author_id = :caller AND deleted_at IS NULL`. It mirrors the shipped reply DELETE: it always answers `204` (not-yours, already-deleted and never-existed are indistinguishable), it is idempotent, it is not rate-limited, and it writes no audit row. A non-UUID `{post_id}` answers `400 invalid_request`, the code `GET`/`PATCH` on the same path already use. No migration: `posts.deleted_at` and every `deleted_at IS NULL` read filter (timelines, `visible_posts`, single-post read, likes, replies, reports, search, chat-embed send, post editing) already exist.
- **Backend, chat embeds** (the read path that would otherwise show a deleted post as live): `GET /api/v1/chat/{conversation_id}/messages` returns `embedded_post_id: null` for an embed whose source post is soft-deleted. The shipped mobile deleted-state context card (not tappable) then renders, with its copy aligned to the canonical "Post ini sudah dihapus", as `docs/02` § Embedded Post Behavior required for a soft-deleted source post (that line was "snapshot still renders + warning banner" before this change rewrote it). Only `deleted_at` is read; auto-hide, shadow-ban and block state never reach the recipient.
- **Mobile:**
  - A shared `PostDeleteRepository` (Koin single) issues the DELETE and holds the session's `deletedPostIds: StateFlow<Set<String>>`. This is the app-wide-fact pattern of `docs/11` § 2.3: a post is marked deleted optimistically and unmarked if the request fails.
  - A "Hapus postingan" item appears in the overflow kebab of the viewer's **own** posts, on the Nearby and Global feed cards and on post-detail. It opens one shared confirmation dialog.
  - Deleting from a feed removes the card at once. Deleting from post-detail pops back once the request is confirmed.
  - Every post-listing surface (Nearby, Global, search results) drops session-deleted ids. A failed delete restores the post and shows "Gagal menghapus postingan. Coba lagi."
  - The other surfaces that can still show the post follow the same session-deleted set: an open chat thread renders a deleted post's embed as the deleted card, and a post-detail left lower on the back stack pops back. A REST resync's deleted (null-id) embed also wins over a stale realtime copy of the same message.
  - Following is untouched, because the viewer's own posts never appear there (`following-timeline`).
  - All copy comes from `:shared:resources`.
  - The reply-delete dialog is generalized into the shared `DeleteConfirmDialog`, so the reply and post dialogs cannot drift.
- **Read paths that start counting a newly reachable state (found while reviewing):**
  - The referral activity gate's "≥ 2 posts" leg stops counting deleted posts, so post-then-delete throwaways cannot clear it.
  - The CSAM takedown still resolves an image post its author already self-deleted, so the evidence archive and the `csam_detected` queue row keep the affected post.
- **Docs:** `docs/02` § 2 Post System and § Embedded Post Behavior, `docs/03` (post-delete copy and the chat card's deleted state), `docs/05` § posts (the author soft-delete statement), and `docs/01` § Bonus Release Criteria (deleted posts do not count).

## Capabilities

### New Capabilities
- `post-deletion`: the backend author self-delete endpoint, which soft-deletes the post, always answers `204`, and is not rate-limited. It also states what every other read and write path does with the post afterwards.
- `mobile-post-deletion`: the mobile own-post delete flow. It covers the shared deletion repository and session-deleted set, the "Hapus postingan" kebab item on feed cards and post-detail, the shared confirmation dialog, optimistic removal and its rollback, and filtering of session-deleted posts on every post-listing surface.

### Modified Capabilities
- `chat-embedded-posts`: the message-list read projects `embedded_post_id` as `null` when the source post is soft-deleted.
- `mobile-chat-embedded-posts`: the deleted-state card now covers a soft-deleted source post as well as a hard-deleted one, with the canonical "Post ini sudah dihapus" copy. The card still keys off `embedded_post_id == null`; the thread's merge now lets a deleted (null-id) copy win, and the thread also treats session-deleted ids as deleted.
- `mobile-post-detail`: the ViewModel's closed lists of network operations, `NonCancellable` writes and one-shots gain the post DELETE, its failure message and its pop-back.
- `referral-grant-worker`: the "≥ 2 posts" leg counts only posts that are not deleted.
- `csam-detection`: takedown step 2 keeps an already-set `deleted_at` and still resolves the affected post, so an image post its author already deleted keeps its queue row and archive link.
- `mobile-post-card`: the optional overflow kebab gains a third hoisted action, `onDelete`, shown as "Hapus postingan" ahead of the other items. The kebab now renders on the viewer's own feed posts.
- `mobile-global-timeline` / `mobile-nearby-timeline`: the pure projection takes the session-deleted set and drops those posts (the hard-limit state is still decided from the raw page), and the ViewModel's `uiState` `combine` gains the shared `deletedPostIds`.
- `mobile-search`: the pure projection takes the session-deleted set and drops those hits; `SearchViewModel` takes `deletedPostIds` as a required input and folds it into its held state.
- `mobile-post-detail` (screen): the reply delete dialog moved out of `PostDetailReplies.kt`; both delete confirmations render from `PostDetailScreen.kt` through the shared `DeleteConfirmDialog`.
- `text-moderation-perspective-api-layer`: when a Layer-3 AutoHide lands on a post or reply its author already soft-deleted, the queue row is still written. The `is_auto_hidden` flip is still skipped. This was decided after archive (operator, #617); self-delete makes the race reachable.
- `mobile-content-report`: the own-post scenario says the card offers no "Laporkan" item, instead of "renders no report kebab". An own-post card now has a kebab that carries only "Hapus postingan".

## Impact

- **Backend:**
  - New and changed code: a new `post/PostDeleteService.kt` (service + `postDeleteRoutes`), `infra/supabase` `PostRepository` + `JdbcPostRepository` (`softDeleteOwn`), `chat/ChatRepository.listMessages` (the embed projection), `moderation/csam/CsamRepository.tombstoneAffectedPost`, `referral/ReferralGrantRepository.countInviteePosts` and `Application.kt` wiring.
  - Tests: route tests (`PostDeleteRoutesTest`), a chat projection test, and updated CSAM and referral tests.
  - No migration, no new Redis key, no new secret.
- **Mobile (`:mobile:app`, commonMain only):**
  - New: `data/post/PostDeleteRepository.kt`, `ui/timeline/TimelineDeleteController.kt` and `ui/components/DeleteConfirmDialog.kt`.
  - Changed: `PostCard`, `PostFeedList`, `TimelineActionsOverlay`, the Nearby and Global timeline VMs and screens, the post-detail VM, header and screen, the search VM and screen, the chat thread VM, screen and merge, and DI.
  - New strings in `:shared:resources`.
  - Tests: commonTest for the repository, controller and VMs, plus Robolectric screen tests.
- **Admin:** no new surface. The report queue and post-edit history read raw `posts`, so a self-deleted reported post stays reviewable and author actions still resolve (`admin-report-queue` § author resolution via `LEFT JOIN posts`).
- **Profile:** no posts list exists yet. A separate change builds the profile "Postingan" tab, and it inherits the `mobile-post-deletion` filtering and kebab requirement.
- **Retention:** soft-deleted posts are kept for 30 days and then hard-deleted (`docs/06` retention table). The sweep is not built yet; issue #548 tracks it, and it is out of scope here.
