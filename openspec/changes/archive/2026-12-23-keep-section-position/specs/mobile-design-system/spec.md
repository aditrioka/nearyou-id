## MODIFIED Requirements

### Requirement: Canonical list load-more (infinite-scroll) pattern

Every scrollable list surface in `:mobile:app` that paginates via a cursor SHALL implement load-more uniformly, layering a **third loading dimension** on top of the existing initial-load-vs-refresh split (§ "Canonical list loading and refresh pattern") without ever displaying two indicators of the same dimension at once:

- **Trigger.** A load-more fetch SHALL fire when the user scrolls near the end of the list — detected from `LazyListState` via `derivedStateOf` (so the read is rate-limited to composition, not computed inline every frame, per docs/11 §2.4) — and ONLY when ALL of: a next cursor is available (not end-reached), no load-more is already in flight, the initial load has completed, and no refresh is in flight. On the signed-in post feeds and the profile post lists, whose reloads can leave the user near the end of the list, the trigger SHALL also fire once when a refresh has ended and the user is already near the end, because a trigger during the refresh is refused and nobody scrolls there again.
- **Append.** A successful load-more page SHALL be **appended** to the retained list (the scrollable is NEVER torn down) and the current cursor SHALL advance to that page's `nextCursor`. Earlier pages SHALL remain.
- **End-reached.** When a page returns a null/absent cursor (or an empty page), the surface SHALL mark the list end-reached and issue NO further load-more requests; no footer spinner SHALL be shown thereafter.
- **Footer states.** While a load-more page is in flight, a load-more **footer** progress indicator SHALL be shown at the list end — and SHALL NOT be shown simultaneously with the initial-load skeleton or the pull-to-refresh indicator. On a load-more failure, a **non-destructive** load-more error footer with a retry affordance SHALL be shown while the already-loaded items REMAIN rendered (the surface MUST NOT replace the loaded list with a full-screen error); retrying SHALL re-issue the load-more for the same cursor.
- **Diagnostic discipline.** A load-more failure's diagnostic logging SHALL follow the surface's existing first-page discipline — exception **type** / HTTP **status** only, never `cause.message`, the response body, a coordinate, or a token. The load-more path MUST NOT widen logging (e.g. a load-more timeout whose message embeds a request URL carrying `?lat=&lng=` MUST be logged by type, not message).
- **List keys.** Every `items()` over a paginated list (and the footer item) SHALL declare a stable `key` + `contentType`.
- **Refresh interaction.** A pull-to-refresh (or retry) reload re-fetches the first page and SHALL reset paging state (cleared appended tail, cleared end-reached) — consistent with "pull-to-refresh re-fetches the first page".

#### Scenario: Scroll-near-end triggers exactly one load-more when eligible

- **GIVEN** a paginated list surface in the `Content` state with a non-null next cursor and no load-more in flight
- **WHEN** the user scrolls near the end of the list
- **THEN** exactly one load-more fetch is issued for the retained cursor AND no second load-more is issued while that one is in flight (the in-flight guard holds)

#### Scenario: A user already near the end gets the next page after a refresh

- **GIVEN** a post feed with the user near the end of the list
- **WHEN** a refresh starts and ends without the user scrolling
- **THEN** no load-more is requested while the refresh is in flight AND it is requested once when the refresh has ended (`PostFeedListTest.aViewerAtTheEnd_asksForTheNextPageAgain_onceARefreshIsOver`)

#### Scenario: A loaded page appends and advances the cursor

- **GIVEN** a load-more fetch returns a page of items with a new next cursor
- **THEN** the new items are appended below the existing list (earlier items retained) AND the surface's current cursor advances to the new page's cursor

#### Scenario: A null/empty page marks end-reached and stops further requests

- **GIVEN** a load-more fetch returns a null/absent cursor (or an empty page)
- **THEN** the surface marks the list end-reached, shows no footer spinner, and issues no further load-more requests even on subsequent scroll-to-end

#### Scenario: A load-more error keeps the loaded list and offers retry

- **GIVEN** a list with a loaded first page AND a load-more fetch that fails
- **THEN** the already-loaded items remain rendered AND a non-destructive load-more error footer with a retry affordance is shown (the list is NOT replaced by a full-screen error) AND activating retry re-issues the load-more for the same cursor

#### Scenario: Load-more footer never co-occurs with the skeleton or refresh indicator

- **WHEN** a load-more page is in flight
- **THEN** the load-more footer indicator is shown AND the initial-load skeleton is NOT shown AND the `PullToRefreshBox` `isRefreshing` argument is `false` (the three loading dimensions are mutually exclusive in their indicators)
