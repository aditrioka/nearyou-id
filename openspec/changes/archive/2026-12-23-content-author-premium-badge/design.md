## Context

- `users.subscription_status` is `free`, `premium_active` or `premium_billing_retry` (V2). Two rules read it today:
  - the **access** rule, `isPremiumStatus()` in `subscription/PremiumStatus.kt`: `premium_active` or `premium_billing_retry`. It decides what a user may do;
  - the **badge** rule, `subscription_status = 'premium_active'` only. It decides what others see. `user-profile-read` says so explicitly, and `follow-system`, `user-blocking` (on the wire only; the block list draws no badge), `chat-conversations` and the `premium-search` username suggestions use the same rule.
- No content wire carries either. Every content query already joins the author's `users` row for the name and handle.
- The badge exists as one composable, `PremiumBadgeIcon` (`ic_premium_star`, `primary` tint, "Akun Premium").
- `account-deletion-tombstone`: a deleted author's posts stay visible as "Akun Dihapus". The tombstone update does not reset `subscription_status`.

## Goals / Non-Goals

**Goals**
- The badge shows next to the author's name wherever a post or reply shows an author, with one rule behind all of them.
- A person never has a badge on their posts and none on their profile, or the reverse.
- No extra join, subquery or index on the hot reads.

**Non-Goals**
- Tenure tiers, the coloured name and the shine animation (D7).
- Moving the five existing badge call sites onto the new fragment. They give the same answer, and one of them (`ChatRepository`) is being changed in another open PR.
- Changing chat embed snapshots (D5).

## Decisions

### D1: Use the badge rule, not the access rule

An author in billing retry keeps Premium access for the grace period but shows no badge on their profile, in follow lists or in chat. If content used the access rule, the same person would have a badge on their posts and none on the profile one tap away. So content uses the badge rule: `premium_active` only.

*Alternative*: change every surface to the access rule. That would rewrite five specs and is a separate product decision. If it is ever wanted, the content side changes in one place (D2).

### D2: One SQL fragment, false for a deleted author

```kotlin
fun premiumBadgeSql(alias: String): String =
    "($alias.subscription_status = 'premium_active' AND $alias.deleted_at IS NULL)"
```

It sits next to `effectivePrivateSql` and checks the alias the same way. Eight repositories use it, so the queries cannot disagree.

The `deleted_at` part is needed on the reads that join raw `users` (timelines, liked posts, single post): without it a post by "Akun Dihapus" could carry a Premium badge until the subscription expires. On reads that join `visible_users` it is always true and costs nothing.

The alias must be the row that supplies the author's name. In the reply list that is `au` (raw `users`), not `vu` (`visible_users`): a shadow-banned caller has no `vu` row, so their own badge would vanish and give the ban away.

The reply insert statement is a `const val`, which cannot call a function. It becomes a `val` and keeps its lint annotation.

### D3: A projected column, no new join

Each query projects the fragment from the `users` row it already joins. The two-arm queries (Nearby, Global, liked posts, single post) project it inside each arm and pass it through the outer select, the same way as `author_username`. No predicate, join, sort key or limit changes, so the plan shape should not change. This is checked, not assumed: `EXPLAIN (ANALYZE, BUFFERS)` before and after for every changed query, first page and cursor page, on 5,000 users and 200,000 posts (the size `private-profile-timeline-gate` used) with one ANALYZE before both runs. The result goes in the PR body. It is not a permanent test, because a plan comparison between two versions has nothing to compare against after the merge.

### D4: Wire shape

- `authorIsPremium` on the wires whose author fields are bare camelCase: Nearby, Following, Global, profile lists, single post, guest.
- `author_is_premium` on the wires whose author fields are snake_case: replies and search.
- The server DTO field and the repository row fields have no default value. The app-wide `Json` leaves out defaults, so a default of `false` would drop the key for every free author. Without one the key is always there, which makes "false" and "old backend" different on the wire. On the row classes it makes the compiler find a mapper that was missed.
- The client field defaults to `false`, so an older backend decodes to "no badge".

The guest feed is included. It renders the same card, and the mockup's guest frame shows the badge. Its key set is deliberately closed, so the spec's exact key list is changed on purpose. The flag is a display fact, not an identifier, but it is new to guests: they cannot open a profile, so nothing shows them it today. It also reaches a blocked person who signs out, which `docs/06` § Block User already accepts for the guest feed's other content.

### D5: Read paths (docs/12 § 2.3)

