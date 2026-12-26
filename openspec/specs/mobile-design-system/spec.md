# mobile-design-system Specification

## Purpose

`mobile-design-system` is the cross-cutting Material 3 substrate contract for `:mobile:app` — the durable, screen-agnostic rules every authenticated screen inherits so that atomic per-screen changes stay visually and architecturally sound instead of each reinventing (and drifting on) its own layout, loading, icon, and copy conventions. It governs: single-`Scaffold` window-inset ownership (the app shell owns the only inset-applying `Scaffold`, running edge-to-edge; all section/feed/screen content is inset-free; the guest home is a second shell under the same rule, never composed together with the first), the Material 3 icon set as the canonical navigation/action/card affordance (bundled vector drawables, not placeholder dots), the one 48 dp top bar component, how bottom sheets open and close, readable bottom-bar icons and tab labels in both states, the canonical list loading/refresh pattern (initial-load skeleton vs. refresh-over-retained-content, never two progress indicators), the shared list pieces (flat rows with a thin line, the compact user row, and one look for empty, failed and read-limit states, centered between the tabs and the bottom bar), the one snackbar host that TalkBack and VoiceOver announce, relative-age time labels for post, reply and notification times (`relativeAgeLabel` since `mobile-relative-age-timestamps`: a compact "5 mnt" / "2 j" / "Kemarin" / "3 hr" / date form and a sentence "5 menit lalu" form, re-read once a minute while visible), and the single-language Bahasa Indonesia rule. Future screen capabilities (profile, following feed, chat, search, settings) MODIFY-by-consuming these requirements rather than re-deriving them; the human-readable companion is `docs/03-UX-Design.md` § "Material 3 Design System / Foundation".
## Requirements
### Requirement: The app shell owns a single Scaffold and window insets

