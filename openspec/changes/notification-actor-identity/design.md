## Context

`GET /api/v1/notifications` returns `NotificationDto` with `actor_user_id` only. The mobile rows (`NotificationsScreen.notificationCopy`) therefore render generic copy ("Seseorang menyukai postingan kamu"), and `NotificationsScreenTest` pins that the actor UUID never reaches the tree.

Four facts shape the design:

- `docs/03-UX-Design.md` § In-App Notification List names the actor ("{username} menyukai postingan kamu", "Pesan baru dari {username}").
- Mockup frame 4 (`dev/mockups/nearyou-screens-mockup.html`) bolds the actor's **display name** ("**Dewi Lestari** menyukai postingan kamu").
- The FCM push path already resolves the actor's username at dispatch time via `ActorUsernameLookup` (`visible_users` PK seek). A null result means the push renders the "Seseorang …" fallback.
- Social notifications are written by `NotificationEmitter`, which suppresses the write at emit time when a block exists in either direction. System/admin notifications are raw in-tx INSERTs with `actor_user_id = NULL`. The `actor_user_id` FK is `ON DELETE SET NULL`.

**Layers (docs/12):** backend (the list read) and mobile (row rendering). Admin has no notification-feed surface; it only writes system rows with a NULL actor. So there is no admin layer and nothing is deferred.

## Goals / Non-Goals

**Goals:**
- Name the actor on `post_liked`, `post_replied`, `followed` and `chat_message` rows, using the actor's *current* identity.
- Never reveal an actor the caller should not see: soft-deleted, shadow-banned, hard-deleted, or blocked in either direction. Such rows fall back to the existing generic copy.
- Resolve the page in one statement, with no N+1.

