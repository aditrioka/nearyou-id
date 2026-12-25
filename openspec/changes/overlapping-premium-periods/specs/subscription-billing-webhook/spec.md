## MODIFIED Requirements

### Requirement: Expiration events downgrade the user to Free

An `EXPIRATION` event reports the end of one Premium period, and a user can have several at once (a paid plan and a promotional grant, or two grants). On an `EXPIRATION` the backend SHALL ask RevenueCat for the customer (`GET /v1/subscribers/{app_user_id}`) and decide by the `premium` entitlement in the answer. It SHALL ask before it opens the database transaction, and only for this event type.

- **The entitlement has ended.** The backend SHALL set `users.subscription_status = 'free'`, write a `subscription_expired` notification for the user and record an `expiration` event. This holds **regardless of the event's `expiration_reason`** (a `BILLING_ERROR` lapse, a voluntary lapse, a refund and a revoked grant alike); the reason MUST NOT gate the downgrade and is NOT persisted (`subscription_events` carries no reason column per `docs/05`).
- **The entitlement is still active through another period.** The backend SHALL record the `expiration` event, set `users.subscription_status = 'premium_active'` and clear `users.privacy_flip_scheduled_at`, in one transaction. It MUST NOT write a `subscription_expired` or a `privacy_flip_warning` notification.
- **There is no usable answer**: the request fails, is refused, takes longer than 10 seconds or cannot be read, or the answer is older than the event. It is older when it still shows the period that the event reports as ended (same purchase moment, to the second), when it shows an active entitlement and the event has no purchase moment to compare, or when another event of the same user, other than a `CANCELLATION`, was recorded after the question was sent. The backend MUST NOT write anything. It SHALL log an error without the user's id and answer the webhook with a `5xx` status, so that RevenueCat sends the event again. This also applies to an event that is already recorded and to one for an unknown user: they get their `200` once RevenueCat answers. If every delivery fails, the account keeps its status; no later event corrects it.

The entitlement is active when it has no end date, or when its end date or the end of its grace period is later than the time of the answer. An answer without a `premium` entitlement means that it has ended.

When no RevenueCat API key is configured, the backend SHALL treat every `EXPIRATION` as the end of Premium. Such an environment cannot make promotional grants either. It SHALL log a warning.

Idempotency follows the event-ingestion contract: a re-delivered `EXPIRATION` whose `revenuecat_event_id` is already recorded changes nothing, whatever the answer is.

#### Scenario: Expiration downgrades to Free and notifies
- **WHEN** an authenticated `EXPIRATION` event is processed for a `premium_billing_retry` user AND RevenueCat answers that the `premium` entitlement has ended
- **THEN** that user's `subscription_status` becomes `free` AND a `subscription_expired` notification is written AND an `expiration` `subscription_events` row is recorded

#### Scenario: A paid plan ends while a grant is active
- **GIVEN** a private user with a paid plan and a promotional grant that ends later
- **WHEN** the `EXPIRATION` of the paid plan is processed
- **THEN** `subscription_status` is `premium_active` AND one `expiration` `subscription_events` row is recorded AND `privacy_flip_scheduled_at` is `NULL` AND no `subscription_expired` and no `privacy_flip_warning` notification is written

#### Scenario: A grant ends while a paid plan is active
- **WHEN** the `EXPIRATION` of a promotional grant is processed for a user whose paid plan is still active
- **THEN** `subscription_status` is `premium_active` AND one `expiration` row is recorded AND no notification is written

#### Scenario: The first of two grants ends
- **WHEN** the `EXPIRATION` of the first grant is processed while the second grant is active
- **THEN** `subscription_status` is `premium_active` AND one `expiration` row is recorded AND no notification is written

#### Scenario: Both periods have ended
- **WHEN** the `EXPIRATION` of the last active period is processed
- **THEN** `subscription_status` becomes `free` AND that event writes one `subscription_expired` notification

#### Scenario: A refund during a grant keeps the grant
- **WHEN** a paid plan is refunded, its `EXPIRATION` arrives, and a promotional grant is still active
- **THEN** `subscription_status` is `premium_active` AND no notification is written

#### Scenario: A refunded or revoked period does not keep Premium alive
- **GIVEN** a user whose only remaining period was refunded or revoked before its original end date
- **WHEN** its `EXPIRATION` is processed
- **THEN** `subscription_status` becomes `free`, although `subscription_events` holds a row of that period with a later `entitlement_end`

