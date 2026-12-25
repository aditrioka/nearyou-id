## ADDED Requirements

### Requirement: Pesan shows the list and the conversation side by side on a wide tablet

In a tablet window (`mobile-app-scaffold` § "A tablet window shows pages in one column") of at least 840 dp, the Pesan section SHALL use the whole space beside the side bar: the conversation list in a column of 400 dp, a 1 dp line, and the open conversation in the rest. In a narrower window the list and the thread SHALL be pages of their own, as on a phone.

- **Open.** A tap on a row SHALL open the conversation in the right column and keep the list in place. With a conversation open, a tap on another row SHALL replace it: the root back stack never holds two threads one above the other through the list. A tap on the row of the open conversation SHALL change nothing.
- **Marked row.** The row of the open conversation SHALL have a tinted background and be marked as selected for a screen reader.
- **Reading order.** A screen reader SHALL read each column as one group, the list first.
- **Nothing open.** The right column SHALL show a short text (`chat_pane_empty`) with an icon, centered.
- **Close.** The thread SHALL show no back button there. System back SHALL close the conversation, and a second one follows the section rule (Beranda).
- **New message.** A person picked in "Pesan baru" SHALL open in the right column, in place of the conversation that was open.
- **Push notification.** A tap on the push notification of a message SHALL do the same: another conversation replaces the open one, and the same one stays as it is.
- **Fresh list.** The list SHALL be read again, silently, when the open conversation changes or closes, when it was marked as read, and when a message was sent in it, because there is no return to the list that would do it. The Pesan count SHALL be read again with it while a conversation is open. The row of the open conversation SHALL have no unread badge.

A thread that was opened from another place (a post, a profile, a notification while another section is selected) SHALL stand in the one column, with its back button. Another page over the thread (a post, a profile) SHALL stand in the one column too, and closing it SHALL bring back both columns.

#### Scenario: A row opens beside the list

- **GIVEN** Pesan in a window of 1280 x 800 dp with two conversations
- **THEN** the list is 400 dp wide and the right column shows the text of `chat_pane_empty`
- **WHEN** the first row is tapped
- **THEN** the thread is shown at the right without a back button AND the list is still shown AND its first row is marked as selected

#### Scenario: A screen reader reads the columns one after the other

- **GIVEN** a conversation open beside the list
- **THEN** a screen reader reads the side bar, then the whole list, then the whole conversation

#### Scenario: Another row replaces the conversation

- **GIVEN** the first conversation open beside the list
- **WHEN** the second row is tapped
- **THEN** the root back stack is `HomeRoute` and the second `ChatThreadRoute` AND the thread of the second conversation is shown

#### Scenario: Back closes the conversation first

- **GIVEN** a conversation open beside the list on Android
- **WHEN** the user goes back **THEN** the list stays and the right column shows the text of `chat_pane_empty`; AND **WHEN** the user goes back again **THEN** Beranda is selected

#### Scenario: The list follows the open conversation

- **GIVEN** a conversation open beside the list
- **WHEN** the user sends a message
- **THEN** the list is read again without a loading state AND the row shows that message

#### Scenario: A person from "Pesan baru" replaces the conversation

- **GIVEN** a conversation open beside the list
- **WHEN** "Pesan baru" is opened from the side bar and a person is picked
- **THEN** the root back stack is `HomeRoute` and the thread of that person AND both columns are shown

#### Scenario: A push notification of a message

- **GIVEN** a conversation open beside the list
- **WHEN** the push notification of another conversation is tapped
- **THEN** the root back stack is `HomeRoute` and the other `ChatThreadRoute` AND both columns are shown

#### Scenario: A turned tablet keeps the conversation

- **GIVEN** a conversation open beside the list, with a typed text that is not sent
- **WHEN** the window becomes 800 dp wide and then 1280 dp wide again
- **THEN** the thread alone is shown, then both columns, each time with the typed text

#### Scenario: A narrower tablet shows one column

- **GIVEN** Pesan in a window of 800 x 1280 dp
- **WHEN** a row is tapped
- **THEN** the thread is shown in the one column with its back button

#### Scenario: A profile over the thread

- **GIVEN** a conversation open beside the list
- **WHEN** "Lihat profil" is chosen and the profile is closed again
- **THEN** the profile stood alone in the one column AND the list and the same conversation are shown side by side again

### Requirement: A message on its way is sent although the thread closes

Beside the list one tap opens another conversation, so a thread can close right after a send. The send request SHALL run to its end then (`docs/11` § 2.2); the closed thread shows no result.

