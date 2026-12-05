## RENAMED Requirements

- FROM: `### Requirement: Actor-less and reply-target deep-linking is deferred`
- TO: `### Requirement: Reply-target and actor-less chat notifications deep-link via by-id reads`

## MODIFIED Requirements

### Requirement: Reply-target and actor-less chat notifications deep-link via by-id reads

The two cases `mobile-notifications-deep-link-targets` deferred SHALL now navigate. Each resolves through a backend by-id read, because the notification row alone cannot build the destination route.

**Reply targets.** A `target_type = "reply"` notification (the dynamic reply case of `post_auto_hidden`) SHALL resolve its parent post via `GET /api/v1/replies/{target_id}/post` (`single-post-read`), decoded with the SAME full-projection mixed-case DTO and `toPostTargetResolution()` mapping as `GET /api/v1/posts/{id}`. On success it SHALL invoke the post-detail destination with a `PostDetailTarget` whose `focusReplyId` is the reply id. On failure (the route's constant `404 post_not_found`, any non-200, or an IO failure) the row SHALL be marked read, the non-blocking "Postingan tidak tersedia" affordance SHALL show, and NO navigation SHALL occur.

**Redacted chat.** A `chat_message_redacted` notification (`target_type = "message"`, `actor_user_id = NULL`, `body_data.conversation_id` present) SHALL resolve the partner display identity via `GET /api/v1/conversations/{conversation_id}` (`chat-conversations`). On success it SHALL invoke `onOpenChatThread(conversation_id, partner.username, partner.display_name, partner.is_premium)`. On failure (`404`, any non-200, or an IO failure) the row SHALL be marked read, a non-blocking "Percakapan tidak tersedia" affordance SHALL show, and NO navigation SHALL occur. A blank-partner thread is deliberately NOT opened: a failed read means the caller cannot load the conversation.

`target_id`, `conversation_id`, and the partner `id` SHALL be used ONLY as fetch path params or route payload. They SHALL never be rendered in any UI node nor logged.

#### Scenario: a reply-target auto-hidden notification opens the parent post focused on the reply

- **GIVEN** a `post_auto_hidden` row with `target_type = "reply"`, `target_id = "<R>"` AND a fetch seam where `GET /api/v1/replies/<R>/post` returns the parent post `<P>`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the post-detail destination is invoked exactly once with a `PostDetailTarget` for `<P>` whose `focusReplyId = "<R>"` AND `<R>` is not rendered in any UI node

#### Scenario: a reply-target whose parent read fails shows Postingan tidak tersedia

- **GIVEN** a `target_type = "reply"` row whose `GET /api/v1/replies/{target_id}/post` returns `404 post_not_found` (or a non-200 / IO failure)
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the "Postingan tidak tersedia" affordance is shown AND no navigation destination is invoked

#### Scenario: an actor-less chat_message_redacted notification opens the thread with the read partner

- **GIVEN** a `chat_message_redacted` row with `actor_user_id = NULL`, `body_data = {"conversation_id":"<C>"}` AND a seam where `GET /api/v1/conversations/<C>` returns partner `username`/`display_name`/`is_premium`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the chat-thread destination is invoked exactly once with `<C>` and the read partner fields AND no `GET /api/v1/users/...` fetch is issued AND `<C>` is not rendered in any UI node

#### Scenario: a chat_message_redacted whose conversation read fails shows Percakapan tidak tersedia

- **GIVEN** a `chat_message_redacted` row whose `GET /api/v1/conversations/{conversation_id}` returns `404` (or a non-200 / IO failure)
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the "Percakapan tidak tersedia" affordance is shown AND no navigation destination is invoked

### Requirement: Tapping a row marks it read and deep-links to its target

Tapping a notification row SHALL issue `PATCH /api/v1/notifications/{id}/read` and optimistically flip that row to the read state.
- A `204 No Content` response SHALL confirm success.
- A `404` (code `not_found`: already-read, not-owned, or non-existent) SHALL be treated as a no-op: the row remains or flips to read, and no error is surfaced.
- On any OTHER failure (5xx / network-IO), the optimistic flip SHALL be reverted to unread and NO blocking error surfaced (the next refresh reconciles).

In ADDITION, tapping SHALL navigate to the row's resolved deep-link destination per § "Notification tap resolves a deep-link destination from (type, target_type, target_id, actor)". Mark-read and navigation are INDEPENDENT: a tap ALWAYS issues the mark-read call (its success/failure handling above is unchanged), navigation never blocks on mark-read, and mark-read never blocks on navigation.

A tap whose by-id resolution read fails SHALL still mark the row read, SHALL surface a non-blocking "tidak tersedia" affordance (a transient message, NOT a modal, NOT a full-screen error), and SHALL NOT navigate. This covers:
- a `post` target (`GET /api/v1/posts/{id}`);
- a `reply` target (`GET /api/v1/replies/{id}/post`);
- a `chat_message_redacted` conversation (`GET /api/v1/conversations/{id}`).

The affordance copy SHALL be keyed by the target kind: "Postingan tidak tersedia" for post and reply targets, "Percakapan tidak tersedia" for the redacted-chat conversation. A row whose type has no in-app destination (the no-target informational types) SHALL navigate nowhere and remain mark-read-only.

The navigation SHALL be delivered as a consumed-once signal: a nullable field on the screen's state, cleared after first delivery, NOT a `Channel`/`SharedFlow` event bus (docs/11 § 2.2). It therefore does NOT re-fire on recomposition or configuration change. No `actor_user_id` / `target_id` / `conversation_id` SHALL be rendered in any UI node nor logged as part of resolving or performing the navigation (they are route payload or path params only).

#### Scenario: Tapping an unread row marks it read

- **GIVEN** a `FakeNotificationsFlow`/MockEngine where `PATCH /api/v1/notifications/{id}/read` returns 204 AND a rendered unread row
- **WHEN** the row is tapped
- **THEN** a `PATCH /api/v1/notifications/{id}/read` request is issued for that row's `id` AND the row renders as read

#### Scenario: 404 on mark-read is a silent no-op

- **GIVEN** `PATCH /api/v1/notifications/{id}/read` returns `404 { "error": { "code": "not_found" } }`
- **WHEN** the row is tapped
- **THEN** no blocking error is surfaced AND the row renders as read (idempotent-looking)

#### Scenario: Transport failure reverts the optimistic flip

- **GIVEN** `PATCH /api/v1/notifications/{id}/read` returns HTTP 500 (or throws `IOException`) AND a rendered unread row
- **WHEN** the row is tapped (optimistically flipped to read)
- **THEN** the row reverts to the unread state AND no blocking error is surfaced

#### Scenario: A post-target tap marks read and navigates to post detail

- **GIVEN** a rendered unread `post_liked` row with `target_type = "post"`, `target_id = "<P>"` AND a fetch seam where `GET /api/v1/posts/<P>` resolves to a visible post
- **WHEN** the row is tapped
- **THEN** the mark-read call is issued for the row AND the resolved post-detail destination (`onOpenPost`) is invoked exactly once AND no post `target_id` UUID appears in any rendered UI node

#### Scenario: A post-target whose fetch is unavailable marks read with no navigation

- **GIVEN** a rendered unread `post_liked` row whose `GET /api/v1/posts/{target_id}` returns `404 post_not_found` (or any non-200 / IO failure)
- **WHEN** the row is tapped
- **THEN** the row is marked read AND a non-blocking "Postingan tidak tersedia" affordance is shown AND NO navigation destination is invoked

#### Scenario: The unavailable affordance copy is keyed by target kind

- **GIVEN** a `chat_message_redacted` row whose conversation read fails
- **WHEN** the row is tapped in the rendered `NotificationsScreen`
- **THEN** the transient affordance renders "Percakapan tidak tersedia" (NOT "Postingan tidak tersedia") AND it is cleared after display (consumed once)

### Requirement: Notification tap resolves a deep-link destination from (type, target_type, target_id, actor)

The mobile app SHALL resolve a tapped notification to a deep-link destination as a pure function of its `(type, target_type, target_id, actor_user_id, body_data)` fields. It SHALL follow the canonical addressing model in `docs/05-Implementation.md` § Notifications: the outer `(target_type, target_id)` pair is the deep-link address, and `body_data` supplies only what that pair cannot. The resolution SHALL map:

- **`target_type = "post"`** (the `post_liked`, `post_replied`, and `post_auto_hidden`-on-a-post cases) → fetch the post by `target_id`, and on a visible result go to the post-detail destination (`onOpenPost`). When `body_data.reply_id` is a non-blank string (the `post_replied` catalog field), the resolved `PostDetailTarget` SHALL carry it as `focusReplyId`; otherwise `focusReplyId` is `null`.
- **`target_type = "reply"`** (the dynamic reply case of `post_auto_hidden`) → fetch the parent post via `GET /api/v1/replies/{target_id}/post`, and on a visible result go to the post-detail destination with `focusReplyId = target_id`. See § "Reply-target and actor-less chat notifications deep-link via by-id reads".
- **`followed`** (`target_type` absent, `actor_user_id` present) → the actor's profile destination (`onOpenProfile(actor_user_id)`), with NO fetch (the profile screen fetches its own data).
- **`chat_message`** (`target_type = "message"`, `actor_user_id` present) → the chat-thread destination, addressed by `body_data.conversation_id`.
  - The notifications wire carries no actor display name, so the resolution SHALL fetch the partner's display identity via the SHIPPED `user-profile-read` read (`GET /api/v1/users/{actor_user_id}`; the sender of a 1:1 chat message IS the partner).
  - It SHALL then invoke `onOpenChatThread(conversation_id, partnerUsername, partnerDisplayName, partnerIsPremium)`, where `partnerIsPremium` is the read's `isPremium` (the thread header's Premium badge).
  - If that profile fetch fails (`404`/IO), the resolution SHALL still invoke `onOpenChatThread(conversation_id, "", "", false)`. The conversation (messages) is independently valid, so the thread top bar degrades to its existing blank-name placeholder rather than blocking a reachable conversation.
