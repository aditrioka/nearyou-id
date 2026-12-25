# mobile-chat-embedded-posts Specification

## Purpose
The mobile share-a-post-to-chat surface. A "Bagikan ke chat" affordance on post-detail opens a conversation picker (the shipped single-`stateIn` `uiState` state-holder convention) that lists the user's existing conversations and, on a pick, sends a message carrying `embedded_post_id` to the picked conversation — a `403` maps to a distinct blocked result, a successful send navigates to the thread. The chat thread renders an embed message as a self-contained **context card** built from `embedded_post_snapshot` (author handle / display name, content, `cityName` — never a coordinate); tapping a live card navigates to post-detail under the tapping viewer's own live rules; a deleted source post (hard-deleted, soft-deleted by its author so the list read projects `embedded_post_id` null, or deleted earlier in this session) renders the "Post ini sudah dihapus" state with no navigation; an admin redaction takes display precedence over the card. A "diedit sejak dibagikan" banner shows when the live post was edited after the share: the thread reads each shared post's `editedAt` once per visit through `single-post-read` and compares it with the snapshot's share-time `editedAt` (unknown live state shows no banner). The `:infra:supabase-realtime` inbound model surfaces the embed fields as vendor-SDK-free data; all card / picker strings come from Compose Multiplatform Resources.
## Requirements
### Requirement: Post-detail offers a "Bagikan ke chat" affordance

The post-detail screen SHALL present a "Bagikan ke chat" affordance for a visible post. Activating it SHALL emit a Navigation 3 event to a conversation-picker destination carrying the post id to share. The affordance label SHALL come from Compose Multiplatform Resources (`Res.string.*`), never a hardcoded literal.

#### Scenario: Share action navigates to the picker with the post id
- **GIVEN** the post-detail screen for a visible post P is shown
- **WHEN** the user activates "Bagikan ke chat"
- **THEN** the app navigates to the conversation-picker destination with `postId = P`

### Requirement: The conversation picker lists existing conversations and sends the embed (v1: existing-conversation surface)

The conversation-picker destination SHALL list the user's **existing** conversations (the shipped conversation-list read, every page of it, through its own shared `LoadMoreController` instance per `mobile-design-system` § "Canonical list load-more (infinite-scroll) pattern") and, on a pick, send a message carrying `embedded_post_id = postId` to the picked conversation. Because the picked conversation already exists, the create-or-return path collapses to its "return" arm: its id is the picked row's `conversationId`. The conversation-list rows are PII-stripped (no recipient UUID, per the conversation-list design), so the picker shares to the conversation id directly rather than re-deriving a recipient id. Starting a brand-new conversation with a never-messaged user from the share surface (the create arm of `createOrReturnConversation(recipientUserId)`) is **out of scope for v1**: it requires a recipient picker that exposes user ids, so the picker is the existing-conversation surface. The picker SHALL expose its state through a single-`stateIn` `uiState` ViewModel (the shipped state-holder convention).

The send outcome SHALL map to the share result with no generic fallthrough:
- a `403` → a distinct blocked result;
- a `SendOutcome.RateLimited` (the Free 50/day chat cap — the share is a chat send and consumes the same daily bucket) → a distinct rate-limited result carrying `retryAfterSeconds`;
- any other non-`Sent` outcome → a distinct failed result;
- a successful send → navigate to the conversation thread. An answer that arrives after the user left the picker SHALL NOT navigate, and a second back tap SHALL NOT close the screen below it.

On the rate-limited result the picker SHALL show the shared `DailyCapUpsellDialog` (`mobile-cap-upsell-dialog`, frame 18) with the `chat_cap_upsell` body and the live countdown, NOT the generic failed snackbar, and SHALL NOT navigate to the thread. The dialog's visibility is the picker ViewModel's nullable `shareResult` one-shot, left set while the dialog shows and cleared via `clearShareResult()` on "Tutup" / scrim / back / auto-dismiss. "Aktifkan Premium" SHALL clear it AND invoke the picker's hoisted `onActivatePremium`, which `appEntryProvider` wires to push `PaywallRoute(PaywallEntry.CHAT_CAP)`.

#### Scenario: Picking a conversation sends the embed and opens the thread
- **GIVEN** the picker is shown for `postId = P` listing the user's existing conversations
- **WHEN** the user picks conversation C and the embed send succeeds
- **THEN** a send is issued with `embedded_post_id = P` to C AND the app navigates to the thread

#### Scenario: Blocked recipient maps to a blocked result
- **WHEN** the embed send returns `403` for the picked conversation (the recipient blocked the sender, or vice versa)
- **THEN** the picker surfaces a blocked result (not a crash, not a generic error) and no thread navigation occurs

