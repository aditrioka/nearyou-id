## Context

`conversation_participants.last_read_at` was created in V15 for this purpose but is never written or read. The shipped `GET /api/v1/conversations` returns `{conversation, partner}` per row with no unread signal. The mobile list (`ConversationListScreen`, mockup frame 2) shows the partner and the last-message time but not the frame's unread count badge. The thread (`ChatThreadViewModel`) merges REST history, optimistic sends and realtime inbound, and never tells the server it was read.

Constraints:
- Block enforcement and shadow-ban safety are code-level invariants (`openspec/project.md` § Coding Conventions).
- Chat history stays readable after a block (`docs/02` § 5), so the list itself is not block-filtered.
- `listMessages` hides a shadow-banned sender's messages from everyone but the sender.

## Goals / Non-Goals

**Goals:**
- Show a per-row unread count with no extra request per row.
- Mark a conversation read for the caller when the thread is open, including messages that arrive while it is open.
- Clear the badge when the user comes back to the list.

**Non-Goals:**
- Read receipts: showing a partner whether you read their message. The partner's `last_read_at` is never serialized. (#590 leftover.)
- A total chat-unread badge on the app shell or a launcher icon.
- Search, presence, typing (#590).
- Realtime list updates: the list stays pull/resume-refreshed.

## Layers (docs/12)

| Layer | In this change |
|---|---|
| Backend | `PATCH /api/v1/chat/{id}/read` + `unread_count` on both conversation read paths (`GET /conversations`, `GET /conversations/{id}`). |
| Mobile | Row badge + thread mark-read + list clear/refresh. |
| Admin | **N/A.** Unread state is per-user UI state with no moderation or ops use. The admin chat-redaction viewer reads messages, not participant read state. No deferred layer. |

Every read path that returns a conversation row carries `unread_count`: the list and the by-id read share `CONVERSATION_LIST_SELECT`. The create-or-return response (`{conversation, participants}`) is a different shape that carries no partner or unread data, and is unchanged.

## Decisions

### D1 — `unread_count` is a correlated subquery inside the shared list SELECT

Add one projected column to `CONVERSATION_LIST_SELECT`, so the list and the by-id read get it together and cannot drift:

```sql
CASE
  WHEN EXISTS (SELECT 1 FROM users su
                WHERE su.id = other.user_id AND su.is_shadow_banned = TRUE)
    OR EXISTS (SELECT 1 FROM user_blocks ub
                WHERE (ub.blocker_id = me.user_id    AND ub.blocked_id = other.user_id)
                   OR (ub.blocker_id = other.user_id AND ub.blocked_id = me.user_id))
  THEN 0
  ELSE (SELECT COUNT(*) FROM (
          SELECT 1 FROM chat_messages cm
           WHERE cm.conversation_id = c.id
             AND cm.sender_id <> me.user_id
             AND cm.redacted_at IS NULL
             AND cm.created_at > COALESCE(me.last_read_at, '-infinity'::timestamptz)
           LIMIT 100) unread)
END AS unread_count
```

- **Partner-only:** `sender_id <> me.user_id`, which in a 1:1 conversation is the partner. Own messages never count. The inequality is deliberate: no index serves it, so the planner cannot pick `chat_messages_sender_idx` and walk the partner's sends in every other conversation (an abusive partner could otherwise slow the caller's list).
- **Redacted messages don't count.** A moderator-removed message has no content to read; a badge for a placeholder misleads.
- **Block → 0**, in either direction, with the canonical bidirectional `user_blocks` pair. The list still surfaces the conversation (history-readable contract unchanged). After a block nobody can send, so the badge would only nudge the user toward someone they blocked. It also shows no message the viewer can't already see. Zeroing on a block where the partner blocked the viewer reveals nothing new: the viewer's send already returns 403.
- **Shadow-banned partner → 0.** Same raw-`users` predicate `listMessages` uses (`is_shadow_banned = TRUE`), so the count can never exceed what the thread shows. A non-zero count for a hidden sender would be a shadow-ban oracle. A deleted (non-shadow-banned) partner's messages still count, as the thread still shows them.
- **Capped at 100** (`LIMIT 100` inside the count). The cap bounds the rows counted, not the rows walked: the walk covers this conversation's messages since `last_read_at` (the caller's own sends and redacted rows included) until 100 partner messages match. The client renders `>99` as "99+".
- **Index:** `chat_messages_conv_idx (conversation_id, created_at DESC)` gives a range scan on `created_at > COALESCE(last_read_at, '-infinity')`. The bound must stay sargable: an `IS NULL OR created_at > …` form puts `created_at` in a per-row filter and walks the whole history of a caught-up conversation. A DB test pins the index condition. No migration, and no V46 claim.
- **Alternatives:**
  - `LEFT JOIN LATERAL` with an aggregate is equivalent but harder to read.
  - A separate `GET /chat/unread-counts` endpoint costs the client a second request and a merge.
  - A denormalized counter column needs a migration, write-path increments and a backfill. All for 50-row pages.

