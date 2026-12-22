## Context

`CreatePostService` calculates a post's `display_location` from its real position, its id and `JITTER_SECRET` (`coordinate-jitter`). The id is different for every post, so the shift is too. Nearby uses `display_location` on a 0.01° grid (`nearby-timeline`), and the area density gate counts posts by the same grid (`post-area-density-cap`).

## Goals / Non-Goals

**Goals**

- Posts by one author from one place share one shown position. Two positions count as one place when they find the same shown position (D1).
- The shown position stays close to the real one, with a fixed limit.
- The create path keeps reading no `actual_location`.

**Non-Goals**

- A change to the size or the calculation of a new shift.
- One shown position for several authors at the same place.
- A stored table of places, a new column or a new index.
- Recalculating stored posts.

## Cross-layer scope

| Layer | Change |
|---|---|
| Backend | One lookup before the shift is calculated |
| Mobile | None. Same request, same response |
| Admin | None. It shows no `display_location` |

No layer is deferred.

**Standards conformance.** The SQL is in the repository and the rule in the service (`docs/11` § 3.1). The lookup runs on the bounded dispatcher (§ 3.2). No new pattern.

## Decisions

### D1. Compare the new position with the author's earlier shown positions

```sql
SELECT ST_Y(display_location::geometry) AS lat, ST_X(display_location::geometry) AS lng
  FROM posts
 WHERE author_id = :author
   AND ST_DWithin(display_location, <position of the new post>, 750)
 ORDER BY created_at, id
 LIMIT 1
```

A row means a known place: the new post stores exactly that point. No row means a new place: the shift is calculated as before, from the id of the new post.

- **No drift.** The new position is compared with the shown position itself, never with the position of the previous post. So every post is within 750 m of its shown position, however long a chain of posts is.
- **Only `display_location` is read.** The position of the new post is a parameter.
- **Exact copy.** The point is read and written as two doubles, so the stored values are equal.

Why 750 m: a new shift is at most 500 m, so a post within 250 m of the first post at a place always finds a shown position: that of the place, or an older one that also fits. A place gets at most one new shift while its posts are stored. A post more than 1,250 m away never shares the shift of the first post. Between the two it depends on where the shown position is.

The rule has one limit, 750 m. A place that lies close to that limit from an older shown position can use either of the two. Both are at most 750 m away, and no further shift is added.

Alternatives:

- **Compare the real positions, limit 500 m.** This reads `actual_location`, needs a separate rule against drift, and lets a shown position be up to 1,000 m from the post.
- **A fixed grid per author, without a lookup.** A place on the edge of a grid cell would switch between two shown positions.
- **A larger limit.** Fewer shown positions, but less exact distances.

### D2. The oldest, not the nearest

If several shown positions fit, the oldest is used (`created_at`, then `id`). While the oldest row is stored, the same position gives the same answer: later posts only add newer candidates. With the nearest one, the answer could change when the author posts at another place close by.

The lookup has no minimum distance. The 50 m minimum belongs to a new shift.

### D3. Every stored row counts

The lookup has no condition on `deleted_at` or `is_auto_hidden`. Deleting a post and writing it again gives the same shown position. The place is new again once the retention sweep has removed its last row, at least 30 days after the deletion and later while a post is under moderation (`scheduled-retention-cleanup`).

This is an own-content read, limited to the caller's `author_id`. It needs the raw table, because `visible_posts` leaves these rows out, and it returns nothing to the client.

### D4. Its own read before the insert, without a lock

The order in `create` is: length, envelope, daily cap, moderation, id, **lookup**, shift if needed, area density gate, insert. The gate needs the shown position and must run before the insert, and it calls Redis. The lookup is therefore a separate read before the transaction, so that no database transaction waits for Redis.

Two posts by one author at the same moment can both find a new place. Each then gets its own valid shift. From the next post on, the older one is used. A lock would have to be held during the Redis call for a case that the app already prevents (its send button is off while a post is being sent).

If the lookup fails, no post is created. It has a time limit of 5 seconds, like the Nearby query, because it carries a position as a parameter. `docs/07` lists the log settings that belong to that limit. The error log gets no position from it.

### D5. No new index

`posts_display_location_idx` serves the query. It includes deleted rows, which `posts_author_idx` leaves out. The cost depends on the number of posts around the place, not on the author. Measured locally with 113,000 synthetic posts, on an emulated database image: under 1 ms for an ordinary place, and about 0.2 s for a place with 33,000 posts within 750 m. If a place ever becomes that busy, an index on `author_id` that includes deleted rows is the next step. Postgres estimates few rows for `ST_DWithin`; this query has no join, so the estimate does no harm.

### D6. What this means for the neighbours

- **Area density gate.** Unchanged code. It counts the shown position that is stored, so posts that share a shown position count in one cell.
- **Editing** changes the text only. The shown position stays.
- **`city_name`** still comes from the real position.
- **Changing `JITTER_SECRET`.** Shown positions are taken over from stored posts, so a new secret changes only new places. A full change recalculates all stored posts, deleted ones included, per author from the oldest to the newest and with the rule of D1, compared only with posts already recalculated and with post creation paused. Recalculating each post on its own would split places again. `docs/05` and `docs/08` say this.

## Risks / Trade-offs

- **A shown position can be 750 m from the post instead of 500 m** → only for posts written around a known place, not at it. Distances are shown in whole kilometres from 5 km up.
- **The app asks the phone for an approximate position only** → when the phone reports one spot at two positions that are further apart than the limit, the two get their own shown positions.
- **A place is new again once all its rows are removed** → see D3.
- **A later edit could reverse the order, leave deleted rows out or read `actual_location`** → one test each.
- **One more read per post** → see D5.

## Migration Plan

No schema change and no configuration. Stored posts keep their position, and the first of them within 750 m becomes the position of its place. A rollback is a revert: later posts get their own shift again.
