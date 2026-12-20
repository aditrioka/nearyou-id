## 1. Before code

- [x] 1.1 Tests first: the new Nearby cases (2.2, 2.3), the exception test (5.2) and the changed lint cases (3.2) fail on the unchanged code

## 2. Nearby

- [x] 2.1 `JdbcPostsTimelineRepository`: both arms use `WITHIN_RADIUS_SQL`, and the distance uses `APPROXIMATE_LOCATION_SQL` (D1, D2, D3)
- [x] 2.2 `NearbyApproximatePositionTest`: one cell, one answer, in both arms; a cell that is out of range; newer posts out of range that would fill a page; the far side of a cell that is just in range, for every radius; the row estimate of the filter (D3, D4)
- [x] 2.3 `NearbyTimelineServiceTest`: `distanceM` is measured from the cell
- [x] 2.3a `DataSourceFactoryTest`: the pool keeps `prepareThreshold=0` (D4)
- [x] 2.4 Compare the new query with a plain reference query on a large synthetic data set: same rows, same order, first page and later pages, with custom and generic plans
- [x] 2.4a Check locally, with the real query and driver and a low log threshold, that a finished slow query is logged with its values and a stopped one is not (D5)
- [ ] 2.4b `JdbcPostsTimelineRepository`: a limit of 5 seconds on the Nearby query; `NearbyTimelineServiceTest`: a query that reaches it gives the normal server error without the position, and the next request works (D5)
- [ ] 2.5 Compare the timings of both queries with the #717 data set, with and without parallel workers, first page and later page, 20 km and 100 km (local, emulated image: a comparison only). Stop if the new one is not better

## 3. Trace exception

- [x] 3.1 `OtelForbiddenAttributeRule`: remove the `display_location` exception from the check, the KDoc and the message (D6)
- [x] 3.2 `OtelForbiddenAttributeLintTest`: `display_location`, `displayLocation` and `display.location` fire

## 4. Docs

- [x] 4.1 `docs/05`: § Query Rules, the canonical Nearby query and § Spatial Queries describe the approximate position and the new filter
- [x] 4.2 `docs/02` § Shared Timeline Mechanics and § Coordinate Storage Policy, and `docs/08` item 15, name the new position
- [x] 4.3 `docs/07` § Log settings for the Nearby request position and its line in `docs/10` § 2.3; `docs/06` § Retention Policy points to it

## 5. Also fixed

- [x] 5.1 `LocationOutOfBoundsException` has a constant message without the position
- [x] 5.2 `LocationOutOfBoundsExceptionTest` checks the exception text

## 6. Verify and ship

- [x] 6.1 Rebase after #728 and repeat 2.4
- [ ] 6.2 Local gate on fresh containers (docs/13 §5), plus `:infra:supabase:test`, which that gate does not run
- [ ] 6.3 Local end-to-end check: the real Nearby response for posts in one cell from a build of `main` and a build of this branch (synthetic data)
- [ ] 6.4 Four-lens review and one regression scan; the review line is in the PR body
- [ ] 6.5 Archive on the same PR, with the Purpose of `distance-rendering` updated by hand (a delta cannot change it); the hub merges after green CI
