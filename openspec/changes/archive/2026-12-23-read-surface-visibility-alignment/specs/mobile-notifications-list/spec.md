## MODIFIED Requirements

### Requirement: Tapping a row marks it read and deep-links to its target

Tapping a notification row SHALL issue `PATCH /api/v1/notifications/{id}/read` and optimistically flip that row to the read state.
- A `204 No Content` response SHALL confirm success, also for a row that was already read.
- A `404` (code `not_found`: not among the caller's notifications) SHALL be treated as a no-op: the row remains or flips to read, and no error is surfaced.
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