#### Scenario: A rate-limited share maps to a rate-limited result
- **GIVEN** a `ChatFlow` whose `send(...)` returns `SendOutcome.RateLimited(retryAfterSeconds = 3600)`
- **WHEN** the user picks a conversation
- **THEN** the ViewModel's `shareResult` is the rate-limited result carrying `3600` (NOT the failed result) AND no thread navigation occurs

#### Scenario: A rate-limited share shows the chat cap dialog and its CTA opens the paywall
- **GIVEN** the picker under the real `appEntryProvider` whose share returns `SendOutcome.RateLimited`
- **WHEN** the user picks a conversation, the cap dialog appears with the `chat_cap_upsell` body, and "Aktifkan Premium" is tapped
- **THEN** no failed snackbar is shown AND the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.CHAT_CAP)`

#### Scenario: Empty conversation list
- **GIVEN** the user has no existing conversations
- **WHEN** the picker is shown
- **THEN** it renders the empty state ("Belum ada percakapan untuk dibagikan."), not a recipient picker (the new-conversation surface is deferred)

#### Scenario: The picker reaches conversations beyond the first page
- **GIVEN** a first page of conversations with a next cursor
- **WHEN** the user scrolls the picker near its end
- **THEN** the next page is requested with that cursor AND its rows are appended AND picking one of them shares the post into it

#### Scenario: A failed picker page keeps the loaded conversations
- **WHEN** loading a further page fails
- **THEN** the loaded rows stay pickable AND the retry footer is shown

### Requirement: An embed message renders as a context card from the snapshot

A chat message whose model carries an embedded-post snapshot SHALL render a **context card** built from `embedded_post_snapshot` — showing the author handle/display name, the post content, and the `cityName` — never a raw coordinate (the snapshot carries none). The card SHALL render from the snapshot alone (no live re-fetch to display). All card chrome strings SHALL come from Compose Multiplatform Resources.

#### Scenario: Embed message shows the context card
- **GIVEN** a chat message with a populated `embedded_post_snapshot`
- **WHEN** the thread renders it
- **THEN** a context card shows the snapshot's author, content, and city; no coordinate appears

### Requirement: Tapping the context card navigates to the live post

Tapping a context card whose `embedded_post_id` is non-null SHALL navigate to the post-detail screen for that post id, where the tapping viewer's live visibility rules apply (a blocked author yields the post-detail constant-404 state; a since-deleted post yields the not-found state). The card itself SHALL NOT bypass the viewer's live rules. The recipient-side card is NOT redacted by the recipient's own block of the author — the snapshot is static relayed content the sender chose to send (the same model as pasting quoted text); only live navigation re-applies the tapper's rules, so the card grants no live access to a blocked author's content.

The post SHALL open at once from the snapshot, without a request before it. The snapshot does not hold the like state, the counts and the image, so these SHALL come from post-detail's own freshness read (`mobile-post-detail` § "The freshness read brings the like state, the counts and the image").

#### Scenario: Tapping a live-post card opens post-detail
- **GIVEN** a context card with a non-null `embedded_post_id = P`
- **WHEN** the user taps it
- **THEN** the app navigates to post-detail for P (which resolves under the viewer's own live rules)

#### Scenario: The opened post shows its real state
- **GIVEN** a context card for a post with an image, 3 replies and 13 likes, one of them the viewer's
- **WHEN** the viewer taps the card and post-detail has read the post
- **THEN** it shows a filled heart with "13", "3 balasan" and the image

### Requirement: A redacted message suppresses the embedded card

When a message has `redacted_at` set, the thread SHALL render the neutral redaction placeholder (the shipped `mobile-chat` "Redacted messages render a neutral placeholder" behavior) and SHALL NOT render the embedded context card, even when an `embedded_post_snapshot` is present. The redaction render SHALL take precedence over the embed render so an admin redaction visually suppresses the shared post, not just accompanying text. (The stored snapshot is not separately scrubbed by this change — display suppression is the moderation contract here; deeper at-rest scrub, if ever needed, is out of scope.)

#### Scenario: Redacted embed message shows the placeholder, not the card
- **GIVEN** an embed message with a populated `embedded_post_snapshot` AND `redacted_at` set
- **WHEN** the thread renders it
- **THEN** it shows the redaction placeholder ("Pesan ini telah dihapus…") AND does NOT render the embedded context card

#### Scenario: Embed-only message (not redacted) still shows the card
- **GIVEN** an embed message with `content = null`, a populated snapshot, AND `redacted_at` null
- **WHEN** the thread renders it
- **THEN** it shows the context card (the redaction-precedence rule keys on `redacted_at`, not on a null `content`)

### Requirement: Context-card strings come from Compose Multiplatform Resources

Every user-facing string introduced by this capability — the "Bagikan ke chat" action, the "diedit sejak dibagikan" banner, the "Post ini sudah dihapus" deleted state, and the picker labels — SHALL be sourced from `Res.string.*` (the no-hardcoded-UI-strings invariant). No string literal SHALL be rendered directly in a composable.

#### Scenario: Embedded-post strings resolve from resources
- **WHEN** the embedded-post UI renders any of its labels
- **THEN** each label resolves from a `Res.string.*` key (no hardcoded literal in the composable)

### Requirement: The card shows an edited-since-shared banner when the live post was edited after the share

The context card SHALL show a "diedit sejak dibagikan" banner when the live post's latest-edit timestamp (`editedAt` from `single-post-read`, `GET /api/v1/posts/{post_id}`) is known and differs, compared as an instant, from the snapshot's share-time `editedAt`. Both values are `MAX(post_edits.edited_at)` for the post, and `(post_id, edited_at)` is unique, so they differ exactly when an edit landed after the share. This comparison replaces the share-time `embedded_post_edit_id` anchor, which no read path exposes. In every other case the card SHALL show no banner:

- unedited at share time and still unedited (both absent);
- no edit since the share (equal instants);
- the live state is unknown (the read is in flight, failed, or returned `404` because the viewer can no longer see the post).

The gate SHALL never produce a false positive from missing or unparseable data.

The thread's route-scoped `ChatThreadViewModel` SHALL source the live `editedAt` through the `PostEditFlow.refreshPost` repository seam. It SHALL issue at most one read per distinct shared post id per thread visit, for every live card in the merged list: a non-redacted message whose `embedded_post_id` is non-null, whether it arrived via REST history, an older page, or realtime. A redacted message and a deleted-source card (`embedded_post_id` null) SHALL trigger no read and show no banner.

The gate result SHALL be projected onto the display row inside the ViewModel's single `uiState`, not computed in the composable. The card's displayed content SHALL still come from the immutable snapshot. The live read feeds only the banner.

#### Scenario: A post edited after the share shows the banner
- **GIVEN** an embed message whose snapshot `editedAt` is `2026-06-01T11:00:00Z`
- **AND** the live read of that post returns `editedAt = 2026-06-02T09:00:00Z`
- **WHEN** the thread renders the card
- **THEN** the "diedit sejak dibagikan" banner is shown

#### Scenario: A post unedited at share time but edited since shows the banner
- **GIVEN** an embed message whose snapshot `editedAt` is absent
- **AND** the live read returns a non-null `editedAt`
- **WHEN** the thread renders the card
- **THEN** the banner is shown

#### Scenario: An unchanged post shows no banner
- **GIVEN** an embed message whose snapshot `editedAt` equals the live `editedAt` as an instant, or is absent while the live `editedAt` is also absent
- **WHEN** the thread renders the card
- **THEN** no edited-since-shared banner is shown

#### Scenario: Unknown live state shows no banner
- **GIVEN** an embed message whose live read is still in flight, or returned `Unavailable` (a failure, or a `404` because the viewer can no longer see the post)
- **WHEN** the thread renders the card
- **THEN** no edited-since-shared banner is shown

#### Scenario: Each shared post is read once per thread visit
- **GIVEN** a thread whose merged list holds two live embed messages of the same post P and one of post Q
- **WHEN** the history loads and later rows arrive (an older page or a realtime message embedding P)
- **THEN** exactly one live read is issued for P and one for Q

#### Scenario: Deleted-source and redacted embeds are never read
- **GIVEN** a thread holding a deleted-source card (snapshot present, `embedded_post_id` null) and a redacted embed message
- **WHEN** the thread renders
- **THEN** no live read is issued for either, and neither shows the banner

### Requirement: A deleted source post renders a deleted-state card with no navigation

A context card whose `embedded_post_snapshot` is present but whose `embedded_post_id` is null SHALL render the snapshot in the deleted state, labelled "Post ini sudah dihapus" (`chat_shared_post_deleted`, the canonical `docs/02` § Embedded Post Behavior copy), and SHALL NOT be tappable for navigation. The id is null in these cases:

- **Hard-deleted:** the source post was hard-deleted and the FK set the id to NULL.
- **Soft-deleted:** the source post was soft-deleted, for example by its author through `post-deletion`, and the message-list read projected the id as null (`chat-embedded-posts` § "Message list projects a soft-deleted source post as a null embedded_post_id").
- **Deleted on this device:** the id is in the session-deleted set (`mobile-post-deletion`). The thread projects such an embed with a null id, so a post the viewer deleted (for example from a post-detail opened from this card) renders deleted at once, without a resync.

The client SHALL NOT distinguish these cases; the card keys only off the null `embedded_post_id`.

**Merge.** The thread merges the REST, optimistic and realtime copies of a message by id. A copy whose snapshot is present and whose `embedded_post_id` is null SHALL win over a copy that still carries the id, the way redaction wins: a realtime copy (which carries the stored id) SHALL NOT revive a card that the REST read reported deleted.

#### Scenario: Deleted source post renders the deleted state
- **GIVEN** a context card with a non-null `embedded_post_snapshot` and a null `embedded_post_id`
- **WHEN** the thread renders it
- **THEN** the card shows the snapshot with the "Post ini sudah dihapus" label and tapping does not navigate

#### Scenario: A soft-deleted source post arrives as the same deleted state
- **GIVEN** the message-list response carries an embed message whose source post its author soft-deleted (so `embedded_post_id` is null, snapshot present)
- **WHEN** the thread renders it
- **THEN** the card renders the identical deleted state with no navigation AND no `single-post-read` freshness read is issued for it

#### Scenario: A realtime copy does not revive a deleted card
- **GIVEN** a message M arrived by realtime with `embedded_post_id` = P AND the REST resync then lists M with a null `embedded_post_id` and the same snapshot
- **WHEN** the thread merges the two copies
- **THEN** the merged M has a null `embedded_post_id` AND its card renders the deleted state

#### Scenario: A post deleted on this device renders deleted in an open thread
- **GIVEN** an open thread shows a live card for post P
- **WHEN** P is added to the session-deleted set
- **THEN** the card renders the deleted state with no navigation, without a REST resync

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

### Requirement: The thread shows a pending post embed above the input and the next send carries it

When `ChatThreadRoute.pendingEmbed` is non-null, the route-scoped `ChatThreadViewModel` SHALL hold it as pending state and `ChatThreadScreen` SHALL render it above the input bar (mockup frame 5 `.reply-preview`). The preview SHALL be the shared `EmbeddedPostCard` built from the pending snapshot. It SHALL NOT be tappable: the card renders no click target when given no tap callback. A close affordance (`ic_action_clear` glyph, `contentDescription` from `Res.string.cta_close`, ≥48 dp touch target) SHALL sit at its top-end corner and drop the pending embed.

**Sending.** While an embed is pending:

- the send control SHALL be enabled for blank input, which sends an embed-only message, and the 2000-code-point content limit still applies;
- the input-bar send SHALL carry `embedded_post_id` = the pending post id, plus `content` when the typed text is not blank, through the shipped `ChatFlow.send`;
- the optimistic bubble SHALL carry the pending snapshot, so it renders the context card at once.

**After the send.** A `Sent` outcome SHALL clear the pending embed. Every other outcome SHALL keep it, so the retry banner, a send after the cap dialog, or a send after a blocked banner still carries the post.

**Without an embed.** A thread opened without a pending embed, or after it was cleared or dropped, SHALL behave exactly as before: no preview, and text-bar sends carry no embedded fields.

#### Scenario: A pending embed renders as a non-tappable preview with a close control
- **GIVEN** a thread opened with a `pendingEmbed` for post P
- **WHEN** the screen renders
- **THEN** an `EmbeddedPostCard` showing P's snapshot author, content and city sits above the input bar with no click action AND a `cta_close`-described close control is present

#### Scenario: Sending with text carries the embed and clears the preview
- **GIVEN** a thread with a pending embed for post P and the input "Halo"
- **WHEN** the user sends and the send returns `Sent`
- **THEN** `ChatFlow.send` is called once with `content = "Halo"` and `embeddedPostId = P` AND the optimistic bubble carries P's snapshot AND the preview is gone afterwards

#### Scenario: Blank input with a pending embed sends an embed-only message
- **GIVEN** a thread with a pending embed for post P and blank input
- **WHEN** the screen renders and the user sends
- **THEN** the send control is enabled AND `ChatFlow.send` is called with `content = null` and `embeddedPostId = P`

#### Scenario: Closing the preview drops the embed
- **GIVEN** a thread with a pending embed for post P
- **WHEN** the user activates the close control and then sends "Halo"
- **THEN** the preview is gone AND `ChatFlow.send` is called with `content = "Halo"` and `embeddedPostId = null`

#### Scenario: A failed send keeps the pending embed
- **GIVEN** a thread with a pending embed for post P
- **WHEN** a send returns `NetworkError`, and in separate runs `Blocked` and `RateLimited`
- **THEN** the pending embed is still set and the preview still renders AND a subsequent send again carries `embeddedPostId = P`

#### Scenario: A thread without a pending embed is unchanged
- **GIVEN** a thread opened with `pendingEmbed = null`
- **WHEN** the screen renders and the user sends "Halo"
- **THEN** no preview renders AND the send carries `content = "Halo"` with no `embeddedPostId`, and the send control is disabled for blank input