#### Scenario: RevenueCat gives no usable answer
- **WHEN** an `EXPIRATION` is delivered AND RevenueCat refuses the request, does not answer in time or answers with something unreadable
- **THEN** the response status is `5xx` AND no `subscription_events` row, no status change and no notification is written AND an error is logged
- **AND WHEN** the same event is delivered again and RevenueCat answers
- **THEN** it is processed as a first delivery

#### Scenario: The answer still shows the ended period as active
- **WHEN** an `EXPIRATION` is delivered AND the answer shows the entitlement as active through the period with the same purchase moment as the event
- **THEN** the response status is `5xx` AND nothing is written

#### Scenario: Another event is recorded while RevenueCat is asked
- **WHEN** an `EXPIRATION` is delivered AND another event of the same user that is not a `CANCELLATION` is recorded between the question to RevenueCat and the write
- **THEN** the response status is `5xx` AND the `EXPIRATION` changes nothing AND the next delivery is decided by a new answer

#### Scenario: The cancellation of a refund arrives together with the expiration
- **WHEN** a `CANCELLATION` of the same user is recorded while RevenueCat is asked about the `EXPIRATION`
- **THEN** the `EXPIRATION` is processed normally

#### Scenario: A repeated expiration while Premium stays on
- **WHEN** an `EXPIRATION` that is already recorded is delivered again AND RevenueCat answers
- **THEN** the response status is `200` indicating a duplicate AND there is still one `expiration` row AND the status is unchanged

#### Scenario: No API key is configured
- **WHEN** an `EXPIRATION` event is processed in an environment without a RevenueCat API key
- **THEN** `subscription_status` becomes `free` AND a `subscription_expired` notification is written

### Requirement: EXPIRATION schedules and re-activation clears the 72h privacy flip

This requirement applies to an `EXPIRATION` event that ends Premium. One that leaves Premium active through another period SHALL schedule nothing and clear a pending flip (§ "Expiration events downgrade the user to Free").

On such an `EXPIRATION` event for a live user whose `private_profile_opt_in = TRUE`, the backend SHALL — within the SAME transaction that downgrades `subscription_status` to `free` — set `users.privacy_flip_scheduled_at = COALESCE(users.privacy_flip_scheduled_at, NOW() + INTERVAL '72 hours')` and emit a `privacy_flip_warning` in-app notification for that user. The `COALESCE` makes scheduling idempotent: a re-delivered or subsequent `EXPIRATION` MUST NOT move an already-set deadline. There are two exceptions: a pending deletion (below), and a deadline that passed while `subscription_status` still read as premium (a `BILLING_ISSUE` that arrived after the `EXPIRATION`). Such a profile was private until this event, so the backend SHALL schedule a fresh `NOW() + INTERVAL '72 hours'`. The `privacy_flip_warning` notification SHALL carry `actor_user_id = NULL`, `target_type = NULL`, `target_id = NULL`, and `body_data` carrying the scheduled deadline as `privacy_flip_scheduled_at` (per the V10 notification catalog); its FCM push SHALL be dispatched after the transaction commits (mirroring the existing `subscription_expired` dispatch path), so a rolled-back transaction pushes nothing.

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
- **THEN** `users.privacy_flip_scheduled_at` is left unchanged — only an `EXPIRATION` that ends Premium schedules, and only an event that leaves Premium active clears; a cancellation touches the column in neither direction (a private user keeps any pending deadline, a user with none stays NULL)

#### Scenario: Expiration for a deleted account schedules nothing
- **WHEN** an authenticated `EXPIRATION` event is processed for a deleted account with `private_profile_opt_in = TRUE`
- **THEN** `subscription_status` becomes `free` AND `private_profile_opt_in` stays `TRUE` AND `privacy_flip_scheduled_at` stays `NULL` AND no `privacy_flip_warning` is written

#### Scenario: Expiration while a deletion is pending
- **WHEN** an authenticated `EXPIRATION` event is processed for a private account with a pending deletion request
- **THEN** `privacy_flip_scheduled_at` is 30 days after that request's `scheduled_hard_delete_at` AND no `privacy_flip_warning` is written AND the `subscription_expired` notification is still written
