## Context

Three reads do not follow the visibility rules that the rest of the app applies:

| Read | Today | After |
|---|---|---|
| `GET /api/v1/blocks` | the name in a row depends on the blocked account's moderation state | the row shows the account's current name, display name and Premium flag |
| `chat_message` notifications: list, unread count, mark-read, `notifications.csv` | listed independently of the message | the notification and its message are visible together |
| `chat_message_redacted` notifications | listed independently of the message | the same rule |
| `likes.csv` | every like in the table | the likes the in-app liked list shows, plus every like on the requester's own posts |

**Who decided what.** The operator decided on 2026-12-23: the block list, the `chat_message` rule, and for `likes.csv` that likes on a shadow-banned author's posts are left out while likes on own posts always stay. The rest are design decisions of this change: the redaction notice (D3), the mark-read endpoints (D4), and the other rules of the in-app list for `likes.csv` (D5).

## Goals / Non-Goals

**Goals**
- The block list names every blocked account that still exists, always in the same way.
- A chat notification and its message are visible to the recipient at the same time.
- The export shows the same likes and notifications as the app.
- A requester's own data stays complete, whatever their own state.

**Non-Goals**
- Any change to like, reply and follow notifications, to push, or to when a notification is written.
- Any change to the thread, the conversation list or the liked list.
- A migration, or an app or admin change.

## Decisions

### D1: The block list reads `users`, with the placeholder only for a deleted account

`LEFT JOIN users u ON u.id = b.blocked_id AND u.deleted_at IS NULL`, with the `COALESCE` placeholders as they are. The rows are the caller's own blocks: they chose these accounts and knew the names when they did. The guard on `deleted_at` stays because `POST /blocks` accepts a deleted target, so such a row can exist although deletion removes the older ones.

The raw read carries `@AllowMissingBlockJoin`: excluding blocked accounts from the block list would empty it.

### D2: One shared predicate decides whether a chat notification is listed

`JdbcNotificationRepository.VISIBLE_TO_RECIPIENT_PREDICATE`, a public SQL constant over the alias `n`, next to the existing `UNREAD_ONLY_PREDICATE`:

```sql
NOT EXISTS (
  SELECT 1 FROM users su
   WHERE su.is_shadow_banned = TRUE
     AND su.id = CASE n.type
           WHEN 'chat_message' THEN n.actor_user_id
           WHEN 'chat_message_redacted' THEN
             (SELECT cm.sender_id FROM chat_messages cm
               WHERE cm.id = n.target_id AND cm.sender_id <> n.user_id)
         END)
```

- **Raw `users`, not `visible_users`.** It is the thread's own test, so the two cannot disagree. The view has a further condition that the thread does not have.
- **Any other type** gives `NULL` in the `CASE`, matches nothing and is listed.
- **`cm.sender_id <> n.user_id`** keeps the sender's own redaction notice, as the thread keeps their own message. `chat_message` needs no such test: nobody is notified about their own message.
- **In `WHERE`, before `LIMIT`.** Dropping rows after the fetch would make a full page look like the last one. That bug existed once (audit finding 03-#8).

Rejected: deleting or marking the rows when an account is hidden. It would need a writer at every place that changes the flag, and the rows could not come back.

### D3: `chat_message_redacted` follows the same rule

When a moderator removes a message, both participants get a notice about it. The notice belongs to the message in the same way a `chat_message` row does, so the same predicate covers it: the notification and its message are visible together. The row has no actor, so the sender is looked up through the message in `target_id`.

This is a design decision of this change, one `CASE` branch on top of D2.

### D4: The mark-read endpoints use the predicate too

A design decision of this change. Without it, `read-all` would return a `marked_read` higher than the unread count the user just saw, and would mark rows as read that the user never saw. With it, a left-out row does not exist for any of the four endpoints, and comes back in the state it had. `PATCH /:id/read` on such a row is the 404 of an unknown id. The app treats that answer as "nothing to do".

### D5: `likes.csv` takes all rules of the liked list, and every like on own posts

**Decided by the operator:** likes on a shadow-banned author's posts are left out, and likes on own posts always stay.

**Design decision: the list's other rules apply too** (blocks, private accounts, auto-hidden and deleted posts). The follow list set the precedent (#668, design D1): copy the in-app rule as a whole, not a selection.

- One rule is easier to state, to explain to a user ("matches the list in the app") and to test than an export-only variant.
- With only one of the rules, the file and the app would still disagree, now about blocked, private, deleted and auto-hidden posts.

**The exception is the requester's own posts.** The in-app list leaves out a deleted own post. The export keeps that like, because `posts.csv` keeps the deleted post during its grace period, and it concerns nobody else. The condition looks only at the author id, never at the requester's state or the post's state.

The query keeps one bind parameter: `post_likes` by `user_id`, and then `EXISTS (own post)` or `EXISTS (visible_posts ⋈ users … the liked list's predicate)`, with the shared `effectivePrivateSql` fragment. As with the follow list, the copied rule cannot drift: a test compares the export with the real `JdbcProfilePostsRepository.likedPosts`.

Rejected: calling `likedPosts` from the gather. It takes a second pooled connection, loads content and authors the export must not carry, and is a paged contract.

### D6: `notifications.csv` interpolates the same constant

`DataExportGatherRepository` already lives in a module that uses SQL fragments from `:infra:supabase` (`effectivePrivateSql` in the hard-delete worker). A test compares the export with the real `listByUser`.

### D7: README wording

Both lines get "sesuai daftar di aplikasi" (matches the list in the app), as on the follow-list line. It is true for every user and the same text for every user. `schema_version` stays 1.

## Standards conformance

- Backend layering and JDBC (`docs/11` § 3): SQL stays in the repositories, one parameterized statement per read, no new query round trip.
- One definition per rule: the shared predicate follows `UNREAD_ONLY_PREDICATE` and `effectivePrivateSql`. No new pattern, no Pattern Registry change.
- Lint: `@AllowMissingBlockJoin` with a reason on the block-list read and on the predicate.

## Cross-layer scope (docs/12)

Backend only, and complete as such: no field is added, removed or retyped. The app renders whatever rows and names it gets. The admin panel reads none of these. Nothing is deferred.

## Risks / Trade-offs

- **Completeness under UU PDP.** The archive leaves out likes and chat notifications the database holds. The same question is open for the follow list. `docs/08` Open Decision 6 carries it to the legal check before launch, now with all three.
- **Cost of the unread count.** It was an index-only count. It now reads each unread row and probes `users` by primary key for the chat rows. The number of rows is bounded by the 90-day retention. The plan and the time are measured on a large made-up data set (task 5.3).
- **Cost of `likes.csv`.** A few primary-key probes per like, in a background worker.
- **A push that was already delivered stays on the phone**, as with every other notification. Tapping it opens the thread as before.

## Migration Plan

None. The change is read-only SQL. Rolling back the deploy restores the old answers, and no data has changed.

## Open Questions

The other rules of the in-app list for `likes.csv` (D5) wait for the operator's confirmation. The likes part is built last.
