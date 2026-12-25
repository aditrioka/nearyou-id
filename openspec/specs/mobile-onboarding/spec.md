# mobile-onboarding Specification

## Purpose
The `mobile-onboarding` capability is what a new account sees once, between "Privasi & data" and Home, on the phone that signed up: a username page ("Username kamu: @…") with the account disclosures the docs promise at onboarding, then the three intro slides of mockup frames 10–12. It owns `OnboardingRoute` and `OnboardingScreen`, and `OnboardingStore`, which keeps the pending username on the device so that closing the app early returns to the username page until "Mulai" or "Lewati". Slide 1 carries the one-time location hint of `docs/03-UX-Design.md` § UX Copy Strategy. Signing in to an existing account never opens it.
## Requirements
### Requirement: Onboarding runs once after a sign-up, on the device that signed up

After `POST /api/v1/auth/signup` answers `201`, the app SHALL show `OnboardingScreen` (`screens/onboarding/`, mapped from `OnboardingRoute`) between the consent screen and Home.

The app SHALL remember a pending onboarding on the device in `OnboardingStore` (`data/onboarding/`; `SharedPreferences` on Android, `NSUserDefaults` on iOS). The store holds the new account's username while onboarding is pending, and nothing otherwise:

- A successful sign-up SHALL write the `username` of the `201` body, or an empty string when the body has none.
- A successful sign-in SHALL remove whatever is stored.
- Both SHALL be durable before the new `TokenPair` is persisted (on Android: a synchronous `commit()`), so a process death in between can neither lose a new account's onboarding nor show it another account's username.
- Finishing onboarding SHALL remove it.

While onboarding is pending, the app SHALL open `OnboardingRoute` in the two places where it would otherwise open `HomeRoute` after the consent check: when the consent screen is done, and at a cold start with a session and a consent snapshot. A missing consent snapshot still comes first. The store MUST NOT hold a token, a user id, or a location, and the username MUST NOT be placed on `OnboardingRoute`.

Onboarding therefore does not appear for an existing account, after an app update, after a sign-in, after a reinstall, or after a refused sign-up.

`OnboardingRoute` SHALL be a `@Serializable` parameterless key registered in `AppNavSerialization.kt`, and SHALL count as an auth route: it is never captured or restored as a post-re-auth destination.

#### Scenario: A new account goes through onboarding to Home

- **GIVEN** a sign-up that answered `201` with `username = "kopi_senja"`
- **WHEN** the user saves the consent screen
- **THEN** `OnboardingRoute` is the only entry on the back stack and shows the username page

#### Scenario: Skipping a failed consent save still leads to onboarding

- **GIVEN** a pending onboarding AND a consent save that failed
- **WHEN** the user taps `consent_skip`
- **THEN** `OnboardingRoute` is the only entry on the back stack

#### Scenario: The pending username is written before the tokens

- **WHEN** a sign-up answers `201`
- **THEN** `OnboardingStore` already holds the username at the moment `TokenStore.write` is called
- **AND** on Android the preferences file on disk holds it as soon as the store's write returns

#### Scenario: A sign-in does not show onboarding

- **GIVEN** a pending onboarding left on the device by another account, or by a session that ended during onboarding
- **WHEN** a sign-in succeeds with no captured return destination
- **THEN** nothing is pending any more at the moment `TokenStore.write` is called AND the app opens Home

#### Scenario: A refused sign-up leaves nothing pending

- **WHEN** a sign-up answers `403`, `409`, or fails
- **THEN** nothing is written to `OnboardingStore`

#### Scenario: A sign-up body without a username still succeeds

- **WHEN** the `201` body has no `username`
- **THEN** the sign-up outcome is `Success`, the tokens are stored, and onboarding is pending with an empty username

#### Scenario: Cold start while onboarding is pending

- **GIVEN** a stored session, a consent snapshot, and a pending onboarding
- **WHEN** the app starts
- **THEN** it opens `OnboardingRoute` on the username page

#### Scenario: Going back just after the account was created

- **GIVEN** a sign-up that has stored its session, while the age gate is still finishing
- **WHEN** the user goes back to the sign-in screen
- **THEN** `RootRoute` applies the cold-start routing, so consent and onboarding still follow without a second sign-in

#### Scenario: Consent comes first at a cold start

- **GIVEN** a stored session, no consent snapshot, and a pending onboarding
- **WHEN** the app starts
- **THEN** it opens `ConsentRoute`, and saving consent opens `OnboardingRoute`

#### Scenario: Cold start without a session while onboarding is pending

- **GIVEN** no stored session and a pending onboarding
- **WHEN** the app starts
- **THEN** it opens the guest home, not `OnboardingRoute`

#### Scenario: Cold start after onboarding is finished

- **GIVEN** a stored session, a consent snapshot, and no pending onboarding
- **WHEN** the app starts
- **THEN** it opens `HomeRoute`

#### Scenario: The pending username survives a restart

- **GIVEN** a username written to the platform store
- **WHEN** a new store instance reads it
- **THEN** it returns the same username, and returns nothing after the value is removed
- **AND** an empty username reads back as empty, not as nothing

