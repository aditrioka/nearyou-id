## Context

The chat thread (`ChatThreadScreen`, mockup frame 5) draws its header only from `ChatThreadRoute`: avatar, name, Premium badge and `@username`, as the conversation list or the profile knew them when the user tapped. The thread never reads its conversation, so it has no partner id and no city, and it cannot offer anything that needs the partner id: open the profile, block, report the person. Today a user can report a single received message (long press) but cannot block from the chat at all.

The pieces exist elsewhere:

- `GET /api/v1/conversations/{id}` returns one conversation with its partner (`chat-conversations` § "Get-conversation-by-id endpoint"); the push-tap path already reads it (`NotificationsRepository.resolveConversationPartner`).
- The profile header computes the person's city (`user-profile-read` § "The header location is the newest visible post's city") in `JdbcUserProfileReader.SQL_OTHER`.
- The profile kebab blocks and reports through the shared `BlockSubmitter` / `ReportSubmitter` seams, the shared `BlockConfirmDialog` / `ReportDialog`, and existing copy.
- The one-time notification rationale (`NotificationPromptOneShot` + `NotificationPermissionController`) is already in the thread, keyed on a successful send.

## Goals / Non-Goals

**Goals:**
- Show the partner's city in the thread header with exactly the profile header's visibility rule, and never a distance.
- Give the thread a menu: "Lihat profil", "Blokir @{username}", "Laporkan".
- Ask for notifications the first time a thread shows a stored message, whoever wrote it.