#### Scenario: Another row is tapped right after a send

- **GIVEN** a message whose send request is still running
- **WHEN** the thread closes
- **THEN** the request ends normally and the message is sent

## MODIFIED Requirements

### Requirement: A new-message button starts a conversation with a followed person

`ConversationListScreen` SHALL show an icon-only M3 `FloatingActionButton` (mockup frame 2: a 56 dp `primary` circle with the `edit_square` glyph in `onPrimary`, like the composer button) with `contentDescription = stringResource(Res.string.chat_new_message)` ("Pesan baru"). Tapping it SHALL invoke the hoisted `onNewMessage`, which `appEntryProvider` wires to a root-stack `NewMessageRoute` push. In a tablet window the list SHALL NOT show the button: the side bar's button takes its place, with the same glyph, name and push (`mobile-home-tab-host` § "A side bar replaces the bottom bar on a tablet").

`NewMessageScreen` SHALL show the shared top bar titled `chat_new_message` with a back arrow and a line below it, and the people the caller follows as shared `UserRow`s, newest follow first, read through the shipped `FollowListFlow` (`FollowListTab.Following`, the caller's own id from `SelfUserIdProvider`) and paged with the shared `LoadMoreController`. Loading, empty and error states SHALL be the shared list-state kit inside a pull-to-refresh container; the empty copy is `chat_new_message_empty` ("Kamu belum mengikuti siapa pun. Buka profil seseorang untuk mengikuti atau mengirim pesan."). A failed pull-to-refresh SHALL keep the loaded people. A missing own id and a not-found read SHALL show the error state. It SHALL offer no search over other users: finding people the caller does not follow stays with `premium-search`.

Tapping a person SHALL call `ChatFlow.createOrReturn(userId)`:
- `Ready` SHALL pop the screen and push `ChatThreadRoute` with the returned id and the row's display identity, so back from the thread returns to the Pesan list; on a wide tablet the thread replaces the one that is open beside the list (§ "Pesan shows the list and the conversation side by side on a wide tablet"). An answer that arrives after the user left the screen SHALL change nothing, and a second back tap SHALL NOT close the list.
- Any other outcome SHALL show the snackbar copy the post card's send action uses for it (`timelineChatMessage`) and keep the screen open.
- A tap while a call is in flight SHALL be ignored.

`NewMessageViewModel` SHALL expose one `uiState` through `stateIn`, with the navigation target and the failure message as nullable one-shots cleared by a callback. A user id SHALL only be the call argument and the list key; it SHALL NOT be rendered, logged or put in a route.

#### Scenario: The button opens the list of followed people

- **GIVEN** the conversation list under the real `appEntryProvider`
- **WHEN** the new-message button is tapped
- **THEN** the root back stack's top entry is `NewMessageRoute` AND the screen shows the people the caller follows with name and `@username`

#### Scenario: Picking a person opens the thread

- **GIVEN** `createOrReturn` answers `Ready("conv-1")`
- **WHEN** the user taps Rina's row
- **THEN** the back stack's top entry is `ChatThreadRoute("conv-1")` with Rina's display identity AND the entry below it is `HomeRoute` (the shell, with the Pesan section still selected)

#### Scenario: A refused conversation keeps the screen open

- **WHEN** `createOrReturn` answers `Blocked`, then `RecipientNotFound`, then `NetworkError`
- **THEN** the snackbar shows `chat_send_blocked`, `profile_action_user_unavailable` and `profile_action_failed` respectively AND no navigation happens

#### Scenario: A double tap opens one thread

- **GIVEN** a `createOrReturn` call in flight
- **WHEN** the user taps a row again
- **THEN** no second call is made

#### Scenario: Following nobody has its own copy

- **WHEN** the caller follows nobody
- **THEN** the screen shows `chat_new_message_empty`

#### Scenario: Further followed people load on scroll

- **GIVEN** a first page of followed people with a next cursor
- **WHEN** the user scrolls near the end
- **THEN** the next page is requested with that cursor AND appended

#### Scenario: A failed load offers a retry

- **GIVEN** nothing is loaded yet
- **WHEN** the first page fails, or the caller's own id cannot be resolved
- **THEN** the error state with a retry is shown AND retrying loads again

#### Scenario: A tablet has the button in the side bar only

- **GIVEN** Pesan in a window of 1280 x 800 dp
- **THEN** the list has no button of its own AND the side bar's button is named "Pesan baru"
