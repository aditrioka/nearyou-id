## Context

`LocationProvider.current()` is the only way to get a position. Both the Nearby feed and the composer call it, through `CachingLocationProvider`, which keeps one position in memory for 60 seconds.

What happens today when the phone has no fresh position:

| Step | Android | iOS |
|---|---|---|
| 1. System position younger than 90 s | `lastLocation` | `CLLocationManager.location` |
| 2. Otherwise wait for a new one | `getCurrentLocation`, 12 s | `requestLocation()`, about 10 s, ceiling 12 s; it can answer with an old one (D7) |
| 3. Otherwise | `LocationUnavailableException` | the same |

After step 3, `NearbyTimelineRepository` returns `NetworkError` and the screen shows the network text. `CreatePostRepository` returns `LocationUnavailable`, the same result as a denied permission, so the composer tells a user with the permission on to turn it on.

The Android documentation says that `getLastLocation()` may return a position "of an arbitrary age" and that `getCurrentLocation()` returns `null` when it times out; Apple says to check the `timestamp` of `location` ([Android](https://developers.google.com/android/reference/com/google/android/gms/location/FusedLocationProviderClient), [Apple](https://developer.apple.com/documentation/corelocation/cllocationmanager/location), both checked 2026-12-22). So the older position is there to read, and its age is for the app to judge.

What the user reaches after this change:

| Phone | Android | iOS |
|---|---|---|
| Location on, no new fix, older position held | feed from the older position | the same |
| Location on, no position held | missing-position message | the same |
| Location switched off for the whole phone | missing-position message: the permission still counts as granted, and Android [clears its last position](https://developer.android.com/develop/sensors-and-location/location/retrieve-current) when location is switched off | the existing denied state, because the app reports this as denied |

**Cross-layer scope (docs/12):** mobile only. The request, the response and the server do not change, and admin has no part in it. No layer is deferred.

## Goals / Non-Goals

**Goals:**
- A missing position never looks like a network problem.
- Nearby works with an older position, on Android and iOS, and the user knows it.
- No new way for a post to be placed at an older position.

**Non-Goals:**
- Shorter waiting times, a position in the background, or fine location.
- A button to the phone's location switch.

## Decisions

### D1: The older position is a separate read, not a looser `current()`

`LocationProvider` gets `suspend fun lastKnown(): LatLng?`. `current()` keeps its rule. `NearbyTimelineRepository` calls `current()` first and `lastKnown()` only when that fails. The composer never calls it.

This keeps the two rules apart in the type: whoever calls `current()` cannot get the position of `lastKnown()` by accident (how old a position from `current()` itself can be on iOS is D7), and Nearby knows that the position is an older one because it asked for it.

Two details matter:
- `CachingLocationProvider` passes `lastKnown()` through and **does not keep the result**. If it did, the composer would get the older position from memory as a fresh one for the next 60 seconds.
- The interface method has no default body. A provider that forgot it would otherwise return `null` without a sound; now it does not compile.

*Alternative: put the fallback inside `current()` on each platform.* It is the smallest diff, but posts would then be placed at an old position.

*Alternative: `current(allowOlder = true)`.* The caller would still not know which kind it got, so the return type would have to change for everyone.

### D2: At most 24 hours old

An older position is used up to 24 hours, as one constant in `LocationTuning`.

The decision says to use an older position instead of failing, so the limit should only cut off positions that no longer say anything. A Free reader's feed covers 20 km, so a night's sleep or a day at work usually leaves the older position inside or near the right circle. After a day it is more likely that the person has travelled, and "sekitar" stops being true. 24 hours is a judgement, not a measured number; the line in the feed (D3) covers the cases where it is wrong.

*Alternative: 30 minutes, without a line in the feed.* It is smaller, because the feed is then close enough to right to need no explanation. But a position of 40 minutes would fail again, and that is the case the operator asked to fix.

*Alternative: no limit.* It saves one constant. The phone may hold a position from another city for days.

### D3: The feed says that it uses an older position

The cards show distances, and with an older position these are measured from where the reader was. Without a line, the app would show wrong distances as facts. The line also tells the user why a post from their street is missing, and pulling to refresh tries for a fresh position again.

The line stands between the radius slider and the list: `bodySmall`, `onSurfaceVariant`, 16 dp at the sides. It is not a list item, so it stays visible while scrolling and the shared `PostFeedList` does not change. It has no button and no age ("2 jam lalu"); the pull gesture is there already, and an age would need a clock in the state.

The mark travels as one Boolean: `NearbyTimelineOutcome.Loaded.fromLastKnownPosition`, then `fromLastKnownPosition` on the `Content`, `SoftLimit` and `Empty` states. It is part of the one `uiState` (docs/11 §2.2), not another flow. The empty state is included because "Area kamu belum ramai" is then about the older place too. Adding a page or removing a card keeps the mark, because those paths copy the same `Loaded`.

### D4: A missing position is its own outcome and its own state

`NearbyTimelineOutcome.PositionUnavailable` leads to `NearbyTimelineUiState.PositionUnavailable`. The spec forbade a new outcome here on purpose, to keep the first version small; this change lifts that. The repository already catches every failure of `current()` in one place, so that place returns the new outcome.

`ListErrorState` keeps its fixed network text, as its own comment asks. The screen already has a private "text plus one button" layout for the empty state, so that composable takes its text, button label and action as parameters and serves both.

### D5: The composer tells a missing position from a missing permission

`PostCreationOutcome.PositionUnavailable` is returned when the permission is granted and `current()` throws `LocationUnavailableException`. It shows the same sentence as Nearby and the existing "Coba lagi" control of the network banner. "Buka Pengaturan" would open the app's permission page, where there is nothing left to switch on.

`LocationUnavailable` stays for a denied or refused permission, and for any other exception from `current()`.

### D6: Fresh first, then older

The feed waits for the fresh attempt before it falls back, so the first load can take up to 12 seconds, as it does today before it fails.

*Alternative: show the older feed at once and replace it when a fresh position arrives.* It feels faster, but it loads page 1 twice, which costs the Free reader twice from the hourly read cap, and the list jumps while someone reads.

### D7: A position iOS delivers may be at most 30 minutes old

`requestLocation()` can answer with an old position, and until now the app took it as fresh, for the feed and for posts. Measured on a simulator (iOS 26.3) with simulated positions, so not on a real iPhone: 113, 121, 182, 255 and 698 seconds old. Once it was 0 seconds after 13 minutes of silence. No upper limit was found. The ages come from the real `requestLocation()` answer in a throwaway build. Its stored position was too old or missing, so that the app got as far as asking. The 90-second limit covers only the stored position that is read first.

A post needs a fresh position (operator decision, 2026-12-18), and a position of any age does not fit that. So the iOS provider refuses a delivered position older than 30 minutes, with one constant in `LocationTuning`. The refusal is the existing `LocationUnavailableException`, so the feed goes on to the older position with its line (D1, D3) and the composer sends nothing (D5).

The check is not `isWithin`, which also refuses a timestamp in the future. That is right for a stored position, but a brand-new one can be slightly ahead of the phone's clock, and refusing it would block a post that works today.

*Alternative: 90 seconds, as for the stored position.* Apple says that reduced-accuracy positions are recomputed about four times an hour ([WWDC20](https://developer.apple.com/videos/play/wwdc2020/10660), checked 2026-12-22), so this would often block a post on a phone that works today. 30 minutes leaves room for one missed update.

Android does not change: Play Services delivered a position 3 minutes old and nothing at 11 minutes (see Risks).

## Standards conformance

Builds on docs/11 §2.2 (one `uiState` from a pure projection), §2.5 (platform code behind a `commonMain` interface) and §2.6 (sealed outcome at the repository, no exception into the ViewModel). No new pattern, no Pattern Registry change. Navigation and Koin are untouched.

UI: no mockup frame shows an error, an empty state or a notice on Beranda (frame 1 is the filled feed), so the states follow the shipped empty state, and the line follows the screen's other secondary texts. Copy is new and derived; the operator can change it before the merge.

## Risks / Trade-offs

- **The reader travelled since the last position.** The feed is about the old place for up to 24 hours. → The line says so, and every refresh tries a fresh position first.
- **`CLLocationManager().location` on a new manager may be `nil`.** Checked on a simulator (iOS 26.3): a new manager reads the stored position. After a reboot with nothing stored it is `nil`, and the user gets the new message. The simulator cannot hold an old position (it stamps the stored one as new on every read), so the older-position case ran with a throwaway build that set its age to 12 minutes; the age check, the failing `requestLocation()`, the request and the screen were the real ones.
- **An iPhone that delivers only positions older than 30 minutes can no longer post there** (D7). Before, such a post could go to a place the user had left. → The composer shows the missing-position message and "Coba lagi", and the draft stays. The limit is one constant.
- **On Android a "fresh" position can be older than 90 seconds.** Play Services slows an app with only the approximate permission to one position per 10 minutes. On an emulator (Play Services 25.26) `getCurrentLocation` returned a position 3 minutes old despite the 90-second limit in the request, and nothing at 11 minutes. While the phone stays on the same Wi-Fi, Play Services also renews the old position every 10 minutes. → Existing behavior, the same in the old build, for the feed and for posts; not changed here. The missing position therefore shows up mostly away from Wi-Fi.
- **A refresh without a fresh position takes up to 12 seconds each time.** → The loaded feed stays on screen meanwhile, as today.
- **Each radius change waits as well.** A Premium reader who moves the radius slider while only an older position exists also waits up to 12 seconds per change, because each change asks for a fresh position first. → Accepted: it is the same wait as a refresh, and only without a fresh position.
- **The consent text.** It says "Lokasi hanya diambil saat kamu membuka halaman ini". That stays true: the app still reads a position only while the page is open. What is new is that the position may have been recorded by the phone up to 24 hours earlier. → The text stays as it is; the operator can decide otherwise.
- **An older position leaks into a post.** → `current()` returns nothing from the system's store past 90 seconds and, on iOS, nothing delivered past 30 minutes (D7). The decorator does not keep the older one, and a test runs a submit against a provider that holds only an older position.
- **Position in logs.** → The diagnostic line stays type-only; the older position goes into the same masked query parameters. The source guard also covers the new code.

## Migration Plan

App-only; ships with the next build. Rollback is a revert.

## Open Questions

- For the coordinating session: the 24-hour limit (D2) and the line in the feed (D3) are my recommendation. Both are cheap to change before the merge.
