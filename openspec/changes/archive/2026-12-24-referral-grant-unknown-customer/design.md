## Context

The backend sends promotional grants with one request to RevenueCat's API V1. Nothing before that request makes sure that the customer exists. Premium then turns on only through the webhook, whose handler was written against an event name that RevenueCat does not send.

## Decisions

**D1. Create the customer only after a 404.** Most recipients are already known, so the usual grant stays one request. The alternative, reading the customer before every grant, doubles the requests for no gain.

**D2. React to the status, not to code 7259.** Reading the customer is harmless when the 404 has another cause, such as a wrong entitlement id: the repeat answers 404 again and the grant is reported as failed.

**D3. Filter deleted recipients in the two queries that can reach one.** The manual grant already refuses a deleted account. A deleted invitee cannot pass the activity check, because the deletion removes the login events it counts. That leaves the reconcile query and the claim of the inviter reward.

**D4. Recognize a grant by its store.** `store = PROMOTIONAL` is what the documentation names, and the route already reads `store`. The old `GRANT` branch is removed, because nothing can send it. Other documents keep "GRANT" as the short name for this event.

## Risks / Trade-offs

- The event shape comes from RevenueCat's documentation; no real grant event has been seen yet. The check on staging after the release (task 5.1) is the proof.
- An account deleted in the short time between these queries and the request can still be registered. RevenueCat then holds a bare user id without personal data. The daily deletion worker and the referral worker run at different times, so this is accepted.
- **Not solved here: overlapping Premium periods.** Every `EXPIRATION` sets the user to Free, and nobody could have two periods until grants worked. If RevenueCat sends one `EXPIRATION` per period, which its documentation does not say, then:
  - the end of a grant sets a paying subscriber to Free until the next renewal;
  - the end of a paid plan or of a first grant cuts off a later grant;
  - each case also sends a wrong "expired" notice and starts the 72-hour countdown that makes a private profile public.

  The remedy changes when a paid subscription ends, and it has to treat refunds and revoked grants correctly. It gets its own change, designed on real events: the two staging grants end about a week after task 5.1. It must ship before real users receive grants.
