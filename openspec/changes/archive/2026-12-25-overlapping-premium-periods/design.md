## Context

`subscription_events` cannot answer "is another period still active": it stores no transaction id and no reason, a revoked grant keeps its original end date, and a refund is not marked. RevenueCat knows, and `:infra:revenuecat-api` already reads the same endpoint (`GET /v1/subscribers/{app_user_id}`) when a grant answers 404.

What staging showed on 2026-12-25 (test accounts):

| Case | Webhooks | RevenueCat's customer answer |
|---|---|---|
| Paid plan ends, grant still active | `EXPIRATION` of the paid product | `premium` active until the end of the grant, product `rc_promo_premium_custom` |
| The grant is then revoked | `CANCELLATION` and `EXPIRATION` in the same second, store `PROMOTIONAL` | `premium` ended at the moment of the revoke (read 55 seconds later) |
| Two grants for one account | one `NON_RENEWING_PURCHASE` each | RevenueCat keeps two separate grants |

## Goals / Non-Goals

**Goals:** Premium ends when the entitlement ends, not when one of its periods ends. No migration.

**Non-Goals:**
- An account whose Premium ends without any `EXPIRATION`. Whether a grant that runs out by itself sends one is visible on staging from 31 December 2026. If it does not, the account stays Premium, as today, and a daily check becomes its own change.
- `subscription_events` rows of ended or revoked periods, and the end date of a later grant that is computed from them.

## Decisions

**D1. Ask RevenueCat, do not compute.** The alternative, looking for event rows with a later end, keeps Premium alive after a refund or a revoke, because those rows keep their old end. Closing that needs a migration and our own refund and revoke rules. RevenueCat's guidance for webhooks is also to read the customer after an event.

**D2. Ask before the transaction.** The request takes up to 10 seconds in the worst case; a database connection and a row lock must not wait for it. Only `EXPIRATION` asks.

**D3. No usable answer fails the webhook.** A refused, late or unreadable answer throws, nothing is written, and the route answers 500 like for every other failure. RevenueCat repeats a failed delivery five times within about 80 minutes. If all fail, the account keeps its status, and the log has one `event=revenuecat_premium_unconfirmed` error per try. Setting Free on a guess is the worse error: it can make a private profile public.

**D4. An answer that still shows the ended period is not usable.** RevenueCat sends the event and updates the customer itself, so the two could be read in the wrong order. The answer names the period behind the entitlement by its purchase date, and the event has the same moment in `purchased_at_ms`. When both are equal to the second (RevenueCat cuts its dates to seconds), the answer is older than the event, and D3 applies. An event without `purchased_at_ms` cannot be compared, so D3 applies too when the entitlement is active.

**D5. Still active means `premium_active` and a cleared countdown.** This is what a `RENEWAL` does. It also repairs an account that an earlier `EXPIRATION` set to Free by mistake. A paid plan in its grace period also counts as active; if a grant ends during it, the account leaves `premium_billing_retry` early. Access is the same in both states, and the next event of the paid plan sets the right one.

**D6. RevenueCat's clock decides.** "Active" compares the end dates with `request_date_ms` of the same answer. An entitlement without an end date never ends.

**D7. An answer is good only while no other event changes the account.** The user's `subscription_events` rows are counted before the question and again under the row lock of the write. If another row was added meanwhile, D3 applies. Without this, two periods that end together can leave the account Premium for good (the first answer says "active through the second"), and a purchase can be undone. `CANCELLATION` rows do not count: a refund and a revoke send one in the same second, and it changes no status.

**Layers (`docs/12`)**: backend only. Admin and mobile read `subscription_status`, whose values do not change.

**Standards conformance (`docs/11`)**: backend layering § 3.1 (the service owns the rule, the vendor call stays behind the `:infra:revenuecat-api` port), § 3.2 (no network call inside a transaction), § 3.3 (`Accept-Encoding: identity`, a case in `VendorClientCompressedAnswerTest`, parse errors logged by class name). No new pattern.

## Risks / Trade-offs

- [RevenueCat is down for longer than 80 minutes, or refuses the API key] → every account whose plan ends in that time stays Premium until someone reads the error log, and no later event ends it. This is the price of D3. A refused key shows as `reason=status=401` on the first event; `docs/10` says so at the key. Accepted; a daily check would close it.
- [Two grants made in the same second] → when the first ends, D4 cannot tell the second one from an old answer. Every delivery fails, the `expiration` row is missing, and the account correctly stays Premium. Accepted.
- [The event is for a user the backend does not know, and RevenueCat does not answer] → 500 instead of 200 until it answers.
- [A repeated delivery of an event that is already recorded fails when RevenueCat does not answer] → nothing is written, and the next try answers `duplicate`.
- [An expired subscription moved to another account before its `EXPIRATION` arrives (#770)] → the account that the event names is asked, and it has no active entitlement, so the outcome is the same as today. If the event names the new owner and that account has Premium of its own, it now keeps it.
- [A grant ends during the grace period of a paid plan] → if RevenueCat's entitlement then still names the grant, the answer is "ended" and the account becomes Free during the grace period, as today. Not seen on staging.
- [Two periods end at the same moment] → D7 sends one of the two events through a second delivery, and each writes its own `subscription_expired` notice, as today.
- [Not proven on staging] → a refund, and an answer in the same second as the webhook. The refund is tested with the documented behaviour (access ends at once), the second is what D4 covers. The answers above were read with the app's SDK key; the server uses its secret key on the same endpoint.

## Migration Plan

No migration and no setting. After the deploy, staging proves the rule by itself: the first of two grants of one test account ends on 1 January 2027, the second on 8 January. Rollback is a revert.
