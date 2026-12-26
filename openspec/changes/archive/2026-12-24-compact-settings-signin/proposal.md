## Why

Pengaturan and the pages it opens still have their first look: a hand-made top bar, tall rows, section names in capitals, and a "Simpan" button that scrolls away with the page. A 411x914 dp phone shows 9 of the 15 settings rows. The blocked list and Undang teman draw their own rows, messages and buttons beside the shared ones. The sign-in page is a large logo above a button and says nothing about the app.

This is one of the screen changes of the approved redesign (mockups of 24 December 2026). `compact-shell-bars` built the 48 dp bar and `flat-post-rows` the shared rows and list states; this change moves these screens onto them.

## What Changes

- **Pengaturan:** the shared 48 dp bar, rows of at least 48 dp, section names in sentence case, a thin line between sections, and one before "Keluar" and "Hapus akun". Content, order and behavior stay.
- **Privasi & data (settings):** "Simpan" moves into the top bar and stays visible. The three choices are the same rows as in Pengaturan, and the whole row switches.
- **Pengguna diblokir:** the shared user row with a "Buka blokir" pill; loading, empty and failed states from the shared kit.
- **Undang teman:** the code and "Salin kode" share a row, the progress is one row, "Bagikan" is one wide button below.
- **Sign-in:** the logo moves into a centered bar, a headline says what the app is for, and the buttons stand at the bottom.
- **Consent page at sign-up:** the same rows and a button at the bottom. Texts, order and default choices do not change.
- **FAQ, Ganti username, appeal:** only the shared 48 dp bar.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-settings`: section names, row measures, lines, the bar; where "Simpan" is; the blocked list on the shared row and states.
- `mobile-referral`: the layout of code, progress and "Bagikan".
- `mobile-auth-signin`: the bar with the logo, the headline, the block at the bottom.
- `mobile-analytics-consent`: the layout of the consent page.
- `mobile-design-system`: the blocked list joins the list-state kit and the shared user row; a user row without an action of its own.

## Impact

- `:mobile:app` common code: `screens/settings`, `screens/referral`, `screens/consent`, `screens/auth/SignInScreen.kt`, the bars of `screens/faq`, `screens/username` and `screens/appeal`, and one optional parameter in `ui/components/UserRow.kt`.
- `:shared:resources`: four section names change case; three back-button strings that repeat `cta_back` go.
- Docs: `docs/03-UX-Design.md`, the screens mockup board (frames 13, 15, 16, 20, 24 and one new frame).
- **Not designed, so not touched:** the onboarding slides, the age check and the Premium purchase page have no mockup.
- No backend, wire, schema or dependency change. No admin surface. Shared code uses no Compose 1.12 API.
