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
| Wire | `partner.location_city` on `GET /api/v1/conversations/{id}`, absent when null. Additive. |
| Mobile | `ChatFlow.loadPartner`, the thread header (city line, identity from the server, menu), block and report from the menu, the prompt trigger. Android and iOS share all of it (commonMain). |
| Admin | None. A menu report is a `user` report; the shipped report queue shows those already. |

## Decisions

### D1 — One city rule, written once

The profile's city expression moves out of `JdbcUserProfileReader.SQL_OTHER` into one function in the `user` package:

```kotlin
internal fun personCitySql(person: String, viewer: String): String = """
    CASE
        WHEN ${effectivePrivateSql(person)}
             AND NOT EXISTS (SELECT 1 FROM follows WHERE follower_id = $viewer AND followee_id = $person.id)
        THEN NULL
        ELSE (SELECT NULLIF(vp.city_name, '')
                FROM visible_posts vp
               WHERE vp.author_id = $person.id
               ORDER BY vp.created_at DESC, vp.id DESC
               LIMIT 1)
    END"""
```

`person` is a `visible_users` alias and `viewer` is a SQL expression: `?` in the profile read (so its bind order does not change) and the page's viewer column in the chat read. Both arguments are compile-time constants at every call site and are checked against a plain identifier or `?` shape, as `effectivePrivateSql` checks its alias.

Why not have the app call `GET /api/v1/users/{partnerId}` for the city: that is a second request on every thread open, it reads counts the thread does not show, and it would put the partner id into a profile request from the chat screen only to read one string. Why not copy the SQL: the two would drift, and the location rule is the one place where drift leaks.

### D2 — Only the by-id read carries the city

`findMyConversation` wraps its existing query once more:

```sql
SELECT conv.*,
       (SELECT <personCitySql("pu", "conv.viewer_id")>
          FROM visible_users pu
         WHERE pu.id = conv.partner_id
           AND NOT EXISTS (SELECT 1 FROM user_blocks ub
                            WHERE (ub.blocker_id = conv.viewer_id AND ub.blocked_id = pu.id)
                               OR (ub.blocker_id = pu.id AND ub.blocked_id = conv.viewer_id))) AS partner_location_city
  FROM ( /* the by-id read with its last message */ ) conv
```

- A hidden or deleted partner has no `visible_users` row, so the city is NULL.
- A block in either direction makes it NULL. The profile read 404s in that case; chat history stays readable after a block (`docs/02` § 5), so the conversation still returns, without the city.
- A private partner the caller does not follow gets NULL from the shared rule.

The list does not carry it: no row in the list shows a city, and the rule costs one `visible_posts` probe per row. `ConversationListRow` gets a nullable `partnerLocationCity`, which the list leaves null and `PartnerProfileDto` drops under `explicitNulls = false`.

**The location exception.** `openspec/project.md` limits non-admin location reads to `display_location`. `city_name` is not a coordinate. The `posts_set_city_tg` trigger, the one sanctioned reverse-geocode path, writes it from the stored point, and it is the public label every post card and the profile header already show. The operator accepted it in the chat header as an explicit exception on 2026-12-18 (STG-9), on these terms: the same text as on post cards and the profile, the same visibility rules, no coordinate, and no distance to a person. The spec and `docs/06` record it. No `display_location` or `actual_location` is read by this change.

### D3 — The thread reads its partner on entry

`ChatFlow` gets `loadPartner(conversationId): ThreadPartnerOutcome`. `ChatRepository` implements it with the existing `ConversationsApiClient.getConversation`:

- `Loaded(ThreadPartner(userId, username, displayName, isPremium, locationCity))`
- `Unavailable`: a 404, any other non-200, a transport failure or an unparseable body.

The ViewModel calls it once on creation, again on every `retry()` (pull-to-refresh) and after a successful block. It keeps `userId` in a private field and exposes `header: StateFlow<ThreadHeader>`:

```kotlin
data class ThreadHeader(
    val displayName: String,
    val username: String,
    val isPremium: Boolean,
    val city: String?,
    val hasMenu: Boolean,
)
```

The first value comes from the route, so the header paints at once. A loaded partner replaces it with the server's values, so a partner who was renamed or hidden since the list was read shows correctly. `Unavailable` keeps the route values and no menu; the next pull-to-refresh tries again. A masked partner (`akun_dihapus`, the existing `isMaskedPartner` test) never has a menu or a city.

