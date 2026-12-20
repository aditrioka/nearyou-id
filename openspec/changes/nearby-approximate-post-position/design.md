## Context

`JdbcPostsTimelineRepository.nearby(...)` is the only query that filters by distance. It uses a post's `display_location` in three places: `ST_DWithin` in both arms of the `UNION ALL` (which posts) and `ST_Distance` in the outer SELECT (how far). The response holds only whole kilometres, never below 5 km (`timeline-display-only-location`).

Issue #717 measured this query with 5,000 users and 100,000 posts within 20 km. Without parallel workers it ran longer than 5 seconds, because PostGIS gives `ST_DWithin` on geography a row estimate that is far too low.

## Goals / Non-Goals

**Goals**

- The radius filter and the distance use a post's approximate position.
- The result depends on the approximate position only.
- The query keeps a good plan with and without parallel workers.
- No location key is allowed on a span.

**Non-Goals**

- Changing how a post's position is created, blurred or stored.
- Rounding the caller's position.
- Changing the order, the paging or the visibility rules of Nearby.
- A stored column or a new index.

## Cross-layer scope

| Layer | Change |
|---|---|
| Backend | The Nearby SQL: one shared filter fragment, one shared position fragment |
| Lint | One exception removed from a Detekt rule |
| Mobile | None. Same request, same response shape |
| Admin | None. It does not use Nearby |

No layer is deferred. The SQL stays in the repository (`docs/11` § 3.1). The shared fragments follow `POST_EDITED_AT_SQL`, so this adds no pattern.

## Decisions

### D1. The approximate position is `display_location` on a 0.01° grid

`ST_SnapToGrid(p.display_location::geometry, 0.01)::geography`.

The size of a cell over the coordinate envelope:

| Latitude | North to south | East to west |
|---|---|---|
| 0° | 1.11 km | 1.11 km |
| 6.5° N | 1.11 km | 1.11 km |
| 11° S | 1.11 km | 1.09 km |

The cells are almost square, so no correction by latitude is needed. The area density gate uses the same grid size (`post-area-density-cap`). The centre of a cell is at most 785 m from any point in it, so a shown distance changes by at most one kilometre.

Alternatives:

- **A stored column or an index on the rounded position.** It needs a migration and a new `visible_posts` view. The measurements below do not call for it.
- **Rounding the caller's position.** Nearby describes where posts are, so the post's position is the one to make approximate. The caller's position is never returned and not stored with the request.
- **A grid in meters.** More SQL, for a difference of 2% in cell width.

### D2. One position for the filter and the distance

The filter and the distance use the same expression, so a post is never listed at a distance that contradicts the radius. Two posts in one cell are always listed together and show the same distance. The query still reads `display_location` only, never `actual_location`.

`city_name` is not affected. It comes from the actual position when a post is created (`region-polygons`).

### D3. A box for the index, the distance for the decision

An index on `display_location` cannot serve a rounded position. The filter therefore has two conditions, in one shared fragment (`WITHIN_RADIUS_SQL`) that both arms use:

```sql
p.display_location && ST_Expand(<caller>, (<radius> + 800) / 108000.0)::geography
AND ST_Distance(<approximate position>, <caller>::geography) <= <radius>
```

- **The second condition decides.** The first may only leave out posts that the second would leave out too.
- **800 m** covers the 785 m that rounding can move a point.
- **108,000 m per degree** is less than a real degree anywhere the box can reach. A degree of longitude at 12° S is about 108.9 km, and a degree of latitude is never below 110.5 km. A smaller number makes the box larger.
- Both conditions are inside each arm, before its `LIMIT`, so paging works as before.
- Only public PostGIS functions are used.

### D4. Why the box is not `ST_DWithin`

PostGIS estimates `&&` from the statistics of the column. It estimates `ST_DWithin` on geography as if almost nothing matches. Measured with 96,526 posts within 20 km:

| Filter | Estimated rows |
|---|---|
| `ST_DWithin` (before) | 12 |
| `ST_DWithin` with a margin, plus the distance | 4 |
| box, plus the distance | 35,847 |

With a realistic estimate PostgreSQL walks the timeline index and stops after one page when the area is busy, and uses the spatial index when it is quiet.

The estimate needs the real values at planning time. The backend gives them, because `DataSourceFactory` sets `prepareThreshold=0` (required by the connection pooler). With a generic plan the estimate falls back to a guess, so if that setting ever changes, this query has to be measured again. The query comment says so, and `DataSourceFactoryTest` fails when the setting is gone.

### D5. A time limit of 5 seconds on this query

Some databases log a statement that runs for a long time, with its bound values. On staging that starts at 10 seconds. The caller's position is request-only, so the Nearby query has to end before it can reach such a log. Nothing stopped it before that; the socket timeout is 30 seconds.

`ps.queryTimeout = 5`, as `JdbcPostgresProbe` already does. A stopped query never reaches the slow-statement log, its error text is constant, and the connection stays usable. The route then gives the normal server error. Checked locally with the real query and driver and a low log threshold: a finished slow query is logged with its values, a stopped one is not.

The limit is for this query only: no role setting, no migration. A Nearby answer that takes longer than 5 seconds is of no use to the reader anyway.

The driver stops a query with a cancel request. There is no connection pooler in a local run, so that path is not tested with one.

### D6. Remove the trace exception instead of keeping it unused

`display_location` was the one location key the lint rule let through on a span, for a writer that was never built. Without it the rule is simpler: every location key fires. The general `@AllowForbiddenSpanAttribute("<reason>")` annotation stays for all keys, so a future need has to state its reason in the code.

Exception messages are recorded on spans too, so the out-of-bounds error gets a constant message.

`docs/06` does not list location data for the trace backend, so its processor disclosure is already right.

## Risks / Trade-offs

- **A post near the edge of the radius may appear or disappear** → accepted by the operator. It affects a band of at most 0.8 km on radii from 10 to 100 km.
- **A shown distance may differ by one kilometre from before** → accepted by the operator. The value was already approximate.
- **The box could be too small in some corner of the envelope** → a test places posts on the far side of a cell that is just in range, for every radius and in four directions.
- **A later edit could move the distance check after the `LIMIT` of an arm** → a test fills a page with newer posts that are in the box but out of range.
- **A Nearby query slower than 5 seconds now fails instead of finishing late** → it frees its connection, and the faster filter makes such a query unlikely.
- **The plan could get worse again without a visible error** → one test checks the row estimate of the filter on its own, another the pool setting it depends on.
- **Local timings come from an emulated database image** → they only compare the two forms. Both servers in turns, 120,000 synthetic posts, all four radii, first and deep page: the new form is faster in every case, 0.15 s against 0.25 to 1.8 s with parallel workers, and 0.01 s against more than 20 s for three of four cases without them. The real time is measured on staging after the merge.

## Migration Plan

No schema change and no change to the app or its configuration. A rollback is a revert.

Every environment needs the log settings in `docs/07` § Log settings for the Nearby request position. They are done on staging (2026-12-20) and listed for production. Only the limit of D5 comes with this release.
