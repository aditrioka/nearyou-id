## MODIFIED Requirements

### Requirement: PostDetailScreen renders the post-detail surface

The mobile app SHALL ship a composable `PostDetailScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/PostDetailScreen.kt`), mapped from the `PostDetailRoute` `NavKey` by the `appEntryProvider`, that renders the detail surface for a single post. As of `post-detail-vm-reply-delete-restyle`, the screen's sub-composables live in three sibling files in the same package (docs/11 §4 UI soft cap):

- `PostDetailHeader.kt` — top bar, post header, action row;
- `PostDetailReplies.kt` — subhead, reply rows, list states;
- `PostDetailComposer.kt` — the reply composer.

The post and reply delete confirmations render from `PostDetailScreen.kt` through the shared `ui/components/DeleteConfirmDialog` (`mobile-post-deletion`).

The screen SHALL render, per mockup frame 7 · "Detail postingan + balasan":

- **(0) A top app bar.** An M3 `TopAppBar` whose navigation icon is a back-arrow `IconButton` (`Res.drawable.ic_arrow_back`, `contentDescription = stringResource(Res.string.cta_back)`), whose title is `stringResource(Res.string.post_detail_title)` ("Postingan"), and whose actions are the Edit affordance (when eligible) and the post overflow kebab.
- **(a) The post header.** The post `content` plus a "Diposting dari {city_name}, {relative_time}" line via `stringResource(Res.string.post_detail_posted_from)`. The line is formatted with `cityName` + the same `created_at` treatment the feed cards use: the shared `localDateLabel` helper, i.e. the `createdAt` instant's calendar date in the device time zone, not its UTC date. True relative formatting stays deferred to the `mobile-timeline-relative-timestamp` follow-up. This follows `docs/03-UX-Design.md:14` / `docs/02-Product.md:129`, reusing the existing feed-card visual where practical. The line is led by a `locationPin`-tinted pin icon (frame 7's coral meta-line treatment).
- **(b) The attached image** below the content when the route payload carries a non-null `imageUrl`. It is rendered via the async image loader (Coil 3) with an aspect-ratio placeholder and graceful failure (no error chrome), per the docs/02 § 6 delivery rules. It carries a meaningful `contentDescription` via `stringResource` (accessibility alt text, not a literal). When `imageUrl` is null no image element is rendered.
- **(c) A like control** in the post's action row (per the § "Like toggle is optimistic and status-driven" requirement).
- **(d) A replies list** (per the § "Replies list mirrors the shipped snake_case wire" requirement).
- **(e) A reply composer** (per the § "Reply composer posts with a 280-code-point guard" requirement).
- **(f) The loading / empty / error / rate-limit states**, all copy via `stringResource`.

No hardcoded UI string literals SHALL appear in any of the four post-detail UI source files. The screen SHALL render under `NearYouTheme` (light/dark), and as a root-stack overlay SHALL own exactly one `Scaffold`. When `cityName` is the backend's empty-string convention (`""`), the header SHALL render without the city fragment (no crash, no literal `""`).

#### Scenario: Initial render shows the post content and posted-from header

- **WHEN** a test composes `PostDetailScreen` under `NearYouTheme` with a `FakePostDetailFlow` and a route payload carrying `content = "halo"`, `cityName = "Jakarta Selatan"`
- **THEN** the rendered tree contains a node whose text is `"halo"` AND a node whose text matches `stringResource(Res.string.post_detail_posted_from)` formatted with `"Jakarta Selatan"`

#### Scenario: The frame-7 top bar renders a titled back arrow

- **WHEN** the detail surface renders
- **THEN** the rendered tree contains a node whose text matches `stringResource(Res.string.post_detail_title)` AND the back affordance (test tag `postDetailBack`) carries the `contentDescription` `stringResource(Res.string.cta_back)` AND no node's text is "Tutup"

#### Scenario: Empty city_name is tolerated in the header

- **WHEN** the route payload carries `cityName = ""`
- **THEN** the header renders without the city fragment (no crash, no literal `""`)

#### Scenario: Attached image renders when imageUrl is present, and nothing when absent

- **WHEN** a test composes `PostDetailScreen` once with a route payload carrying a non-null `imageUrl` and once with `imageUrl = null`
- **THEN** the first render contains an async image node below the content AND the second render contains no image element

#### Scenario: No hardcoded UI strings in the post-detail UI sources

- **WHEN** inspecting `PostDetailScreen.kt`, `PostDetailHeader.kt`, `PostDetailReplies.kt` and `PostDetailComposer.kt` under `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/post/`
- **THEN** every `Text(...)` / placeholder / `contentDescription = ...` call site sources its text via `stringResource(Res.string.<name>)`; zero literal string arguments appear in such call sites

### Requirement: PostDetailViewModel owns all post-detail work with cancel-safe writes

