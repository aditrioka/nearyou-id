## Why

The referral screen ("Undang teman") only offers "Salin kode". To invite a friend, a user copies the code, opens another app, finds the chat, pastes the code and explains what it is for. The phone's own share menu does this in one step. It was left out of the first version on purpose and tracked in [#434](https://github.com/aditrioka/nearyou-id/issues/434) (STG-16).

## What Changes

- **"Bagikan" button.** The referral screen gets a "Bagikan" button next to "Salin kode". It opens the phone's own share menu with a short invitation that contains the code. "Salin kode" stays.
- **The shared text.** One Indonesian sentence pair, from a string resource:

  > Yuk, gabung di NearYouID! Masukkan kode undanganku saat mendaftar: a3f7k2mq

  It names no reward and carries no link. The reward has conditions the sender cannot see (design D3), and there is no public store or web page to link to yet.
- **A platform text sharer.** `TextSharer` in common code, with an Android implementation (`Intent.ACTION_SEND` through the system chooser) and an iOS implementation (`UIActivityViewController`, with the anchor an iPad needs), bound in each platform's Koin module.
- **Mockup board.** Frame 20 gets the second button.

Not in this change: a link in the shared text, a prefilled code at sign-up from such a link, an image or QR card, and any sharing outside the referral screen.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-referral`: the requirement "Native share-sheet is deferred to a follow-up" is renamed and now requires the share action.

## Impact

- **Mobile:** `ReferralScreen`; new `share/TextSharer`, `AndroidTextSharer`, `IosTextSharer`; both `PlatformModule`s; two strings. The two identical private `topViewController()` copies in `iosMain` become one shared function, because this change would otherwise add a third.
- **Backend, admin, wire, database:** none. The code already comes from `GET /api/v1/user/referral`, and the age gate already has the "Kode undangan (opsional)" field a friend types it into.
- **Docs:** the mockup board's frame 20; the `mobile-referral` Purpose line at archive.
