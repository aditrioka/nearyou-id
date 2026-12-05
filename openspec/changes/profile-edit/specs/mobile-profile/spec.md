## ADDED Requirements

### Requirement: The self profile renders an "Edit Profil" entry

When the loaded profile's `isSelf` is true, `ProfileScreen` SHALL render a full-width Material 3 `FilledTonalButton` labelled "Edit Profil" (an edit icon + `stringResource` label, mockup frame 3) below the follower/following counts. Activating it SHALL invoke the hoisted `onEditProfile` callback, which the host wires (through `AppShellScreen`) to a push of `EditProfileRoute` (per `profile-edit`); `ProfileScreen` performs no navigation itself. The button SHALL NOT render on an other-user profile.

#### Scenario: The self profile shows the button and it opens the editor

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** `ProfileScreen` is rendered and "Edit Profil" is activated
- **THEN** the button is present AND `onEditProfile` is invoked once

#### Scenario: An other-user profile has no edit button

- **GIVEN** a loaded other-user profile (`isSelf = false`)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no "Edit Profil" control is present

## RENAMED Requirements

- FROM: `### Requirement: Edit-profile and suspension countdown are deferred`
- TO: `### Requirement: Suspension countdown is deferred`

## MODIFIED Requirements

### Requirement: Suspension countdown is deferred

This capability SHALL NOT ship a **suspension-countdown** on the profile — `user-profile-read` deliberately does not carry suspension state (it is surfaced at the auth boundary), so there is no backing data. The deferral SHALL be tracked by a `follow-up` GitHub issue. The self `ProfileScreen` SHALL render no suspension field. The former deferral of the **edit-profile** affordance SHIPPED via `profile-edit` (issue #259): the self profile renders the "Edit Profil" entry (§ "The self profile renders an "Edit Profil" entry"); username editing stays in Settings (`mobile-premium-username`). The former deferral of the **post-detail author-identity tap** → profile SHIPPED via `post-detail-tap-to-profile` (issue #455): the `mobile-post-detail` freshness read sources the `authorUserId`, so the `PostDetailRoute` no-author-UUID serialization discipline stands unbroken; the in-scope entries to other-user profiles are the feed-card identity tap (per `mobile-post-card` / `mobile-nearby-timeline` / `mobile-global-timeline`) AND the post-detail header/reply identity taps (per `mobile-post-detail`).

#### Scenario: No suspension field on the self profile

- **GIVEN** a loaded self profile (`isSelf = true`)
- **WHEN** `ProfileScreen` is rendered
- **THEN** no suspension-countdown field is rendered (no shipped endpoint backs it)
