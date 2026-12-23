## Why

An open chat thread can lose its live messages without anyone noticing, and one way of losing them can end the app. All cases have the same root: supabase-kt handles some realtime failures in its own background scope, where our reconnect loop never hears of them.

- **A failed token on a rejoin can end the app.** After a dropped socket the SDK reconnects by itself and asks our `accessToken` provider for a new token. If `GET /api/v1/realtime/token` fails at that moment, the exception is thrown in the SDK's own scope, where nothing handles it. On Android and on iOS an unhandled exception ends the app.
- **A refused first join leaves the thread silent.** The first private join after Supabase Realtime sat idle is refused, and a retry succeeds. The SDK's own retry blocks its message loop, so it joins again only after 37 seconds, and it gives up for good after the fifth refusal (about two and a half minutes). What the partner sent meanwhile is not loaded either. The operator decided on 2026-12-22 that the app retries this by itself.
- **A channel the server closes leaves the thread silent.** When the token expires, after one hour, the server sends an error message and closes the channel. The SDK treats that like a refused join, so the thread is silent for up to 37 seconds. When a close comes without that message, the SDK drops the channel and the socket, and the thread stays silent until it is reopened.
- **A thread opened without a network joins twice.** Once the network is back, both our call and the SDK join the same channel. The server closes the first join, and the SDK then leaves the channel. The history that failed to load is not read again either.

## What Changes

- **`SupabaseChatRealtimeSubscriber`:** a failed token fetch, a refused join, a join without an answer for 30 seconds, a socket that drops before the join is done, and a channel closed by the server now end the subscription flow. No failure of our token provider reaches the SDK's scope any more, and no join goes out without a token.
- **`ChatThreadViewModel`:** no change in behaviour. Its reconnect loop already answers an ended flow: a pause of 3 s that doubles up to 60 s, a first-page reload and a new subscription with a new token.
- **A socket that drops after the join stays the SDK's to repair**, as today (every 7 seconds, without a request to our server).
- **A thread opened without a network** joins once when the network is back, and reports it as a rejoin, so the first page is loaded again.
- **The SDK's own log is turned off**, so neither message text nor a token can reach the device log. One line of our own names why a subscription ended, with a fixed word.
- **Spec correction:** `mobile-chat` says that the subscriber refreshes its token on a schedule taken from `expires_in`. No such schedule exists. The requirement now says what happens: the server closes the channel at expiry and the subscription starts again with a new token.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-chat`:
  - ADD "A failed token or join ends the realtime subscription".
  - MODIFY "Reconnect resyncs via REST and realtime failure degrades to REST-only": which failures the SDK repairs and which ones the reconnect loop handles.
  - MODIFY "ChatRealtimeSubscriber is a vendor-SDK-free seam": a late first join is reported like a rejoin.
  - MODIFY "Realtime subscribe is token-authed against the canonical channel in an :infra module": the token at expiry, and the SDK's log.

## Impact

- **Mobile:** `:infra:supabase-realtime` (`SupabaseChatRealtimeSubscriber.kt`, KDoc in `ChatRealtimeSubscriber.kt`). New tests in that module drive the real SDK against a scripted server, on Android and iOS. Two new tests in `ChatThreadViewModelTest`, and KDoc in `RealtimeTokenApiClient.kt`.
- **Build:** `ktor-client-mock` (already in the version catalog) becomes a test dependency of `:infra:supabase-realtime`.
- **Backend, admin:** none.
- **Docs:** docs/11 § Realtime-consumer seam. docs/05 § Client State Machine for Token Refresh, which says that a refresh returns both tokens and that the app refreshes either one before it expires. Both hold only for the API token: the realtime token is fetched on each join.
- No migration, wire change, new string or visual change.
- Builds on `chat-read-receipts` (PR 738), which added the rejoin event.
