## MODIFIED Requirements

### Requirement: Reconnect resyncs via REST and realtime failure degrades to REST-only

On every (re)subscribe the ViewModel SHALL trigger a REST first-page resync and merge by id (the no-outbox recovery path per `chat-realtime-broadcast`). A reconnect after a transport drop SHALL re-fetch a fresh HS256 token before rejoining. While reconnecting keeps failing, the pause before the next resync and subscribe SHALL start at 3 seconds, double after every turn and stop growing at 60 seconds, so that an open thread does not use up the server's per-IP limit on token refreshes. A realtime message that arrives and can be read proves that the connection works and SHALL set the next pause back to 3 seconds. A realtime/token failure SHALL NOT break the screen: the thread SHALL remain usable in REST-only mode (send via REST + pull-to-refresh), the failure SHALL be logged without content or token, and no realtime-specific error chrome SHALL be shown. The subscription SHALL be torn down (channel unsubscribed) when the route is popped / the ViewModel is cleared.

#### Scenario: Subscription cancelled on clear
- **GIVEN** an active thread subscription
- **WHEN** the `ChatThreadRoute` is popped (ViewModel `onCleared`)
- **THEN** the inbound-flow collection is cancelled and the channel is unsubscribed

#### Scenario: Realtime failure leaves the thread REST-usable
- **GIVEN** the realtime token fetch (or channel join) fails
- **WHEN** the user sends a message and pulls to refresh
- **THEN** the send still goes via REST and the refresh resyncs history; no realtime error banner is shown

#### Scenario: The reconnect pause grows while reconnecting fails
- **GIVEN** an open thread whose every subscribe attempt fails
- **WHEN** the ViewModel keeps reconnecting
- **THEN** the pauses between the attempts are 3, 6, 12, 24, 48, 60 and 60 seconds, and each attempt does exactly one first-page resync

#### Scenario: A message that arrives resets the pause
- **GIVEN** a thread whose pause has grown to 60 seconds
- **WHEN** the next subscription delivers a message and then fails
- **THEN** the following pause is 3 seconds and grows again from there
