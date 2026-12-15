## Why

The documented first-open flow lets a new user browse before signing in: the app opens on Global, read-only, and asks for a login only when the user wants more (`docs/03-UX-Design.md` § First App Open, `docs/02-Product.md` § Global Timeline). Today a user without a session sees only the sign-in screen. The Redis limiter this flow was waiting for has shipped, so the guest path can now be built end to end.

## What Changes

**Backend**

- New `POST /api/v1/guest/session`: issues an anonymous 24-hour guest token (no account, no user id). Issuance is limited per client network and globally.
- New `GET /api/v1/guest/timeline/global`: returns the latest 10 public posts to a guest token, with no paging. The fields are limited to what the card shows: no author id, no coordinates, no like state.
- Guest reads are capped at 30 posts per rolling hour per guest token. Posts by authors with an effective private profile are left out.
- A guest token works on the guest feed only. The signed-in realms reject it, and the guest realm rejects signed-in tokens.

**Mobile**

- Cold start without a session opens a guest home on the Global feed instead of the sign-in screen. Sign-out and an expired session still land on the sign-in screen.
- Every action that needs an account (Sekitar, Mengikuti, like, reply, opening a post, opening a profile, posting, chat, search, Notifikasi, Profil) opens a login-wall sheet whose title names the action.
- After the last post the feed shows "Login untuk lihat lebih banyak". The hourly cap and a blocked network each get their own state with a login button.
- The sign-in screen gets a back affordance when it was opened from the guest home.

**Deferred, as an explicit requirement**

- Device attestation and the device-fingerprint issuance limit ([#714](https://github.com/aditrioka/nearyou-id/issues/714)). Attestation was set aside by the operator on 2026-12-03, and a fingerprint limits nobody without it. The stricter per-network numbers in `docs/05` (10 per hour, 50 per day) return with it.

**Docs**

- `docs/01`, `02`, `03`, `05`, `08` status text, and two new frames on the mobile mockup board.

No database migration.

## Capabilities

### New Capabilities

- `guest-global-feed`: guest session issuance and its limits, the guest feed endpoint, its query and wire shape, and the deferred attestation layer.
- `mobile-guest-browse`: the guest home, its feed states, the login wall, and the guest token lifecycle on the device.

### Modified Capabilities

- `auth-jwt`: adds the guest realm and keeps guest tokens out of every other realm.
- `global-timeline`: the authenticated route stays authenticated-only; guest access is now a separate route instead of "not wired". The documented 401 code is corrected to the shipped `token_revoked`.
- `timeline-read-rate-limit`: the "guest not in scope" requirement becomes the guest rolling cap.
- `private-profile`: the guest feed joins the list of surfaces that hide private authors.
- `mobile-auth-signin`: a missing token routes to the guest home; the sign-in screen can return there.
- `mobile-analytics-consent`: the unauthenticated branch routes to the guest home.
- `mobile-age-gate`: a cold relaunch after process death lands on the guest home.
- `mobile-home-tab-host`: drops the note that the guest first-open is deferred.
- `mobile-design-system`: the guest shell owns the single `Scaffold` of the guest surface.

## Impact

- **Backend:** `auth/` (guest realm, token issuer), new `guest/` package (session route, issuance limiter, feed route and service), `timeline/TimelineReadRateLimiter`, `:infra:supabase` (guest feed query), `Application.kt` wiring.
- **Mobile:** new `data/guest/` and `screens/guest/`, the routing files, `SignInScreen`, small visibility changes to the shared shell and tab pieces, a footer slot on `PostFeedList`, new string resources, one small persistence actual per platform.
- **Security:** this is the first unauthenticated read of user content. See `design.md` § Risks.
- **Dependencies, secrets, infrastructure:** none. The token is signed with the existing RSA key.
