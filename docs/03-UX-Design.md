# NearYouID - UX & Design

User experience flows, copy strategy, onboarding design, empty states, and interaction design decisions. Quoted strings are verbatim user-facing product copy in Bahasa Indonesia unless context indicates otherwise.

> **Status (2026-05-12).** **The spec source for mobile UX scaffolding work** — prescriptive UX copy + flows that the next 5+ mobile OpenSpec changes implement. `:mobile:app` is still the JetBrains Compose Multiplatform wizard scaffold, so the screens/copy below are not yet rendered to users; proposals cite this document when scaffolding each surface. Server contracts (endpoints, error codes, schema columns) match `docs/02-Product.md` § Status tags + `openspec/specs/`. Change-by-change menu: [`openspec/project.md`](../openspec/project.md) § Mobile + Admin Scaffolding Priority.

---

## UX Copy Strategy (Avoid Misinterpretation)

The app's location-based nature is ambiguous between "posts from this location" vs "people around you" — copy MUST be unambiguous at every touchpoint:

- Disambiguation copy "Post dari lokasi ini" (not "Orang di sekitar kamu"): `timeline_nearby_title` stays in the catalog but is **no longer rendered as a Nearby screen header** (amended 2026-06-08, `mobile-home-shell-redesign`: with Nearby a text tab inside Home, the separate header duplicated the **Beranda** section + **Sekitar** tab and re-applied the status-bar inset — the nested-Scaffold gap). Disambiguation now lives in the onboarding hint below + the per-card "Diposting dari {city}" context; the hint shipped with `mobile-onboarding`.
- Post detail: "Diposting dari {city_name}, {relative_time}"
- **Relative times** (`mobile-design-system` § "Post and notification times render as relative ages"; mockup frames 1/4/7). How long ago a post, reply, edit or notification happened is a relative age: elapsed time first ("Baru saja" under a minute, then "N mnt", then "N j" under 24 hours), then the device-local calendar day ("Kemarin", "N hr" up to 6 days, then a date: "11 Jun", or "11 Jun 2025" in another year). Meta lines (post cards, reply rows, Notifikasi rows) use that compact form; a time inside a sentence uses the sentence form ("Diposting dari Jakarta Selatan, 5 menit lalu", "Diedit kemarin", "3 hari lalu"). A visible label advances each minute. Chat keeps clock/day labels ("09.12" / "Kemarin" / "Sel"), and deadlines and edit-history rows keep absolute dates.
- Posts from an author who has since moved: NOT hidden, NOT updated — a post is a snapshot of the location at creation, forever.
- One-time onboarding hint: "NearYouID menampilkan post berdasarkan lokasi saat post dibuat, bukan lokasi terkini penulis" — the **primary** anti-misinterpretation surface (was secondary reinforcement of the removed header). It is the second sentence of the first intro slide (§ Onboarding After Sign-Up).

---

## User Onboarding Flow

### First App Open

- Default tab: Global (read-only, no login); immediately shows content from Indonesia, scrollable through 10 posts
- After a refused sign-up on this device: the sign-in screen instead, until a successful sign-in or a reinstall
- After the last post: CTA "Login untuk lihat lebih banyak"
- At the hourly read cap, on a limited network, on an error, or with no posts: the message for that state plus a login button

### Login Wall

Switching to Nearby/Following triggers it; Post/Like/Reply/Follow/Chat, opening a post, viewing a profile, and the Cari, Notifikasi, Pesan and Profil sections all require login. It is a bottom sheet whose title names the action, with "Masuk" and "Nanti saja" (mockup frames 21 and 22).

### Auth Flow

1. Android: "Masuk dengan Google" (primary; under the hood uses Android Credential Manager)
2. iOS: "Masuk dengan Apple" (primary)

