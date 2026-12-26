# NearYouID - Technical Implementation

Database schemas, algorithms, auth/session implementation, rate limiting implementation, cache key formats, feature flags, and key implementation notes. A `> Mirrors <path>` callout names the code a section is the canonical twin of: update code and doc together when changing that canonical shape.

---

## Authentication Implementation

### JWT Strategy: Asymmetric Primary + HS256 WSS Companion

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/auth/jwt/` (verifier) + `auth/jwks/` (JWKS publisher).

Two tokens, one primary key pair:

1. **Ktor REST JWT**: RS256 asymmetric, TTL 15 min, refresh-token 30 days. Signed with a private key in GCP Secret Manager; public key exposed via `https://api.nearyou.id/.well-known/jwks.json` with `kid` header. Supports scheduled rotation via multiple kids in JWKS (rolling deploy, no user re-auth). **Claims**: `sub` (user_id), `exp`, `iat`, `token_version` (compared against `users.token_version` on every request for instant revocation), `kid` (header).
2. **Supabase Realtime JWT**: HS256 (Supabase-compatible). Issued by `/api/v1/realtime/token` after verifying the Ktor JWT. TTL 1h, claims `sub`, `role: 'authenticated'`, `exp`, `iat`. Signed with the Supabase Project JWT Secret.

**Rationale**: Supabase Realtime Authorization without paid Third-Party Auth only supports HS256 natively, so we keep two tracks (REST future-proof RS256 + WSS-compatible HS256).

**Third-Party Auth migration path** (~2-3 days when MAU >10k makes it affordable): enable Third-Party Auth in Supabase Dashboard, point at the existing JWKS URL, swap WSS token generation from HS256 to RS256 (same key pair as REST). Zero REST refactor. Guest tokens (`scope = "guest"`, no `sub`, no `role`) are signed with the same key, so before enabling it confirm that Supabase maps them to `anon`, which has no grants (V44).

