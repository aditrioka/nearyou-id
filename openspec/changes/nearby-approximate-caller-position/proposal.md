## Why

Nearby needs to know roughly where the caller is. It shows whole kilometres, never below 5 km, and its smallest radius is 10 km. Today the server still uses the caller's position at full precision. A position rounded to about 1 km gives the same feature with less location detail.

The trace rules also still allow one location key, `display_location`, as a span attribute. Nothing writes it, and the timelines stopped returning coordinates in `timeline-display-only-location`. The exception has no use left.

## What Changes

- **Nearby uses an approximate caller position.** After the checks on the request, the server rounds `lat` and `lng` to a 0.01° grid (about 1.1 km in both directions in Indonesia). The radius filter and the distance both use the rounded position.
- **The area check does not change.** It runs on the position as sent, with the same error.
- **Accepted effect (operator decision, 2026-12-18):** a post within about 0.8 km of the edge of the radius may appear or disappear, and a shown distance may differ by one kilometre.
- **No location key is allowed on a span any more.** `OtelForbiddenAttributeRule` rejects `display_location` like every other location key.

No migration, no new route, no new string, no app change. The request and the response keep their shape.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `nearby-timeline`: the caller's position is rounded to a grid before the query; the area check is stated to run on the position as sent; test coverage extended.
- `observability-otel-foundation`: the `display_location` exception is removed from the forbidden attributes, the lint checks and the lint test list.

## Impact

- **Backend:** `NearbyTimelineService` (one rounding step) and its tests.
- **Lint:** `OtelForbiddenAttributeRule` loses its exception; its tests move the key from "passes" to "fires".
- **Docs:** `docs/05` (§ Query Rules and the Nearby query note), `docs/06` (§ Retention Policy, location on app open), `docs/02` (§ Nearby Timeline).
- **Mobile and admin:** none. The app sends the same request and shows what it receives.
- **Unchanged:** post creation keeps the exact position; the Nearby SQL text is not edited.
