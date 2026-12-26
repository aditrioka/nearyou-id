## Why

Checks of recent mobile changes left a set of small display defects, and one prompt that appears at the wrong moment. Each is small, all are in `:mobile:app`, so they ship together:

- six places that load no posts say "Sedang memuat postingan…";
- at 200% text on a narrow phone, "Postingan" and "Gabung Des 2026" on a profile break inside a word;
- at the largest text size the follow button in a member list cuts its own label;
- at the largest iPhone text size the title "Notifikasi" breaks into three lines next to "Tandai semua dibaca";
- a sideways swipe on a notification row opens it;
- on iPhone the system asks for notification permission right after sign-in, before the user has any reason to say yes. `docs/03-UX-Design.md` asks for it at the first chat message;
- two spec and code texts describe a state that is gone.

## What Changes

- **"Sedang memuat postingan…" appears only where posts load.** A chat thread, the replies of a post, blocked users, the edit history, the username page and the appeal page say "Sedang memuat…" (the existing `loading` string).
- **Profile header at large text:** the three counts and their labels stay on one line each and shrink together; the joined date moves to its own line as a whole when it does not fit next to the city.
- **The follow toggle grows with the text**, so its label is never cut.
- **Notifikasi header at large text:** "Tandai semua dibaca" moves under the title when both do not fit on one line, and the title stays on one line.
- **A sideways swipe on a section opens nothing.**
- **The iPhone permission prompt follows the first chat message**, as on Android. Asking for a push token no longer asks for permission. The app registers the token right after the user allows notifications in the thread, and when it comes back to the foreground after they were allowed in Settings.
- **Texts:** the notifications DTO notes and the `material3` pin requirement describe the current state.

At normal text size nothing looks different.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-design-system`: the posts loading text belongs to posts lists only.
- `mobile-post-detail`: the replies loading state uses the neutral text; the height of the follow toggle follows the font scale.
- `mobile-profile`: the header stays readable at large text sizes.
- `mobile-follow-lists`: the follow toggle shows its whole label at every text size.
- `mobile-notifications-list`: the header at large text sizes; the DTO requirement no longer calls the `in-app-notifications` spec stale.
- `mobile-home-tab-host`: a sideways swipe on a section opens nothing.
- `mobile-chat`: allowing notifications in the thread registers the push token.
- `mobile-fcm-token-registration`: iOS never prompts for permission while getting a token; registration also runs when permission appears.
- `shared-resources`: the `material3` pin requirement no longer names an old version.

## Impact

- `:mobile:app` only (common code and `IosFcmTokenProvider`). Comments in `:shared:resources`.
- Docs: `docs/03-UX-Design.md` § Notification Permission.
- No backend, wire, schema, string or dependency change. No admin surface.
- Real push delivery on iPhone stays in the apple-paid lane ([#258](https://github.com/aditrioka/nearyou-id/issues/258)).
