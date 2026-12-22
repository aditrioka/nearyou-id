## Context

`SupabaseChatRealtimeSubscriber.subscribe` returns a cold flow: it creates a supabase-kt client, joins one private channel and emits its events. `ChatThreadViewModel` collects it in a loop. When the flow ends or fails, the loop pauses (3 s, doubling up to 60 s), reloads the first page over REST and subscribes again.

The loop only helps when the flow ends. supabase-kt 3.6.0 handles these cases in its own scope, without telling the flow (read in its source; each one is reproduced by a test in this change):

| What happens | What the SDK does | What the user gets today |
|---|---|---|
| Socket drops | `reconnect()`: new socket after 7 s, repeated until it works, then `rejoinChannels()` calls `channel.subscribe()` in a bare `scope.launch` | Works, as long as the token request works |
| Token request fails during that rejoin | The exception leaves the `launch` unhandled | The app can end |
| Join refused (`phx_reply` with `status: error`) | `scheduleRejoin()` runs inside the message loop: it sends a leave and waits for the answer, which only that same loop could read | No live messages until the heartbeat timeout reconnects: 37 s for each refusal, measured on the old code with the scripted server. After the fifth refusal the SDK gives up silently. Messages sent meanwhile are missing until the next load |
| Token expires: the server sends an error message, then closes the channel | As for a refused join: the error blocks the message loop, so the close is not read | No live messages until the heartbeat timeout reconnects: 33 s in a run with the scripted server, at most 37 s |
| Server closes the channel without a message (`phx_close`) | Removes the channel, and with it the last subscription, so it also closes the socket | No live messages until the thread is reopened (none in the 10 minutes measured) |
| First connect fails (thread opened offline) | Keeps trying the socket. When it opens, `rejoinChannels()` and our own waiting `subscribe()` both join | The server closes the first join, the SDK then leaves the channel: no live messages, and the failed history stays failed |
| Socket drops while the first token request is running | Reconnects and joins after 7 s | That late first join looks like a normal one, so messages sent in between are missing until the next load |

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

A dropped socket is mostly a phone that lost its network or an app in the background. The SDK retries it every 7 seconds, and as long as the socket cannot be opened it asks our server for nothing. That is quicker than our loop after a long absence, whose pause may have grown to 60 seconds.

A failed token, a refused join, a join without an answer and a closed channel are different: the socket works, but the channel is not joined. The SDK repairs none of them reliably. These end the flow. So does a drop before the join is done (D3).

Alternative: end the flow on every drop, which closes the client before the SDK reconnects (it has no setting that turns this off). That leaves only one mechanism, but someone who returns to a thread after some minutes in the background could wait up to 60 seconds for live messages.

### D2. The token provider never throws into the SDK

The `accessToken` lambda catches every failure, reports it to our flow, and then waits until it is cancelled. The flow fails, its `finally` closes the client, and that cancels the waiting call. The first join therefore runs in a coroutine of its own, beside the watcher and the failure signal: waiting inside the flow's own body would block that `finally`.

- It does not return null: the SDK would then send a join without a token. The server refuses that join, but only after another round trip.
- A `TimeoutCancellationException` from the provider is a `CancellationException`. Passed on, it would end the SDK's `launch` quietly, or end the ViewModel's loop, which takes it for its own cancellation. So the lambda reports every exception as a failure. After our own cancellation nobody reads that report, and the wait ends at once.
- The flow fails with an `IllegalStateException` with a fixed text and no `cause`. A decoding error of the token client can quote the response body, so the provider's exception is not passed along. `TokenRefresher` drops its cause for the same reason.

### D3. One rule finds a channel that is not joined

A watcher combines the SDK's socket status and channel status:

- Socket not connected: nothing to do, the SDK is repairing it.
- Channel joined: nothing to do.
- Socket connected, channel joining: fail after 30 seconds. This includes the token request. One attempt of it may take 15 seconds, and a cold start of our server has taken 16.5, so a shorter limit would end joins that are about to succeed. A longer one only keeps a dead join waiting.
- Socket connected, channel neither joined nor joining: fail after 1 second. No join is on its way in this state, so there is nothing to wait for. The second covers the short moments in which the SDK has changed one of the two values and not yet the other.

Alternative: one limit for "not joined", whatever the socket does. It is simpler, but the limit would have to be longer than the SDK's reconnect plus the token request, so 30 seconds or more. A refused join or a closed channel, which is certain at once, would then wait that long. And a phone without a network would end the flow every time the limit passes, so the pause would have grown to 60 seconds when the network returns. The SDK alone is back after about 7 seconds.

The provider adds one more rule: **a second token request before the first one led to a join ends the flow.** The SDK asks for a token only to join. A second request therefore means that the socket dropped before the join was done. The SDK would join late without anyone noticing, and the first request, still running, could send a second join or report a failure into the healthy subscription. Ending the flow brings the reload and the growing pause instead.

Two SDK settings make these rules complete:

- `maxAttempts = 1`: a refusal sets the channel to not joined at once. Otherwise the SDK first waits two seconds and then starts the retry that blocks the message loop.
- `disconnectOnNoSubscriptions = false`: a channel closed by the server leaves the socket connected. Otherwise that case would look like a dropped socket that the SDK is repairing.

