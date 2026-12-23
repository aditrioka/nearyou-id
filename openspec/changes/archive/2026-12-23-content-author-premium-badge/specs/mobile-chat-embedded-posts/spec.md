## MODIFIED Requirements

### Requirement: A post card's send action opens the author's chat with the post pending

The timeline post card's send affordance (`mobile-post-card` § "Send-message card action opens a chat with the author") SHALL open the 1:1 conversation with the post's author, carrying that post as a pending embed. This is the "chat initiation from a post" entry of `docs/02` § Embedded Post Behavior and the mockup frame-5 "masuk via tombol kirim-pesan" path.

**Shared controller.** The flow SHALL exist exactly once, in a shared `ui/timeline/TimelineChatController` that each card host ViewModel instantiates (the `TimelineBlockController` precedent). On a tap it SHALL call the shipped `ChatFlow.createOrReturn(authorUserId)` and map every `CreateConversationOutcome` with no generic fallthrough. These are the same buckets as the profile "Kirim pesan" action:

| Outcome | Result |
|---|---|
| `Ready(conversationId)` | the `openChat` one-shot: the conversation id plus the pending embed |
| `Blocked` | the `chat_send_blocked` message |
| `RecipientNotFound` | the neutral `profile_action_user_unavailable` message (no block, shadow-ban or deletion hint) |
| `SelfConversation`, `Error`, `NetworkError`, `SessionExpired` | the `profile_action_failed` message |

Only `Ready` navigates. A tap while a create-or-return is already in flight SHALL issue no second call. The `openChat` and message one-shots SHALL be nullable state cleared by an `onChatOpened()` / `onMessageShown()` callback (docs/11 § 2.2), never an event stream.

**Pending embed.** The pending embed SHALL hold the post id and an `EmbeddedPostSnapshot` built from the raw post DTO's public display fields: author handle, author display name, content, `cityName`, `createdAt` and `editedAt`. It SHALL carry no coordinate and no author UUID. The author UUID is used only as the create-or-return recipient; it is never rendered or logged.

**Host gating.** Authorship SHALL be resolved in the host ViewModel by comparing the raw DTO's `authorUserId` against the `SelfUserIdProvider` id. The gate fails closed: no action while the self id is unresolved, or once the post has left the loaded set. The hosts SHALL supply the action as follows:

| Host | Send action on |
|---|---|
| Nearby, Global, Following | every non-authored post |
| Self profile "Postingan" | no card (every post is the viewer's own) |
| Self profile "Disukai" | non-authored posts |
| Other-user profile "Postingan" | every post |

Hosts SHALL resolve `ChatFlow` fail-safe (`getKoin().getOrNull<ChatFlow>()`, the `ProfileScreen` idiom). When it is unbound, no card offers the action.

**Rendering and navigation.** The message one-shot SHALL render through the shared `TimelineActionsOverlay` snackbar. The `openChat` one-shot SHALL be emitted to a hoisted `onOpenPostChat` callback and then cleared. `appEntryProvider` SHALL push `ChatThreadRoute` onto the root back stack with:

- the conversation id;
- the author's handle and display name as the partner identity;
- the post's `authorIsPremium` as `partnerIsPremium`, so the thread header shows the partner's badge at once;
- the `pendingEmbed`.

The host screens stay navigation-free.

#### Scenario: Only non-authored posts offer the send action
- **GIVEN** a feed host ViewModel whose loaded page holds the viewer's own post P1 and another author's post P2, with the self id resolved
- **WHEN** the send action is resolved for each
- **THEN** P1 resolves to null AND P2 resolves to a non-null action

#### Scenario: No send action before the self id resolves or without ChatFlow
- **WHEN** a host ViewModel's self id is still unresolved, or it was built with no `ChatFlow`
- **THEN** every post's send action resolves to null

#### Scenario: Ready opens the thread with the post pending
- **GIVEN** another author's post P with `authorUsername = "raka.jkt"`, and a `ChatFlow` whose `createOrReturn` returns `Ready("c1")`
- **WHEN** the viewer taps P's send affordance
- **THEN** `createOrReturn` is called once with P's `authorUserId`
- **AND** the `openChat` one-shot carries `"c1"` plus a pending embed whose post id is P's id and whose snapshot holds P's handle, display name, content, city, `createdAt` and `editedAt`, with no coordinate
- **AND** the host receives `onOpenPostChat` with that target, which `appEntryProvider` turns into `ChatThreadRoute("c1", "raka.jkt", <display name>, <P's authorIsPremium>, pendingEmbed)`
- **AND** the one-shot is cleared after emission

#### Scenario: A blocked author maps to the blocked message without navigating
- **WHEN** `createOrReturn` returns `Blocked` for a tapped card
- **THEN** the message one-shot is the `chat_send_blocked` copy AND no `onOpenPostChat` is emitted

#### Scenario: Unavailable and failed outcomes map to their messages without navigating
- **WHEN** `createOrReturn` returns `RecipientNotFound`, and separately each of `SelfConversation`, `Error`, `NetworkError` and `SessionExpired`
- **THEN** the first maps to `profile_action_user_unavailable` AND each of the rest maps to `profile_action_failed` AND no `onOpenPostChat` is emitted

#### Scenario: A second tap while in flight issues no second call
- **GIVEN** a `createOrReturn` that has not yet returned
- **WHEN** the viewer taps the send affordance again, on the same or another card
- **THEN** `createOrReturn` has been called exactly once

#### Scenario: Profile lists gate the send action per surface
- **GIVEN** the self "Postingan" list, the self "Disukai" list holding the viewer's own post P1 and another author's post P2, and another user's "Postingan" list
- **WHEN** the send actions are resolved
- **THEN** no self "Postingan" card has one, P1 has none, P2 has one, AND every card on the other user's list has one

#### Scenario: A feed card tap reaches the thread under the real navigation
- **GIVEN** the Global feed under the real `appEntryProvider` with another author's post P, and a `ChatFlow` returning `Ready("c1")`
- **WHEN** the viewer taps P's send affordance
- **THEN** the root back stack's top entry is a `ChatThreadRoute` with `conversationId = "c1"` and a `pendingEmbed` for P

#### Scenario: The author's Premium flag reaches the thread header

- **GIVEN** a Premium author's post and a free author's post, and a `ChatFlow` whose `createOrReturn` returns `Ready`
- **WHEN** the viewer taps each card's send affordance
- **THEN** the pushed `ChatThreadRoute` has `partnerIsPremium = true` for the first and `false` for the second