Every post-detail network operation SHALL be launched by `PostDetailViewModel` (`viewModelScope`). This covers the like toggle, the like-count read, the reply POST, the own-reply DELETE, the resume-time single-post freshness read, the session self-id read (`SelfUserIdProvider`), the replies first page, the replies load-more, report submission, block submission and the own-post DELETE (`mobile-post-deletion`). `PostDetailScreen` and its split-out composable files SHALL NOT launch any of them from a composition scope: no `rememberCoroutineScope()`-launched repository call, and no `LaunchedEffect` whose body calls a repository / flow.

One exception remains: the `mobile-post-editing` "Riwayat edit" overlay (`EditHistorySheet.kt`, its own file and capability) still loads the edit history from its own composition. Moving it into a ViewModel is tracked by [#576](https://github.com/aditrioka/nearyou-id/issues/576).

The screen MAY forward lifecycle triggers to the VM. Its `LifecycleEventEffect(ON_RESUME)` calls `viewModel.refreshPost()` (docs/11 §2.3 "silent re-read in the screen's VM").

The in-flight guards SHALL be VM state (`likeInFlight`, `replyInFlight`, the post-delete guard), claimed synchronously before the launch so a same-frame double tap cannot double-submit.

The VM SHALL expose exactly ONE `uiState: StateFlow<PostDetailUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)`, collected with `collectAsStateWithLifecycle()`. It SHALL NOT expose any other public `StateFlow`. One-shot events SHALL be nullable / boolean `uiState` fields cleared through `onXxxShown()` callbacks, never a `Channel` / `SharedFlow`. These are: the report / block / delete result messages, the post-block pop-back, the post-delete failure message, the post-deleted pop-back, and the reply-posted draft clear.

The network leg of every **write** (like toggle, reply POST, reply DELETE, report submission, block submission, post DELETE) SHALL run under `NonCancellable`. Once issued, a write SHALL complete even if the post-detail entry is popped and the VM cleared mid-flight. Reads SHALL remain cancellable.

The reply draft text SHALL remain composable-held saveable UI state. On a `201` the VM SHALL raise a one-shot `replyPosted` flag, and the screen clears the draft and acknowledges it.

#### Scenario: A reply POST completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` whose `PostDetailFlow.postReply` suspends on a gate
- **WHEN** a reply is submitted, the ViewModel is cleared (its `ViewModelStore` cleared, cancelling `viewModelScope`), and the gate is then released
- **THEN** the `postReply` call runs to completion (it is NOT cancelled)

#### Scenario: A like toggle completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` whose `toggleLike` suspends on a gate
- **WHEN** the like is toggled, the ViewModel is cleared, and the gate is released
- **THEN** the `toggleLike` call runs to completion (it is NOT cancelled)

#### Scenario: An own-reply DELETE completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` whose `deleteReply` suspends on a gate AND the viewer's own reply loaded
- **WHEN** the delete is confirmed, the ViewModel is cleared, and the gate is released
- **THEN** the `deleteReply` call runs to completion (it is NOT cancelled)

#### Scenario: A post DELETE completes after the entry is popped mid-flight

- **GIVEN** a `PostDetailViewModel` for the viewer's own post whose `PostDeleteRepository.delete` suspends on a gate
- **WHEN** the post delete is confirmed, the ViewModel is cleared, and the gate is released
- **THEN** the `delete` call runs to completion (it is NOT cancelled)

#### Scenario: A double submit issues one reply POST

- **GIVEN** a reply submission in flight
- **WHEN** `onSubmitReply` is invoked a second time before the first resolves
- **THEN** exactly one `postReply` call is issued

#### Scenario: The screen launches no repository work from composition

- **WHEN** inspecting the post-detail UI source files (`PostDetailScreen.kt`, `PostDetailHeader.kt`, `PostDetailReplies.kt`, `PostDetailComposer.kt`) with comments stripped
- **THEN** none contains `rememberCoroutineScope`; none references `PostDetailFlow`, `PostEditFlow`, `SelfUserIdProvider`, `ReportSubmitter`, `BlockSubmitter` or `PostDeleteRepository` outside the injections that construct the ViewModel in `PostDetailScreen`; AND none calls a member of those injected dependencies (no `flow.…(`, `editFlow.…(`, `selfUserIdProvider.…(`, `reportSubmitter.…(`, `blockSubmitter.…(`, `postDeleteRepository.…(`)

#### Scenario: The ViewModel exposes one state stream and no event bus

- **WHEN** inspecting `PostDetailViewModel.kt` with comments stripped
- **THEN** exactly one public `StateFlow` property (`uiState`) is declared AND no `Channel` / `SharedFlow` is used

#### Scenario: A 201 clears the draft through a one-shot

- **GIVEN** the composer holds "halo" AND `postReply` returns `Success`
- **WHEN** the reply is submitted
- **THEN** the composer field becomes empty AND `uiState.replyPosted` is cleared after the screen acknowledges it
