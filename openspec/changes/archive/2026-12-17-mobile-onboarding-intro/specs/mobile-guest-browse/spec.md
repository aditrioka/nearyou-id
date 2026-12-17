## MODIFIED Requirements

### Requirement: The guest home never shows for a stored session

Each time the guest home becomes the resumed screen, the app SHALL check whether a session is stored and, if so, SHALL replace the back stack with `RootRoute`, which applies the normal cold-start routing (the consent and onboarding checks included). This covers a user who left the sign-in screen after the session was stored but before the app navigated, and an app that is restored on the guest home with a stored session.

#### Scenario: Back during the last step of a sign-in

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]` AND a sign-in that has stored its session but not navigated yet AND a consent snapshot on the device
- **WHEN** the user goes back
- **THEN** the app ends on `HomeRoute`, the only entry on the back stack

#### Scenario: Back before the consent of a new session is known

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]` AND a sign-in that has stored its session but not yet read the account's consent
- **WHEN** the user goes back
- **THEN** the app ends on `ConsentRoute`, the only entry on the back stack

#### Scenario: Restored after process death

- **GIVEN** a restored back stack `[GuestHomeRoute]` AND a stored session AND a consent snapshot on the device AND no onboarding pending
- **WHEN** the app starts
- **THEN** the app ends on `HomeRoute`

#### Scenario: Back during an unfinished sign-in keeps the guest home

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute]` AND a sign-in that has not stored a session
- **WHEN** the user goes back
- **THEN** the guest home is shown with its loaded feed
