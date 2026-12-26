# NearYouID - Product Features

Feature specs from the user's perspective. Schemas/algorithms/implementation: `05-Implementation.md`. Security/privacy/moderation: `06-Security-Privacy.md`.

---

## 1. User Management

### Overview

- Age-gated signup: **18+ only**
- Google/Apple Sign-In (primary, platform-specific)
- Device attestation mandatory
- Auto-generated usernames from a database of Indonesian word pairs
- Free vs Premium privacy tiers
- **1 Google ID = 1 account, 1 Apple ID = 1 account; no account linking/merging in MVP scope.** Same person on Google (Android) + Apple (iOS) = two separate accounts — disclosed on the sign-in screen, at onboarding and in the FAQ.

### Age Gate (Product Flow)

**18+ only at signup** (UU PDP compliance) — **mandatory date-of-birth declaration** at onboarding, not an "18+" checkbox:

- **<18**: rejected; identifier added to the `rejected_identifiers` blocklist (anti-bypass); no user row created. User-facing: "Platform ini hanya tersedia untuk pengguna usia 18 tahun ke atas." The device then opens on the sign-in screen instead of the guest feed until a successful sign-in or a reinstall
- **18+**: normal flow.

> Verification mechanisms (incl. the Apple Declared Age Range API, available now on iOS 18+) + the blocklist: `06-Security-Privacy.md`.

### Authentication (Product Behavior)

**Primary buttons** (user-facing): Android "Masuk dengan Google" (via Android Credential Manager); iOS "Masuk dengan Apple" (mandatory per App Store policy).

**UX**: first app open then Global tab (read-only, no login); login wall on switching to Nearby/Following, opening a post or profile, search, or any write action. Emulator/rooted detection then "Aplikasi tidak dapat digunakan di perangkat ini" (user-facing) + fallback manual review link.

> JWT strategy, session management, refresh token rotation: `05-Implementation.md`. Device attestation & anti-spam: `06-Security-Privacy.md`.

### Account Recovery: Intentionally None

Losing the Google/Apple account means losing the NearYouID account — by design, disclosed explicitly on the username page after sign-up and in the in-app FAQ (`03-UX-Design.md` § Onboarding After Sign-Up). "Hapus Akun" button (user-facing) in Settings.

### User Profiles

**Premium badge** (`content-author-premium-badge`): the star next to a Premium user's name shows on their profile, in the follow lists, username suggestions and chat, and on their posts and replies: every feed and profile card, search results and post detail. It follows the active subscription. During a payment retry the user keeps Premium features but the badge is off everywhere.

