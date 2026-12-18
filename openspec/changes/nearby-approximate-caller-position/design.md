## Context

`GET /api/v1/timeline/nearby` reads `lat` and `lng`, checks them against the Indonesia area, and passes them to `NearbyTimelineService.nearby(...)`. That function is the only production caller of `PostsTimelineRepository.nearby(...)`, which uses the position twice: in `ST_DWithin` (which posts) and in `ST_Distance` (how far).

The response already holds only whole kilometres, never below 5 km (`timeline-display-only-location`). The app keeps the first page's position and sends it again for later pages (`mobile-nearby-timeline`).

## Goals / Non-Goals

**Goals**

- The radius filter and the distance use a position rounded to about 1 km.
- One place does the rounding.
- The checks on the request, the errors and the response shape stay the same.
- No location key is allowed on a span.

**Non-Goals**

- Changing the Nearby SQL or its speed (#717).
- Changing how a post's own position is stored or blurred.
- Rounding in the app. The app keeps sending what it has.

## Cross-layer scope

| Layer | Change |
|---|---|
| Backend | One rounding step in `NearbyTimelineService` |
| Lint | One exception removed from a Detekt rule |
| Mobile | None. Same request, same response shape |
| Admin | None. It does not use Nearby |

No layer is deferred. The change follows the backend layering in `docs/11` § 3.1 (the service owns bounds and shape, the repository owns the SQL) and adds no pattern.

## Decisions

### D1. Round to two decimals of a degree

`round(degrees * 100) / 100`, for latitude and longitude on their own.

The size of a 0.01° cell over the allowed area:

| Latitude | North to south | East to west |
|---|---|---|
| 0° | 1.11 km | 1.11 km |
| 6.5° N | 1.11 km | 1.11 km |
| 11° S | 1.11 km | 1.09 km |

The cells are almost square everywhere the endpoint accepts, so no correction by latitude is needed. The area density gate (`AreaPostDensityLimiter`) uses the same grid size for the same reason. It builds a text key from a post's position, so there is no shared function to reuse.

The rounded position is the centre of its cell. It is at most 0.79 km (half the diagonal) from the position that was sent. A shown distance therefore changes by at most one kilometre.

Alternatives:

- **A grid in meters** (project, round, project back). More code, for a difference of 2% in cell width.
- **Rounding in SQL** (`ST_SnapToGrid`). The query binds the position in three places, and the query text is shared with other work in progress.
- **Random noise.** The same request would then give different pages.

### D2. Round in the service, after the checks

The route checks the area and the radius before it counts the request against the read limit, and the service checks both again. The service rounds after its own checks, directly before the repository call. All production reads go through that line.

Checking the position as sent keeps today's errors. With the order reversed, `lat=6.504` would become `6.50` and be accepted.

The limits of the area (-11.0, 6.5, 94.0, 142.0) are grid points themselves, so a rounded position is never outside the area.

### D3. Paging

The rows are ordered by time and id, not by distance, so the position only decides which posts are in the list. The app sends the same position for every page, and the same position always gives the same cell. Pages therefore stay consistent. If another client sends a slightly different position for page 2, the result is the same while it stays in the cell.

### D4. Remove the trace exception instead of keeping it unused

`display_location` was the one location key the lint rule let through on a span, for a writer that was never built. Without it the rule is simpler: every location key fires. The general `@AllowForbiddenSpanAttribute("<reason>")` annotation stays for all keys, so a future need has to state its reason in the code.

`docs/06` does not list location data for the trace backend, so its processor disclosure is already right.

### D5. Other endpoints that take a position

Checked in the code: only `POST /api/v1/posts` does. It keeps the exact position, because `actual_location` needs it for the city name and for moderation. The guest feed, search, Following, Global and the profile lists take no position.

## Risks / Trade-offs

- **A post near the edge of the radius may appear or disappear** → accepted by the operator. It affects a band of at most 0.8 km on radii from 10 to 100 km.
- **A shown distance may differ by one kilometre from before** → accepted by the operator. The value was already approximate, because a post's shown position is blurred by up to 500 m.
- **The grid lowers the detail of one request; it is not a limit on requests.** A caller may still ask about more than one position. The protection of a post's exact position stays where it was: `display_location` is the only position Nearby reads, and the read limits are unchanged.
- **Two people close together but on different sides of a cell border get slightly different lists** → normal for any grid, and covered by a test.
