## 1. Grant client

- [x] 1.1 On a 404, create the customer and repeat the grant once; a failed creation is logged. Tests for the success, the repeated 404, a customer that cannot be created, and no creation after another error; the first three seen failing before the fix.

## 2. Webhook

- [x] 2.1 `NON_RENEWING_PURCHASE` from the `PROMOTIONAL` store is a grant; the same type from another store is ignored. A route test uses the documented fields.

## 3. Deleted accounts

- [x] 3.1 `fetchUndispatchedGrants` leaves out deleted recipients, with a test on the worker.
- [x] 3.2 `claimInviterReward` refuses a deleted inviter, with a test on the worker.

## 4. Docs and verification

- [x] 4.1 `docs/01`, `docs/08`, `docs/10`.
- [x] 4.2 Local gate per `docs/13` § 5 on fresh containers.
- [x] 4.3 `openspec validate referral-grant-unknown-customer --strict`.

## 5. After the release

- [ ] 5.1 Repeat the two manual grants on staging and check that both accounts become Premium. RevenueCat sends grants as production events; the staging webhook accepts production and sandbox events (dashboard, 2026-10-02).
- [ ] 5.2 When those grants end, record which events arrive. This is the input for the change on overlapping Premium periods.