**Profile screen** (`profile-post-tabs`, mockup frame 3): the header shows the avatar with the actions beside it (own profile: "Edit Profil" and Settings; another user: "Kirim pesan" and "Ikuti"), the name with the Premium star, handle and bio, then a location · join-date row ("Gabung Feb 2026"; the location is the `city_name` of the user's newest visible post, hidden when absent or when the private gate hides the list), then the Postingan / Mengikuti / Pengikut counts in one line (the post count covers the same visible set the list shows). Below the header:

- **Postingan** (every profile) — the user's posts, newest first, paginated. Another user's list is gated by the private profile: an effectively-private user's posts are listed only to followers; a non-follower sees the header and "Profil ini privat". Own cards carry "Hapus postingan"; another user's cards carry "Laporkan".
- **Disukai** (own profile only) — the posts the user liked, most recently liked first, with the same block exclusion and private follower gate as the Postingan list. It is never shown on another user's profile.

Both lists are read-only and not rate-limited; blocked pairs see the constant "user not found" state.

**Username auto-generation** at registration, once per account, from the Indonesian word-pair database: 600 adjectives × 600 nouns + 100 modifiers = 360,000 base, 36M effective combinations with a 3-part fallback. **No regenerate path** — a different handle requires Premium (next section).

**Reserved usernames**: `reserved_usernames` table, Flyway-seeded; signup checks `SELECT 1 FROM reserved_usernames WHERE username = LOWER(:candidate)` before the unique constraint. Seeds: `admin`, `support`, `moderator`, `system`, `nearyou`, `staff`, `official`, `akun_dihapus`, `deleted_user`, single-char + double-char range. Admin panel can add/remove entries (`07-Operations.md`); system seeds (`source = 'seed_system'`) are role-level immutable.

### Premium Username Customization (Premium Only) — DESIGN

> **Status: SHIPPED** (`premium-username-customization`, 2026-06-14). `PATCH /api/v1/user/username` + `GET /api/v1/username/check` are live in `backend/ktor/` (backend capability; the mobile Settings UI shipped as `mobile-premium-username`, with the proactive cooldown + downgrade banner reading the self-only `usernameLastChangedAt`, and admin oversight as `admin-premium-username-oversight`). Migration-free — `users.username_last_changed_at` + `username_history` pre-existed since V2/V3.

Premium users may replace the auto-generated username with a custom handle via Settings.

**Rules**:
- Free: no customization; attempting the flow surfaces the paywall.
- Premium: 1 change per rolling 30 days, tracked via `users.username_last_changed_at`.
- Server-side constraints:
  - Length 3 to 30 chars (stricter than the 60-char schema ceiling the auto-generator uses)
  - Charset regex `^[a-z0-9][a-z0-9_.]*[a-z0-9_]$` (dots middle-only)
  - No consecutive dots — application-layer `!candidate.contains("..")`; a single-pattern regex can't cleanly forbid it
  - Reserved-usernames check (incl. `source = 'admin_added'`)
  - Profanity + UU ITE keyword check — on hit the change is **rejected upfront** and a `moderation_queue` row (`trigger = 'username_flagged'`, `target_type = 'user'`) is inserted for admin awareness (canonical behaviour: `06-Security-Privacy.md` § Premium Username Moderation)
  - No collision with a held username or one on 30-day release hold
- **30-day release hold** (anti-impersonation): changing `oldname` to `newname` writes `oldname` to `username_history` with `released_at = changed_at + 30 days`; unclaimable until `released_at` passes.
- **Availability probe**: `GET /api/v1/username/check?candidate=foo` — 3/day per user, non-authoritative (race-safe check at PATCH time).
- **Change endpoint**: `PATCH /api/v1/user/username`, body `{ new_username }`.
- **Feature flag**: `premium_username_customization_enabled` (Firebase Remote Config, default TRUE) — kill switch if an abuse pattern emerges.

**Downgrade to Free**: custom username stays as last set (no revert to auto-generated); further changes disabled until re-subscribe. Rationale: revert would break `@mentions` in chats, notification references, and external profile links — punitive UX that hurts re-conversion.

**Re-subscribe**: customization unlocks again; the 30-day cooldown resumes from the last change (NOT reset by subscription cycle).

**Content limits**: username schema `VARCHAR(60)` (fits the auto-generated fallback with UUID suffix), Premium custom capped at 30 chars at the application layer; bio 160 chars; display name 50 chars. Any user edits display name + bio from the app's Edit Profil screen (`PATCH /api/v1/user/profile`, shipped `profile-edit`): limits are counted in Unicode code points after NFKC normalization via the shared `ContentLengthGuard` keys `user.display_name` / `user.bio`, and the text is keyword-moderated (`06-Security-Privacy.md` § Profile Text Moderation). Display names that imitate the brand, our staff or the deleted-account label are rejected (same section).

> Schema (`users`, `username_history`, `reserved_usernames`), atomic generation algorithm, customization transaction flow: `05-Implementation.md`.

### Privacy Tiers

- Free: public only, Nearby 20km fixed
- Premium: private optional (opt-in), Nearby 10/20/50/100 km

**What a private profile hides:** the user's posts are listed only to themselves and their followers, in Nearby, Global, the profile post list, other people's liked lists, search and the guest feed. Anyone can follow a private profile; there is no approval step. Name, username, bio and counts stay visible, and so does a post that is opened directly or shared in a chat.

### Suspension vs Ban

All admin actions:

- **7-day suspension**: sets `users.is_banned = TRUE` + `users.suspended_until = NOW() + 7 days` (no `token_version` bump — only the CSAM handler bumps it; see `06-Security-Privacy.md` § Suspension vs Ban); a daily worker flips `is_banned = FALSE` + nulls `suspended_until` once the window elapses.
- **Permanent ban**: `is_banned = TRUE`, `suspended_until = NULL`; no automatic unban.
- **Shadow ban**: `is_shadow_banned = TRUE`; see `06-Security-Privacy.md`.

### Privacy Downgrade Flow (Premium to Free)

> **Status: shipped** (`privacy-flip-worker`, 2026-06-17). The RevenueCat webhook schedules/clears `users.privacy_flip_scheduled_at` (private profiles, idempotent `COALESCE` on `EXPIRATION`; cleared on re-activation) and emits `privacy_flip_warning`; the hourly `/internal/privacy-flip-worker` (OIDC-gated, mounted in `Application.kt`) applies the flip + writes a `system_privacy_flip_applied` audit row. Step 5's "busts the Redis profile cache" is currently a **no-op** — profile reads are uncached, so the flip is immediately visible via `JdbcUserProfileReader`'s grace short-circuit. **Invariant (migrated from follow-up #332):** whoever adds a profile read-cache MUST bust it from the privacy-flip worker in the same flip.

When a user with `private_profile_opt_in = TRUE` downgrades to Free (grace elapse, or a RevenueCat `EXPIRATION` that no other Premium period outlasts):

1. Webhook handler sets `users.privacy_flip_scheduled_at = NOW() + INTERVAL '72 hours'` (idempotent via `COALESCE`; a deadline that passed while the account still read as premium counts as not set)
2. Inserts a `notifications` row, `type = 'privacy_flip_warning'`, scheduled deadline in `body_data`
3. Sends FCM push + in-app banner (user-facing text: `03-UX-Design.md`)
4. Re-subscribe before the deadline: handler clears `privacy_flip_scheduled_at` on the `premium_active` transition
5. Deadline elapses: the hourly `/internal/privacy-flip-worker` flips `private_profile_opt_in = FALSE` (only while `subscription_status = 'free'` — a row whose stored subscription reads premium is left OVERDUE on the admin Privacy Flip Monitor, where an owner/admin resolves it), busts the Redis profile cache, writes an audit log entry

During the 72h window the user is **still effectively private** via app-layer short-circuit (`privacy_flip_scheduled_at IS NOT NULL AND NOW() < privacy_flip_scheduled_at`) — the schema-level formula `private_profile_opt_in AND premium_status` resolves FALSE during the window, so the UX layer explicitly owns honouring the grace.

**Pending account deletion** (operator decision on [#718](https://github.com/aditrioka/nearyou-id/issues/718)): the window does not run out while a deletion is pending. It is moved to 30 days after the planned deletion, and no `privacy_flip_warning` is sent. Restoring the account starts a fresh 72 hours with the usual warning. Turning the private profile off, or re-subscribing, clears the window as usual. The deletion then records whether the account was private, and its posts stay hidden if it was (`05-Implementation.md` § Effective private).

> Worker SQL, cancellation logic, audit format: `05-Implementation.md` Privacy Flip Worker.

---

## 2. Post System

### Overview

- Text post (max 280 chars) + automatic location (device-acquired GPS; no manual selection)
- Location: coordinate + auto-derived address resolution (no manual entry)
- **Visibility model**: no author-side reach control — a post "exists" at its creation location; the viewer chooses the radius
- Quota: Free 10/day, Premium unlimited
- **Premium edit window of 30 minutes** — server-side validation, transactional atomicity, race protection
- Soft delete only — the author deletes their own post via `DELETE /api/v1/posts/{post_id}` (`204` for every well-formed id — own, someone else's, already deleted or nonexistent — so it is idempotent and anti-enumeration like own-reply delete; a malformed id gets `400`, an unauthenticated call `401`, and a banned or suspended caller the auth-boundary `403`; not rate-limited; no audit row). The row, its edit history and its reports are retained for moderation until the retention sweep (`post-deletion`), and the confirmation dialog tells the author so: "Salinannya disimpan sementara untuk keperluan moderasi sesuai Kebijakan Privasi."
- **Distance display**: floor 5km, round to nearest 1km above (7.4km shows "7km", 7.6km "8km"; actual <5km shows "5km")
- Premium can hide distance globally (number only; city name stays visible)

### Coordinate Storage Policy (Anti-Triangulation)

Posts carry 2 geography columns: `display_location` (fuzzed; Nearby derives a post's approximate position from it for the filter and the distance) and `actual_location` (precise — admin/moderation/reverse-geocoding). Posts by one author from one place share one `display_location`: a new post takes over the author's oldest one within 750m. A new place gets a shift that is deterministic per `post_id`, non-reversible without the server secret, and distributed 50-500m along bearing 0-2π uniform. The 50 m floor is load-bearing for a new shift; a post that takes over an earlier `display_location` can be closer to it, and never more than 750m away. Canonical: `openspec/specs/coordinate-jitter/spec.md`.

> HMAC-based jitter algorithm, query rules, GIST index policy: `05-Implementation.md`.

### UX Copy Strategy (Avoid Misinterpretation)

User-facing strings (kept in Bahasa Indonesia):

- Disambiguation copy "Post dari lokasi ini" (not "Orang di sekitar kamu"): the `timeline_nearby_title` string is **retained in the catalog** but **no longer rendered as a screen header** (amended 2026-06-08, `mobile-home-shell-redesign`) — Nearby became a tab in the Home section's tab row, so an in-screen header duplicated the selected **Beranda** section + **Sekitar** tab (Material 3 redundancy + a status-bar gap). Its disambiguation (posts-from-this-location vs people-around-you) moved to (a) the onboarding hint below and (b) the per-card "Diposting dari {city}" context.
- Post detail: "Diposting dari {city_name}, {relative_time}"
- Author has since moved: posts NOT hidden, NOT updated to the new location — a post is a snapshot of the location at creation, forever.
- One-time onboarding hint: "NearYouID menampilkan post berdasarkan lokasi saat post dibuat, bukan lokasi terkini penulis" — the **primary** anti-misinterpretation surface, shown on the first intro slide after sign-up (`mobile-onboarding`).

### Post Edit History (Product Behavior)

Edited posts must have an audit trail.

**Frontend**: "Diedit [relative time]" label (user-facing), on post detail and on feed/profile cards (`timeline-card-edited-badge`); on post detail, tapping it opens the "Riwayat edit" modal (user-facing), while on a card it is display-only and the card tap opens post detail — full chronological history, versions rendered "Versi ke-N" (user-facing; `ROW_NUMBER OVER PARTITION BY post_id ORDER BY edited_at`).

**Admin Panel**: full access via post detail; report-queue filter "post has edit history" for prioritized review.

> Schema (`post_edits`), transactional SQL, race-safety patterns: `05-Implementation.md`.

---

## 3. Timeline Features

Three tabs: **Nearby**, **Following**, **Global**.

### Nearby Timeline

Posts within the viewer's filter range, chronological. 4-position slider 10/20/50/100 km — Free stuck at 20km (sliding bounces back + upsell); Premium picks any of the 4.

### Following Timeline

Posts from followed users, chronological.

### Global Timeline

Posts from all of Indonesia, chronological, no location filter; city name shown under each username. Posts by private profiles appear only to their followers (§ Privacy Tiers).

- No province/island filter; no ranking/algorithm in the early phase
- Global is the entry point; Nearby and Following are home
- Guests: Global only, read-only, no login, capped 10 posts/session soft + 30/hour hard

**Status (2026-04):** authenticated `GET /api/v1/timeline/global` shipped via `global-timeline-with-region-polygons` (V11 schema + trigger, V12 552-row OSM polygon seed) — chronological feed with per-post `city_name` populated by the `posts_set_city_tg` trigger.

**Status (2026-12):** guest read-only access and its caps shipped via `guest-global-browse`. Posts by authors with a private profile are hidden from guests, who follow nobody. Device attestation for guest sessions is deferred ([#714](https://github.com/aditrioka/nearyou-id/issues/714)).

### Polygon-Based Reverse Geocoding

Runs once at post creation; result stored as `city_name`.

**Primary dataset**: BPS kabupaten/kota polygons — public domain or CC-BY (verify in Pre-Phase 1). Backup: OpenStreetMap — ODbL, attribution required if derived data is shared; internal DB use is generally safe with attribution in the Privacy Policy.

**Polygon scope**: BPS kabupaten/kota level; DKI Jakarta special-cased as 5 kotamadya + Kepulauan Seribu at kabupaten/kota level; stored in `admin_regions` (schema: `05-Implementation.md`).

**Queries use `actual_location`** (not `display_location`) — accuracy matters for administrative boundaries.

**Fallback ladder**:
1. `ST_Contains(geom, actual_location)` strict match then return name
2. If 0 matches: `ST_DWithin(geom, point, 0.0001)` (~10m buffer) + `ORDER BY ST_Distance(geom_centroid, point) ASC LIMIT 1` then return name (deterministic tie-breaker for boundary points)
3. If still 0: nearest neighbor WITHIN 50km then return name + log `fuzzy_match` flag
4. If still 0: `city_name = NULL`, display "Indonesia" or "Luar Indonesia" (user-facing)

**Enclaves/exclaves**: included in the BPS dataset. If using OSM: filter `admin_level=5 AND boundary=administrative AND place != island`. Manually spot-check 10 complex kabupaten in Pre-Phase 1.

**Maritime**: sea points within 12 nautical miles of a coastal kabupaten's shoreline are assigned to it — the import script buffers coastal polygons by that 12nm (~22km) maritime extension; EEZ/international waters then `city_name = NULL`.

**Cache**: Redis key `geocode:{geocell:<lat2dp>_<lng2dp>}`, TTL 30 days; the `{geocell:...}` hash tag enforces Upstash cluster co-location consistency with other keys (key format standard: `05-Implementation.md`). Pre-warm top 100 popular cities in Pre-Phase 1. LRU eviction, cap 100k entries (~10MB).

### Shared Timeline Mechanics

- Cursor-based pagination, 20-50 posts/page; **cursor format**: base64-encoded `{created_at_microsec}:{post_id}` tuple, stable secondary sort by `post_id`
- PostGIS radius filter + GIST index on `display_location` (Nearby only; Global and Following skip the spatial filter). Nearby filters and measures from a post's approximate position, a cell of about 1.1 km
- Private profiles: Nearby and Global leave out a private author's posts unless the viewer follows them (§ Privacy Tiers); the page is filled with the next posts, so it is not shorter
- Scroll limit: two layers, soft per-session + hard rolling per-hour (Business Model, `01-Business.md`)

> Composite indexes, cursor SQL pattern, Global timeline query, Redis session tracking: `05-Implementation.md`.

---

## 4. Social Features

- Follow/unfollow with relationship tracking (`follows` table)
- Like: **Free 10/day, Premium unlimited**; both tiers cap 500/hour burst (anti-bot). Stored in `post_likes`.
- Reply: Free 20/day, Premium unlimited; does not count toward post quota; max 280 chars; flat (no nested reply-to-reply threading in MVP). Stored in `post_replies`.
- Real-time notifications (FCM push, DB-persisted in `notifications`)

Authoritative limits table + rationale: `01-Business.md` § Freemium Tiers / § Free-Tier Write Quota Summary / § Content Length Limits.

### Block User (MVP, Free & Premium)

Block from the profile page or a post/reply context menu.

**Block effect** (symmetric):
- Neither party sees the other's posts, replies, or profile while signed in. **Limit:** a block cannot reach a guest, because a guest has no account. A blocked person who signs out can still read public posts in the guest Global feed; only a private profile (Premium) hides posts from guests
- Blocked user cannot initiate a DM to the blocker; existing conversations remain visible in history, but no new messages can be sent
- Like/reply history preserved (audit integrity) but hidden from each party's timeline/profile
- Follow relationships (both directions) auto-removed on block
- Notifications from a blocked user: suppressed

**UX**: "Blokir" button (user-facing) in the post kebab menu + profile; confirmation modal; "Daftar yang diblokir" (user-facing) in Settings with an unblock path.

**Rate limit**: 30 block/unblock actions per hour per user (anti-flip-flop abuse).

> Schema `user_blocks`, query rules, view integration: `05-Implementation.md`.

### Report System

One-tap report from a post and profile; recorded in `reports` with reporter, target entity type (post/reply/user), reason category, free-text.

**Auto-hide**: 3 unique reporters (accounts >7 days old) then auto-hidden pre-review.

**Moderation queue**: auto-hidden posts + flagged content queue in `moderation_queue` for admin review.

> Schemas `reports` + `moderation_queue`: `05-Implementation.md`.

### Notifications (DB-Persisted)

Real-time in-app notification list backed by `notifications`; FCM push triggers the client to fetch it.

- Event types (canonical: `notifications.type` CHECK constraint — 13 values at V10, 14 since V40): `post_liked`, `post_replied`, `followed`, `chat_message`, `subscription_billing_issue`, `subscription_expired`, `post_auto_hidden`, `account_action_applied`, `data_export_ready`, `chat_message_redacted`, `privacy_flip_warning`, `username_release_scheduled`, `apple_relay_email_changed`, `appeal_decided` (V40; in-app only). Writers per type: see the `05-Implementation.md` § Notifications Schema catalog.
- Read state per notification (`read_at` timestamp)
- Retention: 90 days, auto-purge via weekly cleanup worker

> Canonical CHECK + per-type `body_data` JSON: `05-Implementation.md` § Notifications Schema.

### Search (Premium, Month 1+)

Searches post content + usernames. **Implementation**: PostgreSQL full-text search (`tsvector`) + `pg_trgm` fuzzy matching, GIN index.

**Scope**: post content from users NOT private + NOT shadow-banned + NOT blocked; usernames exact + fuzzy; global (all of Indonesia); no location filter (MVP).

**Rate limit**: 60 queries/hour Premium (abuse prevention).

**Username typeahead**: as a Premium user types a username-shaped query, up to 5 matching users (same shadow-ban / block / private rules as the post results) appear above the results; a tap opens the profile. Own limit of 300 lookups/hour, so typing never spends the search budget (`docs/05` § Search Implementation).

**Not part of this feature**: filtering one's own conversations by name or username in Pesan. That is free and has no rate limit (`docs/03` § Chat List (Pesan)).

**Re-index trigger** (deferred to Month 6+, when the Redis search-result cache lands per `docs/05-Implementation.md` § Search): async job on every shadow ban / block / unban applied — needed only once a results cache exists to invalidate. Pre-cache, the view-based shadow-ban filter (`visible_posts` / `visible_users`) plus GIN auto-maintenance handle correctness inline.

> FTS schema, query pattern, index definition: `05-Implementation.md`.

---

## 5. Direct Messaging (1:1 Chat)

### Strategy

Supabase Realtime **Broadcast mode** pre-swap (Months 1-14), Ktor as the authoritative publisher; swap to Ktor WebSocket + Redis Streams when cost triggers are hit (Month 15+). **Broadcast rationale**: much lower cost (RLS evaluates once per subscribe, not per message); alignment with the Ktor-as-publisher pattern smooths the post-swap migration to Ktor WS.

### Chat Flow (Pre-Swap Period, Product-Level)

```
Client A sends message via REST
  ↓
Ktor validates quota & permission (incl block check)
  ↓
Ktor persists to Postgres
  ↓
Ktor broadcasts via Supabase Realtime
  ↓
Client B (subscribed) receives and renders
  ↓
Client B fetches history via REST to resync if needed
```

> Full technical flow, RLS policies, schemas, failure handling: `05-Implementation.md`.

### Spec

- **Chat context card** (post embed): stores `embedded_post_id` + `embedded_post_snapshot JSONB` + `embedded_post_edit_id` at chat initiation
- Persistence: all messages stored in Postgres
- Quota: Free 50/day, Premium unlimited; message content max 2000 chars
- Block enforcement: blocked user cannot initiate a DM; existing conversations keep visible history but sending is rejected with 403 + user-facing "Tidak dapat mengirim pesan ke user ini."
- Thread header (`chat-thread-header-menu`, mockup frame 5): the partner's city, with no distance, under the profile's rule (newest visible post's city; hidden for a private account you don't follow; also hidden when either side blocked the other). It is the one place outside a post or profile where a person's city shows; the exception is recorded in `openspec/project.md` § Key Architectural Decisions, "Coordinate fuzzing". The header menu offers "Lihat profil", "Blokir" and "Laporkan" (a user report). After blocking from it the thread stays readable, with sending blocked.
- Read receipts (`chat-read-receipts`, mockup frame 5): a double tick on your own messages the partner has read, live while the thread is open. One switch in Settings ("Tanda dibaca", on by default, every tier) works both ways: whoever turns it off neither sends nor sees receipts. A block either way, a deleted or hidden partner and a partner who left hide them; reads send no push and create no notification. UX: `03-UX-Design.md` § Chat Read Receipts.

### Embedded Post Behavior

**Snapshot policy**:
- At chat initiation from a post: copy `{content, location_display, city_name, author_display_name, author_username_at_embed_time, created_at, edited_at_at_embed_time}` into `embedded_post_snapshot`
- Post edit: snapshot NOT updated (version pinning via `embedded_post_edit_id`)
- Post soft-delete: the message-list read projects `embedded_post_id` as null (the FK column itself is untouched), so the snapshot renders with the same deleted state as a hard delete: permanent label (user-facing) "Post ini sudah dihapus" and no tap-through (`chat-embedded-posts`)
- Post hard-delete: `embedded_post_id` SET NULL via FK; snapshot still renders + permanent label (user-facing) "Post ini sudah dihapus" + author label "Akun Dihapus" if the author is tombstoned

**Edit history navigation**:
- Tap embed then redirect to post detail at the **current content version**, with banner (user-facing) "Post ini sudah di-edit setelah kamu chat" if current ≠ snapshot version
- Tap "Riwayat edit" (user-facing) then a modal of all content versions, the chat-initiation version highlighted via `embedded_post_edit_id`

**Storage growth monitoring**: snapshot ~500 bytes/message; compress JSONB if >200 bytes/message (gzip at application layer); archive messages >6 months old to R2 if Supabase DB size approaches 60% of cap.

**Encryption**: in transit — HTTPS (REST) + WSS over TLS (Supabase Realtime), both mandatory in production; at rest — Supabase Pro database-level encryption; **not E2E** — admins can read for moderation appeals (transparently documented in the Privacy Policy + explicit onboarding disclaimer, repeated in the in-app FAQ).

---

## 6. Premium Media Upload (Image, Month 6+) — BUILT, SWITCHED OFF

> **Status: the code exists and is switched off** by `image_upload_enabled` (default FALSE; `POST /api/v1/images` then answers 403). Built: the upload endpoint, the Cloudflare Images client, the Vision Safe Search check, the quota and the ledger (`premium-image-upload`), the attach button in the app (`mobile-image-attachment`), the admin-triggered `/internal/csam-webhook` handler (`csam-detection`) and the clean-up of unattached images (`orphan-image-cleanup`). Not built: hiding the attach button while the flag is FALSE, the 40/50 soft-warning toast, deleting the image of a hard-deleted post, the Cloudflare Worker that forwards a 451, the inbox parser, and the delivery monitoring below.

### Feature Flag Gating

Built during Phase 4 (Weeks 14-16), released to users in Month 6. Gated via:

- **Firebase Remote Config flag** `image_upload_enabled` (boolean, default FALSE)
- Backend (two-step — `premium-image-upload-pipeline`): `POST /api/v1/images` (multipart) uploads → Safe Search → Cloudflare store → returns `{ image_id, delivery_url }`; then `POST /api/v1/posts` accepts the owner-validated `image_id` to attach (bound to the uploader via the `image_uploads` ledger). The `POST /api/v1/images` endpoint rejects 403 if the flag is FALSE
- Mobile UI: the attach button stays visible while the flag is FALSE; the upload then answers `image_upload_disabled` and the composer says that images are not available yet
- Admin Panel toggle to flip the flag (audit-logged)
- Pre-Month 6 launch rehearsal: enable in the internal QA build variant, dogfood 2 weeks before public enable

### Storage & Processing

**Cloudflare Images** — auto-generated variants, format negotiation (WebP/AVIF), built-in global CDN. R2 retained for non-image files (future video/audio post-MVP).

**Delivery via custom subdomain** `https://img.nearyou.id/...` — sits in the `nearyou.id` zone, which already has the CSAM Tool enabled, so the delivery path is CF-cached and auto-scanned.

**Pre-Phase 1 verification**: confirm the exact CF Images URL structure with a custom subdomain (default `/cdn-cgi/imagedelivery/<account_hash>/<image_id>/<variant>`; CF Images also offers "Custom Image URLs" for a cleaner path); document the final format in the Version Pinning Decisions Log.

### CSAM Detection

**Cloudflare CSAM Scanning Tool** (free, zone-level): automatic fuzzy hash scan on cached images as they enter the cache, matched against NCMEC + partner NGO lists. On match: blocks the URL (HTTP 451) + daily email notification; Cloudflare files third-party reports to NCMEC automatically.

**Important: the CF CSAM Scanning Tool does NOT emit webhooks.** The downstream `/internal/csam-webhook` handler must be invoked by one of (full detail: `04-Architecture.md`):

- **Primary (MVP)**: admin reviews the CF email notification in the Admin Panel and triggers the handler manually by pasting the matched URL / image_id.
- **Automated Phase 2+**: a Cloudflare Worker attached to the `img.nearyou.id` route watches for `451 Unavailable For Legal Reasons` responses and POSTs to `/internal/csam-webhook`.
- **Alternative (deferred)**: a daily Cloud Run Job parsing the inbound email via IMAP or the email provider API.

**Pre-launch verification in Pre-Phase 1**:
1. Set up `img.nearyou.id` as a CNAME to the Cloudflare edge
2. Enable the CSAM Scanning Tool on the `nearyou.id` zone via Dashboard > Caching > Configuration
3. Verify email for match notifications
4. Upload sample legal test content via Cloudflare Images, request via `img.nearyou.id/...`, verify it appears in the CF Images dashboard and scan log
5. Document the SOP (incl. the admin-triggered handler invocation flow)

### Explicit Content Upfront

Google Cloud Vision Safe Search at upload time blocks adult/violent content before it enters the cache. Pay-per-image (verify actual rate in Pre-Phase 1).

### Image Upload Flow (Product View)

```
Step 1 — POST /api/v1/images (multipart, 5MB max, compressed client-side)
  ↓
Ktor: image_upload_enabled flag (Redis-cached 30s, fail-closed) → Premium gate →
      1/60s throttle + Premium 50/day quota (consumed at attempt)
  ↓
Ktor: streamed 5MB size guard + image/* content-type allowlist
  ↓
Ktor: Google Cloud Vision Safe Search scan (sync, ~200-500ms)
  ↓ (if adult OR violence OR racy is LIKELY or VERY_LIKELY: REJECT upload, 422)
  ↓
Ktor: upload to Cloudflare Images API
  ↓
Ktor: INSERT INTO image_uploads (status 'uploaded')
  ↓
Return 201 with { image_id, https://img.nearyou.id/... delivery_url }
  ↓
Step 2 — POST /api/v1/posts { content, lat, lng, image_id }
  ↓
Ktor: validate image_id is caller-owned + unattached (image_uploads), then INSERT
      the post with posts.image_id + flip ledger 'uploaded' → 'attached' (same tx)
  ↓
(async, separate path)
Client views image then the request hits CF edge at img.nearyou.id
  ↓
CF cache + CF CSAM Scanning Tool fuzzy hash match against NCMEC
  ↓ (on match)
CF: block URL (HTTP 451) + daily email notification to admin address
  ↓
Admin receives CF email + reviews in Admin Panel (or CF Worker auto-forwards 451 to the handler in Phase 2+)
  ↓
/internal/csam-webhook handler executes:
  - Mark affected post as hard-deleted + audit log
  - Ban user permanently + increment token_version (kick sessions)
  - Cascade delete user's other posts (abundance of caution)
  - Archive metadata to csam_detection_archive (90-day preservation)
  - Admin panel notification for review
  - Queue Kominfo report
```

> CSAM archive schema, Kominfo reporting SOP, encryption approach: `06-Security-Privacy.md`.

### Hard Limit Policy

| Limit | Value |
|-------|-------|
| Max images per post | 1 |
| Max image uploads Premium | 50/day |
| Max file size | 5MB (guarded client + server, client auto-compresses) |
| Upload throttle | 1 per 60 seconds per user |
| Free tier | 0 image uploads |

### Delivery Optimization (mandatory for cost control)

- Single-variant delivery via `<img srcset>` (saves ~50% delivery cost)
- Stricter lazy-load: no thumbnail preload during timeline scroll, only on-screen render (cuts ~30%)
- Aggressive caching: `Cache-Control: public, max-age=31536000, immutable`

### Monitoring

- Daily cost alert in the Cloudflare dashboard
- Per-user delivery tracking
- Anomaly detection: delivery >5x baseline per user then auto-flag (baseline rolling 30-day per user; users <30 days use global avg)
- CSAM detection count (expected near-zero; any positive triggers urgent admin review)

### Moderation Flow (Human-in-the-Loop)

| Stage | Trigger | Detection | Decision | Execution |
|-------|---------|-----------|----------|-----------|
| Upfront block | Vision Safe Search adult/violent/racy `LIKELY` or `VERY_LIKELY` (categorical `Likelihood`, not a 0–1 score; racy in the reject set per `premium-image-upload-pipeline` design D2 — relaxing racy to log-not-block is a post-launch tunable) | Auto | Auto | Auto reject upload (422) |
| Soft warning | User at 40/50 uploads today | Auto | Auto | Auto in-app toast |
| Daily limit | Upload number 51 | Auto | Auto | Auto modal reject |
| CSAM positive | CF CSAM Scanning Tool match (URL blocked + daily email) | Auto block + admin notify | Admin-triggered handler (or CF Worker auto-forward in Phase 2+) | Auto block URL + ban user + cascade + archive |
| Anomaly alert | Delivery >5x baseline or unusual upload pattern | Auto | Manual (Oka) | Auto alert admin |
| Suspend 7 days | Admin decision | Auto flag | Manual (Oka) | Auto kick session + `suspended_until` set |
| Permanent ban | Admin decision, last resort | Auto flag | Manual (Oka) | Auto sticky ban |

**Image lifecycle**: hard-deleting a post does **not** delete its image in Cloudflare Images yet (`scheduled-retention-cleanup`); CSAM-flagged images stay in the archive 90 days (preservation obligation).
