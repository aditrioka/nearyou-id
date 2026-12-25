# mobile-guest-browse Specification

## Purpose
The guest side of `:mobile:app`: on first open the app shows the newest Global posts instead of a sign-in screen, and asks for a login only when the visitor does something that needs an account (`docs/03-UX-Design.md` § First App Open). The capability owns `GuestHomeScreen` and its feed states, the login-wall bottom sheet and the list of actions that open it, and the life of the guest token on the device (stored, reused across launches, renewed when it expires).

It also owns when the guest home must not appear: never for a stored session, and not on a device where a sign-up was refused, until someone signs in successfully there. The endpoints belong to `guest-global-feed`, the sign-in screen to `mobile-auth-signin`.
## Requirements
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

### Requirement: A refused sign-up closes guest browsing on the device

When `POST /api/v1/auth/signup` answers HTTP `403`, the app SHALL remember on the device that guest browsing is closed. This applies to every `403`, because the server gives the same answer for every reason; the app MUST NOT store, log or show a reason. The next successful sign-in or sign-up on the device SHALL clear it, and so does a reinstall. No other sign-up result changes it.

While guest browsing is closed and no session is stored:

- a cold start SHALL open `SignInRoute` instead of `GuestHomeRoute`;
- when `SignInRoute` is shown above `GuestHomeRoute`, `GuestHomeRoute` SHALL leave the back stack, so no back control is shown and back leaves the app;
- each time `GuestHomeRoute` becomes the resumed screen, the app SHALL replace the back stack with `RootRoute`. This covers a refusal that is answered after the user went back.

Back presses during any of this MUST NOT empty the back stack.

#### Scenario: Cold start after a refused sign-up

- **GIVEN** a sign-up that was refused with `403` on this device AND no stored session
- **WHEN** the app starts
- **THEN** the app ends on `SignInRoute`, the only entry on the back stack

#### Scenario: Back from the age gate after a refusal

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute, AgeGateRoute]` AND a sign-up that was just refused with `403`
- **WHEN** the user goes back
- **THEN** the back stack is `[SignInRoute]` AND no back control is shown

#### Scenario: Back from the age gate without a refusal

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute, AgeGateRoute]` AND no refused sign-up on this device
- **WHEN** the user goes back
- **THEN** the back stack is `[GuestHomeRoute, SignInRoute]`

#### Scenario: The refusal is answered after the user went back

- **GIVEN** the guest home is shown AND guest browsing was closed on this device in the meantime
- **WHEN** the guest home becomes the resumed screen
- **THEN** the app ends on `SignInRoute`, the only entry on the back stack

#### Scenario: Two quick backs after a refusal

- **GIVEN** the back stack `[GuestHomeRoute, SignInRoute, AgeGateRoute]` AND a sign-up that was just refused with `403`
- **WHEN** the user goes back twice, the second time before the app has removed `GuestHomeRoute` or redrawn without it
- **THEN** the app does not crash AND ends on `SignInRoute`, the only entry on the back stack

#### Scenario: A successful sign-in opens guest browsing again

- **GIVEN** guest browsing is closed on this device
- **WHEN** a sign-in or sign-up succeeds
- **THEN** guest browsing is open again, so a later cold start without a session opens the guest home

#### Scenario: Other failures keep guest browsing open

- **WHEN** a sign-up ends with `400`, `401`, `409`, `429` or a `5xx`
- **THEN** guest browsing stays open

### Requirement: Guest feed states

The guest feed SHALL be loaded by an entry-scoped `GuestFeedViewModel` that exposes one state, and SHALL map every fetch result to exactly one of:

| State | Cause | Shown |
|---|---|---|
| Loading | First load | The shared loading skeleton |
| Content | Posts returned | Post cards plus the end-of-feed login button |
| Empty | No posts | An empty message plus a login button |
| Limit reached | `upsell.hard = true` | `timeline_limit_hard` plus a login button |
| Network limited | HTTP 429 on session issuance | "Terlalu banyak permintaan dari jaringan ini, coba WiFi lain atau login" plus retry and login buttons |
| Error | Anything else (no connection, 5xx, unreadable body) | The connection message plus retry and login buttons |

Pull-to-refresh SHALL work from every state except Loading, SHALL keep the current content visible while it runs, and SHALL never show two progress indicators. Returning from the sign-in screen SHALL NOT reload the feed.

The app SHALL load the feed once when the guest home is first entered (a cold start included), once per pull-to-refresh, and once per retry. Nothing else SHALL load it, because each load uses the hourly cap. One load is one feed request, plus the single repeat after a 401 (§ "Guest token lifecycle on the device"). A refresh or retry gesture while a load is running SHALL be ignored. When a refresh reaches the cap or fails, the matching state replaces the list, as on the signed-in Global feed.

