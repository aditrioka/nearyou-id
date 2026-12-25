## Why

Google Play asks an app with user-written content to have its users accept the terms of use before they can create any (https://support.google.com/googleplay/android-developer/answer/9876937). NearYouID never asks: the sign-up shows no sentence about terms and no link. In Pengaturan the row "Ketentuan & kebijakan privasi" opens only the privacy policy. This blocks the first Android release.

The two pages exist as drafts in #773: `https://nearyou.id/ketentuan-layanan` and `https://nearyou.id/kebijakan-privasi`.

## What Changes

- **Age check page** (the only page that creates an account): directly above "Buat akun" stands "Dengan membuat akun, kamu menyetujui Ketentuan Layanan dan Kebijakan Privasi." Both names are links. Tapping the button is the acceptance; there is no checkbox.
- **Pengaturan › Lainnya**: the row "Ketentuan & kebijakan privasi" becomes two rows, "Ketentuan Layanan" and "Kebijakan Privasi". Each opens its own page.
- **Decision, no record on the server:** version and time of acceptance get no field of their own. An account can only be made with the button under the sentence, so `users.created_at` is the time, and the page as it stood at that time is the version; an annotated git tag and a kept copy at each publication keep that traceable. `design.md` D2 has the reasons and what would change this.
- **Decision, accounts that already exist** are not asked. Production has no accounts yet; those on staging are test data.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-age-gate`: the sentence with its two links, its place on the page, and what accepting means.
- `mobile-settings`: two rows instead of one for the legal pages.

## Impact

- `:mobile:app` common code: `screens/auth/AgeGateScreen.kt`, `screens/settings/SettingsScreen.kt`, and one small file with the two addresses.
- `:shared:resources`: one sentence and two names; `settings_row_legal` goes.
- Docs: `docs/03-UX-Design.md`, `docs/06-Security-Privacy.md`, `docs/08-Roadmap-Risk.md` (the pages go live before the first production account), `docs/10-Setup-Checklist.md`; mockup board frames 14 and 16.
- No backend, wire, schema, admin or dependency change.
- **Before the first release:** both pages must be live (#773). Until then the links open the registrar's parked page, as the row in Pengaturan does today.
- **Not in this change:** links on the Premium page (#769; that requirement stays as it is).
