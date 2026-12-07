# mobile-post-deletion Specification

## Purpose

The mobile own-post delete flow. A "Hapus postingan" item leads the kebab of the viewer's own posts on the Nearby and Global feeds, on the profile Postingan and Disukai lists, and on post-detail; it is gated on authorship and fails closed while the self id is unknown. It opens the shared `DeleteConfirmDialog`, which the reply delete also uses. A Koin-single `PostDeleteRepository` is the one post-DELETE call site and holds the app-wide session-deleted id set: it marks a post before the request and un-marks it on failure. Feeds therefore remove the card optimistically, search results and chat embeds drop or grey the post without a refetch, and a failed delete restores it with a snackbar. Post-detail pops back once the server confirms. All copy comes from Compose Multiplatform Resources.
## Requirements
### Requirement: One shared post-deletion seam owns the request and the session-deleted set

`:mobile:app` SHALL have exactly ONE post-delete implementation: `data/post/PostDeleteRepository`, bound as a Koin `single`.

**The request.** It SHALL wrap `DELETE /api/v1/posts/{postId}` on the shared bearer-authed `HttpClient` and map each response to exactly one member of the sealed `PostDeleteOutcome`: `204` maps to `Deleted`, and every other status or a transport failure maps to `NetworkError`. It SHALL NOT reimplement token attachment or 401 refresh; the `Auth` plugin owns those.

**The session-deleted set.** It SHALL expose `deletedPostIds: StateFlow<Set<String>>`, the ids deleted in this app process, as the app-wide fact every post-listing surface observes (`docs/11` § 2.3).

- A `delete(postId)` call SHALL add `postId` to the set BEFORE issuing the request (optimistic).
- It SHALL remove `postId` again iff the outcome is `NetworkError`.

**PII discipline.** No post content, author identity or coordinate SHALL be logged.

#### Scenario: A 204 marks the post deleted
- **WHEN** `delete("p1")` runs against a backend answering `204`
- **THEN** the outcome is `Deleted` AND `deletedPostIds` contains `"p1"`

#### Scenario: The post is marked while the request is in flight
- **WHEN** `delete("p1")` has been called and the backend has not yet answered
- **THEN** `deletedPostIds` already contains `"p1"`

#### Scenario: A failure restores the post
- **WHEN** `delete("p1")` runs against a backend answering `500`, and separately against a transport failure
- **THEN** each outcome is `NetworkError` AND `deletedPostIds` does not contain `"p1"` afterwards

### Requirement: Own feed posts offer "Hapus postingan" on the Nearby and Global feeds

The Nearby and Global feeds SHALL supply the `PostCard` `onDelete` kebab action (`mobile-post-card`) for, and only for, posts the viewer authored.

- **Authorship:** resolved in the feed ViewModel by comparing the raw timeline DTO's `authorUserId` with the `SelfUserIdProvider` id. This is the exact inverse of the shipped report and block gates, and it is fail-closed: there is no delete action while the self id is unresolved or when the post has left the loaded set. The PII-free `PostCardModel` stays UUID-free.
- **Following:** the Following feed SHALL NOT supply a delete action, because the viewer's own posts never appear there (`following-timeline`).

#### Scenario: An own post offers only the delete item
- **GIVEN** the Global feed shows a post whose `authorUserId` equals the viewer's self id
- **WHEN** the viewer opens that card's kebab
- **THEN** the menu shows "Hapus postingan" AND shows neither "Laporkan" nor a block item

#### Scenario: Another user's post offers no delete item
- **WHEN** the Nearby feed shows a post NOT authored by the viewer and the viewer opens its kebab
- **THEN** the menu does not show "Hapus postingan"

#### Scenario: No delete action before the self id resolves
- **WHEN** a feed ViewModel's self id is still unresolved (null)
- **THEN** `deleteActionFor` returns null for every post, the viewer's own included

### Requirement: Feed delete confirms, removes the card optimistically, and rolls back on failure

Selecting "Hapus postingan" on a feed card SHALL open the shared `DeleteConfirmDialog` with:

- the title "Hapus postingan ini?" (`post_delete_title`);
- the body "Postingan akan dihapus dan tidak bisa dikembalikan. Salinannya disimpan sementara untuk keperluan moderasi sesuai Kebijakan Privasi." (`post_delete_body`);
- an error-tinted confirm "Hapus" (`cta_delete`);
- a dismiss "Batal" (`cta_cancel`).

**Dismissing.** "Batal", the scrim and back SHALL close the dialog and issue no request.

**Confirming.** Confirming SHALL close the dialog and call the shared `PostDeleteRepository.delete` with the network leg under `withContext(NonCancellable)` (`docs/11` § 2.2 must-complete writes). The card SHALL disappear from the feed immediately, through the session-deleted set.

**Failure.** On `NetworkError`:

