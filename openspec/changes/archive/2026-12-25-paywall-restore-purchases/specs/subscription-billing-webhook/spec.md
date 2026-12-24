## ADDED Requirements

### Requirement: Following a subscription that moves between accounts is deferred

The backend SHALL NOT change any `subscription_status` because of a RevenueCat `TRANSFER` event until the operator has chosen what a transfer means.

RevenueCat can move a store subscription from one NearYouID account to another, on a restore or on a purchase, and reports that with a `TRANSFER` event. Whether an active subscription can move at all is a setting of the RevenueCat project ("Transferring purchases seen on multiple App User IDs"). The event carries no `app_user_id`, so the route refuses it as malformed (`400`) and RevenueCat delivers it again a few times.

Blocker category (`docs/12-Integration-Contracts.md` § 3): (c) product decision pending with the operator, tracked in #770. Once it is decided, one of these SHALL hold before the first purchase through a real store:

- the setting keeps an active subscription with its account, and the backend acknowledges `TRANSFER` (`200`, only expired subscriptions still move) without a change; or
- the backend acts on `TRANSFER`: the receiving account becomes Premium only when its entitlement is active, the other one becomes Free, and both changes are in the `subscription_events` ledger.

#### Scenario: A transfer changes nothing yet

- **GIVEN** user A with `subscription_status = 'premium_active'` and user B with `free`
- **WHEN** an authenticated `TRANSFER` event with `transferred_from` = [A] and `transferred_to` = [B] is delivered
- **THEN** the response is `400` AND A stays `premium_active` AND B stays `free` AND no `subscription_events` row is written