**Secrets** (GCP Secret Manager): `ktor-rsa-private-key` (kid rotation via versions), `supabase-jwt-secret`, `apns-key-p8`, `firebase-admin-sa`, `openai-api-key`, `invite-code-secret`, `revenuecat-webhook-secret`(+`-hmac-secret`), `resend-api-key`, `jitter-secret` (256-bit), `cloudflare-origin-secret` (the `X-Origin-Verify` value; fail-soft when unset, #530), `admin-ip-allowlist` (`off` or address ranges; `07-Operations.md` § Admin IP allowlist), `backup-age-private-key` + `backup-app-db-password` + `r2-backup-access-key-id` + `r2-backup-secret-access-key` + `r2-backup-read-access-key-id` + `r2-backup-read-secret-access-key` (backup and restore jobs only, never the API; `docs/04` § Backup Strategy), `admin-app-db-connection-string`, `admin-session-cookie-signing-key` (optional), `cloudflare-images-api-token`, `cloudflare-images-account-id`, `cloudflare-images-account-hash`, `gcp-vision-sa` (the last four added by `premium-image-upload-pipeline`; `:infra:cloudflare-images` + `:infra:cloud-vision` fail soft when unset, so the slots are operator-provisioned at the Month-6 launch), `content-moderation-fallback-list` (Tier 4 of the keyword-list ladder, read by `ModerationListLoader`). DESIGN-reserved: `csam-archive-aes-key`, `cf-worker-csam-secret`. Staging mirrors the list with a `staging-*` prefix.

**HS256 incident rotation**: new Supabase JWT secret → Dashboard update (Realtime sessions kicked within ~20 min) → GCP slot update → rolling Ktor deploy → audit-log pre-rotation refresh tokens.

**RS256 scheduled kid rotation** (zero-disruption): new RSA pair → add kid to JWKS → roll Ktor signing 10% → 100% → retain old kid 30 days (covers refresh-token max TTL) → remove.

### Anomaly Detection Metrics

Alert (Sentry + Slack admin channel) if: one `sub` subscribes to >50 conversation channels in 5 min; same `sub` issued from >5 geographic locations in 1h; JWT verify fail rate >1% (possible secret compromise / Supabase cache sync lag); RevenueCat webhook signature fail rate non-zero.

### Client State Machine for Token Refresh

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/auth/routes/`.

Priority on 401: (1) Ktor JWT expired (REST) → `POST /api/v1/auth/refresh` returns a new Ktor JWT and refresh token, not a Supabase JWT. (2) Supabase JWT (every join of a realtime channel; when it expires, the server closes the channel and the app joins again) → `GET /api/v1/realtime/token` with valid Ktor JWT. (3) Our server refuses the refresh → force re-auth via Google/Apple + attestation. A refusal is a `401` or `403` with our JSON error body and a non-empty string `error.code` (`refresh_token_invalid`, `token_reuse_detected`, `token_revoked`, `account_banned`, or a code the app does not know yet). A `401`/`403` without that body comes from a proxy in front of the server and never ends the session (#677). A `401` on the retry after a *successful* refresh (account deleted, `token_version` bumped in between) follows the same rule: with our error body it is terminal and forces re-auth the same way (#595), without it the request fails as a network error. A `403 account_banned` on any other request than the logout starts one refresh, whose refusal ends the session and brings the reason (`mobile-auth-signin` § "A ban during use shows its reason on SignInScreen"). (4) Both expired → path (1), then path (2).

Preemptive refresh: on app wake / cold start, if the Ktor JWT expires in <5 min, refresh async non-blocking. The Supabase JWT has no preemptive refresh. Mutex against refresh storms: client uses single-flight; server allows a 30-second overlap window for the same refresh token. A refresh `POST` that fails without a refusal (timeout, IO error, `5xx`, a proxy's `4xx` or `3xx`, an unreadable `2xx`) is retried once immediately with the same refresh token, and if that fails too the session is kept. Only a `429` is not retried. The retry is immediate because the server may already have rotated it (#673: a Cloud Run cold start answered after the client's 15 s timeout, and the replay 22 min later tripped reuse detection). The immediate retry lands inside the overlap window; a later replay would not.

### RLS Policy with Regex Guard

> Mirrors `backend/ktor/src/main/resources/db/migration/V45__realtime_participant_check.sql` (V15 first installed the policy; V45 recreated it, #661).

Supabase Realtime authorizes a join of a private channel by evaluating the SELECT policies on `realtime.messages` as `authenticated`, with the token's claims in `request.jwt.claims` and the topic in `realtime.topic`. `authenticated` holds no privilege on app tables ([§ Supabase API Roles](#supabase-api-roles-anon--authenticated-no-grants)), and Postgres checks privileges on every table a policy reads, so the policy reads none: the membership lookup is a `SECURITY DEFINER` function in schema `private`, which the Data API does not expose.

```sql
-- Grants and policy run only where the `authenticated` role (and, for the policy, the realtime schema)
-- exist: Supabase and the CI supabase-parity lane.
CREATE SCHEMA IF NOT EXISTS private;
CREATE FUNCTION private.caller_is_active_participant(conversation UUID) RETURNS BOOLEAN
    LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = ''
AS $$
BEGIN
    RETURN EXISTS (
        SELECT 1 FROM public.conversation_participants cp
         WHERE cp.conversation_id = conversation
           AND cp.user_id = (auth.jwt() ->> 'sub')::pg_catalog.uuid
           AND cp.left_at IS NULL
    );
END;
$$;
REVOKE ALL ON FUNCTION private.caller_is_active_participant(UUID) FROM PUBLIC;
GRANT USAGE ON SCHEMA private TO authenticated;
GRANT EXECUTE ON FUNCTION private.caller_is_active_participant(UUID) TO authenticated;

CREATE POLICY "participants_can_subscribe" ON realtime.messages
FOR SELECT TO authenticated USING (
    realtime.topic() ~ '^conversation:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
    AND private.caller_is_active_participant((split_part(realtime.topic(), ':', 2))::uuid)
);
```

The function answers only for the caller (the JWT `sub`); it takes no member argument, so it cannot be used to ask about another user. The stored policy calls it by OID and needs only EXECUTE; USAGE on `private` lets `authenticated` name it, which the probe below needs. Shadow-banned participants are allowed (invisible-actor model, `chat-foundation` design D9: hiding them from others is the publish side's job), and blocks do not apply: chat history stays readable after a block, and the send path rejects new messages, so nothing is published.

Regex-first gate: the regex is the cheaper conjunct, so it is evaluated before the cast. Malformed topic, missing delimiter, invalid or uppercase UUID, or an empty topic (`realtime.topic()` is then NULL) fails the regex and denies without raising.

**Topic format**: `conversation:<uuid>` (string delimiter + canonical lowercase UUID).

**Mandatory test cases** (`ChatRealtimeRlsTest`, run as `authenticated` with exactly Supabase's privileges, no table grants): non-participant deny; `left_at` set deny; JWT `sub` not in `public.users` deny (defense); token without `sub`, or with role `anon`, deny (no error: the policy is `TO authenticated`); malformed topic (no delimiter, no UUID) deny via regex; invalid / uppercase UUID deny via regex; SQL-injection attempt deny via regex; empty/null topic deny via regex; active participant allow; shadow-banned active participant allow; active participant in a blocked pair allow.

**Checking a live database.** `dev/scripts/realtime-policy-probe.sql` (read-only, rolled back) runs a join's evaluation as `authenticated` for a given `sub` and conversation: `allowed = t` only for an active participant, `select_policies` must be 1 (Realtime ORs every SELECT policy on `realtime.messages` into the decision), and a policy that reads a table `authenticated` cannot SELECT fails it with `42501`. The CI `migrate-supabase-parity` lane runs it at V44, where it must fail with `42501`, and after V45 for a seeded participant (allowed) and an unknown user (denied).

### Supabase API Roles (`anon` / `authenticated`): No Grants

> Mirrors `backend/ktor/src/main/resources/db/migration/V44__revoke_supabase_api_roles.sql` + `dev/scripts/supabase-api-roles-check.sql`.

**PostgREST exposure decision.** The backend never uses PostgREST or the Supabase data API: every read and write goes through Ktor over JDBC, as `main_app` (owns nothing; V47, #657) for the main API and `admin_app` for the admin module, while the role that runs the migrations owns the app objects (`postgres` on staging). Clients hold only the publishable (anon) key, for Realtime, and every realtime token is an `authenticated` JWT. So whatever `anon` or `authenticated` may read, write or execute in an exposed schema is reachable through `/rest/v1` (and `/rest/v1/rpc`) by anyone with the app; their other privileges (TRUNCATE, REFERENCES, TRIGGER, MAINTAIN) are latent there, but no app path needs them either. The posture is therefore **no privileges at all**, stated in a migration rather than left to Supabase's defaults (#547):

- V44 revokes every privilege `anon` / `authenticated` hold on the tables, views, sequences and routines in `public`, revokes PUBLIC EXECUTE on the app's own routines, and changes the migrator's default privileges so objects it creates later start with no grant to either role and functions start without PUBLIC EXECUTE. The PUBLIC EXECUTE part runs on every database, so local and the CI test lane match staging; only the API-role part is guarded on the roles existing. The CI `migrate-supabase-parity` lane creates the roles with the most permissive defaults and fails unless the check reports `ok`. On staging and production, run the same check after any deploy that adds a migration touching grants or ownership (`psql <connection string> -X -x -f dev/scripts/supabase-api-roles-check.sql`, or paste it into the Supabase SQL editor); it is read-only and must report `ok = t`.
- **Staging before V44** (read-only, 2026-12-12): no SELECT / INSERT / UPDATE / DELETE, but TRUNCATE, REFERENCES, TRIGGER and MAINTAIN on all 38 app relations, EXECUTE on the 4 app functions through PUBLIC, and default privileges granting the same to new objects. The app objects are owned by `postgres`, which stays the migrator: #657 split the runtime off instead (`main_app`, V47; docs/04 § Database Role Separation).
- **Required operator setting (staging and production): remove `public` from the Data API's exposed schemas** (Dashboard → Project Settings → Data API; tracked in [`docs/10`](10-Setup-Checklist.md) § 3.1). V44 cannot reach the objects Supabase itself owns in `public`: PostGIS is installed there, owned by `supabase_admin`, and its tables and functions keep the grants Supabase gave the API roles. Taking `public` out of the exposed schemas closes that surface at once. Nothing depends on it: the backend never calls PostgREST, Realtime does not go through it, and the `/health/ready` Supabase probe accepts any HTTP answer from `/rest/v1/`. USAGE on schema `public` stays (Supabase-managed).

**Limits.** Objects a Supabase role owns (above) keep the grants Supabase gave the API roles: only their owner can revoke them. Default privileges cover objects created by the role that ran V44 (and V47's grants to `main_app`); a different creating role would have to repeat both migrations' default-privilege statements for itself, which is why the migrator stays `postgres` on Supabase (#657). Functions the migrator creates in any schema after V44 have no PUBLIC EXECUTE, so a non-owner role that calls one directly needs an explicit `GRANT EXECUTE` (trigger functions need nothing: EXECUTE is checked when a trigger is created, not when it fires). V47's default privileges do grant `main_app` EXECUTE on every function the migrator later creates in `public`, so a `SECURITY DEFINER` function, which runs with its owner's rights, belongs in `private` (or revokes `main_app`'s EXECUTE in its own migration): in `public` the runtime could call it. Extension functions keep their own grants, except that on local / CI an extension created later by the same superuser would also start without PUBLIC EXECUTE.

**The one grant: Realtime.** Realtime evaluates the `participants_can_subscribe` policy above as `authenticated`. Until V45 its subquery read `public.conversation_participants`, on which `authenticated` has no SELECT, so every private-channel join failed with `permission denied` (#661). The fix is not `GRANT SELECT … TO authenticated`: with RLS off, that table would become readable through `/rest/v1`. V45 instead grants `authenticated` USAGE on schema `private` and EXECUTE on `private.caller_is_active_participant(uuid)`, a `SECURITY DEFINER` function with a pinned `search_path` that answers only whether the caller is an active participant of a conversation. `private` must never be added to the Data API's exposed schemas. `dev/scripts/supabase-api-roles-check.sql` allows exactly that one grant (`private_routine_grants` counts any other API-role EXECUTE in `private`).

**Changing it.** A future grant to `anon` / `authenticated` (or `TO PUBLIC` on an app object) must be narrow, justified in this section, and reflected in `dev/scripts/supabase-api-roles-check.sql`. Prefer a `SECURITY DEFINER` function in a schema that is not exposed through the Data API over a table grant.

### Apple Sign-In Specifics

**Private Relay email**: user picks "Hide My Email" and gets `xxx@privaterelay.appleid.com`. Store `users.email` = relay or real email (treat the same), with `users.apple_relay_email BOOLEAN`. Do not send marketing email to relay addresses (high bounce rate / blacklists). Batch safeguard: re-check `apple_relay_email` per batch for campaigns >1000 recipients.

**Apple S2S endpoint** (mandatory per Apple Dev Agreement): `POST /internal/apple/s2s-notifications`. Verify JWT signature via Apple JWKS, verify `aud` = bundle ID, dedup via `transaction_id`. Events: `email-disabled`/`email-enabled` → update flag; `consent-revoked` → treat as delete intent, kick sessions + 30-day tombstone grace; `account-delete` → hard tombstone immediately (no grace, Apple-required).

**Relay email change detection**: on every sign-in (not signup), compare `id_token.email` vs stored. On mismatch + `apple_relay_email = TRUE`, update email, log `apple.relay_email_changed`, send in-app notification + Resend email "Email bayangan Apple kamu sudah diperbarui".

---

## Session Management

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/auth/session/`.

Access token (Ktor RS256 JWT): TTL 15 min, stateless. Refresh token: TTL 30 days, stateful in Postgres, 1 row per device with `family_id`.

### Schema

```sql
CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY,
    family_id UUID NOT NULL,
    user_id UUID NOT NULL REFERENCES users(id),
    device_fingerprint_hash TEXT,
    token_hash TEXT NOT NULL,
    created_at TIMESTAMPTZ DEFAULT NOW(),
    used_at TIMESTAMPTZ,
    last_used_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX refresh_tokens_token_hash_idx ON refresh_tokens (token_hash);
CREATE INDEX refresh_tokens_family_idx ON refresh_tokens (family_id);
CREATE INDEX refresh_tokens_user_idx ON refresh_tokens (user_id);
CREATE INDEX refresh_tokens_family_active_idx ON refresh_tokens (family_id) WHERE revoked_at IS NULL;
CREATE INDEX refresh_tokens_expires_idx ON refresh_tokens (expires_at) WHERE revoked_at IS NULL;
```

### Rotation Logic (`POST /api/v1/auth/refresh`)

- Valid token (`used_at IS NULL` or within 30s overlap): issue new token, mark old `used_at = NOW()`, update `last_used_at` on every use.
- Valid token but `used_at` set AND outside overlap = **reuse detected**: revoke the entire family (`UPDATE refresh_tokens SET revoked_at = NOW() WHERE family_id = ?`), increment `users.token_version` (kicks all active sessions), invalidate Redis cache, force re-auth via Google/Apple + attestation, log `security.token_reuse_detected` with user_id, family_id, IP (as its rate-limit hash `rateLimitIpHash`, the same value as the rate-limit `key=` field: pseudonymised, not anonymous, since an unsalted IPv4 hash is reversible, so it stays personal data under UU PDP log retention), UA (quoted; control characters, quotes and backslashes stripped; at most 200 characters). Never token material. Shipped in `AuthRoutes` (#673).
- Revoked token: 401, force re-auth.

### Cleanup + Global Revocation

Cleanup (Cloud Scheduler `/internal/cleanup`, one daily run): `WHERE expires_at < NOW() - INTERVAL '1 day' OR last_used_at < NOW() - INTERVAL '90 days'`. A rotated token is kept with `used_at` set, so a later replay is recognised as reuse; the cleanup reaps it with the rest of its family.

> **Status: shipped** (`scheduled-retention-cleanup`, 2026-06; no migration — table + `refresh_tokens_expires_idx` in V2). The `POST /internal/cleanup` worker (OIDC-gated on its own subtree, mirrors `PrivacyFlipWorker`) runs this sweep. Two deliberate amendments of the wording above (design D2): (1) the daily expired-by-`expires_at` query and the (formerly weekly) stale-by-`last_used_at` query are merged into ONE idempotent run, `DELETE FROM refresh_tokens WHERE expires_at < NOW() - INTERVAL '1 day' OR last_used_at < NOW() - INTERVAL '90 days'`, executed **daily** (running an idempotent threshold DELETE daily rather than weekly is equally correct and removes a second Scheduler job); (2) the sweep is NOT filtered by `revoked_at`, so a revoked row past either threshold is reaped too. `last_used_at` is nullable — a never-used token (`last_used_at IS NULL`) is governed solely by the `expires_at` branch (a NULL comparison is UNKNOWN, never true).

Instant global revocation: JWT carries `token_version`; every authenticated request compares JWT vs DB. Redis cache TTL 5 min, explicit invalidation on increment; Redis down → direct DB query + circuit breaker alert.

### Revocation Latency per Use Case

| Use Case | Action | Latency |
|----------|--------|---------|
| Logout single device | Revoke refresh token row (a token first used more than 30 s ago is left as is: it can no longer rotate, and a replay still trips reuse detection) + delete the device's `user_fcm_tokens` row (optional `fcm_token` in the request) | ≤15 min (access token expires naturally — deliberate: no `token_version` bump so other devices stay signed in); pushes to the device stop immediately |
| Log out of all devices | ONE transaction: delete all refresh tokens + increment token_version + delete ALL `user_fcm_tokens` rows; invalidate cache | Instant (≤5 min cache); all pushes stop immediately |
| Ban / suspend | Update flag: every request re-reads it, and a refresh is refused (no `token_version` bump, [`06-Security-Privacy.md`](06-Security-Privacy.md) § Suspension vs Ban) | Instant |
| Delete account | Update flag + increment token_version + delete tokens | Instant |
| Refresh token reuse detected | Revoke family + increment + force re-auth | Instant |
| Normal token expire | Rotation | 0 (seamless) |

> **Amendment (`logout-revocation`, 2026-07):** the design-era "no conventional logout (WA/Telegram model)" posture was superseded by the shipped `POST /api/v1/auth/logout` / `logout-all` endpoints (`auth-session` spec) and the mobile Settings "Keluar" row (`mobile-settings` spec), which best-effort calls `logout` (refresh token + device FCM token) before its client-side wipe. Re-auth is still required on: first registration, new device, idle >30 days, switching accounts, "log out of all devices", reuse detection.

---

## Users Schema (Canonical)

> Mirrors V2 (`backend/ktor/src/main/resources/db/migration/V2__auth_foundation.sql`) plus subsequent column-add migrations through V15.

```sql
CREATE TABLE users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    username VARCHAR(60) NOT NULL UNIQUE,
    display_name VARCHAR(50) NOT NULL,
    bio VARCHAR(160),
    email TEXT,
    google_id_hash TEXT UNIQUE,
    apple_id_hash TEXT UNIQUE,
    apple_relay_email BOOLEAN DEFAULT FALSE,
    date_of_birth DATE NOT NULL,
    private_profile_opt_in BOOLEAN NOT NULL DEFAULT FALSE,
    privacy_flip_scheduled_at TIMESTAMPTZ,
    read_receipts_enabled BOOLEAN NOT NULL DEFAULT TRUE,              -- V51 (chat-read-receipts)
    is_shadow_banned BOOLEAN NOT NULL DEFAULT FALSE,
    is_banned BOOLEAN NOT NULL DEFAULT FALSE,
    suspended_until TIMESTAMPTZ,
    banned_at TIMESTAMPTZ,                                            -- V42
    ban_origin TEXT CHECK (ban_origin IN ('admin', 'csam')),          -- V42
    device_fingerprint_hash TEXT,
    token_version INT NOT NULL DEFAULT 0,
    username_last_changed_at TIMESTAMPTZ,
    invite_code_prefix VARCHAR(8) NOT NULL UNIQUE,
    analytics_consent JSONB NOT NULL DEFAULT '{"analytics": false, "crash": true, "ads_personalization": false}',
    subscription_status VARCHAR(32) NOT NULL DEFAULT 'free'
        CHECK (subscription_status IN ('free', 'premium_active', 'premium_billing_retry')),
    inviter_reward_claimed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ DEFAULT NOW(),
    deleted_at TIMESTAMPTZ,
    CHECK (date_of_birth <= (CURRENT_DATE - INTERVAL '18 years'))
);

CREATE INDEX users_username_lower_idx ON users (LOWER(username));
CREATE INDEX users_email_idx ON users(email) WHERE deleted_at IS NULL;
CREATE INDEX users_suspended_idx ON users(suspended_until) WHERE suspended_until IS NOT NULL;
CREATE INDEX users_subscription_idx ON users(subscription_status) WHERE deleted_at IS NULL;
CREATE INDEX users_privacy_flip_idx ON users(privacy_flip_scheduled_at) WHERE privacy_flip_scheduled_at IS NOT NULL;
```

**Notes**:
- 18+ registration only; `CHECK` backstops the application-layer age gate.
- `suspended_until` set together with `is_banned = TRUE` for time-boxed suspension; daily `/internal/unban-worker` flips back.
- `banned_at` / `ban_origin` (V42, #632) record the LIVE moderation action. Every write that starts one sets both in the same `UPDATE` as `is_banned = TRUE`, and in the same transaction closes the user's pending appeal as `superseded`. Those writes are:
  - admin suspend, and the report-queue `suspend_author_7d` resolution (`ban_origin = 'admin'`);
  - admin permanent ban, and the report-queue `ban_author` resolution (`'admin'`);
  - the CSAM takedown (`'csam'`).

  Both columns are read only while `is_banned`, so an unban leaves them as they are. A NULL `banned_at` means "start unknown" (a row banned before V42). The appeal flow uses them in three places: the own-status read scopes a decided appeal to the live action (`created_at` vs `banned_at`), approval refuses to lift an action the appeal was not filed against, and a CSAM-origin ban is owner-only to lift. Deliberately not on `visible_users`.
- `subscription_status` CHECK enforces the 3-state machine (`01-Business.md`).
- `inviter_reward_claimed_at` (DESIGN): lifetime sentinel for future referral system, set on 5th-referral milestone.
- `username VARCHAR(60)`: ceiling sized for worst-case auto-generated `{adjective}_{noun}_{uuid8hex}`; Premium customization (DESIGN) tightens to a 30-char user-facing cap.
- `display_name` / `bio`: filled at signup (`display_name`) and edited only by `PATCH /api/v1/user/profile` (`profile-edit`; JWT-`sub` live row only (`deleted_at IS NULL`, so a save racing the hard-delete worker cannot restore the tombstoned text), sanitize → `ContentLengthGuard` keys `user.display_name` = 50 / `user.bio` = 160 code points → reserved display names (`ReservedDisplayNames`, a list in code; `400 display_name_reserved`) → Layer 1 + 2 keyword moderation, any hit rejects with no write; failed saves capped 10/h). Neither column is on a write allowlist; reads join `users` live (no cache to bust).
- `username_last_changed_at` / `privacy_flip_scheduled_at` were DESIGN-reserved at V2; both are live now (`premium-username-customization` and `privacy-flip-worker` / `private-profile` respectively).
- `invite_code_prefix`: stable 8-char base32 = `base32(HMAC-SHA256(invite-code-secret, user_id.bytes))[0..8]`, populated at signup, resolves O(1). Implemented in `InviteCodePrefixDeriver.kt`.

**Effective private** = `(private_profile_opt_in = TRUE AND (subscription_status IN ('premium_active', 'premium_billing_retry') OR deleted_at IS NOT NULL)) OR (privacy_flip_scheduled_at IS NOT NULL AND privacy_flip_scheduled_at > now())` — a Premium opt-in, or the 72h privacy-flip grace window after a downgrade (applied by `privacy-flip-worker`). A deleted account needs no subscription: the hard-delete worker stores the outcome of the formula in `private_profile_opt_in` and clears the window, and no other writer changes the opt-in of a deleted row, so the posts of an account that was private when it was deleted stay hidden for good (operator decision 2026-12-18, [#718](https://github.com/aditrioka/nearyou-id/issues/718)). Every private read gate interpolates the ONE shared fragment `effectivePrivateSql(alias)` (`infra/supabase/.../EffectivePrivateSql.kt`), so no gate can drift from the formula (the search gate once dropped the grace term; fixed by `profile-post-tabs`). The gates: the profile read's self `isPrivate`, the profile header's `locationCity` (other-user), the profile post list (`GET /api/v1/users/{user_id}/posts`, 403 `profile_private` for a non-follower), others' posts in the liked list, search, the guest feed, other authors' posts in the signed-in Nearby and Global timelines (`private-profile-timeline-gate`), and others' posts in the export's `likes.csv`. One rule covers every list: a private author's posts are listed only to the author and the people who follow them. Each gate is lifted by a `follows` row from the viewer, which a guest cannot have. Following needs no gate, because it lists only followed authors. NOT gated: counts, the profile identity, and reads by a post id the caller already holds (post detail, edit history, replies, like count, chat cards). The user-facing opt-in writer is shipped too: `PATCH /api/v1/user/private-profile` (the `private-profile` capability — the sanctioned `@allow-privacy-write: user_settings` Settings-flow writer; an opt-out also clears `privacy_flip_scheduled_at`, the "confirm switch public" path). The third sanctioned writer is the admin resolve `POST /admin/privacy-flips/{user_id}/resolve` (`@allow-privacy-write: admin_resolve`): for one OVERDUE row it applies the worker's flip only when the locked `subscription_status = 'free'` and the account is not deleted, and otherwise only clears the stale schedule. The fourth is the hard-delete worker (`@allow-privacy-write: deletion`).

---

## Reserved Usernames Schema

```sql
CREATE TABLE reserved_usernames (
    username TEXT PRIMARY KEY,
    reason VARCHAR(64) NOT NULL,
    source VARCHAR(16) NOT NULL DEFAULT 'admin_added'
        CHECK (source IN ('seed_system', 'admin_added')),
    created_at TIMESTAMPTZ DEFAULT NOW(),
    updated_at TIMESTAMPTZ DEFAULT NOW()
);

CREATE INDEX reserved_usernames_source_idx ON reserved_usernames(source);
```

Triggers: auto-maintain `updated_at`; block DELETE/UPDATE on `source = 'seed_system'` rows. Flyway-seeded `seed_system` entries: `admin`, `support`, `moderator`, `system`, `nearyou`, `staff`, `official`, `akun_dihapus`, `deleted_user`, plus every 1-2 char lowercase string. All entries lowercase; signup checks `SELECT 1 FROM reserved_usernames WHERE username = LOWER(:candidate)` and on hit retries the next candidate.

---

## Rejected Identifiers Schema (Anti-Bypass for Under-18 Signup)

```sql
CREATE TABLE rejected_identifiers (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identifier_hash TEXT NOT NULL,
    identifier_type VARCHAR(8) NOT NULL CHECK (identifier_type IN ('google', 'apple')),
    reason VARCHAR(32) NOT NULL CHECK (reason IN ('age_under_18', 'attestation_persistent_fail')),
    rejected_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (identifier_hash, identifier_type)
);

CREATE INDEX rejected_identifiers_hash_idx ON rejected_identifiers(identifier_hash);
```

**Privacy note**: only the hashed Google/Apple identifier is stored — not DOB, email, or name. Purpose: stop a user who declared DOB <18 from retrying signup with a different DOB on the same identifier.

**Signup check**: `NOT EXISTS (SELECT 1 FROM rejected_identifiers WHERE identifier_hash = :hash AND identifier_type = :type)` before users-row insert. On hit, return the same under-18 rejection message (avoid confirming state to the user).

Retention: indefinite. Purgeable via legitimate adult re-verification workflow (support form + manual admin clear).

---

## Suspension Unban Worker

Cloud Scheduler daily at 04:00 WIB calls `/internal/unban-worker`:

```sql
UPDATE users SET is_banned = FALSE, suspended_until = NULL
WHERE is_banned = TRUE AND suspended_until IS NOT NULL
  AND suspended_until <= NOW() AND deleted_at IS NULL;
```

Audit log inserted per unban. Permanent bans (`suspended_until IS NULL`) are untouched.

---

## Privacy Flip Worker

> **Status: shipped** (`privacy-flip-worker`, 2026-06-17; no migration — column + index in V2, notification type in V10, system actor in V18). The hourly `/internal/privacy-flip-worker` (OIDC-gated on its own subtree, mirrors `SuspensionUnbanWorker`) runs a single data-modifying CTE: snapshot `users WHERE privacy_flip_scheduled_at IS NOT NULL AND privacy_flip_scheduled_at <= NOW() AND deleted_at IS NULL AND subscription_status = 'free'` `FOR UPDATE` (fail-closed: a row whose stored subscription reads premium — e.g. a late `BILLING_ISSUE` after the scheduling `EXPIRATION`, [#606](https://github.com/aditrioka/nearyou-id/issues/606) — is left OVERDUE for the admin resolve, never flipped) → `UPDATE … SET private_profile_opt_in = FALSE, privacy_flip_scheduled_at = NULL` → INSERT one `admin_actions_log` row per flip (`action_type = 'system_privacy_flip_applied'`, attributed to the seeded `system` sentinel actor; `docs/08` calls it `privacy_flip_applied` loosely — the running convention matches `system_unban_applied`). The set/clear half lives in the RevenueCat webhook handler (`subscription-billing-webhook`): `EXPIRATION` sets `COALESCE(privacy_flip_scheduled_at, NOW() + INTERVAL '72 hours')` for live private profiles (a deadline that passed while the row still read premium counts as not set) + emits `privacy_flip_warning` (nothing for a deleted account; while a deletion is pending the window is extended and no warning is sent, § Deletion Requests Schema); `INITIAL_PURCHASE`/`RENEWAL` clears it. The "bust Redis profile cache" step is a no-op today (profile reads uncached). **Invariant (migrated from follow-up #332):** any future profile read-cache MUST be busted by this worker in the same flip, or a downgraded user stays private in cached reads.

---

## Username Generation & Customization

### DB Constraints

`username VARCHAR(60) NOT NULL UNIQUE` + `users_username_lower_idx` are defined inline in the `users` table schema above; no additional ALTER needed.

### Atomic Generation Algorithm (signup-only)

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/auth/signup/UsernameGenerator.kt`. Produces ≤60 char username.

```
for attempt in 1..5:
    candidate = "{adj}_{noun}"                    if attempt <= 2  // ≤30 chars
              | "{adj}_{noun}_{modifier}"         if attempt <= 4  // ≤40 chars
              | "{adj}_{noun}_{random_5_digit}"   else             // ≤35 chars
    if EXISTS in reserved_usernames(LOWER(candidate)): continue
    if EXISTS in username_history(LOWER(candidate)) AND released_at > NOW(): continue
    try INSERT INTO users(..., username=candidate)  // success → return
    catch unique_violation → continue

# Worst-case fallback (≤60 chars, fits schema ceiling)
candidate = "{adj}_{noun}_{uuid8hex}"; INSERT
```

### Username History Schema (30-Day Release Hold)

Tracks historical usernames during the 30-day post-change release hold; used for collision check + impersonation prevention.

```sql
CREATE TABLE username_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    old_username VARCHAR(60) NOT NULL,
    new_username VARCHAR(60) NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    released_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX username_history_old_lower_idx ON username_history(LOWER(old_username));
CREATE INDEX username_history_released_idx ON username_history(released_at);
CREATE INDEX username_history_user_idx ON username_history(user_id, changed_at DESC);
```

- `released_at = changed_at + INTERVAL '30 days'`; a custom username cannot be claimed while `released_at > NOW()`.
- Rows kept indefinitely for audit. The `released_at` index is plain B-tree (PostgreSQL rejects partial-index predicates referencing `NOW()` because `NOW()` is `STABLE` not `IMMUTABLE`).

### Premium Customization Endpoint — DESIGN

> **Status: SHIPPED** (`premium-username-customization`, 2026-06-14). `PATCH /api/v1/user/username` + `GET /api/v1/username/check` are mounted (`id.nearyou.app.user.UsernameChangeService` / `UserUsernameRoutes`): validation pipeline (3-30 chars, charset regex, application-layer no-consecutive-dots, reserved/release-hold/uniqueness collision, profanity/UU ITE → reject upfront + `username_flagged` queue row), `SELECT … FOR UPDATE` transaction writing the rename + 30-day `username_history` release hold + `username_release_scheduled` notification, the `premium_username_customization_enabled` Remote Config kill switch, and the rate limits (1 successful change / 30 days **DB-authoritative on `username_last_changed_at`**, 10 failed attempts / h, 3 availability probes / day). The numeric anomaly-score increment on repeated flagged attempts is deferred to the anomaly-detection capability (Phase 4 #17). The mobile Settings UI (`mobile-premium-username`) and admin oversight (`admin-premium-username-oversight`) shipped as their own capabilities; the self-profile read exposes the caller's `usernameLastChangedAt` for the proactive cooldown.

---

## Post System Implementation

### Coordinate Storage Policy + Posts Schema

Posts carry 2 geography columns: `display_location` (the shown position: a 50-500m HMAC-derived shift at a new place, the place's earlier shown position at a known one; the source of a post's approximate position in Nearby) and `actual_location` (admin analytics + moderation + reverse geocoding only). Mirrors V4 + V11/V13 column adds.

```sql
CREATE TABLE posts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    author_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    content VARCHAR(280) NOT NULL,
    display_location GEOGRAPHY(POINT, 4326) NOT NULL,
    actual_location GEOGRAPHY(POINT, 4326) NOT NULL,
    city_name TEXT,
    city_match_type VARCHAR(16),
    image_id TEXT, -- Cloudflare image id; owner-validated against image_uploads on attach (V26)
    content_tsv TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED,
    is_auto_hidden BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ DEFAULT NOW(),
    updated_at TIMESTAMPTZ,
    deleted_at TIMESTAMPTZ
);

CREATE INDEX posts_display_location_idx ON posts USING GIST(display_location);
CREATE INDEX posts_actual_location_idx ON posts USING GIST(actual_location);
CREATE INDEX posts_content_tsv_idx ON posts USING GIN(content_tsv);
CREATE INDEX posts_content_trgm_idx ON posts USING GIN(content gin_trgm_ops);
CREATE INDEX posts_author_idx ON posts(author_id, created_at DESC) WHERE deleted_at IS NULL;
```

**Author self-delete** (`post-deletion`, `DELETE /api/v1/posts/{post_id}`): one author-scoped soft-delete statement, no other write:

```sql
UPDATE posts SET deleted_at = NOW()
 WHERE id = :post_id AND author_id = :caller AND deleted_at IS NULL;
```

The route answers `204` whatever the row count (another user's post, an already-deleted post and an unknown id are silent no-ops — anti-enumeration, the own-reply DELETE precedent); the `deleted_at IS NULL` guard keeps the first timestamp on a repeat. No rate limit, no `admin_actions_log` row. The row, its `post_edits`, `reports` and `moderation_queue` rows stay for admin moderation until the `/internal/cleanup` retention sweep hard-deletes the post 30 days after `deleted_at` (its likes, replies and `post_edits` cascade; `reports` / `moderation_queue` rows keep their own 1-year clock; a **pending** report, or a pending moderation-queue row other than `csam_detected`, on the post or one of its replies holds it); every user-facing read already excludes it through `visible_posts` / `deleted_at IS NULL`.

**`image_uploads` ownership ledger** (V26, `premium-image-upload-pipeline`): one row per image stored in Cloudflare Images — `cf_image_id TEXT PRIMARY KEY`, `uploader_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`, `created_at`, `safe_search_adult|violence|racy TEXT` (the Vision `Likelihood` enum name), `status TEXT CHECK (status IN ('uploaded','attached'))`. Binds each Cloudflare image to its uploader so `POST /api/v1/posts` can authorize the `image_id` attach (the otherwise-free-text `posts.image_id`); also the linkage point for the deferred CSAM subsystem, and the ledger the `orphan-image-cleanup` daily sweep (`POST /internal/cleanup-orphan-images`) scans — `status = 'uploaded'` rows older than 24h are deleted from Cloudflare Images together with their ledger rows. Daily quota/throttle live in Redis (rate-limit infra), not a count on this table. Indexed `(uploader_user_id, created_at DESC)`.

### Jitter Generation (HMAC-based, non-reversible)

> Step 1 mirrors `JdbcPostRepository.findPlacePosition` (called by `CreatePostService`), step 2 mirrors `shared/distance/src/commonMain/kotlin/id/nearyou/distance/JitterEngine.kt`.

```
JITTER_SECRET = secret from GCP Secret Manager (256-bit random, long-lived)

-- 1. A known place keeps its shown position.
place = oldest stored post of the author (created_at, id; deleted and hidden posts included)
        whose display_location is at most 750 m from the new post's position
if place: display_location = place.display_location

-- 2. A new place gets a shift.
jitter_seed = HMAC-SHA256(key=JITTER_SECRET, message=post_id.bytes)

bearing_radians = (bytes_to_uint32(jitter_seed[0..4]) / 2^32) * 2π
distance_meters = 50 + (bytes_to_uint32(jitter_seed[4..8]) / 2^32) * 450

display_location = offset_by_bearing(actual_location, bearing_radians, distance_meters)
```

**Properties**: posts by one author from one place share one shown position (`shared-place-post-position`). A shown position is at most 750m from the position sent with the post (`actual_location`). The shift of a new place is deterministic per `post_id` and non-reversible without `JITTER_SECRET`, with uniform bearing 0-2π and uniform distance 50-500m. The lookup reads `display_location` only, has the time limit of the Nearby query (5 seconds), and a failed lookup creates no post.

**Secret rotation**: long-lived. Rotate only on compromise. Not scheduled. A new secret alone changes new places only, because known places keep their shown position. A full rotation recalculates the entire posts table via Cloud Run Jobs: deleted posts included, per author from the oldest post to the newest, with both steps above. In that run step 1 looks only at posts that the run has already recalculated, never at positions from the old secret, and no post may be created while it runs.

### Query Rules (CI-lint-audited)

- The Nearby radius filter and distance use a post's approximate position: `display_location` on a 0.01° grid, a cell of about 1.1 km (`nearby-approximate-post-position`).
- Admin moderation/analytics use `actual_location`.
- Reverse geocoding `city_name` uses `actual_location` (the shown position can be up to 750m away, across an admin boundary).
- 5km floor + 1km rounding applied after fuzzing, on the server, before `distanceM` is sent (`:shared:distance` tests).
- Timeline responses carry no coordinates, only the rounded distance on Nearby (`timeline-display-only-location`).
- GIST index on both columns; storage +2x geography is negligible.

### Distance Floor + Rounding + Fuzz Order (`renderDistance`)

The shared `:shared:distance` module holds the one rule, as two PURE functions on `DistanceRenderer`. The Ktor backend sends `roundMeters(...)` as `distanceM`; the mobile app shows `render(distanceM)`:

```kotlin
fun roundMeters(distanceMeters: Double): Double = (max(distanceMeters, 5000.0) / 1000.0).roundToInt() * 1000.0
fun render(distanceMeters: Double): String = "${(roundMeters(distanceMeters) / 1000.0).roundToInt()}km"
```

Rounding twice changes nothing, so a rounded distance renders the same text as the unrounded one.

The input is an ALREADY-FUZZED distance (measured to the post's approximate position, which comes from `display_location`, never `actual_location`); fuzzing lives in `JitterEngine`, NOT the renderer, which never adds jitter (`openspec/specs/distance-rendering`). Order across the pipeline: fuzz first (crypto jitter) → take the post's 0.01° cell (§ Query Rules) → measure → floor at 5km (UX/privacy) → round to nearest 1km (display). Examples: actual 4.5km → fuzz 4.8km → cell 4.4km → floor 5km → "5km" (fuzz doesn't leak); actual 7.4km → fuzz 7.3km → cell 6.9km → "7km"; actual 7.6km → fuzz 7.7km → cell 8.1km → "8km".

**Hide Distance (Premium) is server-side field omission, NOT a renderer parameter** — the earlier `renderDistance(viewer, post, hideDistance)` sketch is superseded by the `hide-distance` capability. When the symmetric author-OR-viewer hide rule suppresses a post's distance for a viewer, the Nearby read path OMITS the `distanceM` field from the response (the renderer is simply not invoked for that post); `render` stays pure. See `openspec/specs/hide-distance` + `docs/01` § Hide Distance Mechanics.

### Post Edit History (Race-Safe Temporal Versioning)

```sql
CREATE TABLE post_edits (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    post_id UUID NOT NULL REFERENCES posts(id) ON DELETE CASCADE,
    edited_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    content_snapshot VARCHAR(280) NOT NULL,
    location_snapshot GEOGRAPHY NOT NULL,
    edited_by UUID NOT NULL REFERENCES users(id)
);

CREATE UNIQUE INDEX post_edits_temporal_idx ON post_edits(post_id, edited_at);
CREATE INDEX post_edits_post_id_idx ON post_edits(post_id, edited_at DESC);
```

Append-only: each edit inserts a new row with the **before-edit** snapshot, ordered by `edited_at DESC`. Retention: 1 year after `edited_at` (the `/internal/cleanup` sweep; held while the post is under moderation, as for the post purge), or sooner when the parent post is hard-deleted (cascade). Version label = `ROW_NUMBER() OVER (PARTITION BY post_id ORDER BY edited_at)` rendered as "Versi ke-N".

### Transactional Atomicity (mandatory)

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/post/CreatePostService.kt` and the shipped post-edit service (`premium-post-editing`).

```sql
BEGIN;
SELECT id, content, actual_location, author_id
FROM posts
WHERE id = :post_id AND author_id = :user_id
    AND created_at > NOW() - INTERVAL '30 minutes'
    AND deleted_at IS NULL
FOR UPDATE;

INSERT INTO post_edits (post_id, content_snapshot, location_snapshot, edited_at, edited_by)
SELECT id, content, actual_location, clock_timestamp(), author_id
FROM posts WHERE id = :post_id;

UPDATE posts SET content = :new_content, updated_at = NOW() WHERE id = :post_id;
COMMIT;
```

App-level retry on `unique_violation` edge case (sub-microsecond collision): rollback + 409 CONFLICT "Coba lagi sebentar."

**Edit re-moderation (shipped, `premium-post-editing` design D1).** The edit transaction re-runs the same moderation pipeline as creation, mirroring `CreatePostService` (the moderate-before-content-write contract is Detekt-enforced by `ContentWriteRequiresModerationRule`): the synchronous keyword `TextModerator` verdict is taken **before** the snapshot+UPDATE above — a **reject** verdict aborts the edit (`400 content_moderated_profanity`, nothing persists, no Layer-3 dispatch); a **flag** verdict lets the edit persist AND inserts a `moderation_queue` row **in the same transaction**; after a successful commit, the fire-and-forget Layer-3 dispatch runs on the new content (same flow as `06-Security-Privacy.md` § Endpoint Flow). This closes the create-clean→edit-toxic laundering path. Authoritative: `openspec/specs/post-editing/spec.md` § "Edited content is re-moderated before it is persisted".

---

## Follow Schema

> Mirrors V6 (`V6__follows.sql`) and `backend/ktor/src/main/kotlin/id/nearyou/app/follow/FollowService.kt`.

```sql
CREATE TABLE follows (
    follower_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    followee_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (follower_id, followee_id),
    CHECK (follower_id != followee_id)
);

CREATE INDEX follows_follower_idx ON follows(follower_id, created_at DESC);
CREATE INDEX follows_followee_idx ON follows(followee_id, created_at DESC);
```

**Rules**: block applies bidirectional DELETE on both rows. Following a private-profile user is allowed (server creates the row); visibility of their posts is gated by a `follows` row in the query — in the profile post list, the profile header location, the viewer's liked list, search, and the Nearby and Global timelines (§ Effective private lists the gates). Follow/unfollow rate limit: 50/hour.

---

## Post Likes Schema

> Mirrors V7 (`V7__post_likes.sql`) and `backend/ktor/src/main/kotlin/id/nearyou/app/engagement/LikeService.kt`. V7 shipped in change `post-likes-v7`.

```sql
CREATE TABLE post_likes (
    post_id UUID NOT NULL REFERENCES posts(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (post_id, user_id)
);

CREATE INDEX post_likes_user_idx ON post_likes(user_id, created_at DESC);
CREATE INDEX post_likes_post_idx ON post_likes(post_id, created_at DESC);
```

Like counter aggregation reads via `JOIN visible_users` to exclude shadow-banned contributors from the public counter, on `GET /likes/count` and on every post read (§ Public like count).

Rate limit: Free 10/day + 500/hour burst, Premium unlimited + 500/hour burst (see Layer 2 table below).

---

## Post Replies Schema

> Mirrors V8 (`V8__post_replies.sql`) and `backend/ktor/src/main/kotlin/id/nearyou/app/engagement/ReplyService.kt`. V8 shipped in change `post-replies-v8` — schema + POST/GET/DELETE endpoints + `reply_count` on both timelines. The auto-hide trigger (via `reports.target_type = 'reply'`) and rate limiting under `reply-rate-limit` are tracked separately.

```sql
CREATE TABLE post_replies (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    post_id UUID NOT NULL REFERENCES posts(id) ON DELETE CASCADE,
    author_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    content VARCHAR(280) NOT NULL,
    is_auto_hidden BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ,
    deleted_at TIMESTAMPTZ
);

CREATE INDEX post_replies_post_idx ON post_replies(post_id, created_at DESC) WHERE deleted_at IS NULL;
CREATE INDEX post_replies_author_idx ON post_replies(author_id, created_at DESC) WHERE deleted_at IS NULL;
```

- Flat structure (no nested reply-to-reply threading in MVP). Max 280 chars (matches post length). Free 20/day, Premium unlimited.
- Soft delete only (tombstone label on the parent post's reply list).
- `is_auto_hidden` flag is set by the same 3-unique-reporters auto-hide trigger when `reports.target_type = 'reply'`.
- Block-aware read path: exclude replies from blocked users (both directions) AND replies where `is_auto_hidden = TRUE` unless the viewer is the author AND replies from shadow-banned authors unless the viewer is the author (`LEFT JOIN visible_users` + `(vu.id IS NOT NULL OR pr.author_id = :viewer)` — `shadow-ban-feed-self-visibility`; a shadow-banned user still sees their OWN replies in any thread they can read).

---

## Reports Schema

> Mirrors V9 (`V9__reports_moderation.sql`).

```sql
CREATE TABLE reports (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    reporter_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    target_type VARCHAR(16) NOT NULL CHECK (target_type IN ('post', 'reply', 'user', 'chat_message')),
    target_id UUID NOT NULL,
    reason_category VARCHAR(32) NOT NULL CHECK (reason_category IN (
        'spam', 'hate_speech_sara', 'harassment', 'adult_content',
        'misinformation', 'self_harm', 'csam_suspected', 'other'
    )),
    reason_note VARCHAR(200),
    status VARCHAR(16) NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'actioned', 'dismissed')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    reviewed_at TIMESTAMPTZ,
    reviewed_by UUID REFERENCES admin_users(id) ON DELETE SET NULL,
    UNIQUE (reporter_id, target_type, target_id)
);

CREATE INDEX reports_status_idx ON reports(status, created_at DESC);
CREATE INDEX reports_target_idx ON reports(target_type, target_id);
CREATE INDEX reports_reporter_idx ON reports(reporter_id, created_at DESC);
```

- `reporter_id` ON DELETE CASCADE (column is NOT NULL); the hard-delete worker keeps the `users` row as a tombstone, so the cascade does not fire and submitted reports stay, without a name (`account-hard-delete-worker` spec).
- `reviewed_by` ON DELETE SET NULL so admin churn doesn't erase moderation history.

**Auto-hide trigger**: when 3 distinct reporters (accounts >7 days old) report the same `(target_type, target_id)`, the server sets `posts.is_auto_hidden = TRUE` (or `post_replies.is_auto_hidden`) and inserts a `moderation_queue` row. The unique `(reporter_id, target_type, target_id)` prevents the same user inflating the count via repeat reports.

---

## Moderation Queue Schema

```sql
CREATE TABLE moderation_queue (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    target_type VARCHAR(16) NOT NULL CHECK (target_type IN ('post', 'reply', 'user', 'chat_message')),
    target_id UUID NOT NULL,
    trigger VARCHAR(32) NOT NULL CHECK (trigger IN (
        'auto_hide_3_reports', 'perspective_api_high_score', 'uu_ite_keyword_match',
        'admin_flag', 'csam_detected', 'anomaly_detection', 'username_flagged'
    )),
    status VARCHAR(16) NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'resolved')),
    resolution VARCHAR(32)
        CHECK (resolution IS NULL OR resolution IN (
            'keep', 'hide', 'delete', 'shadow_ban_author', 'suspend_author_7d', 'ban_author',
            'accept_flagged_username', 'reject_flagged_username'
        )),
    priority SMALLINT NOT NULL DEFAULT 5,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resolved_at TIMESTAMPTZ,
    resolved_by UUID REFERENCES admin_users(id),
    notes TEXT,
    UNIQUE (target_type, target_id, trigger)
);

CREATE INDEX moderation_queue_status_idx ON moderation_queue(status, priority, created_at);
CREATE INDEX moderation_queue_target_idx ON moderation_queue(target_type, target_id);
```

The UNIQUE constraint prevents duplicate queue entries for the same item + trigger combo. Multi-trigger items (e.g., both auto-hide and the Layer 3 classifier) produce one row per trigger and surface together in the admin UI grouped by `(target_type, target_id)`.

`admin_flag` rows have one writer, the admin flag action `POST /admin/moderation-queue/flag` (`admin-moderation-queue` spec; `ModerationQueueFlagRepository`). It upserts: a pending flag is a no-op, and a resolved flag is reopened in place (status back to `pending`, resolution cleared, `created_at = NOW()`), the same shape as the `username_flagged` writer. The Report Queue's representative-row join skips `admin_flag` rows, which are triaged on the Moderation Queue.

---

## Notifications Schema (DB-Persisted)

> Mirrors V10 (`V10__notifications.sql`) + `backend/ktor/src/main/kotlin/id/nearyou/app/notifications/NotificationEmitter.kt`. V10 is the canonical authority for the type catalog, as widened by V40 (`V40__notifications_type_appeal_decided.sql`, +`appeal_decided` — the same inline `notifications_type_check` constraint, swapped in place).

```sql
CREATE TABLE notifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type VARCHAR(48) NOT NULL CHECK (type IN (
        'post_liked', 'post_replied', 'followed', 'chat_message',
        'subscription_billing_issue', 'subscription_expired',
        'post_auto_hidden', 'account_action_applied', 'data_export_ready',
        'chat_message_redacted', 'privacy_flip_warning', 'username_release_scheduled',
        'apple_relay_email_changed',
        'appeal_decided'  -- V40
    )),
    actor_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    target_type VARCHAR(16),
    target_id UUID,
    body_data JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    read_at TIMESTAMPTZ
);

CREATE INDEX notifications_user_unread_idx 
    ON notifications(user_id, created_at DESC) WHERE read_at IS NULL;
CREATE INDEX notifications_user_all_idx 
    ON notifications(user_id, created_at DESC);
```

`body_data` stores type-specific JSON (excerpts, billing grace end date, etc.). Retention: 90 days auto-purge via `/internal/cleanup`. Delivered via FCM push in parallel; the DB row is the source of truth for the in-app list.

> **Status: shipped** (`scheduled-retention-cleanup`, 2026-06; no migration — `notifications_user_all_idx` in V10 serves it). The `POST /internal/cleanup` worker runs `DELETE FROM notifications WHERE created_at < NOW() - INTERVAL '90 days'` (type-agnostic — no `type` exempted, not filtered by `read_at`) on a **single daily** schedule (design D2 — all sweeps share one Scheduler job; no separate weekly job).

**Event type catalog** (V10 shipped this; table amended 2026-04-24, PR [#24](https://github.com/aditrioka/nearyou-id/pull/24)): canonical addressing is `(target_type, target_id)` on the outer row — that column pair is what deep-links route to; outer `(target_type='post', target_id=<post_id>)` answers "which post". `body_data` carries only what the outer pair can't supply: excerpts, secondary entity IDs (`reply_id`, since target points at the parent), status strings, timestamps, `reason` for auto-hide copy. Do NOT duplicate `target_id` inside `body_data`. For `chat_message_redacted`, target_id is the redacted message; `conversation_id` names the thread to route to. Two by-id reads resolve the targets the outer pair cannot open directly (`notification-reply-and-redaction-deep-link`): a `reply` target (`post_auto_hidden` on a reply) opens its parent post via `GET /api/v1/replies/{reply_id}/post` (detail scrolls to the reply), and the actor-less `chat_message_redacted` gets its thread partner via `GET /api/v1/conversations/{conversation_id}`. `body_data` carries no actor identity. The `GET /api/v1/notifications` list resolves `actor_username` / `actor_display_name` at read time, in the same SELECT, via `LEFT JOIN visible_users` on `actor_user_id` plus a bidirectional `user_blocks` exclusion between the recipient and the actor (`notification-actor-identity`). So the name follows renames, and it is omitted for a deleted, shadow-banned or blocked actor. A chat notification and its message are visible together (`read-surface-visibility-alignment`): a `chat_message` or `chat_message_redacted` row is part of the recipient's notifications only while the thread shows them the message, by the thread's own sender rule. One shared predicate in `WHERE` (`JdbcNotificationRepository.VISIBLE_TO_RECIPIENT_PREDICATE`) applies this to the list, the unread count, both mark-read endpoints and the data export; nothing is written, so the row returns with its `created_at` and `read_at`. Once an admin has redacted the message, the list returns the `chat_message` row with `preview` null; a `post_replied` row has `reply_excerpt` null once its reply is deleted, while moderation hides it, and while its actor's name is omitted. The stored `body_data` stays as emitted. See `V10__notifications.sql` + `NotificationWritePathTest.kt` for shipped shapes.

| Type | Trigger | Actor | `target_type` | Body data |
|------|---------|-------|---------------|-----------|
| `post_liked` | Another user likes a post | liker | `post` | `{post_excerpt}` |
| `post_replied` | Another user replies | replier | `post` (the replied-to post) | `{reply_id, reply_excerpt}` |
| `followed` | Another user follows | follower | NULL | `{}` |
| `chat_message` | New chat message | sender | `message` | `{conversation_id, preview}` |
| `subscription_billing_issue` | RevenueCat `BILLING_ISSUE` | NULL | NULL | `{grace_end_at}` |
| `subscription_expired` | Premium period lapsed | NULL | NULL | `{}` |
| `post_auto_hidden` | 3 reports auto-hid user's post or reply | NULL | `post` or `reply` (dynamic) | `{reason}` |
| `account_action_applied` | Admin action on user | NULL | NULL | `{action_type, reason, suspended_until}` |
| `data_export_ready` | Export worker finished | NULL | NULL | `{signed_url, expires_at}` |
| `chat_message_redacted` | Admin redacted a message the user participates in | NULL | `message` | `{conversation_id}` |
| `privacy_flip_warning` | Downgrade-to-Free with private profile, flip scheduled (not while an account deletion is pending); or an account restored during the waiting period, whose 72h start again | NULL | NULL | `{privacy_flip_scheduled_at}` |
| `username_release_scheduled` | Custom username change confirmed; old handle releases at `released_at` | NULL | NULL | `{old_username, released_at}` |
| `apple_relay_email_changed` | Apple S2S `email-disabled`/`email-enabled` event | NULL | NULL | `{relay_enabled}` |
| `appeal_decided` | Admin approved/rejected the user's appeal (V40) — **in-app only, no FCM** | NULL | `appeal` | `{decision}` (`approved`/`rejected`; never the free-text reason) |

Amended 2026-07-11 (follow-up [#433](https://github.com/aditrioka/nearyou-id/issues/433)): `apple_relay_email_changed` body_data was specced as `{new_email_masked}`, but the S2S `email-disabled`/`email-enabled` events carry no email — the shipped writer (`AppleS2SRoutes`) records the new flag state as `{relay_enabled}`. A masked email belongs to the separate sign-in-time relay-change detection path (§ Apple Sign-In Specifics above), which may extend this shape when it ships.

---

## Deletion Requests Schema

```sql
CREATE TABLE deletion_requests (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    scheduled_hard_delete_at TIMESTAMPTZ NOT NULL,
    cancelled_at TIMESTAMPTZ,
    executed_at TIMESTAMPTZ,
    source VARCHAR(32) NOT NULL CHECK (source IN (
        'user', 'apple_s2s_consent_revoked', 'apple_s2s_account_delete', 'admin'
    ))
);

CREATE INDEX deletion_requests_scheduled_idx
    ON deletion_requests(scheduled_hard_delete_at)
    WHERE executed_at IS NULL AND cancelled_at IS NULL;

CREATE INDEX deletion_requests_immediate_idx
    ON deletion_requests(requested_at)
    WHERE source = 'apple_s2s_account_delete'
      AND executed_at IS NULL
      AND cancelled_at IS NULL;

-- V39 (issue #347): at most one pending GRACE row per user, so the idempotent
-- request / consent-revoked inserts hold under concurrent double-POST
-- (they pair it with ON CONFLICT DO NOTHING). Apple account-delete rows are
-- excluded: that path escalates an already-pending grace row by design.
CREATE UNIQUE INDEX deletion_requests_one_pending_grace_idx
    ON deletion_requests(user_id)
    WHERE cancelled_at IS NULL
      AND executed_at IS NULL
      AND source <> 'apple_s2s_account_delete';
```

**Source semantics**: `user` / `admin` / `apple_s2s_consent_revoked` → `NOW() + 30 days`, 30-day cancellable grace. `apple_s2s_account_delete` → `NOW()`, no grace (Apple-required).

- Cancellation sets `cancelled_at`; `apple_s2s_account_delete` rows cannot be cancelled.
- **Privacy window**: while a request is pending, a running `privacy_flip_scheduled_at` is moved to `MAX(scheduled_hard_delete_at) + 30 days` (a later date is kept), by the request or by the `EXPIRATION` event, whichever comes second. A cancellation that leaves no pending request cuts it to `NOW() + 72 hours` and writes a `privacy_flip_warning`. Lock order: `deletion_requests` first, then the `users` row by id alone, and only then the test of the window (`PrivacyWindow.kt`).
- **Immediate-execution for `apple_s2s_account_delete`**: the Apple S2S handler inserts the row AND synchronously enqueues a one-shot tombstone+cascade job before responding to Apple. If the sync job fails, the daily worker backstops via `deletion_requests_immediate_idx`.
- Daily hard-delete worker: scans `scheduled_hard_delete_at <= NOW() AND executed_at IS NULL AND cancelled_at IS NULL`, runs tombstone (which also records whether the account was private, § Effective private) + embedded-post snapshot author scrub (`chat_messages.embedded_post_author_id`, V38) + cascade + deletion-log write (copied to R2 after the commits), sets `executed_at = NOW()`.

---

## Data Export Requests Schema

Backs the UU-PDP data-portability producer (`account-data-export`, V30). The trigger endpoint `POST /api/v1/account/export` enqueues a `pending` row; the OIDC worker `/internal/data-export-worker` gathers the § Data Export Scope Matrix (`06-Security-Privacy.md`), packs a JSON+CSV ZIP, uploads to R2, and transitions the row through its lifecycle. The export-ready signal reuses the existing `data_export_ready` notification (V10 catalog, `body_data {signed_url, expires_at}`) — no `notifications` change.

```sql
CREATE TABLE data_export_requests (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status              VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (status IN (
                            'pending', 'processing', 'ready', 'expired', 'failed'
                        )),
    requested_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    started_at          TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    r2_object_key       TEXT,
    download_expires_at TIMESTAMPTZ,
    attempt_count       INT NOT NULL DEFAULT 0,
    error               TEXT
);

CREATE INDEX data_export_requests_pending_idx
    ON data_export_requests(requested_at)
    WHERE status = 'pending';

CREATE UNIQUE INDEX data_export_requests_one_active_idx
    ON data_export_requests(user_id)
    WHERE status IN ('pending', 'processing');

CREATE INDEX data_export_requests_user_recent_idx
    ON data_export_requests(user_id, requested_at DESC);
```

- **Status state machine**: `pending` → `processing` (worker claims via an optimistic `UPDATE … WHERE status='pending'` affected-rows guard, so concurrent worker invocations never double-process) → `ready` (archive uploaded, 24h signed URL issued, `data_export_ready` notification emitted; the best-effort Resend email is skipped while the server stores no address) → `expired` (derived on read once `download_expires_at` passes; persisted, with `r2_object_key` nulled, when the `/internal/cleanup` retention sweep deletes the archive object) | `failed` (gather/upload error after retries; `attempt_count++`).
- **Structural idempotency**: `data_export_requests_one_active_idx` permits only one `pending|processing` row per user — a second enqueue raises a unique-violation the route maps to "return the existing request". A `ready`/`expired`/`failed` row does NOT block a fresh request.
- **Delivery**: the in-app `data_export_ready` notification is the **durable** channel; the Resend email is best-effort (today always skipped, `reason=no_email`: the server stores no email address) and a send failure on an already-`ready` export does NOT revert it. Signed-URL TTL 24h, and a re-read presigns only the time left in that window; the `/internal/cleanup` retention sweep deletes the export object after the window (no R2 lifecycle rule is relied on).
- Both partial-index `WHERE` clauses filter on `status` only — `NOW()`-free (the partial-index invariant).

---

## Admin Users Schema

```sql
CREATE TABLE admin_users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email TEXT NOT NULL UNIQUE,
    display_name VARCHAR(100) NOT NULL,
    password_hash TEXT NOT NULL,                  -- Argon2id
    totp_secret_encrypted BYTEA,                  -- AES-256, key in GCP Secret Manager
    webauthn_enrolled BOOLEAN NOT NULL DEFAULT FALSE,
    role VARCHAR(16) NOT NULL CHECK (role IN ('owner', 'admin', 'moderator', 'read_only')),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_login_at TIMESTAMPTZ,
    enrollment_token_hash TEXT,                   -- V48: SHA-256 hex of the single-use enrollment link token
    enrollment_expires_at TIMESTAMPTZ,            -- V48
    CONSTRAINT admin_users_enrollment_pair_check
        CHECK ((enrollment_token_hash IS NULL) = (enrollment_expires_at IS NULL))
);
CREATE UNIQUE INDEX admin_users_enrollment_token_idx
    ON admin_users (enrollment_token_hash) WHERE enrollment_token_hash IS NOT NULL;

CREATE TABLE admin_webauthn_credentials (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id UUID NOT NULL REFERENCES admin_users(id) ON DELETE CASCADE,
    credential_id BYTEA NOT NULL UNIQUE,
    public_key BYTEA NOT NULL,
    sign_count BIGINT NOT NULL DEFAULT 0,
    device_label TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMPTZ
);

CREATE TABLE admin_sessions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id UUID NOT NULL REFERENCES admin_users(id) ON DELETE CASCADE,
    session_token_hash TEXT NOT NULL UNIQUE,
    csrf_token_hash TEXT NOT NULL,
    ip INET NOT NULL,
    user_agent TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_active_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ
);

CREATE INDEX admin_sessions_admin_idx ON admin_sessions(admin_id, created_at DESC);
CREATE INDEX admin_sessions_active_idx ON admin_sessions(expires_at) WHERE revoked_at IS NULL;

CREATE TABLE admin_webauthn_challenges (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id UUID REFERENCES admin_users(id) ON DELETE CASCADE,
    challenge BYTEA NOT NULL,
    ceremony VARCHAR(16) NOT NULL CHECK (ceremony IN ('registration', 'authentication')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ
);

CREATE INDEX admin_webauthn_challenges_admin_idx ON admin_webauthn_challenges(admin_id, created_at DESC);
CREATE INDEX admin_webauthn_challenges_cleanup_idx ON admin_webauthn_challenges(expires_at) WHERE consumed_at IS NULL;
```

**Passkeys (`admin-account-security-passkeys`).** An account signs in with password + TOTP until it has a row in `admin_webauthn_credentials`; from then on only with password + passkey. `webauthn_enrolled` is a display copy of "has at least one credential", written in the same transaction as every passkey change; sign-in and the session gate read the credentials table. Outside `test` / `dev` / `development` / `staging`, a session of an admin without a passkey reaches only Account security and Logout. Session timeout 30 min idle (via `last_active_at`).

**Panel-created admins (V48, `admin-account-management`).** V48 adds `enrollment_token_hash TEXT` and `enrollment_expires_at TIMESTAMPTZ` to `admin_users`: both NULL or both set (`admin_users_enrollment_pair_check`), with a partial unique index on the hash. An owner creates an account from `/admin/admin-accounts`. The row starts with no usable credential (`totp_secret_encrypted` NULL, the password hash of a discarded random secret) and a single-use enrollment link valid for 24 h; only the SHA-256 hex of its 256-bit token is stored. The new admin opens `/admin/enroll/<token>` and sets their own password and TOTP; one conditional UPDATE consumes the link. Deactivation and role change revoke every live `admin_sessions` row of the account in the same transaction. Accounts are never hard-deleted, and the last sign-in-capable owner (active, `role = 'owner'`, TOTP enrolled) cannot be deactivated or demoted. An owner's **sign-in reset** deletes the account's passkeys, clears its TOTP secret and password, revokes its sessions and issues a new link, all in one transaction; nobody can reset their own account, so the last owner is never reset. The bootstrap script remains the way to create the first owner.

### Admin Session Cookie + WebAuthn

Classic server-side sessions (not JWT), since the Admin Panel is a stateful Ktor + HTMX app.

- **Cookie** `__Host-admin_session` with `Secure; HttpOnly; SameSite=Strict; Path=/` (NO `Domain` attribute — the `__Host-` name prefix per RFC 6265bis §4.1.3.2 locks the cookie host-only to the origin that sets it; any `Domain` attribute makes the browser reject the `Set-Cookie`); value = opaque 256-bit random token, base64url encoded. SHA256 stored in `admin_sessions.session_token_hash` (lookup by hash, plain never persisted).
- **CSRF**: second 256-bit token per session, returned in login response body, SHA256 stored in `admin_sessions.csrf_token_hash`. State-changing requests must include `X-CSRF-Token`; mismatch → 403 + audit log `admin_csrf_violation`. Regenerated on every successful login.
- **Privilege-escalation rotation**: any change to `admin_users.role` rotates the affected admin's session cookies.
- **Two auth providers** read that cookie: `admin` for the panel, and `admin-enrolling` for Account security and Logout, which also admits an admin who still has to register a required passkey. `POST /internal/csam-webhook` reads the session outside both and applies the same rule itself.

**WebAuthn ceremonies.** Both are two ordinary form posts; `admin.js` runs the browser prompt in between.

| Ceremony | Step 1 | Step 2 |
|----------|--------|--------|
| Registration (signed in, session at most 15 min old) | `POST /admin/security/passkeys/challenge` | `POST /admin/security/passkeys` |
| Sign-in | `POST /admin/login` with the correct password | `POST /admin/login/passkey` |

- The relying party is the exact origin in `ADMIN_WEBAUTHN_ORIGIN`, never the request's `Host` header; its host is the RP ID. Unset, or not a plain lower-case `https` origin outside local environments, means passkeys are unavailable: an `ERROR` line at startup (`event=admin_webauthn_unavailable`), and registration and passkey sign-in are refused.
- A challenge is 32 random bytes, inserted with `expires_at = NOW() + INTERVAL '5 minutes'`. One conditional `UPDATE` sets `consumed_at = NOW()` **before** anything is verified, so a challenge allows one attempt, whether it succeeds or fails.
- Checked: ceremony type, challenge, origin, RP ID, user verification (required), signature, signature counter, and that the passkey and any returned user handle belong to the admin of the challenge. Attestation is `none`. A counter that does not increase is refused and logged as `event=admin_passkey_counter_regression`.
- Every sign-in, and every write from Account security or Admin accounts, first locks the admin's row `FOR NO KEY UPDATE` and re-checks it and the acting session, so a sign-in or a pending change cannot outlive a reset that commits meanwhile.
- `public_key` is the COSE key as CBOR; `credential_id` is the raw bytes.

Weekly cleanup deletes rows where `expires_at < NOW() - INTERVAL '1 day' AND consumed_at IS NULL`.

---

## Admin Regions Schema

> Mirrors V11/V12 (`V11__admin_regions.sql`, `V12__admin_regions_seed.sql`).

```sql
CREATE TABLE admin_regions (
    id SERIAL PRIMARY KEY,
    name TEXT NOT NULL,
    parent_id INT REFERENCES admin_regions(id),
    level VARCHAR(32) NOT NULL CHECK (level IN ('province', 'kabupaten_kota', 'kotamadya')),
    source VARCHAR(8) NOT NULL CHECK (source IN ('BPS', 'OSM')),
    geom GEOGRAPHY(MULTIPOLYGON, 4326) NOT NULL,
    geom_centroid GEOGRAPHY(POINT, 4326) NOT NULL,
    created_at TIMESTAMPTZ DEFAULT NOW()
);

CREATE INDEX admin_regions_geom_idx ON admin_regions USING GIST(geom);
CREATE INDEX admin_regions_centroid_idx ON admin_regions USING GIST(geom_centroid);
CREATE INDEX admin_regions_level_idx ON admin_regions(level);
CREATE INDEX admin_regions_parent_idx ON admin_regions(parent_id);
```

V12 seed: 38 provinces + 514 kabupaten/kota (including all 6 DKI children), polygons simplified to ~5.5 m tolerance + 6-decimal `ST_AsText` precision (33 MB total). Coastal kabupaten (48 of 514) carry a 12 nautical mile (~22 km) maritime buffer. IDs = stable OSM relation IDs. Reproducible re-seed pipeline lives at `dev/scripts/import-admin-regions/`.

---

## Timeline Implementation

### Composite Indexes + Block-Aware Query Patterns

```sql
CREATE INDEX posts_timeline_cursor_idx ON posts (created_at DESC, id DESC) WHERE deleted_at IS NULL;
CREATE INDEX posts_nearby_cursor_idx ON posts USING GIST (display_location, created_at) WHERE deleted_at IS NULL;
```

**Nearby** — mirrors `infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostsTimelineRepository.kt`. Update both when changing the canonical query shape (refreshed 2026-06-10, audit finding 02-M3; author-identity join added by `mobile-timeline-card-redesign`; viewer-aware two-arm shape added by `shadow-ban-feed-self-visibility` — a shadow-banned author keeps seeing their OWN posts via the self arm while everyone else's view is unchanged):
```sql
SELECT p.id,
       p.author_id,
       p.author_username,
       p.author_display_name,
       p.author_is_premium,
       p.content,
       ST_Distance(<approximate position of p>, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS distance_m,   -- APPROXIMATE_LOCATION_SQL
       p.city_name,
       p.image_id,
       p.author_hides_distance,
       p.created_at,
       (pl.user_id IS NOT NULL) AS liked_by_viewer,
       c.n AS reply_count,
       (<visible likes of p>) AS like_count,   -- VISIBLE_LIKE_COUNT_SQL, § Public like count
       (SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id) AS edited_at   -- POST_EDITED_AT_SQL
  FROM (
      (   -- visible arm: everyone else's posts — V20 view + bidirectional block exclusion
          SELECT p.id, p.author_id, u.username AS author_username,
                 u.display_name AS author_display_name,
                 <Premium badge of u> AS author_is_premium, p.content,   -- premiumBadgeSql("u"), § Author Premium badge
                 p.display_location, p.city_name, p.image_id, p.created_at,
                 (u.hide_distance_opt_in AND u.subscription_status IN ('premium_active', 'premium_billing_retry')) AS author_hides_distance
            FROM visible_posts p          -- auto-hide + soft-delete + author shadow-ban via the V28 view
            JOIN users u ON u.id = p.author_id   -- raw users: a tombstoned author renders 'Akun Dihapus'; shadow-ban-safe (visible_posts already excluded shadow-banned authors; account-deletion-tombstone)
           WHERE p.author_id <> :viewer_id               -- disjoint from the self arm (UNION ALL stays duplicate-free)
             AND <radius filter on p>                      -- WITHIN_RADIUS_SQL, below
             AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
             AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
             AND (NOT <effective private on u>                       -- effectivePrivateSql("u"), § Effective private
                  OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer_id))
             AND (p.created_at, p.id) < (:cursor_ts, :cursor_id)   -- omitted on the first page
           ORDER BY p.created_at DESC, p.id DESC
           LIMIT 31
      )
      UNION ALL
      (   -- self arm: the viewer's own posts — the § Shadow Ban own-content exception at the feed layer.
          -- No is_auto_hidden filter (auto-hide is author-transparent: post_auto_hidden notification);
          -- no shadow-ban filter (self-visibility is the point); soft-deleted stays hidden;
          -- no user_blocks (self-blocks are CHECK-impossible). Raw posts/users reads are
          -- @AllowRawPostsRead-allowlisted, scoped to author_id = :viewer_id.
          SELECT p.id, p.author_id, u.username AS author_username,
                 u.display_name AS author_display_name,
                 <Premium badge of u> AS author_is_premium, p.content,   -- premiumBadgeSql("u"), § Author Premium badge
                 p.display_location, p.city_name, p.image_id, p.created_at,
                 (u.hide_distance_opt_in AND u.subscription_status IN ('premium_active', 'premium_billing_retry')) AS author_hides_distance
            FROM posts p
            JOIN users u ON u.id = p.author_id
           WHERE p.author_id = :viewer_id
             AND p.deleted_at IS NULL
             AND <radius filter on p>                      -- WITHIN_RADIUS_SQL, below
             AND (p.created_at, p.id) < (:cursor_ts, :cursor_id)   -- omitted on the first page
           ORDER BY p.created_at DESC, p.id DESC
           LIMIT 31   -- per-arm top-N keeps posts_author_idx early-exit
      )
  ) p
  LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer_id
  LEFT JOIN LATERAL (
      SELECT COUNT(*) AS n
        FROM post_replies pr
        JOIN visible_users vu ON vu.id = pr.author_id   -- counter stays viewer-independent, incl. self rows
       WHERE pr.post_id = p.id
         AND pr.deleted_at IS NULL
  ) c ON TRUE
 ORDER BY p.created_at DESC, p.id DESC
 LIMIT 31;  -- page-size 30 + one probe row for next_cursor
```

The two shared fragments (`nearby-approximate-post-position`):
```sql
-- APPROXIMATE_LOCATION_SQL: the post's cell, the only post position Nearby filters on and measures from
ST_SnapToGrid(p.display_location::geometry, 0.01)::geography

-- WITHIN_RADIUS_SQL: the box is for the index, the distance decides
p.display_location && ST_Expand(ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), (:radius_m + 800) / 108000.0)::geography
AND ST_Distance(<approximate position of p>, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) <= :radius_m
```
The box is always larger than the radius needs, so it never drops a row: rounding moves a point by at most 785 m, and a degree is never shorter than 108 km up to 12° of latitude. It is not `ST_DWithin`, because PostGIS estimates far too few rows for that on geography, and the planner can then pick a slow plan in a busy area (#717). The good estimate needs the bound values at planning time, so it depends on `prepareThreshold=0` in `DataSourceFactory`. Measure Nearby again before changing either.

The driver stops this query after 5 seconds (`QUERY_TIMEOUT_SECONDS`), and the request then gives the normal `internal_error`. Why the limit exists: `07-Operations.md` § Log settings for the Nearby request position.

**Following** — mirrors `infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostsFollowingRepository.kt`. Update both when changing the canonical query shape (refreshed 2026-06-10, audit finding 02-M3; author-identity join added by `mobile-timeline-card-redesign`). **Deliberately NO own-content self arm here** (`shadow-ban-feed-self-visibility`): self-follow is impossible (V6 `follows_no_self_follow` CHECK + app-layer 400 `cannot_follow_self`), so own posts never appear in Following for ANY user — adding the Nearby/Global self arm would invert the shadow-ban oracle (a banned user would see own posts where a normal user sees none). Pinned by the `following-timeline` spec requirement "Following carries NO own-content self-arm (deliberate)". No private gate either: every listed author is followed, and a follow is what lifts the gate.
```sql
SELECT p.id,
       p.author_id,
       u.username     AS author_username,
       u.display_name AS author_display_name,
       <Premium badge of u> AS author_is_premium,   -- premiumBadgeSql("u"), § Author Premium badge
       p.content,
       p.city_name,
       p.image_id,
       p.created_at,
       (pl.user_id IS NOT NULL) AS liked_by_viewer,
       c.n AS reply_count,
       (<visible likes of p>) AS like_count,   -- VISIBLE_LIKE_COUNT_SQL, § Public like count
       (SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id) AS edited_at   -- POST_EDITED_AT_SQL
  FROM visible_posts p          -- auto-hide + soft-delete + author shadow-ban via the V28 view
  JOIN users u ON u.id = p.author_id   -- raw users: a tombstoned author renders 'Akun Dihapus'; shadow-ban-safe (visible_posts already excluded shadow-banned authors; account-deletion-tombstone)
  LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer_id
  LEFT JOIN LATERAL (
      SELECT COUNT(*) AS n
        FROM post_replies pr
        JOIN visible_users vu ON vu.id = pr.author_id
       WHERE pr.post_id = p.id
         AND pr.deleted_at IS NULL
  ) c ON TRUE
 WHERE p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer_id)
   AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
   AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
   AND (p.created_at, p.id) < (:cursor_ts, :cursor_id)   -- omitted on the first page
 ORDER BY p.created_at DESC, p.id DESC
 LIMIT 31;  -- page-size 30 + one probe row for next_cursor
```

**Global** — verbatim from `infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostsGlobalRepository.kt`, shipped in `global-timeline-with-region-polygons` change (author-identity join added by `mobile-timeline-card-redesign`; viewer-aware two-arm shape added by `shadow-ban-feed-self-visibility`). Update both when changing the canonical query shape:
```sql
SELECT p.id,
       p.author_id,
       p.author_username,
       p.author_display_name,
       p.author_is_premium,
       p.content,
       p.city_name,
       p.image_id,
       p.created_at,
       (pl.user_id IS NOT NULL) AS liked_by_viewer,
       c.n AS reply_count,
       (<visible likes of p>) AS like_count,   -- VISIBLE_LIKE_COUNT_SQL, § Public like count
       (SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id) AS edited_at   -- POST_EDITED_AT_SQL
  FROM (
      (   -- visible arm: everyone else's posts — V20 view + bidirectional block exclusion
          SELECT p.id, p.author_id, u.username AS author_username,
                 u.display_name AS author_display_name,
                 <Premium badge of u> AS author_is_premium, p.content,   -- premiumBadgeSql("u"), § Author Premium badge
                 p.city_name, p.image_id, p.created_at
            FROM visible_posts p
            JOIN users u ON u.id = p.author_id   -- raw users: a tombstoned author renders 'Akun Dihapus'; shadow-ban-safe (visible_posts already excluded shadow-banned authors; account-deletion-tombstone)
           WHERE p.author_id <> :viewer_id               -- disjoint from the self arm
             AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
             AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
             AND (NOT <effective private on u>                       -- effectivePrivateSql("u"), § Effective private
                  OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer_id))
             AND (p.created_at, p.id) < (:cursor_ts, :cursor_id)   -- omitted on the first page
           ORDER BY p.created_at DESC, p.id DESC
           LIMIT 31
      )
      UNION ALL
      (   -- self arm: the viewer's own posts (§ Shadow Ban own-content exception; see the Nearby
          -- block's annotations — same predicate rationale, no spatial filter on Global)
          SELECT p.id, p.author_id, u.username AS author_username,
                 u.display_name AS author_display_name,
                 <Premium badge of u> AS author_is_premium, p.content,   -- premiumBadgeSql("u"), § Author Premium badge
                 p.city_name, p.image_id, p.created_at
            FROM posts p
            JOIN users u ON u.id = p.author_id
           WHERE p.author_id = :viewer_id
             AND p.deleted_at IS NULL
             AND (p.created_at, p.id) < (:cursor_ts, :cursor_id)   -- omitted on the first page
           ORDER BY p.created_at DESC, p.id DESC
           LIMIT 31
      )
  ) p
  LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer_id
  LEFT JOIN LATERAL (
      SELECT COUNT(*) AS n
        FROM post_replies pr
        JOIN visible_users vu ON vu.id = pr.author_id   -- counter stays viewer-independent, incl. self rows
       WHERE pr.post_id = p.id
         AND pr.deleted_at IS NULL
  ) c ON TRUE
 ORDER BY p.created_at DESC, p.id DESC
 LIMIT 31;  -- page-size 30 + one probe row for next_cursor
```

**Edited indicator** (`timeline-card-edited-badge`). Every query above, the profile lists below and the `single-post-read` header read project `edited_at` from ONE shared scalar fragment, `POST_EDITED_AT_SQL` in `infra/supabase/.../PostsTimelineRepository.kt`: `(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)`. It is keyed on the already-resolved outer row, so a hidden post yields no edit signal, and it is never `posts.updated_at`. It is a one-row probe on a `post_id`-leading `post_edits` index (§ Post Edit History; pinned by `PostEditedAtIndexTest`), with no new index and no `posts` column. The wire key is bare camelCase `editedAt` (ISO-8601), omitted when the post was never edited.

**Author Premium badge** (`content-author-premium-badge`). Every query above, the profile lists below, the search query, the reply list and insert and the `single-post-read` read project `author_is_premium` from ONE shared fragment, `premiumBadgeSql(alias)` in `infra/supabase/.../PremiumBadgeSql.kt`: `(u.subscription_status = 'premium_active' AND u.deleted_at IS NULL)`. This is the profile's badge rule, not the access rule: a payment retry (`premium_billing_retry`) keeps Premium features but shows no badge anywhere. The alias is always the row that supplies the author's name. In the reply list that is raw `users`, because a shadow-banned viewer has no `visible_users` row and would lose the badge on their own replies, which gives the ban away. The wire key is `authorIsPremium` (`author_is_premium` on replies and search) and is always sent, `false` included.

**Public like count** (`feed-like-count`). Every query above, the profile lists below, the guest feed and the `single-post-read` read project `like_count` from ONE shared constant, `VISIBLE_LIKE_COUNT_SQL` in `infra/supabase/.../PostsTimelineRepository.kt`: `SELECT COUNT(*) FROM post_likes pl JOIN visible_users vu ON vu.id = pl.user_id WHERE pl.post_id =` followed by the post. `GET /likes/count` runs the same constant, so a feed and the endpoint cannot disagree. Likes by shadow-banned and deleted accounts do not count, and the reader's blocks deliberately do not matter: a number that changed per reader would show who blocked whom. The subquery sits in the outer select, so it runs once per returned row, after the page is cut. It is counted at read time; there is no stored counter to keep in step. The cost grows with the likes on the page, so a stored counter is the next step if posts with thousands of likes become normal. The wire key is `like_count` and is always sent, `0` included. Search results and the chat's shared-post copy do not carry it.

**Profile post lists** (`profile-post-tabs`) — mirror `infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcProfilePostsRepository.kt`; update both when changing the canonical shape. Keyset `(created_at DESC, id DESC)` (liked list: `(liked_at DESC, id DESC)`), 30 per page (the repository reads 31 to detect `nextCursor`), no coordinates selected. Read-only and **not rate-limited** (operator decision 2026-12-06), so they do not count against the timeline-read budget. No new index: the author list and the header count ride `posts_author_idx` (V20); the liked list rides `post_likes_user_idx (user_id, created_at DESC)` (V7).

`GET /api/v1/users/{user_id}/posts` — another user's posts. The route first resolves access over `visible_users`: unknown / shadow-banned / soft-deleted / blocked in either direction → the constant 404 `user_not_found` body (byte-identical to the profile read); effectively private and not followed → 403 `profile_private`. Then:

```sql
SELECT p.id, p.author_id, u.username AS author_username, u.display_name AS author_display_name,
       <Premium badge of u> AS author_is_premium,   -- premiumBadgeSql("u")
       p.content, p.city_name, p.image_id, p.created_at,
       (pl.user_id IS NOT NULL) AS liked_by_viewer,
       (SELECT COUNT(*) FROM post_replies pr JOIN visible_users vu ON vu.id = pr.author_id
         WHERE pr.post_id = p.id AND pr.deleted_at IS NULL) AS reply_count,
       (<visible likes of p>) AS like_count,   -- VISIBLE_LIKE_COUNT_SQL, § Public like count
       (SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id) AS edited_at   -- POST_EDITED_AT_SQL
  FROM visible_posts p
  JOIN visible_users u ON u.id = p.author_id
  LEFT JOIN post_likes pl ON pl.post_id = p.id AND pl.user_id = :viewer_id
 WHERE p.author_id = :target_id
   AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
   AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
   AND (NOT effectivePrivateSql("u")   -- re-checked here, not only in the access step
        OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = :viewer_id AND f.followee_id = p.author_id))
   AND (p.created_at, p.id) < (:cursor_created_at, :cursor_id)   -- page 2+
 ORDER BY p.created_at DESC, p.id DESC
 LIMIT 31;
```

When `:target_id = :viewer_id` the route takes the **own-content path** instead (`@AllowRawPostsRead`): the same projection over raw `posts JOIN users` with `p.author_id = :viewer_id AND p.deleted_at IS NULL` — a shadow-banned author still sees their own list, auto-hidden posts included.

`GET /api/v1/user/liked-posts` — the caller's liked posts, the viewer-aware two-arm shape of Global, keyed on the like time:

```sql
SELECT p.*, TRUE AS liked_by_viewer, (/* Global reply counter */) AS reply_count,
       (<visible likes of p>) AS like_count,   -- VISIBLE_LIKE_COUNT_SQL, § Public like count
       (/* POST_EDITED_AT_SQL */) AS edited_at
  FROM (
      (SELECT p.id, p.author_id, u.username AS author_username, u.display_name AS author_display_name,
              <Premium badge of u> AS author_is_premium,   -- premiumBadgeSql("u")
              p.content, p.city_name, p.image_id, p.created_at, pl.created_at AS liked_at
         FROM post_likes pl
         JOIN visible_posts p ON p.id = pl.post_id
         JOIN users u ON u.id = p.author_id
        WHERE pl.user_id = :viewer_id
          AND p.author_id <> :viewer_id
          AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
          AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
          AND (NOT effectivePrivateSql("u")
               OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = :viewer_id AND f.followee_id = p.author_id))
          AND (pl.created_at, p.id) < (:cursor_liked_at, :cursor_id)   -- page 2+
        ORDER BY pl.created_at DESC, p.id DESC
        LIMIT 31)
      UNION ALL
      (SELECT /* same columns */
         FROM post_likes pl
         JOIN posts p ON p.id = pl.post_id          -- own-content self arm (@AllowRawPostsRead)
         JOIN users u ON u.id = p.author_id
        WHERE pl.user_id = :viewer_id
          AND p.author_id = :viewer_id
          AND p.deleted_at IS NULL
          AND (pl.created_at, p.id) < (:cursor_liked_at, :cursor_id)   -- page 2+
        ORDER BY pl.created_at DESC, p.id DESC
        LIMIT 31)
  ) p
 ORDER BY p.liked_at DESC, p.id DESC
 LIMIT 31;
```

The profile read's header fields read the same sets: `postCount` = `COUNT(*)` over `visible_posts` for the target (own: raw non-deleted posts); `locationCity` = `NULLIF(city_name, '')` of the newest row in that set, NULL when the target is effectively private and not followed; `joinedAt` = `users.created_at`.

`p.city_name` is populated at INSERT by the `posts_set_city_tg` BEFORE INSERT trigger (V11) running the 4-step fallback ladder against the `admin_regions` polygon set (V12). NULL `city_name` (legacy V4 row or polygon-coverage gap) serializes as `""`. Guests read a separate route, `GET /api/v1/guest/timeline/global` (`guest-global-feed`): the 10 newest posts, no cursor, no `user_blocks` subqueries (no viewer identity), authors from `visible_users` (so deleted accounts are absent), effectively private authors excluded, and a DTO without author id, coordinates or anyone's like state. It does carry `authorIsPremium` (§ Author Premium badge, same fragment) and `like_count` (§ Public like count, same constant). The page is the same for every guest and is served from a 5-second in-process copy.

### V11 + V12 Migration History

V11 ships schema-only: table + 4 indexes + `posts_set_city_fn` PL/pgSQL + `posts_set_city_tg` BEFORE INSERT trigger + idempotent `visible_posts` view refresh. V12 ships 552 INSERTs (38 provinces + 514 kabupaten/kota); trailing validity sweep cleans 3 precision-truncation self-intersections (Karanganyar, Sukoharjo, Buton Selatan). The schema/seed split deviated from original "single migration" design (rationale in archived `design.md` Decision 3 amendment); the empty-table window was safe because trigger ladder + timeline DTOs were NULL-tolerant.

### Sliding Window Session Tracking (Server-Side via Redis)

- Client generates a `session_id` (UUID) when the app goes to foreground, sends it via the `X-Session-Id` header.
- `timeline_offset:{user:<user_id>}:<session_id>` TTL 1 hour (soft cap, UX nudge).
- `timeline_rolling:{user:<user_id>}` TTL 1 hour (hard cap, authoritative). Both caps reached: empty response + upsell flag.
- Guest rolling counter: `{scope:rate_timeline_rolling_guest}:{jti:<guest_jwt_jti>}` TTL 1 hour, cap 30 posts (shipped, `timeline-read-rate-limit`). The 10-per-session guest soft cap needs no counter: the guest feed has one page.

Key format uses hash tag `{scope:<value>}` for Upstash cluster co-location.

### Geometry-heavy migration conventions

Any seed migration shipping PostGIS geometry >5 MB (V12's 33 MB is the precedent) MUST:

1. **`ST_SimplifyPreserveTopology` with tolerance smaller than the consumer's tightest spatial threshold.** V12 uses 5.5 m, safely under the trigger's 10 m buffer (see `dev/scripts/import-admin-regions/generate-seed.py:255`).
2. **Cap `ST_AsText` precision at consumer's needs.** PostGIS defaults to 16 decimals; 6 decimals (~10 cm) halves WKT byte size and is plenty for any geo feature larger than a backyard.
3. **Idempotent validity sweep at end of migration:**
   ```sql
   UPDATE <seed_table>
      SET geom = ST_Multi(ST_CollectionExtract(ST_MakeValid(geom::geometry), 3))::geography
    WHERE NOT ST_IsValid(geom::geometry);
   ```
   `ST_MakeValid` returns a `GeometryCollection` for self-intersections; `ST_CollectionExtract(..., 3)` keeps polygon parts; `ST_Multi` rewraps. Idempotent.

Combined V12 effect: 72 MB → 33 MB, unchanged trigger semantics.

---

## Search Implementation (PostgreSQL FTS + pg_trgm)

> Mirrors V13 + `backend/ktor/src/main/kotlin/id/nearyou/app/search/SearchService.kt`.

V13 ships `CREATE EXTENSION IF NOT EXISTS pg_trgm;` plus GIN indexes (`posts_content_tsv_idx`, `posts_content_trgm_idx`) over the GENERATED `posts.content_tsv`. Uses `'simple'` tsvector — Indonesian stopwords aren't in Postgres core, acceptable for MVP. Month 6+: custom dictionary or XLM-R tokenizer service.

```sql
SELECT p.*,
       <Premium badge of u> AS author_is_premium,   -- premiumBadgeSql("u"), § Author Premium badge
       ts_rank(p.content_tsv, plainto_tsquery('simple', :query)) AS rank
FROM visible_posts p
JOIN visible_users u ON p.author_id = u.id
WHERE (p.content_tsv @@ plainto_tsquery('simple', :query)
     OR p.content % :query
     OR u.username % :query)
  AND p.is_auto_hidden = FALSE
  AND p.author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
  AND p.author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
  AND (NOT (<effectivePrivateSql("u")>)   -- § Effective private
       OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = :viewer_id AND f.followee_id = u.id))
ORDER BY rank DESC, p.created_at DESC
LIMIT 20 OFFSET :offset;
```

Rate: 60 queries/h per Premium user; Free rejects 403 + upsell paywall. On shadow-ban / unban / block / unblock the app invalidates any Redis search cache; the GIN index is auto-maintained.

**Username typeahead** (`GET /api/v1/search/usernames?q=<prefix>`, `search-username-typeahead`; mirrors `JdbcSearchRepository.USERNAME_SUGGEST_QUERY`). The prefix is NFKC-normalized, trimmed, stripped of one leading `@` and lowercased, and must match `[a-z0-9_.]{2,60}` (else `400 invalid_query`). `:prefix_pattern` is the prefix with `\`, `%` and `_` escaped, plus `%`. Same `SET LOCAL pg_trgm.similarity_threshold = 0.3` pin; both predicates are served by `users_username_trgm_idx`.

```sql
SELECT u.id, u.username, u.display_name,
       (u.subscription_status = 'premium_active') AS is_premium
  FROM visible_users u
 WHERE (u.username LIKE :prefix_pattern ESCAPE '\' OR u.username % :prefix)
   AND u.id <> :viewer_id
   AND u.id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)
   AND u.id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)
   AND (NOT <effectivePrivateSql("u")>
        OR EXISTS (SELECT 1 FROM follows f WHERE f.follower_id = :viewer_id AND f.followee_id = u.id))
 ORDER BY (u.username LIKE :prefix_pattern ESCAPE '\') DESC, similarity(u.username, :prefix) DESC, u.username
 LIMIT 5;
```

The viewer's own row is never returned, for any viewer: `visible_users` drops a shadow-banned viewer's row, so returning it to everyone else would make typing your own handle a ban check (the same reasoning as Following's missing self arm above). Same gates as search (kill switch `search_enabled` → Premium → rate limit), with its own bucket: 300/h per user, `{scope:rate_search_suggest}:{user:<uuid>}`, so typing never spends the 60/h search budget.

---

## Direct Messaging Implementation

> Mirrors V15 + `backend/ktor/src/main/kotlin/id/nearyou/app/chat/ChatService.kt`.

### Chat Flow (Pre-Swap, Months 1-14)

```
A POSTs /api/v1/chat/:conversation_id/messages
  → Ktor validates quota / participant / not blocked
  → INSERT INTO chat_messages
  → Supabase Realtime broadcast on "realtime:conversation:<id>" (skipped if sender shadow-banned)
B receives broadcast (RLS-checked) → render
B fetches REST history to resync as needed
```

A second event, `read_receipt`, goes on the same channel when mark-read moves how far the partner's messages were read (§ Read receipts).

Pointers: sender shadow-ban skips publish (invisible-actor model — see [`openspec/specs/chat-realtime-broadcast/spec.md`](../openspec/specs/chat-realtime-broadcast/spec.md)). Chat-message INSERT + `notifications` emit run in the same transaction; post-commit FCM fan-out (see [`openspec/specs/in-app-notifications/spec.md`](../openspec/specs/in-app-notifications/spec.md)).

**Failure handling**: INSERT-OK + broadcast-fail → Ktor retries 3x exponential backoff, otherwise client fetches via REST. Offline client → on next open, fetch delta via `GET /api/v1/chat/:conversation_id/messages?after=:last_message_id`. Duplicate broadcast → client dedupes by `message_id` UUID.

### Conversation Participant Schema (Race-Safe 1:1 Enforcement)

```sql
CREATE TABLE conversations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    created_at TIMESTAMPTZ DEFAULT NOW(),
    created_by UUID NOT NULL REFERENCES users(id),
    last_message_at TIMESTAMPTZ
);

CREATE TABLE conversation_participants (
    conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    slot SMALLINT NOT NULL CHECK (slot IN (1, 2)),
    joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    left_at TIMESTAMPTZ,
    last_read_at TIMESTAMPTZ,
    receipt_read_at TIMESTAMPTZ,   -- V51: the read cursor as shared with the partner (§ Read receipts)
    PRIMARY KEY (conversation_id, user_id)
);

CREATE UNIQUE INDEX conv_slot_unique ON conversation_participants(conversation_id, slot) WHERE left_at IS NULL;
CREATE INDEX conversation_participants_user_active_idx ON conversation_participants (user_id) WHERE left_at IS NULL;
CREATE INDEX conversation_participants_conversation_idx ON conversation_participants (conversation_id);
```

### Insert Flow (Ktor application layer)

```sql
BEGIN;
SELECT pg_advisory_xact_lock(hashtext(:conversation_id::text));
WITH existing AS (
    SELECT slot FROM conversation_participants
    WHERE conversation_id = :conversation_id AND left_at IS NULL
)
INSERT INTO conversation_participants (conversation_id, user_id, slot, ...)
VALUES (:conversation_id, :user_id,
        CASE WHEN NOT EXISTS (SELECT 1 FROM existing WHERE slot = 1) THEN 1
             WHEN NOT EXISTS (SELECT 1 FROM existing WHERE slot = 2) THEN 2
             ELSE NULL END, ...);
COMMIT;
```

Partial unique index prevents a 3rd active slot (race-proof). Advisory lock serializes slot assignment per conversation.

### Chat Message Schema (Embedded Post)

```sql
CREATE TABLE chat_messages (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    sender_id UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    content VARCHAR(2000),
    embedded_post_id UUID REFERENCES posts(id) ON DELETE SET NULL,
    embedded_post_snapshot JSONB,
    embedded_post_edit_id UUID REFERENCES post_edits(id) ON DELETE SET NULL,
    embedded_post_author_id UUID REFERENCES users(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ DEFAULT NOW(),
    redacted_at TIMESTAMPTZ,
    redacted_by UUID REFERENCES admin_users(id) ON DELETE SET NULL,
    redaction_reason TEXT,
    CHECK (content IS NOT NULL OR embedded_post_id IS NOT NULL OR embedded_post_snapshot IS NOT NULL),
    CHECK ((redacted_at IS NULL AND redacted_by IS NULL AND redaction_reason IS NULL)
        OR (redacted_at IS NOT NULL AND redacted_by IS NOT NULL)),
    CHECK (embedded_post_snapshot IS NULL OR octet_length(embedded_post_snapshot::text) < 4096)
);

CREATE INDEX chat_messages_conv_idx ON chat_messages(conversation_id, created_at DESC);
CREATE INDEX chat_messages_sender_idx ON chat_messages(sender_id, created_at DESC);
CREATE INDEX chat_messages_redacted_idx ON chat_messages(redacted_by, redacted_at DESC) WHERE redacted_at IS NOT NULL;
CREATE INDEX chat_messages_embedded_post_author_idx ON chat_messages(embedded_post_author_id) WHERE embedded_post_author_id IS NOT NULL;
```

First CHECK prevents fully empty messages (snapshot term keeps historical rows valid after embedded-post hard-delete — FK cascade nulls `embedded_post_id`). Second CHECK enforces redaction atomicity (all-null OR `redacted_at` + `redacted_by` both set). Third CHECK (`embedded_post_snapshot` size cap, V37 `chat-embedded-posts`) bounds the snapshot to `octet_length(::text) < 4096` so an oversized JSONB can never be persisted or broadcast, keeping the Supabase Realtime broadcast payload within its per-message size limit; the `IS NULL OR` guard short-circuits for every plain (non-embed) message. `embedded_post_edit_id` / `redacted_by` ON DELETE SET NULL preserve history. `embedded_post_author_id` (V38 `embedded-snapshot-author-erasure`) is the share-time post author, used ONLY as the erasure linkage: on account tombstone the hard-delete worker overwrites the snapshot's `authorUsername` / `authorDisplayName` with the tombstoned `users` values for every row keyed on it — independent of `embedded_post_id`, which the post-purge FK nulls. Never serialized to clients. **Embedded post soft-delete projection** (`chat-embedded-posts`): the message-list read projects `embedded_post_id` as `CASE WHEN EXISTS (SELECT 1 FROM posts p WHERE p.id = cm.embedded_post_id AND p.deleted_at IS NOT NULL) THEN NULL ELSE cm.embedded_post_id END`, so a post its author soft-deleted renders the snapshot's deleted state exactly as a hard-deleted one does. The stored column, the snapshot and `embedded_post_edit_id` are never rewritten. Redaction UX: client renders "Pesan ini telah dihapus oleh moderator." regardless of original content; affected conversation participants receive a `chat_message_redacted` notification (one row per active participant — matches docs/07 "Chat Message Redaction").

### Conversation List: Last Message, Search, Empty Conversations (`chat-list-preview-search`)

`GET /api/v1/conversations` and `GET /api/v1/conversations/:id` carry an item-level `last_message` `{ content?, created_at, is_own, is_redacted }`: the newest message the caller can see in the thread. The key is absent when there is none. `content` is cut to 100 characters, and is absent for a moderator-removed message and for a shared post without text. No sender id is sent.

The page is selected first (`LIMIT` inside), then each returned row reads one message through `chat_messages_conv_idx`:

```sql
SELECT page.*, lm.content AS lm_content, lm.created_at AS lm_created_at, lm.is_own AS lm_is_own, lm.is_redacted AS lm_is_redacted
  FROM ( /* the list SELECT with its ORDER BY and LIMIT */ ) page
  LEFT JOIN LATERAL (
    SELECT CASE WHEN cm.redacted_at IS NULL THEN LEFT(cm.content, 100) END AS content,
           cm.created_at, cm.sender_id = page.viewer_id AS is_own,
           cm.redacted_at IS NOT NULL AS is_redacted
      FROM chat_messages cm
     WHERE cm.conversation_id = page.conv_id
       AND /* the shadow-ban sender filter of the message list */
     ORDER BY cm.created_at DESC, cm.id DESC
     LIMIT 1
  ) lm ON TRUE
 ORDER BY /* the page order again */
```

The same sender filter and order as the message list, so the line is always the message at the bottom of the thread. There is no block predicate: the history stays readable after a block.

**Search**: `q` (at most 60 characters after trimming, then NFKC, one leading `@` removed, trimmed again) keeps the conversations whose partner's `username` or `display_name` contains it: `strpos(LOWER(...), LOWER(:q)) > 0` on the `visible_users` join. It is literal, so `%` and `_` are not wildcards. A hidden partner has no name there and never matches. `q` combines with the cursor.

**Empty conversations**: the list adds `(c.last_message_at IS NOT NULL OR c.created_by = :viewer)`. A conversation without a message is listed only for its creator. The by-id read does not have this rule.

**Partner city on the by-id read** (`chat-thread-header-menu`): `GET /api/v1/conversations/:id` adds `partner.location_city`, the text the profile read returns for the same caller and person; the key is absent when there is none. The list never carries it. Both reads call one SQL fragment, `personCitySql(personId, viewerId)` in `JdbcUserProfileReader.kt`, so the rule cannot drift: a scalar subquery over `visible_users` (a shadow-banned or deleted person has no city) with a bidirectional `user_blocks` NOT EXISTS, the private-account gate (`effectivePrivateSql`, a follower still sees it), and the newest `visible_posts` row's `NULLIF(city_name, '')` (`ORDER BY created_at DESC, id DESC`). The by-id read wraps its row: `SELECT conv.*, <fragment>("conv.partner_id", "conv.viewer_id") AS partner_location_city FROM (...) conv`. The conversation itself is still returned after a block; only the city is dropped.

### Unread Count + Mark-Read (`chat-unread-badge`)

`conversation_participants.last_read_at` (V15) is the caller's read cursor for the unread badge. It is never serialized for the partner. Read receipts use a second cursor, `receipt_read_at` (V51, § Read receipts). The caller's own values of both are part of their account data export (`06-Security-Privacy.md` § Data Export Scope Matrix).

**Mark read**: `PATCH /api/v1/chat/:conversation_id/read` returns `204`. An unknown conversation and a non-active participant both get the same bodiless `404`. The route is not rate-limited. Each call locks and writes the caller's own participant row (a primary-key update; its only fan-out is the `read_receipt` publish in § Read receipts), even when nothing is unread. `receipt_read_at` moves with `last_read_at` only while the caller's switch is on and no block exists in either direction with the other participant (left or not):

```sql
UPDATE conversation_participants cp
   SET last_read_at = GREATEST(cp.last_read_at, NOW()),   -- NULL-safe, never moves backwards
       receipt_read_at = CASE
         WHEN (SELECT u.read_receipts_enabled FROM users u WHERE u.id = :caller)
          AND NOT EXISTS (SELECT 1 FROM conversation_participants o
                            JOIN user_blocks b
                              ON (b.blocker_id = :caller AND b.blocked_id = o.user_id)
                              OR (b.blocker_id = o.user_id AND b.blocked_id = :caller)
                           WHERE o.conversation_id = cp.conversation_id AND o.user_id <> :caller)
         THEN GREATEST(cp.receipt_read_at, NOW())
         ELSE cp.receipt_read_at
       END
 WHERE cp.conversation_id = :conversation_id AND cp.user_id = :caller AND cp.left_at IS NULL
RETURNING cp.receipt_read_at;
```

**Unread count**: an item-level `unread_count` on every `GET /api/v1/conversations` and `GET /api/v1/conversations/:id` row. It is one projected column of the shared list SELECT (`me` = the caller's participant row, `other` = the partner's), so there is no per-row query:

```sql
CASE
  WHEN EXISTS (SELECT 1 FROM users su WHERE su.id = other.user_id AND su.is_shadow_banned = TRUE)
    OR EXISTS (SELECT 1 FROM user_blocks ub
                WHERE (ub.blocker_id = me.user_id AND ub.blocked_id = other.user_id)
                   OR (ub.blocker_id = other.user_id AND ub.blocked_id = me.user_id))
  THEN 0
  ELSE (SELECT COUNT(*) FROM (
          SELECT 1 FROM chat_messages cm
           WHERE cm.conversation_id = c.id
             AND cm.sender_id <> me.user_id      -- the partner (1:1); keeps sender_idx out of the plan
             AND cm.redacted_at IS NULL
             AND cm.created_at > COALESCE(me.last_read_at, '-infinity'::timestamptz)
           LIMIT 100) unread)
END AS unread_count
```

What counts:
- Only the partner's messages count, never your own.
- Redacted messages never count.
- A block in either direction zeroes the count. The row itself stays listed (history readable).
- A shadow-banned partner counts 0, the same raw-`users` predicate the message list uses to hide that sender.
- The count caps at 100, and the client shows "99+".

`chat_messages_conv_idx (conversation_id, created_at DESC)` serves the range scan. The partner is matched as `sender_id <> me.user_id` (a 1:1 conversation has one other sender), which keeps `chat_messages_sender_idx` out of the plan, so the walk never spans the partner's sends in other conversations. The `COALESCE(..., '-infinity')` bound keeps `created_at` in the index condition, where an `IS NULL OR` form would demote it to a per-row filter over the whole history. `created_at` is `NOT NULL`, so the two forms count the same rows. The mobile thread calls mark-read after each successful history load and after each partner realtime message, but only while the thread is on screen; a trigger while it is hidden waits for the next show, which loads the first page and then marks.

**Unread-conversation count** (`chat-bottom-nav-section`): `GET /api/v1/conversations/unread-count` answers `{ "count": n }`, the number of the caller's conversations whose `unread_count` is above 0, for the Pesan nav badge. It wraps the same list SELECT, so every rule above (and the list's own block, shadow-ban and left-conversation filters) applies unchanged, repeats the list's row filter (a conversation with no message is listed only for its creator), and is capped at the same 100:

```sql
SELECT COUNT(*) FROM (
  SELECT 1 FROM (<CONVERSATION_LIST_SELECT>) l
   WHERE l.unread_count > 0
     AND (l.conv_last_message_at IS NOT NULL OR l.conv_created_by = l.viewer_id)
   LIMIT 100
) capped;
```

It is authenticated, has no rate limiter (the shell reads it on start, foreground return, push and leaving Pesan, never on a timer), and reads one full list traversal per call. A `c.last_message_at > COALESCE(me.last_read_at, '-infinity')` prefilter is the upgrade path if that shows up in latency, but only after the send update writes `GREATEST(last_message_at, NOW())`: today two sends in flight can commit `last_message_at` out of order, and with a mark-read between them the prefilter would drop a conversation that has an unread message.

### Read receipts (`chat-read-receipts`)

**The switch**: `users.read_receipts_enabled` (V51, default `TRUE`, every tier). `GET` / `PATCH /api/v1/user/read-receipts` read and write the caller's own value as `{"readReceipts": <boolean>}`. Off means the caller neither sends nor sees receipts.

**What the partner sees**: `GET /api/v1/chat/:conversation_id/messages` carries an optional `partner_read_through`, the `created_at` of the newest message the caller sent at or before the partner's `receipt_read_at`. It is the same on every page and absent whenever no receipt applies: either switch off, a block either way, a partner who left or is not in `visible_users` (shadow-banned or deleted), or no own message read yet. The partner's cursors are never serialized. The client ticks its own confirmed messages with `created_at <= partner_read_through`.

```sql
SELECT m.created_at
  FROM conversation_participants p
  JOIN visible_users vu ON vu.id = p.user_id AND vu.read_receipts_enabled
  JOIN chat_messages m
    ON m.conversation_id = p.conversation_id
   AND m.sender_id = :caller
   AND m.created_at <= p.receipt_read_at
 WHERE p.conversation_id = :conversation_id
   AND p.user_id <> :caller
   AND p.left_at IS NULL
   AND (SELECT u.read_receipts_enabled FROM users u WHERE u.id = :caller)   -- own row: a shadow-banned caller still sees receipts
   AND NOT EXISTS (SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = :caller AND b.blocked_id = p.user_id)
                       OR (b.blocker_id = p.user_id AND b.blocked_id = :caller))
 ORDER BY m.created_at DESC
 LIMIT 1;
```

`chat_messages_conv_idx (conversation_id, created_at DESC)` or `chat_messages_sender_idx` serves it with a backward scan from the bound; there is no sequential scan of `chat_messages`.

**Live update**: when mark-read moves the value the partner would read, the route publishes a `read_receipt` broadcast on `conversation:<id>` after the commit, with exactly `conversation_id`, `reader_id` and `read_through`. It does not publish when the value did not move, a block exists, the recipient left, has the switch off or is not in `visible_users`, or the reader is shadow-banned. A failed publish logs `event=chat_read_receipt_publish_failed` and keeps the `204`. Receipts send no push and create no notification.

### Block Enforcement in Chat

```sql
SELECT 1 FROM user_blocks
WHERE (blocker_id = :sender AND blocked_id IN
       (SELECT user_id FROM conversation_participants WHERE conversation_id = :conv_id AND user_id != :sender))
   OR (blocked_id = :sender AND blocker_id IN
       (SELECT user_id FROM conversation_participants WHERE conversation_id = :conv_id AND user_id != :sender));
```

Hit → 403 "Tidak dapat mengirim pesan ke user ini". Existing history stays readable.

### Post-Swap Chat Persistence (Month 15+)

`04-Architecture.md` covers the Redis Streams approach: `XADD` per message, consumer groups + `XAUTOCLAIM` for failover, `XTRIM ... MAXLEN ~ 100`, REST fetch for older history.

---

## Block User Implementation

> Mirrors V5 (`V5__user_blocks.sql`) and `backend/ktor/src/main/kotlin/id/nearyou/app/block/BlockService.kt`.

### Schema

```sql
CREATE TABLE user_blocks (
    blocker_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    blocked_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    -- Shipped column name is created_at (V5 migration + all code); this doc
    -- previously said blocked_at — reconciled 2026-06-10 (audit finding 03-#10).
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (blocker_id, blocked_id),
    CHECK (blocker_id != blocked_id)
);

CREATE INDEX user_blocks_blocker_idx ON user_blocks(blocker_id);
CREATE INDEX user_blocks_blocked_idx ON user_blocks(blocked_id);
```

### Block Action Flow

```sql
BEGIN;
INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (:blocker, :blocked) ON CONFLICT DO NOTHING;
DELETE FROM follows
WHERE (follower_id = :blocker AND followee_id = :blocked)
   OR (follower_id = :blocked AND followee_id = :blocker);
COMMIT;
```

Repository-layer query rules: exclude `author_id` from timelines / replies / search if a block exists in either direction; profile view = 404; DM send = 403. Enforced by `BlockExclusionJoinRule` Detekt rule (allowlist: Repository own-content path + admin module). Rate limit 30 block/unblock per hour per user (anti-flip-flop).

Block-target sourcing on mobile (`mobile-block-from-content`, 2026-07): the `single-post-read` response carries `authorUserId` at timeline-wire parity — never rendered client-side, existing solely to drive the post-context block action (a deliberate, scoped relaxation of the issue-#202 "no author UUID on the single-post wire" stance; coordinates stay excluded). Since `post-detail-follow-and-self-avatar` (issue #569) it also carries `followedByViewer` (bare camelCase): a PK-scoped `LEFT JOIN follows` on the resolved post's author that drives the post-detail header "Ikuti" toggle. It is always emitted, except for a tombstoned author ("Akun Dihapus"), who cannot be followed: there it is omitted and the client renders no toggle. The reply wire likewise carries `author_id` (block target, never rendered) plus the `author_username`/`author_display_name` display identity (reply-card identity row, mockup frame 7).

---

## FCM Token Registration

> Mirrors V14 (`V14__user_fcm_tokens.sql`).

### Schema

```sql
CREATE TABLE user_fcm_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    platform VARCHAR(8) NOT NULL CHECK (platform IN ('android', 'ios')),
    token TEXT NOT NULL CHECK (char_length(token) BETWEEN 1 AND 4096),
    app_version TEXT CHECK (app_version IS NULL OR char_length(app_version) <= 64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, platform, token)
);

CREATE INDEX user_fcm_tokens_user_idx ON user_fcm_tokens(user_id);
CREATE INDEX user_fcm_tokens_last_seen_idx ON user_fcm_tokens(last_seen_at);
```

Token / app_version length CHECKs are defense-in-depth against a malformed client payload bypassing the route-layer guard.

### Endpoint + Cleanup

`POST /api/v1/user/fcm-token` with `{ token, platform, app_version }`. Upsert on `(user_id, platform, token)` unique; **`last_seen_at = NOW()` updated on every call** (authoritative freshness signal). Expired (on send: FCM 404/410) → immediate row delete. Stale (weekly via `/internal/cleanup`) → delete `WHERE last_seen_at < NOW() - INTERVAL '30 days'`.

> **Status: shipped** (`scheduled-retention-cleanup`, 2026-06; no migration — `user_fcm_tokens_last_seen_idx` in V14 serves it). The `POST /internal/cleanup` worker runs the stale sweep `DELETE FROM user_fcm_tokens WHERE last_seen_at < NOW() - INTERVAL '30 days'` on a **single daily** schedule (design D2 — daily rather than weekly, equally correct for an idempotent threshold DELETE; all sweeps share one Scheduler job). The immediate on-send 404/410 single-token delete is owned by `fcm-push-dispatch`, not this worker.

---

## Feature Flags (Firebase Remote Config)

Server-side fetch via Firebase Admin SDK, cached in Redis: 30 seconds for the flags read through `RemoteConfig` (`RemoteConfigClientAdapter`), 5 minutes for the moderation lists, the threshold and the Layer 3 settings. Google allows 60 template reads per minute per project, so no request path reads it uncached. While Google gives no answer, a flag last read as `false` stays off; every other flag uses the default below.

**Shipped** (Kotlin reference exists in a `*Service.kt`):

- `premium_like_cap_override` (integer, default 10) — read in `engagement/LikeService.kt`. Coerces non-positive values to default. See Decision 28 in `08-Roadmap-Risk.md`.
- `premium_reply_cap_override` (integer, default 20, oversized-flag clamp at 10,000) — read in `engagement/ReplyService.kt`.
- `premium_chat_send_cap_override` (integer, default 50, oversized-value fallback threshold at 10,000) — read in `chat/ChatService.kt`. Values above threshold fall back to default 50, not a clamp.
- `search_enabled` (boolean, default TRUE) — kill switch read in `search/SearchService.kt`.
- `moderation_profanity_list` / `moderation_uu_ite_list` (string arrays) / `moderation_match_threshold` (integer, default 3) — Layer 1 / Layer 2 keyword lists + threshold, read in `moderation/ModerationListLoader.kt` (§ Content Moderation Keyword Lists).

**Reserved / DESIGN** (referenced in specs; consumer not yet shipped):

- `image_upload_enabled` (boolean, default FALSE): gate for Month 6 image-upload launch. Read server-side via a Redis-cached flag read with a **30s** per-flag short-TTL override (docs/11 §3.3), fail-closed to FALSE (`premium-image-upload-pipeline`).
- `premium_image_upload_cap_override` (integer, default 50): daily image-upload cap override (the `premium_like_cap_override` precedent); registered in `FeatureFlagCatalog` as an `IntRange`.
- `attestation_mode` (enum `enforce` | `warn` | `off`, default `enforce`) + `attestation_bypass_google_ids_sha256` (list): QA bypass
- `force_update_min_version` (string): force-upgrade floor for the mobile app
- `perspective_api_enabled` (boolean, default TRUE): kill switch for Layer 3 toxicity classifier. Flag name retains historical "perspective" branding from the original spec; the underlying vendor is now OpenAI Moderation (`omni-moderation-latest`) after Perspective announced sunset end-of-2026.
- `perspective_api_high_score_threshold` (number, default 0.8): Layer 3 AutoHide threshold; clamped to `[0.0, 1.0]` on every read; out-of-range falls back to default with Sentry WARN
- `perspective_api_flag_threshold` (number, default 0.6): Layer 3 FlagOnly band lower bound; clamped to `[0.0, 1.0]`; cross-flag misconfig (`flag > high_score`) reverts to BOTH defaults with Sentry ERROR
- `premium_username_customization_enabled` (boolean, default TRUE): kill switch (see Premium Customization DESIGN stub)

Client-side: Firebase Remote Config SDK fetches on app launch + foreground. Server and client MUST fetch the same keys.

---

## Subscription Event-Level Tracking

```sql
CREATE TABLE subscription_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id),
    event_type VARCHAR(32) NOT NULL
        CHECK (event_type IN ('initial_purchase', 'renewal', 'grant', 'cancellation', 'billing_issue', 'expiration')),
    source VARCHAR(32) NOT NULL CHECK (source IN ('paid', 'referral', 'manual_admin')),
    revenuecat_event_id TEXT UNIQUE,
    entitlement_start TIMESTAMPTZ,
    entitlement_end TIMESTAMPTZ,
    amount_rupiah BIGINT,
    platform VARCHAR(16),
    created_at TIMESTAMPTZ DEFAULT NOW()
);

CREATE INDEX subscription_events_user_idx ON subscription_events(user_id, created_at DESC);
CREATE INDEX subscription_events_source_idx ON subscription_events(source, event_type, created_at);
```

MRR/ARR queries MUST filter `WHERE source = 'paid' AND event_type IN ('initial_purchase', 'renewal')`.

### RevenueCat Webhook

> **Status: shipped** (`POST /internal/revenuecat-webhook`). Authentication, idempotency and what each event does: `openspec/specs/subscription-billing-webhook/spec.md`.

---

## Referral System — PARTIAL (ticket creation shipped; worker + grants DESIGN)

> **Status: PARTIAL** (ticket creation shipped 2026-06 via `referral-ticket-creation`; the rest DESIGN). `POST /api/v1/auth/signup` now accepts an optional `invite_code` and best-effort creates one `referral_tickets` row in `pending_activity` (V23, FK `ON DELETE CASCADE` both parties, `invitee_user_id` UNIQUE). Resolution is O(1) on `users.invite_code_prefix`; inviter (exists / not-deleted / not-banned / age > 30d / not-self) + invitee (device-fingerprint non-collision + ≤ 3 tickets / rolling 7-day window per inviter via `{scope:rate_referral_ticket}:{inviter:…}`) are validated; failure is silent to the invitee + audit-logged. STILL DESIGN: `granted_entitlements` table, the `/internal/referral-activity-check` worker, the GRANT/entitlement dispatch, and the lifetime 5th-referral single-grant enforcement.
>
> Already-shipped support: `users.invite_code_prefix` (populated via `InviteCodePrefixDeriver.kt`, 10-char fallback on collision — currently unreachable under the `VARCHAR(8)` column width), `users.inviter_reward_claimed_at` (V2 lifetime sentinel, untouched by ticket creation), `subscription_events.source` accepts `'referral'`/`'manual_admin'` (table created in V21 by `revenuecat-subscription-webhook`), GCP secret slot `invite-code-secret`.
>
> **Anti-collision scope note:** ticket creation applies only the device-fingerprint-hash exact-equality check at signup (the data available there). The full multi-stage gate — docs/01 § Bonus Release Criteria item 3's 90-day-windowed fingerprint + recently-seen-identifier legs (device-fingerprint based) plus the engagement login-days + app-sessions legs — is **now implemented** by the activity-gate worker against the durable `login_events` store (`login-history-tracking` / V35). The IP /24 leg is **recorded but non-voiding** (carrier-grade-NAT safety, design D8a). docs/08 #22 (signup-time) and docs/01 §3 (worker-stage) are thereby reconciled, not contradictory.
>
> **Status: shipped.** `granted_entitlements` schema (with `granted_entitlements_inviter_once_idx` partial unique index), the activity-gate worker, and RevenueCat dispatch shipped in `referral-grant-worker` (V32/V33); the durable login-history store + the previously-deferred anti-collision + engagement legs shipped in `login-history-tracking` (V35).

---

## Cache & Rate Limit (Upstash Redis)

Rate-limit counter: `INCR` + `EXPIRE`. Hot data cache: user profile (not built yet — profile reads are uncached; adding it carries the privacy-flip bust invariant in § Privacy Flip Worker), conversation metadata, `token_version`, timeline session counter. TTLs: attestation 1h, geocode 30d, Remote Config 30 s for flags and 5 min for the moderation lists, the threshold and Layer 3. Streams (post-swap): chat persistence + fan-out. Key format standard (cluster co-location):

```
rate:{user:<user_id>}:<action>
timeline_session:{user:<user_id>}:<session_id>
timeline_rolling:{user:<user_id>}
token_version:{user:<user_id>}
rate:area:{geohash:<geohash5>}
{scope:rate_guest_issue}:{ip:<hashed-ip>}
{scope:rate_guest_issue}:{fp:<fp_hash>}            (deferred, #714)
{scope:rate_guest_issue_sustained}:{ip:<hashed-ip>}
{scope:rate_guest_issue_global}:{global:1}
stream:conv:{conv:<conversation_id>}
{scope:remote_config}:{flag:<flag_name>}
{scope:remote_config}:{last:<flag_name>}            (30 d, `false` while the flag was last read as off)
geocode:{geocell:<lat2dp>_<lng2dp>}
```

Hash tag `{scope:<value>}` ensures same-scope keys land on the same Redis slot (multi-key ops safe). `RedisHashTagRule` Detekt rule rejects keys without a hash tag. Global circuit breaker uses `{global:1}` as a singleton scope so the shared counter still has a stable slot. IP-axis keys use `<hashed-ip>` (= `rateLimitIpHash(clientIp)`: `IpHasher.hash` from `:infra:otel`, first 16 hex of `SHA-256(subject.toByteArray(UTF-8))`, where the subject is the IPv4 address verbatim or the IPv6 address's /64 such as `2001:db8:1:2:0:0:0:0/64` — change `ipv6-prefix-rate-limit-key`, #620) per the convention shipped with the `rate-limit-ip-hashing` change — raw IP literals MUST NOT appear in any rate-limit Lua key (they reach the Lettuce span's `db.statement`, which the OTel exporter drops on Redis spans since #694, and the `key=` field of structured logs).

---

## Rate Limiting Implementation (4-Layer, Hardened)

> **Layer 2 shipped** via change `like-rate-limit` (`rate-limit-infrastructure` capability) — see `openspec/specs/rate-limit-infrastructure/spec.md` for the canonical contract. Production binding: Redis-backed `RedisRateLimiter` in `:infra:redis` (single-Lua sliding-window script, hash-tag-formatted keys, `withContext(Dispatchers.IO)` wrap at the call site). `RateLimiter` interface lives in `:core:domain`. `computeTTLToNextReset(userId)` + hash-tag key format enforced by `RateLimitTtlRule` and `RedisHashTagRule` Detekt rules. V9's `ReportRateLimiter` (10/hour) is also ported.
>
> Shipped per-endpoint limits:
> - Like `POST /api/v1/posts/{post_id}/like`: 10/day Free + 500/h burst (both tiers), `premium_like_cap_override` flag, idempotent re-like releases the slot.
> - Reply `POST /api/v1/posts/{post_id}/replies`: 20/day Free, unlimited Premium, daily-only (no burst per `02-Product.md`), `premium_reply_cap_override` flag, no `releaseMostRecent`.
> - Chat send `POST /api/v1/chat/{conversation_id}/messages`: 50/day Free, unlimited Premium, daily-only, `premium_chat_send_cap_override` flag, no `releaseMostRecent`. GET endpoints + POST `/conversations` are not per-endpoint rate-limited.
>
> **Layer 1 shipped without attestation** via change `guest-global-browse` (`guest-global-feed` capability): see below. Layers 3 / 4 remain future work.

### Layer 1: Per IP + Attestation-Gated Guest Token + Pre-Issuance Rate Limits

**Guest flow, as shipped** (`guest-global-browse`): `POST /api/v1/guest/session`, no body → pre-issuance limits OK → short-lived guest JWT (TTL 24h, `scope = "guest"`, `jti`, no `sub`) → client sends `Authorization: Guest <jwt>` to the guest feed only → 30 posts/hour per `jti`. The device keeps the token; when the feed answers 401 the client requests one new token and retries once. There is no extra per-minute limit on token + IP: every feed read already takes a slot in the 30-slot bucket.

**Deferred with device attestation** ([#714](https://github.com/aditrioka/nearyou-id/issues/714)): the client collects Play Integrity (Android) or App Attest (iOS) and sends the payload + device fingerprint hash; the server verifies before issuing (failure = 403), and expiry means re-attestation. Until then the server ignores any fingerprint: without attestation the client chooses the value, so it limits nobody.

**Pre-issuance rate limits** (defense-in-depth for attestation-bypass + CGNAT flood):

| Layer | Key | Limit now | With attestation (#714) | Window (sliding) |
|-------|-----|-----------|-------------------------|-----|
| 1a. IP hard | `{scope:rate_guest_issue}:{ip:<hashed-ip>}` | 60 tokens | 10 tokens | 1 hour |
| 1b. IP sustained cap | `{scope:rate_guest_issue_sustained}:{ip:<hashed-ip>}` | 300 tokens | 50 tokens | 24 hours |
| 1c. Device fingerprint | `{scope:rate_guest_issue}:{fp:<fp_hash>}` | not built | 5 tokens | 1 hour |
| 1d. Global circuit breaker | `{scope:rate_guest_issue_global}:{global:1}` | 10k tokens | 10k tokens | 1 minute |

1a and 1b are raised for now (operator decision 2026-12-15) because the fingerprint exception below does not exist yet: with 10 per hour, the eleventh phone behind one carrier or campus address would be locked out. They are evaluated in the order 1a, 1b, 1d; a 1d rejection hands back the 1a and 1b slots.

**Device fingerprint** (deferred, #714; in request body, hashed SHA256 client-side):
- Android: `Settings.Secure.ANDROID_ID` + app signature hash
- iOS: `identifierForVendor` + bundle ID hash

**CGNAT mitigation** (deferred, #714): IP limit hit but fingerprint not yet → allow 1 token + log `cgnat_suspected=true`. Both hit → block. Until then an IP limit alone blocks. A block shows the user-facing "terlalu banyak permintaan dari jaringan ini, coba WiFi lain atau login". Global circuit breaker prevents DDoS amplification.

**Authenticated user IP baseline**: 1000 req/min/IP (measured off `call.clientIp` from the shipped `ClientIpExtractor` plugin — see § Client IP Extraction).

**Guest permissions**: read Global timeline (latest 10 posts) only — no write, no post detail, no profile view. **Upgrade path**: on Google/Apple sign-in the client switches to the authenticated JWT and stops using the guest token, which expires on its own.

> **Auth-endpoint app-level limiter — SHIPPED** via change `auth-endpoint-rate-limits` (`rate-limit-infrastructure` capability; audit #214 / finding 01-#16). A light, always-present in-process limiter on the three unauthenticated auth-exchange endpoints, keyed by hashed client IP (`rateLimitIpHash(call.clientIp)`, IPv6 bucketed by /64), reusing the shipped `RateLimiter.tryAcquireByKey` + `429`/`Retry-After` substrate. NoOp fail-soft parity (auth never depends on Redis). This is defense-in-depth **additive to** — not a replacement for — the still-wanted pre-launch Cloudflare rate rules + Cloud Armor allow-only-CF ingress (docs/08 #39).
>
> | Endpoint | Key | Limit | Window |
> |----------|-----|-------|--------|
> | `POST /api/v1/auth/signin` | `{scope:rate_auth_signin}:{ip:<hashed-ip>}` | 10 | 1 min (sliding) |
> | `POST /api/v1/auth/signup` | `{scope:rate_auth_signup}:{ip:<hashed-ip>}` | 5 | 1 hour (sliding) |
> | `POST /api/v1/auth/refresh` | `{scope:rate_auth_refresh}:{ip:<hashed-ip>}` | 60 | 1 min (sliding) |
>
> **Refresh is per-MINUTE, not per-hour** (the issue's starting number was 60/hour): refresh fires automatically for every active user on each ~15-min token TTL, so a per-hour cap accumulates across CGNAT/public-WiFi peers and would log innocent users out — a per-minute flood cap is the CGNAT-safe shape (see the change's design.md). **Key shape note:** these conforming two-segment `{scope:…}:{ip:…}` keys supersede the illustrative pre-`RedisHashTagRule` `rate:guest_issue:{ip:…}` forms in the Layer-1 table above (those predate the hash-tag standard and would not pass `RedisHashTagRule` today). **Client mapping** ships in the same change: a `429` maps to a dedicated rate-limited UI state on sign-in / age-gate, and a `429` on refresh is treated as transient (the session is NOT invalidated — a rate-limited refresh must never log the user out).

> **Admin login throttle — SHIPPED** via change `admin-security-headers-and-login-throttle` (`admin-login` capability; #532). `POST /admin/login` runs these checks before any `admin_users` lookup or Argon2id verify:
>
> 1. **Concurrency gate.** At most 2 credential checks run per instance; anything waiting more than 2 s is shed as a 429. This bounds the 19 MiB-per-verify memory on the ~128 MiB heap.
> 2. **Three sliding tiers** on the shared `RateLimiter.tryAcquireByKey`, evaluated in order. The first exhausted tier answers with `429` + `Retry-After` and logs `event=admin_login_throttled`; no audit row is written, since there is no actor pre-lookup.
>
> **Only failed attempts count.** A successful login hands its slot back in every tier.
>
> **Passkey step** (`admin-account-security-passkeys`): `POST /admin/login/passkey` takes one more slot from the per-IP tier before touching the database. A completed sign-in returns that slot and the two per-email ones. The password step's per-IP slot stays taken, so a passkey sign-in costs one of the ten; an abandoned or failed passkey step counts as a failed attempt.
>
> | Tier | Key | Limit | Window |
> |------|-----|-------|--------|
> | Per client IP | `{scope:rate_admin_login}:{ip:<hashed-ip>}` | 10 | 15 min (sliding) |
> | Per submitted email | `{scope:rate_admin_login}:{email:<sha256-base64url>}` | 5 | 15 min (sliding) |
> | Sustained per-email lockout | `{scope:rate_admin_login_lockout}:{email:<sha256-base64url>}` | 20 | 24 h (rolling, not a `_day` quota) |
>
> **Admin enrollment link** (`admin-account-management`): `GET` and `POST /admin/enroll/{token}` take a slot from `{scope:rate_admin_enroll}:{ip:<hashed-ip>}` — 10 per 15 min (sliding) — before any token lookup; the new password's Argon2id hash runs inside the same 2-permit concurrency gate.
>
> **The IP tier is only as strong as the origin-secret check (#530).** `ClientIpExtractor` trusts `CF-Connecting-IP` only when our Cloudflare zone's `X-Origin-Verify` header matches the `cloudflare-origin-secret` slot (§ Client IP Extraction). While that slot is unset, a client that bypasses Cloudflare can still pick its own `CF-Connecting-IP`, and an attacker with many real addresses gets a bucket per IPv4 address or IPv6 /64 either way. This applies to every IP-axis row in this section. The email tiers and the gate are the bounds that always hold. Ops break-glass: `docs/07-Operations.md` § Security.

### Layer 2: Per User (with WIB Stagger)

| Action | Limit |
|--------|-------|
| Post | 10/day Free, unlimited Premium |
| Reply | 20/day Free, unlimited Premium |
| Chat | 50/day Free, unlimited Premium |
| Like | 10/day Free + 500/h burst (both tiers); Premium otherwise unlimited |
| Follow | 50/h |
| Report | 20/h |
| Block/Unblock | 30/h |
| Search (Premium) | 60/h |
| Username typeahead (Premium, `GET /api/v1/search/usernames`) | 300/h sliding, `{scope:rate_search_suggest}:{user:<uuid>}`; separate from the search bucket |
| Profile post list / liked list (`profile-post-tabs`) | no limit (operator decision 2026-12-06); not counted against the timeline-read budget |
| Profile text save — failed attempts only (`profile-edit`) | 10/h sliding, `{scope:rate_profile_edit_fail}:{user:<uuid>}`; a committed save hands its slot back (anti-probing of the moderation lists) |
| Image upload (Premium, Month 6+) | 50/day + 1/60 sec throttle |
| Timeline read Free | 150 posts/h rolling (hard); 50/session (soft) |
| Timeline read Guest | 30 posts/h rolling (hard); 10/session (soft) |

**Timezone reset stagger** (prevents thundering herd at 00:00 WIB): per-user reset offset = `hash(user_id) % 3600` seconds (effective reset window 00:00-01:00 WIB, linearly distributed). Redis key TTL = time until `next_00:00_WIB + offset`. Centralized in `computeTTLToNextReset(user_id)`; `RateLimitTtlRule` Detekt rule enforces usage at every daily-rate-limit endpoint (hourly limits skip the stagger).

**Rejected alternative**: rolling 24h window — UX confusing, Redis sliding window complex.

### Layer 3: Per Google/Apple ID

1 identifier = 1 active account. Sticky ban. Same human signing up with Google + Apple = 2 separate accounts (no linking).

### Layer 4: Per Area (anti local spam)

Max 50 new posts per ~1.1 km **geocell** / rolling 1 h. The cell is the post's `display_location` (the shown position — never `actual_location`) rounded to a 0.01° lat/lng grid (≈ 1.1 km per side at Indonesian latitudes), counted by the shared Redis-backed sliding-window rate limiter (`AreaPostDensityLimiter` → `RateLimiter.tryAcquireByKey`, key `{scope:area_post}:{cell:<lat>_<lng>}`, capacity 50, window 1 h — the count itself needs no PostGIS query). The 51st post in a cell/window (`count > 50`) is routed to manual review: a `moderation_queue` row with `trigger = 'area_spam'` written in the same transaction as the post INSERT. **Soft flag, not a reject** — the post is still created and returned `201`, stays visible (`is_auto_hidden = FALSE`), and the poster is not told (anti-probing). Applies to ALL tiers (area-keyed, not user-keyed — Premium is NOT exempt, unlike the Layer 2 daily cap). Shipped by `post-area-density-cap` (V36 enum extension); the sliding window supersedes the earlier literal "INCR + EXPIRE" fixed counter (no boundary-reset gaming).

---

## CSAM Detection Archive

> **Status: SHIPPED** (capability `csam-detection`, V31). The schema is `V31__csam_detection_archive.sql`: `image_hash` and `cf_match_id` are unique (one row per match), the sensitive metadata is AES-256-GCM encrypted, there is no foreign key to `users` so a row outlives the account, and a row is kept at least 90 days. Only the admin-manual trigger is wired; the Cloudflare Worker (`source = 'cf_worker'`) is not built. See `06-Security-Privacy.md` for Kominfo reporting SOP.

---

## Admin Actions Log Schema

Canonical (also referenced from `07-Operations.md`):

```sql
CREATE TABLE admin_actions_log (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id UUID NOT NULL REFERENCES admin_users(id),
    action_type VARCHAR(64) NOT NULL,
    target_type VARCHAR(32),
    target_id TEXT,
    reason TEXT,
    before_state JSONB,
    after_state JSONB,
    ip INET,
    user_agent TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX admin_actions_admin_idx ON admin_actions_log(admin_id, created_at DESC);
CREATE INDEX admin_actions_target_idx ON admin_actions_log(target_type, target_id);
CREATE INDEX admin_actions_type_idx ON admin_actions_log(action_type, created_at DESC);
-- V17 (admin-actions-log-viewer): newest-first keyset scan.
CREATE INDEX admin_actions_created_idx ON admin_actions_log(created_at DESC, id DESC);
-- V41 (admin-user-history-enforcement-rows): the profile history's after_state.user_id arm.
CREATE INDEX admin_actions_after_user_idx ON admin_actions_log((after_state ->> 'user_id'))
    WHERE (after_state ->> 'user_id') IS NOT NULL;
```

Immutable: V43 (`V43__admin_actions_log_immutable.sql`) rejects UPDATE, DELETE and TRUNCATE for every role via the `admin_actions_log_immutable` (row) + `admin_actions_log_no_truncate` (statement) triggers (`P0001`, "admin_actions_log is append-only"); the `admin_app` role additionally lacks the privileges (`REVOKE UPDATE, DELETE, TRUNCATE`, `dev/scripts/admin-app-grants.sql`). Break-glass is the table owner's `ALTER TABLE … DISABLE TRIGGER` in a reviewed one-off (`07-Operations.md` § Data Access Pattern). Retention 1 year minimum.

**`after_state.user_id` convention.** A row keyed to an object other than the user names the account it affected in `after_state.user_id` (a lowercase UUID string). A flag affects no account; it names the account the flagged target belongs to (the post or reply author, the user itself, the chat message sender). Today's writers are:
- the report-queue author resolutions (`moderation_queue_resolved` with `suspend_author_7d` / `ban_author` / `shadow_ban_author`; content `keep` / `hide` name no user);
- the appeal decisions (`appeal_approved`, `appeal_rejected`);
- the hard-delete expedite (`deletion_request_expedited`);
- the moderation-queue flag (`moderation_queue_flagged`, `admin-flag-for-review`). Role review: its state holds only ids, statuses and the trigger, so it needs no `OWNER_ADMIN_STATE_ACTION_TYPES` entry; its note is the unmasked `reason`.

The admin per-user profile history reads rows with `(target_type = 'user' AND target_id = {id}) OR (after_state ->> 'user_id') = {id}`. Report-queue author-resolution and `appeal_rejected` rows logged before V41 carry no key and are not backfilled (the log is immutable). Pre-V41 `appeal_approved` and `deletion_request_expedited` rows already carry it.

A **user-facing** consumer of this arm MUST allowlist both `action_type` and `after_state ->> 'resolution'`, not denylist them. The arm also matches appeal and deletion rows, and `shadow_ban_author` must stay out because a shadow ban is invisible to the affected user. The data export is the reference consumer: it admits only `moderation_queue_resolved` with `suspend_author_7d` / `ban_author` (`account-data-export` spec, #604). The admin profile is operator-only and shows shadow-ban state anyway.

A writer whose state carries role-restricted content MUST add its `action_type` to `OWNER_ADMIN_STATE_ACTION_TYPES` (`AdminActionsLogRoute.kt`). The audit-log viewer then shows that row's `before_state` / `after_state` to owner/admin only. It MUST also not adopt the key without a role review, because the profile history does not mask: it renders `before_state` / `after_state` to every admin role. Example: `admin_chat_redaction`, whose `before_state.content` is private chat text.

---

## Shadow Ban Implementation

### Server-Side Consistency via Database Views

```sql
-- Shipped shape (V20, 2026-06-10 audit): the canonical author-side filters below
-- merged with the V4-era is_auto_hidden filter that the reports auto-hide
-- capability depends on. (V4..V19 had shipped ONLY the is_auto_hidden filter —
-- audit finding 02-C1.)
-- Since V28 there is no filter on the author's deleted_at: a deleted account's posts
-- stay in the feeds, shown as "Akun Dihapus" (docs/06 § Account Deletion).
CREATE OR REPLACE VIEW visible_posts AS
SELECT p.*
FROM posts p
JOIN users u ON p.author_id = u.id
WHERE p.is_auto_hidden = FALSE
    AND p.deleted_at IS NULL
    AND u.is_shadow_banned = FALSE;

CREATE VIEW visible_users AS
SELECT u.*
FROM users u
WHERE u.deleted_at IS NULL
    AND u.is_shadow_banned = FALSE;
```

**Rules for code**: timeline / search use `FROM visible_posts`; user profile uses `FROM visible_users`; like/reply counters JOIN `visible_users`; notifications consume `visible_posts` (targets) and the list read JOINs `visible_users` (actor identity), while chat notifications follow the thread's sender rule on raw `users`; follower/following list JOINs `visible_users`; the block list reads raw `users`, so the owner always sees which account a row is about; chat delivery filters at the application layer when consuming from Supabase Realtime.

**Own-content exception**: a banned user sees their own content normally. The exception is carried at the consuming layer (the views stay viewer-agnostic — views take no parameters):

- **Repository own-content paths** that bypass the views with `WHERE author_id = current_user_id OR viewer_id = current_user_id` (e.g., the profile self read).
- **Viewer-aware feed/engagement self arms** (`shadow-ban-feed-self-visibility`): the Nearby + Global timeline queries and the like/reply `resolveVisiblePost` literals carry a `UNION ALL` own-content arm over raw `posts` scoped to `author_id = :viewer AND deleted_at IS NULL`, and the reply-list query's `visible_users` join carries the author bypass `(vu.id IS NOT NULL OR pr.author_id = :viewer)` — so a shadow-banned author still sees and engages with their own posts while every other viewer sees nothing. Following deliberately has NO self arm (self-follow is impossible; own posts never appear there for anyone). Deliberately NOT self-visible: own soft-deleted posts (`deleted_at IS NULL` stays), the viewer-independent public counters (`reply_count`, `like_count`, `likes/count` — all keep their `visible_users` filter for everyone including the author), and search (`premium-search` pins the exclusion: discovery surface, not a self-archive). The username typeahead goes further and never returns the viewer's own row for anyone, so typing your own handle cannot reveal a ban.

`RawFromPostsRule` Detekt rule detects raw `FROM posts` / `FROM users` / `FROM post_replies` in business queries (allowed only in the Repository own-content path + admin module).

---

## Client IP Extraction

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/common/ClientIpExtractor.kt`.

Public traffic to the API host transits Cloudflare (staging `api-staging.nearyou.id` is proxied since 2026-12-04). Cloud Run's front end appends the connecting peer, a Cloudflare edge IP, as the last `X-Forwarded-For` entry, and Cloudflare carries the real client IP in `CF-Connecting-IP`. The Cloud Run origin is still reachable without Cloudflare (`*.run.app`, or `ghs.googlehosted.com` with a `Host` override) until BARU-1b adds ingress control, so the extractor cannot take either header on faith.

The `ClientIpExtractorPlugin` (top of the request pipeline) resolves the IP with this precedence:
1. `CF-Connecting-IP`, only when **trusted** and a single IPv4/IPv6 literal.
2. The **rightmost** `X-Forwarded-For` entry across all XFF lines, when it is an IP literal. Google's front end appends that hop, so the client cannot write it. Earlier entries are client-supplied and are never used, not even when the last one is malformed.
3. `call.request.origin.remoteAddress`: the socket peer, with no reverse-DNS lookup. This is the client in local dev; on Cloud Run it is an internal proxy address, so rung 2 always wins there.
4. The literal `"unknown"`.

Literal checks use `InetSanitizer.isInetLiteral`, which does no DNS lookup. Values are returned as strings, trimmed but not normalised (IPv6 stays verbatim). The trusted-hop depth is one, for Cloud Run without a load balancer. An external Application Load Balancer appends `CLIENT_IP,LB_IP`, so BARU-1b must move rung 2 to the second entry from the right.

**Trust gate (origin secret, #530).** A Cloudflare Transform Rule on our zone sets `X-Origin-Verify: <secret>` on every request to the API host. `CF-Connecting-IP` is trusted only when that header carries exactly one value whose SHA-256 digest matches (constant-time `MessageDigest.isEqual`) a value of the `cloudflare-origin-secret` slot, resolved once at boot via `SecretResolver`.
- **Why not an IP-range check:** a Worker on any Cloudflare account can fetch our origin with an arbitrary `CF-Connecting-IP`, from inside Cloudflare's published ranges. (A plain client cannot inject one through our zone: Cloudflare answers 403 to a client-supplied `CF-Connecting-IP`, observed 2026-12-05.)
- **Rotation:** the slot may hold `NEW,OLD`, and either value is accepted.
- **Unset slot = fail-soft:** `CF-Connecting-IP` stays trusted (pre-#530 behaviour) and the plugin logs one `event=client_ip_origin_secret_unset` line at boot: ERROR (Sentry) on staging/production, WARN elsewhere. The raw slot value is dropped once digested. Failing closed would key every proxied request on a varying edge IP.
- **Hygiene:** the header value and the secret never reach logs, spans or Sentry.
- **Operator procedure:** `07-Operations.md` § Secret Management Runbook → Cloudflare origin secret.
- **Our own Workers (future, e.g. the CSAM ingest Worker):** a Worker subrequest to the origin is trusted only if it carries the secret header. The change that ships such a Worker must verify that the Transform Rule reaches its subrequests, or have the Worker set the header itself. Otherwise its calls key on Cloudflare's shared Worker egress IP, and any Cloudflare account's Worker could exhaust that bucket (`CsamWebhookRoutes` rate-limits per IP before its HMAC check).
- **IPv6 prefixes:** limiter keys bucket an IPv6 client by its /64 (`rateLimitIpHash`, #620), so rotating source addresses inside the prefix no longer buys fresh buckets. `clientIp` itself, and every stored `INET` column, keep the full address. IPv4-mapped forms share the plain IPv4 bucket. Keep Cloudflare **Pseudo IPv4** Off or "Add header": "Overwrite headers" rewrites `CF-Connecting-IP` to a Class E IPv4 (240.0.0.0/4) for IPv6 clients, which silently disables the /64 key and makes the admin IP allowlist refuse allowed IPv6 clients.

Stored under `ClientIpAttributeKey` (`AttributeKey<String>("ClientIp")`); consumers read via `call.clientIp`. Used by every rate-limit key, audit log entry, `admin_sessions.ip`, `admin_actions_log.ip`, `login_events.ip`, and the admin IP allowlist (`admin-ip-allowlist`). Direct reads of `X-Forwarded-For` / `CF-Connecting-IP` (and Ktor's forwarded-headers plugins) are forbidden by Detekt rule `RawXForwardedForRule`. Local dev falls through to `remoteAddress`.

---

## Content Moderation Keyword Lists

> **Status: SHIPPED** (`content-moderation-keyword-lists`). Authoritative: `openspec/specs/content-moderation-keyword-lists/spec.md`.

`TextModerator.moderate(content)` (`backend/ktor/.../moderation/`) runs Layer 1 (profanity, reject) then Layer 2 (UU ITE, flag at `moderation_match_threshold`, default 3) for every text write path. `ModerationListLoader` resolves each list through Redis (5-min cache) → Remote Config `moderation_profanity_list` / `moderation_uu_ite_list` → the repo `moderation/*.default.txt` files → Secret Manager `content-moderation-fallback-list`. `KeywordMatcher` (`:core:domain`) is a pure-Kotlin Aho-Corasick matcher: case-insensitive (Indonesian locale), word-boundary-aware (every code point that is not a letter, digit or combining mark ends a word, so quotes, emoji, `#`, `@`, `/` and `_` do too; classified after normalization, with a combining mark counting as its base character except a keycap (U+20E3), which ends the word, and a lone `2` after a letter, the reduplication shorthand, ending the word too), counts distinct keywords, and compares content and keywords in one form (`normalizeForMatch`: every `\p{Cf}`, other default-ignorable and non-whitespace control character removed — ZWJ included — and the braille pattern blank U+2800 read as a space, then NFKC, then lowercased), so a zero-width space cannot hide a keyword. Content with an explicit bidi control is also matched in display order (`java.text.Bidi`), so letters reversed under a right-to-left override cannot either. Stored text is never changed by the matcher.

---

## Health Check Implementation

> Mirrors `backend/ktor/src/main/kotlin/id/nearyou/app/health/`.

`GET /health/live` returns plain `OK`. `GET /health/ready` runs three checks in parallel — Postgres `SELECT 1` (500ms timeout), Redis `PING` (200ms), Supabase Realtime `GET /rest/v1/` (500ms) — and returns 200 if all OK or 503 with the checks payload otherwise. Both endpoints rate-limited 60 req/min/IP (anti-scrape).

---

## Key Implementation Notes

### Spatial Queries

- Radius filtering uses a box on `display_location` for the index and `ST_Distance` to the approximate position (§ Composite Indexes + Block-Aware Query Patterns, Nearby); `ST_Contains` for reverse geocoding `city_name` (uses `actual_location`).
- GIST index on geometry columns (posts has dual: display + actual, plus `admin_regions`).
- Cursor-based pagination + composite `(created_at, id)` index avoids OFFSET scan.
- Exclude soft-deleted + shadow-banned + blocked + auto-hidden users/posts via `visible_posts` view + `is_auto_hidden` flag + block subquery.
- Target <100ms for standard radius query. Mitigations for dense Jakarta @ 100km / 50k MAU: composite `(created_at DESC, author_id)` index, partial index for high-density areas, Phase 2 benchmark, pre-materialized timeline (H3 hex) if needed.

### Security

- JWT validation middleware (RS256 primary + HS256 companion); `token_version` claim compared on every request.
- RLS regex-guarded `split_part` + `auth.jwt()->>'sub'` check, with malformed-topic test cases.
- Token version check via Redis 5-minute cache + DB fallback.
- Input sanitization + length enforcement per content type.
- 4-layer rate limiting (attestation-gated guest + pre-issuance, user + WIB stagger, identifier, area).
- HTTPS / WSS enforced. Google/Apple ID hashed in logs.
- Device attestation mandatory (Play Integrity + App Attest) + bypass whitelist via Remote Config; device fingerprint as correlation signal only.
- OIDC auth on `/internal/*`. Refresh-token reuse detection + family revocation.
- Anomaly detection metrics + Sentry/Slack alerts. Age gate 18+ (UU PDP). `rejected_identifiers` blocklist for under-18 bypass prevention.
- HMAC-based jitter for anti-triangulation. Backup `pg_dump` + `age` stream encryption before R2 upload.
- Block filter at repository layer + `BlockExclusionJoinRule`. Admin panel via scoped `admin_app` DB role.
- Environment separation at every layer (Cloud Run, Supabase, Upstash, R2, GCP Secret Manager).
- Client IP via the shipped `ClientIpExtractor` plugin: `CF-Connecting-IP` only behind the origin-secret check, else the rightmost (GFE-appended) `X-Forwarded-For` hop.

### Performance

GIST indexes spatial (dual: display + actual); HikariCP max 20 connections per Ktor instance + Supabase PgBouncer; Upstash Redis caching + Streams (post-swap); CTE batching mandatory on timeline endpoint; GIN indexes (FTS + trgm) on `posts.content`; OTel tracing for latency root-cause.

### Observability

Structured JSON logging; metrics via GCP Cloud Monitoring + Supabase dashboard; Sentry for backend + mobile errors in one org (KMP SDK on mobile with dSYM + ProGuard mappings via CI; Java SDK on the backend via `:infra:sentry-jvm` — ERROR logs + uncaught exceptions); OTel SDK to Grafana Cloud (100% head sampling dev Phase 2, 10% base + 100% error/slow prod); Amplitude funnels/cohorts/retention (consent-gated per UU PDP); DB size alert at 60/75/90% of cap from Month 3; security event logs cover attestation failures, reuse detection, rate limit hits, RLS denials, JWT verify spikes, age gate rejections, webhook signature fails, `rejected_identifiers` inserts. `/health/ready` monitored by Cloud Run native probe + external uptime check.
