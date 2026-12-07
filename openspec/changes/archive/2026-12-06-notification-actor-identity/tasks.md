## 1. Pre-flight

- [x] 1.1 Confirm no substrate change. That means no `gradle/libs.versions.toml` edit, no Flyway migration and no new module, so the Dockerfile COPY list and the README module list are unaffected.

## 2. Backend: read-time actor identity (`in-app-notifications`, design D1–D3)

- [x] 2.1 `NotificationRow` (`:core:data`): add `actorUsername: String? = null` and `actorDisplayName: String? = null`, with KDoc saying `listByUser` is the only producer.
- [x] 2.2 `JdbcNotificationRepository.listByUser`: qualify the existing columns with `n.`. Add `LEFT JOIN visible_users vu ON vu.id = n.actor_user_id AND NOT EXISTS (<bidirectional user_blocks, directional-fragment form>)` and project `vu.username AS actor_username, vu.display_name AS actor_display_name`. The WHERE, ORDER BY and LIMIT are otherwise unchanged. Read the two columns in `listByUser` (`.copy()` onto the mapped row). `findById` keeps its join-less SELECT. Update the class KDoc, which today says no literal touches `users`.
- [x] 2.3 `NotificationRoutes.NotificationDto`: add `@SerialName("actor_username") actorUsername: String?` and `@SerialName("actor_display_name") actorDisplayName: String?`, and map them in `toDto()`.
- [x] 2.4 `NotificationReadPathTest` (`@Tags("database")`): cover every scenario of the ADDED `in-app-notifications` requirement:
  - visible actor (both fields)
  - rename after emit
  - shadow-banned
  - soft-deleted
  - hard-deleted (FK SET NULL)
  - recipient→actor block and actor→recipient block (both after the emit, row still returned)
  - system row
  - suspended (`is_banned`) still resolves
  - mixed page: one statement, per-row identity, exact paging, null cursor
- [x] 2.5 Found while: correct the list requirement prose in the delta (the `type IN` filter, the `limit + 1` probe, `next_cursor` only when more rows exist). Add the missing tests for the restated scenarios: the EXPLAIN "unread filter uses partial index" (plan the repository's own `UNREAD_ONLY_PREDICATE` alone, not the joined query, precedent PR #599), "limit out of range is clamped" and "malformed cursor".
- [x] 2.6 `fcm-push-dispatch` delta: make the actor-lookup rationale historical, now that the in-app list masks the same way.

## 3. Mobile: DTO + projection + copy (`mobile-notifications-list`, design D4)

- [x] 3.1 `NotificationsApiClient.NotificationDto`: add `@SerialName("actor_username") actorUsername: String? = null` and `@SerialName("actor_display_name") actorDisplayName: String? = null`, and update the KDoc.
- [x] 3.2 `NotificationsUiState.NotificationRow`: add `actorName: String? = null`. `toRow()` resolves display name, then username (both non-blank), then null. Update the KDoc: a display string, never a UUID.
- [x] 3.3 `:shared:resources` `strings.xml`: add `notif_post_liked_actor`, `notif_post_replied_actor`, `notif_followed_actor` and `notif_chat_message_actor` (formatted `%1$s`). Keep the generic strings as the fallback.
- [x] 3.4 `NotificationsScreen.notificationCopy` → `AnnotatedString`. For the four actor types with a non-null `actorName`, use the actor string with the name bolded (`FontWeight.Bold`) at the placeholder position, found by formatting with a sentinel, and wrapped in FSI/PDI isolate marks. The copy functions move to `NotificationCopy.kt`. Otherwise keep the existing copy. Update the KDoc on the row composable and the copy function.

## 4. Mobile tests

- [x] 4.1 `NotificationsApiClientTest` (MockEngine): parse the two identity fields when present, default them to null when absent.
- [x] 4.2 `NotificationsUiStateTest`: the display-name-first `actorName` projection (display, blank display → username, neither → null).
- [x] 4.3 `NotificationsScreenTest` (Robolectric):
  - `post_liked` renders "Bob Builder menyukai postingan kamu" and no "Seseorang".
  - Username fallback on `followed`.
  - `chat_message` renders "Pesan baru dari Bob Builder".
  - A masked `post_replied` renders the generic copy and no UUID.
  - A non-actor type (`post_auto_hidden`) carrying an identity keeps its type copy.
  - The existing no-UUID / unknown-type / missing-excerpt tests stay green.
- [x] 4.4 `NotificationsFlowIosTest`: the actor-named `post_liked` copy renders on Kotlin/Native (CI `ios-test` lane).

## 5. Docs

- [x] 5.1 `docs/03-UX-Design.md` § In-App Notification List: change `{username}` to `{name}` for `post_liked` / `post_replied` / `followed` / `chat_message`. Add one line: the display name, else the username, else the generic "Seseorang …" / "Pesan baru" copy when the actor is a system actor or is masked (deleted / shadow-banned / blocked either way).
- [x] 5.2 `docs/05-Implementation.md` § Notifications Schema: one sentence saying the list read resolves the actor identity at read time through the `visible_users` + bidirectional `user_blocks` LEFT JOIN, and that `body_data` carries no actor identity.

## 6. Verification (pre-archive gates)

- [x] 6.1 Gate (docs/13 §5): `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, plus `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`.
- [x] 6.2 Manual `EXPLAIN` of the joined list page on the local DB (`unread=true` and all). Record the plan summary in the PR verification log (design Risks).
- [x] 6.3 Review: four lenses (it touches a security-invariant path: shadow-ban / block), at most 2 sub-agents in flight. Apply the findings and record `Review findings applied: …` in the PR body.
- [x] 6.4 Local E2E on the Android emulator against a local backend. A second test user likes, replies and follows, and the Notifikasi tab shows the name. Before (main) and after (branch) evidence goes in the session notes folder, never committed. A text verification log goes in the PR body. iOS is covered by the CI `ios-test` lane (operator, 2026-12-06).
- [ ] 6.5 Post-merge (operator): staging smoke on the automatic `main` deploy. `GET /api/v1/notifications` items carry `actor_username` / `actor_display_name` for a seeded like.
- [x] 6.6 At archive: rewrite the Purpose line of `openspec/specs/mobile-notifications-list/spec.md`. It says "type-keyed generic-actor … copy" and "Actor-username rendering (#194) … remain explicitly deferred", and the delta sync does not touch Purpose text.
