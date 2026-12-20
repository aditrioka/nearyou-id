## Context

`GET /api/v1/conversations` returns `{conversation, partner, unread_count}` per row from one shared SELECT, `CONVERSATION_LIST_SELECT`, which the by-id read reuses. The repository's own KDoc warns that a last-message preview "needs its own block AND shadow-ban predicate: the rule will not flag its absence". The endpoint already returns `next_cursor`; the app ignores it.

`listMessages` defines what a caller may read in a thread: every message except those of a shadow-banned sender other than the caller. History stays readable after a block (`docs/02` § 5). A redacted message returns no content.

Constraints:
- Shadow-ban safety, block enforcement and the redaction rule are code-level invariants (`openspec/project.md` § Coding Conventions).
- `docs/11` § 2.2: one `uiState` per ViewModel through `stateIn`; a text field must not read its value through an asynchronous `combine().stateIn` hop.
- `mobile-design-system`: one shared load-more controller, one shared pin-to-top helper, one list-state kit.

## Goals / Non-Goals

**Goals:**
- The list shows the newest message the thread would show, and nothing the thread would hide.
- A person can be found by name or username among all of the caller's conversations, not only the loaded ones.
- Every conversation is reachable from the list and from the share picker.
- A conversation can start from the list.
- Opening a chat without writing leaves no trace in the other person's list.

**Non-Goals:**
- Message-text search (left out of STG-9 by the operator).
- Finding people the caller does not follow from "Pesan baru". Username search stays a Premium feature (`premium-search`).
- A search field inside "Pesan baru".
- Live list updates while the list is open. It stays pull / resume refreshed, as today.
- Changing which conversations with messages are listed. A conversation whose only messages come from a shadow-banned partner is still listed with the masked identity, as the existing requirement says. It now shows no preview and no time.

## Layers (docs/12)

| Layer | In this change |
|---|---|
| Backend | `last_message` on both conversation read paths, `q` and the empty-conversation rule on the list. |
| Mobile | Preview, search, paging, new-message button and screen, on Android and iOS from commonMain. |
| Admin | **N/A.** The preview is a participant's view of their own thread. Chat moderation has its own redaction viewer. |

Every read path that returns a conversation row carries `last_message`: the list and the by-id read share the query. The create-or-return response (`{conversation, participants}`) is a different shape with no partner or unread data, and is unchanged. The share-to-chat picker renders the same row and gets the preview with it.

## Decisions

### D1 — The preview is a lateral read over the finished page

The shared SELECT is wrapped: the inner query keeps its filters, ORDER BY and LIMIT; the outer query joins one message per returned row.

```sql
SELECT page.*, lm.content AS lm_content, lm.is_own AS lm_is_own,
       lm.is_redacted AS lm_is_redacted, lm.created_at AS lm_created_at
  FROM ( <CONVERSATION_LIST_SELECT + WHERE + ORDER BY + LIMIT> ) page
  LEFT JOIN LATERAL (
    SELECT CASE WHEN cm.redacted_at IS NULL THEN LEFT(cm.content, 100) END AS content,
           cm.sender_id = page.viewer_id AS is_own,
           cm.redacted_at IS NOT NULL AS is_redacted,
           cm.created_at
      FROM chat_messages cm
     WHERE cm.conversation_id = page.conv_id
       AND (cm.sender_id = page.viewer_id
            OR NOT EXISTS (SELECT 1 FROM users su
                            WHERE su.id = cm.sender_id AND su.is_shadow_banned = TRUE))
     ORDER BY cm.created_at DESC, cm.id DESC
     LIMIT 1
  ) lm ON TRUE
 ORDER BY page.conv_last_message_at DESC NULLS LAST, page.conv_created_at DESC, page.conv_id DESC
```

- **Same sender filter and same order as `listMessages`**, so the preview is always the message at the bottom of the opened thread. No second visibility rule exists.
- **No block predicate, on purpose.** After a block the thread stays readable, so its last line may stay in the list. The wrapper function carries `// @allow-no-block-exclusion: chat-history-readable-after-block`. `unread_count` still drops to 0, so the preview is not bold.
- **Redacted content never leaves the database.** The `CASE` drops it in SQL. `redaction_reason` is not selected.
- **Cost:** one `chat_messages_conv_idx` probe per returned row. Joining before the LIMIT would probe every conversation the caller has.
- **Alternatives:** a denormalised `last_message_preview` column needs a migration, must be rewritten on redaction and on a shadow ban, and differs per viewer. A second query per page breaks the one-statement contract that a test pins. Both rejected.

