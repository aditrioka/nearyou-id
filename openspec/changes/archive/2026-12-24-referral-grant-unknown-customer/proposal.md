## Why

A promotional Premium grant (referral reward or manual grant) cannot reach the user. Two defects stand in the way. The first was seen on staging on 2026-12-24, once a valid API V1 key was in place; the second was found in RevenueCat's documentation while fixing the first.

1. **RevenueCat refuses the grant for an account it does not know yet.** It learns about a user only when the app's SDK registers them at sign-in, and answers a grant to anyone else with `404` (code 7259, "The subscriber was not found."). Two manual grants to two test accounts failed this way. Affected are accounts whose SDK registration never succeeded, and every account that only uses the iPhone app, which has no RevenueCat key yet.
2. **The backend ignores the confirmation of a grant that succeeds.** It waits for a webhook event named `GRANT`, and RevenueCat has no such event. Its documentation says that a granted entitlement arrives as a production `NON_RENEWING_PURCHASE` with store and period type `PROMOTIONAL`. The handler would log it as unknown, and the user would stay on Free.

## What Changes

- **The grant client creates the missing customer.** On a 404 it calls RevenueCat's "Get or Create Customer" (`GET /v1/subscribers/{app_user_id}`) and repeats the grant once. The referral worker and the admin manual grant share this client.
- **The webhook recognizes a promotional grant** as RevenueCat sends it. A one-time purchase from a real store stays ignored; the app sells none.
- **A deleted account is not registered with RevenueCat by a grant.** Creating missing customers opened two paths to that: the daily retry of a failed grant, and the reward for an inviter who deleted their account before the 5th referral passed. Both leave deleted accounts out.
- **Docs.** `docs/01` and `docs/08`: the event name. `docs/10`: the staging key is now the API V1 key (Secret Manager version 2).

## Capabilities

### Modified Capabilities

- `referral-grant-worker`: how the grant client handles an unknown recipient, and that no grant is sent for a deleted account.
- `subscription-billing-webhook`: which RevenueCat event is a grant.

## Impact

- **Backend**: `RevenueCatPromotionalGranter` (`:infra:revenuecat-api`), `ReferralGrantRepository` (`fetchUndispatchedGrants`, `claimInviterReward`) and `SubscriptionService`.
- **Admin and mobile**: none. The manual-grant page keeps its messages; no route, status code or wire format changes (`docs/12`).
- **Schema**: none. `subscription_events.event_type` keeps the value `grant`.
