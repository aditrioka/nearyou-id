# NearYouID - Security, Privacy & Compliance

Device attestation, content moderation, CSAM handling, privacy compliance (UU PDP), age gate (18+ only), shadow ban, analytics consent, and internal endpoint security.

---

## Age Gate (UU PDP Compliance, 18+ Only)

18+ only; enforced in the signup flow and by a DB CHECK constraint on `users.date_of_birth`.

### Signup Policy

- **Mandatory date-of-birth declaration** at onboarding (not an "18+" checkbox)
- **<18**: rejected — user-facing: "Platform ini hanya tersedia untuk pengguna usia 18 tahun ke atas." The hashed identifier is inserted into `rejected_identifiers` (reason = `age_under_18`); no `users` row is created and the DOB is NOT stored.
- **18+**: normal flow, `users` row created with `date_of_birth` recorded.

### Under-18 Bypass Prevention (`rejected_identifiers`)

Schema: `05-Implementation.md`. An under-18 rejection retains only the identifier hash + type — no DOB, email, or personal data. Every signup attempt pre-checks this table; a hit returns the same user-facing message without confirming the rejection reason. This blocks trivial DOB-shopping retries without creating any under-18 data store. The app also remembers on the device that a sign-up was refused, with no reason, and stops opening on the guest feed (`mobile-guest-browse`).

### Verification

- Self-declared DOB + consistency check vs Google/Apple account birthday (if exposed via API)
- **Apple Declared Age Range API**: available on iOS 18+ (publicly shipped, not a future capability); use as cross-check where the user consented at the OS level
- Google Play Families SDK (Android): account categorized as kid → signup rejected
- DB backstop: `CHECK (date_of_birth <= CURRENT_DATE - INTERVAL '18 years')` on `users`

### Storage

- `users.date_of_birth DATE NOT NULL` (stored only for accepted 18+ users; audit + consistency)
- DOB access restricted (admin only, audit logged)

---

## Analytics & Tracking Consent (UU PDP)

UU PDP articles 20-22: personal data processing requires explicit consent for non-essential purposes.

### Consent Categories

Stored in `users.analytics_consent JSONB`:

```json
{
  "analytics": false,
  "crash": true,
  "ads_personalization": false
}
```

- `analytics`: Amplitude, product analytics
- `crash`: Sentry crash + error reporting
- `ads_personalization`: AdMob personalized (also covered by UMP)

### Defaults

All three are prompted at the onboarding consent screen; `analytics` + `ads_personalization` default OFF (opt-in model), `crash` defaults ON (opt-out model — essential for bug fixes, still declinable).

The server value is authoritative across devices. The client keeps a device mirror for its synchronous gates:
- A new session (sign-in or sign-up) clears the mirror.
- Sign-in and Settings entry refill it from `GET /api/v1/user/consent`.
- A V2-default value is never written into an empty mirror, so an account that never confirmed consent is still re-gated (`consent-read-reconcile`).

### Enforcement

- Amplitude: check `analytics_consent.analytics` before firing; silently suppress if FALSE
- Sentry: on decline, client-side `Sentry.close()` for the session; backend skips error enrichment with user_id
- AdMob: UMP SDK handles IAB TCF 2.2 consent + server-side `ads_personalization` check
- **Login history (`login_events`) is NOT analytics**: it is essential security / anti-abuse data (account security + referral anti-abuse) processed under a **legitimate-interest** basis, so it is **always collected on authenticated sign-in / refresh, regardless of the `analytics` toggle** (UU PDP arts. 20–22 reserve consent for non-essential purposes; security / fraud-prevention is a recognized legitimate-interest purpose). It is disclosed as a security-purpose processing activity in the Privacy Policy, retained 90 days (§ Retention Policy "Session trail"), exported to the user (§ Data Export Scope Matrix "Session history"), and erased on account deletion (§ Account Deletion cascade). It replaces the consent-gated client `session_start` event as the referral app-sessions signal (`login-history-tracking`).

### User Can Change Anytime

Settings > Privasi > "Privasi & data" (user-facing). Toggles apply immediately to future events; past events remain at the vendor. "Hapus Akun" does not remove them either: the hard-delete worker contacts neither Amplitude, Sentry nor RevenueCat. Deleting them is manual work in each vendor's own dashboard.

---

## Device Attestation — DESIGN

