## Why

A user can have two Premium periods at once: a paid plan and a promotional grant, or two grants. RevenueCat sends one `EXPIRATION` when each period ends, and the backend ends Premium on every `EXPIRATION`, whatever else is still active. The user then loses Premium they paid for or were given, gets a wrong "Premium expired" notice, and a private profile becomes public after 72 hours.

This was reproduced on staging on 2026-12-25: a paid plan ended at 10:08 WIB while a grant ran until 1 January 2027, and the account became Free at once. RevenueCat itself still reported the entitlement as active. The defect became reachable when grants started to work (`referral-grant-unknown-customer`), and it must be fixed before real users receive grants.

## What Changes

- **On an `EXPIRATION` the backend first asks RevenueCat whether the `premium` entitlement is still active**, before it opens the database transaction.
  - Ended: as today. Free, the "expired" notice, and the 72-hour countdown for a private profile.
  - Still active through another period: only the event row is recorded. The account is `premium_active`, a pending countdown is cleared, and there is no notice.
  - No usable answer: nothing is written and the webhook fails, so RevenueCat sends the event again. The account does not become Free on a guess.
- **No key configured** (local, tests): as today. An environment without the key cannot make grants either.
- **Docs.** `docs/01`, `docs/02`, `docs/08`: when an `EXPIRATION` ends Premium. `docs/04`, `docs/10`: what the client and its API key are now also for. `docs/05`: the webhook section said that the route does not exist yet.

## Capabilities

### Modified Capabilities

- `subscription-billing-webhook`: when an `EXPIRATION` ends Premium, and what happens when it does not.

## Impact

- **Backend**: `SubscriptionService` and its wiring; `:infra:revenuecat-api` gets the read next to the grant.
- **Admin and mobile**: none. No route, wire field or status value changes (`docs/12`).
- **Schema**: none.
