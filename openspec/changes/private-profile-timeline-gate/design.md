## Context

A private author's posts are already hidden from non-followers in the profile post list, the viewer's liked list, search and the guest feed. All four use one formula, `effectivePrivateSql(alias)`. The signed-in Nearby and Global timelines were left out on purpose (`private-profile`, `docs/05` § Effective private). On 2026-12-16 the operator decided to include them.

Both timelines are two-arm queries: a visible arm for everyone else's posts and a self arm for the viewer's own. Each arm filters, orders and limits on its own.

Following a private profile is immediate; there is no approval step. The gate therefore asks for a follow, not for the author's consent. This change does not alter that.

## Goals / Non-Goals

**Goals**

- One rule for every list: a private author's posts are listed only to the author and their followers.
- The same page size, cursor and response time as today.
- An explicit decision for every other read that can carry a private author's post.

**Non-Goals**

- Follow approval, or any change to what makes a profile private.
- Gating reads addressed by id, chat cards, replies or notifications (D4).
- Hiding profile identity or counts.

## Cross-layer scope

| Layer | Change |
|---|---|
| Backend | One clause and one bind in each of the two timeline repositories |
| Mobile | None. The feeds receive fewer rows; the contract is the same |
| Admin | None. It reads raw tables |

No layer is deferred.

## Decisions

### D1. The gate sits in the visible arm, before its `LIMIT`

```sql
AND (
        NOT <effectivePrivateSql("u")>
     OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)
    )
```

- **Self:** the self arm is untouched, so an author always sees their own posts. The gate needs no "or it is me" term.
- **Pages:** the clause runs before the arm's `LIMIT`, so a hidden post is skipped and the next one takes its place. A page is short only when the feed ends. The cursor is the last listed post, as before.
- **Blocks:** the two `user_blocks` filters stay. A follower who is blocked still sees nothing.
- **Formula:** `u` is the `users` row the arm already joins for the author's name, so no join is added.

Alternative: filter in Kotlin after the read. Rejected, because it shortens pages and would be a second copy of the rule.

### D2. Following needs no gate

Following returns only posts whose author the viewer follows, and a follow is what lifts the gate. The clause could never remove a row. `following-timeline` now states this, so that nobody adds it later for symmetry.

### D3. Plans: `IN`, not `EXISTS`, and no new index

Measured on PostgreSQL 16.4 + PostGIS 3.4 with 5,000 users and 200,000 posts, 100,000 of them within 20 km of the viewer. Median execution time in ms, first page.

| Read | Setup | Today | Gate with `EXISTS` | Gate with `IN` |
|---|---|---|---|---|
| Nearby 20 km | 10 % private authors | 311 | 523 | 308 |
| Nearby 20 km | 90 % private authors | 309 | over 5,000 | 282 |
| Nearby 100 km | 10 % private authors | 849 | 1,841 | 818 |
| Nearby 1 km | 90 % private authors | 6.6 | 7.0 | 10.3 |
| Global | 10 % private authors | 0.5 | 0.6 | 0.6 |
| Global | 90 % private authors | 0.6 | 1.4 | 1.6 |
| Global | viewer follows 4,999 people | 0.4 | 0.4 | 1.8 |

Cursor pages behave the same way.

- **Why not `EXISTS`,** which the other gates use: PostgreSQL 16 does not run a correlated subquery inside a parallel worker. With `EXISTS`, the author joins move out of the parallel part of the plan and can become a nested loop over every user for every post in the radius; one such run took 8.1 s. The `IN` form has no correlation, like the block filters above it, and keeps today's plan. The profile and liked lists read one author or one viewer's likes, so they do not have this problem. Search also uses `EXISTS` across authors; it was not measured here.
- **No index is needed.** The follow lookup uses `follows_follower_idx`. Global still walks `posts_timeline_cursor_idx` and skips hidden rows. Nearby still uses the location index.
- **Cost of hidden rows.** Global reads past each hidden post, as it does for blocked authors. At 90 % private this is about ten rows read per row listed.

