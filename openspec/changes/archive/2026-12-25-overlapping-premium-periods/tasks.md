## 1. RevenueCat read

- [x] 1.1 `:infra:revenuecat-api`: read the state of an entitlement, with a 10-second limit. Tests: active, no end date, grace period, ended, missing entitlement, refused, unreadable, too late, no key.
- [x] 1.2 `VendorClientCompressedAnswerTest`: a case for the read.

## 2. Expiration rule

- [x] 2.1 `SubscriptionService`: decide an `EXPIRATION` by the answer, before the transaction; wire the port in `Application.kt`.
- [x] 2.2 Tests through the webhook route and the real client with answers as RevenueCat sends them: paid plan ends during a grant, grant ends during a paid plan, first of two grants, both ended, refund during a grant, refunded and revoked last period, no usable answer and its retry, an answer that still shows the ended period, an event without a purchase moment, another event recorded while RevenueCat is asked, a repeated delivery, an account that was set to Free by mistake, no key. Those that describe new behaviour seen failing before the fix.

## 3. Docs and verification

- [x] 3.1 `docs/01`, `docs/02`, `docs/04`, `docs/05`, `docs/08`, `docs/10`.
- [x] 3.2 Local run of the server with a stand-in for RevenueCat: the staging case from the proposal, before and after.
- [x] 3.3 Local gate per `docs/13` § 5 on fresh containers.
- [x] 3.4 `openspec validate overlapping-premium-periods --strict`. At archive: the Purpose of `subscription-billing-webhook` says when an `EXPIRATION` ends Premium.

## 4. After the release

- [ ] 4.1 Read staging on 1 January 2027 (first of two grants ends: the account must stay Premium) and 8 January (second one ends: Free).
