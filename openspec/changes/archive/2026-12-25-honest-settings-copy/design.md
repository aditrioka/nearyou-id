## Context

The four texts live in `strings.xml` and are used by `SettingsScreen`, `ConsentScreen` and `ConsentSettingsScreen`. The behaviour behind them was read in the code on 25 December 2026 (sources in `proposal.md`).

## Goals / Non-Goals

**Goals:** each text says what the code does today.

**Non-Goals:** sending the export by email, cancelling a subscription from the app, deleting data at Amplitude. Each would be a new feature.

## Decisions

### D1: Open the store with the URL opener the screen already uses

`LocalUriHandler.openUri(...)`, like the legal row and the export download. The addresses are the general subscription pages:

- Android: `https://play.google.com/store/account/subscriptions` (named in https://developer.android.com/google/play/billing/subscriptions)
- iOS: `https://apps.apple.com/account/subscriptions` (checked: it forwards to the subscription page of the Apple account)

RevenueCat's `managementURL` (suggested in #502) was not used. It is empty without an active store subscription, needs a network call first, and needs a RevenueCat key, which iOS does not have yet.

Android's opener throws when no app can open the address, and the app would close. The row therefore uses the guarded `openUri` that the legal rows got in #779: the tap then does nothing.

The row works for every tier. Someone whose Premium has ended, or who got it through an invitation, finds the store's own list there, which is correct in both cases.

### D2: One text with the store's name, not one text per platform

`settings_row_manage_subscription_sub` and `delete_account_dialog_body` take the store name as `%1$s`, filled from `store_name_android` / `store_name_ios`. The Premium page does the same. The choice is made from `devicePlatform`.

A subscription bought on the other platform is not covered: someone who bought on Android and deletes the account on an iPhone reads "App Store". The app does not know the store of a purchase on this screen, and the sentence before it ("tidak ikut berhenti") is still true.

### D3: "terkait dengan akunmu", not "nomor akun internal"

The consent text has to be understood in a few seconds. "Linked to your account" is what the internal id means for the reader. The privacy policy names the id itself.

### D4: The delete dialog says what stays

Posts, replies and chat messages stay after deletion, without the name (`docs/06` § Account Deletion), so "data dihapus permanen" was too broad. The dialog now says "akunmu dihapus permanen" and adds: "Postingan, balasan, dan chat lama tetap tersimpan tanpa namamu."

### D5: Both dialog bodies scroll

At 200% text size the delete dialog filled the screen and the last sentence, the one about the subscription, was cut off (seen on an Android 15 emulator). `verticalScroll` on the body is what `ReportDialog` already does; the buttons stay in view.

## Risks / Trade-offs

- [A person agreed to analytics while the text said "anonim"] → The app is not released; only test accounts exist.
- [The Play Store page needs a signed-in Google account] → That is Google's page, and a subscriber has one.
