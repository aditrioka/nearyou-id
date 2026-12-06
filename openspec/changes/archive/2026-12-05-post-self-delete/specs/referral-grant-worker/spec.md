## MODIFIED Requirements

### Requirement: Activity gate evaluates the durable legs

A not-yet-expired `pending_activity` ticket SHALL pass the activity gate when ALL implemented legs hold: the invitee has authored at least 2 posts within `[ticket.created_at, NOW()]` (counted from the invitee's own authored `posts` — an engagement signal, not a visibility-sensitive read — and only posts with `deleted_at IS NULL`: a post the invitee deleted, for example through `post-deletion`, does not count, so post-then-delete throwaways cannot clear the leg), AND the inviter is in good standing — **neither hard-banned/suspended (`users.is_banned = FALSE`) nor shadow-banned (`users.is_shadow_banned = FALSE`)**, per docs/01 §233 ("inviter ban — shadow or hard — voids all pending tickets"). A ticket that has not yet reached the 2-post threshold SHALL remain `pending_activity` (re-evaluated on the next daily run until it passes or expires). A ticket whose inviter is banned by **either** flag SHALL be voided — set to the distinct terminal `status = 'voided'` (added by V33; separate from a TTL `'expired'` so analytics can tell a banned-inviter void from a 14-day lapse) with no grant. (This requirement specifies the **posts + inviter-standing** legs only; the *Activity gate evaluates the login-history legs* requirement adds the engagement login-days / app-sessions legs and the device-fingerprint anti-collision voids, and states the authoritative full-gate pass condition that a granted ticket must satisfy.)

#### Scenario: Invitee with two posts and an in-good-standing inviter passes
- **WHEN** the worker evaluates a non-expired ticket whose invitee has authored ≥ 2 posts since the ticket was created AND whose inviter is neither hard-banned nor shadow-banned
- **THEN** the ticket passes the activity gate and proceeds to the grant flow

#### Scenario: Invitee below the post threshold stays pending
- **WHEN** the worker evaluates a non-expired ticket whose invitee has authored fewer than 2 posts since ticket creation
- **THEN** the ticket's `status` remains `'pending_activity'` AND no grant is dispatched (it is re-evaluated on the next run)

#### Scenario: A deleted post does not count toward the post threshold
- **WHEN** the worker evaluates a non-expired ticket whose invitee authored 2 posts since ticket creation and then deleted one of them
- **THEN** the ticket's `status` remains `'pending_activity'` AND no grant is dispatched

#### Scenario: A hard-banned or shadow-banned inviter voids the ticket
- **WHEN** the worker evaluates a ticket whose inviter now has `is_banned = TRUE` OR `is_shadow_banned = TRUE`
- **THEN** the ticket's `status` becomes `'voided'` (the distinct terminal status, not a TTL `'expired'`) AND no grant is dispatched