- the card SHALL reappear at its original position (it was never removed from the retained outcome);
- a one-shot snackbar "Gagal menghapus postingan. Coba lagi." (`post_delete_failed`) SHALL show;
- the snackbar state SHALL be held as nullable/boolean state cleared by a shown-callback, with no `Channel`/`SharedFlow` bus.

**One controller.** The delete-flow state (the dialog target and the one-shot failure) SHALL exist exactly once, in a shared `ui/timeline/TimelineDeleteController` instantiated per feed ViewModel (the `TimelineBlockController` precedent).

#### Scenario: Cancelling the dialog issues no request
- **WHEN** the viewer picks "Hapus postingan" on their own card and then taps "Batal"
- **THEN** the dialog closes AND no `DELETE` request is issued AND the card remains

#### Scenario: Confirming removes the card immediately
- **WHEN** the viewer confirms "Hapus" for their own post P on the Global feed
- **THEN** P is absent from the feed's `uiState` content before the backend answers AND exactly one `DELETE /api/v1/posts/{P}` is issued

#### Scenario: A failed delete restores the card and shows the failure snackbar
- **WHEN** the confirmed delete of P resolves `NetworkError`
- **THEN** P is present in the feed's `uiState` content again at its original index AND the one-shot `post_delete_failed` message is shown once and cleared after showing

#### Scenario: One shared feed delete-flow implementation
- **WHEN** inspecting the mobile source tree
- **THEN** the feed delete-flow state machine is defined once (`ui/timeline/TimelineDeleteController`) and instantiated by the Nearby and Global feed ViewModels and (since `profile-post-tabs`) the profile list ViewModel over the shared `PostDeleteRepository`

### Requirement: Post-detail offers "Hapus postingan" for the viewer's own post and pops back once deleted

The post-detail top-bar post kebab SHALL show "Hapus postingan" (`post_delete_action`) as its first item iff the post is the viewer's own, using the server-authoritative `isAuthor` from the single-post freshness read (the Edit gate). It SHALL be absent on a non-authored post and while `isAuthor` is unresolved.

**Dialog.** Selecting it SHALL open the same shared `DeleteConfirmDialog` with the same copy as the feeds. Dismissing it SHALL issue no request.

**Confirming.** Confirming SHALL close the dialog, claim an in-flight guard (a second confirm while in flight is a no-op), and call `PostDeleteRepository.delete` under `NonCancellable`.

- `Deleted` SHALL raise a one-shot pop-back state the screen consumes to leave post-detail. The post is already absent from the feeds through the session-deleted set.
- `NetworkError` SHALL keep the viewer on post-detail and show the one-shot `post_delete_failed` snackbar.

#### Scenario: Own post shows the delete item; another user's post does not
- **WHEN** post-detail opens the viewer's own post (`isAuthor = true`) and, separately, another user's post (`isAuthor = false`)
- **THEN** the first post kebab lists "Hapus postingan" first AND the second lists no "Hapus postingan"

#### Scenario: A confirmed delete pops back
- **WHEN** the viewer confirms deleting their own post on post-detail and the backend answers `204`
- **THEN** exactly one `DELETE /api/v1/posts/{postId}` is issued AND the screen pops back

#### Scenario: A failed delete stays on post-detail with a message
- **WHEN** the confirmed delete resolves `NetworkError`
- **THEN** the screen does not pop back AND the `post_delete_failed` snackbar shows once

#### Scenario: A double confirm issues a single request
- **WHEN** the delete is confirmed twice before the first request completes
- **THEN** exactly one `DELETE` request is issued

### Requirement: Every post-listing surface drops session-deleted posts

Every mobile surface that renders a list of posts SHALL project its `uiState` with the posts in `PostDeleteRepository.deletedPostIds` filtered out. Filtering happens at projection time; raw outcomes and paging cursors are unchanged. A post deleted anywhere in the app SHALL therefore disappear from every live list without a refetch.

- **Surfaces:** the Nearby feed, the Global feed, the search results, and (since `profile-post-tabs`) the profile "Postingan" list and the self profile's "Disukai" list. The profile lists also offer the own-post "Hapus postingan" kebab action through the shared `TimelineDeleteController` (`mobile-profile-post-tabs`).
- **Cap and empty copy:** each surface SHALL decide its non-content state from the raw page.
  - A page emptied only by session deletions SHALL project the surface's empty state.
  - It SHALL never project the hourly-cap copy reserved for a server-empty `upsell.hard` page.
