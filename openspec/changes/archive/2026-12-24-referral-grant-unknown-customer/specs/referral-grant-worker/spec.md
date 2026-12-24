## MODIFIED Requirements

### Requirement: Inviter reward fires exactly once at the 5th successful referral

After a ticket is set to `granted`, the worker SHALL count that inviter's `granted` tickets (served by the existing `referral_tickets_inviter_status_idx`). When that count equals exactly 5 AND `users.inviter_reward_claimed_at IS NULL`, the worker SHALL insert a `granted_entitlements` row (`grant_role = 'inviter'`, recipient = the inviter, tied to this 5th ticket), set `users.inviter_reward_claimed_at = NOW()`, and dispatch the inviter's 1-week promotional grant. Successful referrals 1–4 SHALL grant the inviter nothing; successful referrals 6 and beyond SHALL grant the inviter nothing (only the respective invitee is rewarded).

An inviter whose account has been deleted SHALL NOT receive the reward: the worker writes no inviter grant, leaves `inviter_reward_claimed_at` unchanged and sends nothing to RevenueCat for them. The invitee's own grant is unaffected.

#### Scenario: The 5th successful referral grants the inviter once
- **WHEN** the worker grants a ticket that makes the inviter's `granted` ticket count reach exactly 5 AND `inviter_reward_claimed_at IS NULL`
- **THEN** a `granted_entitlements` row with `grant_role = 'inviter'` for the inviter exists AND `users.inviter_reward_claimed_at` is set AND a RevenueCat promotional grant for the inviter is dispatched

#### Scenario: Referrals one through four grant the inviter nothing
- **WHEN** the worker grants a ticket that makes the inviter's `granted` count 1, 2, 3, or 4
- **THEN** no inviter `granted_entitlements` row is written AND `users.inviter_reward_claimed_at` stays `NULL`

#### Scenario: The sixth and later successful referrals reward only the invitee
- **WHEN** the worker grants a ticket for an inviter whose `inviter_reward_claimed_at` is already set (6th successful referral or later)
- **THEN** the invitee is granted as normal AND no second inviter grant is written

#### Scenario: A deleted inviter gets no reward
- **GIVEN** an inviter with `deleted_at` set and four `granted` tickets
- **WHEN** the worker grants the 5th ticket
- **THEN** the invitee's grant is written and dispatched AND no inviter grant is written or dispatched AND `users.inviter_reward_claimed_at` stays `NULL`

### Requirement: Grant dispatch goes through the :infra:revenuecat client and fails soft

The worker SHALL dispatch promotional-entitlement grants via a client in `:infra:revenuecat-api` (no RevenueCat vendor type imported in `:backend:ktor`); the RevenueCat secret API key SHALL be read only through the bare-slot `secrets.resolve("revenuecat-secret-api-key")` (the deploy binds the env-namespaced slot; never `resolve(secretKey(...))`). When the API key is unset (an un-provisioned environment), the client SHALL fail soft — the worker still writes the `granted_entitlements` ledger and flips the ticket to `granted`, logs the un-dispatched grant, and does not throw (the `NoOpImageModerator` precedent). On a successful dispatch the worker SHALL stamp `granted_entitlements.revenuecat_dispatched_at = NOW()`; a per-run reconcile pass SHALL re-dispatch grants still `revenuecat_dispatched_at IS NULL` (a prior run's dispatch failed after the ledger row committed), bounded per run and idempotent via RevenueCat + `dedup_key`, so a transient RevenueCat failure never silently loses an earned grant. The reconcile pass SHALL leave out a grant whose recipient account has been deleted. The worker SHALL NOT write `users.subscription_status`; that column is applied by the `subscription-billing-webhook` capability's `GRANT` handler when RevenueCat echoes the grant.

RevenueCat knows a user only once the app's SDK has registered them, and answers a promotional grant to anyone else with 404. On a 404 the client SHALL call RevenueCat's "Get or Create Customer" (`GET /v1/subscribers/{app_user_id}`) and, when that succeeds, repeat the grant exactly once. It SHALL NOT repeat the grant when the customer could not be created. Any other outcome is unchanged: a grant that still fails is reported as failed, and the client never throws. This holds for the worker and for the admin manual grant, which share the client.

#### Scenario: Grant is dispatched through the infra client
- **WHEN** a grant is effected with a configured RevenueCat API key
- **THEN** the promotional-entitlement grant is sent through the `:infra:revenuecat-api` client (no vendor type appears in `:backend:ktor`) AND the key was read via the bare-slot `secrets.resolve("revenuecat-secret-api-key")`

#### Scenario: Unset API key fails soft to ledger-only
- **WHEN** a grant is effected in an environment where the RevenueCat API key is unset
- **THEN** the `granted_entitlements` row is still written AND the ticket is still set to `granted` AND the worker logs the un-dispatched grant AND does not throw

#### Scenario: The worker does not write subscription_status
- **WHEN** the worker effects any grant
- **THEN** it does not modify `users.subscription_status` (that transition is owned by the webhook `GRANT` handler on RevenueCat's echo)

#### Scenario: A failed dispatch is retried by the reconcile pass
- **WHEN** a grant's `granted_entitlements` row is committed but its RevenueCat dispatch failed (`revenuecat_dispatched_at IS NULL`)
- **THEN** a later worker run's reconcile pass re-dispatches it AND, on success, stamps `revenuecat_dispatched_at` so it is not retried again

#### Scenario: A recipient RevenueCat does not know is created, and the grant is repeated once
- **GIVEN** a recipient the app's SDK has never registered with RevenueCat
- **WHEN** the client sends the promotional grant and RevenueCat answers 404
- **THEN** the client reads `GET /v1/subscribers/{app_user_id}`, repeats the grant once with the same `end_time_ms`, AND reports it as dispatched when the repeat succeeds

#### Scenario: The grant is repeated at most once
- **WHEN** the repeated grant also answers 404, or the customer cannot be created
- **THEN** the client reports the grant as failed AND sends no further grant request

#### Scenario: A deleted recipient is not registered again
- **GIVEN** a `granted_entitlements` row with `revenuecat_dispatched_at IS NULL` whose recipient has `deleted_at` set
- **WHEN** the reconcile pass runs
- **THEN** no request for that recipient is sent to RevenueCat
