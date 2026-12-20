## MODIFIED Requirements

### Requirement: DistanceRenderer.render lives in :shared:distance

The `:shared:distance` module SHALL expose `DistanceRenderer.render(distanceMeters: Double): String` in `commonMain`. The input represents an already-fuzzed distance (measured to a position derived from `display_location`, never `actual_location`); the function is the sole user-facing distance renderer for the product.

#### Scenario: Function exists
- **WHEN** importing `DistanceRenderer.render` from `:shared:distance` in backend code
- **THEN** the import resolves AND the function signature is `(Double) -> String`
