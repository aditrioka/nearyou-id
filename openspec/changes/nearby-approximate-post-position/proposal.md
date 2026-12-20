## Why

Nearby answers "which posts are around here, and roughly how far". It shows whole kilometres, never below 5 km, and its smallest radius is 10 km. The query still works with more detail than that: it filters on and measures from each post's `display_location` at full precision. An approximate position, a grid cell of about 1.1 km, gives the same feature with less location detail.

The same filter also causes a slow plan (#717). PostgreSQL expects about ten posts where nearly 100,000 match, and can then pick a join order that takes seconds. The filter is rewritten here anyway, so this change fixes both.

The trace rules still allow one location key, `display_location`, as a span attribute. Nothing writes it, and the timelines stopped returning coordinates in `timeline-display-only-location`. The exception has no use left.

## What Changes

- **Nearby filters and measures from a post's approximate position.** This is `display_location` rounded to a 0.01° grid (about 1.1 km in both directions in Indonesia). The radius filter and `distanceM` both use it. The rounding happens in the query; nothing new is stored.
- **The radius filter gets a form that PostgreSQL can plan well.** A box on `display_location` narrows the rows through the index, and the distance to the approximate position decides. The box never changes the result.
- **Accepted effect (operator decision, 2026-12-18):** a post near the edge of the radius may appear or disappear, and a shown distance may differ by one kilometre.
- **The Nearby query has a time limit of 5 seconds.** A slower query is stopped and the request gives the normal server error. This keeps the caller's position out of the database's log of slow statements.
- **No location key is allowed on a span any more.** `OtelForbiddenAttributeRule` rejects `display_location` like every other location key.

No migration, no new route, no new string, no app change. The request and the response keep their shape. The caller's position is used as sent.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `nearby-timeline`: the radius filter and the distance use a post's approximate position; the filter has a form with a realistic row estimate; the query has a time limit; texts that named the old filter function are updated; test coverage extended.
- `observability-otel-foundation`: the `display_location` exception is removed from the forbidden attributes, the lint checks and the lint test list; the known limits name location words that the rule does not know; an exception message must not carry a position.
- `coordinate-jitter`: two statements that Nearby measures from `display_location` now say that the position it uses is derived from it.
- `distance-rendering`: the same for its description of the input.

## Impact

- **Backend:** the Nearby SQL in `JdbcPostsTimelineRepository`, two shared SQL fragments in `PostsTimelineRepository.kt`, and tests.
- **Lint:** `OtelForbiddenAttributeRule` loses its exception; its tests move the key from "passes" to "fires".
- **Docs:** `docs/05` (§ Query Rules, § Distance Floor + Rounding, the canonical Nearby query, § Spatial Queries), `docs/02` (§ Shared Timeline Mechanics, § Coordinate Storage Policy), one line in `docs/08`, and the log settings for the caller's position (`docs/07`, `docs/10`) that `docs/06` § Retention Policy points to.
- **Also fixed:** the out-of-bounds error no longer carries the position in its internal message. The response does not change.
- **Mobile and admin:** none. The app sends the same request and shows what it receives.
- **Unchanged:** how a post's position is created, blurred and stored; post creation; paging; every rule about who sees a post.
