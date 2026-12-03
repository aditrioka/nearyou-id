## MODIFIED Requirements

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