### D2 — Mark-read is `PATCH /api/v1/chat/{conversation_id}/read`, one UPDATE, `204`

```sql
UPDATE conversation_participants
   SET last_read_at = GREATEST(last_read_at, NOW())
 WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
```

- `GREATEST` ignores NULL, so the first write sets `NOW()`, and the value never moves backwards.
- 1 row → `204`. 0 rows (unknown conversation, never a participant, or left) → bodiless `404`. One statement, and the two 404 cases can't be told apart, which matches `GET /conversations/{id}`. The older messages route's 403-vs-404 split is not copied.
- Verb and shape mirror `PATCH /api/v1/notifications/{id}/read` → `204`.
- No block check: marking your own row read is harmless and history stays readable.
- No rate limit, like the chat GETs. It is an idempotent single-row UPDATE scoped to the caller's own row, with no fan-out, notification or broadcast.
- **Server clock, not a client-supplied bound.** The trade-off is in Risks.

### D3 — The thread marks read after each successful history load and each partner realtime message

`ChatThreadViewModel` calls `ChatFlow.markRead(conversationId)` in two places:
- **After every `ChatThreadOutcome.Loaded` from `resyncFirstPage`.** The initial load, every resubscribe resync and a pull-to-refresh all cover what the user now sees. A failed load does not mark read, because the user saw nothing.
- **On every realtime inbound whose `senderId` ≠ viewer.** This is the open-thread case: a message that arrives while the thread is shown is read.

Burst-safe: an in-flight call plus one pending flag conflate a burst into at most one trailing PATCH. All of this runs on `viewModelScope`'s main dispatcher, so no lock is needed.

The network leg runs under `withContext(NonCancellable)` (docs/11 §2.2 must-complete writes): a back press right after the history loaded still lands the write.

A failure is logged by status only, with no UI and no retry. The next load or inbound retries naturally.

### D4 — The list clears the opened row locally and re-reads on resume

- `ConversationListViewModel.onThreadOpened(conversationId)` rewrites the retained `Loaded` outcome with that item's `unreadCount = 0`. The screen calls it before the hoisted `onOpenThread`. The badge is already gone when the user comes back. A page-1 read in flight at the tap was issued before the thread's PATCH, so the rows tapped meanwhile stay zeroed when it lands. Only one page-1 read runs at a time (construction, pull or silent re-read), so results never land out of order.
- `onResumed()`, forwarded from `LifecycleEventEffect(ON_RESUME)`, skips the first resume, which the init load covers. Later resumes run a silent page-1 reload: no pull indicator, list stays mounted. This is the docs/11 §2.3 "data the overlay itself edited" pattern (silent `ON_RESUME` re-read), and the `AppShellViewModel.onResumed` first-skip idiom. The server's counts then replace the local edit, which also picks up messages that arrived in other conversations.
- The single `uiState = combine(_outcome, initialLoad).stateIn(...)` and the pure `conversationListUiState` stay unchanged. The local clear edits `_outcome`, so no third flow is added.
- The share-to-chat picker reuses `ConversationRowItem` and the same projection, so its rows show the same badge. The picker doesn't call `onThreadOpened`: sharing opens the thread through the share flow, and the list's resume re-read covers it.

