## ADDED Requirements

### Requirement: Pesan shows the list and the conversation side by side on a wide tablet

In a tablet window (`mobile-app-scaffold` § "A tablet window shows pages in one column") of at least 840 dp, the Pesan section SHALL use the whole space beside the side bar: the conversation list in a column of 400 dp, a 1 dp line, and the open conversation in the rest. In a narrower window the list and the thread SHALL be pages of their own, as on a phone.

- **Open.** A tap on a row SHALL open the conversation in the right column and keep the list in place. With a conversation open, a tap on another row SHALL replace it: the root back stack never holds two threads one above the other through the list. A tap on the row of the open conversation SHALL change nothing.
- **Marked row.** The row of the open conversation SHALL have a tinted background and be marked as selected for a screen reader.
- **Nothing open.** The right column SHALL show a short text (`chat_pane_empty`) with an icon, centered.
- **Close.** The thread SHALL show no back button there. System back SHALL close the conversation, and a second one follows the section rule (Beranda).
- **New message.** A person picked in "Pesan baru" SHALL open in the right column, in place of the conversation that was open.
- **Fresh list.** The list SHALL be read again, silently, when the open conversation changes or closes, when it was marked as read, and when a message was sent in it, because there is no return to the list that would do it. The Pesan count SHALL be read again with it while a conversation is open. The row of the open conversation SHALL have no unread badge.

A thread that was opened from another place (a post, a profile, a notification while another section is selected) SHALL stand in the one column, with its back button. Another page over the thread (a post, a profile) SHALL stand in the one column too, and closing it SHALL bring back both columns.

#### Scenario: A row opens beside the list

- **GIVEN** Pesan in a window of 1280 x 800 dp with two conversations
- **THEN** the list is 400 dp wide and the right column shows the text of `chat_pane_empty`
- **WHEN** the first row is tapped
- **THEN** the thread is shown at the right without a back button AND the list is still shown AND its first row is marked as selected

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

#### Scenario: A narrower tablet shows one column

- **GIVEN** Pesan in a window of 800 x 1280 dp
- **WHEN** a row is tapped
- **THEN** the thread is shown in the one column with its back button

#### Scenario: A profile over the thread

- **GIVEN** a conversation open beside the list
- **WHEN** "Lihat profil" is chosen and the profile is closed again
- **THEN** the profile stood alone in the one column AND the list and the same conversation are shown side by side again
