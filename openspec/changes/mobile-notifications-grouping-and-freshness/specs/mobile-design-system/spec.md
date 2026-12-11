## RENAMED Requirements

- FROM: `### Requirement: A feed list stays pinned to the top when posts are prepended`
- TO: `### Requirement: A list stays pinned to the top when items are prepended`

## MODIFIED Requirements

### Requirement: A list stays pinned to the top when items are prepended

Two lists SHALL keep a viewer who is **at the top** pinned there when a data change prepends items:
- **The shared timeline feed list (`PostFeedList`)**, for example on a pull-to-refresh or on the feed reload after the viewer's own post (`mobile-post-creation` § "Successful post returns to Home and refreshes the Nearby and Global feeds").
- **The notifications list** (`mobile-notifications-list`), on a pull-to-refresh or an unread-count reload that brings in a new row.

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

#### Scenario: Both lists route through the one shared helper

- **WHEN** inspecting `PostFeedList.kt` and `NotificationsScreen.kt`
- **THEN** each calls `PinToTopOnPrepend(...)` AND neither calls `requestScrollToItem` directly
