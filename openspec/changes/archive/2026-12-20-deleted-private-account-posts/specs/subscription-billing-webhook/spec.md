## MODIFIED Requirements

### Requirement: EXPIRATION schedules and re-activation clears the 72h privacy flip

On an `EXPIRATION` event for a live user whose `private_profile_opt_in = TRUE`, the backend SHALL — within the SAME transaction that downgrades `subscription_status` to `free` — set `users.privacy_flip_scheduled_at = COALESCE(users.privacy_flip_scheduled_at, NOW() + INTERVAL '72 hours')` and emit a `privacy_flip_warning` in-app notification for that user. The `COALESCE` makes scheduling idempotent: a re-delivered or subsequent `EXPIRATION` MUST NOT move an already-set deadline. There are two exceptions: a pending deletion (below), and a deadline that passed while `subscription_status` still read as premium (a `BILLING_ISSUE` that arrived after the `EXPIRATION`). Such a profile was private until this event, so the backend SHALL schedule a fresh `NOW() + INTERVAL '72 hours'`. The `privacy_flip_warning` notification SHALL carry `actor_user_id = NULL`, `target_type = NULL`, `target_id = NULL`, and `body_data` carrying the scheduled deadline as `privacy_flip_scheduled_at` (per the V10 notification catalog); its FCM push SHALL be dispatched after the transaction commits (mirroring the existing `subscription_expired` dispatch path), so a rolled-back transaction pushes nothing.

For a user whose `private_profile_opt_in = FALSE`, the backend SHALL NOT set `privacy_flip_scheduled_at` and SHALL NOT emit a `privacy_flip_warning` notification — the `subscription_status` downgrade to `free` and the `subscription_expired` notification are unchanged for all users.

For a deleted account (`deleted_at IS NOT NULL`) the backend SHALL NOT set `privacy_flip_scheduled_at` and SHALL NOT emit a `privacy_flip_warning`: the deletion has already recorded whether its posts stay private (`account-hard-delete-worker`).

While the account has a pending deletion request, the backend SHALL extend the window it just scheduled (`account-deletion` § "A pending deletion keeps a private profile private") and SHALL NOT emit a `privacy_flip_warning`, because the profile does not become public on that date. The `subscription_expired` notification is unchanged.

On an `INITIAL_PURCHASE` or `RENEWAL` (Premium re-activation) event, the backend SHALL clear `users.privacy_flip_scheduled_at = NULL` within the SAME transaction that sets `subscription_status = 'premium_active'`. The clear is unconditional and idempotent, so re-subscribing within the 72h window cancels a pending flip and a re-activation with no pending flip leaves the column `NULL`.

The acting hourly worker that performs the flip once the deadline elapses is specified separately by the `privacy-flip-worker` capability; this requirement covers only the scheduling (on downgrade) and clearing (on re-activation) performed by the webhook handler.

#### Scenario: Expiration schedules a 72h flip for a private user
- **WHEN** an authenticated `EXPIRATION` event is processed for a live user without a pending deletion request, with `private_profile_opt_in = TRUE` and `privacy_flip_scheduled_at IS NULL`
- **THEN** that user's `subscription_status` becomes `free` AND `users.privacy_flip_scheduled_at` is set to `NOW() + INTERVAL '72 hours'` AND a `privacy_flip_warning` notification with `body_data.privacy_flip_scheduled_at` set is written AND the `subscription_expired` notification AND `expiration` `subscription_events` row are still recorded

#### Scenario: Expiration does not schedule a flip for a public user
- **WHEN** an authenticated `EXPIRATION` event is processed for a user with `private_profile_opt_in = FALSE`
- **THEN** that user's `subscription_status` becomes `free` AND `users.privacy_flip_scheduled_at` remains `NULL` AND no `privacy_flip_warning` notification is written AND the `subscription_expired` notification is still written

#### Scenario: A re-delivered expiration does not move an already-set deadline
- **WHEN** an authenticated `EXPIRATION` event is processed for a private user without a pending deletion request whose `subscription_status` is already `free` and who has a non-NULL `privacy_flip_scheduled_at` from a prior expiration (e.g. a second EXPIRATION redelivery carrying a distinct `revenuecat_event_id`)
- **THEN** `users.privacy_flip_scheduled_at` retains its existing earlier value (the `COALESCE` keeps the first-set deadline; the deadline is never pushed later)

#### Scenario: A deadline that passed while the account read as premium starts again
- **WHEN** an authenticated `EXPIRATION` event is processed for a live private user whose `subscription_status` is `premium_billing_retry` and whose `privacy_flip_scheduled_at` is in the past
- **THEN** `subscription_status` becomes `free` AND `users.privacy_flip_scheduled_at` is `NOW() + INTERVAL '72 hours'` AND one `privacy_flip_warning` carries that deadline; with a pending deletion the window is extended instead and no warning is written

#### Scenario: Re-activation clears a pending privacy flip
- **WHEN** an authenticated `INITIAL_PURCHASE` or `RENEWAL` event is processed for a user who has a non-NULL `privacy_flip_scheduled_at` (re-subscribed inside the 72h window)
- **THEN** that user's `subscription_status` becomes `premium_active` AND `users.privacy_flip_scheduled_at` becomes `NULL`

#### Scenario: Re-activation with no pending flip leaves the column NULL
- **WHEN** an authenticated `RENEWAL` event is processed for a user whose `privacy_flip_scheduled_at` is already `NULL`
- **THEN** that user's `subscription_status` becomes `premium_active` AND `users.privacy_flip_scheduled_at` remains `NULL` (the clear is idempotent)

#### Scenario: Cancellation neither schedules nor clears a privacy flip
- **WHEN** an authenticated `CANCELLATION` event is processed for a user (whose `subscription_status` stays `premium_active`)
- **THEN** `users.privacy_flip_scheduled_at` is left unchanged — only an `EXPIRATION` schedules and only an `INITIAL_PURCHASE`/`RENEWAL` clears; a cancellation touches the column in neither direction (a private user keeps any pending deadline, a user with none stays NULL)

#### Scenario: Expiration for a deleted account schedules nothing
- **WHEN** an authenticated `EXPIRATION` event is processed for a deleted account with `private_profile_opt_in = TRUE`
- **THEN** `subscription_status` becomes `free` AND `private_profile_opt_in` stays `TRUE` AND `privacy_flip_scheduled_at` stays `NULL` AND no `privacy_flip_warning` is written

#### Scenario: Expiration while a deletion is pending
- **WHEN** an authenticated `EXPIRATION` event is processed for a private account with a pending deletion request
- **THEN** `privacy_flip_scheduled_at` is 30 days after that request's `scheduled_hard_delete_at` AND no `privacy_flip_warning` is written AND the `subscription_expired` notification is still written