### D5 — Badge rendering

The frame-2 annex (`mockup-measure.sh … 2`):
- Unread row: the time is `primary` + w700.
- `.count`: an 18dp pill, `primary` bg, `on-primary` 11px w700, gap 6dp under the time.
- The read-row time stays `on-surface-variant` w500.

The caption names "badge jumlah belum dibaca (primary)". Docs/11 §2.8 says the M3 component owns the metrics, so the badge is M3 `Badge` (with content) with `containerColor = primary` / `contentColor = onPrimary`, in a trailing `Column(spacedBy(6.dp), horizontalAlignment = End)` under the time. The frame bolds the unread *preview* line. The wire carries no message preview (the second line is the handle), so the handle stays unstyled. Strings: `chat_unread_overflow` ("99+"), and `chat_unread_count_a11y` ("%1$d pesan belum dibaca") / `chat_unread_count_overflow_a11y` ("Lebih dari 99 pesan belum dibaca") as the badge's `contentDescription`, so a screen reader never hears an exact count the badge doesn't show.

### Standards conformance

- **Backend layering (docs/11 §3.1):**
  - Routes parse, authenticate and respond.
  - `ChatService.markRead` passes through.
  - `ChatRepository` owns the SQL.
  - The DTO lives with the routes.
- **JDBC (docs/11 §3.2):** one connection per call, a single statement, no N+1. The list stays one query.
- **Mobile data layer (docs/11 §2.6):**
  - `ChatMessagesApiClient.markRead` (HTTP).
  - `ChatRepository.markRead` (status mapping + diagnostic log).
  - `ChatFlow` interface → ViewModel.
  - The ViewModel never touches the ApiClient.
- **State (docs/11 §2.2):**
  - The list keeps its single `uiState` `stateIn` projection plus the separate `isRefreshing` (the shipped list shape).
  - The thread's mark-read is a must-complete write under `NonCancellable`.
- **Navigation/refresh (docs/11 §2.3):** silent `ON_RESUME` re-read in the screen's VM (registered pattern, first-resume skip as in `AppShellViewModel`).
- **Realtime seam (docs/11 §2.6):** the mark-read hangs off the existing inbound collector. No parallel seam.
- **No new pattern and no Pattern Registry amendment.**

## Risks / Trade-offs

- **[A message committed just after a mark-read can count as read]**
  - Cause: `created_at` is the send transaction's start time, so a send that started before the mark-read's `NOW()` but commits after it lands at or below `last_read_at`.
  - Window: the send transaction's length (milliseconds). The open thread still receives that message by realtime, so the user sees it.
  - Mitigation: accepted. Upgrade path: the client passes the newest rendered message id, and the server bounds `last_read_at` by that message's `created_at`.
- **[Background marking]** A realtime message that arrives while the app is backgrounded with the thread on top is marked read. The user returns to that open thread, so it is visible on return. Accepted.
- **[NULL `last_read_at` on existing data]** Pre-existing staging conversations show their partner messages as unread until opened. Pre-launch synthetic data; no backfill.
- **[Stale reload race]** The list's resume GET can overtake a thread PATCH, and the opened row's badge then shows until the next resume. Two cases remain:
  - a partner message arrives just before the back press, and its PATCH lands after the list's GET;
  - the history-load PATCH is slower than the user's back press.

  A read already in flight at the tap is handled: the rows tapped meanwhile stay zeroed. Both remaining windows are one RTT wide, and the next return corrects them. Accepted.

## Migration Plan

None. No schema change; the route and the field are additive. Rollback = revert. `last_read_at` values written meanwhile are harmless.

## Open Questions

None. Unread semantics for redaction, block and shadow-ban are decided in D1.
