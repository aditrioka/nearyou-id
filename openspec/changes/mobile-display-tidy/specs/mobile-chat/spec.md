## MODIFIED Requirements

### Requirement: First-message notification-permission prompt

The first time a user successfully sends a message in a thread, AND the first time a thread shows a stored message (a per-install one-shot for both), the app SHALL show the `notif_permission_rationale` rationale and then the platform notification-permission request, when the OS status is `NOT_DETERMINED`.

A stored message is one the REST history or the realtime stream holds, whoever sent it: a received message, a post shared through the share picker, or an earlier message of the user. An optimistic row that the server has not accepted SHALL NOT count. The ViewModel SHALL expose this as `chrome.hasStoredMessage`.

This SHALL reuse the app's existing permission seam (`NotificationPermissionController` + `NotificationPromptOneShot`, no duplicate permission machinery). It is the only place in the app that asks for the notification permission, on Android and on iOS. When the user allows it, the app SHALL register the push token right away through `FcmTokenRegistrar.registerCurrentToken()` (`mobile-fcm-token-registration`), without waiting for it. A denied permission SHALL NOT block sending and SHALL NOT start a registration.

#### Scenario: Prompt shown once on first send
- **GIVEN** a fresh install that has never seen the prompt and an empty conversation
- **WHEN** the user sends their first message successfully
- **THEN** the notification-permission rationale + request is shown once; a subsequent send does not re-prompt

#### Scenario: Prompt shown on opening a thread with a received message
- **GIVEN** a fresh install that has never seen the prompt, and a conversation whose history holds a message from the partner
- **WHEN** the user opens the thread
- **THEN** the rationale is shown once AND opening another thread does not show it again

#### Scenario: Prompt shown when the first message arrives live
- **GIVEN** a fresh install that has never seen the prompt, and an open thread with no messages
- **WHEN** a partner message arrives through realtime
- **THEN** the rationale is shown once

#### Scenario: Prompt shown on the thread a share opens
- **GIVEN** a fresh install that has never seen the prompt
- **WHEN** the user shares a post to a conversation through the share picker and the thread opens with that message
- **THEN** the rationale is shown once

#### Scenario: An optimistic row does not trigger it
- **GIVEN** an empty conversation and a send that is still in flight
- **WHEN** the optimistic bubble appears
- **THEN** `chrome.hasStoredMessage` is false AND no rationale is shown until the send succeeds

#### Scenario: Permission denial does not block chat
- **WHEN** the user denies the notification permission
- **THEN** the message still sends and the thread remains fully usable

#### Scenario: Allowing registers the push token
- **GIVEN** the rationale is shown
- **WHEN** the user confirms it and the platform reports the permission as granted
- **THEN** `FcmTokenRegistrar.registerCurrentToken()` runs once from the thread

#### Scenario: Refusing registers nothing
- **GIVEN** the rationale is shown
- **WHEN** the user confirms it and then refuses the platform prompt
- **THEN** the thread starts no token registration