**Already slow today, not caused by this change:** with parallel workers turned off, the current Nearby query picks the same nested loop and takes more than 5 s on this data, with or without the gate. PostGIS estimates 5 rows for a radius that holds 100,000, so the planner cannot tell join orders apart. The fix changes how the radius filter is written, which `nearby-timeline` pins, so it belongs in its own change ([#717](https://github.com/aditrioka/nearyou-id/issues/717)). Staging has far too few posts for this to show.

### D4. Every other read that can return a private author's post

Decision for all rows below: **no gate in this change** (operator confirmation pending, see Open Questions).

| Read | What a non-follower can get | Why it stays open |
|---|---|---|
| Post detail `GET /api/v1/posts/{id}` and `GET /api/v1/replies/{id}/post` | The post, if they hold its id | An id cannot be guessed: it is a UUIDv7 with 74 random bits, and this change draws them from a secure generator (see below). After this change the lists no longer hand them out; what remains is a link, a notification or a post opened earlier. Replies and likes resolve the post the same way, so a gate here would also stop a non-follower from continuing a conversation they are already in |
| Edit history, reply list, like count of that post | The same post's details | Same post, same id; they must follow whatever post detail does |
| Chat embed: sharing, the stored copy, the realtime message that carries it, opening it | The post, when someone who can open it shares it in a chat. That is a follower, or anyone else who holds the id, because sharing has no follow check | Sharing follows post detail: whoever can open a post can share it. A follower could send a screenshot just as well, and the stored copy would survive a gate anyway |
| Replies a private author writes under other people's posts | The reply | It is part of someone else's thread, not the author's own posts |
| Notifications | Nothing | `post_liked` quotes a post to its own author, `post_replied` quotes the reply, and a chat notification quotes the message text. None carries another author's post |
| Photo of a post (uploads are switched off today) | The image, if they hold its URL. The URL is public and does not expire | The same rule as the post id. Signed URLs would be a decision for the image feature |
| Profile identity and counts | The number of posts, not the posts | Already decided in `profile-post-tabs`; unchanged |

Reads that need no decision: Following (D2), data export (own content only), and the admin panel (staff).

Gating post detail later means one clause in each query that resolves a post by id, which would then answer `404`: `JdbcSinglePostRepository.findById` (which also serves the reply route), `PostEditHistoryQuery`, `JdbcPostReplyRepository`, `JdbcPostLikeRepository` and, for sharing into a chat, `JdbcEmbeddedPostResolver`. They must change together, or a post would open without its replies.

**Post ids.** Because the id is now the only barrier on these reads, it must not be predictable. `UuidV7.next()` used Kotlin's default generator, whose later output can be computed from earlier output, and every author receives their own post ids. `CreatePostService` now passes a `SecureRandom`. Existing ids stay as they are.

### D5. Deleted private accounts

Deleting an account keeps the `users` row as a tombstone and removes its follows. Two cases follow:

- **Public account:** its posts stay in the feeds as "Akun Dihapus", as today.
- **Private account:** nobody follows it any more, so its posts leave Nearby and Global for everyone. This is stricter than today, where they are shown to everyone.

**Known limit** ([#718](https://github.com/aditrioka/nearyou-id/issues/718)). Subscription events still update a deleted account (`SubscriptionEventRepository.applyStatus` matches by id only). If its Premium ends later, the formula stops applying once the 72-hour window is over. If the account was deleted inside that window, this happens when the window ends, with no further event. The posts then appear anonymized to every signed-in viewer, as they do today from the first minute. Closing this would mean deciding at deletion time what happens to a private account's posts. That is a product question about deletion, not about timelines, so the issue puts it to the operator.

## Standards conformance

Follows `docs/11` § Pattern Registry without a new pattern: the SQL stays in the `:infra:supabase` repositories, the formula comes from the shared fragment, and the self arm stays in the same string template as the block filters (`BlockExclusionJoinRule`). No divergence to declare.

## Risks / Trade-offs

- [A non-follower no longer discovers private authors through the feeds] → Intended. Their profile is still reachable through replies, follower lists and links, and shows "Ikuti untuk melihat postingannya".
- [A Premium user who turns on the private profile reaches fewer people] → Intended, and the same rule as the profile tab. The Settings row is named "Profil privat" and needs no new text.
- [A non-follower can still open a private post by id] → Accepted per D4.
- [Someone changes `IN` back to `EXISTS` to match the other gates] → A code comment on the Nearby query gives the reason and points to D3.

## Migration Plan

No migration, secret or flag. The rule applies from the first request after deploy, and a rollback restores the old one. Staging had no effectively private user on 2026-12-15, so nobody's feed changes there.

## Open Questions

1. Does the operator confirm D4, above all that post detail and chat cards stay open to a non-follower who already holds the post's id?