**Non-Goals:**
- Live unread-badge updates (#197 / STG-7, the next change).
- Hiding rows whose actor became blocked after the emit. Today's contract keeps the row; only its identity is masked here.
- Changing FCM push copy, `body_data`, the emit sites, or the chat deep-link's partner profile fetch.
- Other mockup frame 4 elements: per-type icons, "Baru"/"Sebelumnya" subheads, relative time.

## Decisions

### D1 — Resolve the actor at read time (a JOIN), not at emit time (`body_data`)

The list SELECT does `LEFT JOIN visible_users vu ON vu.id = n.actor_user_id AND NOT EXISTS (<bidirectional user_blocks>)` and projects `vu.username` and `vu.display_name`.

The alternative was to snapshot `actor_username` / `actor_display_name` into `body_data` inside `NotificationEmitter.emit`. It was rejected for four reasons:
- **Staleness.** Usernames and display names are editable (username change with cooldown; display-name edit, #618). A snapshot would show an old handle for up to the 90-day retention.
- **Masking can't follow later state.** A snapshot cannot honour a shadow-ban, soft-delete or block applied *after* the emit. Masking it later would need a scrub job.
- **UU PDP erasure.** A deleted actor's name would persist inside other users' `body_data` rows until retention. Today, hard-delete already nulls `actor_user_id` through the FK.
- **Write-path churn.** It would touch the five writer services and the catalog in `docs/05` § Notifications Schema. The read-time join touches one SQL literal.

Cost: each page has at most 50 rows. Per row it adds one `users` PK seek and two `user_blocks` index probes. `user_blocks` already has the PK `(blocker_id, blocked_id)` and `user_blocks_blocked_idx (blocked_id, blocker_id)`. The work stays in the same statement, so there is no N+1. `ActorUsernameLookup` (one query per id) is deliberately **not** reused per row; it stays the FCM path's single-row lookup.

### D2 — The masking predicate mirrors `user-profile-read`'s other-user read

The predicate is `visible_users` (it excludes `deleted_at IS NOT NULL` and `is_shadow_banned`) plus `NOT EXISTS (SELECT 1 FROM user_blocks WHERE (blocker_id = n.user_id AND blocked_id = vu.id) OR (blocker_id = vu.id AND blocked_id = n.user_id))`. This is the shape `JdbcUserProfileReader` uses for "can this viewer see this user".

A notification name and the profile it links to must agree: if the profile would 404 (deleted, shadow-banned, or blocked either way), the row shows no name.

A suspended or perma-banned actor (`is_banned`) still resolves. `visible_users` and `user-profile-read` treat suspension as an auth-boundary state, not a visibility state, so the name shown matches what that user's profile and posts show elsewhere.

The bidirectional block clause is the directional-fragment form (`blocker_id = … AND blocked_id = …`). `BlockExclusionJoinRule` does not match `visible_users`, so tests are the guardrail, not lint.

### D3 — Wire shape: two additive snake_case nullable fields, null together

`NotificationDto` gains `@SerialName("actor_username") actorUsername: String?` and `@SerialName("actor_display_name") actorDisplayName: String?`.
- They are snake_case to match the sibling `actor_user_id`. The DTO is already mixed-case: bare `id`/`type`, snake for the rest.
- The app-wide `Json` has `explicitNulls = false`, so a masked actor omits both keys.
- They are either both present or both absent, because they come from one `vu` row.
- `actor_user_id` is unchanged and still returned. The deep-link resolver uses it as a route payload, and a masked actor's profile route already 404s.

`NotificationRow` (`:core:data`) gains the two nullable fields, defaulting to `null`. Only `listByUser` populates them. `findById`, the FCM dispatcher's lookup, leaves them null because push resolves the actor via `ActorUsernameLookup` (ponytail: no second row type for one extra pair of columns).

### D4 — Mobile renders the display name, falling back to the username, then to generic copy

`NotificationRow` (UI projection) gains `actorName: String?`. Its value is `actorDisplayName` if it is not blank, otherwise `actorUsername` if that is not blank, otherwise null.

The name is a display string, not a UUID, so the "no UUID in the tree" guard is unchanged. The chat deep-link already renders `partnerDisplayName` the same way.

The display name comes first because mockup frame 4 (the canonical visual reference) bolds display names, and the profile and timeline headers lead with the display name. `docs/03`'s `{username}` placeholder is amended to `{name}` with this rule.

Copy uses four new formatted CMP resources: `notif_post_liked_actor`, `notif_post_replied_actor`, `notif_followed_actor` and `notif_chat_message_actor`, each with `%1$s`. The existing generic strings stay as the null-name fallback.

The name renders bold (`FontWeight.Bold` span: frame 4's `.nitem .txt b` is weight 700, matching `PostIdentity` and the conversation list) and sits inside Unicode first-strong isolate marks (U+2068 … U+2069) so a right-to-left (e.g. Jawi) name cannot flip the paragraph direction. The copy functions live in `NotificationCopy.kt`, keeping `NotificationsScreen.kt` under the docs/11 §4 file-size soft cap. To place the span, the composable formats the resource with a sentinel character, finds the sentinel and splices the bold name in its place. This bolds the placeholder position, not the first substring match, so a name that also appears in the surrounding copy (e.g. "Pesan") is still bolded in the right place.

### D5 — The chat deep-link keeps its partner profile fetch

The `chat_message` deep-link still calls `GET /api/v1/users/{actor_user_id}`, because the thread header needs `isPremium` and the wire identity does not carry it. Only the spec sentence "the notifications wire carries no actor display name" is corrected. Behaviour is unchanged.

### Standards conformance (docs/11)

- **Backend layering (§3.1):** the SQL stays in the repository (`JdbcNotificationRepository`) and the DTO stays with the routes. The service is unchanged; JDBC still runs on its `dbDispatcher` (§3.2).
- **Serialization (§3.3):** the shared `Json` is used and the new fields are omitted when null.
- **Mobile state (§2.2) and data (§2.6):** the Compose-free `notificationsUiState` projection grows one field. ViewModel, repository, Koin and navigation are untouched. Strings go through `:shared:resources` CMP Resources (the invariant).
- **Shadow-ban and block invariants:** the read goes through `visible_users` with the bidirectional `user_blocks` fragment.

This follows the existing Pattern-Registry patterns and introduces no second pattern.

## Risks / Trade-offs

- **[Join regresses the list plan]** The page could switch away from `notifications_user_all_idx` / `notifications_user_unread_idx`. → The LEFT JOIN cannot drop or reorder outer rows, so the outer index scan plus LIMIT still drives the plan, and the `notifications` predicate is unchanged. A manual `EXPLAIN` of the joined page on the local DB is recorded in the PR verification log. There is no automated EXPLAIN test on the joined query: index toggles penalise the join partner and make such a test plan-unstable (precedent PR #599).
- **[A blocked actor's UUID is still on the wire]** `actor_user_id` was always returned, and this change does not widen it. → The name is masked; navigating to a blocked profile already 404s. Nulling the UUID is out of scope: it would change deep-link behaviour.
- **[Display names are not unique]** A display name could imitate someone else. → The same risk already exists on timeline rows and the profile header, and tapping the row opens the real profile. Username fallback only applies when the display name is blank. Whether to reserve brand / staff / system names in display names (e.g. "Tim NearYou", now shown beside system rows) is a product decision tracked in [#622](https://github.com/aditrioka/nearyou-id/issues/622).
- **[Old clients]** → The fields are additive and old clients use `ignoreUnknownKeys`. No breaking change.

## Migration Plan

No schema migration. Deploy order doesn't matter: a new backend with an old app is ignored by the app, and a new app with an old backend gets null fields and generic copy. Rollback is a plain revert.

## Open Questions

None.