### D2 — Wire shape: one optional object, no new identifiers

```json
"last_message": { "content": "Nanti aku kabari lagi ya", "created_at": "…", "is_own": true, "is_redacted": false }
```

- Item level, beside `unread_count`. Absent when no message is visible to the caller.
- `content` is absent when the message is redacted, or when it is a shared post without text. `chat_messages` forbids a fully empty message, so "no content and not redacted" means a shared post. No extra field is needed.
- `is_own` instead of a sender id: the client needs the "Kamu:" prefix, not a user UUID.
- The text is cut to 100 characters, the limit `docs/03` sets for the push preview. A full 2,000-character message has no use in a one-line row.

### D3 — The row time comes from the preview message

The row now shows `last_message.created_at` instead of `conversation.last_message_at`, so the time and the text always belong to the same message. Order and cursor stay on `conversation.last_message_at`: they are an index-free sort today, and changing them would make the keyset depend on the viewer.

### D4 — Search is a filter on the list query

U+0000 is dropped (Postgres cannot store it, the `ContentLengthGuard` rule), then `q` is trimmed, checked against 60 Unicode code points (the width of `username`, the wider column), NFKC-normalised, stripped of one leading `@` and trimmed again. The length is checked before NFKC, which can lengthen a string, so the app's own 60-character cap always passes. Too long returns `400 invalid_request`. A blank result means no filter. The match is `strpos(LOWER(column), LOWER(q)) > 0` on `username` and `display_name` of the joined `visible_users` row. `strpos` is literal, so there is no wildcard to escape.

- The join is `visible_users`, so a hidden partner has NULL names and never matches. The placeholder text is added later by `COALESCE` and is not searched. A search can not confirm who is behind "Akun Dihapus".
- The scan is bounded by the caller's own participations (`conversation_participants_user_active_idx`). No text index is needed.
- `q` combines with the cursor. The client sends the same `q` with each page.
- Not rate-limited, like the list it filters.
- **Alternative:** filter the loaded rows in the app. It would miss every conversation that is not loaded yet, and paging exists because those are reachable only by scrolling.

### D5 — An empty conversation belongs to its creator

The list adds `(c.last_message_at IS NOT NULL OR c.created_by = :viewer)`. This is option 1 of #489. `last_message_at` is set by the first send in the same transaction, so the row appears for the other person together with the first message.

The by-id read does not get this rule. It serves deep links and the thread header, the caller is a participant, and answering 404 for a conversation the caller can open would be wrong.

### D6 — One ViewModel state, one load at a time, a search supersedes it

`ConversationListViewModel` keeps `_outcome`, `initialLoad` and adds `activeQuery` (the query the held outcome belongs to). `uiState = combine(_outcome, initialLoad, activeQuery)` stays the only screen state, with one new member `NoMatches(query)` for an empty search result.

