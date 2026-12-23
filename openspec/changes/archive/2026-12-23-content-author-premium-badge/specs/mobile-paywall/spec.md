## MODIFIED Requirements

### Requirement: The paywall benefit set shows features available now per the disclosure rule

The benefit list SHALL present the Month-1 Premium feature set per `docs/01-Business.md` § Freemium Tiers / `docs/02-Product.md`, each label via `stringResource`, restricted to features that actually ship in the app:
- unlimited posts/replies/likes;
- the 10/20/50/100 km Nearby radius;
- hide-distance (city name stays visible);
- custom username (1× per 30 days);
- search + 30-minute post edit;
- no-ads + the Premium badge.

It MUST NOT advertise image upload: that is a Month-6 feature, not yet launched, and `docs/03-UX-Design.md` § Paywall & Premium Disclosure requires that "the paywall shows features available NOW". For the same reason it MUST NOT advertise the Premium **tenure** counter (docs/01 § Premium Tenure Counter), which is not yet shipped. The Settings "Perjalanan Premium" row is still a deferred placeholder; only the plain Premium badge ships (on the profile, in lists and chat, and next to the author of a post or reply). So the no-ads row reads "Tanpa iklan · badge Premium", with no tenure claim. Each benefit label is a CMP string resource (no hardcoded literal).

#### Scenario: The benefit list shows now-available features and omits image upload

- **GIVEN** `PaywallScreen` composed in the Content state
- **THEN** the rendered tree contains the now-available Premium benefit rows (each via `stringResource`) AND contains no node advertising image/photo upload

#### Scenario: The benefit list makes no tenure claim

- **GIVEN** `PaywallScreen` composed in the Content state
- **THEN** the no-ads benefit row renders `paywall_benefit_no_ads` = "Tanpa iklan · badge Premium" AND no rendered node contains the word "tenure"
