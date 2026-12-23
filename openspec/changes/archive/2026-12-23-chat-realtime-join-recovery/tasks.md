## 1. Tests first (`:infra:supabase-realtime`, commonTest: Android and iOS)

- [x] 1.1 `SubscriberRecoveryTest` with a scripted server behind the SDK's `websocketFactory` and a virtual clock; a hook in the subscriber that changes no behaviour. It reproduces the unhandled exception: `aFailedTokenOnARejoinEndsTheFlow` fails on the old code with the provider's exception reported as uncaught
- [x] 1.2 Token failures: `aTokenTimeoutOnARejoinEndsTheFlow`, `aFailedTokenOnTheFirstJoinEndsTheFlow`, `aTokenTimeoutOnTheFirstJoinEndsTheFlow`, `aSlowTokenIsWaitedFor`, `aTokenThatNeverComesEndsTheFlow`, `theFailureCarriesNothingFromTheProvider`
- [x] 1.3 Join failures: `aRefusedFirstJoinEndsTheFlowAndTheNextSubscriptionIsLive`, `aRefusedRejoinEndsTheFlow`, `aJoinWithoutAnAnswerEndsTheFlow`, `aDropBeforeTheFirstJoinEndsTheFlow`, `aDropBeforeTheJoinIsAnsweredEndsTheFlow`, `aDropBeforeARejoinIsAnsweredEndsTheFlow`
- [x] 1.4 Closed channel: `aChannelTheServerClosesEndsTheFlow` (the error message and close sent at token expiry), `aBareCloseEndsTheFlow`, `aChannelErrorEndsTheFlow`; and `anUnreadableMessageEndsTheFlowWithoutQuotingIt`
- [x] 1.5 Unchanged or repaired: `bothEventsArriveOnOnePrivateChannel`, `aDropThatTheSdkRepairsStaysOnOneSubscription` (new token, one rejoin event, message delivered), `aSilentSocketIsReplacedOnTheSameSubscription`, `aThreadOpenedOfflineJoinsOnceAndReportsIt`, `cancellingTheCollectorClosesTheSocketAndStopsTheSdk`, `cancellingDuringTheTokenRequestIsNoFailure`
- [x] 1.6 `theSdkLogsNothing`: nothing is written to the SDK's log, also when sending a join fails
- [x] 1.7 `RealtimeEventsTest`: a leading joined state makes the late first join a rejoin (`aLateFirstJoinCountsAsARejoin`)
- [x] 1.8 `ChatThreadViewModelTest`: a subscription that fails and then works shows a live message without any user action (`aFailedSubscriptionRecoversByItself`); a thread whose first load failed loads when its subscription reports the late join (`aThreadOpenedOfflineLoadsWhenItsSubscriptionJoins`)

## 2. Implementation

- [x] 2.1 `SupabaseChatRealtimeSubscriber`: the token provider reports a failure and waits (design D2); a second request before a join does the same (design D3)
- [x] 2.2 The watcher over socket and channel status, `maxAttempts = 1`, `disconnectOnNoSubscriptions = false` (design D3)
- [x] 2.3 Connect first and join only on an open socket, in a coroutine of its own; otherwise log one line and report the SDK's join as a rejoin (design D4)
- [x] 2.4 SDK log off (design D6)
- [x] 2.5 One log line with a fixed reason word per cause (design D6); every test of section 1 that ends the flow checks it
- [x] 2.6 KDoc: `ChatRealtimeSubscriber`, `ChatRealtimeRejoined`, `RealtimeTokenApiClient` (the class text about the token's expiry, and `fetchToken`), and the loop comment in `ChatThreadViewModel`
- [x] 2.7 Also fixed: the iOS network engine keeps no URL cache (`PlatformHttp.kt`), with `PlatformHttpIosTest`

## 3. Docs

- [x] 3.1 docs/11 § Realtime-consumer seam: failures that the SDK does not repair end the flow; no exception may reach the SDK's scope
- [x] 3.2 docs/05 § Client State Machine for Token Refresh: a refresh returns the API tokens only, and the refresh before expiry covers the API token only

## 4. Verification

- [x] 4.1 Rebase onto `main` once PR 738 is merged; rebuild the MODIFIED blocks from the live spec
- [x] 4.2 Local gate: `ktlintCheck detekt`, `:infra:supabase-realtime:testDebugUnitTest`, `:mobile:app:testDevDebugUnitTest`, `:mobile:app:testDevReleaseUnitTest`, `:lint:detekt-rules:test`. `:backend:ktor:test` is left to CI's full run on the final head: this change has no server code
- [x] 4.3 iOS locally: `:infra:supabase-realtime:iosSimulatorArm64Test`, `:mobile:app:iosSimulatorArm64Test`, `:mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 4.4 Android on an emulator, old and new build, against a local backend and a scripted realtime server: a failed token on a rejoin, a refused first join, a closed channel and a thread opened without a network (its log line included). The app stays open, and a live message arrives after recovery without any tap. Images are kept outside the repository
- [x] 4.5 The same cases on the iOS simulator, and a first launch of the old and new app that shows no URL cache file with the new one
- [x] 4.6 Review of the implementation with four lenses, two at a time: the change handles the realtime token and its logging
- [x] 4.7 Archive, with the spec synced