- The field text is its own `MutableStateFlow` exposed with `asStateFlow()`, so typing never waits for a combine. It is capped at 60 code points with the existing `SearchQueryGuard.cap`, which gains a limit parameter (its default stays the post search's 100), so the server never rejects it. The HTTP client's debug log masks the value of `q`, for this list and for the post search alike; `mobile-search` drops its note that `q` stays visible.
- A change of the trimmed text waits 300 ms, then cancels any running list read, resets load-more, clears the outcome (the list shows the standard loading state, as the search screen does) and loads page 1 for the new query. Clearing the field does the same without the wait.
- A search cancels the running load job, and only the current job touches the shared flags (`initialLoad`, `isRefreshing`, the rows cleared during a load). A cancelled read cannot then clear the flags of the read that replaced it.
- Starting a search sets `isRefreshing` to false and never raises it, so the loading state and the pull spinner are never shown together.
- Text equal to the active search cancels a pending wait. Otherwise "r" typed and deleted would still filter the list under an empty field.

### D7 — A silent re-read covers every row on screen

Today a return to the list replaces the outcome with page 1. With paging that would throw away rows and the scroll position. A silent re-read now follows the cursor until it holds at least as many rows as the list on screen, then replaces the outcome in one step. For almost everyone that is still one request.

Merging a fresh page 1 into the retained rows was the alternative. It costs one request whatever the depth, but a row past page 1 would keep its old text after a moderator removed the message, or a partner's name after a shadow-ban, until a pull-to-refresh: neither change moves the row. Moderated text must not outlive a return to the list, so the extra requests are the better trade.

A load-more may still start or finish while the re-read runs. `ProfilePostsViewModel` blocks that, but there the end-of-list trigger would be lost: it fires once, when the end comes into view. The re-read looks at the current row count after each page, so appended rows are covered too. If a load-more is still in flight when the re-read lands, its cursor belongs to the replaced list: it is dropped (`LoadMoreController.reset()`) and issued again. The same happens for a page that had failed, and for a list that had ended and has a further page now, because that trigger will not fire again for the same rows.

The profile post lists solve the same question the other way: `ProfilePostsViewModel.refresh()` skips the silent re-read once a page was appended (`mobile-profile-post-tabs`). A post list can wait for a pull. A conversation list cannot: skipping would leave unread badges wrong on the main path, open a chat and come back. `docs/11` § 2.3 gets one line that names both choices and when to use which.

A pull-to-refresh still resets to page 1 (the canonical pattern).

The list also uses `PinToTopOnPrepend`. After sending from the third row, that row moves to the top, and without the pin `LazyColumn` would leave it just above the visible area.

### D8 — "Pesan baru" reuses the follow list read and the create-or-return call

`NewMessageRoute` is a parameterless root-stack route. Its ViewModel reads `FollowListFlow.load(ownId, Following, cursor)` through `LoadMoreController` and renders the shared `UserRow`. A tap calls `ChatFlow.createOrReturn`, and the outcome uses the mapping the post card already uses (`timelineChatMessage`). On success the picker pops and the thread is pushed, so back returns to the list, as the share picker does.

A picked person who already has a conversation gets that conversation. D5 covers the one who backs out without writing.

### D9 — The search field is extracted, not copied

The search screen and the Pesan list need the same field: leading search icon, trailing clear button, one line, `ImeAction.Search`. It moves to `ui/components/SearchField.kt` and both call it. The Pesan list uses the frame's pill shape on `surfaceContainerHigh` without an underline. Height is the Material 3 minimum of 56 dp, not the frame's 48: a fixed 48 dp would clip the text and break with a larger font size.

## Standards conformance (docs/11)

- State holder: one `uiState` through `stateIn(WhileSubscribed(5_000))`; one-shot events as nullable state cleared by a callback (§ 2.2). No deviation.
- Navigation: a `@Serializable` root-stack key registered in `navSavedStateConfiguration` (§ 2.3).
- Data: the existing `ApiClient → Repository → Flow` seam; `loadFirstPage()` becomes `loadPage(query, cursor)` (§ 2.6).
- Backend: route → service → repository on the bounded dispatcher, one statement per list read (§ 3).
- Pattern Registry: one addition. § 2.3 registers the silent `ON_RESUME` re-read but not its paged case; this change adds that line (D7).

## Risks / Trade-offs

- **[A shadow-banned partner who sends many messages makes the preview probe walk past them]** → the walk is bounded by that one conversation and uses the index. Same cost as opening the thread.
- **[The row order follows `last_message_at`, the shown time follows the preview]** → accepted. The order is unchanged.
- **[A user who scrolled far costs one request per loaded page on each return]** → one indexed statement each, sent one after another, and only while that list is open.
- **[A new empty conversation sorts at the end of a list longer than one page]** → existing order (`NULLS LAST`). It moves to the top with its first message.

## Migration Plan

Additive wire, no schema change. The backend deploys first. An older app ignores `last_message`. The newer app against an older backend shows the handle line without a time until the backend follows. Rollback is a revert.

## Open Questions

None. The operator settled the scope on 2026-12-18.