- **Later:** any future post-listing surface SHALL adopt the same filter (and, where it lists the viewer's own posts, the own-post "Hapus postingan" kebab action) when it is built.
- **Exception:** the Following feed needs no filter, because it never contains the viewer's own posts.

#### Scenario: Deleting from post-detail removes the post from the feed and search behind it
- **GIVEN** the viewer's own post P is loaded in the Global feed AND in a search-results list
- **WHEN** the viewer opens P, deletes it, and post-detail pops back
- **THEN** neither the Global feed nor the search results show P AND no timeline or search refetch was issued

#### Scenario: A list emptied by deletion shows its empty state
- **WHEN** the only loaded post of the Nearby feed is deleted
- **THEN** the Nearby `uiState` projects the feed's empty state, not an empty content list

#### Scenario: A Global page emptied by deletion is not shown as the hourly cap
- **GIVEN** a loaded Global page whose `upsell` flags `hard` AND whose only post is P
- **WHEN** P is deleted
- **THEN** the Global `uiState` projects `Empty`, not `HardLimit`

#### Scenario: Deleting from post-detail removes the post from the profile lists
- **GIVEN** the viewer's own post P is loaded in their profile "Postingan" list AND in their "Disukai" list
- **WHEN** the viewer deletes P from post-detail (or from the Global feed)
- **THEN** neither profile list shows P on return AND no profile-list refetch was required to remove it

### Requirement: Post-detail and chat follow the session-deleted set

A post-detail SHALL pop back when its own post id enters `deletedPostIds` while it is not the post-detail issuing that delete. This covers a second post-detail of the same post lower on the back stack, which would otherwise keep rendering live affordances for a deleted post. The post-detail that issues the delete SHALL ignore the set while its request is in flight, and pops back only on `Deleted` (the post-detail requirement above).

The chat thread SHALL project an embed whose `embedded_post_id` is in `deletedPostIds` as a null id, so its card renders the deleted state (`mobile-chat-embedded-posts`).

Observing VMs SHALL take the set as a `StateFlow<Set<String>>` constructor parameter. Only VMs that issue the delete take `PostDeleteRepository`.

#### Scenario: A stale post-detail of the deleted post pops back
- **GIVEN** two post-detail entries for post P on the back stack
- **WHEN** the upper one deletes P and the backend answers `204`
- **THEN** the upper one pops back on `Deleted` AND the lower one pops back as P enters the session-deleted set

#### Scenario: The deleting post-detail does not pop before the result
- **WHEN** a post-detail confirms deleting P and the request is still in flight (P already in the session-deleted set)
- **THEN** that post-detail has not popped back

### Requirement: One shared delete confirmation dialog serves reply and post deletion

The own-reply delete dialog and the post delete dialog SHALL both render through ONE shared composable, `ui/components/DeleteConfirmDialog`, parameterized by title, body and test tag. It provides an error-tinted `cta_delete` confirm and a `cta_cancel` dismiss.

The reply dialog SHALL keep its shipped copy (`post_detail_reply_delete_title` / `post_detail_reply_delete_body`) and its test tag. All post-delete copy SHALL come from `:shared:resources` Compose Multiplatform Resources: `post_delete_action`, `post_delete_title`, `post_delete_body` and `post_delete_failed`. No hardcoded UI string literal is allowed.

#### Scenario: The reply delete dialog is unchanged after the extraction
- **WHEN** the viewer opens the delete dialog on their own reply
- **THEN** it shows the shipped reply title and body under the shipped `postDetailDeleteReplyDialog` test tag AND confirming deletes the reply as before

### Requirement: Test coverage for mobile post deletion

The change SHALL add:

- **commonTest:**
  - `PostDeleteRepository` (204, non-204 and transport mapping; optimistic mark; rollback).
  - `TimelineDeleteController` (dismiss, confirm and failure one-shot).
  - The Nearby and Global ViewModels (own-post-only `deleteActionFor` with the fail-closed gate; optimistic removal; rollback restoring the original index; empty-state projection).
  - `PostDetailViewModel` (`isAuthor` gate; pop-back on `Deleted`; failure one-shot; double-confirm guard; stale-copy pop-back; no pop while its own delete is in flight).
  - `SearchViewModel` (session-deleted filtering).
  - The Global cap-copy projection (a page emptied by deletion is `Empty`, not `HardLimit`).
  - The chat merge (a deleted copy wins) and `ChatThreadViewModel` (a session-deleted embed renders deleted).
- **Robolectric `*ScreenTest`:**
  - `PostCard` (the delete item renders, routes, and is gated per the `mobile-post-card` scenarios).
  - A feed screen (own-post kebab → dialog → card removed).
  - `PostDetailScreen` (own-post delete item present / non-authored absent; confirm → pop-back; the reply dialog still under its tag).
- **Execution:** every screen test stays in the Release-variant `*ScreenTest` exclude, and the suite also runs under `:mobile:app:iosSimulatorArm64Test` for the commonTest set.

#### Scenario: The mobile deletion suite runs in the gate
- **WHEN** `:mobile:app:testDevDebugUnitTest`, `:mobile:app:testDevReleaseUnitTest` and `:mobile:app:iosSimulatorArm64Test` run
- **THEN** the tests above execute and pass