#### Scenario: The route is serializable and never captured

- **WHEN** a back stack holding `OnboardingRoute` is serialized and restored
- **THEN** the restored stack equals the original
- **AND** a terminal session expiry while `OnboardingRoute` is on top captures no destination

### Requirement: The username page shows the new username and the account disclosures

The first page SHALL show, with all text from Compose Multiplatform Resources:

- the heading "Username kamu: @{username}" and below it "Kamu bisa mengubah username nanti dengan berlangganan Premium." (`docs/03-UX-Design.md` § Username Auto-Generate);
- the heading "Yang perlu kamu tahu" with three disclosures:
  1. "Akun NearYouID terikat ke akun Google atau Apple yang kamu pakai. Kalau akses ke akun itu hilang, kamu tidak bisa masuk lagi ke akun NearYouID, dan aksesnya tidak bisa dipulihkan lewat email, nomor HP, atau kata sandi."
  2. `account_separation_disclosure`, the string the sign-in screen already shows;
  3. "Chat tidak dienkripsi end-to-end. Admin bisa membacanya untuk keperluan moderasi."
- one button, "Lanjut".

The page MUST NOT offer "Lewati", an editable username, or a link to the paywall. When no username is stored, or it is empty, the page SHALL leave out the username heading and the sentence below it and still show the disclosures.

#### Scenario: Username and disclosures are shown

- **GIVEN** a pending onboarding with the username `kopi_senja`
- **WHEN** the screen opens
- **THEN** "Username kamu: @kopi_senja", the Premium sentence, "Yang perlu kamu tahu" and the three disclosures are shown, with the button "Lanjut"

#### Scenario: The page cannot be skipped

- **WHEN** the username page is shown
- **THEN** there is no "Lewati", no text field, and no page dots AND "Lanjut" is the only control that can be activated

#### Scenario: Unknown username

- **GIVEN** an onboarding whose stored username is empty or missing
- **WHEN** the screen opens
- **THEN** no text containing "Username kamu" or "@" is shown AND the three disclosures are shown

### Requirement: Three intro slides follow the username page

After the username page the screen SHALL show three slides, matching mockup frames 10–12:

| Slide | Title | Body |
|---|---|---|
| 1 | "Lihat yang terjadi di sekitarmu" | "Baca postingan yang dibuat di sekitar lokasimu. NearYouID menampilkan post berdasarkan lokasi saat post dibuat, bukan lokasi terkini penulis." |
| 2 | "Lokasimu tetap samar" | "Lokasi pastimu tidak pernah dibagikan ke pengguna lain. Yang terlihat di aplikasi hanya nama kota dan jarak perkiraan, paling dekat 5 km." |
| 3 | "Ngobrol langsung 1:1" | "Lihat postingan menarik? Kirim pesan ke penulisnya. Postingannya ikut terlampir di chat." |