- **`chat_message_redacted`** (`target_type = "message"`, `actor_user_id` = NULL, `body_data.conversation_id` present) → fetch the conversation via `GET /api/v1/conversations/{conversation_id}`, and on success go to the chat-thread destination with the read partner fields. On failure there is NO destination and the "Percakapan tidak tersedia" affordance shows. See § "Reply-target and actor-less chat notifications deep-link via by-id reads". A `chat_message` row whose sender account was since hard-deleted (`actor_user_id` set NULL by the column's `ON DELETE SET NULL`) is indistinguishable from it on the wire and takes this same path.
- **`appeal_decided`** (`target_type = "appeal"`, `actor_user_id` = NULL) → the appeal-screen destination (`onOpenAppeal()`), with NO fetch and NO payload. The appeal screen reads the caller's own latest appeal status itself (the `target_id` appeal UUID is NOT used as a route key).
- **Every no-target informational type** (`subscription_billing_issue`, `subscription_expired`, `account_action_applied`, `data_export_ready`, `privacy_flip_warning`, `username_release_scheduled`, `apple_relay_email_changed`) → NO destination (non-navigating).

An unknown/future `type`, or a row missing the field its mapping requires (e.g. a `message` row without `body_data.conversation_id`, or a `reply` row without `target_id`), SHALL resolve to NO destination with no crash. The resolution SHALL use `actor_user_id` / `target_id` / `conversation_id` / `reply_id` ONLY as destination payload or fetch path params, never rendering or logging them. The resolved `partnerUsername` / `partnerDisplayName` are display strings, NOT UUIDs.

Because those ids become URL path segments and a push tap can deliver an arbitrary payload, the resolution SHALL treat an id that is not path-safe (anything outside `[A-Za-z0-9_-]`, e.g. `..`, `/` or `%`) as missing. A row whose required id is not path-safe resolves to NO destination, so no request is built from it.

#### Scenario: followed resolves to the actor's profile with no fetch

- **GIVEN** a `followed` row with `actor_user_id = "<A>"` and no `target_id`
- **WHEN** the row is tapped
- **THEN** the profile destination is invoked with `<A>` AND no `GET /api/v1/posts/...` fetch is issued AND `<A>` is not rendered in any UI node

#### Scenario: A path-unsafe id resolves to no destination

- **GIVEN** a `reply` row whose `target_id` is `"../users/me"`, OR a `chat_message_redacted` row whose `body_data.conversation_id` is `"%2e%2e"`
- **WHEN** the row (or the matching push) is tapped
- **THEN** it resolves to NO destination AND no by-id read is issued

#### Scenario: post_replied focuses the reply named by body_data.reply_id

- **GIVEN** a `post_replied` row with `target_type = "post"`, `target_id = "<P>"`, `body_data = {"reply_id":"<R>","reply_excerpt":"…"}` AND `GET /api/v1/posts/<P>` resolving to a visible post
- **WHEN** the row is tapped
- **THEN** the post-detail destination is invoked with a `PostDetailTarget` for `<P>` whose `focusReplyId = "<R>"`; a `post_liked` row (no `reply_id`) resolves with `focusReplyId = null`

#### Scenario: chat_message resolves the partner profile then navigates to the thread

- **GIVEN** a `chat_message` row with `target_type = "message"`, `actor_user_id = "<A>"`, `body_data = {"conversation_id":"<C>"}` AND a `GET /api/v1/users/<A>` returning `username`/`displayName`
- **WHEN** the row is tapped
- **THEN** the chat-thread destination is invoked with conversation `<C>` and the fetched `partnerUsername`/`partnerDisplayName` AND neither `<A>` nor `<C>` is rendered in any UI node

#### Scenario: a chat_message whose partner fetch fails still opens the thread

- **GIVEN** a `chat_message` row whose `GET /api/v1/users/{actor_user_id}` returns `404` (or IO failure) and `body_data = {"conversation_id":"<C>"}`
- **WHEN** the row is tapped
- **THEN** the chat-thread destination is invoked with conversation `<C>` and empty partner display fields (the conversation is reachable; the thread top bar renders its existing blank-name placeholder) AND no blocking error is surfaced

#### Scenario: chat_message_redacted (no actor) resolves via the conversation read

- **GIVEN** a `chat_message_redacted` row with `target_type = "message"`, `actor_user_id = NULL`, and `body_data = {"conversation_id":"<C>"}`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND `GET /api/v1/conversations/<C>` is issued (NOT `GET /api/v1/users/...`) AND on success the chat-thread destination is invoked with `<C>` and the read partner fields

#### Scenario: appeal_decided resolves to the appeal screen with no fetch

- **GIVEN** an `appeal_decided` row with `target_type = "appeal"`, `target_id = "<P>"`, `actor_user_id = NULL`, and `body_data = {"decision":"approved"}`
- **WHEN** the row is tapped
- **THEN** the row is marked read AND the appeal destination (`onOpenAppeal`) is invoked exactly once AND no `GET /api/v1/posts/...` or `GET /api/v1/users/...` fetch is issued AND `<P>` is not rendered in any UI node

#### Scenario: an informational no-target row navigates nowhere

- **GIVEN** a `subscription_expired` row with no `target_type` and no actionable target
- **WHEN** the row is tapped
- **THEN** the row is marked read AND no navigation destination is invoked

#### Scenario: an unknown type or a message row missing conversation_id navigates nowhere

- **GIVEN** a row whose `type` is an unrecognized/future value, OR a `target_type = "message"` row whose `body_data` has no `conversation_id`
- **WHEN** the row is tapped
- **THEN** no navigation destination is invoked AND no crash occurs (the tap still marks read)

#### Scenario: a second tap supersedes an in-flight resolution

- **GIVEN** a tapped post-target row A whose by-id fetch is still in flight
- **WHEN** a second post-target row B is tapped before A resolves
- **THEN** A's resolution is superseded/cancelled (its `CancellationException` is swallowed, never surfaced) AND only B's resolved destination is invoked (no double-navigation)

### Requirement: NotificationsScreen state is exposed as one uiState StateFlow from the entry-scoped ViewModel

`NotificationsViewModel` SHALL expose exactly ONE `uiState: StateFlow<NotificationsUiState>`, produced via `combine(_outcome, _isInitialLoad) { … }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationsUiState.Loading)`. Its projection delegates to the unchanged pure `notificationsUiState(outcome, isInitialLoad)` function (reused, not reimplemented), so the outcome→state mapping is owned by the ViewModel and is NOT recomputed in the composable.

The initial-load flag SHALL be an INTERNAL (private) `MutableStateFlow` reflected only through `uiState`, which projects to `Loading` until the first outcome arrives. It SHALL NOT be a separate public flow.

The raw fetched `NotificationsOutcome` SHALL remain exposed as the ViewModel's domain-state seam. It carries the unprojected read-state + cursor paging and is read by the optimistic mark-read / mark-all-read mutations, the load-more controller, the deep-link resolution, and the white-box ViewModel tests. It is NOT a screen-rendered `XxxUiState`.

These independently-varying signals SHALL remain SEPARATE flows, NOT folded into `uiState` (per docs/11 §2.2, "data class when fields vary independently" and "one-shot events are nullable state fields"):
- `isRefreshing` (the pull-to-refresh indicator);
- `isLoadingMore` / `loadMoreError` (the footer);
- the consumed-once deep-link signals `pendingNavTarget`, `targetUnavailable`, and `resolvingRowId`.

`targetUnavailable` is a nullable `UnavailableTarget` (`POST` / `CONVERSATION`) naming which "tidak tersedia" copy to show, cleared via `onTargetUnavailableConsumed()`.

`NotificationsScreen` SHALL collect the single `uiState` (plus those separate signals) via `collectAsStateWithLifecycle()`. It SHALL NOT recompute `notificationsUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows. All observable behavior SHALL be preserved exactly: the four content states + transitions, the optimistic read mutations, the deep-link resolution, the PII discipline, and the section-switch survival.

#### Scenario: VM exposes one uiState StateFlow via stateIn delegating to the pure projection

- **WHEN** inspecting `NotificationsViewModel`
- **THEN** it exposes a single `uiState: StateFlow<NotificationsUiState>` produced via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationsUiState.Loading)` AND for the held `(outcome, isInitialLoad)` its value equals `notificationsUiState(outcome, isInitialLoad)` (the pure function is reused, not reimplemented) AND the initial-load flag is NOT exposed as a separate public flow

#### Scenario: uiState retains the resolved state across a fresh collector (configuration-change proxy)

- **GIVEN** a `NotificationsViewModel` whose load resolved to a `Loaded` outcome so `uiState.value` is `Content`
- **WHEN** the screen composition is recreated (the configuration-change case) and a fresh `backgroundScope` collector re-collects the same entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState.value` is still `Content` (the outcome was retained by the entry-scoped ViewModel, not reset to `Loading`)

#### Scenario: A refresh keeps Content and toggles only isRefreshing

- **GIVEN** a `NotificationsViewModel` that has loaded a non-empty `Loaded` outcome (so `uiState.value` is `Content`) AND a `backgroundScope` collector on `uiState`
- **WHEN** `reload()` is invoked and is in flight
- **THEN** `isRefreshing` is `true` AND `uiState.value` stays `Content` (it does NOT revert to `Loading`); on completion `isRefreshing` returns to `false`

#### Scenario: NotificationsScreen observes the single uiState, not a composition-local projection

- **WHEN** inspecting `NotificationsScreen` in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/notifications/NotificationsScreen.kt`
- **THEN** the screen collects the ViewModel's single `uiState` (plus the separate `isRefreshing` / footer / deep-link signals) via `collectAsStateWithLifecycle()` AND does NOT recompute `notificationsUiState(...)` in the composable over separately-collected `outcome` / `isInitialLoad` flows

#### Scenario: targetUnavailable names the kind and is consumed once

- **GIVEN** a `NotificationsViewModel` whose reply-target resolution and whose redacted-chat resolution each fail
- **WHEN** each row is tapped in turn and the screen calls `onTargetUnavailableConsumed()` after each display
- **THEN** `targetUnavailable` is `POST` after the reply-target tap, then `null` after consumption, then `CONVERSATION` after the redacted-chat tap, then `null` again
