## MODIFIED Requirements

### Requirement: AgeGateScreen renders the DOB picker and create-account surface

The mobile app SHALL ship a composable `AgeGateScreen` (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/AgeGateScreen.kt`), mapped from the `AgeGateRoute` `NavKey` by the `entryProvider`, that renders the signup-new-user surface reached when sign-in reports no existing account. The screen SHALL display: (a) a screen title via `stringResource(Res.string.age_gate_title)`; (b) an explainer that states the 18+ minimum via `stringResource(Res.string.age_gate_explainer)` (satisfies the PP 17/2025 "clear minimum-age information" obligation per `docs/06-Security-Privacy.md` § Age Gate); (c) a date-of-birth field labelled via `stringResource(Res.string.age_gate_dob_label)` that opens a Material 3 `DatePicker`; (d) a primary create-account CTA via `stringResource(Res.string.cta_create_account)`; (e) an **optional** invite-code text field labelled via `stringResource(Res.string.age_gate_invite_code_label)` ("Kode undangan (opsional)") whose entered value is forwarded to the signup call as the optional `invite_code` (per the Signup-call requirement below); (f) the sentence that creating an account accepts the terms and the privacy policy (§ "Creating an account accepts the terms and the privacy policy"). The invite-code field is non-blocking — it MAY be left empty, and an empty/blank value MUST NOT prevent account creation. No hardcoded UI string literals SHALL appear in the screen source. The screen SHALL render under `NearYouTheme`.

Layout (mockup frame 14):

- The app's 48 dp top bar with a back arrow and the centered brand logo.
- Title and explainer, then two rows of at least 60 dp: the date of birth and the invite code.
- The outcome message, the sentence about the terms and the CTA stand at the bottom, in that order, with nothing between the sentence and the CTA. A message SHALL NOT move the rows (nor, while the three stand still, the sentence and the CTA), and SHALL be announced by a screen reader when it appears.
- The content SHALL scroll when it does not fit, while message, sentence and CTA stay in view. Where that would leave too little room for the content (landscape, open keyboard), the three scroll along with it.

The date row SHALL show the chosen date as day, full Indonesian month name and year ("17 Agustus 1998"). This is display only: the `date_of_birth` sent to the server stays `YYYY-MM-DD`. Without a date it shows `age_gate_dob_picker_cta`.

#### Scenario: Initial render shows title, DOB field, create-account CTA, and the optional invite-code field

- **WHEN** a `commonTest` runs `runComposeUiTest { setContent { NearYouTheme { AgeGateScreen(...) } } }` against a fresh composition with the `PendingSignupIdentity` holder seeded with a stub identity (via the test Koin module)
- **THEN** the rendered tree contains a node whose text matches the runtime value of `stringResource(Res.string.age_gate_title)` AND a node whose text matches `stringResource(Res.string.age_gate_dob_label)` AND a clickable node whose text matches `stringResource(Res.string.cta_create_account)` AND a node whose text matches `stringResource(Res.string.age_gate_invite_code_label)`

#### Scenario: The date is written out, the wire format stays

- **GIVEN** the date of birth 17 August 1998 is chosen
- **WHEN** the row is shown and the CTA is tapped
- **THEN** the row reads "17 Agustus 1998" AND the signup call receives `1998-08-17`

#### Scenario: The CTA stays reachable after a refusal at large text

- **GIVEN** a 411 × 914 dp window at font scale 2
- **WHEN** the server refuses the sign-up with `403 user_blocked`
- **THEN** the whole message, the whole sentence about the terms and the CTA are displayed without scrolling AND the title can still be scrolled into view

#### Scenario: Everything can be reached in a low window

- **GIVEN** an 891 × 360 dp landscape window at font scale 2 with an outcome message
- **WHEN** the user scrolls to the end
- **THEN** the message, the sentence about the terms and the CTA are fully displayed

#### Scenario: A message does not move the rows

- **WHEN** an outcome message appears on a 411 × 914 dp window at font scale 1
- **THEN** the date row, the invite-code row, the sentence about the terms and the CTA stay where they were

#### Scenario: No hardcoded UI strings in AgeGateScreen source

- **WHEN** inspecting `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/auth/AgeGateScreen.kt`
- **THEN** every `Text(...)` / `contentDescription = ...` / similar UI-string-bearing call site sources its text via `stringResource(Res.string.<name>)` (Compose Multiplatform Resources accessor); zero literal string arguments appear in such call sites

## ADDED Requirements

### Requirement: Creating an account accepts the terms and the privacy policy

`AgeGateScreen` is the page that creates an account, and without an account nobody can write anything. Directly above the create-account CTA it SHALL show `stringResource(Res.string.age_gate_terms)`: "Dengan membuat akun, kamu menyetujui Ketentuan Layanan dan Kebijakan Privasi." The sentence SHALL be there from the first moment and in every state of the page, also after a refused or failed attempt.

- "Ketentuan Layanan" SHALL open `https://nearyou.id/ketentuan-layanan` and "Kebijakan Privasi" SHALL open `https://nearyou.id/kebijakan-privasi`, outside the app. Opening one SHALL NOT lose the chosen date or the typed invite code while the app process is alive (after process death the page goes back to sign-in, as for any restored back stack). Colour SHALL NOT be the only sign that they are links.
- Tapping the CTA is the acceptance. There is no checkbox, and the sentence SHALL NOT add a condition to the CTA.
- Acceptance has no record of its own: the signup request carries no field for it, `users.created_at` is its time, and the version is the page in force at that time (each publication is tagged in git, `docs/10-Setup-Checklist.md` § 7). It is not a consent under UU PDP: processing that needs one asks for it separately.
- An account that already exists SHALL NOT be asked at sign-in.

#### Scenario: The sentence is there before an account can be made

- **WHEN** `AgeGateScreen` is shown for the first time, with no date chosen
- **THEN** the whole sentence is displayed above the CTA, both names in it are links AND the CTA is still disabled

#### Scenario: Each link opens its own page

- **GIVEN** a recording external-link handler, a chosen date and a typed invite code
- **WHEN** "Ketentuan Layanan" and then "Kebijakan Privasi" in the sentence are activated
- **THEN** the handler receives `https://nearyou.id/ketentuan-layanan` and then `https://nearyou.id/kebijakan-privasi` AND date and code are unchanged AND no signup call was made

#### Scenario: The sentence stays after a failed attempt

- **WHEN** a sign-up attempt fails and the CTA reads `cta_retry`
- **THEN** the sentence is still displayed directly above the CTA
