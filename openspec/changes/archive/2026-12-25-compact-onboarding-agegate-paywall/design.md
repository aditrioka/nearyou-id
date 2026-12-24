## Context

`compact-shell-bars`, `flat-post-rows` and `compact-settings-signin` built the 48 dp bar, the list states and the page shape "content on top, button at the bottom". These three screens move onto them.

What must keep working: paging, back, the double-tap guard and announcements of onboarding; the picked date and the running sign-up across a rotation; under-18 dates reaching the server; the purchase, pending and recheck flow; one screen-reader stop per plan.

## Goals / Non-Goals

**Goals:** the approved mockups and the seven decisions that came with them.

**Non-Goals:** other texts, prices or benefits; restore purchases and terms links on the Premium page; tablet columns; the sign-up request itself.

## Decisions

### D1: One layout for "scrolling content above a block that stays"

`ScrollWithFooter` (`ui/components`) measures the block first and gives the content the rest. When less than 200 dp would remain (landscape, open keyboard, very large text) the block scrolls along instead. The age check and the Premium page use it. It is one custom `Layout`, because the decision needs the height of the block, and switching between two compositions would lose focus and typed text.

The consent and sign-in pages keep their single scrolling column: nothing there appears late above the button.

### D2: Slides: the text sets the height, the picture takes the rest

Each slide measures the texts of all three and reserves the height of the tallest, so the titles start at the same height at every width and text size. The picture is centered in the space above and scaled down to fit; with less than 140 dp of room no slide draws one, so the three look alike. The texts of the other slides are measured only: not placed, not in the semantics tree.

### D3: The year list is ours, the calendar stays Material's

Neither material3 version in use has a parameter or state that opens the year list of `DatePicker`; whether it is open is private to it. So the dialog shows our grid of years first and `DatePicker` after a tap, with `DatePickerState.displayedMonthMillis` set to that year. The title comes from `DatePickerDefaults`, so it is the calendar's own localized text. The headline is ours (`stateTitle`, two lines if needed): Material's stays on one line, and on the emulator it cut "Tanggal yang dipilih" off after the second word. The calendar behind it keeps Material's headline, unchanged from today.

The grid runs from 1900 to this year and opens around the years that turn 18: up to five rows above them, fewer in a low window. No year is marked unless a date was picked before. Years under 18 are in the first view: the client must not steer towards a birth year that passes.

### D4: Back from the age check

The arrow pops the entry exactly like system back, so the effect that already runs in the `SignInRoute` entry on return covers both. That effect now also clears `PendingSignupIdentity`; clearing in `onCleared()` instead could wipe a token that a newer sign-in had just set.

While the sign-up request runs, back does nothing: the arrow is disabled and a `NavigationBackHandler` holds system back. If the request were cancelled at that moment the server may already have made the account; the next sign-in would find it and go straight to Beranda, past consent and onboarding. Each request ends after the shared client's 15 s timeout. When Google's token has expired, the retry shows Google's own sheet, so that wait ends when the user answers it.

### D5: `OfferingsResult.Failed`

`fetchOfferings()` returned `Unavailable` for everything. Errors that a retry cannot fix stay `Unavailable`: `ConfigurationError` (no product in the store for the offering), `InvalidCredentialsError` (our key) and `PurchaseNotAllowedError` (billing not available on this device). Every other error is `Failed`. An SDK without a key, no current offering and an empty offering stay `Unavailable`. The mapping is a pure function next to `transactionFailureResult`.

On screen `Failed` is the shared `ListErrorState`; "Coba lagi" calls `loadOfferings()`, which exists.

### D6: The renewal sentence

One string per period with the store's own price string and the store name, chosen by `devicePlatform`. It stands directly below the button, above the disclosure clause. The amount that is charged stays the largest price in a row; the price per day and the old price are smaller, as both stores ask.

Checked on 25 December 2026: Google Play's subscriptions policy (cost, billing period and automatic renewal visible without another tap); Apple's Schedule 2 § 3.8(b) (title, length, price; links to privacy policy and terms reachable in the app). Apple's subscriptions page also names a way to restore purchases on the purchase page. The app has none of the three Apple-only items; see Non-Goals.

### D7: Rounding the price per day

Rounded to whole units from 100 units up, left alone below that: Rp1.414,29 becomes Rp1.414, while $0.71 must not become $1. Rounding happens in the pure price derivation, so both platforms show the same number.

## Standards conformance

- State (`docs/11` § 2.2): the existing entry-scoped ViewModels; one new `PaywallUiState` member. No new holder.
- Navigation (§ 2.3): hoisted `onBack`; `NavigationBackHandler` enabled only while there is something to hold back.
- Reuse first (§ 2.1): `NearYouTopBar`, `TopBarLogo`, `BackNavigationIcon`, `CloseNavigationIcon`, the list-state kit. One new component with two users.
- No Compose 1.12 API; Android stays on 1.11.1.

**Layers (docs/12):** mobile only. No new field is read; the store sends the prices.

## Preflight

- **Human-required tasks:** none for this change.
- **Cohesion:** the settings row "Kelola langganan" already opens the store's subscription page, which is where the new sentence points.
- **Tests:** every scenario maps to a unit, Robolectric or iOS flow test; look and system back to the emulator check in `tasks.md` § 6. The real store fetch cannot fail on demand in a unit test: the error mapping is tested as a function, the screen with a fake.

## Risks / Trade-offs

- [The own year list differs from Material's in detail] → same grid, sizes and selected look; replaced once Material offers an opening mode.
- [Holding back during sign-up] → up to the client timeout (longer only while Google's own sheet is open), with "Sedang membuat akun…" on the button.
- [Six open changes edit the board, `docs/03` and `strings.xml`] → only the parts of these screens are touched; `main` is merged once before review.
