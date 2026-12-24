## MODIFIED Requirements

### Requirement: PaywallRoute is a payload-carrying serializable NavKey registered for the iOS-saveable back stack

The mobile app SHALL declare a `PaywallRoute` `NavKey` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt`). It is a `@Serializable data class` carrying a single non-PII `entry: PaywallEntry` property, where `PaywallEntry` is an enum naming the gated surface that opened the paywall. The enum SHALL declare exactly these values, each wired at its call site in `appEntryProvider` (or threaded to it through the surface's hoisted `onActivatePremium`):

| Entry | Opened from |
|---|---|
| `LIKE_CAP` | the like-cap `DailyCapUpsellDialog` on the three feeds and on post-detail |
| `SEARCH_GATE` | the search `403 premium_required` gate |
| `USERNAME` | the premium-username gate (`mobile-premium-username`) |
| `IMAGE_ATTACH` | the composer's proactive image-attach gate (`mobile-image-attachment`) |
| `CHAT_CAP` | the chat 50/day cap dialog on the chat thread and the share-to-chat picker |
| `REPLY_CAP` | the reply 20/day cap dialog on post-detail |
| `POST_CAP` | the post 10/day cap dialog on the composer |
| `EDIT_GATE` | the post-edit `403 premium_required` upsell |
| `RADIUS_GATE` | the Nearby Premium-radius upsell |
| `TIMELINE_CAP` | the Free timeline read cap (`timeline-read-rate-limit`): the soft-limit banner and the hard-limit state on the three feeds |

New values SHALL be appended, never reordered or renamed: kotlinx.serialization encodes the enum by name, so a persisted iOS back stack must keep decoding. A gated surface MUST NOT open the paywall with another surface's entry (e.g. the radius upsell MUST NOT push `LIKE_CAP`).

The route MUST NOT carry any PII, token, coordinate, or user identifier. It SHALL be registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (`mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/AppNavSerialization.kt`) via an explicit `subclass(PaywallRoute::class, PaywallRoute.serializer())` entry so the back stack is saveable on Kotlin/Native (iOS), mirroring `PostDetailRoute`. `PaywallRoute` SHALL be appended to the **root** back stack (overlaying the section `NavigationBar`), the same mechanism `PostDetailRoute` / the composer FAB use — deliberately NOT a per-tab back stack.

#### Scenario: PaywallRoute survives a serialized back-stack round-trip for every entry

- **WHEN** a back stack containing `PaywallRoute(entry = e)` for EVERY `e` in `PaywallEntry.entries` is serialized via `navSavedStateConfiguration` and restored (`NavKeySerializationTest`)
- **THEN** each restored entry is a `PaywallRoute` whose `entry` equals the original `e` (the polymorphic `subclass(...)` registration makes it decode on Kotlin/Native)

#### Scenario: PaywallEntry declares exactly the wired gates

- **WHEN** inspecting the `PaywallEntry` enum
- **THEN** its values are exactly `LIKE_CAP`, `SEARCH_GATE`, `USERNAME`, `IMAGE_ATTACH`, `CHAT_CAP`, `REPLY_CAP`, `POST_CAP`, `EDIT_GATE`, `RADIUS_GATE`, `TIMELINE_CAP`, in that declaration order

#### Scenario: PaywallRoute carries only the non-PII entry-context

- **WHEN** inspecting the `PaywallRoute` declaration
- **THEN** its only property is the `PaywallEntry` enum AND it declares no `latitude`/`longitude`, no token, no user id, and no other identity payload