The second sentence of slide 1 is the one-time hint of `docs/03-UX-Design.md` § UX Copy Strategy ([#204](https://github.com/aditrioka/nearyou-id/issues/204)). Being on the first slide, it is on screen before "Lewati" can be used.

Slides 1 and 2 SHALL show "Lewati" at the end of the app's 48 dp top bar and the button "Lanjut". Slide 3 SHALL show no "Lewati" and the button "Mulai". Each slide SHALL show three dots with the current one marked. The picture on slide 2 SHALL be labelled "min. 5 km", and no slide may state a blur distance or a radius choice.

Title and body SHALL be start-aligned and stand below the picture, directly above the dots. The titles of the three slides SHALL start at the same height, at every window size and font scale at which the slides do not scroll. The picture SHALL be centered in the space above the text.

#### Scenario: Slide contents

- **WHEN** the user moves from slide 1 to slide 3
- **THEN** each slide shows the title and body of the table

#### Scenario: Titles do not jump between slides

- **WHEN** slides 1, 2 and 3 are shown in turn, on a 411 × 914 dp window at font scale 1 and at font scale 2
- **THEN** the top of the title is at the same height on all three

#### Scenario: Buttons per slide

- **WHEN** slides 1, 2 and 3 are shown in turn
- **THEN** slides 1 and 2 show "Lewati" and "Lanjut" AND slide 3 shows "Mulai" and no "Lewati"

#### Scenario: No blur distance and no radius claim

- **WHEN** inspecting the onboarding strings in `strings.xml`
- **THEN** the only distance they state is 5 km, as the smallest distance shown AND none contains "±", "disamarkan" or "radius"

### Requirement: Moving through onboarding

- "Lanjut" SHALL open the next page. Tapping it again before that page has settled, or within the length of a double tap, SHALL NOT skip a page or finish onboarding. Swiping SHALL move one page in either direction.
- "Lewati" and "Mulai" SHALL finish onboarding: the app removes the pending username and replaces the back stack with `HomeRoute`. A second tap while the screen is leaving MUST have no further effect.
- System back SHALL open the previous page. On the username page it SHALL leave the app without finishing onboarding.
- The current page SHALL survive a configuration change and a process restart that restores the saved back stack. A new start of the app begins at the username page.

#### Scenario: Walking to the end

- **GIVEN** the username page
- **WHEN** the user taps "Lanjut" three times and then "Mulai"
- **THEN** `HomeRoute` is the only entry on the back stack AND nothing is pending

#### Scenario: Skipping from the first slide

- **GIVEN** slide 1
- **WHEN** the user taps "Lewati"
- **THEN** `HomeRoute` is the only entry on the back stack AND nothing is pending

#### Scenario: Two quick taps advance one page

- **GIVEN** the username page or slide 2
- **WHEN** the user taps "Lanjut" twice before the next page has settled
- **THEN** the next page is shown AND onboarding is still pending

#### Scenario: A late tap does nothing

- **GIVEN** onboarding has finished AND the user has opened another screen from Home
- **WHEN** a second tap on "Mulai" or "Lewati" from the leaving screen arrives
- **THEN** the back stack is unchanged

#### Scenario: Back returns to the previous page

- **GIVEN** slide 2
- **WHEN** the user goes back twice
- **THEN** slide 1 and then the username page are shown

#### Scenario: Back on the username page keeps onboarding pending

- **GIVEN** the username page
- **WHEN** the user goes back
- **THEN** the gesture reaches the handler below the screen (the system's, which leaves the app) AND onboarding is still pending

#### Scenario: Swiping

- **GIVEN** the username page
- **WHEN** the user swipes to the next page and then back
- **THEN** slide 1 and then the username page are shown

#### Scenario: Rotation keeps the page

- **GIVEN** slide 2
- **WHEN** the screen is recreated from its saved state
- **THEN** slide 2 is shown

### Requirement: Onboarding stays usable on small screens, with large text, and with a screen reader

- Page content SHALL scroll vertically when it does not fit, while the button stays visible below it. A line above the dots SHALL show that a page can scroll.
- When picture and text do not fit together, a slide SHALL first draw the picture smaller. With less than 140 dp left above the text, every slide leaves it out. The picture never pushes the text out of view, as it would on a phone in landscape or with large text.
- Page titles SHALL be semantic headings, and moving to another page SHALL be announced to a screen reader with that page's title ("Yang perlu kamu tahu" for a first page without a username). Android announces the screen's pane title; iOS needs an explicit VoiceOver notification, because Compose does not pass the pane title on.
- The pictures, including the sample chat on slide 3, SHALL be hidden from screen readers. The dots SHALL be read as "Slide {n} dari 3".
- The screen SHALL use `NearYouTheme` tokens in light and dark.
- With the system setting for reduced motion on, page changes SHALL happen without a slide animation.

#### Scenario: A double tap with animations off

- **GIVEN** reduced motion is on, so a page change is over before the second tap
- **WHEN** the user double-taps "Lanjut" on slide 2
- **THEN** slide 3 is shown AND onboarding is not finished

#### Scenario: Small screen with large text

- **GIVEN** a 320 × 568 dp window at font scale 2
- **WHEN** the username page is shown
- **THEN** the content is taller than its area, the button is fully displayed AND the third disclosure can be reached by scrolling

#### Scenario: Landscape shows the text of each slide

- **GIVEN** an 891 × 411 dp landscape window at the default font scale
- **WHEN** slides 1, 2 and 3 are shown in turn
- **THEN** each title and body is displayed without scrolling AND no picture is drawn

#### Scenario: Large text makes the picture smaller

- **GIVEN** a 402 × 700 dp Android window at font scale 1.8
- **WHEN** slides 1, 2 and 3 are shown in turn
- **THEN** each title and body is displayed without scrolling AND every picture is drawn smaller than its size, not overlapping the title

#### Scenario: A picture that would be too small is left out

- **GIVEN** a 402 × 600 dp window at font scale 1.8
- **WHEN** slide 2 is shown
- **THEN** its title and body are displayed AND no picture is drawn

#### Scenario: The longest username fits

- **GIVEN** a 60-character username in a 320 dp wide window at font scale 2
- **WHEN** the username page is shown
- **THEN** the whole username is shown over several lines, not cut off

#### Scenario: Page titles are announced

- **WHEN** the user moves from the username page to slide 1
- **THEN** the screen's pane title changes to the title of slide 1 AND that title is a heading

#### Scenario: Pictures are silent

- **WHEN** slides 1, 2 and 3 are shown in turn
- **THEN** neither "min. 5 km" nor the sample chat text is in the semantics tree AND the dots read "Slide 1 dari 3", "Slide 2 dari 3" and "Slide 3 dari 3"

#### Scenario: Reduced motion

- **GIVEN** animator duration scale 0 on Android, or Reduce Motion on iOS
- **WHEN** the user taps "Lanjut" on a device
- **THEN** the next page appears without sliding in (a device check)

#### Scenario: Both themes

- **WHEN** every page is rendered in light and in dark
- **THEN** its title and body take the theme's own text colours AND the source contains no colour literal

