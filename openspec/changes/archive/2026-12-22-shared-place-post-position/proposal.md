## Why

A post's shown position (`display_location`) stands for the place where it was written. One place should have one shown position. Today every post gets its own random shift.

## What Changes

- **Posts by the same author from the same place share one shown position (operator decision, 2026-12-22).** A new post takes over the shown position of an earlier post by the same author when that position is within 750 m of the position sent with the new post. If several fit, the oldest is used.
- **A new place gets a new shown position, as today:** a random shift of 50 to 500 m, derived from the post id and the server secret.
- **A shown position is never more than 750 m from the position sent with the post**, also when someone posts while moving.
- **A deleted post still counts** while its row exists.
- **The 50 m minimum in `docs/02` now applies to a new shift only.** A post that takes over an earlier shown position can be closer to it. Nearby shows distances from a cell of about 1.1 km, not from the shown position itself.

No migration, no new route, no new string, no app change. The request and the response keep their shape. Stored posts keep the position they have: only synthetic staging data exists.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `coordinate-jitter`: new requirement for the shared shown position; the reason why reverse geocoding uses the real position names the new limit.
- `post-creation`: the distance between the two stored positions is 50 to 500 m for a new place and at most 750 m for a shared one; the scenario now names the great-circle distance; the reason for creating the id in the app is reworded.
- `nearby-timeline`: the 5 second limit is no longer said to apply to the Nearby query only. Nearby itself does not change.

## Impact

- **Backend:** one query in `JdbcPostRepository`, one step in `CreatePostService`, and tests.
- **Docs:** `docs/05` (§ Jitter Generation, § Coordinate Storage Policy, § Query Rules, § Layer 4), `docs/02` (§ Coordinate Storage Policy), `docs/07` (log settings: the lookup has the same time limit as the Nearby query), `docs/08` (items on the shift, its tests, its precision and the secret), one line in `docs/10`, `dev/README.md` and `dev/.env.example`, one comment in `CoordinateJitterRule` and one note on the mockup board.
- **Mobile and admin:** none.
- **Unchanged:** how a new shift is calculated (`JitterEngine`), Nearby and its grid, `actual_location`, `city_name`, post editing, and every rule about who sees a post.
