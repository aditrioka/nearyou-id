## Context

- `post_likes` (V7) has the primary key `(post_id, user_id)` and the index `post_likes_post_idx (post_id, created_at DESC)`.
- `GET /api/v1/posts/{post_id}/likes/count` counts `post_likes` joined to `visible_users`, so shadow-banned and deleted likers do not count. The `post-likes` spec forbids a block filter on it: a number that changes with the reader's block list would let the reader work out who is behind it.
- `reply_count` follows the same two rules, plus "not a deleted reply". So the block rule is the same for both counters.
- Seven queries return posts to a card or a header: Nearby, Following, Global, own posts, author posts, liked posts, single post. The guest feed is the eighth. All of them already project a reply count and `edited_at` for each listed row.

## Goals / Non-Goals

**Goals**
- `like_count` on every post read, always equal to the endpoint for the same post at the same moment.
- No extra query per row or per page.
- An installed app that does not know the key keeps working.

**Non-Goals**
- Drawing the number in the app (deferred, D5).
- A stored counter column (D3).
- Changing the endpoint's answer, its 404 rule or its shape.

## Decisions

### D1: One SQL constant for the endpoint and the feeds

```kotlin
const val VISIBLE_LIKE_COUNT_SQL: String =
    "SELECT COUNT(*) FROM post_likes pl JOIN visible_users vu ON vu.id = pl.user_id WHERE pl.post_id ="
```

The endpoint runs `"$VISIBLE_LIKE_COUNT_SQL ?"`. The reads project `($VISIBLE_LIKE_COUNT_SQL p.id) AS like_count`. "The same number" is then a property of the code and not of eight copies. It sits next to `POST_EDITED_AT_SQL`, the existing shared fragment of these queries. A test still compares the numbers over HTTP on every wire.

*Alternative*: copy the subquery eight times, as `reply_count` does today. Rejected: one missed edit and a feed disagrees with the detail screen. Moving `reply_count` to a constant too would be tidy, but it is not part of this change.

### D2: A scalar subquery in the outer select

The count is projected in the outer select, on the row that is already resolved, like `edited_at`. So a post the reader may not see yields no number, and the arms, filters, sort keys and limits stay untouched. PostgreSQL computes an expensive select column after `ORDER BY … LIMIT`, so the two-arm queries count for the 31 rows that are returned, not for the 62 that are merged. A `LEFT JOIN LATERAL`, the older `reply_count` shape, would count for all 62.

### D3: Count at read time

The count costs one index range per listed post plus one primary-key lookup per like. That is fine at the current size, and it is what the endpoint does today. A counter column on `posts` would read faster, but it has to follow likes, unlikes, shadow bans, lifted bans and account deletions, and a miss would break the "same number" rule.

The cost is measured: `EXPLAIN (ANALYZE, BUFFERS)` of all eight queries before and after, first page and cursor page, on 5,000 users and 200,000 posts, with ordinary posts and with a page of heavily liked posts. The result goes in the PR body. If a page of popular posts ever becomes slow, the stored counter is the next step.

### D4: Which wires

| Read | Shows | `like_count` |
|---|---|---|
| Nearby, Following, Global | post card | added |
| Profile: author, own, liked lists | post card | added |
| Single post, and a reply's parent post | post header | added |
| Guest feed | post card | added |
| Search results | search card, no counters today | not added |
| Chat shared-post copy | frozen copy, no counters today | not added: a stored number would go stale |
| Post create, edit, delete and history responses | no counters today | not added |
| Admin | own tables | not applicable |

The key is `like_count`, next to `reply_count` and `liked_by_viewer`, which are snake_case on these otherwise camelCase wires. It is a `Long`, like the endpoint's `count`. The server field has no default value, because the app-wide `Json` leaves defaults out and `0` would then be missing.

**Guests.** `guest-global-feed` closes the guest key list and says the query must not join `post_likes`. That rule protected the like *state*, which needs a reader. A count has no reader in it, the number is the same for everyone who is signed in, and the mockup's guest card shows it. Both sentences are changed on purpose.

### D5: Layers (docs/12)

Backend ships now. Admin has no post card with counters, so nothing is missing there. Mobile is deferred as an explicit requirement in `post-likes`, blocker category (b): the shared post card is being rebuilt in its own change, and the number is drawn on the rebuilt card. Tracked by [#756](https://github.com/aditrioka/nearyou-id/issues/756).

### Standards conformance

Builds on the registered patterns only: route → service → repository with the SQL in `:infra:supabase` (docs/11 § 3.1), a shared SQL fragment for a rule used by several queries (`POST_EDITED_AT_SQL`, `premiumBadgeSql`), one DTO mapping per wire. No deviation, so no registry amendment.

## Risks / Trade-offs

- **A shadow-banned user can notice that their own like does not count.** `liked_by_viewer` is `true` and the number does not include them. `docs/06` already lists this for the like counter, and the `post-likes` spec calls it a documented residual. One response now holds both facts, so it is easier to see once the app draws the number, and the client cache that `docs/06` named as a mitigation does not exist in the app. A number that counts the reader's own like would hide it, but then the number differs between readers, which the spec forbids. Accepted, and the docs/06 row now says so.
- **Very popular posts cost more per page** (D3). Measured, with a named next step.
- **The guest feed is cached in the process for 5 seconds**, so a new like shows there a few seconds later. Accepted, as for the other fields.
- **The number on a loaded feed is as old as the page**, like the reply count.