> **Status (Mobile #3 `mobile-auth-google-signin-flow`, 2026-05):** iOS ships Google Sign-In as a substrate-proving stopgap; "Masuk dengan Apple" remains the eventual iOS primary (follow-up `mobile-auth-signin-apple-ios`), launch-required — App Store Review Guideline 4.8 mandates it when other social logins are offered.

On first login, the attestation check (Play Integrity / App Attest) runs automatically in the background; emulator/rooted rejection copy + manual-review fallback: § Attestation Rejection UX.

Backend verifies the ID token + attestation, issues a Ktor RS256 JWT (15 minutes) + refresh token (30 days, tagged with `family_id`) + Supabase HS256 JWT (1 hour).

**Account separation disclosure** (sign-in screen, username page, FAQ): "Akun Google dan akun Apple terpisah. Satu identifier = satu akun NearYouID".

### Age Gate Screen

After auth passes, before entering the app: input date of birth (date picker); age calculation server-side.

- **<18**: reject — "Platform ini hanya tersedia untuk pengguna usia 18 tahun ke atas." — account not created. Policy + anti-bypass blocklist: `06-Security-Privacy.md` § Age Gate.
- **18+**: proceed directly to the next step
- **Date**: the picker opens on a list of years with none selected; years under 18 stay in view and selectable, so the list gives no hint about which year passes. The chosen date is written out ("17 Agustus 1998").
- **Back** (`compact-onboarding-agegate-paywall`): the arrow in the bar does the same as system back. It returns to sign-in and forgets the Google sign-in that has no account yet. While the account is being created both wait for the answer.
- **Terms** (`signup-terms-acceptance`): above "Buat akun" stands "Dengan membuat akun, kamu menyetujui Ketentuan Layanan dan Kebijakan Privasi." Both names open their page on `nearyou.id`. There is no checkbox: the button right below is the acceptance, and nothing can be posted without an account. What is recorded: `06-Security-Privacy.md` § Consent Flow.
- The outcome message, the terms sentence and "Buat akun" stand at the bottom, in that order, and stay reachable at 200% text (mockup frame 14).

### Analytics & Tracking Consent Screen (UU PDP)

After the age gate, before the username page (§ Onboarding After Sign-Up). Data-collected summary:

- "Bantu kami perbaiki aplikasi dengan data penggunaan yang terkait dengan akunmu (Amplitude)"
- "Laporkan crash otomatis untuk perbaikan bug (Sentry)"
- "Iklan dapat disesuaikan dengan minat kamu (Google AdMob UMP)"

Per-category opt-in toggles (Analytics, Crash Reporting, Ads Personalization), default OFF with explanatory copy — analytics + ads personalization opt-in; crash reporting default ON, still declinable. Stored in `users.analytics_consent JSONB {analytics, crash, ads_personalization}`; changeable in Settings going forward. What was already sent stays at the vendor: neither the switch nor "Hapus akun" deletes it (`06-Security-Privacy.md` § User Can Change Anytime).

### Location Permission

- **Granularity**: Approximate for radius 10-20km (default); Precise only for a smaller radius or manual pick
- **Consent modal**: why location is needed, what data is collected, how often it's accessed (UU PDP)

### Permission Denial Fallback

- **Nearby**: not accessible — "Aktifkan lokasi untuk lihat postingan sekitar" + CTA deep link to Settings
- **Following**: remains accessible, but distance info is replaced with city name + post time
- **Global**: remains fully accessible, city name still shown

### Permission Granted, No Position

The phone can fail to give a fresh position while the permission is on. That is not a network failure and never shows the network copy (`nearby-missing-position`).

- **Nearby, an older position exists** (at most 24 hours old): the feed loads with it, under the line "Lokasi terbaru belum ditemukan. Ini postingan di sekitar lokasi terakhir kamu."
- **Nearby, no position at all**: "Lokasi kamu belum ditemukan. Pastikan lokasi di HP kamu aktif, lalu coba lagi." + "Coba lagi"
- **Creating a post**: always needs a fresh position (iOS can deliver an old one as new; past 30 minutes it does not count); without one, the same message + "Coba lagi", and nothing is posted. The older position is never used for a post.

### Notification Permission (Android 13+, iOS All Versions)

POST_NOTIFICATIONS + UNNotification authorization runtime permission is requested at the first chat message sent/received, not at onboarding — contextual, higher conversion. In the app that is the first successful send, or the first time an open thread holds a stored message (received, a shared post, or an earlier one of your own; an unsent bubble does not count), once per install (`chat-thread-header-menu`). Android shows a short in-app question first. iOS goes straight to the system prompt: it offers the switch in Settings only after the system has asked once.

**FCM token registration**: after grant the client sends the token via `POST /api/v1/user/fcm-token`; re-register on first open after install, token refresh (SDK callback), device switch / reinstall, manual logout + re-login.

### Username Auto-Generate

Generated at the register step; shown as informational (not editable at signup). Reserved usernames (`reserved_usernames` table) are skipped automatically. Free users keep it permanently; Premium can customize later from Settings (§ Premium Username Customization (UX)).

**Onboarding copy**:
> "Username kamu: @{username}. Kamu bisa mengubah username nanti dengan berlangganan Premium."

### Onboarding After Sign-Up

Shown once per new account, on the device that signed up, after the consent screen and before Home (`mobile-onboarding`). Never after a sign-in, an app update or a reinstall. If the app is closed before the end, the next launch returns to the first page.

1. **Username page** (mockup frame 23): the copy above, then "Yang perlu kamu tahu" with three disclosures: losing the Google or Apple account, separate accounts per provider, admins can read chats. One button, "Lanjut"; it cannot be skipped.
2. **Three intro slides** (frames 10–12): nearby posts with the one-time location hint, approximate location, 1:1 chat. "Lewati" and "Mulai" open Home. The three titles start at the same height; when text needs the room, the picture shrinks, then goes.

### In-App FAQ

"Pertanyaan umum" (frame 24, `mobile-faq`) opens from Pengaturan > Lainnya and from the sign-in screen. It works without a session or a network. Five entries: the three disclosures above, the username release hold, and the daily quota reset.

### Empty State

- **Nearby is sparse**: "Area kamu belum ramai. Sementara lihat dari seluruh Indonesia dulu?" + button to switch to Global
- **Nearby outside Indonesia**: "Sekitar baru ada di Indonesia. Lokasi kamu sekarang di luar Indonesia. Sementara ini, lihat dulu postingan dari seluruh Indonesia." + button to switch to Global (`flat-post-rows`; before, this showed the no-connection message)
- **Following empty**: direct user to Nearby/Global
- **Global empty** (edge case): loading skeleton "Sedang memuat postingan…"

---

## Paywall & Premium Disclosure

**Paywall terms** (`compact-onboarding-agegate-paywall`, mockup frame 17): the button and the sentence below it are always in view. The sentence follows the selected plan and uses the store's price: "Rp29.000 per bulan, diperpanjang otomatis sampai kamu batalkan di Google Play." (iPhone: "App Store"). Google Play and Apple both require price, period and renewal here. Prices that failed to load show "Tidak bisa terhubung" with "Coba lagi"; "Premium belum tersedia" is only for Premium that is not on sale.

**Restoring a purchase** (`paywall-restore-purchases`, mockup frame 17): "Pulihkan pembelian" stands below the plans, for someone who already pays and has a new phone or reinstalled the app. Premium found: the page becomes "Premium aktif lagi. Langgananmu sudah dipulihkan ke akun ini." with "Lanjut", and nothing to buy is left on it. Otherwise a sentence stands above the buy button:

- none found: "Tidak ada langganan Premium aktif di akun Google Play kamu." (iPhone: "App Store")
- it belongs to another account: "Langganan ini milik akun NearYouID lain. Masuk dengan akun itu untuk memakainya."
- failed: "Pemulihan gagal. Periksa koneksi, lalu coba lagi."

**Terms and privacy policy** (`paywall-legal-links`, mockup frame 17): below "Pulihkan pembelian" stand two links, "Ketentuan Layanan" and "Kebijakan Privasi", with the same names and addresses as in Pengaturan. Apple asks for both in an app that sells subscriptions. They inform; buying asks for no new acceptance.

**Paywall disclosure**: the paywall screen shows features available NOW (no mention of image upload before it ships). Disclosure-window mandate, ToS clause, downgrade-flow internals — policy: `01-Business.md`; flow spec: `02-Product.md` § Privacy Downgrade Flow.

**Downgrade flow privacy flip**: downgrading to Free with a private profile does NOT auto-flip it. Send push + in-app banner:
> "Private profile akan jadi public dalam 72 jam. Tap untuk Premium ulang atau confirm switch public."

The banner countdown is personalized per user; during the 72h window the client treats the profile as private in every rendering path. While an account deletion is pending the profile stays private and this notice is not sent; restoring the account starts a fresh 72 hours and sends it.

**Username on downgrade**: the custom username stays as last-set (not reverted); further changes disabled until Premium is renewed. In-app banner, shown at the top of Settings and as the "Ganti Username" gate body to a Free user who customized before (the self-profile `usernameLastChangedAt` is non-null; hidden while a just-confirmed purchase waits for the webhook):
> "Username @{username} tetap milikmu. Untuk mengubahnya lagi, aktifkan Premium."

---

## Premium Username Customization (UX)

Feature rules: `02-Product.md` § Premium Username Customization.

### Entry Point

- Settings > Akun > "Ganti username"
- Free user taps: paywall opens with copy "Ganti username adalah fitur Premium" + CTA "Aktifkan Premium"
  - A Free user who customized before sees the "Username on downgrade" copy instead (§ Paywall & Premium Disclosure), with the same CTA.
- Premium user taps: enters the customization screen
  - Inside the 30-day cooldown the row is disabled and shows the countdown (§ Cooldown Messaging).

### Customization Screen

> Reconciled 2026-07-02 to the shipped wire (`premium-username-customization` backend + `mobile-premium-username` client): the availability probe is **3/day rate-limited and non-authoritative**, and the `409` envelope carries **no unavailability reason** — so validation is local-first and the unavailable message is generic. The generic message is **final** (operator decision 2026-09-26): a per-reason message would tell a prober whether a handle is reserved, taken, or on its release hold, against the `premium-username-customization` anti-probing rule ([#334](https://github.com/aditrioka/nearyou-id/issues/334) closed as not planned). The proactive cooldown entry state ([#333](https://github.com/aditrioka/nearyou-id/issues/333)) ships, see § Cooldown Messaging.

- Current username + field for the new one; **live LOCAL format validation** (debounced 500ms; 3–30 chars, lowercase/digit/dot/underscore rules) gates both the probe and submit — format errors surface instantly with no network call ("Username harus 3–30 karakter: huruf kecil, angka, titik, atau garis bawah (tidak di awal/akhir, tanpa titik ganda).")
- **Budget-aware availability probe**: `GET /api/v1/username/check` fires only for a format-valid, settled, not-yet-probed candidate (NOT per keystroke — the probe is rate-limited 3/user/day). Probe available: "Username tersedia." Probe exhausted degrades gracefully, not an error: "Ketersediaan akan dicek saat kamu simpan." — the authoritative check happens at submit under the row lock.
- Error states (shipped envelope):
  - Unavailable (`409 username_unavailable` — reserved / taken / release hold, undistinguished by the wire): one generic "Username ini tidak tersedia. Coba username lain." (final; distinct per-reason messages are not planned, see the note above)
  - Profanity/UU ITE soft flag (`422 username_rejected`): "Username ini akan ditinjau tim moderasi. Silakan pilih username lain atau tunggu hasil review."
  - Cooldown active (`429 cooldown_active`, reactive via `Retry-After`): "Ganti username berikutnya tersedia dalam {n} hari."
  - Probe/change rate-limited (`429 rate_limited`): "Terlalu banyak percobaan. Coba lagi dalam {n} menit."

### Cooldown Messaging

- **Proactive (entry point):** the self-profile read exposes `usernameLastChangedAt` (self-only). For a Premium user inside the 30 days, the Settings "Ganti username" row is **disabled**, and its subtitle reads "Ganti username berikutnya tersedia dalam {countdown} hari." (whole days left, rounded up) ([#333](https://github.com/aditrioka/nearyou-id/issues/333)).
- **Reactive (authoritative):** the same copy renders when a change attempt returns `429 cooldown_active` (whole days rounded up from `Retry-After`). This covers a device clock running ahead of the server and a tap before the Settings read lands. A clock running *behind* can keep the row disabled for up to the skew after the server unlocks; the proactive count is capped at 30 days.

### Submit Confirmation

- Modal: "Ganti username dari @{old} menjadi @{new}? Username lama akan dilepas ke publik 30 hari setelah perubahan." Primary button "Ganti", secondary "Batal"
- Post-submit: toast "Username berhasil diganti" + the profile reloads

### 30-Day Release Hold Explanation

In-app FAQ entry (§ In-App FAQ): "Setelah kamu ganti username, username lama akan ditahan selama 30 hari agar tidak langsung dipakai orang lain. Ini untuk melindungi kamu dari impersonasi."

### Downgrade Copy

Already documented above (banner on downgrade). No reversion.

### Post-MVP Privacy Note

@mentions, profile URLs, and chat references via the old username keep working while it remains in `username_history` during the 30-day hold; after release the handle is claimable by another user and historical references do not re-route to the original account.

---

## Notification Content (UX)

### Default Content Privacy

- Chat notification body: "Pesan baru" + sender username (NOT full content)
- Post interaction: full context ("{username} menyukai postingan kamu")

**Distance in push body**: not included (MVP) — staleness risk (60-second enqueue→delivery gap; the user could have moved); actual distance shows on app open.

### In-App Notification List

Backed by the `notifications` table (`05-Implementation.md`). Pull-to-refresh + infinite scroll; unread badge count in the tab bar, re-read from the server when the app opens, on leaving Notifikasi, on each push arrival (Android; iOS once its push lane is live) and on returning to the app, never polled; tapping deep-links to the target post/reply/profile and flips `read_at`.

**Notification type rendering**:
- `post_liked`: "{name} menyukai postingan kamu"
- `post_replied`: "{name} membalas postingan kamu"
- `followed`: "{name} mulai mengikuti kamu"
- `chat_message`: "Pesan baru dari {name}"
- `subscription_billing_issue`: "Ada masalah pembayaran. Perbarui sebelum {grace_end_at} untuk menjaga Premium."
- `subscription_expired`: "Premium kamu telah berakhir."
- `post_auto_hidden`: "Salah satu postingan kamu disembunyikan untuk ditinjau tim moderasi."
- `account_action_applied`: "Ada tindakan moderasi pada akunmu"
- `data_export_ready`: "Data export kamu siap diunduh."
- `chat_message_redacted`: "Sebuah pesan dalam percakapan dihapus oleh tim moderasi."
- `privacy_flip_warning`: "Private profile akan jadi public dalam {countdown}. Tap untuk Premium ulang."
- `username_release_scheduled`: "Username lama kamu akan dilepas pada {released_at}."
- `apple_relay_email_changed`: "Email bayangan Apple kamu sudah diperbarui."
- `appeal_decided` (keyed by `body_data.decision`): approved → "Banding kamu diterima — akunmu aktif kembali"; rejected → "Banding kamu ditolak"; decision absent → "Ada keputusan atas banding kamu". Tapping opens the appeal screen (status + reason).

`{name}` is the actor's display name, else their username, rendered bold (mockup frame 4). The push copy above deliberately keeps the username: it is resolved once at emit time for a lock-screen surface, while the list re-resolves the name on every read. The list API resolves it at read time (`actor_display_name` / `actor_username`, `notification-actor-identity`). It is omitted for a system row or a masked actor (deleted, shadow-banned, or blocked in either direction). The row then shows the generic copy: "Seseorang menyukai postingan kamu" / "Seseorang membalas postingan kamu" / "Seseorang mulai mengikuti kamu" / "Pesan baru".

**List layout (mockup frame 4)**: unread rows sit under a "Baru" header and read rows under "Sebelumnya". Each group keeps newest-first order, and an empty group has no header. The rows are flat, with a 1dp line under each. Each row leads with a 24dp icon without a circle, colored by type family:
- like: coral;
- reply: primary;
- follow: neutral;
- chat: tertiary;
- auto-hide, moderation and privacy-flip: warning;
- billing: amber;
- other types: neutral bell.

When the copy names a person, that person's 30dp avatar and, at the end of the same line, the age ("5 mnt", "1 j", "Kemarin") stand above the copy. Otherwise the age stands beside the copy. An unread row has a light `primary` tint and no dot; the "Baru" header says the same in words. While a tapped row opens its target, a progress circle takes the icon's place. "Tandai semua dibaca" is the double-tick button in the bar, shown only while there are rows. A pull-to-refresh keeps a viewer at the top pinned to the newest row. Opening the list reloads it when the badge count shows unread notifications the loaded list does not have; an unchanged count never re-fetches.

### User Toggle in Settings

Toggle "Tampilkan preview pesan chat di notifikasi", default OFF; ON then body = full content truncated to 100 characters.

### Rate Limit Communication (UX)

- **In-app FAQ** (§ In-App FAQ): "Kuota harian reset setiap hari sekitar jam 00:00-01:00 WIB. Waktu tepat bisa berbeda sedikit per akun."
- **In-app modal countdown**: personalized per user, realtime to the reset moment
- **Response header** `X-RateLimit-Reset`: user-specific reset timestamp
- **Free like-cap modal** (10/day cap hit): "Kamu sudah menggunakan 10 like hari ini. Upgrade ke Premium untuk like tanpa batas, atau tunggu reset dalam {countdown}." CTA: "Aktifkan Premium" primary, "Tutup" secondary.
- **Free reply-cap modal** (20/day): "Kamu sudah menggunakan 20 balasan hari ini. Upgrade ke Premium untuk balas tanpa batas, atau tunggu reset dalam {countdown}." Same CTAs.
- **Free post-cap modal** (10/day): "Kamu sudah membuat 10 postingan hari ini. Upgrade ke Premium untuk posting tanpa batas, atau tunggu reset dalam {countdown}." Same CTAs.
- **Free chat-cap modal** (50/day, chat thread + share-to-chat): "Kamu sudah mengirim 50 pesan hari ini. Upgrade ke Premium untuk chat tanpa batas, atau tunggu reset dalam {countdown}." Same CTAs.
- All four caps share ONE modal (the `mobile-cap-upsell-dialog` component, mockup frame 18) — never an inline banner. "Aktifkan Premium" opens the paywall with the cap's entry-context so the hero leads with the matching benefit.
- **Timeline read cap** (Free 50/session soft, 150/hour hard, docs/01 § Timeline Read Limit Semantics) is a feed state, not a modal. The soft cap is a non-blocking banner over the feed, the hard cap is an empty-feed state. Each carries an "Aktifkan Premium" CTA that opens the paywall as `TIMELINE_CAP` ("Baca timeline tanpa batas").
- **Just bought, server not caught up yet** (the RevenueCat webhook lag): no upsell may tell a buyer to upgrade or send them to buy again. Every cap modal and Premium-gate upsell shows "Premium sedang diaktifkan" / "Pembelianmu berhasil dan Premium sedang diaktifkan. Coba lagi sebentar lagi ya." instead, with only "Tutup" in a modal or "Coba lagi" in an inline state. The soft read-cap banner simply hides (`mobile-premium-entitlement`).

---

## Attestation Rejection UX

**Rejection messaging**:
- Emulator/rooted device: "Aplikasi tidak dapat digunakan di perangkat ini" + fallback manual review link

**CGNAT-aware guest error** (the per-network guest limit is hit; with attestation, #714, both the IP and the fingerprint limit):
> "Terlalu banyak permintaan dari jaringan ini, coba WiFi lain atau login"

---

## Premium Badge on Posts and Replies

- The Premium star ("Akun Premium" for screen readers) sits right after the author's name on the post row, in lists of people, the search result card, the post-detail header and each reply (`content-author-premium-badge`). It is the same icon as on the profile. The name keeps its normal colour
- A long name is shortened; the star always stays visible
- The avatar initials and the "·" on a card are hidden from screen readers. On iOS, VoiceOver reads at most five texts of one tappable element, so without this the star would push out the post's age
- A post shared into a chat shows no star: it is a copy from the moment of sharing

---

## Post Edit UX

- An edited post shows a "Diedit [relative time]" label; on post detail, tapping it opens "Riwayat edit", a bottom sheet with the full chronological history. On feed and profile cards the same label is display-only: a tap opens post detail like the rest of the card (`timeline-card-edited-badge`)
- Content version display: "Versi ke-N"
- Transactional error edge case (sub-microsecond collision): return 409 CONFLICT with "Coba lagi sebentar."

---

## Chat List (Pesan)

Pesan is a bottom-nav section between Notifikasi and Profil (mockup frame 2, `chat-bottom-nav-section`): the list is the section's body, under a title-only header with no back arrow and no bell. The Pesan item shows the number of conversations with unread messages, counted by the row rule in § Chat List Unread Badge; it reads "99+" above 99 and stays while Pesan is selected, like the Notifikasi badge. Opening a thread or "Pesan baru" covers the shell, and back returns to Pesan.

Each row shows a 44dp avatar and two lines without a divider: the partner's name with the last message's time at its end, and below it the last message with the unread count at its end (mockup frame 2, `chat-list-preview-search`, `flat-chat-and-notifications`):
- Your own message reads "Kamu: …", a shared post reads "Postingan dibagikan", and a moderator-removed message reads "Pesan ini telah dihapus". A conversation without messages shows the @username and no time. On an unread row the line is semibold.
- **Search** ("Cari percakapan") filters your conversations by the other person's name or username, never by message text. It is free. Nothing found: "Tidak ada percakapan dengan '{text}'. Coba nama atau username lain."
- **New message**: the round button opens "Pesan baru", the people you follow. A tap opens the conversation, or the one you already have. An empty list shows the same action as a button under its text.
- A conversation that was opened but never written in is listed only for the person who opened it. The other person sees it with the first message.
- The list loads 50 conversations at a time while you scroll.

---

## Chat List Unread Badge

Each Pesan row with unread messages shows an unread count badge at the end of its second line, under the time (mockup frame 2), and that time turns primary. The badge is the M3 `Badge` in `primary`, and a count over 99 reads "99+" (a screen reader hears "Lebih dari 99 pesan belum dibaca"). Unread means the partner's messages since you last had the thread open. A moderator-removed message, a partner you blocked or who blocked you, and a shadow-banned partner never add to it. Opening a thread marks it read, and so does a message that arrives while it is open. The badge is gone when you return to the list, and the list re-reads on every return. The Pesan nav item's number counts the conversations that have such a badge, so it uses the same exclusions; it is re-read on start, whenever the shell is back on screen (a foreground return, or back from a thread or "Pesan baru", which lowers it after you read a thread), on a push, and when you leave Pesan. The thread marks read only while it is on screen (`mobile-chat` § "An open thread marks the conversation read"). Whether the partner learns how far you read is § Chat Read Receipts.

---

## Chat Read Receipts

Your own messages that the partner has read show a double tick (`done_all`) next to the time below them (mockup frame 5, `chat-read-receipts`). Messages in a row share one time and one tick, and a group never mixes read and unread messages (§ Chat Thread), so the tick is true for every message above it. There is no single "sent" or "delivered" tick: a message the partner has not read and a message nobody may see receipts for both show no tick. A message still sending, or one whose send failed, never shows it. The conversation list shows no ticks.

- **One switch, both ways.** Settings › Privasi › "Tanda dibaca" ("Kalau dimatikan, kamu juga tidak melihat tanda dibaca orang lain") is on by default and free on every tier. Whoever turns it off neither sends receipts nor sees anyone's. Reads made while it was off never show later.
- **What hides the ticks.** A block in either direction, a partner shown as "Akun Dihapus" (deleted or hidden) and a partner who left the conversation all hide the ticks. Messages read before this feature shipped show no tick until the partner opens the thread again.
- **When a read counts.** The thread marks read only while it is on screen. A message that arrives while another screen is on top or the app is in the background is marked read when the thread is shown again, so a tick never claims a read nobody saw.
- **Live.** While the thread is open, the tick appears as soon as the partner reads, with no refresh. A read sends no push notification and creates no notification.

---

## Chat Thread

- **Groups.** Messages of one person in a row form a group with one time below the last one, and only that one has the small corner on the sender's side. A new day, a pause of more than 15 minutes and the border between read and unread messages end a group too.
- **Room on the other side.** A bubble takes at most 76% of the list's width.
- **The newest message stays visible** above the input when the keyboard opens. Someone who scrolled up keeps the message at the lower edge. A short thread starts at the top.
- **The input** is one pill with the send button inside. It grows to five lines, then scrolls.

(Mockup frame 5, `flat-chat-and-notifications`.)

---

## Chat Thread Header

The thread's 48dp top bar (mockup frame 5, `chat-thread-header-menu`) shows the partner's avatar, name and Premium badge, and under the name:
- the partner's city with the pin, when the profile would show one to you. It is the same public text as on their post cards and profile, under the same rule: their newest visible post's city, hidden while their account is private and you do not follow them, and hidden when either of you blocked the other. There is never a distance. The two lines grow with the system text size up to 1.35x, the most that fits the bar. Without a city the line shows the @username.
- A deleted or hidden partner shows "Akun Dihapus", with no city and no menu.

The kebab ("Opsi lainnya") holds "Lihat profil", "Blokir @{username}" and "Laporkan" once the conversation is read. "Lihat profil" goes back to the profile if you came from it, else opens it. After a block the thread stays open and readable: the send-blocked line shows at once, the city disappears, and the menu keeps only "Laporkan" for the rest of the visit.

---

## Chat Context Card UX

**Edit history navigation**:
- Tap embed → post detail at the **current content version**, with banner "Post ini sudah di-edit setelah kamu chat" if current version ≠ snapshot version
- Tap "Riwayat edit" → modal of all content versions, the version at chat initiation highlighted

**Deleted state (soft or hard)**: snapshot still renders + permanent label "Post ini sudah dihapus" (no tap-through) + author label "Akun Dihapus" if the author is tombstoned. A post its author soft-deleted renders the same way as a hard-deleted one.

---

## Post Delete UX

- Own post only (feed card in Nearby / Global, the profile's Postingan and Disukai lists, and post detail): the kebab carries "Hapus postingan" — and no "Laporkan" / "Blokir"
- Confirmation dialog: "Hapus postingan ini?" / "Postingan akan dihapus dan tidak bisa dikembalikan. Salinannya disimpan sementara untuk keperluan moderasi sesuai Kebijakan Privasi." Red "Hapus" button, secondary "Batal"
- On confirm the post leaves every list on screen at once (feeds, profile lists, search results) with no refetch; post detail pops back once the server confirms
- Failure: the card comes back at its place + snackbar "Gagal menghapus postingan. Coba lagi."

---

## Block User UX

- Kebab menu (post, reply, profile page, chat thread header): "Blokir @{username}"
- Exception: another user's cards in their profile's Postingan list carry only "Laporkan" — blocking the profile owner stays on the profile header kebab. Cards in the own Disukai list carry "Laporkan" + "Blokir @{username}"
- Confirmation modal: "Blokir @{username}? Kalian berdua tidak akan saling melihat post, profil, atau bisa memulai percakapan baru." Red "Blokir" button, secondary "Batal"
- Post-block: toast "Pengguna telah diblokir"
- Settings > Privasi > "Daftar Diblokir": list with unblock button

---

## Report UX

- Kebab menu (post, reply, profile page): "Laporkan"
- Chat thread header kebab: "Laporkan" reports the partner as a user (the profile's dialog, "Laporkan pengguna ini")
- Chat message: **long-press** a received message bubble → "Laporkan" (the chat bubble has no kebab; the long-press is the chat-surface idiom — same reason picker + note + outcome). Own/sent and already-redacted messages expose no report affordance. (`docs/06` § Report System is canonical for the four reportable surfaces incl. chat message.)
- Reason picker: "Spam", "Ujaran kebencian (SARA)", "Pelecehan", "Konten dewasa", "Misinformasi", "Lainnya"
- Optional 200-char note (placeholder: "Jelaskan lebih detail jika perlu")
- Post-submit: toast "Laporan terkirim. Tim moderasi akan meninjau."
- Reporters get no visibility into the review outcome (prevents retaliation); if an account-level action (suspension / permanent ban) was taken, the reported party gets an appeal path **from the banned sign-in screen** (suspension is session-terminating — every request and every token refresh is refused — so the appeal entry lives at sign-in, not Settings; see the `content-moderation-appeal` capability)

---

## Search UX (Premium)

- Cari is a bottom-bar section between Beranda and Notifikasi, for everyone; searching is Premium only, so Free users see the upsell in it. The section keeps its query, results and position while the app is open, and opening it does not open the keyboard (`compact-shell-bars`)
- Autocomplete: up to 5 usernames (prefix match first, then pg_trgm similarity) in a "Pengguna" block above the post results, fetched 300 ms after the last keystroke while the query looks like a username (`@` optional); a tap opens that profile. Best-effort: an empty or failed lookup just hides the block (`search-username-typeahead`)
- Query runs on Enter or after a 500ms typing pause
- The search field is the bar of the section (mockup frame 31): 48 dp at normal text size, and higher with larger text, so its text is never cut
- Result: flat rows with author, age and text (20 per page), "Lihat lebih banyak" for pagination
- Empty state: "Tidak ada postingan untuk '{query}'. Coba kata kunci lain." It names posts, because a matching user can stand right above it
- 60 queries/hour rate limit: modal "Kamu sudah mencapai batas pencarian. Reset dalam X menit."

---

## Profile / Account UX

### Profile Tabs

- Header per mockup frames 3 and 29: avatar with the actions beside it, name + Premium star, handle, bio, then "{kota} · Gabung {Bln} {tahun}" (the location is hidden when unknown or gated), then the counts "128 Postingan", "356 Mengikuti", "1.204 Pengikut" in one line (the last two open the follow lists, frame 30)
- The name is on the screen once. The own profile has no top bar and no title; when the name scrolls out of view, a bar with the name and the settings gear fades in over the list. Another user's bar has only the back arrow and the kebab, and gets the name at that same moment. The gear stays reachable when the own profile does not load
- At large text the actions move below the avatar and the counts to a second line; no label is cut or shrunk
- Tabs "Postingan" and "Disukai" on the own profile; another user's profile shows only its Postingan list (no tab row)
- Empty: "Kamu belum membuat postingan." (own Postingan), "Belum ada postingan." (another user's), "Postingan yang kamu sukai akan muncul di sini." (Disukai)
- Private (another user's effectively-private profile, viewer not following): "Profil ini privat" / "Ikuti untuk melihat postingannya." under the header, with the follow button still available; following opens the list
- Pull-to-refresh re-reads the header and the selected list; returning to the screen silently refreshes the selected list unless more pages were loaded

### Account Deletion

- "Hapus Akun" button in Settings; 30-day grace period (user can restore)
- The dialog says that old posts, replies and chat messages stay stored without the user's name (`06-Security-Privacy.md`, Anonymize/Tombstone)
- The dialog says that a Premium subscription does not stop with the account and names the store where the user cancels it (Google Play, on iPhone the App Store)
- Post deletion tombstone: "Akun Dihapus" placeholder in posts/chats/replies

### Account Recovery (None by Design)

The username page after sign-up and the in-app FAQ disclose explicitly: losing your Google/Apple account means losing access to your NearYouID account; no alternative email/phone/password recovery flow. Losing a Google account deletes nothing: the profile and posts stay visible. Deleting an Apple ID deletes the NearYouID account at once, and revoking Sign in with Apple schedules it for deletion after 30 days (`docs/06` § Apple S2S Notification Handling). The app does not mention this yet, because no build offers Sign in with Apple. That change adds the notice to both places (`docs/08` Phase 3, iOS-specific).

### Data Export

- Settings > "Unduh Data Saya"
- Confirmation: "Kami siapkan file datamu paling lama 7 hari, lalu mengabari lewat notifikasi di aplikasi. Tautannya muncul di Pengaturan dan berlaku 24 jam. Kami tidak mengirim email."
- The link is an R2 signed URL, shown as a banner in Settings. No email: the server stores no address for a user (`06-Security-Privacy.md` § Data Export Scope Matrix, Delivery)

### Manage Subscription

- Settings > "Kelola langganan" opens the subscription page of the store (Google Play, on iPhone the App Store); the subtitle names that store. The app itself cancels nothing

### Suspension UX

Suspension is **session-terminating and enforced at the auth boundary** — login does NOT succeed while `is_banned = TRUE`, and there is no in-app read-only mode or write-endpoint countdown modal (an earlier design; superseded by the shipped `auth-signin` / `mobile-appeal` model).

When `users.is_banned = TRUE` AND `users.suspended_until` is non-null (7-day suspension): sign-in returns 403 `account_banned` carrying a limited-scope appeal token and the `suspended_until` expiry timestamp. The sign-in screen shows "Akun kamu sedang ditangguhkan sementara. Kamu bisa mengajukan banding." (`signin_error_suspended`) with the "Ajukan banding" in-app appeal entry (`mobile-appeal`). Any session that was live when the suspension landed is cut off within one ~15-minute access-token TTL: every authenticated request is 403'd by the per-request `AuthPlugin` `is_banned` gate, and `POST /api/v1/auth/refresh` refuses a banned/suspended owner a new access token, with the same 403 body as sign-in. The app reacts to the first 403 `account_banned` with that refresh, so the user lands on the sign-in screen with the reason and "Ajukan banding" right away, not on a connection error. Auto-unban when the daily worker flips the flag.

When `users.is_banned = TRUE` AND `users.suspended_until IS NULL` (permanent): same sign-in 403 `account_banned`, but with no `suspended_until` value in the body (presence-vs-absence is the client's suspension-vs-permanent discriminator). The sign-in screen shows "Akun kamu telah dinonaktifkan secara permanen. Kamu bisa mengajukan banding jika menurutmu ini keliru." (`signin_error_banned`) with the same "Ajukan banding" in-app appeal entry as a suspension (`mobile-appeal`, #503). The appeal lands in the owner/admin-only `/admin/appeals` queue with `action_type = 'permanent_ban'`; approving it lifts the ban.

In both banned states the "Masuk dengan Google" button stays enabled as an in-app re-check (#648). A tap re-runs sign-in: a ban still in force refreshes the copy (an escalated suspension shows the permanent-ban text), and a lifted ban (admin unban, approved appeal, or the suspension-expiry worker) signs the user in. Repeated taps are bounded by the `/signin` per-IP limiter (10/min), whose `429` shows the "try again shortly" state.

---

## iOS Privacy Manifest (UX Implication)

When an iOS 17+ user opens the app, the system can show a popup for required reasons APIs. The app MUST have a `PrivacyInfo.xcprivacy` file declaring:
- Data collected (linked to user, used for tracking, etc.)
- Required Reason APIs used (e.g. `NSUserDefaults`, `FileTimestamp`)

User-facing: no extra consent beyond what's already handled in the Analytics & Tracking Consent Screen. The manifest file is an App Store requirement, not an in-app UX element.

---

## Material 3 Design System / Foundation

> **Canonical substrate (added 2026-06-08, `mobile-home-shell-redesign`).** Each authenticated `:mobile:app` screen so far shipped as an isolated change with no shared layout/loading/icon/copy contract, so screens reinvented their own Scaffold, loading state, dot-icons, and copy language — and drifted (a status-bar gap, lists that didn't fill, double loading indicators, broken pull-to-refresh, invisible selected labels, mixed-language tabs). This section is the durable, screen-agnostic substrate every subsequent screen (profile → following → chat → search → settings) inherits. The authoritative spec home is the `mobile-design-system` capability (`openspec/specs/mobile-design-system/`); this is the human-readable canonical reference. **Future mobile screen changes MUST cite this section rather than re-deriving these rules.**

### Single Scaffold + edge-to-edge insets

The authenticated surface applies window insets in exactly **one** place — the app section shell's `Scaffold` (`AppShellScreen`), running edge-to-edge (`enableEdgeToEdge()` in the Android entry + the shell `Scaffold`'s `contentWindowInsets`), except that on a tablet the posts of a feed run on behind the system navigation area (§ Tablet). For shell-rendered section surfaces, the shell `Scaffold`'s `topBar` slot hosts the logo bar of Beranda, and another section may start its own body with the shared `NearYouTopBar` (Notifikasi and Pesan do), which adds no inset there. No other top app bar may exist in the shell body. Root-stack **overlay** screens (e.g. `PostDetailScreen`'s back bar) own their own chrome. Every composable inside the shell body — section content, the Home feed tab host, each feed/timeline screen — is **inset-free**: it declares NO `Scaffold` and NO `TopAppBar` of its own and consumes the shell's `innerPadding` (`Modifier.padding(innerPadding)` + `Modifier.consumeWindowInsets(innerPadding)`). A Compose `Scaffold` *applies but does not consume* insets, so nesting Scaffolds re-adds the status-bar inset (the gap) and re-owns content padding (the list won't fill) — the bug this rule prevents.

#### Bars: 48 dp, and out of the way while reading

- **Top bar.** Every screen uses `NearYouTopBar` (`ui/components/`): 48 dp plus the status bar, at every font size. The title is 17 sp bold and starts at 56 dp next to a back or close button and at 16 dp without one. A long title is cut before the actions. The logo stands in the middle on Beranda and on the guest home, without a button beside it, and on the sign-in and consent pages; sign-in has the back button beside it when it was opened from the guest home. The pages of Pengaturan have a thin line below the bar, because their content scrolls under it. Screens that still use Material's bar move to this one in their own change.
- **Bottom bar.** 48 dp plus the system navigation area, five icons without visible labels: Beranda, Cari, Notifikasi, Pesan, Profil. The open section has the filled icon. A screen reader hears the section's name, that it is selected, and the badge ("3 percakapan belum dibaca"). Notifikasi has a dot, Pesan a number that grows with the font up to 130%, so that it stays whole in the bar.
- **Feed tabs.** 48 dp, text only: Sekitar with its radius ("20 km"), Mengikuti, Global. The labels are never cut or shrunk: when they do not fit at a large font, the row scrolls sideways and brings the open tab into view.
- **Hiding.** On Beranda and on the guest home the logo bar, the tabs and the bottom bar move with the finger while the feed scrolls down, and come back on the first scroll up. Let go half way, they finish within 200 ms in the last direction. They return when the user opens another feed or section, taps Beranda or comes back from another screen, and when the feed shows no list. They stay for a short feed and while a screen reader is on. Other sections keep their bar.

#### Tablet

A window counts as a tablet when its width and its height are both at least 600 dp. A phone in landscape keeps the phone layout: it is wide enough, but a side bar does not fit its height.

- **Side bar.** 80 dp wide at the start edge, below the status bar, with a thin line beside it. From top to bottom: the logo (32 dp), the five sections (28 dp icons, 56 dp targets) with the badges of the bottom bar, and the round composer button, which writes a message in Pesan. It replaces the bottom bar, the logo bar and the floating buttons, and it stays in place on every page. A tap on a section closes the open pages. A tap on the selected section with a page open brings the section back as it was, and the next tap scrolls it to the top. While a post or the profile is being written, the bar is dimmed and does not answer, so no draft is lost.
- **One column.** Every page is 600 dp wide, in the middle of the space beside the side bar, with a thin line on both sides. A post opens in the same column. The pages before sign-in have the column without lines.
- **Pesan in two columns.** From 840 dp wide, Pesan uses the whole space beside the side bar: the list (400 dp) and the open conversation next to it. The row of the open conversation is tinted, and the conversation has no back arrow. Another row replaces it at once. Without an open conversation the right side says "Pilih percakapan. Isinya tampil di sini." Back closes the conversation, and back again goes to Beranda. A profile or a post opened from the conversation takes the one column, and back brings both columns again. A narrower tablet, such as one held upright, shows the list and the conversation one at a time in the one column.
- **Movement.** A page fades in over the old one in 200 ms and fades out on the way back. Nothing slides across the window, and the side bar and the lines stand still. The feed tabs stay while a feed is read, and the posts run on behind the gesture line down to the edge of the screen.
- **Guest home.** The same side bar without badges; its items open the login sheet.

#### Radius of Sekitar

A tap on the Sekitar tab while its feed is open opens a sheet with the four positions (10, 20, 50 and 100 km). A Free viewer sees in it that the radius stays at 20 km, with the "Aktifkan Premium" button. A drag to a Premium radius goes back and shows the upsell dialog. Without location permission the tab says only "Sekitar" and opens no sheet.

#### Movement

A screen that opens slides in from the right in 250 ms over the old one, and slides out in 220 ms on back; the back gesture moves it with the finger. After sign-in or sign-out the new first screen fades in 200 ms. Sheets open in 250 ms and close in 200 ms. When the system asks for less motion, all of this is immediate.

#### Sections and feeds return as they were left

A bottom-nav section comes back as the user left it: Beranda on the same feed tab, Profil on the same tab, and every list at the same scroll position, Cari with its query and results. Each of the three feeds keeps its own position. When something new arrived in Notifikasi or Pesan meanwhile, a user at the top sees it at the top, and a user further down stays on the row they were reading; the badge says that something is new. The feeds do not reload on return. The user's own new post is the exception: Sekitar and Global then hold their first 30 posts again, so a user who was further down comes back at the end of those 30.

A tap on the item of the section that is already open scrolls the list on screen to its top (on Profil, to the profile header). It loads nothing and does not change the feed tab. The feed that is not on screen keeps its position.

These start fresh at the top: a new session (Beranda, Sekitar), a pull to refresh, a new search in Pesan, and a list that replaces a loading, empty or error state. The guest home has one section, so none of this applies to it.

#### Android back on a section

System back (button or gesture) on Cari, Notifikasi, Pesan or Profil selects Beranda as it was left, exactly like a tap on Beranda, and never an earlier section. On Beranda it leaves the app, whichever feed tab is open. A pushed screen, a sheet, a dialog and the open keyboard take back first. iOS has no system back and the guest home has one section, so neither changes.

### Material 3 icon set per destination

Bottom-nav sections, the composer FAB, and post-card affordances use **real Material 3 icon glyphs** — NOT brand-tinted placeholder dots — delivered as bundled XML vector drawables in `:shared:resources` (the `logo_brand_*.xml` idiom) accessed via `painterResource(Res.drawable.*)`, so the app ships exactly the glyphs it uses without the heavy `material-icons-extended` artifact. Canonical glyphs: bottom-nav **Home / Search / Notifications / Chat bubble / Person** (outlined when unselected, filled when selected; the search glyph, which has no filled form, gets a heavier stroke); composer **add** (`+`); composer privacy-note **shield** (`verified_user`, decorative — added by `mobile-mockup-visual-conformance` per mockup frame 6); post-card **location** (place/pin), **like** (outlined↔filled), **reply** (chat bubble), **send** (paper plane — the "kirim pesan" action after like, rendered only when the host offers it: never on the viewer's own post; `mobile-post-card-send-message`) — the post **time** renders as plain TEXT in the card's identity header (the clock glyph was removed by `mobile-timeline-card-redesign`, per mockup frames 1/19). **Exception — feed tabs are text-only**: a text label over an underline in `primary`, NO icon and NO dot; only the open Sekitar tab has a small arrow after its radius, because a tap opens the radius sheet.

### Bar icons and tab labels stay readable

The bottom-bar icons are `onSurface` on `surface` in both states; the filled icon marks the open section. The open feed tab is bold and `onSurface`, the others `onSurfaceVariant`, the radius `primary`. Every one of them has a contrast of at least 4.5:1 in light and dark, checked by `AppShellScreenTest`.

Short text elsewhere that shares a row stays whole at every system font size. The tabs of a profile and of the follow lists share one size: when one label does not fit, all of them shrink together (`TextTabRow`, `rememberSharedLabelSize`). The profile's counts keep their size and wrap: a count that does not fit moves to the next line together with its label.

### Post rows

Every feed, the guest home, the profile's lists and the search results show posts as flat rows (`mobile-post-card`, mockup frames 1 and 19): no box around a post, only a 1 dp line below it. The 40 dp avatar stands at the left; everything else starts in one column beside it.

- **One line for the author**: name, Premium star, @username, age ("Dewi Lestari ★ @dewi.lestari · 18 mnt"). When it does not fit, the username is shortened first and then left out, and only then the name. The star and the age are always whole.
- **Text** 15 sp, then the image, then one line with the pin, city, distance and "Diedit". That line wraps instead of being cut.
- **Reply, like and DM** as three icons with equal distances, 20 dp in a target of 48 dp. A count above zero stands beside its icon and changes at once with a tap on the heart. Without a DM action (own posts, the guest home) the other two keep their places.
- The menu of a row stands in its top right corner, in line with the name.

An ad is a row of the same shape, with "Bersponsor" beside its headline. People (followers, following, blocked users, new message, username suggestions) are rows of 40 dp avatar, name and username, 60 dp high, with their button at the end. The composer button is a circle in `primary`.

### Pengaturan, Undang teman, sign-in and consent

- **Pengaturan** (mockup frame 16, `mobile-settings`). Rows are at least 48 dp high: icon 22 dp, title 15 sp semibold, a text of 13 sp below it, and an arrow or a switch. About twelve rows fit on a phone without scrolling. A thin line and a bold name in `primary` ("Akun", "Premium", "Privasi", "Lainnya") start a group; a line stands before "Keluar". A tap anywhere on a row with a switch turns it.
- **Privasi & data** (frame 27). "Simpan" stands in the bar, so it is visible wherever the page is scrolled. When saving fails, the message stands directly below the bar. When it succeeds, a snackbar says "Pilihan tersimpan", once per save.
- **Pengguna diblokir** (frame 28). Only "Buka blokir" reacts; the row opens nothing. At a large font the button moves below the name, so that the name stays whole.
- **Undang teman** (frame 20, `mobile-referral`). The code and "Salin kode" share one row, the progress is one row, and "Bagikan" is as wide as the page. At a large font the second part of a row moves below the first.
- **Sign-in** (frame 13, `mobile-auth-signin`). The headline "Lihat yang terjadi di sekitarmu" of 32 sp stands in the middle of the space above the buttons, which stand at the bottom. "Sesi kamu berakhir", an error and "Ajukan banding" appear directly above the Google button, which keeps its place.
- **Consent** (frame 15, `mobile-analytics-consent`). The three choices are the same rows as in Pengaturan, with "Simpan & lanjutkan" at the bottom.

When the content of one of these pages is higher than the screen, the page scrolls and nothing is cut.

### Post detail, composer and editor

Post detail (`mobile-post-detail`, mockup frame 7) continues the row style: the post's text is 17 sp, and the same three actions stand between two lines, here with the number of replies as information instead of a button. Replies are flat rows like posts, without the @username. The reply field is one pill that holds the text, up to five lines, and the send icon.

The composer (`mobile-post-creation`, mockup frame 6) is a text field without a box that has the focus at once. Directly above the keyboard stand the privacy note and one row with the image button, "Lokasi saat ini" and the counter with its ring. Errors and the attached image stand below the text and scroll with it. Closing the composer or going back with a text in it first asks "Buang postingan ini?": "Buang" throws it away, "Lanjut menulis" keeps it. The editor (`mobile-post-editing`) looks the same and has the focus too, with the cursor behind the text; it has a title and "Simpan", and no location. When its text was changed, closing it or going back asks "Buang perubahan ini?" with the same two buttons.

"Edit Profil" (`profile-edit`, mockup frame 8) asks "Buang perubahan ini?" in the same way when the name or the bio was changed.

### States without rows

Empty, failed, blocked and redirect states look the same on the feeds, the guest home, the profile, Pengguna diblokir and Undang teman, and on the remaining lists as their screens are redesigned (`mobile-design-system` § "List states share one centered look"): an icon in a circle, a bold title of 24 sp, a text and a button, in the middle of the space between the bars. The copy stays one string; its first sentence is the title. The network error always has the crossed-out cloud and "Coba lagi". When the content is higher than the screen, it scrolls.

### Canonical list loading and refresh pattern

Every scrollable list surface distinguishes **initial load** (no content yet) from **refresh** (a reload while content already exists), and never displays two progress indicators at once:
- **Initial load** → a skeleton/placeholder presentation with at most one in-content indicator; the pull-to-refresh spinner is NOT shown. A list of posts shows grey rows in the shape of posts, from the top, without a spinner or a visible text; a screen reader hears "Sedang memuat postingan…". Other lists show a spinner over their text. The state model carries an explicit `isInitialLoad` flag (not a generic `inFlight`) that the pure projection maps to the skeleton.
- **Refresh of existing content** → the `PullToRefreshBox` indicator shows over the **retained** content list; the scrollable stays mounted (the projection keeps returning `Content`), and the in-content initial-load indicator is NOT shown. The ViewModel keeps the prior outcome and flips only a separate `isRefreshing` flag, which feeds `PullToRefreshBox(isRefreshing = …)`.
- The **empty / error / rate-limit** (non-`Content`) states are rendered inside a scrollable container (a single-item `LazyColumn`) so the pull-to-refresh gesture is recognized from them too; a refresh from a non-`Content` state retains that state (it does not flip back to the initial-load skeleton).

### Single-language Bahasa Indonesia

All user-facing labels are a single language — Bahasa Indonesia — with no EN/ID mix within a surface, all sourced via `:shared:resources` `stringResource(Res.string.<name>)`. (Feed tab labels are `Sekitar` / `Mengikuti` / `Global` to match the `Beranda` / `Cari` / `Notifikasi` / `Pesan` / `Profil` bottom-nav sections.) Runtime user-selectable language switching is **deferred** (GitHub issue [#203](https://github.com/aditrioka/nearyou-id/issues/203) `mobile-localization-language-switching`, label `follow-up`) — this rule is satisfied by normalizing the catalog copy, not by an in-app language picker.
