## Why

A new account lands on Home without ever learning its username, and without the disclosures the docs promise at onboarding: losing the Google or Apple account loses the NearYouID account (`docs/02-Product.md` § Account Recovery, `docs/03-UX-Design.md` § Account Recovery), and admins can read chats (`docs/02`, `docs/06-Security-Privacy.md` § Consent Flow). The three intro slides on the mockup board (frames 10–12) and the one-time "post location, not the author's location" hint ([#204](https://github.com/aditrioka/nearyou-id/issues/204)) were never built either. The docs also refer to an FAQ that does not exist.

## What Changes

**Backend**

- The `201` body of `POST /api/v1/auth/signup` gains `username`, the handle generated for the new account. No migration and no other response changes.

**Mobile**

- After a sign-up, between the "Privasi & data" screen and Home, the app shows an onboarding screen once per new account:
  - first the username page: "Username kamu: @…", plus three disclosures under "Yang perlu kamu tahu", with one button and no way to skip;
  - then the three intro slides, with "Lewati" on the first two and "Mulai" on the last. Slide 1 carries the one-time location hint, so #204 closes.
- If the app is closed before "Mulai" or "Lewati", the next launch opens the username page again.
- New "Pertanyaan umum" page inside the app with five entries, opened from Pengaturan > LAINNYA and from the sign-in screen.
- The location notes in the composer and on the edit-profile screen no longer say "±5 km". That is the smallest distance the app shows, not how far a location is moved.

**Docs and mockups**

- `docs/02`, `docs/03`, `docs/06` describe the flow as built. `docs/03` and `docs/08` state what happens to the account when the Apple ID is deleted. Frames 6, 8 and 10–12 get corrected text, frames 13 and 16 get the new link and row, and two frames are added (username page, FAQ).

## Capabilities

### New Capabilities

- `mobile-onboarding`: when onboarding runs, the username page with its disclosures, the three intro slides, and how the user moves through them.
- `mobile-faq`: the in-app "Pertanyaan umum" page and its entry points.

### Modified Capabilities

- `auth-signup`: the `201` body carries `username`.
- `referral-ticket-creation`: its description of the `201` body includes `username`.
- `mobile-age-gate`: the sign-up success path remembers the pending onboarding.
- `mobile-analytics-consent`: the consent screen's exit and the launch re-gate lead to onboarding while it is pending.
- `mobile-auth-signin`: launch routing checks for pending onboarding after the consent check; the sign-in screen links to the FAQ, hands over to launch routing when the user goes back from an age gate that has already stored a session, and forgets an expired session's destination when an account is created.
- `mobile-settings`: a "Pertanyaan umum" row under LAINNYA.
- `mobile-guest-browse`: a stored session found on the guest home also goes through the onboarding check.
- `mobile-post-creation`: the composer's location note states no distance.
- `mobile-fcm-token-registration`: the sign-up path in its list of routes is brought up to date.

## Impact

- **Backend:** `auth/signup/SignupRoutes.kt` (one response field). `SignupService` already returns the username.
- **Mobile:** new `data/onboarding/`, `screens/onboarding/`, `screens/faq/`; the routing files, `AuthApiClient`, `AuthRepository`, `SignInScreen`, `SettingsScreen`, the Koin modules, one small store per platform, strings and icons in `:shared:resources`.
- **Security and privacy:** the username is public data and goes only to the account that just signed up, over the same response as its tokens. It is stored on the device until onboarding ends or someone signs in, and is shown only in the session of the sign-up that stored it. No token, id or location is stored.
- **Dependencies, secrets, infrastructure:** none.
- **Out of scope:** analytics events, showing onboarding to existing accounts, and the privacy policy page on the website.
