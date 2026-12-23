## MODIFIED Requirements

### Requirement: Each reply row identity opens the reply author profile

Each reply row's author-identity row (the letter avatar + display name / @handle fallback, rendered when the reply wire carries an identity per `mobile-block-from-content` D7) SHALL be a tap target that emits `onOpenProfile(reply.authorId)` — the reply wire's `author_id`, already carried for the self-block gate — routed by the host to `ProfileRoute(authorId)` on the ROOT back stack. When the reply carries no wire identity (an older-backend body → no identity row renders at all), there is no tap target (unchanged graceful absence). The affordance SHALL apply to the viewer's own replies too (the profile surface renders the self case). The reply `authorId` SHALL NOT be rendered or logged; it is used solely as the navigation argument. The tap target SHALL carry a stable test tag so the affordance is assertable. For screen readers the name line SHALL be the row's only profile target: the avatar opens the profile on touch, but SHALL expose neither a click action nor its initials.

#### Scenario: Reply identity tap opens the reply author's profile

- **GIVEN** a rendered reply with `author_id = "B"` and a wire identity (`author_username = "sinta.mhr"`)
- **WHEN** that reply's identity row is tapped
- **THEN** `onOpenProfile("B")` fires (the host pushes `ProfileRoute("B")`)

#### Scenario: No tap target without a wire identity

- **GIVEN** a rendered reply whose `author_username`/`author_display_name` are null/blank (an older-backend body)
- **WHEN** the reply card is inspected
- **THEN** no identity row renders (unchanged) AND no identity tap target exists on that reply

#### Scenario: The avatar is a touch-only target

- **GIVEN** a rendered reply with a wire identity
- **WHEN** the reply row's semantics are inspected, and then the avatar is touched
- **THEN** exactly one node of the row's identity has a click action, the name line AND the touch on the avatar fires `onOpenProfile("B")`
