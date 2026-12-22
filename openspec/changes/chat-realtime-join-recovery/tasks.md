## 1. Tests first (`:infra:supabase-realtime`, commonTest: Android and iOS)

- [ ] 1.1 `SubscriberRecoveryTest` with a scripted server behind the SDK's `websocketFactory` and a virtual clock; a hook in the subscriber that changes no behaviour. It reproduces the unhandled exception: `aFailedTokenOnARejoinEndsTheFlow` fails on the old code with the provider's exception reported as uncaught
- [ ] 1.2 Token failures: `aTokenTimeoutOnARejoinEndsTheFlow`, `aFailedTokenOnTheFirstJoinEndsTheFlow`, `aSlowTokenIsWaitedFor`
- [ ] 1.3 Join failures: `aRefusedFirstJoinEndsTheFlowAndTheNextSubscriptionIsLive`, `aRefusedRejoinEndsTheFlow`, `aJoinWithoutAnAnswerEndsTheFlow`
- [ ] 1.4 Closed channel: `aChannelTheServerClosesEndsTheFlow` (the error message and close sent at token expiry), `aBareCloseEndsTheFlow`
- [ ] 1.5 Unchanged or repaired: `aDropThatTheSdkRepairsStaysOnOneSubscription` (new token, one rejoin event, message delivered), `aThreadOpenedOfflineJoinsOnceAndReportsIt`, `cancellingTheCollectorClosesTheSocketAndStopsTheSdk`
- [ ] 1.6 `theSdkLogsNothing`: a join whose send fails writes nothing to the SDK's log
- [ ] 1.7 `RealtimeEventsTest`: the rejoin function with a first join that the caller's load does not cover
- [ ] 1.8 `ChatThreadViewModelTest`: a subscription that fails and then works shows a live message without any user action (`aFailedSubscriptionRecoversByItself`)

## 2. Implementation

- [ ] 2.1 `SupabaseChatRealtimeSubscriber`: the token provider reports a failure and waits (design D2)
- [ ] 2.2 The watcher over socket and channel status, `maxAttempts = 1`, `disconnectOnNoSubscriptions = false` (design D3)
- [ ] 2.3 Connect first, join only on an open socket, `rejoins` parameter (design D4)
- [ ] 2.4 SDK log off (design D6)
- [ ] 2.5 KDoc: `ChatRealtimeSubscriber`, `ChatRealtimeRejoined`, `RealtimeTokenApiClient.fetchToken`, and the loop comment in `ChatThreadViewModel`

## 3. Docs

- [ ] 3.1 docs/11 § Realtime-consumer seam: failures that the SDK does not repair end the flow; no exception may reach the SDK's scope

## 4. Verification

- [ ] 4.1 Rebase onto `main` once PR 738 is merged; rebuild the MODIFIED blocks from the live spec
- [ ] 4.2 Local gate: `ktlintCheck detekt`, `:infra:supabase-realtime:testDebugUnitTest`, `:mobile:app:testDevDebugUnitTest`, `:mobile:app:testDevReleaseUnitTest`, `:backend:ktor:test`, `:lint:detekt-rules:test`
- [ ] 4.3 iOS locally: `:infra:supabase-realtime:iosSimulatorArm64Test`, `:mobile:app:iosSimulatorArm64Test`, `:mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 4.4 Android on an emulator, old and new build, against a local backend and a scripted realtime server: a failed token on a rejoin, a refused first join and a closed channel. The app stays open, and a live message arrives after recovery without any tap. Images are kept outside the repository
- [ ] 4.5 The same three cases on the iOS simulator
- [ ] 4.6 Review of the implementation with one general lens
- [ ] 4.7 Archive, with the spec synced
