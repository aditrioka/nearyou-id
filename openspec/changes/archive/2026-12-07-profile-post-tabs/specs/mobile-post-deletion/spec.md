## MODIFIED Requirements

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