> **Status: DESIGN — no code today.** `:infra:attestation` is unscaffolded, signup does not invoke Play Integrity / App Attest verification, and the `attestation_mode` / `attestation_bypass_google_ids_sha256` Remote Config keys have no consumer in `SignupService.kt` yet. **Decided sequencing (2026-10-03, `docs/08` Open Decision #36/#37):** build `:infra:attestation` before the Android release in **`warn` mode** (Play Integrity verdicts recorded, nothing rejected; false-positive data from the seed cohort before anyone is locked out), flip to `enforce` on data; App Attest is apple-paid lane. The posture below is the target `enforce` design.

**Mandatory at registration + sensitive operations**:

- Android: Play Integrity API (Classic for signup, Standard for frequent ops), token verified via Google public key
- iOS: App Attest, attestation + assertion verified via Apple root cert
- Reject signup if: emulator, rooted/jailbroken, debuggable, tampered APK/IPA, invalid attestation signature

### Play Integrity Quota Management

- Default quota 10,000 verdicts/day, Google-enforced
- Pre-Phase 1: submit a formal quota increase request (linked Cloud project, target 100k/day, processing up to 1 week)
- Judicious use: Classic only for signup + sensitive ops (account delete, session kick); Standard for frequent attestation (post creation, account <7 days old); cached verdict TTL 1 hour in Redis for regular authenticated requests
- Cache bypass only on a high-risk signal (IP jump, anomaly)
- Monitor daily quota; budget the paid tier in the cost model when MAU >50k and verdicts approach 100k/day

### Attestation Bypass Infrastructure (QA team + beta tester)

- Firebase Remote Config `attestation_mode`: `enforce` | `warn` | `off`
- Whitelist `attestation_bypass_google_ids_sha256`: SHA256 Google IDs of QA accounts
- Android build variants: `production` (enforce), `qa` (off default), `debug` (off)
- iOS build config: production vs internal test (TestFlight internal)
- Every bypass event audit-logged for traceability

### Attestation False-Positive Fallback

Legitimate devices that fail attestation (custom ROM, LineageOS non-root, older HW) get manual review via the support form; the tolerance threshold is Remote Config-tunable. After N persistent failures on one identifier across different sessions, the server inserts it into `rejected_identifiers` (reason = `attestation_persistent_fail`) against attestation-bypass brute force.

---

## Anti-Spam Strategy (Defense-in-Depth)

**Mandatory layers**:

1. **Device attestation** at registration + sensitive operations — `warn` mode first, `enforce` data-triggered (reject list, quotas, QA bypass whitelist: § Device Attestation — DESIGN; `docs/08` Open Decision #37).
2. **Per-identifier signup rate limit**: max 3 signup attempts per Google/Apple ID hash per 24 hours; attestation fail + signup attempt from the same identifier → permanent block via `rejected_identifiers`.
3. **Behavioral flag for new accounts (<7 days)**: write-operation rate limit 50% of normal; attestation re-checked at post creation (lightweight assertion).
4. **One identifier = 1 active account.** Ban is sticky at the identifier level; Google + Apple = 2 separate identifiers, 2 separate accounts (no linking by design).
5. **Shadow ban capability** (§ Shadow Ban).
6. **Device fingerprint: best-effort correlation signal, NOT primary defense.** The mobile `SignInRequest` / `RefreshRequest` bodies carry `device_fingerprint_hash` only once platform attestation (Play Integrity / App Attest) ships fingerprint generation; until then the field is omitted (spec-optional per `auth-signin`) and refresh-token rows persist `device_fingerprint_hash = NULL`. Lands with the mobile attestation integration ([`docs/08-Roadmap-Risk.md`](08-Roadmap-Risk.md) § Phase 3).

---

## Account Security

- Input validation on every endpoint. All content-length limits + rationale: `01-Business.md` § Content Length Limits.
- HTTPS enforced in production for REST; WSS/TLS for Supabase Realtime
- Google/Apple ID hashed in logs
- Device fingerprinting (correlation signal only)
- Attestation verification at sensitive operations

### Account Recovery: Intentionally None

Losing the Google/Apple account means losing the NearYouID account — by design, disclosed explicitly on the username page after sign-up and in the in-app FAQ. A user-facing "Hapus Akun" button lives in Settings.

### Account Linking Policy (MVP)

No Google↔Apple merging/linking: a user with both has 2 separate NearYouID accounts. Tradeoff: simplicity + identifier ban stickiness outweigh convenience; re-evaluate post-MVP if user request volume is significant.

### Apple S2S Notification Handling

Two Apple-originated account deletion flows, distinguished by `deletion_requests.source`:

- **`consent-revoked`** (user revoked Sign in with Apple): standard user-initiated deletion intent — `deletion_requests` row with `source = 'apple_s2s_consent_revoked'`, `scheduled_hard_delete_at = NOW() + 30 days`; cancellable during the grace window like a normal deletion; sessions kicked immediately (`token_version++`).
- **`account-delete`** (user deleted their Apple ID entirely): Apple-required immediate action, no grace — row with `source = 'apple_s2s_account_delete'`, `scheduled_hard_delete_at = NOW()`, AND a one-shot tombstone+cascade job enqueued synchronously before responding 200 to Apple; the daily worker backstops synchronous failure via `deletion_requests_immediate_idx`. Cannot be cancelled.

The same endpoint also handles `email-disabled` / `email-enabled` (relay-email state mutation only, no deletion-request row): update the `users.apple_relay_email` flag + insert a `notifications` row with `type = 'apple_relay_email_changed'`.

All land at `POST /internal/apple/s2s-notifications` (OIDC-exempt; Apple JWT signature verified against Apple JWKS, `aud` claim = bundle ID, dedup via `transaction_id`). Handler verification + deletion-request source semantics: `05-Implementation.md` Apple Sign-In Specifics.

---

## Content Moderation

### Text Moderation (Multi-Layer)

1. **Manual keyword blocklist**: profanity, slurs, scam patterns
2. **UU ITE content categories**: SARA (suku/agama/ras/antargolongan), defamation, incitement patterns
   - Indonesian-specific wordlist, AI + manual review (Pre-Phase 1 budget 1 day)
   - Higher threshold: Remote Config-tunable `moderation_match_threshold` (default 3) → soft flag to the moderation queue (not auto-hide)
   - Quarterly review cadence with legal advisor
3. **OpenAI Moderation API (Layer 3 toxicity classifier)**:
   - Free tier: no per-call cost on the Moderation endpoint; OpenAI default rate limits apply (~1000 RPM for free-tier accounts)
   - **Vendor history**: the original capability spec (Phase 2 §16 plan) targeted Google Perspective API; mid-implementation Perspective announced sunset (end-of-2026, signups closed Feb 2026), so the vendor pivoted to OpenAI Moderation (`openspec/changes/archive/<timestamp>-text-moderation-perspective-api-layer/proposal.md` § Vendor Swap Amendment). Remote Config flag names + capability name + V9 SQL trigger string retain historical "perspective" branding (operator-facing or schema-fixed); the Kotlin code surface + Sentry events + Redis cache scope are vendor-agnostic (`layer3_*`).
   - Model: `omni-moderation-latest` (GPT-4o-based, multimodal-capable; we use text only)
   - Categories: `harassment`, `harassment/threatening`, `hate`, `hate/threatening`, `illicit`, `illicit/violent`, `self-harm`, `self-harm/intent`, `self-harm/instructions`, `sexual`, `sexual/minors`, `violence`, `violence/graphic` (13 categories, slash-separated subcategory names preserved as Map keys)
   - Scoring: `score = ModerationScore.maxScore() = max(categoryScores.values)` — the per-call max across all 13 categories. Threshold comparisons are STRICTLY greater-than: boundary value `0.80` falls in the FlagOnly band (NOT AutoHide); `score ≤ 0.6` returns NoAction.
   - Score `> 0.8`: auto-hide (`posts.is_auto_hidden = TRUE`) + `moderation_queue` row with `trigger = 'perspective_api_high_score'` (V9 enum value retained as historical artifact)
   - Score `> 0.6` AND `≤ 0.8`: flag to `moderation_queue` only
   - Firebase Remote Config thresholds: `perspective_api_high_score_threshold` (default 0.8), `perspective_api_flag_threshold` (default 0.6), both clamped to `[0.0, 1.0]` on every read
   - User content goes to a third party (OpenAI, US-hosted) — flag for the Pre-Launch Privacy Policy / RoPA update; UU PDP cross-border transfer (Pasal 56) requires Tier 2 (SCC / DPA — OpenAI publishes a DPA) OR Tier 3 (explicit consent in signup flow)
   - Indonesian: omni-moderation explicitly benchmarks Indonesian as top-performing alongside Spanish/German/Italian/Polish/Vietnamese/Portuguese/French/Chinese/English (per the launch announcement) — a step up from Perspective's "partial ID support" caveat
   - Kill switch: feature flag `perspective_api_enabled` (name historical; toggles the OpenAI Moderation dispatch)
4. **Month 6+ scope (if MAU >10k)**: dedicated ID-language moderation (Meta XLM-R open model self-host, or Hive Moderation paid)

> Keyword list storage, hot-reload, and matching engine: `05-Implementation.md` "Content Moderation Keyword Lists". Profanity list is admin-editable via the Admin Panel (audit-logged); UU ITE list reviewed quarterly with the legal advisor. Layers 1 and 2 match every content type (posts, replies, chat, post edits, profile text, usernames) in NFKC form with invisible characters removed — zero-width spaces, bidi controls, BOM, soft hyphens, ZWJ, the other default-ignorable code points and non-whitespace control characters — and also in display order when a bidi control is present, so a keyword cannot be hidden by splitting it with an invisible character or by drawing it through a right-to-left override (#621). The stored text keeps those characters.

### Endpoint Flow

```
POST /api/v1/post
→ length validation (280 chars max)
→ Layer 1: profanity blocklist (sync) — match → 400 REJECT pre-INSERT
→ Layer 2: UU ITE category check (sync, threshold per moderation_match_threshold) — match → soft-flag (INSERT proceeds, moderation_queue row inserted, no is_auto_hidden flip)
→ Insert post (Layer 1 + 2 passed)
→ Layer 3: OpenAI Moderation API (async post-INSERT, 3000ms timeout regional baseline for asia-southeast1, fail-open) — score >0.8 → set is_auto_hidden = TRUE + insert moderation_queue row (visible to author, hidden from timeline until reviewed). 3000ms budget covers the bimodal Singapore → OpenAI US TTFB distribution (measured 2026-05-11: ~40% at 550-700ms, ~40% at 1500-1550ms slow path, ~20% gateway-timeout outliers at 15s+). Constructor-tunable via `analyzeTimeoutMillis` on `DefaultLayer3Moderator` for non-Singapore deployments.

**Cloud Run deployment requirement — `--no-cpu-throttling` is MANDATORY for any environment running Layer 3.** Default request-based CPU billing throttles CPU to ~5% when no inbound request is in flight; Layer 3 dispatch is fire-and-forget AFTER the 201 response, so it runs on throttled CPU and every async operation (Redis cache lookup, TLS handshake to OpenAI, response body parse) takes ~20x longer. Empirically (issue [#88](https://github.com/aditrioka/nearyou-id/issues/88) iter 14 vs iter 15 staging data): identical Redis `isEnabled()` calls measured 5-16ms during user requests vs 2800-7400ms on a background heartbeat timer — a 1000x slowdown purely from CPU throttling. Without the flag, Layer 3 dispatches timeout 100% on the 3000ms budget; with it they complete in 300-1200ms total (matching the raw-curl baseline from a one-shot CRJ in the same region). Staging applies the flag in [`.github/workflows/deploy-staging.yml`](../.github/workflows/deploy-staging.yml); production deploy MUST mirror. Trade-off: instance-based billing charges for CPU continuously (~+\$15-25/mo per always-on instance) — the documented Cloud Run pattern for post-response background work ([Cloud Run gets always-on CPU allocation](https://cloud.google.com/blog/products/serverless/cloud-run-gets-always-on-cpu-allocation)).
```

**Post edits are re-moderated (shipped, `premium-post-editing`).** `PATCH`-editing a post re-runs the same pipeline — Layer 1 reject → 400 pre-write; Layer 2 flag → `moderation_queue` row in the edit transaction; Layer 3 dispatched async after commit on the new content — so an edit cannot launder clean-at-create→toxic-after-edit content past create-time moderation. Authoritative: `openspec/specs/post-editing/spec.md` § "Edited content is re-moderated before it is persisted"; transaction shape: `05-Implementation.md` § Transactional Atomicity.

### Legal Documentation

- RoPA includes the retention of moderation decision data: 1 year for resolved queue rows and reports, no end date for the admin action log (§ Retention Policy)
- Yearly transparency report (post-Month 12): removal stats by category

### Premium Username Customization Moderation

A Premium username change (`PATCH /api/v1/user/username`) runs the same text moderation pipeline (profanity blocklist + UU ITE keyword match) against the candidate handle. On hit, the change is REJECTED upfront (the user sees a rejection message and can pick another) and a `moderation_queue` row with `trigger = 'username_flagged'` is inserted for admin awareness (potential pattern signal); repeated flagged attempts from the same user (>3 in 24 hours) raise the user's anomaly score. Admin can explicitly allow a borderline candidate via an override action if context warrants (e.g. a legitimate Indonesian word matching the UU ITE list in an unrelated sense).

**Anti-impersonation (30-day release hold)**: on username change the old handle is held in `username_history` for 30 days before another account can claim it — no immediate impersonation of someone who just changed handles. Schema: `05-Implementation.md`.

### Profile Text Moderation (display name + bio)

A profile text edit (`PATCH /api/v1/user/profile`, shipped `profile-edit`) runs Layer 1 (profanity) and Layer 2 (UU ITE) once over the normalized display name and bio, after the length guard (`user.display_name` ≤ 50, `user.bio` ≤ 160 code points) and before the write. **Any hit rejects the whole save** with the shared `400 content_moderated_profanity` envelope (canonical Bahasa message, matched keywords never echoed) — a Layer 2 match is a reject here, not the soft flag posts get, because a profile field has no hidden or queued state: a soft-flagged bio would be shown to every viewer while waiting for review. Nothing is written and **no `moderation_queue` row** is inserted (nothing is stored, so there is nothing for an admin to review — unlike the username flow's `username_flagged` awareness row). Layer 3 (OpenAI) does not run: its only remedy is auto-hiding a post. Invisible format characters (zero-width, bidi controls) are stripped from the stored text before the checks, and the keyword matcher ignores every invisible character, ZWJ, variation selectors and Hangul fillers included (the rule above under "Keyword list storage", shared by every content type), so no invisible character can hide a keyword or make a name look non-empty; and **failed saves are capped at 10 per hour** so the reject — which names neither list nor word — cannot be used as an unlimited oracle to rebuild the hidden lists. A profile reported for text that passed the lists goes through the normal report → account actions. Authoritative: `openspec/specs/profile-edit/spec.md`.

**Reserved display names (anti-impersonation, operator decision 2026-12-18, #622)**: before the keyword lists, the display name is compared with a short list in code (`ReservedDisplayNames`): brand names anywhere in the name, staff words and the deleted-account label as whole words, and general words such as "Official" or "Support" only when they make up the whole name. The comparison ignores presentation (case, accents, invisible characters, gaps, look-alike characters). A match rejects the save with `400 display_name_reserved` and its own app message, and counts as a failed save. A user who already has such a name keeps it and can still edit the bio. Handles have their own list (`reserved_usernames`). There is no verified badge.

### Media Moderation (Month 6+ Image Launch)

**Cloudflare CSAM Scanning Tool** (non-negotiable, free):
- Enable via Dashboard: Caching > Configuration > CSAM Scanning Tool > toggle on + verify email; no NCMEC credential required (available globally)
- Automatic scan on cached images, matched against NCMEC NGO + Industry lists
- On match: URL blocked (HTTP 451) + daily email notification; Cloudflare files third-party reports to NCMEC

The tool emits no webhooks to custom endpoints; the `/internal/csam-webhook` handler is invoked admin-triggered at MVP and via a Cloudflare Worker from Phase 2+ — full three-path architecture: `04-Architecture.md` § System Architecture; auth posture: § Internal Endpoint Security. Whichever path triggers it, the handler's auto-action is fixed policy: hard-delete the post, permanent ban + `token_version` bump, cascade the user's other posts, archive metadata with AES-256-GCM, queue the Kominfo report.

**Google Cloud Vision Safe Search** (explicit content upfront): pay-per-image, synchronous scan at upload; block adult/violent/racy score >0.8 upfront, before the image enters the cache. Complementary to CSAM (general explicit vs known child abuse hash).

> Upload flow + CSAM webhook handler: `02-Product.md` (product flow), `05-Implementation.md` (archive schema + CF IP extraction).

### Kominfo Reporting Obligation (Indonesia)

- Cloudflare auto-files to NCMEC (US clearing house); Oka must report to Kominfo (Ditjen Aptika) within <24 hours of detection
- Admin Panel SOP:
  1. CSAM webhook triggered → admin notification (in-app + Resend email)
  2. Admin reviews metadata (hash + timestamp + user_id_hash, NOT the content itself)
  3. File to Kominfo via official form or email contact point at Ditjen Aptika
  4. Log `kominfo_report_id` to the archive
- Polri Siber optional but recommended for severe cases; documented in the SOP

### CSAM Archive Purge Worker

Cloud Scheduler daily: `WHERE expires_at < NOW() AND kominfo_reported_at IS NOT NULL` → delete rows. Preservation is extended while an investigation is active.

### CSAM Archive Encryption

The archive row's `encrypted_metadata BYTEA` is AES-256-GCM-encrypted with the `csam-archive-aes-key` from GCP Secret Manager; access is admin-role-restricted and decryption happens only via the admin panel service account + an audit log entry. Image hash + matched NCMEC reference stay in plaintext columns (needed for Kominfo filing); no image bytes are ever retained.

---

## Report System

- One-tap report from a post, reply, profile, and chat message; recorded in the `reports` table (`05-Implementation.md`)
- Auto-hide: 3 unique reporters (accounts >7 days old) → `is_auto_hidden = TRUE` pre-review + `moderation_queue` row
- Shadow ban capability; ban sticky via Google/Apple ID

---

## Block User (Privacy + Anti-Harassment)

Block from the profile or a post context menu. Bidirectional invisibility: neither party sees the other's posts or profiles; neither can initiate new DMs with the other (existing history preserved); follow relationships are automatically removed in both directions.

Block vs shadow ban: block = user-initiated, visible friction (user-facing "Pengguna ini diblokir"), symmetric; shadow ban = admin-initiated, invisible to the banned user.

> Schema + query rules + CI lint: `05-Implementation.md` (Block User Implementation).

**Accepted limit: guests.** A block applies between two accounts. A blocked person who signs out reads the guest Global feed (`guest-global-feed`) with no account, so they can see the blocker's public posts there, with the reply and like counts and the Premium badge if the author has one. Only a private profile (Premium) hides posts from guests.

---

## Shadow Ban

Principle: **all actions succeed from the banned user's perspective, invisible to others** — a high-friction layer, not an invisible shield (a sophisticated adversary detects it within 24-48 hours).

> Database view implementation + CI lint: `05-Implementation.md`.

**Admin entry point (where `is_shadow_banned` is set TRUE).** Report Queue resolution `shadow_ban_author` (`POST /admin/moderation-queue/{id}/resolve`, capability `admin-report-queue`) sets `users.is_shadow_banned = TRUE` on the resolved offending author — the first admin surface to do so. Unlike sibling `suspend_author_7d` / `ban_author` it writes **no** user-facing notification (no `account_action_applied`, no other `notifications` row): that absence is the stealth invariant — a notifying shadow ban would defeat its purpose, invisibility to the banned user. It still writes its `admin_actions_log` row for accountability.

### Known Leak Surfaces (Accepted Risk, Documented)

Shadow ban is not 100% invisible:

| Surface | Leak mechanism | Mitigation |
|---------|----------------|------------|
| Like counter | The banned user's own like shows as liked (`liked_by_viewer`), but the public number leaves it out. One feed response shows both (`like_count`), so no second device is needed | Accepted, no mitigation. A number that included that like would differ from what everyone else sees. |
| Reply visible on device A, missing on device B | Thread fetch on device B returns the canonical list | Client optimistic reply injection, no re-fetch for 30 min. Force refresh then reply "disappears". |
| Follow count on own profile | Device A shows followed=true, device B fresh followed=false | Accepted, no mitigation. |
| Guest Global feed (`guest-global-feed`) | The signed-in feeds show an author their own shadow-banned or auto-hidden post; the guest feed does not, so a new post missing from the first 10 is a hint that needs no second account | Accepted. Showing the post to guests would defeat the moderation. |
| Chat "delivered" status | Other party not replying = suspicious | Accepted. Banned user eventually realizes via social signals. Shadow ban = friction + time-buy for admin, not eternal deception. |

### Phased Moderation

Early phase: manual review via Admin Panel; add AI moderation when Premium media upload launches.

---

## Suspension vs Ban

Two distinct admin actions, same underlying columns:

- **7-day suspension**: `UPDATE users SET is_banned = TRUE, suspended_until = NOW() + INTERVAL '7 days', banned_at = NOW(), ban_origin = 'admin' WHERE id = :uid`. A daily worker (`/internal/unban-worker`) flips `is_banned = FALSE` and nulls `suspended_until` when the window elapses. See `05-Implementation.md`.
- **Permanent ban**: `UPDATE users SET is_banned = TRUE, suspended_until = NULL, banned_at = NOW(), ban_origin = 'admin' WHERE id = :uid`, skipped when the user is already permanently banned. No automatic unban.

Every action start stamps `banned_at` / `ban_origin` and supersedes the user's pending appeal (V42, #632). The CSAM handler is an action start too, stamping `ban_origin = 'csam'`. An appeal is therefore always judged against the action it was filed against: approval never lifts a newer or different action. A CSAM-origin ban stays appealable, because automated detection can misfire, but only the `owner` role may lift it, whether by approving the appeal or by manual unban.

Neither path bumps `token_version` or deletes refresh tokens — the `token_version` bump is reserved for the CSAM handler's auto-action (see § Media Moderation above; `07-Operations.md` § CSAM Detection Log Viewer). Enforcement is the account-state gate pair instead: every authenticated request from a banned/suspended user is 403'd by the per-request `AuthPlugin` `is_banned` gate, and `POST /api/v1/auth/refresh` re-loads the owner's account state and refuses a banned or soft-deleted owner a new access token (`auth-session` § "Refresh denies a banned or soft-deleted account"). A ban or suspension therefore takes full effect within one ~15-minute access-token TTL, and new sign-ins are rejected at the auth boundary with 403 `account_banned` (`auth-signin`).

---

## Privacy Compliance (UU PDP Indonesia)

### Consent Flow

- Location data is sensitive; explicit consent required at onboarding
- Where a person's city shows: their post cards, their profile header and, since `chat-thread-header-menu`, a chat thread's header. It is always the same public city text under the same rule (private account → followers only; hidden after a block either way), never coordinates or a distance. Canonical record of the exception: `openspec/project.md` § Key Architectural Decisions, "Coordinate fuzzing"
- Google/Apple ID is never exposed to other users
- Privacy policy live before public launch
- Chat admin-readable disclosure: explicit on the username page after sign-up, in the in-app FAQ, and in the Privacy Policy
- Read receipts (`chat-read-receipts`): Settings › Privasi › "Tanda dibaca" is on by default and works both ways: off means you neither send nor see them. The other person learns which of their own messages you read (live while they have the chat open), never your stored read time. Nothing crosses a block, and the reads of a deleted or hidden account are never shown to anyone
- Age gate + DOB declaration mandatory (18+ only)
- Terms and Privacy Policy (`signup-terms-acceptance`): accepted by creating the account, on the age gate, before anything can be posted. Nothing extra is stored: every account was made through that button, so `users.created_at` is the time of acceptance, and the version is the page that was live then: each publication is recorded (`10-Setup-Checklist.md` § 7). This tap is not a UU PDP consent; processing that needs one asks separately, as the analytics page does. Accounts from before this change are not asked again: production has none, staging has test data only. If the terms later change in a way that needs a fresh yes, add `users.terms_accepted_at` then, filled from `created_at`
- Analytics consent screen at onboarding (Amplitude + Sentry + AdMob)
- Third-party data processor disclosure in Privacy Policy: Resend (email), Amplitude (analytics), Sentry (error tracking), RevenueCat (subscription), Cloudflare (CDN + CSAM), Firebase (FCM + Remote Config), Google Play / Apple (auth + billing), Supabase (DB), Upstash (cache), Grafana Cloud (OpenTelemetry trace backend — receives pseudonymous trace data: hashed user IDs, parameterized SQL, route patterns)

### Retention Policy

| Data | Retention |
|------|-----------|
| Active post + location | While the post exists |
| Soft-deleted post (author or takedown) | 30 days after `deleted_at`, then hard delete with its likes, replies and edit history (the `/internal/cleanup` worker, `retention-sweeps-posts-edits-exports`). A post is held while it, or one of its replies, has a **pending** report or a pending moderation-queue row other than `csam_detected`. Chat snapshots keep their frozen copy; the attached image is **not** reaped yet (#381) |
| Post edit history | 1 year after `edited_at` (the `/internal/cleanup` worker, `retention-sweeps-posts-edits-exports`); held while the post is under moderation (same hold as the post purge); removed with the post when the post is purged |
| Session trail (`login_events` — sign-in / refresh: time, IP + /24, device-fingerprint hash, identifier hash) | 90 days auto-purge (the `/internal/cleanup` worker, `login-history-tracking`) |
| Location on app open | Not stored, request-only. Setup steps per environment: `07-Operations.md` § Log settings for the Nearby request position |
| "Hapus Akun" user account | 30-day grace then tombstone (PII overwritten or nulled, messages retained with "Akun Dihapus" label) |
| Moderation action log (`admin_actions_log`) | Indefinite (audit & appeal). Append-only: the V43 triggers reject UPDATE, DELETE and TRUNCATE for every role, and no job purges it |
| Moderation queue (resolved rows) | 1 year (the `/internal/cleanup` worker, `retention-cleanup-deferred-sweeps` — clock starts at `resolved_at`) |
| Reports (resolved) | 1 year (the `/internal/cleanup` worker, `retention-cleanup-deferred-sweeps` — clock starts at `reviewed_at`) |
| Notifications (in-app list) | 90 days auto-purge |
| Attestation verdict cache | 1 hour (Redis) |
| Refresh token family log | Until all family members expired |
| Chat `embedded_post_snapshot` | Indefinite (part of the conversation); the author identity is scrubbed at rest when the post author is tombstoned |
| Chat messages | Indefinite (tombstone sender, retain content) |
| CSAM detection archive | 90+ days minimum, until Kominfo + investigation fulfilled |
| `rejected_identifiers` (under-18 bypass list) | Indefinite (anti-abuse, only identifier hash stored) |
| `username_history` entries | Indefinite (audit); the `released_at > NOW()` guard enforces a 30-day claim-block window for the old handle |
| Data export archive (R2 ZIP, `account-data-export`) | 24 h signed URL (a re-read never presigns past the window); the next `/internal/cleanup` run after the deadline deletes the R2 object and persists `expired` (`retention-sweeps-posts-edits-exports`). No bucket lifecycle rule is relied on |
| Deletion log (R2, `deletion-log/`) | 7 years (backup integrity); write-once objects from the hard-delete worker, protected by a bucket lock rule (`docs/04` § Backup Strategy) |
| Encrypted database dumps (R2) | 84 days weekly, 1 year monthly, 5 years yearly; a deleted account inside a dump is deleted again by every restore (`docs/04` § Post-restore reconciliation) |
| Email sent via Resend | 30-day log retention in Resend dashboard |
| Amplitude event data | 5 years (default tier retention); not removed by "Hapus Akun" (§ User Can Change Anytime) |
| Sentry error data | 90 days (default tier) |

### Account Deletion (Tombstone Pattern)

Request recorded in `deletion_requests` (`05-Implementation.md`).

**Tombstone pattern for the user row**:
- `deleted_at` column set
- PII nulled: `bio`, `google_id_hash`, `apple_id_hash`, `device_fingerprint_hash`, `email`
- PII overwritten, because the columns are NOT NULL: `display_name` with "Akun Dihapus", `date_of_birth` with `1900-01-01`
- Username replaced with `deleted_user_<uuid_prefix>`
- `invite_code_prefix` rotated to a random value (`'0'` + 7 hex — the leading `0` is outside the base32 alphabet live codes use, so it never collides with one): the old code was shared with third parties by design, so keeping it would let anyone who knew it link the tombstone back to the person (issue #347). The code was already unredeemable (invite resolution filters `deleted_at IS NULL`); rotation removes the linkage.
- `private_profile_opt_in` set to whether the account was effectively private at that moment, and `privacy_flip_scheduled_at` cleared (see Posts below)
- `analytics_consent` deliberately **retained**: it is the record of what the user consented to (lawful-basis evidence under UU PDP Art. 20–22), not profile data, and no processing reads it after the tombstone (the account cannot sign in).
- Profile endpoint: 404 or user-facing "Akun Dihapus" placeholder

**Cascade delete** (permanently gone on hard-delete):
- Session tokens, refresh tokens (all families)
- Login history (`login_events` — IP / device-fingerprint / identifier; explicit delete in the hard-delete worker, since the FK `ON DELETE CASCADE` does not fire on the tombstoned, un-row-deleted user)
- Location history (non-post)
- Google/Apple ID hash
- Follow relationships (both directions)
- FCM tokens
- User blocks (both directions)
- Notifications addressed to the user

**Anonymize/Tombstone** (remain, with sender/author becoming user-facing "Akun Dihapus"):
- Chat messages (preserved for the other participant's UX)
- Embedded-post snapshots in chat (`chat_messages.embedded_post_snapshot` — the frozen copy of the author's handle + display name is scrubbed **at rest** to the tombstoned `deleted_user_…` / "Akun Dihapus" in the hard-delete transaction; the shared post content is retained like the post itself)
- Posts + location field. The posts of an account that was private when it was deleted are listed to nobody, for good: the tombstone records the private state, so a later change of the subscription or the end of the 72h window has no effect, and every follow is deleted with the account (`05-Implementation.md` § Effective private; operator decision 2026-12-18, [#718](https://github.com/aditrioka/nearyou-id/issues/718)). They still open by their id, like every private account's posts
- Replies
- Likes (count remains accurate)
- Reports submitted by the user (audit integrity)
- Post edit history

**Rationale for chat tombstone over cascade**: User A's deletion must not wipe the whole conversation for User B — tombstone preserves the other party's context while sender PII is still nulled (display name "Akun Dihapus", avatar default). If the message content itself is problematic (third-party PII, doxxing): admin-triggered redaction via `redacted_at`, not default behavior. A redacted message is masked everywhere it reaches a user: the chat API returns `content = null`, the notification list returns its `chat_message` row with `preview = null`, and the data export emits empty content + `redacted = true` (§ Data Export Scope Matrix).

**30-day grace period**: data intact, user can restore. After 30 days the hard-delete worker executes and writes an entry to the deletion log.

### Data Export Scope Matrix

Endpoint `/account/export` returns JSON + CSV ZIP:

| Data Category | Included | Format | Notes |
|---------------|----------|--------|-------|
| User profile (name, bio, username) | Yes | JSON | Current state |
| Username change history (own) | Yes | CSV | From `username_history`: old_username + new_username + changed_at |
| Date of birth | Yes | JSON | Self-info |
| Google/Apple ID (hashed) | Yes | JSON | Self-reference only |
| Analytics consent history | Yes | JSON | Current state |
| Posts (active) | Yes | CSV | Includes actual_location, city_name, timestamp |
| Posts (soft-deleted in grace) | Yes | CSV | Marked `deleted_at` |
| Post edit history (own) | Yes | CSV | All versions chronological |
| Likes given | Yes | CSV | post_id + timestamp. Shows the likes the in-app liked list shows, by all of its rules (operator decision 2026-12-23): the post is in `visible_posts`, there is no block between the pair, and the author is not effectively private unless the user follows them. Every like on the user's own posts always stays, deleted posts included. **Needs a legal check before launch**, together with the follow list (`08-Roadmap-Risk.md` Open Decision 6) |
| Replies given | Yes | CSV | content + parent_post_id + timestamp |
| Follow list | Yes | CSV | direction + user_id hash + timestamp. Shows the same relationships as the in-app follower / following lists (operator decision 2026-12-18, #668): the other account must be in `visible_users` and no block may exist between the pair, so a shadow-banned counterparty is left out (deleting an account and blocking already remove the follow rows). Only the other account is tested: the requester's own list stays complete. **Needs a legal check before launch** (UU PDP right of access vs. the shadow-ban stealth rule; `08-Roadmap-Risk.md` Open Decision 6) |
| Block list | Yes | CSV | blocked_id hash + timestamp. Every current block the user made, whatever the blocked account's state, like the in-app block list |
| Chat messages (sent + received) | Yes | CSV | conversation_id + content + timestamp + peer_id_hash + `redacted`. A message an admin redacted (§ chat tombstone rationale) is exported with empty content and `redacted = true` for **both** participants, matching the chat data plane; the redacted text never leaves the database (operator decision 2026-12-13, #659). A message from a currently shadow-banned sender is exported only to that sender, the chat data plane's visibility rule, so the recipient's archive can't reveal the peer's shadow ban |
| Chat read state (own) | Yes | CSV | conversation_id + `last_read_at` + `receipt_read_at` from the user's own `conversation_participants` row, each empty when unset (operator decision 2026-12-18, #682; `receipt_read_at` from `chat-read-receipts`) |
| Chat read state of the other participant | No | - | Third-party data. The chat API returns only how far your own messages were read (`partner_read_through`), when both switches are on, never the other person's cursors |
| Reports submitted by the user | Yes | CSV | target_id_hash + reason + timestamp |
| Notifications received | Yes | CSV | type + target + timestamp + read state. Shows the same rows as the in-app list: a `chat_message` or `chat_message_redacted` row is exported only while its message is in the user's thread (`05-Implementation.md` § Notifications Schema), so this file and the chat messages file agree. **Needs a legal check before launch**, together with the follow list (`08-Roadmap-Risk.md` Open Decision 6) |
| Reports received about the user | No | - | Out of scope (affects third parties) |
| Moderation actions applied to the user | Yes | CSV | action_type + timestamp (admin_id omitted). **Allowlist** (operator decision 2026-12-13, #604): direct `user_warned` / `user_suspended` / `user_banned` / `user_unbanned`, the automatic end of a suspension (`system_unban_applied`, exported as `user_unbanned`), plus report-queue enforcement (`moderation_queue_resolved` whose `after_state.user_id` names the user, resolution `suspend_author_7d` / `ban_author`) exported as `user_suspended` / `user_banned` — never revealing the queue or a report. Every other audit type stays out, and a new one is opt-in: shadow-ban entries incl. a shadow-ban lift (stealth invariant), `csam_takedown`, admin bookkeeping (grace expedite, referral grant, privacy-flip / username-flag resolution), the premium-lapse privacy flip (`system_privacy_flip_applied`), appeal decisions (the user's `appeal_decided` notification carries them), deletion expedites, chat redactions (logged against the message; both participants see them as `redacted = true` in the chat file). Queue rows logged before `after_state.user_id` existed (pre-V41) are not backfilled |
| Session history (`login_events`: occurred_at, event_type, fingerprint, IP, /24 subnet) | Yes | CSV | 90-day window only |
| Premium subscription history | Yes | CSV | tier + start/end + source (paid/referral) |
| Attestation verdicts (own device) | No | - | Internal security data |
| Admin audit log about the user | No | - | Security integrity |
| CSAM detection archive | No | - | Out of scope, legal preservation |
| `rejected_identifiers` hash | No | - | Anti-abuse signal, may cross other users |

**MVP-schema limitations (best-effort export — emits the stored subset)**: the two rows below describe richer data than the current MVP schema persists, so the producer emits what exists today and the rest lands if/when the columns are added. (Session history is no longer best-effort — `login-history-tracking` made it `login_events`-sourced, so the IP + /24 subnet are now included.)
- **Premium subscription history** — `subscription_events` has no tier column; the export emits event_type/source/dates (no tier).
- **Analytics consent** — only `users.analytics_consent` (current state) exists, not a history table; the export emits the current state, not a history.

**Delivery**: an async worker packs the ZIP, uploads to R2, creates a signed URL TTL 24 hours, and writes the `data_export_ready` notification. The user opens the link from the banner in Settings. The worker can also email it via Resend, but the server stores no email address for a user, so that step is skipped today (`event=data_export_email_skipped reason=no_email`).

**SLA**: 7 days (confirm with legal advisor before launch).

### Infrastructure

- **Hard delete worker**: Cloud Scheduler calls `/internal/account-hard-delete-worker` daily (reads `deletion_requests`). _(Shipped on its own subtree as `account-hard-delete-worker`; the original "consolidated `/internal/cleanup`" name is now owned by the `scheduled-retention-cleanup` retention sweeps — see `docs/05` §§112/582/1120.)_
- **Audit log table**: every hard delete logged with timestamp, entity, and reason
- **Deletion log (R2)**: append-only JSONL objects, 7-year retention, input for post-restore reconciliation
- **Data export endpoint**: `/account/export` (§ Data Export Scope Matrix)
- **Breach notification**: template + PDP Agency contact ready; reporting window 3x24 hours mandatory per UU PDP
- **DPO**: Oka himself in the solo phase, with RoPA documentation; external DPO-as-a-service when scale is significant
- **Suspension unban worker**: daily cron flips time-bound suspensions back to active (`05-Implementation.md`)

---

## Internal Endpoint Security

All internal scheduler endpoints are served under `/internal/*` with mandatory OIDC middleware.

### Implementation

- Cloud Scheduler natively supports OIDC tokens (`--oidc-service-account-email` + `--oidc-token-audience`)
- Ktor middleware (`InternalEndpointAuth`) verifies the signature via Google JWKS, the audience claim against the service URL (`INTERNAL_OIDC_AUDIENCE`), and expiry → `401` on failure
- **Caller pin (#544):** the token's `email` (with `email_verified = true`) must be in `INTERNAL_OIDC_ALLOWED_PRINCIPALS` — the Cloud Scheduler SA(s) of that environment → `403 principal_not_allowed` otherwise. Empty fails boot on staging/production and denies every caller in dev/test. Audience and allowlist are plain env config (public service URL, non-secret SA emails), not Secret Manager slots. Per-environment SAs + the migration runbook: `docs/07-Operations.md` § Internal worker schedules.

### Covered Endpoints

> **Status (2026-10-04).** Every route below is mounted in `Application.kt`. If drift suspected, cross-check: `git grep -n 'route("/internal")\|post("/internal' backend/ktor/src/main`.

**OIDC-gated workers** (each installs `InternalEndpointAuth` on its own subtree under `route("/internal")`; cadences in `docs/07-Operations.md` § Internal worker schedules):
- Suspension unban (`/internal/unban-worker`) — `admin/UnbanWorkerRoute.kt`
- Privacy flip (`/internal/privacy-flip-worker`) — `admin/PrivacyFlipWorkerRoute.kt`
- Account hard delete (`/internal/account-hard-delete-worker`) — `account/AccountHardDeleteWorkerRoute.kt`
- Retention cleanup (`/internal/cleanup`) — `admin/retention/RetentionCleanupRoutes.kt`
- Data export (`/internal/data-export-worker`) — `account/DataExportWorkerRoute.kt`
- Login anomaly check (`/internal/login-anomaly-check`) — `auth/anomaly/LoginAnomalyCheckRoutes.kt`
- Orphan image cleanup (`/internal/cleanup-orphan-images`) — `image/OrphanImageCleanupRoutes.kt`
- Referral activity check (`/internal/referral-activity-check`) — `referral/ReferralActivityCheckRoute.kt`
- CSAM archive purge (`/internal/csam-archive-purge`) — `moderation/csam/CsamWebhookRoutes.kt`

**DESIGN — not yet implemented:** reverse geocoding cache warmup; moderation queue / reports archival (weekly, resolved rows >1 year — deferred follow-up of `scheduled-retention-cleanup`); Stream GC (post-swap, weekly).

**Exceptions to OIDC** (vendor/alternative auth, mounted as siblings of — not under — the gated subtree, so a valid OIDC token alone never authorizes them):

- Apple S2S notifications (`/internal/apple/s2s-notifications`) — Apple JWS verified against Apple's JWKS (`AppleS2SRoutes.kt`).
- RevenueCat webhook (`/internal/revenuecat-webhook`) — Bearer token + HMAC signature (vendor doesn't support OIDC). See `05-Implementation.md` § RevenueCat Webhook.
- CSAM webhook handler (`/internal/csam-webhook`) — both supported invocation paths are non-OIDC:
  - **Admin-triggered (MVP)**: the Admin Panel calls the handler with the admin's scoped session + a session-bound CSRF token, role-gated to owner/admin. While the admin IP allowlist is on, this path also answers `403` to an address outside it (`07-Operations.md` § Admin IP allowlist).
  - **Cloudflare Worker forwarding (Phase 2+)**: the CF Worker watching for `451` responses on the `img.nearyou.id` route signs its POST with a Bearer token pulled from a Worker secret + an HMAC-SHA256 body signature (key reserved as `cf-worker-csam-secret` in GCP Secret Manager); the Ktor handler verifies both before processing. Rate limit 100 req/hour per IP (prevents replay amplification). The admin IP allowlist never applies to this path.

**Backup NOT via `/internal/*` endpoint**: backup runs as a standalone Cloud Run Jobs container, not an HTTP endpoint.

**Health check endpoints** (`/health/live`, `/health/ready`) are PUBLIC (no auth) but rate-limited, intentionally not under `/internal/*`.

**Defense in depth**: the original design paired network-level (Cloud Run IAM, Cloud-Scheduler-only invoke) with token-level OIDC verification. The service is deployed `--allow-unauthenticated` (the mobile API shares it), so the IAM layer is **absent today**; the token-level caller pin above is what restricts `/internal/*` to the scheduler SA(s). An ingress / IAM-invoker layer for the internal surface remains a separate hardening item.

---

## iOS App Privacy Manifest

> Apple-paid lane (`docs/08` Open Decision #37): the manifest file is authored for free, but the App Store validator / submission step waits for the iOS release.

File: `iosApp/PrivacyInfo.xcprivacy` (required since iOS 17 per Apple; app rejection risk if missing).

Declare:
- `NSPrivacyCollectedDataTypes`: precise location (App Functionality), user ID (App Functionality + Analytics if opt-in), crash data (App Functionality), email (Account Management), purchase history (App Functionality)
- `NSPrivacyAccessedAPITypes` with Required Reasons:
  - `NSUserDefaults` (reason `CA92.1`)
  - `FileTimestamp` (reason `C617.1`)
- `NSPrivacyTracking`: TRUE if AdMob is active + user opts in to ads personalization
- `NSPrivacyTrackingDomains`: AdMob + analytics domains if tracking is TRUE

Pre-Phase 1 task: generate from the third-party SDK list (Sentry, Amplitude, RevenueCat, FCM, AdMob) + merge with app-specific declarations.