Cards SHALL be the shared `mobile-post-card` in `PostFeedList`, without a kebab, a send action, or ads. Like SHALL render as not liked.

#### Scenario: Each result maps to one state

- **WHEN** the flow returns in turn posts, no posts, the hourly cap, a 429, and a transport failure
- **THEN** the state is Content, Empty, Limit reached, Network limited, and Error respectively

#### Scenario: End-of-feed login button

- **GIVEN** a loaded feed
- **WHEN** the guest scrolls past the last post
- **THEN** a button labelled "Login untuk lihat lebih banyak" is shown AND tapping it opens the sign-in screen

#### Scenario: Every state without posts offers login

- **WHEN** the Empty, Limit reached, Network limited or Error state is shown
- **THEN** a login button is shown AND it opens the sign-in screen

#### Scenario: Refresh keeps content

- **GIVEN** a loaded feed
- **WHEN** the guest pulls to refresh
- **THEN** the posts stay visible until the new result arrives AND only the refresh indicator is shown

#### Scenario: Refresh reaches the hourly cap

- **GIVEN** a loaded feed
- **WHEN** the guest refreshes and the server answers with `upsell.hard = true`
- **THEN** the Limit reached state with its login button replaces the list

#### Scenario: Failed refresh

- **GIVEN** a loaded feed
- **WHEN** the guest refreshes and the request fails
- **THEN** the Error state with its retry and login buttons replaces the list

#### Scenario: Repeated gestures send one request

- **WHEN** the guest refreshes twice before the first refresh ends
- **THEN** one feed request is sent

#### Scenario: Retry from an error

- **GIVEN** the Error state
- **WHEN** the guest taps retry and the next load succeeds
- **THEN** the feed shows Content

#### Scenario: Cards offer no account-only menus

- **WHEN** the guest feed renders posts
- **THEN** no kebab, send action or ad is rendered

#### Scenario: Back from sign-in keeps the feed

- **GIVEN** a loaded feed
- **WHEN** the guest opens the sign-in screen and goes back
- **THEN** the same posts are shown AND no new request is made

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

### Requirement: Guest token lifecycle on the device

The app SHALL request a guest token only when it has none, SHALL send it as `Authorization: Guest <token>` on guest feed requests only, and SHALL persist it so that a restart reuses it. The token MUST NOT be stored in `SecureTokenStore`, MUST NOT be logged, and MUST NOT be sent to any other endpoint.

When the guest feed answers HTTP 401 to a stored token, the app SHALL drop that token, request one new token, and retry the feed once. HTTP 401 to a token that was just issued SHALL map to the Error state. A guest 401 MUST NOT trigger session invalidation or the session-expired notice.

Guest requests SHALL go through an HTTP client without the account bearer plugin.

#### Scenario: Token is requested once and reused

- **GIVEN** no stored guest token
- **WHEN** the feed is loaded twice
- **THEN** one session request and two feed requests are sent, both with the same token

#### Scenario: Token survives a restart

- **GIVEN** a stored guest token
- **WHEN** a new repository instance loads the feed
- **THEN** no session request is sent

#### Scenario: Expired token is replaced once

- **GIVEN** a stored token that the server rejects with 401
- **WHEN** the feed is loaded
- **THEN** the app requests one new token, retries once, and stores the new token

#### Scenario: Repeated 401 does not loop

- **GIVEN** a stored token AND a server that answers every guest feed request with 401
- **WHEN** the feed is loaded
- **THEN** exactly one session request and two feed requests are sent AND the state is Error AND no session-expired notice is shown

#### Scenario: Issuance limit

- **GIVEN** no stored token AND a server that answers the session request with 429
- **WHEN** the feed is loaded
- **THEN** no feed request is sent AND the state is Network limited

#### Scenario: Expired token on a limited network

- **GIVEN** a stored token that the server rejects with 401 AND a server that answers the session request with 429
- **WHEN** the feed is loaded
- **THEN** the state is Network limited AND the rejected token is no longer stored

#### Scenario: No account token on guest calls

- **WHEN** a guest request is sent
- **THEN** its `Authorization` header is absent (session) or starts with `Guest ` (feed), never `Bearer `

### Requirement: Guest feed cards show the Premium badge

The guest feed's client DTO SHALL decode the bare camelCase `authorIsPremium` key as `Boolean = false`, and the guest home SHALL pass it to the shared post card, which shows or omits the badge per `mobile-post-card`. The badge SHALL NOT be a tap target and SHALL NOT open the login wall on its own.

#### Scenario: A guest sees the badge on a Premium author's card

- **GIVEN** a guest feed read that returns one post with `"authorIsPremium": true` and one without the key
- **WHEN** the guest home renders them
- **THEN** exactly one card shows the badge, the first post's

