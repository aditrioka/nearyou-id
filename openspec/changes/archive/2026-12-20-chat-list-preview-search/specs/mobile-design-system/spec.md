## MODIFIED Requirements

### Requirement: Shared generic load-more controller

The load-more lifecycle SHALL be implemented in ONE shared, Compose-free controller in commonMain (the `ui/timeline/InlineLikeController` rule-of-three precedent) — generic over the list item type — owning the appended item list, the current cursor, an `isLoadingMore` flag, an `endReached` terminal, a `loadMoreError` footer flag, and a per-instance in-flight guard. Each paginated surface's state holder (ViewModel) SHALL hold its own instance of this controller and supply a `suspend (cursor) -> <page result>` fetch lambda mapping that surface's fetch outcome to a uniform `(items, nextCursor)` page result. Surfaces MUST NOT each re-implement the append / in-flight-guard / cursor-advance / end-reached lifecycle.

#### Scenario: The controller appends, advances the cursor, and terminates on a null cursor

- **GIVEN** the shared controller seeded with a first page (cursor `c1`)
- **WHEN** `loadMore()` runs and the fetch returns a page with cursor `c2`, then a later `loadMore()` returns a page with a null cursor
- **THEN** after the first the list grows and the cursor is `c2`; after the second the list grows and the controller is `endReached` (no further fetch is issued)

#### Scenario: The in-flight guard ignores a concurrent load-more

- **GIVEN** the shared controller with a `loadMore()` in flight (suspending fetch)
- **WHEN** `loadMore()` is invoked again before the first completes
- **THEN** the fetch lambda is invoked exactly once (the second call is ignored by the in-flight guard)

#### Scenario: The paginated surfaces delegate to the shared controller

- **WHEN** inspecting the load-more implementation and the ViewModels for the Nearby, Following, Global, Notifications, post-detail-Replies, profile-posts, block-list, conversation-list, share-to-chat-picker and new-message surfaces
- **THEN** ONE shared commonMain controller class implements the append/guard/cursor/end-reached lifecycle AND each of these ViewModels delegates to its own instance of that class (no per-surface duplicate of the lifecycle)

### Requirement: A list stays pinned to the top when items are prepended

Three lists SHALL keep a viewer who is **at the top** pinned there when a data change prepends items:
- **The shared timeline feed list (`PostFeedList`)**, for example on a pull-to-refresh or on the feed reload after the viewer's own post (`mobile-post-creation` § "Successful post returns to Home and refreshes the Nearby and Global feeds").
- **The notifications list** (`mobile-notifications-list`), on a pull-to-refresh or an unread-count reload that brings in a new row.
- **The conversation list** (`mobile-chat`), on a re-read that moves a conversation to the top.

"At the top" means first visible item index 0 with scroll offset 0. Without the pin, `LazyColumn` keeps the previous first item's key in view, and the newly prepended item sits just above the viewport with only its bottom edge visible.

Every list SHALL do this through the one shared composable `PinToTopOnPrepend(listState, firstKey)` (`mobile/app/src/commonMain/kotlin/id/nearyou/app/ui/components/PinToTopOnPrepend.kt`). `firstKey` is the key of the list's first data item; a header whose key never changes does not count. The helper calls `LazyListState.requestScrollToItem(0)` from a `SideEffect`, after the new items are applied and before the remeasure, when the first key changed and the viewer was at the top. A list SHALL NOT re-implement this logic inline.

A viewer who has scrolled down SHALL keep their position, anchored on their first visible item, and SHALL NOT be jumped to the top.

#### Scenario: A viewer at the top sees a prepended post

- **GIVEN** `PostFeedList` showing posts with the viewer at the top of the list
- **WHEN** the posts change so that a new post is prepended
- **THEN** the new post is rendered fully inside the viewport at the top of the list (its unclipped top is at or below the list top)

#### Scenario: A scrolled-down viewer keeps their position

- **GIVEN** `PostFeedList` scrolled down so that a later post is the first visible item
- **WHEN** the posts change so that a new post is prepended
- **THEN** that later post is still displayed AND the prepended post is not displayed (no jump to the top)

#### Scenario: A notifications viewer at the top sees the row a refresh prepends

- **GIVEN** the notifications list showing one read row, with the viewer at the top
- **WHEN** a pull-to-refresh returns a new unread row ahead of it
- **THEN** the new row is rendered with its unclipped top at or below the list top AND the old row has moved down

#### Scenario: Every pinned list routes through the one shared helper

- **WHEN** inspecting `PostFeedList.kt`, `NotificationsScreen.kt` and `ConversationListScreen.kt`
- **THEN** each calls `PinToTopOnPrepend(...)` AND none calls `requestScrollToItem` directly
