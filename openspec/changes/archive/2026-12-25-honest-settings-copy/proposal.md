## Why

While the privacy policy was written (PR #773), the app's texts were compared with the code. Some of them promise something the code does not do:

- **"Unduh Data Saya"** promises a link by email. The server stores no email address for a user (`JdbcUserRepository` writes none), so `DataExportWorker` skips that step with `reason=no_email`. The link only appears in the app.
- **"Hapus akun"** does not say that a Premium subscription keeps running. The hard-delete worker contacts neither the store nor RevenueCat, so someone can delete the account and still be charged.
- **The analytics consent** calls the usage data anonymous. Every Amplitude event carries the internal account id.
- **"Kelola langganan"** says "Kelola lewat Google Play" and then shows "Segera hadir". On an iPhone it names the wrong store as well (#688).

## What Changes

- The export dialog says that the link appears in Pengaturan and that no email is sent.
- The delete dialog says that the subscription does not stop and has to be cancelled in the store, and that old posts, replies and chat messages stay without the name.
- The analytics description says that the data is linked to the account.
- "Kelola langganan" opens the store's own subscription page. It names Google Play on Android and the App Store on iOS.
- Documents that made the same or a similar wrong claim now follow the code (list in § Impact).

**Not in this change:** the Premium page; the admin panel's Data Export Queue, which still marks a delivered export with "+ email" (text, test and spec `admin-data-export-queue`); "Perjalanan Premium", which still waits for the tenure badge (#502); any change to what the server does.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-settings`: "Kelola langganan" becomes a working row; the texts of the delete and export dialogs; the export requirement gets a new name, because the old one says "email delivery".
- `shared-resources`: the text of `consent_analytics_desc`.

## Impact

- `:mobile:app`: `SettingsScreen.kt` and its tests. `:shared:resources`: four texts.
- Docs that follow the code: server region (`docs/01`, `docs/04`, `docs/08`, `docs/10`, `openspec/project.md`), admin action log and moderation records (`docs/06`, `docs/07`), account deletion and analytics (`docs/03`, `docs/06`), text moderation vendor (`docs/04`, `docs/05`), image upload and CSAM archive status (`docs/02`, `docs/04`, `docs/05`), email: none is sent today (`docs/01`, `docs/03`, `docs/04`, `docs/05`, `docs/06`, `docs/07`, `docs/08`).
- Mockups: frames 15, 16 and 27 of the screens board; the log retention in the admin board.
- Backend, admin, database, dependencies: no change. No counterpart layer is missing: the row leads to the store, not to an own endpoint.
