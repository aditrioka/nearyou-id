## Why

The Premium page sells an automatically renewing subscription without a way to read the terms or the privacy policy from there. Apple asks for both links in an app that sells one (App Review Guidelines 3.1.2(c) and 5.1.1(i)). The page was not allowed to link to them while neither text was published.

Both have been live since 25 December 2026: `https://nearyou.id/ketentuan-layanan` and `https://nearyou.id/kebijakan-privasi` (#773). The operator asked for the links the same day (#769).

## What Changes

- **Premium page:** below "Pulihkan pembelian" stand two links, "Ketentuan Layanan" and "Kebijakan Privasi". Each opens its own page in the browser. They use the names and addresses of the two rows in Pengaturan.
- The deferred requirement in `mobile-paywall` ("no link without a page") is replaced by the real one.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-paywall`: the two links and where they stand; the deferral goes.

## Impact

- `:mobile:app` common code: `screens/paywall/PaywallScreen.kt`. The guard that keeps the app open when no app can open an address moves out of `SettingsScreen.kt` into one shared function; Pengaturan behaves as before.
- `ui/components/ScrollWithFooter.kt` (Premium page and age check): on a narrow phone with large text the end of the content no longer lies under the footer (found while testing the links).
- No new text: `legal_terms` and `legal_privacy_policy` already exist.
- Docs: `docs/03-UX-Design.md`, `docs/08-Roadmap-Risk.md`, `docs/10-Setup-Checklist.md`; mockup board frame 17.
- No backend, wire, schema, admin or dependency change.
- **Not in this change:** the reading of both texts by a lawyer, which #769 and `docs/10` § 7 keep open.
