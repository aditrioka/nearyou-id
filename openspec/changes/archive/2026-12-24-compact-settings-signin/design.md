## Context

Five pages use a hand-made `SettingsTopBar`; the username and appeal pages have a private copy each. The two consent pages have a private toggle row each, next to the `SettingsRow` that Pengaturan uses for its own switches. The blocked list has private loading, failed and row composables. The shared 48 dp bar, list states and user row exist since the last two changes.

What must keep working: every row, dialog, banner and snackbar of Pengaturan; one screen-reader stop per switch row; no jump of the sign-in content when the back arrow goes away; "Pertanyaan umum" reachable on a 568x320 dp screen at font scale 2.

## Goals / Non-Goals

**Goals:** the look of the approved mockups, with fewer composables than before.

**Non-Goals:** new settings, other texts, other defaults, the onboarding slides, the age check, the Premium purchase page, the inside of the FAQ, username and appeal pages, tablet columns.

## Decisions

### D1: `SettingsTopBar` stays as a thin wrapper

It becomes `NearYouTopBar` with the back button, a text title, an actions slot and the 1 dp line below. Pengaturan, the pages it opens and the appeal page use it, so the two private copies go. The line belongs to the bar because these pages scroll under it and both sides are `surface`. The sign-in and consent pages use `NearYouTopBar` directly: centered logo, no line.

### D2: One row for all switches

`SettingsRow` takes a missing icon. Both consent pages draw their three choices with it, through one shared composable, so label, text and state are one stop for a screen reader there too, and a tap anywhere on the row switches. While a save is in flight the rows are disabled and dim, as a disabled settings row already does.

### D3: "Simpan" in the bar, its error right below it

The button keeps its text while a save is in flight and is disabled; "Sedang memuat…" would change the width of the bar's button. The error text stands between the bar and the scrolling content, so it is visible wherever the page is scrolled, and is announced.

### D4: One small pill button

"Simpan" (filled), "Buka blokir" and "Salin kode" (outlined) are one composable: 36 dp high, taller only with larger text, 48 dp touch target. `FollowToggle` uses the same trick at 34 dp and keeps its own: it belongs to another change.

### D5: A user row without an action

A blocked user has no page to open. `UserRow.onClick` becomes nullable; `null` means the row is no target and only its control is. Then the control moves below the name when both do not fit (`EndAlignedPair`, also used by Undang teman), because a cut name cannot be looked up by opening the profile. The three existing callers do not change.

### D6: Undang teman keeps its texts

A failed load keeps `error_generic`, because the repository does not know whether the network failed; it is drawn by the shared kit with the "no connection" icon. The code and its button share a line and wrap when large text does not fit; nothing is cut. The card for a claimed reward has no mockup and keeps its look, between the progress and "Bagikan".

### D7: Sign-in and consent: top, middle, bottom without weights

Both pages put their content in a scrolling column that is at least as high as the screen, with the free space between the children. When the text is large the free space is zero and the page scrolls. A weight would squeeze the headline to nothing in that case.

The session notice, the errors and "Ajukan banding" have no mockup. They stand directly above the Google button, in the bottom block, near the button they talk about.

The headline reuses `onboarding_nearby_title` ("Lihat yang terjadi di sekitarmu"), as the mockup does.

## Standards conformance

- Reuse first (`docs/11` § 2.1): the change removes a hand-made bar, two bar copies, two toggle rows and three private list states.
- State (§ 2.2): no ViewModel, route or repository changes.
- Tokens: one new text style, `signInHeadline`, beside `stateTitle`.

**Layers (docs/12):** mobile only; every value on these screens is already sent by the server.

## Preflight

- **Human-required tasks:** none.
- **Cohesion:** no new field is read. The mockups show nothing the server does not send.
- **Tests:** every scenario maps to a Robolectric screen test; look to the emulator check in `tasks.md` § 6. The iOS flow tests of these screens run locally.

## Risks / Trade-offs

- [Two sibling changes edit the same `mobile-design-system` requirements] → the delta is merged again from the latest `main` before archiving.
- [The headline makes the sign-in page taller] → checked at 568x320 dp and font scale 2.
- [A blocked user's row looks tappable like the others] → no press effect and no button role; only "Buka blokir" reacts.