The two limits are constants in the module, not configuration.

### D4. One join when the thread was opened offline

The flow first connects the socket and then looks at the result. If the socket is open, it joins. If not, it does not join: the SDK keeps trying and joins every registered channel itself when it succeeds. The subscriber logs one line with a fixed text then, because this state does not end the flow and nothing else would show it (a wrong address in an app build, for example).

That late first join is reported as `ChatRealtimeRejoined`. The first page was read before the outage ended, or not at all, so the ViewModel's existing reload on that event is what is needed. `rejoins` needs no change for this: a leading `true` in its input marks the first join as already past.

### D5. No scheduled token refresh

When the token expires, the server sends an error message and closes the channel (`confirm_token` and `shutdown_response` in Supabase Realtime's `realtime_channel.ex`; measured on staging, 2026-12-22, at 60.0 minutes; the socket was still open 5 seconds later). With D3 the flow ends and the thread is live again after about 4 seconds, with a first-page reload that brings anything sent meanwhile. That happens once per hour in a thread that stays open. In a thread where nothing arrives, no event resets the pause, so it doubles with each hour, up to 60 seconds; the reload still brings everything. A refresh before expiry would remove the gap, but it needs a timer and another failure path.

### D6. The SDK's log is off

`mobile-chat` says that neither the token nor message content is logged. The SDK builds its log lines itself, so our code cannot check them one by one. `defaultLogLevel = NONE` gives the guarantee for all of them. The ViewModel's own line, `chat_realtime_subscribe_failed`, is the same for every cause, and the thread screen builds the ViewModel without a log, so it goes nowhere. So the subscriber logs one line to the app's `DiagnosticSink` (the console in debug builds, a crash-report breadcrumb in all) with a fixed word for the cause (`token`, `refused`, `no_answer`, `dropped_before_join`, `closed`, `unreadable`) before the flow ends. `unreadable` is a `chat_message` that cannot be decoded: it ended the flow before too, with an exception that could quote the message. A run of such messages does not cause quick rejoins: they reach the thread as no event, so nothing resets its pause, which doubles from 3 to 60 seconds. The server does not send a broadcast again after a join either. A readable message in between does set the pause back to 3 seconds. A token request that takes longer than the join's 30 seconds counts as `token`, so the line tells our server's silence from Supabase's. The words are an enum in our code, so no text of the server or of the token provider can get into the line.

### Standards conformance

This change builds on the registered patterns and adds none: the realtime-consumer seam (docs/11 § Pattern Registry) with the vendor import in one file, and the route-scoped ViewModel that resyncs on every subscribe. No deviation. The seam's paragraph gains one sentence about failures.

### Layers

Mobile only, Android and iOS from the same common code. Backend and admin are not touched: the token route, the channel and its policy stay as they are.

## Risks / Trade-offs

- **A message sent between the reload and the join is missed until the next load.** This window exists today on every thread open and stays. It lasts as long as the first join: about a second as a rule, and with this change at most 30 seconds, where it had no limit before. Closing it needs a second first-page load on every open.
- **A person who may not join** (no longer a participant) is refused on every attempt. The loop then asks at most once a minute, as with any lasting failure.
- **A thread that stays open for hours without any message** can wait up to 60 seconds before the reload after a token expiry: a first join is no event, so nothing resets the pause, and it doubles at every expiry.
- **A socket that joins and drops again and again** costs our server one token request and one first-page load about every 7 seconds, as in the current code. Without a successful join in between, the flow ends and the pause grows.
- **One state of the SDK stays invisible:** if a connect finds the socket already open during a reconnect, the SDK keeps believing that a reconnect is running and does not repair later drops. That needs our join to fall into the instant right after a disconnect. Reopening the thread helps, as today.
- **A server that joins, delivers one event and closes the channel, again and again,** keeps the pause at 3 seconds, because an event resets it. Each turn then takes about 5 seconds and costs one token request, one first-page load and, with the thread on screen, one mark-read. The old code did less here because it went silent. It needs a faulty Realtime service and an active chat at the same time.
- **After some drops a rejoin gets 15 seconds, not 30.** If the socket drops while a heartbeat is unanswered, the SDK takes the new socket's first heartbeat, 15 seconds later, for a timeout and drops that socket too. A rejoin that still waits then ends the flow (`dropped_before_join`); a rejoin that is done is repeated. Both recover, and the old code had the same second drop.
- **Leaving a thread while its socket is still opening** can leave that socket open until the server drops it, as today: Ktor finishes the handshake on its own. It has no join and no token.
- **A socket that hangs while it opens** is limited only by the HTTP engine (by default 10 seconds on Android and 60 on iOS). The thread works over REST meanwhile, as today.
- **Slow networks:** a join that takes longer than 30 seconds, token included, is started again. The pause then grows, so it cannot run in a tight loop.
- **The tests use two SDK types marked internal** (`RealtimeWebsocketFactory` and `RealtimeMessage`). An SDK update can break the tests' compilation. That is wanted: the behaviour in the table must be checked again then.

## Migration Plan

None. The change ships with the next app build. Rolling back means reverting the commit.

## Open Questions

None.