The header is a separate signal from the content `uiState`, like the send bar and the report one-shots (docs/11 § 2.2): it changes independently of the message list.

The subtitle line shows the pin and the city when `city` is non-null, else `@username`, as today. Frame 5's `.st` line: 12sp (`bodySmall`), `onSurfaceVariant`, a 13dp filled pin in `locationPin`, 4dp gap. It reuses the `ic_post_location` drawable the profile header and post cards use.

### D4 — The menu reuses the profile's actions

An `IconButton` with `ic_more_vert` ("Opsi lainnya", the profile kebab's description) sits in the `TopAppBar` actions while `hasMenu` is true. Its `DropdownMenu` has:

| Item | Copy | Effect |
|---|---|---|
| Lihat profil | new string `chat_menu_view_profile` | one-shot `openProfileUserId: StateFlow<String?>`; the screen calls `onOpenProfile(id)` and clears it; the host pushes `ProfileRoute(id)` |
| Blokir @{username} | `profile_block_action` | `BlockConfirmDialog` → `BlockSubmitter.submit(userId)` |
| Laporkan | `profile_report_action` | `ReportDialog(title = profile_report_reason_title)` → `ReportSubmitter.submit(ReportTargetType.USER, userId, …)` |

`ProfileRoute` already carries a user id as its resource key. `ChatThreadRoute` still carries none; the id goes from the ViewModel to the host only at the moment of the tap.

Results reuse the profile's copy through one thread-level one-shot `menuMessage`:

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

The profile closes after a block. The thread does not: the history stays readable after a block (`docs/02` § 5), and the user may want to report a message from it. A successful block sets a private `blockedHere` flag that `sendBarState` treats like a `Blocked` send, so the send-blocked banner shows at once instead of after the next failed send. The header re-reads the partner, so the city goes away (D2). The menu stays: blocking again is a no-op on the server (`ON CONFLICT DO NOTHING`), and reporting after a block is allowed.

### D6 — The notification prompt follows a stored message

`docs/03` asks for the permission "at the first chat message sent/received". The thread asks only after a send. The ViewModel adds `hasStoredMessage: StateFlow<Boolean>`, true once the REST history or the realtime stream holds a message (optimistic rows do not count). The screen runs the same check as after a send (OS status `NOT_DETERMINED` and the per-install one-shot claimed) when it becomes true. That covers three paths with one rule:

- a received message, on opening the thread or arriving while it is open;
- a post shared through the share picker, whose thread opens with that message;
- an older conversation the user already wrote in.

The send trigger stays, for a new conversation whose first message is the user's. The one-shot keeps it to one prompt per install.

## Standards conformance (docs/11)

| Concern | Pattern used |
|---|---|
| State holder | Route-scoped `ChatThreadViewModel`; the content `uiState` is unchanged; header, menu message and profile target are separate `StateFlow`s (§ 2.2). |
| One-shot navigation | Nullable `StateFlow` cleared by the screen after it navigates, as `ProfileViewModel`'s open-chat target. |
| Data layer | `ChatFlow` interface + `ChatRepository`, over the existing `ConversationsApiClient`; non-2xx is a value. |
| Block / report | Shared `BlockSubmitter` / `ReportSubmitter`, `BlockConfirmDialog` / `ReportDialog`. No second path. |
| Backend layering | Repository SQL, route maps to DTO; shared SQL fragment as a function, like `effectivePrivateSql`. |
| Strings | One new string in `:shared:resources`; everything else reuses profile copy. |

No new pattern, so no Pattern Registry change.

## Risks / Trade-offs

- **A stranger's city in a chat.** The partner may be someone the user has never followed. That is already true of the profile: anyone who can open the chat can open the profile and see the same city. The rule hides it in the same cases, and adds the block case the profile covers with a 404.
- **One more request per thread open.** The by-id read is one indexed row plus one `visible_posts` probe. It does not block the first paint.
- **Subtitle swap.** The line can switch from `@username` to the city when the read returns. It is one line of small text in the header; holding the line empty until the read returns would be worse on a slow network.
- **Prompt on opening an old thread.** A user who wrote before this change and never saw the prompt sees it the first time they open such a thread. That is the "first message sent/received" moment `docs/03` describes, once per install.

## Migration Plan

None. No schema change. The wire field is additive and absent for older servers, which the app treats as "no city".

## Open Questions

None.
