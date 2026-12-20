## MODIFIED Requirements

### Requirement: Onward audit dependency from Phase 2

No behavior of `JitterEngine` or `JITTER_SECRET` resolution changes in this capability. The `nearby-timeline` endpoint introduced by this change is the first read path that surfaces data derived from `display_location` to clients, and is therefore the first end-to-end path against which the Phase 2 audit (item 15 in `docs/08-Roadmap-Risk.md` — verifying that `actual_location` never leaks via any read response) MUST be run.

#### Scenario: actual_location absent from nearby response
- **WHEN** an end-to-end test issues `GET /api/v1/timeline/nearby` for a known viewer + known posts AND inspects the JSON response
- **THEN** no field name is `actual_location` AND no value matches the post's known `actual_location` lat/lng (the only location data are `city_name` and the rounded `distanceM`, which is measured to a position derived from `display_location`)

#### Scenario: Phase 2 audit precondition documented
- **WHEN** reading `docs/08-Roadmap-Risk.md` Phase 2 item 15 after this change archives
- **THEN** the entry references `nearby-timeline` as the read path the audit is to be run against

### Requirement: posts_set_city_tg trigger is a sanctioned DB-side reader of actual_location

The `posts_set_city_tg` BEFORE INSERT trigger (see `region-polygons` capability) reads `NEW.actual_location` to perform a polygon-containment reverse-geocode against `admin_regions`. This SHALL be recognized as a sanctioned use of `actual_location` alongside the pre-existing admin-module path, and the sanction MUST be scoped by the following invariants:

1. **DB-side only** — the read happens in PL/pgSQL inside the trigger function. No application code gains access to `actual_location` through this path.
2. **Write-path only** — the trigger fires on INSERT, not on SELECT. Read paths still MUST NOT touch `actual_location` in any non-admin code.
3. **No client-facing projection** — the trigger writes `city_name` (a string) and `city_match_type` (a short provenance tag: `'strict'` / `'buffered_10m'` / `'fuzzy_match'` / NULL). Neither value reveals coordinates. No `actual_location`-derived latitude, longitude, or geometry representation is stored outside `posts.actual_location` itself. `city_match_type` is admin/internal only and is never projected into client-facing responses.

Read paths that surface posts to clients (Nearby, Following, Global timelines, post-detail endpoints) SHALL NOT return coordinates, and the Nearby distance and radius filter MUST use only `display_location` (the fuzzed coordinate) or a position derived from it (`nearby-timeline`). The existence of the trigger MUST NOT be interpreted as a broadening of the read-path rule.

#### Scenario: Trigger body uses NEW.actual_location
- **WHEN** reading the function definition of `posts_set_city_fn` via `pg_get_functiondef`
- **THEN** the body contains `NEW.actual_location` AND does NOT contain `NEW.display_location`

#### Scenario: No application-side read of actual_location on the create path
- **WHEN** grepping `backend/ktor/src/main/kotlin/id/nearyou/app/post/` for `actual_location`
- **THEN** occurrences are confined to the write path (INSERT column list, repository SQL) and do NOT include any SELECT that projects `actual_location` into application memory on the create path
