## MODIFIED Requirements

### Requirement: A confirmed purchase publishes an account-scoped purchaseConfirmed signal

`PremiumEntitlementSession` SHALL also expose `sessionKey()`: the signed-in user id plus a count of ended sessions, or null when signed out. A sign-out followed by a sign-in, even into the same account, yields a new key; per-session caches (the ad-eligibility latch) key on it.

`PremiumEntitlementSession` SHALL expose `purchaseConfirmed: StateFlow<Boolean>`. It is `false` initially, set to `true` by `onPurchaseConfirmed()` (invoked by the paywall on a confirmed entitlement, after a purchase or a restore, per `mobile-paywall`), and reset to `false` by `syncIdentity()` whenever the resolved signed-in id differs from the id it last bound (sign-out, account switch). The signal SHALL be modelled as state, not an event stream (docs/11 §2.2): a Premium-gated surface created after the purchase reads `true` immediately, and a surface alive across the purchase observes the transition. It represents the client entitlement (RevenueCat `CustomerInfo`), which is authoritative for client gating while the server's webhook-driven `subscription_status` catches up. It MUST NOT outlive the account that purchased or restored.

#### Scenario: A confirmed purchase sets the signal

- **GIVEN** a signed-in `PremiumEntitlementSession` whose `purchaseConfirmed` is `false`
- **WHEN** `onPurchaseConfirmed()` is invoked
- **THEN** `purchaseConfirmed.value` is `true`

#### Scenario: The signal survives a same-account resync

- **GIVEN** `purchaseConfirmed` is `true` for signed-in user `"u-1"`
- **WHEN** `syncIdentity()` runs again while `"u-1"` is still signed in (e.g. a foreground resume)
- **THEN** `purchaseConfirmed.value` remains `true`

#### Scenario: Sign-out resets the signal so the next account does not inherit it

- **GIVEN** `purchaseConfirmed` is `true` for signed-in user `"u-1"`
- **WHEN** the session is cleared and `syncIdentity()` runs, then user `"u-2"` signs in and `syncIdentity()` runs
- **THEN** `purchaseConfirmed.value` is `false` after the sign-out sync AND remains `false` after the `"u-2"` sync