**Non-Goals:**
- Read receipts and their setting (`chat-read-receipts`, next change).
- The Pesan bottom tab (`chat-bottom-nav-section`).
- An online dot, a distance to a person, message-text search (left out on purpose, #590).
- Unblocking from the chat. Unblock stays in Settings › Daftar Diblokir.

## Layers (docs/12)

| Layer | This change |
|---|---|
| Backend | The by-id read projects `partner_location_city` through a SQL fragment shared with the profile read. |
| Wire | `partner.location_city` on `GET /api/v1/conversations/{id}`, absent when null. Additive; the app's `Json` ignores unknown keys, so older builds are unaffected. |
| Mobile | `ChatFlow.loadPartner`, the thread header (city line, identity from the server, menu), block and report from the menu, the prompt trigger. Android and iOS share all of it (commonMain). |
| Admin | None. A menu report is a `user` report; the shipped report queue shows those already. |

## Decisions

### D1 — One city rule, written once, safe for any caller

The profile's city expression moves out of `SQL_OTHER` into one top-level function in `JdbcUserProfileReader.kt`. It is a complete scalar subquery: it finds the person in `visible_users` and applies the bidirectional `user_blocks` exclusion itself, so a later caller cannot forget either.

```kotlin
internal fun personCitySql(personId: String, viewerId: String): String = """
    (SELECT CASE
                WHEN ${effectivePrivateSql("city_u")}
                     AND NOT EXISTS (SELECT 1 FROM follows f
                                      WHERE f.follower_id = $viewerId AND f.followee_id = city_u.id)
                THEN NULL
                ELSE (SELECT NULLIF(city_p.city_name, '')
                        FROM visible_posts city_p
                       WHERE city_p.author_id = city_u.id
                       ORDER BY city_p.created_at DESC, city_p.id DESC
                       LIMIT 1)
            END
       FROM visible_users city_u
      WHERE city_u.id = $personId
        AND NOT EXISTS (SELECT 1 FROM user_blocks city_b
                         WHERE (city_b.blocker_id = $viewerId AND city_b.blocked_id = city_u.id)
                            OR (city_b.blocker_id = city_u.id AND city_b.blocked_id = $viewerId)))"""
```

- Both arguments are SQL expressions fixed at the call site: `?` or `alias.column`. They are checked against that shape, as `effectivePrivateSql` checks its alias, so the fragment can never splice anything else.
- The profile read calls `personCitySql("vu.id", "?")`. Its viewer is now bound three times inside the fragment (follows, then the two block sides), so `readOtherProfile`'s bind indices shift. The profile's outer block check stays; the inner one is redundant there and costs one index probe.
- The fragment contains `user_blocks` with both `blocker_id =` and `blocked_id =`, so `BlockExclusionJoinRule` passes without an allowlist entry.
- Living in `JdbcUserProfileReader.kt` keeps the pinned `effectivePrivateSql(` caller list in `TimelineSelfArmLiteralTest` unchanged. That test gains one more pin: `personCitySql(` is called only by `JdbcUserProfileReader` and `ChatRepository`.

Why not have the app call `GET /api/v1/users/{partnerId}` for the city: a second request on every thread open, counts the thread does not show, and a profile read that 404s on a block where the chat must still open. Why not copy the SQL: the location rule is the one place where drift leaks.

### D2 — Only the by-id read carries the city

`findMyConversation` wraps its existing query once more:

```sql
SELECT conv.*, <personCitySql("conv.partner_id", "conv.viewer_id")> AS partner_location_city
  FROM ( /* the by-id read with its last message, unchanged */ ) conv
```

The cases fall out of D1:

- A hidden or deleted partner has no `visible_users` row, so the city is NULL. (Posts of a deleted author stay in `visible_posts`; the `visible_users` lookup is what hides them here.)
- A block in either direction makes it NULL. The profile read 404s in that case. Chat history stays readable after a block (`docs/02` § 5), so the conversation still returns, without the city. The shipped spec sentence "SHALL NOT filter on `user_blocks`" is narrowed to the returned row, so a later clean-up cannot remove the city's block check in its name.
- A private partner the caller does not follow gets NULL from the shared rule (grace window and the stored outcome of a deleted account included).

The list does not carry it: no row in the list shows a city, and the rule costs one `visible_posts` probe per row. `ConversationListRow` gets a nullable `partnerLocationCity`, which the list leaves null and `PartnerProfileDto` drops under `explicitNulls = false`.

**The location exception.** `openspec/project.md` § Key Architectural Decisions ("Coordinate fuzzing") says non-admin reads use `display_location` only. The spatial lint rule under § Coding Conventions is about `ST_DWithin` / `ST_Distance` and is not touched. `city_name` is not a coordinate. The `posts_set_city_tg` trigger, the one sanctioned reverse-geocode path, writes it from the stored point, and it is the public label every post card and the profile header already show. The operator accepted it in the chat header as an explicit exception on 2026-12-18 (STG-9), on these terms: the same text as on post cards and the profile, the same visibility rules, no coordinate, and no distance to a person. The canonical record is a note under "Coordinate fuzzing" in `openspec/project.md`; `docs/06` and the spec point to it. No `display_location` or `actual_location` is read by this change.

### D3 — The thread reads its partner on entry

`ChatFlow` gets `loadPartner(conversationId): ThreadPartnerOutcome`. `ChatRepository` implements it with the existing `ConversationsApiClient.getConversation`:

- `Loaded(ThreadPartner(userId, username, displayName, isPremium, locationCity))`
- `Unavailable`: a 404, any other non-200, a transport failure or an unparseable body.

The ViewModel calls it once on creation, again on every `retry()` (pull-to-refresh) and after a successful block. The latest read wins: a new read cancels the job in flight, so a slow early answer cannot bring back a city after a block. The route's display fields become constructor arguments, so the first header paints at once.

- Only `Loaded` writes the header. `Unavailable` leaves whatever the header holds: the route values with no menu before the first success, the last loaded partner after one. A failed refresh never takes the city or the menu away.
- A loaded partner replaces the route values with the server's, so a partner who was renamed or hidden since the list was read shows correctly.
- A masked partner (`akun_dihapus`, the existing `isMaskedPartner` test) gets no city and no menu, and the ViewModel does not keep its id. The server still returns the real id for a hidden partner; nothing on the thread can use it.
- The partner id stays in a private field. It leaves the ViewModel only as the block or report argument and as the one-shot profile target (D4). `ConversationsApiClient`'s `PartnerProfileDto` comment, which forbids the id in UI state and on the back stack, is amended to name this one-shot and `ProfileRoute`, the existing resource key.

The subtitle line shows the pin and the city when the header has a city, else `@username`, as today. Frame 5's `.st` line: 12sp (`bodySmall`), `onSurfaceVariant`, a 13dp filled pin in `locationPin`, 4dp gap. It reuses the `ic_post_location` drawable the profile header and post cards use.

### D4 — The menu reuses the profile's actions

An `IconButton` with `ic_more_vert` ("Opsi lainnya", the profile kebab's description) sits in the `TopAppBar` actions while the header has a menu. Its `DropdownMenu` has:

| Item | Copy | Effect |
|---|---|---|
| Lihat profil | new string `chat_menu_view_profile` | one-shot `openProfileUserId`; the screen calls `onOpenProfile(id)` and clears it |
| Blokir @{username} | `profile_block_action` | `BlockConfirmDialog` → `BlockSubmitter.submit(userId)` |
| Laporkan | `profile_report_action` | `ReportDialog(title = profile_report_reason_title)` → `ReportSubmitter.submit(ReportTargetType.USER, userId, …)` |

- The host opens the profile through a new back-stack helper `openProfile(userId)` in `BackStackExtensions.kt`: when the entry under the thread is already `ProfileRoute(userId)` (the thread was opened from that profile's "Kirim pesan"), it pops back to it; otherwise it pushes `ProfileRoute(userId)`. `ProfileRoute` already carries a user id as its resource key; `ChatThreadRoute` still carries none.
- The two dialogs' open flags are composable-local `remember` state, as `ProfilePostsSection` holds the profile's.
- A menu report is a `user` report, the same as the profile's: it carries no conversation context. Reporting a specific message stays the long-press path.

Results reuse the profile's copy through one one-shot `menuMessage`:

| Outcome | Copy |
|---|---|
| Block `Blocked` | `profile_block_success_toast` ("Pengguna telah diblokir") |
| Block `RateLimited` | `profile_block_rate_limited` |
| Report `Submitted` | `profile_report_success_toast` |
| Report `Duplicate` | `profile_report_duplicate` |
| Report `RateLimited` | `profile_report_rate_limited` |
| Any `NetworkError` | `profile_action_failed` |

The message-report path stays as it is: its own dialog title and its own mapping (a duplicate message report shows the success copy).

### D5 — After a block the thread stays

The profile closes after a block. The thread does not: the history stays readable after a block (`docs/02` § 5), and the user may want to report a message from it.

- A `Blocked` result sets the existing send outcome to `SendOutcome.Blocked`, so `sendBarState` shows the send-blocked banner at once, exactly as after a blocked send. The next send clears and re-sets it from the server's answer.
- The header drops its city at once and re-reads the partner, which returns no city (D2). Dropping it locally keeps it gone even when the re-read fails.
- While a block is in flight, a second confirm is ignored, so the seam is called once.
- The menu then offers only "Laporkan" for the rest of this visit: blocking again would be a no-op, and the profile now 404s. A later visit shows all three again. A repeat block is idempotent on the server (`ON CONFLICT DO NOTHING`, 204) and the profile shows its not-found state, as from any other entry point.
- A block by the partner is not revealed. The by-id read does not say who blocked whom, so the menu stays whole; the city is absent, as it is for a partner with no city; "Lihat profil" shows the profile's not-found state; the send-blocked banner appears on the next send, as today.

### D6 — The notification prompt follows a stored message

`docs/03` asks for the permission "at the first chat message sent/received". The thread asks only after a send. A thread now knows when it holds a stored message: one in the REST history or the realtime stream (optimistic rows do not count). The screen runs the same check as after a send (OS status `NOT_DETERMINED` and the per-install one-shot claimed) when that first becomes true. One rule covers:

- a received message, on opening the thread or arriving while it is open;
- a post shared through the share picker, whose thread opens with that message;
- an older conversation of the user's own, on a fresh install. That case goes a little past "received"; it is the same once-per-install prompt and needs no second rule.

The send trigger stays, for a new conversation whose first message is the user's. The one-shot keeps it to one prompt per install.

On iOS the prompt does not show today. The push-token step asks for notification authorization right after sign-in (`mobile-fcm-token-registration` § "iOS requests only the minimal notification authorization that token acquisition structurally requires"), so by the time a thread opens the status is no longer `NOT_DETERMINED`. This change leaves that timing as it is; `docs/03` § Notification Permission records it.

### D7 — One new state signal

docs/11 § 2.2 asks for one `StateFlow` per ViewModel with one-shots as nullable fields, and lists ViewModels with several flows as debt. The shipped `mobile-chat` spec, though, requires this thread's send bar and message-report one-shots to stay separate from the content `uiState`. This change does not consolidate them (that is a `mobile-chat` requirement change of its own) and does not add five more flows either: the header, `menuMessage`, `openProfileUserId`, the "only Laporkan" flag and `hasStoredMessage` are fields of one `chrome: StateFlow<ThreadChrome>`.

## Standards conformance (docs/11)

| Concern | Pattern used |
|---|---|
| State holder | Route-scoped `ChatThreadViewModel`; the content `uiState` is unchanged; the new signals are one `chrome` flow with nullable one-shots (§ 2.2, D7). |
| One-shot navigation | A nullable field cleared by the screen after it navigates (§ 2.2). |
| Navigation | `ProfileRoute` pushed (or popped back to) by a `BackStackExtensions` helper; no user id in `ChatThreadRoute`. |
| Data layer | `ChatFlow` interface + `ChatRepository`, over the existing `ConversationsApiClient`; non-2xx is a value. |
| Block / report | Shared `BlockSubmitter` / `ReportSubmitter` (Koin singles injected in the screen, which builds the ViewModel), `BlockConfirmDialog` / `ReportDialog`. No second path. |
| Backend layering | Repository SQL, route maps to DTO; shared SQL fragment as a function, like `effectivePrivateSql`. |
| Strings | One new string in `:shared:resources`; everything else reuses profile copy. |

No new pattern, so no Pattern Registry change.

## Risks / Trade-offs

- **A stranger's city in a chat.** The partner may be someone the user has never followed. That is already true of the profile: anyone who can open the chat can open the profile and see the same city. The rule hides it in the same cases, and adds the block case the profile covers with a 404.
- **One more request per thread open.** The by-id read is one indexed row plus one `visible_posts` probe. It does not block the first paint.
- **Subtitle swap.** The line can switch from `@username` to the city when the read returns. It is one line of small text; holding it empty until the read returns would be worse on a slow network.
- **Prompt on opening an old thread.** A user who wrote before this change and never saw the prompt sees it the first time they open such a thread, once per install.

## Verification

- Local end-to-end with two accounts against a local backend, on Android and on iOS. The STG-9 brief asks for before/after evidence on both platforms next to frame 5, so the iOS simulator run is in scope here despite the Android-only default for staging-push changes.
- No staging branch deploy and no staging write in this run (STG-9 brief). The hub checks staging after the merge, as for `chat-list-preview-search`.

## Migration Plan

None. No schema change. The wire field is additive and absent for older servers, which the app treats as "no city".

## Open Questions

None.
