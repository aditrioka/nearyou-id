## Context

`SupabaseChatRealtimeSubscriber.subscribe` returns a cold flow: it creates a supabase-kt client, joins one private channel and emits its events. `ChatThreadViewModel` collects it in a loop. When the flow ends or fails, the loop pauses (3 s, doubling up to 60 s), reloads the first page over REST and subscribes again.

The loop only helps when the flow ends. supabase-kt 3.6.0 handles these cases in its own scope, without telling the flow (read in its source; each one is reproduced by a test in this change):

| What happens | What the SDK does | What the user gets today |
|---|---|---|
| Socket drops | `reconnect()`: new socket after 7 s, repeated until it works, then `rejoinChannels()` calls `channel.subscribe()` in a bare `scope.launch` | Works, as long as the token request works |
| Token request fails during that rejoin | The exception leaves the `launch` unhandled | The app can end |
| Join refused (`phx_reply` with `status: error`) | `scheduleRejoin()` runs inside the message loop: it sends a leave and waits for the answer, which only that same loop could read | No live messages. The heartbeat timeout reconnects after about 30 s; after 5 attempts the SDK gives up silently |
| Server closes the channel (`phx_close`, for example at token expiry) | Removes the channel, and with it the last subscription, so it also closes the socket | No live messages until the thread is reopened |
| First connect fails (thread opened offline) | Keeps trying the socket. When it opens, `rejoinChannels()` and our own waiting `subscribe()` both join | The server closes the first join, the SDK then leaves the channel: no live messages, and the failed history stays failed |

The refusal seen on staging is `MissingPartition`: Realtime creates today's partition only once it wakes up, so the first private join after an idle night fails and the next one works.

## Goals / Non-Goals

**Goals:**

- Every realtime failure that the SDK does not repair ends the flow, so there is one recovery path: the ViewModel's loop with its existing pauses.
- No exception from our token provider can reach the SDK's scope.
- One join per socket.

**Non-Goals:**

- Changing the pauses or the reconnect loop.
- Showing realtime failures in the UI. The spec says that no error is shown, and that stays.
- Refreshing the token before it expires (see D5).
- Updating supabase-kt. The behaviour above is the same in the current sources of the handlers, and this fix does not depend on a version.

## Decisions

### D1. The SDK keeps repairing sockets; everything else ends the flow

A dropped socket is mostly a phone that lost its network or an app in the background. The SDK retries it every 7 seconds and does not ask our server for anything until the socket is open. That is quicker than our loop after a long absence, whose pause may have grown to 60 seconds, and it costs our server nothing.

A failed token, a refused join, a join without an answer and a closed channel are different: the socket works, but the channel is not joined. The SDK repairs none of them reliably. These end the flow.

Alternative: end the flow on every drop and turn the SDK's reconnect off. That leaves only one mechanism, but someone who returns to a thread after some minutes in the background could wait up to 60 seconds for live messages.

### D2. The token provider never throws into the SDK

The `accessToken` lambda catches every failure, reports it to our flow, and then waits until it is cancelled. The flow fails, its `finally` closes the client, and that cancels the waiting call.

- It does not return null: the SDK would then send a join without a token. The server refuses that join, but only after another round trip.
- A `TimeoutCancellationException` from the provider is a `CancellationException`. Passed on, it would end the SDK's `launch` quietly, or end the ViewModel's loop, which takes it for its own cancellation. So the lambda first checks whether it was itself cancelled, and reports anything else as a failure.
- The flow fails with an `IllegalStateException` with a fixed text. It carries no token and no server text.

### D3. One rule finds a channel that is not joined

A watcher combines the SDK's socket status and channel status:

- Socket not connected: nothing to do, the SDK is repairing it.
- Channel joined: nothing to do.
- Socket connected, channel joining: fail after 30 seconds. This includes the token request, whose own limit is 15 seconds per attempt.
- Socket connected, channel neither joined nor joining: fail after 1 second. The second covers the short moments in which the SDK has changed one of the two values and not yet the other.

Two SDK settings make this rule complete:

- `maxAttempts = 1`: the first refusal sets the channel to not joined, instead of the retry that blocks the message loop.
- `disconnectOnNoSubscriptions = false`: a channel closed by the server leaves the socket connected. Otherwise that case would look like a dropped socket that the SDK is repairing.

The time limits are constants in the module, not configuration.

### D4. One join when the thread was opened offline

The flow first connects the socket and then looks at the result. If the socket is open, it joins. If not, it does not join: the SDK keeps trying and joins every registered channel itself when it succeeds.

That late first join is reported as `ChatRealtimeRejoined`. The first page was read before the outage ended, or not at all, so the ViewModel's existing reload on that event is what is needed. `rejoins` gets a parameter that says whether the first join is already covered.

### D5. No scheduled token refresh

When the token expires, the server sends an error message and closes the channel. With D3 the flow ends and the thread is live again after about 4 seconds, with a first-page reload that brings anything sent meanwhile. That happens once per hour in a thread that stays open. A refresh before expiry would remove those seconds, but it needs a timer and another failure path.

### D6. The SDK's log is off

At its default level the SDK logs failed sends with the whole message. A join message contains the realtime token, and `mobile-chat` says that the token is never logged. `defaultLogLevel = NONE` is the only safe level, because the text is built inside the SDK. The ViewModel still logs `chat_realtime_subscribe_failed`.

### Standards conformance

This change builds on the registered patterns and adds none: the realtime-consumer seam (docs/11 § Pattern Registry) with the vendor import in one file, and the route-scoped ViewModel that resyncs on every subscribe. No deviation. The seam's paragraph gains one sentence about failures.

### Layers

Mobile only, Android and iOS from the same common code. Backend and admin are not touched: the token route, the channel and its policy stay as they are.

## Risks / Trade-offs

- **A message sent between the reload and the join is missed until the next load.** This window of about a second exists today on every thread open and stays. Closing it needs a second first-page load on every open.
- **A person who may not join** (no longer a participant) is refused on every attempt. The loop then asks at most once a minute, as with any lasting failure.
- **Slow networks:** a join that takes longer than 30 seconds, token included, is started again. The pause then grows, so it cannot run in a tight loop.
- **The tests use two SDK types marked internal** (`RealtimeWebsocketFactory` and `RealtimeMessage`). An SDK update can break the tests' compilation. That is wanted: the behaviour in the table must be checked again then.

## Migration Plan

None. The change ships with the next app build. Rolling back means reverting the commit.

## Open Questions

None.
