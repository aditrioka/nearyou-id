## MODIFIED Requirements

### Requirement: Tapping a push deep-links to the in-app destination via the shared resolver

The notification tap SHALL reopen the app and navigate to the same in-app destination the in-app notification list resolves to, by reusing the pure `(type, target_type, target_id, actor_user_id, body_data) → destination` resolver defined by `mobile-notifications-list` (no second navigation pattern; `docs/11` §2.2 consumed-once nav signal). Reuse means the resolver's existing behavior is inherited verbatim, including its chat path that fetches the partner display identity (`GET /api/v1/users/{actor_user_id}`) before opening the thread and its documented fetch-failure fallback (open the thread with a blank top-bar name) — this change SHALL NOT fork or reimplement that path. On Android the handler SHALL attach a `PendingIntent` to `MainActivity` carrying the routing fields as extras; on iOS the `UNUserNotificationCenterDelegate` SHALL read the routing fields from the notification `userInfo` (the `type`/`target_type`/`target_id` fields added to the iOS payload by the `fcm-push-dispatch` MODIFY) — both platforms feed the SAME resolver. On launch/resume the routing inputs SHALL be consumed exactly once and emit the nav signal. The mapping SHALL be: `target_type="post"` → post detail by `target_id`; `followed` → the actor's profile; `chat_message` (`target_type="message"`, actor present) → the chat thread addressed by `body_data.conversation_id`; `chat_message_redacted` (`target_type="message"`, actor NULL) → the chat thread addressed by `body_data.conversation_id`, with the partner identity read from `GET /api/v1/conversations/{conversation_id}` (a forward guard: admin redaction is in-app only and sends no push today); `target_type="reply"` → the parent post's detail (read via `GET /api/v1/replies/{target_id}/post`), focused on the reply; no-destination types (the informational types, an unknown type, a row missing its required field) → no navigation. A by-id read that fails (the resolver's "tidak tersedia" outcome) SHALL also produce no navigation on a push tap: the tap only opens the app. `actor_user_id`, `target_id`, and `conversation_id` SHALL be carried as opaque extras / route params only — never rendered in any UI node nor logged.

#### Scenario: Tapping a chat push routes to the addressed thread

- **WHEN** a `chat_message` notification (`target_type="message"`, `body_data.conversation_id="<C>"`) is tapped
- **THEN** the app resolves to the chat-thread destination addressed by `<C>` via the shared resolver AND the nav signal is consumed exactly once (it does not re-fire on recomposition / configuration change) AND no `conversation_id` / `actor_user_id` is logged

#### Scenario: Tapping a post push routes to post detail on both platforms

- **WHEN** a `post_liked` notification (`target_type="post"`, `target_id="<P>"`) is tapped — Android via the `PendingIntent` extras, iOS via the `userInfo` routing fields
- **THEN** each platform resolves to the post-detail destination for `<P>` through the SAME shared resolver

#### Scenario: Tapping a no-destination push navigates nowhere

- **WHEN** a notification whose `(type, target_type)` has no in-app destination (e.g. `subscription_expired`, or a `chat_message` push missing `body_data.conversation_id`) is tapped, OR a `reply`-target push whose parent-post read returns `404`
- **THEN** the resolver yields no destination AND no navigation occurs (the tap only opens the app)

#### Scenario: Tapping a reply-target or redacted-chat push routes through the shared by-id reads

- **WHEN** a `reply`-target `post_auto_hidden` push (`target_id="<R>"`) is tapped, AND separately a `chat_message_redacted` push (`body_data.conversation_id="<C>"`, no actor) is tapped
- **THEN** the first pushes the post-detail route for the parent post returned by `GET /api/v1/replies/<R>/post` with `focusReplyId = "<R>"`, AND the second pushes the chat-thread route for `<C>` with the partner read from `GET /api/v1/conversations/<C>`, both through the SAME shared resolver the in-app list uses
