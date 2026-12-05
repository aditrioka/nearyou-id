## Context

`mobile-notifications-deep-link-targets` (PR #371) made notification taps navigate. It left two cases as explicit negative guards (issue #379):

- `post_auto_hidden` with `target_type = "reply"`. `ReportService` emits it to the reply's author with `target_id = reply_id` and `body_data = {reason}`.
- `chat_message_redacted`. `ChatRedactionRepository` writes it raw, in-tx, to every active participant with `actor_user_id = NULL`, `target_type = "message"`, `target_id = message_id`, and `body_data = {conversation_id}`.

The shared resolver (`NotificationNavigation.kt`) feeds both the in-app list and the push-tap path, so this change fixes both surfaces at once.

## Goals / Non-Goals

**Goals**
- Reply-target notifications open the parent post's detail, scrolled to the reply when it is loaded.
- Redacted-chat notifications open the right thread with the correct partner identity.
- Every gone, hidden, or blocked target degrades to a non-blocking "tidak tersedia" affordance with no navigation.
- The new backend reads respect the critical invariants: `visible_*` views, bidirectional block exclusion, no coordinates, and a leak-safe 404.

**Non-Goals**
- Auto-paging the replies list to find an old reply (best-effort focus only).
- A reply highlight style (no mockup frame defines one).
- Changing the notifications wire or the `body_data` catalog.
- Changing the `chat_message` (actor present) path.
- An admin surface (none is needed: these are viewer-scoped reads).

## Standards conformance (docs/11 Pattern Registry)

| Concern | Pattern used | Fork? |
|---|---|---|
| Backend layering (§3.1) | Route → Service (`withContext(dbDispatcher)`) → JDBC repository in `:infra:supabase` / `ChatRepository` | No |
| Visibility SQL | `visible_posts` / `visible_users` + bidirectional `user_blocks` NOT-IN in ONE literal (`BlockExclusionJoinRule`), own-content author bypass (the reply-list precedent) | No |
| Leak-safe 404 | Constant body via `respondText` (single-post-read precedent) / bodiless 404 (chat-routes precedent) | No |
| Mobile data (§2.6) | ApiClient → Repository (`NotificationsFlow`) → sealed result, `CancellationException` rethrown | No |
| One-shot UI signal (§2.2) | Nullable consumed-once `StateFlow` field (`targetUnavailable`), no Channel/SharedFlow | No |
| Nav (§2.3) | Hoisted callbacks + reused NavKeys; no new NavKey (one defaulted field on `PostDetailRoute`) | No |

## Decisions

### D1 — Reply → parent post: `GET /api/v1/replies/{reply_id}/post` returns the parent's `SinglePostResponse`

The service resolves the parent id through a reply-visibility gate (`findVisibleReplyParentId`). It then calls the unchanged `PostReadService.getById`, so the parent inherits every single-post-read invariant: `visible_posts`, bidirectional block NOT-IN on the post author, the own-content self arm, and no coordinates. The mobile client decodes the response with the existing `SinglePostFullDto` (one round trip, no new DTO).

The reply gate is the canonical reply-list predicate set (`JdbcPostReplyRepository.listByPost`), keyed on `pr.id`:
- `pr.deleted_at IS NULL`
- `(vu.id IS NOT NULL OR pr.author_id = :viewer)`: shadow-ban exclusion with the author bypass.
- `(pr.is_auto_hidden = FALSE OR pr.author_id = :viewer)`: the auto-hide author bypass. This is the main case: the recipient IS the hidden reply's author.
- Bidirectional `user_blocks` NOT-IN on `pr.author_id`.

A failure at either step maps to the one constant `404 post_not_found` body. The caller learns nothing about which entity is hidden, which direction a block runs, or whether the reply exists.

Alternatives rejected:
- *Enrich `post_auto_hidden.body_data` with `post_id` at emit time.* It does not cover rows already written. It still needs the post-visibility gate at tap time, because the parent can be deleted or a block can land later. And it widens the catalog for one consumer.
- *`GET /api/v1/replies/{id}` → `{post_id}`, then a second fetch.* This needs two round trips and adds a reply resource shape nobody else consumes.

### D2 — Redacted chat → `GET /api/v1/conversations/{conversation_id}` (list-item shape)

This is the list query's SELECT narrowed with `AND c.id = ?`. It keeps the same `me.left_at IS NULL` / `other.left_at IS NULL` joins and the same `LEFT JOIN visible_users` + COALESCE masking ('akun_dihapus' / 'Akun Dihapus' / not premium). Its block posture is the same as the list's: chat history stays readable after a block (`docs/02-Product.md:234`), marked with the shipped `@allow-no-block-exclusion: chat-history-readable-after-block`.

An unknown conversation, or a caller who is not an active participant (never joined, or left), gets a bodiless `404`. The list endpoint's 404 is bodiless too, and collapsing "not a participant" into 404 hides whether the conversation exists. The messages endpoint's 403/404 split stays as it is. The endpoint has no per-endpoint rate limit, matching the list, and it is a cheap PK-scoped read.

Alternatives rejected:
- *Snapshot the partner identity into `body_data` at redaction.* The identity goes stale, the snapshot puts PII in `body_data`, and existing rows stay unresolvable.
- *Let `ChatThreadScreen` self-resolve its partner when given blank fields.* That moves resolution out of the shared pre-push resolver (a second pattern next to `chat_message`) into a ViewModel PR #615 is reworking.

### D3 — Resolver mapping

`resolveNotificationNavIntent` (pure) maps:

| Row | Intent |
|---|---|
| `target_type="post"` | `OpenPost(postId = target_id, focusReplyId = body_data.reply_id?)`. Only `post_replied` carries `reply_id`. |
| `target_type="reply"` | `OpenReply(replyId = target_id)` |
| `target_type="message"`, actor present, `conversation_id` present | `OpenChat(conversationId, actorUserId)` (unchanged) |
| `target_type="message"`, actor NULL, `conversation_id` present | `OpenRedactedChat(conversationId)` |
| `message` without `conversation_id`, unknown type | `None` |

`NotificationNavTargetResolver.resolve`:
- `OpenReply` → `flow.resolveReplyParent(replyId)`. `Resolved` → `Post(target.copy(focusReplyId = replyId))`; `Unavailable` → `Unavailable(POST)`.
- `OpenRedactedChat` → `flow.resolveConversationPartner(conversationId)`. `Resolved` → `ChatThread(...)`; `Unavailable` → `Unavailable(CONVERSATION)`.

The redacted-chat failure deliberately does NOT open a blank-partner thread the way `chat_message` does. A 404 here means the caller can no longer read the conversation, and a blank top bar over a thread the user cannot load is exactly the misleading state #379 names.

### D4 — Unavailable signal by kind

`Resolution.PostUnavailable` → `Resolution.Unavailable(kind: UnavailableTarget)`, where `UnavailableTarget` is `POST` or `CONVERSATION`. The VM's `postUnavailable: StateFlow<Boolean>` becomes `targetUnavailable: StateFlow<UnavailableTarget?>`, still consumed once via `onTargetUnavailableConsumed()`. The screen picks `notifications_post_unavailable` or the new `notifications_conversation_unavailable` ("Percakapan tidak tersedia"). The push-tap consumer treats both as "open the app, navigate nowhere" (unchanged behavior for `PostUnavailable`).

### D5 — Focused reply on post detail: scroll once, best effort

`PostDetailTarget.focusReplyId: String? = null` → `PostDetailRoute.focusReplyId: String? = null`. The field is defaulted, so back stacks serialized before this change still decode on process-death restore.

`PostDetailContent` runs one `LaunchedEffect`. When `uiState.replies` is `Content` and contains the focused id, it `scrollToItem`s that row. The row's index is the reply index plus the 3 fixed leading items (header, actions, subhead). A `rememberSaveable` flag ensures it scrolls only once; re-entry and recomposition never re-scroll.

The focus is UI-local scroll state, so it stays out of the ViewModel. It is best effort: replies are ordered `created_at DESC` and paged, so a new `post_replied` reply is always on page 1. An auto-hidden reply's age varies. A reply that is not on a loaded page leaves the list at the top. There is no highlight because frame 7 defines no focused-reply style, so no unspecified visual is invented.

### D6 — PII discipline (unchanged)

`target_id` / `conversation_id` / `reply_id` are used only as fetch path params and route payload. They are never rendered or logged, and the repository diagnostics log only status or outcome type. `PostDetailRoute.focusReplyId` is a reply UUID route key, in the same class as the `postId` already on the route. It is never rendered. The conversation read's `partner.id` is decoded by the existing DTO but never carried into the nav target (display fields only).

## Risks / Trade-offs

- **#615 overlap on `PostDetailScreen`.** The overlap is one `LaunchedEffect` plus a route field, so the rebase conflict surface is small. The rebase onto `origin/main` happens before push, and again if #615 lands mid-flight.
- **Old auto-hidden reply beyond page 1 is not focused.** Accepted (Non-Goal). The user still lands on the right post.
- **`conversation_id` existence oracle.** Collapsing non-participant into 404 removes it. Probing random UUIDs gives nothing.
- **Reply-gate oracle.** Any reply the caller cannot see, or any parent post the caller cannot see, returns the byte-identical `post_not_found` body. Integration tests pin the byte equality across causes.

## Migration Plan

No schema change and no data backfill. Old app builds never call the new routes. New builds against an old backend get a 404 → "tidak tersedia", which is graceful.

## Open Questions

None.
