## Why

The onboarding pages, the age check and the Premium purchase page are the last three screens with their first look: hand-made top rows, content floating in the middle, buttons at a different height on each page. Two of them also have faults:

- The age check cannot scroll. At 200% text, after a refusal, the message is cut off and "Buat akun" is outside the screen.
- The purchase page does not say that the subscription renews by itself, which Google Play requires next to the price. It says "Premium belum tersedia" when only the network failed, without a way to try again. At 200% text it breaks plan names inside a word ("Minggu-an").

The mockups of these three screens (24 to 26) were approved on 25 December 2026, together with seven decisions about texts and behavior.

## What Changes

- **Onboarding:** the shared 48 dp bar holds "Lewati"; the picture grows from 224 to 280 dp; slide titles are 28 sp, start-aligned, and start at the same height on all three slides; text and button move down to where the sign-in and consent pages have them. On a short screen the picture shrinks before it goes.
- **Age check:** the shared bar with a back arrow and the logo; the birth date and the invite code are two rows; message and button stand at the bottom; the page scrolls. The birth date reads "17 Agustus 1998" (the value sent stays ISO). The calendar opens on a list of years.
- **Back from the age check:** the arrow does what system back does. Going back forgets the Google token. While the account is being created neither of them leaves, so no account is left behind that skipped consent and onboarding.
- **Premium page:** the shared bar; the plans are three rows with a radio mark; button, error and terms stay in view at the bottom. A new sentence names price, period and automatic renewal of the chosen plan, and the store to cancel in. The price per day is rounded ("Rp1.414/hari").
- **Prices that failed to load:** their own state, "Tidak bisa terhubung" with "Coba lagi". "Premium belum tersedia" stays for Premium that is not on sale.

Unchanged: the 18+ rule and that under-18 dates are sent, all other texts, order of the fields, prices, benefits, Bulanan as the first choice.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-onboarding`: where text and picture of a slide stand; the picture shrinks before it is left out.
- `mobile-age-gate`: layout, date format, year list first, back.
- `mobile-paywall`: layout, renewal sentence, rounded price per day, the failed-load state.

## Impact

- `:mobile:app` common code: `screens/onboarding`, `screens/auth/AgeGate*.kt`, `screens/paywall`, the `SignInRoute` and `AgeGateRoute` entries of `AppEntryProvider.kt`, and one new layout in `ui/components`.
- `:infra:revenuecat`: `OfferingsResult` gets a third member, so a failed fetch differs from "not on sale".
- `:shared:resources`: month names, three renewal sentences, two store names, one button label.
- Docs: `docs/03-UX-Design.md`, mockup board frames 10, 11, 12, 14, 17 and 23.
- No backend, wire, schema or dependency change. No admin surface.
- **Not in this change:** a "restore purchases" button and links to terms and privacy policy on the Premium page. Apple asks for both before a release on the App Store (iOS distribution is deferred); no text or place for them has been decided.
