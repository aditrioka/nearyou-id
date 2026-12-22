## Why

An open chat thread can lose its live messages without anyone noticing, and one way of losing them can end the app. All cases have the same root: supabase-kt handles some realtime failures in its own background scope, where our reconnect loop never hears of them.

- **A failed token on a rejoin can end the app.** After a dropped socket the SDK reconnects by itself and asks our `accessToken` provider for a new token. If `GET /api/v1/realtime/token` fails at that moment, the exception is thrown in the SDK's own scope, where nothing handles it. On Android and on iOS an unhandled exception ends the app.
- **A refused first join stays refused.** The first private join after Supabase Realtime sat idle is refused, and a retry succeeds. The SDK's own retry blocks its message loop, so the thread stays without live messages until it is reopened. The operator decided on 2026-12-22 that the app retries this by itself.
- **A channel the server closes is never joined again.** The server closes a channel when its token expires, after one hour. The SDK then drops the channel and the socket, and the subscription stays silent.
- **A thread opened without a network joins twice.** Once the network is back, both our call and the SDK join the same channel. The server closes the first join, and the SDK then leaves the channel. The history that failed to load is not read again either.

## What Changes

- **`SupabaseChatRealtimeSubscriber`:** a failed token fetch, a refused join, a join without an answer for 30 seconds and a channel closed by the server now end the subscription flow. No failure of our token provider reaches the SDK's scope any more, and no join goes out without a token.
- **`ChatThreadViewModel`:** no change in behaviour. Its reconnect loop already answers an ended flow: a pause of 3 s that doubles up to 60 s, a first-page reload and a new subscription with a new token.
- **A dropped socket stays the SDK's to repair**, as today (every 7 seconds, without a request to our server).
- **A thread opened without a network** joins once when the network is back, and reports it as a rejoin, so the first page is loaded again.
- **The SDK's own log is turned off.** On a failed send it writes the whole message, and a join message carries the realtime token. The existing rule says that this token is never logged.
- **Spec correction:** `mobile-chat` says that the subscriber refreshes its token on a schedule taken from `expires_in`. No such schedule exists. The requirement now says what happens: the server closes the channel at expiry and the subscription starts again with a new token.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-chat`:
  - ADD "A failed token or join ends the realtime subscription".
  - MODIFY "Reconnect resyncs via REST and realtime failure degrades to REST-only": which failures the SDK repairs and which ones the reconnect loop handles.
  - MODIFY "ChatRealtimeSubscriber is a vendor-SDK-free seam": a late first join counts as a rejoin.
  - MODIFY "Realtime subscribe is token-authed against the canonical channel in an :infra module": the token at expiry, and the SDK's log.

## Impact

- **Mobile:** `:infra:supabase-realtime` (`SupabaseChatRealtimeSubscriber.kt`, KDoc in `ChatRealtimeSubscriber.kt`). New tests in that module drive the real SDK against a scripted server, on Android and iOS. One new test in `ChatThreadViewModelTest`, and KDoc in `RealtimeTokenApiClient.kt`.
- **Build:** `ktor-client-mock` (already in the version catalog) becomes a test dependency of `:infra:supabase-realtime`.
- **Backend, admin:** none.
- **Docs:** docs/11 § Realtime-consumer seam.
- No migration, wire change, new string or visual change.
- Builds on `chat-read-receipts` (PR 738), which added the rejoin event.
