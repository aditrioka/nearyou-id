## Why

When the phone cannot give a position, the Nearby feed says "Tidak bisa terhubung. Periksa koneksi internet kamu." The connection is fine; the app never sent a request. Seen on a real Android phone on 2026-12-18 with a last position that was 12 minutes old: opening Google Maps made the feed work again.

The code confirms it on both platforms. The device provider returns a system position only when it is younger than 90 seconds, then waits up to 12 seconds for a new one, then throws `LocationUnavailableException`. `NearbyTimelineRepository` turns that into `NetworkError`, so the user gets the wrong advice, and a usable older position is thrown away.

Operator decision (2026-12-18): a missing position gets its own message, and an older last position is used instead of failing.

## What Changes

- **Nearby uses an older position.** When no fresh position arrives, the feed loads with the last position the phone holds, if that position is at most 24 hours old.
- **The feed says so.** One line under the radius slider: "Lokasi terbaru belum ditemukan. Ini postingan di sekitar lokasi terakhir kamu." It disappears when a refresh gets a fresh position.
- **A missing position has its own message.** With no fresh and no older position, Nearby shows "Lokasi kamu belum ditemukan. Pastikan lokasi di HP kamu aktif, lalu coba lagi." and "Coba lagi". The network message is left for network failures.
- **The composer shows the same message.** Today a missing position there says "Aktifkan lokasi untuk membuat postingan." with a button to the app settings, also when the permission is already on. That text now appears only when the permission is missing.
- **iOS refuses a very old "new" position.** iOS can answer a request for a new position with one that is many minutes old, and the app took it as fresh, also for a post. Past 30 minutes it now counts as no position.
- **Unchanged:** a post still needs a fresh position and is never placed at an older one; the permission-denied states; the city label and the distance rules; the radius; the waiting times.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-location`: ADD "An older system position is readable apart from a fresh one" and "A position iOS delivers is refused past 30 minutes"; MODIFY "Location acquisition is bounded — no unbounded wait" (it forbids a new outcome for a missing position).
- `mobile-nearby-timeline`: MODIFY the outcome mapping, the screen states, the projection, the permission gate, the provider binding, the load-state and the test-coverage requirements: a missing position is its own outcome and state, and a feed from an older position is marked.
- `mobile-nearby-radius-slider`: MODIFY "On-entry tier resolution and reactive 403 backstop": its retry scenario starts from a fetch that failed before any request, which is now the missing-position state.
- `mobile-post-creation`: MODIFY the outcome mapping, the projection, the screen states and the test coverage: a missing position is told apart from a missing permission.

## Impact

- **Mobile, shared code:** `LocationProvider` (one new read), `CachingLocationProvider`, `LocationTuning`, `NearbyTimelineRepository`, `NearbyTimelineOutcome`, `NearbyTimelineUiState`, `NearbyTimelineScreen`, `CreatePostRepository`, `PostCreationOutcome`, `PostCreationUiState`, `PostCreationScreen`.
- **Android and iOS:** `AndroidLocationProvider`, `IosLocationProvider`.
- **Strings:** two new keys in `:shared:resources`.
- **Docs:** docs/03 § Location Permission gets the no-position case.
- **Backend and admin:** none. The request is the same `GET /api/v1/timeline/nearby`.
- No migration, wire change, new dependency, new permission or Koin change.
