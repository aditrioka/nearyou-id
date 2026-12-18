## 1. Before code

- [ ] 1.1 Tests first: the new Nearby cases (2.2, 2.3) and the changed lint cases (3.2) fail on the unchanged code
- [ ] 1.2 Capture the current Nearby response for two close positions from a local backend (synthetic data)

## 2. Nearby

- [ ] 2.1 `NearbyTimelineService.nearby` rounds the position to 0.01° after the area and radius checks, before the repository call (D1, D2)
- [ ] 2.2 `NearbyCallerPositionTest` (no database, recording repository): the rounded values that reach the query; the limits of the area stay inside it; a position just outside the area is rejected and the repository is not called (D2)
- [ ] 2.3 `NearbyTimelineServiceTest`: same cell, same response (radius edge and distance); a cell border; the area check through the route; paging with two positions from one cell (D3)

## 3. Trace exception

- [ ] 3.1 `OtelForbiddenAttributeRule`: remove the `display_location` exception from the check, the KDoc and the message (D4)
- [ ] 3.2 `OtelForbiddenAttributeLintTest`: `display_location`, `displayLocation` and `display.location` fire

## 4. Docs

- [ ] 4.1 `docs/05`: § Query Rules and the note on the Nearby query say that the caller's position is rounded
- [ ] 4.2 `docs/06` § Retention Policy (location on app open) and `docs/02` § Nearby Timeline say the same in one line each

## 5. Verify and ship

- [ ] 5.1 Local gate on fresh containers (docs/13 §5)
- [ ] 5.2 Local end-to-end check: the real Nearby response for two close positions, before and after
- [ ] 5.3 Four-lens review and one regression scan; the review line is in the PR body
- [ ] 5.4 Archive on the same PR; the hub merges after green CI