| Read path | Shows an author on | Flag |
|---|---|---|
| Nearby / Following / Global | `PostCard` | added |
| Profile own / author / liked lists | `PostCard` | added |
| Guest feed | `PostCard` | added |
| Single post, and a reply's parent post (same shape) | post-detail header | added |
| Reply list and reply `201` body | reply row | added |
| Search results | `SearchResultCard` | added |
| Search username suggestions, new-message picker, profile, follow lists, chat list and thread | already have the badge | unchanged |
| Block list | `BlockedUserRow`, no badge today; the flag is on the wire but not drawn | unchanged: it lists accounts, not content |
| Chat embed snapshot | `EmbeddedPostCard` | not added: the snapshot is a frozen copy from the moment of sharing, and a subscription is a live state. A stored flag would go stale, and the mockup's badge there would need a live read per message |
| Notifications | row text, no badge on any row today | not applicable |
| Post edit and delete responses, post create response | no author fields | not applicable |

`EmbeddedPostCard` uses the shared `PostIdentityText`, whose new parameter defaults to `false`, so it stays as it is.

**Layers (docs/12)**: backend and mobile ship together. Admin has no user-feed card and already shows the subscription status, so there is nothing to add there. No layer is deferred.

### D6: Post detail

`PostDetailRoute` gains `authorIsPremium: Boolean = false`, filled by the same mappers that fill the author's name, so the header paints with the badge at once. The default keeps older saved back stacks readable. The freshness read then overwrites it, which also covers entries without a flag (a chat embed). A missing key or a failed read keeps the payload value. No new request is made.

### D7: Look

- **Badge**: `PremiumBadgeIcon` after the name, vertically centred, 4 dp apart, as in the conversation list. 16 dp on the card, the search card and the post-detail header; 14 dp on a reply row (frame 7 draws it at the size of the reply's name line).
- **Long names**: the name takes the remaining width with `weight(1f, fill = false)` and an ellipsis. The badge, and on a reply row also the time, keep their place. This matters at large font sizes.
- **Screen readers**: the badge keeps its "Akun Premium" description. Inside a tappable card or row it is merged, so TalkBack and VoiceOver read the name, then "Akun Premium", then the handle and time. On iOS, Compose hands VoiceOver the first five text parts and drops the rest (`MAX_TEXT_COLLECT_NODES` in Compose 1.11.1 `Accessibility.ios.kt`). TalkBack has the same constant, but uses it to remember where the focus was, not for speech, so Android reads everything. The card identity has five today: initials, name, handle, `·`, age. So the initials and the `·` leave the accessibility tree on the post card and the search card, the way the reply row already hides its avatar. That leaves four on the card, and five on a search card with its text. The text below the header is a tappable element of its own, and it had six parts with an image, a distance and an edit, so the `·` between city and distance leaves too. The chat shared-post card has no badge but had seven parts, so its name, handle and age are now one part. Tests count the parts with the same rule (`voiceOverParts`), because the merged node still lists the dropped ones.
- **Name colour**: unchanged (`onSurface`). The board's tint is `pname-sapphire` / `pname-gold`, a gradient whose colour is the tenure tier and which is animated. Both belong to the tenure tiers. Drawing one fixed tint now would promise a tier that does not exist, and would differ from the profile and chat list.

`PostIdentityText` and `PostHeader` draw the same bold name line, so they share one small composable. `ReplyRow` has the time on the same line and adds the badge directly.

### D8: Chat opened from a card

`TimelineChatController.actionFor` takes the author's flag and puts it in `PostChatTarget`, and `toRoute()` uses it for `partnerIsPremium`. The post's author is the chat partner, and both sides use the badge rule. The thread's own partner read still corrects it afterwards.

### Standards conformance

Builds on the registered patterns only: route → service → repository with SQL in `:infra:supabase` (docs/11 § 3.1), DTO → display model → shared component (§ 2.6, § 2.1), ViewModel-owned state (§ 2.2), serializable nav keys with defaulted fields (§ 2.3). No deviation, so no registry amendment.

## Risks / Trade-offs

- **The flag shows others that someone's payment lapsed** (the badge goes away). The profile already shows this today, so nothing new is revealed to signed-in users.
- **Billing retry can be read off one Nearby element.** An author who hides their distance keeps that while in billing retry, so a missing `distanceM` next to `authorIsPremium = false` means "payment being retried". Nearby plus the profile already tells the same; now it takes one request. Accepted.
- **A badge can be stale on a loaded feed** until the next refresh, like the name and the content.
- **The guest feed is cached in process for 5 seconds.** A badge change shows after that. Accepted.
- **Two open PRs touch the same Nearby files and chat files.** This change waits for PR [#737](https://github.com/aditrioka/nearyou-id/pull/737) before it edits the Nearby screen, state and ViewModel, and it does not touch the chat files in PR [#738](https://github.com/aditrioka/nearyou-id/pull/738).
