## MODIFIED Requirements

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

### Requirement: Onboarding stays usable on small screens, with large text, and with a screen reader

- Page content SHALL scroll vertically when it does not fit, while the button stays visible below it. A line above the dots SHALL show that a page can scroll.
- When picture and text do not fit together, a slide SHALL first draw the picture smaller, down to half its size, and leave it out below that. The picture never pushes the text out of view, as it would on a phone in landscape or with large text.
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

- **GIVEN** a 402 × 778 dp Android window at font scale 1.8, where the sample chat of slide 3 grows with the text
- **WHEN** slides 1, 2 and 3 are shown in turn
- **THEN** each title and body is displayed without scrolling AND every picture is drawn, not overlapping the title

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
