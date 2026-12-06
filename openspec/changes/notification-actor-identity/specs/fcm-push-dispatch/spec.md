## MODIFIED Requirements

### Requirement: Actor-username lookup SHALL use `FROM visible_users` to mask shadow-banned and deleted actors

The `ActorUsernameLookup` interface (defined in `:core:data`, production impl in `:backend:ktor`) SHALL execute `SELECT username FROM visible_users WHERE id = :actor_user_id LIMIT 1` — reading from the shadow-ban-filtered `visible_users` view, NOT from the raw `users` table.

The lookup is a single PK index seek (sub-millisecond on the underlying `users` row, with the view applying `is_shadow_banned`/`deleted_at` filters) and runs on the dispatcher's hot path. It is allowlisted from `BlockExclusionJoinRule` via the canonical `@AllowMissingBlockJoin("<reason>")` KtAnnotation per `design.md` D4 — the annotation is defensive and documents the deliberately absent block join: the rule's `\busers\b` pattern does not match `visible_users`, so the test suite, not lint, guards this read. `RawFromPostsRule` does NOT apply.

**Why `visible_users` not raw `users`:** per `design.md` D13 — the proposal's earlier draft (rounds 1+2) read from raw `users` with a "preserve in-app/push parity" rationale, which was factually wrong: the round-3 review of PR [#60](https://github.com/aditrioka/nearyou-id/pull/60) verified that `GET /api/v1/notifications` then returned only `actor_user_id` UUID with no username text. Since `notification-actor-identity` the in-app list does surface the actor's `actor_username` / `actor_display_name`, but through the same `visible_users` masking plus a bidirectional block exclusion (in-app-notifications § "List items carry a block- and shadow-ban-safe actor identity"), so in-app and push stay in parity on shadow-banned and deleted actors. Reading raw `users` for the push body would have made FCM push the FIRST surface to inline a shadow-banned actor's handle into a recipient-bound text payload. We mask via `visible_users` instead, aligning with industry convention (Reddit/HN/X shadow-bans produce no recipient signal) AND the rest of the system's `visible_*` view pattern (timelines, search, feed all filter via `visible_*`). Shadow-banned actors' notifications still get emitted (the existing `NotificationEmitter` does not shadow-ban-suppress; cleaning that up is an out-of-scope follow-up tracked as a `follow-up` GitHub issue), but the push body will say `"Seseorang menyukai post-mu"` — not the actor's handle.

#### Scenario: Lookup reads from `visible_users` view

- **WHEN** the production `ActorUsernameLookup.lookup(userId)` is invoked
- **THEN** the executed SQL is `SELECT username FROM visible_users WHERE id = :actor_user_id LIMIT 1` (NOT `FROM users`)

#### Scenario: Shadow-banned actor's username is masked in push body

- **WHEN** user B is shadow-banned (`users.is_shadow_banned = TRUE`) AND user B likes user A's post AND the FCM push fires for the resulting `notifications` row
- **THEN** `ActorUsernameLookup.lookup(userB)` returns `null` (because `visible_users` filters out shadow-banned rows) AND `PushCopy.bodyFor(notification, actorUsername=null)` produces the actor-less fallback `"Seseorang menyukai post-mu"` AND the FCM push body contains the masked text — the actor's real handle does NOT appear in the push payload

#### Scenario: Visible (non-shadow-banned) actor's username is rendered normally

- **WHEN** user B is visible (`users.is_shadow_banned = FALSE` AND `users.deleted_at IS NULL`) AND user B likes user A's post
- **THEN** `ActorUsernameLookup.lookup(userB)` returns user B's actual username (e.g., `"bobby"`) AND `PushCopy.bodyFor(notification, "bobby")` produces the parameterized text (e.g., `"bobby menyukai post-mu"`) AND the FCM push body contains the actor's handle as expected

#### Scenario: Lookup is allowlisted via `@AllowMissingBlockJoin`

- **WHEN** `./gradlew detekt` runs against the production `ActorUsernameLookup` source
- **THEN** the `BlockExclusionJoinRule` does NOT fire because the function/class is annotated with `@AllowMissingBlockJoin("...")` AND the annotation reason explicitly references BOTH (a) the emit-time block-clear (recipient-already-cleared) AND (b) the `visible_users` shadow-ban filter that's the active privacy mechanism on this surface — per `design.md` D4

#### Scenario: Hard-deleted actor returns null username gracefully

- **WHEN** `ActorUsernameLookup.lookup(actorUserId)` is invoked for a `userId` whose `users` row has been hard-deleted (the row no longer satisfies `visible_users`'s `deleted_at IS NULL` filter, even ignoring shadow-ban)
- **THEN** the lookup returns `null` (zero rows matched) AND the dispatcher passes `null` to `PushCopy.bodyFor(...)` AND the actor-less fallback string is used — same code path as the shadow-banned case above
