## Why

Every social notification row in the Notifikasi tab reads "Seseorang menyukai postingan kamu": `GET /api/v1/notifications` returns only the actor's UUID, so the app cannot name who acted ([#194](https://github.com/aditrioka/nearyou-id/issues/194)). The canonical copy in `docs/03-UX-Design.md` § In-App Notification List and mockup frame 4 (`dev/mockups/nearyou-screens-mockup.html`) both name the actor, and the staging feature-complete push (STG-6) needs that before launch.

## What Changes

- **Backend.** `GET /api/v1/notifications` items gain two additive, nullable fields: `actor_username` and `actor_display_name`.
  - They are resolved at **read time** in the same list query: a `LEFT JOIN visible_users` on `actor_user_id`, plus a bidirectional `user_blocks` exclusion between the caller and the actor. One SELECT per page, no per-row lookups.
  - Both fields are null (omitted on the wire) in four cases: a system/admin row (`actor_user_id` NULL), a hard-deleted actor (FK already set NULL), a soft-deleted or shadow-banned actor (filtered by `visible_users`), or a block in either direction between the caller and the actor.
  - The row itself is still returned. Only the identity is masked, so pagination, `unread-count` and mark-read are unchanged.
  - No migration and no write-path change. `body_data`, the five emit sites and the admin raw INSERTs stay as they are.
- **Mobile.** The four actor-bearing row types render the actor's name through new CMP Resources strings, with the name in bold as in mockup frame 4:
  - `post_liked` → "{name} menyukai postingan kamu"
  - `post_replied` → "{name} membalas postingan kamu"
  - `followed` → "{name} mulai mengikuti kamu"
  - `chat_message` → "Pesan baru dari {name}"

  `{name}` is the display name, or the username when the display name is blank. When the backend returns no identity, the row keeps today's generic "Seseorang …" / "Pesan baru" copy. The no-UUID rendering guard stays.
- **Docs.** `docs/03-UX-Design.md` § In-App Notification List says `{username}`; it is amended to `{name}`, which states the display-name-first rule and the masked fallback.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `in-app-notifications`: the list requirement's `NotificationDto` gains `actor_username` and `actor_display_name`. A new requirement pins the read-time, block- and shadow-ban-safe actor identity resolution and its null cases.
- `mobile-notifications-list`:
  - The response DTO requirement gains the two fields.
  - The row-copy requirement is renamed from "generic-actor" to "actor-named copy with generic fallback".
  - The deep-link requirement's chat-partner rationale is corrected. The chat thread still fetches the partner profile, because the wire identity has no Premium flag.
  - The capability purpose drops #194 from its deferred list.
- `in-app-notifications` (found while): the list requirement's prose is corrected to the shipped behaviour.
  - It states the `type IN (known)` filter and the `limit + 1` has-more probe.
  - `next_cursor` is set only when more rows exist. The old prose said "page full", which contradicted the 10-row cursor scenario.
- `fcm-push-dispatch`: the actor-lookup requirement's rationale no longer says, in the present tense, that the in-app list carries no username. It now records that the list masks the same way. It also drops the false claim that `visible_users` is in `BlockExclusionJoinRule`'s protected set (the rule's `\busers\b` pattern does not match it). Behaviour is unchanged.

## Impact

- **Code.**
  - Backend: `infra/supabase/.../JdbcNotificationRepository.kt` (list SQL), `core/data/.../NotificationRepository.kt` (`NotificationRow` gains two nullable fields), `backend/ktor/.../notifications/NotificationRoutes.kt` (DTO).
  - Mobile: `mobile/app/.../notifications/NotificationsApiClient.kt` (DTO), `screens/notifications/NotificationsUiState.kt` (row projection) and `NotificationsScreen.kt` (copy).
  - Strings: `shared/resources/.../strings.xml` (4 new strings).
- **API.** Additive response fields only. Old clients ignore them (`ignoreUnknownKeys`), and nothing is renamed or removed.
- **Performance.** Each page of at most 50 rows adds one primary-key seek on `users` and one indexed `user_blocks` probe per row, inside the same statement.
- **Unchanged.** Admin has no notification surface, so there is no admin layer. FCM push copy keeps its emit-time `ActorUsernameLookup` path. The live unread badge (#197) is a separate change.
