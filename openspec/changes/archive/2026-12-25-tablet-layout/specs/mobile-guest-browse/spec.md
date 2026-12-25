## MODIFIED Requirements

### Requirement: The guest home is the first screen without a session

The app SHALL provide a `@Serializable` `GuestHomeRoute` (registered in `AppNavSerialization.kt`) mapped to `GuestHomeScreen` (`screens/guest/`). It is the cold-start destination when no session is stored and guest browsing is not closed on the device (`mobile-auth-signin` § "RootRouterScreen routes based on token presence").

The guest home SHALL look like the signed-in home: the logo bar, the Sekitar / Mengikuti / Global tab row without a radius, the feed, the composer button, and the Beranda / Cari / Notifikasi / Pesan / Profil bottom bar (mockup frames 21 and 22 follow the running app). Its bars SHALL hide and return like those of Beranda (`mobile-home-tab-host` § "The bars hide while a feed is read"). The guest bar shows no badge on any item. **Global** and **Beranda** are selected and stay selected; no gated tap changes the selection. The chrome SHALL reuse the shell's composables rather than copy them. In a tablet window it SHALL have the side bar of the signed-in user in place of the bottom bar, the logo bar and the composer button (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet"), without a badge; its items and its button open the login sheet like those of the phone.

While the guest home is shown, the app MUST NOT register a push token, read notifications, load ads, request location or notification permission, or call any API endpoint other than the two guest endpoints.

`GuestHomeRoute` SHALL count as an auth route for post-re-auth destination capture: it is never captured or restored.

#### Scenario: First open shows Global

- **GIVEN** no stored session
- **WHEN** the app starts
- **THEN** the guest home is shown with Global and Beranda selected AND the guest feed loads without any tap

#### Scenario: No authenticated side effects

- **GIVEN** the guest home is shown
- **THEN** the push registrar, notifications flow, ad provider and permission controllers receive no call

#### Scenario: Route survives process death

- **WHEN** a back stack holding `GuestHomeRoute` is serialized and restored
- **THEN** the restored stack equals the original

#### Scenario: Route is never captured for re-auth

- **WHEN** a terminal session expiry is handled while `GuestHomeRoute` is on top
- **THEN** no destination is captured

#### Scenario: The guest chrome matches the signed-in chrome
- **GIVEN** the guest home is shown
- **THEN** the bottom bar holds Beranda, Cari, Notifikasi, Pesan and Profil in that order with no badge AND the top bar holds the logo and no action

#### Scenario: The guest home on a tablet
- **GIVEN** the guest home in a window of 1280 x 800 dp
- **THEN** the side bar shows the logo, the five sections with Beranda selected, and the composer button AND there is no bottom bar
- **AND WHEN** the user taps Pesan in it **THEN** the login sheet opens and Beranda stays selected