The authenticated `:mobile:app` surface SHALL apply window insets in exactly **one** place: the app section shell's `Scaffold` (`AppShellScreen`), running edge-to-edge (the Android entry's `enableEdgeToEdge()` plus the shell `Scaffold`'s `contentWindowInsets`). In a tablet window the horizontal insets are the exception: the navigation host applies and consumes them around the side bar and the page column (`mobile-app-scaffold` § "A tablet window shows pages in one column"), so the shell and every page below find none left. There the feeds are the exception at the bottom edge: their posts run on behind the system navigation area, while a feed's message and every other section end above it (`mobile-home-tab-host` § "The bars hide while a feed is read"). For the **shell-rendered section surfaces**, the shell `Scaffold`'s `topBar` slot hosts the Home section's logo bar (`mobile-home-tab-host` § "Bottom navigation is a top-level section shell"). A section other than Home MAY place the shared top bar (§ "One 48 dp top bar for every screen") as the first element of its own body: the shell has consumed the system-bar insets there, so the bar adds none and insets stay applied exactly once. No other top app bar SHALL be used in the shell body. Root-stack **overlay** screens pushed above `HomeRoute` (e.g. `PostDetailScreen`'s back bar, audit rationale 06-#4) are outside the shell body and continue to own their own surface chrome; this requirement governs the shell and everything rendered inside its body. The **guest surface** follows the same rule with its own owner: `GuestHomeScreen` (`mobile-guest-browse`) declares the only `Scaffold` and top app bar of the guest home, and its feed content is inset-free. The two shells are never composed together. Every composable rendered inside the shell body — section content, the Home feed tab host, and each feed/timeline screen — SHALL be **inset-free**: it MUST NOT wrap its body in its own `Scaffold`, and it MUST consume the shell's `innerPadding` (via `Modifier.padding(innerPadding)` + `Modifier.consumeWindowInsets(innerPadding)`) so system-bar insets are applied once and not re-applied deeper. This is the substrate fix for the nested-Scaffold defect (a Compose `Scaffold` applies but does not consume insets, so nesting them re-adds the status-bar inset and re-owns content padding).

#### Scenario: Only the shell declares a Scaffold

- **WHEN** inspecting `screens/shell/AppShellScreen.kt`, `screens/home/HomeScreen.kt`, `screens/timeline/NearbyTimelineScreen.kt`, `screens/timeline/GlobalTimelineScreen.kt`, `screens/search/SearchScreen.kt`, `screens/notifications/NotificationsScreen.kt`, and `screens/chat/ConversationListScreen.kt`
- **THEN** exactly one `Scaffold` is declared among these files (in `AppShellScreen`) AND none of them calls a Material `TopAppBar` directly; `HomeScreen` and the timeline content composables declare no top bar at all

#### Scenario: The feed surface applies the system-bar inset exactly once under the shell app bar

- **GIVEN** the authenticated shell composed edge-to-edge with the Home section + a feed tab selected
- **THEN** the shell app bar sits below the status-bar inset, the top of the feed tab row aligns flush under the shell app bar, and no additional status-bar-height gap is introduced by a nested Scaffold or TopAppBar (a single system-bar inset is applied by the shell `Scaffold`)

#### Scenario: The guest home declares one Scaffold

- **WHEN** inspecting the files under `screens/guest/`
- **THEN** exactly one `Scaffold` is declared, in `GuestHomeScreen.kt`, AND the guest feed content declares no `Scaffold` and no `TopAppBar`

#### Scenario: A tablet window applies the horizontal insets once

- **WHEN** a page is shown in a tablet window that has a horizontal system inset, such as a cutout
- **THEN** the side bar and the page column lie beside the inset AND the page itself adds no horizontal inset of its own

### Requirement: Material 3 icons are the canonical navigation, action, and card affordance

Bottom-navigation sections, primary actions (the composer FAB), and post-card affordances (location, like, reply) in `:mobile:app` SHALL use Material 3 icon glyphs as their affordance — NOT brand-tinted placeholder dots. The icon glyphs SHALL be delivered as bundled vector-drawable assets in `:shared:resources` (the `logo_brand_*.xml` idiom) accessed via `painterResource(Res.drawable.*)`, so the app ships exactly the glyphs it uses without the heavy `material-icons-extended` artifact. The prior "no material-icons dependency / brand-dot" idiom is superseded for these affordances. As of `mobile-timeline-card-redesign`, the post **time** label renders as plain text in the card's identity header (after the @-handle, per mockup frames 1 + 19) — the clock glyph is REMOVED from the card affordance set (`docs/03-UX-Design.md` § canonical glyph list is amended in the same PR). **Feed tabs are the exception: they are text-only** above an underline (NO icon, NO dot). The one glyph in the row is the down arrow after the radius on the Sekitar tab, which says that the tab opens a sheet (`mobile-home-tab-host` § "The feed tab row names the radius and fits its labels").

#### Scenario: Navigation, action, and card affordances render Material icon drawables, not dots

- **WHEN** inspecting `screens/shell/AppShellScreen.kt` (section items), `screens/home/HomeScreen.kt` (composer FAB), and the shared `ui/components` post card
- **THEN** each section item, the composer FAB, and each post-card affordance (location / like / reply) renders a Material icon via `painterResource(Res.drawable.<icon>)` (or an `ImageVector` icon) AND no such affordance is a `Box(...).background(..., CircleShape)` placeholder dot

#### Scenario: Card time label is text-only in the identity header

- **WHEN** the shared post card is rendered
- **THEN** the time label appears as text in the identity header row AND no clock icon node is rendered on the card

#### Scenario: Feed tabs are text-only with an underline indicator (no icons)

- **WHEN** inspecting the `screens/home/HomeScreen.kt` feed-tab composable
- **THEN** each feed tab renders its `stringResource` label as text above one underline for the open tab AND renders no `CircleShape` dot AND no icon other than the radius arrow on Sekitar

### Requirement: Canonical list loading and refresh pattern

Every scrollable list surface in `:mobile:app` SHALL distinguish **initial load** (no content yet) from **refresh** (a reload while content already exists), and SHALL never display two progress indicators simultaneously:
- **Initial load** → a skeleton/placeholder presentation with at most one in-content progress indicator; the pull-to-refresh indicator is NOT shown. A list of **posts** SHALL show skeleton rows only: the shapes and heights of a post row (`mobile-post-card`), starting at the top of the list, with **no** spinner and **no** visible loading text. The rows together SHALL be one element for accessibility services, with the loading text as its text and an indeterminate progress.
- **Refresh of existing content** → the pull-to-refresh indicator is shown over the **retained** content list; the list (the scrollable the gesture is attached to) MUST stay mounted, and the in-content initial-load indicator is NOT shown.

A `PullToRefreshBox`'s `isRefreshing` argument SHALL reflect the refresh-of-existing-content state only (not the initial load). The **empty, error, and rate-limit states** (the non-`Content` post-initial-load states) SHALL be rendered inside a scrollable container so the pull-to-refresh gesture remains available from them (a `PullToRefreshBox` requires a scrollable child to recognize the gesture). A refresh triggered from a non-`Content` state SHALL **retain that state** (it MUST NOT flip back to the initial-load skeleton) while showing the pull-to-refresh indicator.

#### Scenario: Pull-to-refresh is available from a non-Content state

- **GIVEN** a list surface in a non-`Content` post-load state (e.g. empty or error) with a counting fake
- **WHEN** the pull-to-refresh gesture is performed
- **THEN** the reload fetch is invoked (the empty/error state is rendered inside a scrollable so the gesture is recognized) AND the state remains the same non-`Content` state during the refresh (it does NOT flip to the initial-load skeleton), with the pull-to-refresh indicator shown

#### Scenario: Initial load shows one indicator, no pull-to-refresh spinner

- **WHEN** a list surface is in its initial-load state (no content yet)
- **THEN** the rendered tree shows the skeleton/loading presentation with a single in-content indicator (for posts: the skeleton itself) AND the `PullToRefreshBox` `isRefreshing` argument is `false`

#### Scenario: Refresh keeps content mounted and shows only the pull-to-refresh spinner

- **GIVEN** a list surface with loaded content
- **WHEN** a pull-to-refresh (or retry) reload is in flight
- **THEN** the content list remains mounted (the scrollable is not torn down) AND the `PullToRefreshBox` `isRefreshing` argument is `true` AND no separate in-content full-screen `CircularProgressIndicator` is rendered (exactly one progress indicator total)

#### Scenario: Posts load as rows without a spinner

- **WHEN** a post list, the search results included, is in its initial-load state
- **THEN** there is no spinner AND exactly one node carries the loading text and an indeterminate progress AND a skeleton row with three lines of text is as high as a post with three lines of text, a city and no image, at text scale 1.0 and 2.0

### Requirement: User-facing labels are single-language Bahasa Indonesia

All user-facing labels across `:mobile:app` SHALL be a single language — Bahasa Indonesia — with no mixed English/Indonesian within the same surface, and all SHALL be sourced via `:shared:resources` `stringResource(Res.string.<name>)`. In particular the feed tab labels (previously English: "Nearby"/"Following"/"Global") SHALL be Bahasa Indonesia to match the Bahasa Indonesia bottom-nav section labels (Beranda/Notifikasi/Pesan/Profil).

#### Scenario: Feed tabs and nav sections are the same language

- **WHEN** inspecting the rendered feed tab labels and bottom-nav section labels
- **THEN** all are Bahasa Indonesia (no English label remains among the navigation/tab labels) AND each is sourced via `stringResource(Res.string.<name>)`

### Requirement: Runtime user-selectable language switching is deferred

This capability SHALL NOT introduce runtime user-selectable language switching (locale resource variants, a language-preference store, or a settings toggle). The single-language Bahasa Indonesia rule above is satisfied by normalizing the catalog copy, NOT by an in-app language picker. Runtime language switching is **deferred** and tracked by GitHub issue [#203](https://github.com/aditrioka/nearyou-id/issues/203) `mobile-localization-language-switching` (label `follow-up`), which will MODIFY this requirement to introduce the live capability.

#### Scenario: No language picker or locale-variant infrastructure is wired

- **WHEN** inspecting `:mobile:app` and `:shared:resources`
- **THEN** there is no user-facing language selector, no `values-en`/`values-id` locale-variant split, and no language-preference persistence AND GitHub issue [#203](https://github.com/aditrioka/nearyou-id/issues/203) (label `follow-up`) tracks `mobile-localization-language-switching`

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

### Requirement: Post and notification times render as relative ages

Every label that says how long ago a post, a reply, a post edit or a notification happened SHALL render a **relative age**. It SHALL be computed by one shared pure function, `relativeAge(instantIso, now, zone)` in `ui/components/LocalDateLabel.kt`, and rendered by one composable, `relativeAgeLabel(instantIso, clock, form)`. No call site SHALL format an age itself.

**The ladder.** `elapsed = now - instant` is measured first, then local calendar days in the device time zone:

| Condition (first match wins) | Rung | Compact form | Sentence form |
|---|---|---|---|
| `elapsed < 60 s`, including a negative `elapsed` (a future instant from clock skew) | just now | "Baru saja" | "baru saja" |
| `elapsed < 60 min` | `n` = whole minutes, floored | "{n} mnt" | "{n} menit lalu" |
| `elapsed < 24 h` | `n` = whole hours, floored | "{n} j" | "{n} jam lalu" |
| local calendar days ago = 1 (clamped to at least 1) | yesterday | "Kemarin" | "kemarin" |
| local calendar days ago 2–6 | `n` = days | "{n} hr" | "{n} hari lalu" |
| local calendar days ago ≥ 7 | a date | "{d} {Mon}" in `now`'s local year, else "{d} {Mon} {yyyy}" | same as compact |

Copy and formatting rules:
- `{Mon}` is the Indonesian short month (`month_short_*`: Jan … Mei … Agu … Okt … Des).
- A value that is not a full ISO-8601 instant renders its date portion, the `localDateLabel` fallback.
- Every string comes from CMP Resources: `date_yesterday` (reused) plus new `time_ago_*` and `date_day_month*` keys. No unit text or date pattern is a Kotlin literal.

**Forms.**
- The **compact** form is used on meta lines:
  - the post card identity line through the shared `PostIdentityText`, on timeline Nearby / Following / Global, the profile post list, search results and the chat embedded-post card;
  - the post-detail reply row;
  - the Notifikasi row.
- The **sentence** form is used where the time sits inside a sentence: post-detail "Diposting dari {city}, {time}" / "Diposting {time}", the post-detail "Diedit {time}" label, and the same "Diedit {time}" label on the shared post card (timeline Nearby / Following / Global and the profile post lists; `timeline-card-edited-badge`).

**Refresh.** A rendered label SHALL re-read its `Clock` once a minute while it stays in composition, so a visible "5 mnt" becomes "6 mnt" without a reload. Leaving composition stops the tick.

**Not relative ages.** These keep their own helpers:
- the chat time contracts: the conversation-list trail `relativeDayTimeLabel` (frame 2: "09.12" / "Kemarin" / "Sel"), the thread day chips `relativeDayLabel` and the bubble times `localTimeLabel` (frame 5);
- absolute deadlines and history dates via `localDateLabel`: account-deletion restore-by, data-export download-by, the privacy-flip excerpt, the old-username release date, and the "Riwayat edit" version rows. It reads "{d} {Mon} {yyyy}" in the device's time zone ("5 Mei 2026"), always with the year; the chat contracts above use it for a day older than their named days;
- the profile "Gabung {bulan} {tahun}" join date.

#### Scenario: Under a minute and a future instant read as just now

- **GIVEN** `now = 2026-12-12T05:00:00Z` and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `now`, for `now - 59 s`, and for `now + 3 min`
- **THEN** each returns the just-now rung

#### Scenario: Minute and hour boundaries floor

- **GIVEN** `now = 2026-12-12T05:00:00Z` and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `now - 60 s`, `now - 59 min 59 s`, `now - 60 min`, and `now - 23 h 59 min`
- **THEN** it returns minutes 1, minutes 59, hours 1, and hours 23 respectively

#### Scenario: Elapsed hours win over a crossed midnight

- **GIVEN** `now = 2026-12-12T01:00:00Z` (08.00 WIB) and an instant at `2026-12-11T16:50:00Z` (23.50 WIB the day before)
- **WHEN** `relativeAge` is evaluated in zone `Asia/Jakarta`
- **THEN** it returns hours 8, not yesterday

#### Scenario: Past 24 hours the local calendar day decides

- **GIVEN** `now = 2026-12-12T05:00:00Z` (12.00 WIB) and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `now - 24 h` (12.00 WIB yesterday), `2026-12-11T00:00:00Z` (07.00 WIB yesterday, 29 h ago), `2026-12-10T05:00:00Z` (2 days ago), and `2026-12-06T05:00:00Z` (6 days ago)
- **THEN** it returns yesterday, yesterday, days 2, and days 6 respectively

#### Scenario: Seven days and older read as a date

- **GIVEN** `now = 2026-12-12T05:00:00Z` and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `2026-12-05T05:00:00Z` and for `2025-06-11T05:00:00Z`
- **THEN** it returns the date 5 DECEMBER with no year, and the date 11 JUNE 2025 respectively

#### Scenario: An absolute date reads in Indonesian, never as ISO

- **GIVEN** the device zone is `Asia/Jakarta`
- **WHEN** `localDateLabel` renders `2026-05-05T05:00:00Z` in a conversation row, a thread day chip or a "Riwayat edit" row
- **THEN** it reads "5 Mei 2026" AND no "2026-05-05" is shown

#### Scenario: A value that is not a full instant has no relative age

- **WHEN** `relativeAge` is evaluated for `"2026-07-01"` and for `""`
- **THEN** it returns null for both AND `relativeAgeLabel` renders `"2026-07-01"` and `""` respectively

#### Scenario: Each rung renders its compact and sentence copy

- **GIVEN** a fixed clock
- **WHEN** `relativeAgeLabel` renders instants 30 s, 5 min, 2 h, 1 calendar day, 3 calendar days, and 10 days old, in the compact form and then the sentence form
- **THEN** the compact texts are "Baru saja", "5 mnt", "2 j", "Kemarin", "3 hr", and the "{d} {Mon}" date AND the sentence texts are "baru saja", "5 menit lalu", "2 jam lalu", "kemarin", "3 hari lalu", and the same date

#### Scenario: A visible label advances each minute

- **GIVEN** a label rendered from a mutable clock for an instant 1 min 30 s old, showing "1 mnt"
- **WHEN** the clock moves forward one minute and the composition's time advances by 60 s
- **THEN** the same label shows "2 mnt" without being re-rendered by its caller

#### Scenario: Chat keeps its clock and day labels

- **GIVEN** a conversation whose last message was sent today at 09.12 device time
- **WHEN** the conversation list renders
- **THEN** its trailing time is "09.12", not a relative age

### Requirement: The posts loading text is shown only where posts load

`stringResource(Res.string.timeline_loading)` ("Sedang memuat postingan…") SHALL be used only by surfaces that load a list of posts: the Nearby, Following, Global and guest feeds, the posts on a profile, and the search results. Every other surface that shows a loading text SHALL use a text for its own content or the neutral `stringResource(Res.string.loading)` ("Sedang memuat…").

#### Scenario: Surfaces that load no posts show the neutral text

- **WHEN** a chat thread, the replies of a post, the blocked users, the edit history, the username page or the appeal page is loading
- **THEN** the loading text is `stringResource(Res.string.loading)`

#### Scenario: A new use outside the posts lists fails a test

- **WHEN** the source-scan test reads the `commonMain` sources
- **THEN** only the posts surfaces named above reference `timeline_loading`

### Requirement: Bottom-bar icons and tab labels are readable in both states

Bottom-bar icons SHALL use `onSurface` in both states; the open section is marked by its glyph (filled, or thicker where no filled form exists) and by the selected state for screen readers, never by color alone. The bar has no visible labels, so every item SHALL carry its section's name as `contentDescription`. Feed tab labels SHALL use `onSurface` when selected and `onSurfaceVariant` otherwise. No icon or label SHALL use a color that can disappear into the background: icons clear 3:1 and labels WCAG AA (≥ 4.5:1) against the bar's `surface`, in light and dark. The Notifikasi dot and the Pesan number SHALL use `error` / `onError`.

#### Scenario: Contrast in both states and both schemes

- **WHEN** the bottom bar and the feed tab row are composed under `NearYouTheme` light and dark
- **THEN** the icon color clears 3:1 and both label colors clear 4.5:1 against `surface` — a contrast check, not a mere inequality

#### Scenario: Every icon has a name

- **WHEN** the bottom bar is composed
- **THEN** each of its items has a non-empty content description from `:shared:resources`

### Requirement: One 48 dp top bar for every screen

`:mobile:app` SHALL have one top bar component in `ui/components`, used by the shell's logo bar and by every screen that shows a top bar. It SHALL wrap the Material 3 top app bar and offer only these options: a title slot, a navigation icon slot, an actions slot, and centering the title. Its height SHALL be 48 dp below the status bar at every font size. Its background SHALL be `surface`, also when content is scrolled under it.

- A text title SHALL use the `topBarTitle` text style, stay on one line, end in an ellipsis when it does not fit, and be a heading for screen readers. It starts 56 dp from the edge after a navigation icon and 16 dp from the edge without one.
- The logo SHALL be 28 dp high.
- Every button in the bar SHALL have a touch target of at least 48 dp.

The bar SHALL apply only insets that nothing above it has consumed, so it works on a pushed screen and inside a section without a parameter for it. Screens that still draw another top bar SHALL move to this component when their look is next changed; until then this requirement does not apply to them.

#### Scenario: Height and title position
- **WHEN** the bar is composed with a title, once with and once without a back button, at font scale 1.0 and 2.0
- **THEN** it is 48 dp high each time AND the title starts at 56 dp and at 16 dp

#### Scenario: Insets are applied once
- **GIVEN** a status bar inset of 24 dp
- **WHEN** the bar is composed at the top of a window, and inside a parent that has consumed that inset
- **THEN** it is 72 dp high in the first case and 48 dp in the second

#### Scenario: A long title keeps the actions
- **WHEN** the bar has a title wider than the screen and one action
- **THEN** the title is one line with an ellipsis AND the action is fully visible

### Requirement: Sheets open in 250 ms and close in 200 ms

Bottom sheets built with the shared `NearYouBottomSheet` SHALL open in 250 ms and close in 200 ms, on the `surfaceContainerLow` color with a drag handle. They SHALL close on a drag down, a tap outside and system back. Where the system asks for less motion they SHALL appear and disappear at once. A sheet that is still built with the plain Material component SHALL move to the shared one when its look is next changed.

#### Scenario: Opening and closing time
- **GIVEN** a shared sheet and a test clock
- **WHEN** it is opened, and later dismissed
- **THEN** it is at rest after 250 ms AND gone after 200 ms

#### Scenario: Back closes the sheet
- **GIVEN** an open sheet
- **WHEN** system back is pressed
- **THEN** the sheet closes AND nothing else changes

### Requirement: List states share one centered look

Every state of a list without rows (empty, failed, limit reached, no position, redirect) that this requirement covers SHALL be drawn by the shared list-state kit (`ui/components/ListStates.kt`): an optional icon in a `primaryContainer` circle, a bold title, a text in `onSurfaceVariant` and optional buttons, one below the other, centered in both directions in the space the list has. On a feed that is the space between the feed tabs and the bottom bar.

- A state has **one** string. Its first sentence is the title and the rest is the text; a string of one sentence is a title only. The kit SHALL expose both together as one text node with the whole string, so a screen reader reads it in one go and the string stays the one pinned in `docs/03-UX-Design.md`. A caller MAY pass a separate title instead.
- An icon is decorative. A state that fills a whole list SHALL show it inside two rings, except the empty follow lists and the Premium gate of Cari: they SHALL show the circle alone, as SHALL a state below other items of a list, such as the profile's header. A state without an icon starts with its title.
- The network error state SHALL show the "no connection" icon, `signin_error_network` and a `cta_retry` button on every covered list.
- When the content is higher than the space, for example at large text on a low screen, it SHALL scroll and nothing SHALL be cut off.

Covered are the three feeds, the guest home, the profile and its post lists, and every other list whose states already come from the kit. **Deferred:** the edit history and the replies of a post draw their own states. They SHALL keep them until the change that redesigns their screen moves them to the kit and removes them from this paragraph.

#### Scenario: The first sentence is the title

- **WHEN** a state with "Area kamu belum ramai. Sementara lihat dari seluruh Indonesia dulu?" is rendered
- **THEN** "Area kamu belum ramai" is drawn as the title without a period AND "Sementara lihat dari seluruh Indonesia dulu?" is drawn below it AND one node carries the whole string as its text

#### Scenario: A state is centered between the tabs and the bottom bar

- **WHEN** the empty or the failed state of a feed is shown on Beranda, with the bars shown
- **THEN** the distance from the feed tabs to the top of its content equals the distance from the bottom of its content to the bottom bar, within 1 dp

#### Scenario: A profile that failed to load can always be retried

- **WHEN** a profile fails to load at text scale 2.0 on a screen 360 dp high
- **THEN** the retry button can be scrolled into view AND tapped

#### Scenario: A state scrolls when it does not fit

- **WHEN** the failed state is shown at text scale 2.0 in a space 300 dp high
- **THEN** the retry button can be scrolled into view AND tapped

### Requirement: One user row for every list of people

Every list of people in `:mobile:app` (followers, following, search suggestions, the new-message list, blocked users) SHALL draw its rows with the shared `UserRow`: a 40 dp letter avatar, the bold display name with the Premium badge, the `@username` below it, an optional control at the end, 12 dp padding at the sides and a 1 dp line below. The whole row is the tap target, at least 56 dp high. Name and handle SHALL each stay on one line and SHALL give way to the badge and to the end control. In a list whose rows open nothing (blocked users) the row SHALL have no click action, only its end control reacts, and that control SHALL move below the name when both do not fit side by side, because nothing else shows who the row is about. The avatar is decorative; a screen reader SHALL hear name, badge and handle as one stop. No user id is passed to the row.

#### Scenario: A long name keeps the badge and the control

- **WHEN** a user row is rendered at 320 dp width and text scale 2.0 with a 50-character name, the Premium badge and an end control
- **THEN** the badge and the control are shown in full inside the row AND the name ends in an ellipsis on one line

#### Scenario: The row is one target

- **WHEN** the user taps the row outside its end control
- **THEN** the row's action runs once AND the control's action does not

#### Scenario: A row that opens nothing

- **WHEN** a user row without an action is rendered with an end control
- **THEN** the row has no click action AND the control still works

#### Scenario: A row that opens nothing shows the whole name

- **GIVEN** a 360 dp wide screen at text scale 2.0
- **WHEN** a Premium user row without an action is rendered for "Raka Pratama" (`@raka.jkt`) with an end control
- **THEN** the name and the handle are shown in full AND the control stands below them AND a screen reader gets the name, the badge and the handle as one stop without the initials

### Requirement: Small actions share one pill button

A small text action beside other content (Ikuti / Mengikuti, Edit Profil, Simpan in a top bar) SHALL be the shared `PillButton` (`ui/components/PillButton.kt`): one bold line of text, 16 dp padding at the sides, 36 dp high at normal text size and higher with larger text, up to 44 dp, so that the whole button fits in the 48 dp top bar, and at any text size at least as high as its label, so that the label is never cut, a touch target of at least 48 dp, and one of two looks: filled in `primary`, or outlined with `onSurface` text.

#### Scenario: The label is whole at the largest text size

- **WHEN** a pill button is shown at font scale 2.0
- **THEN** the button is at least as high as its label AND the label is one line without an ellipsis

#### Scenario: The whole button is in the top bar at the largest text sizes

- **WHEN** the top bar shows a pill button at the largest text size of an iPhone (1.8 times) and of Android
- **THEN** the top and the bottom edge of the button are inside the bar AND the label is not cut

#### Scenario: The height and the touch target at normal text size

- **WHEN** a pill button is shown at font scale 1.0
- **THEN** it is 36 dp high AND its touch target is at least 48 dp high

### Requirement: Every snackbar is announced by TalkBack and VoiceOver

Every snackbar in `:mobile:app` SHALL be shown by the shared `NearYouSnackbarHost` (`ui/components/NearYouSnackbarHost.kt`). The host SHALL wrap the Material 3 `SnackbarHost` and draw the Material 3 `Snackbar` in its default look. The message text itself SHALL be a polite live region, because Compose for iOS announces a live region only when the node has a label of its own, and the box on which Material sets one has none. A message SHALL be spoken once each time it is shown.

When the shown snackbar has an action label or a close button, the host SHALL draw them, and a tap SHALL perform the action or dismiss the snackbar.

No other file of `:mobile:app` SHALL use the Material 3 `SnackbarHost` or `Snackbar` directly, nor `BottomSheetScaffold`, which brings that host by default.

#### Scenario: The message text is the live region

- **WHEN** a snackbar with "Pilihan tersimpan" is shown by the shared host
- **THEN** the text node "Pilihan tersimpan" is visible AND is itself a polite live region, not only a box around it

#### Scenario: The look is Material's

- **WHEN** the same message with an action and a close button is shown once by the shared host and once by the Material host with its default snackbar
- **THEN** both draw the same pixels

#### Scenario: An action and a close button still work

- **GIVEN** a snackbar with the action "Coba lagi" and a close button
- **WHEN** the user taps "Coba lagi", or on a second showing the close button
- **THEN** `showSnackbar` returns `ActionPerformed`, and `Dismissed` for the second

#### Scenario: No screen uses the Material host

- **WHEN** the main source sets of `:mobile:app` are scanned without their comments
- **THEN** only `NearYouSnackbarHost.kt` names the Material 3 `SnackbarHost`, `Snackbar` or `BottomSheetScaffold`

#### Scenario: TalkBack speaks a message once

- **GIVEN** TalkBack is on
- **WHEN** a snackbar is shown, and then another one
- **THEN** TalkBack speaks each message once

