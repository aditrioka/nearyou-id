## MODIFIED Requirements

### Requirement: The guest home is the first screen without a session

The app SHALL provide a `@Serializable` `GuestHomeRoute` (registered in `AppNavSerialization.kt`) mapped to `GuestHomeScreen` (`screens/guest/`). It is the cold-start destination when no session is stored and guest browsing is not closed on the device (`mobile-auth-signin` § "RootRouterScreen routes based on token presence").

The guest home SHALL look like the signed-in home: the logo bar, the Sekitar / Mengikuti / Global tab row without a radius, the feed, the composer button, and the Beranda / Cari / Notifikasi / Pesan / Profil bottom bar (mockup frames 21 and 22 follow the running app). Its bars SHALL hide and return like those of Beranda (`mobile-home-tab-host` § "The bars hide while a feed is read"). The guest bar shows no badge on any item. **Global** and **Beranda** are selected and stay selected; no gated tap changes the selection. The chrome SHALL reuse the shell's composables rather than copy them.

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

### Requirement: Actions that need an account open the login wall

Each action below SHALL open one modal bottom sheet and SHALL do nothing else: no request, no navigation, no change of tab or section. The sheet title SHALL name the action and come from its own string resource.

| Action | Trigger |
|---|---|
| Nearby feed | Sekitar tab |
| Following feed | Mengikuti tab |
| Like | Like control on a card |
| Reply | Reply control on a card |
| Open post | Card body |
| Open profile | Author identity on a card |
| Create post | Composer button |
| Chat | Pesan section |
| Search | Cari section |
| Notifications | Notifikasi section |
| Own profile | Profil section |

The sheet SHALL have a primary button that opens the sign-in screen and a secondary button that closes the sheet. Dismissing it by swipe, scrim tap or system back SHALL behave like the secondary button. The guest stays where they were in the feed.

#### Scenario: A sideways swipe is not a tap

- **WHEN** the guest swipes sideways over a post card
- **THEN** no sheet opens AND the Global tab stays selected

#### Scenario: Every gated action opens the sheet with its own title

- **WHEN** each trigger in the table is tapped in turn
- **THEN** the sheet opens with the title for that action AND no two actions share a title

#### Scenario: Gated tabs and sections do not change selection

- **WHEN** the guest taps Sekitar, Mengikuti, Cari, Notifikasi, Pesan or Profil and closes the sheet
- **THEN** Global and Beranda are still selected AND no request was made

#### Scenario: Closing the sheet

- **WHEN** the guest taps the secondary button
- **THEN** the sheet closes AND the feed keeps its posts and scroll position

#### Scenario: System back closes the sheet

- **GIVEN** the sheet is open
- **WHEN** the guest uses the system back gesture
- **THEN** the sheet closes AND the guest home stays

#### Scenario: Continuing to sign in

- **WHEN** the guest taps the primary button
- **THEN** the sign-in screen opens on top of the guest home AND the sheet is still closed after going back

#### Scenario: The sheet explains every gated card action

- **WHEN** the guest taps a card body to read its replies
- **THEN** the sheet opens with the open-post title AND no post-detail request is made

#### Scenario: The open sheet survives recreation

- **GIVEN** the sheet is open for an action
- **WHEN** the activity is recreated
- **THEN** the sheet is open with the same title
