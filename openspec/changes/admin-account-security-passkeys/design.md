## Context

V16 created `admin_webauthn_credentials` (`credential_id` UNIQUE, `public_key`, `sign_count`, `device_label`, `last_used_at`), `admin_webauthn_challenges` (`challenge`, `ceremony` CHECK `registration`/`authentication`, `expires_at`, `consumed_at`) and `admin_users.webauthn_enrolled`. `admin_app` already holds DML on all of them, and the retention worker already deletes expired, unconsumed challenges. No code uses them.

Sign-in is one `POST /admin/login` (password + TOTP) that creates an `admin_sessions` row (8 h cap, 30 min idle). The session gate `AdminAuthProvider` re-reads the admin on every request. [#704](https://github.com/aditrioka/nearyou-id/pull/704) added owner-only admin management with a production guard on create and re-issue until WebAuthn exists (#707).

The panel is Pebble + HTMX under CSP `'self'`: no inline script or style. No `Permissions-Policy` header is sent, so WebAuthn is not blocked.

## Goals / Non-Goals

**Goals:** phishing-resistant sign-in for admins; mandatory in production; self-service passkeys and sessions; a recovery path that does not weaken the normal path; remove the production guard.

**Non-Goals:** usernameless sign-in; attestation verification or an authenticator allowlist (AAGUID policy); password/TOTP change for an enrolled admin; showing one admin's session details to another.

## Decisions

### Operator decisions (asked and approved 2026-12-15)

**D1 — Password, then passkey. TOTP stops working once an account has a passkey.** A fallback to TOTP would keep the phishable path open for exactly the accounts this protects: an attacker's fake page would simply ask for the code. `docs/07` says "TOTP backup only"; this change defines that backup as "after an owner reset" and amends the sentence. Rejected: TOTP as a selectable fallback (keeps the phishing path), password + TOTP + passkey (extra step, no extra protection).

**D2 — Required outside local and staging.** The allowlist is the one the production guard used: `test`, `dev`, `development`, `staging`, compared case-sensitively, so a misnamed environment is treated as production. Elsewhere, an admin without a passkey gets a session limited to Account security and Logout. This replaces the guard: a new admin can be created in production but cannot use the panel until they register a passkey. #707 closes; its wording "cannot sign in without a credential" is met as "cannot use the panel without one", because the first passkey has to be registered from a session.

An account that loses its last passkey is back on password + TOTP. On local and staging an admin can remove their own last passkey, and nothing else changes for them. Where a passkey is required the panel refuses that removal, so only an owner reset or the recovery SQL can get an account there, and its next session is limited to Account security and Logout until it registers a passkey again.

**D3 — Recovery: several passkeys, then an owner's "Reset sign-in", then SQL.** Reset clears the passkeys, the TOTP secret and the password together, ends every session and issues a new single-use enrollment link through the flow #704 shipped. One lost phone usually holds both the passkey and the authenticator app, and the panel has no other way to give an enrolled admin a new TOTP secret, so falling back to the old one would strand exactly the likely case. Cost: whoever receives the link sets the credentials, so an owner could take an account over; the reset is audited, and an owner can already create accounts of any role. While the link is open the admin is signed out and the login page gives them the ordinary failure, so the owner has to tell them. A link that expires unused leaves the account unable to sign in until an owner re-issues one. An owner cannot reset themselves, so the last active owner can never be reset. The last owner has nobody to reset them, so `dev/scripts/admin-bootstrap/README.md` gains one SQL transaction: delete the passkeys, clear the flag, revoke the sessions, write the audit row. An owner who also lost TOTP bootstraps a new owner with the existing script. Rejected: reset of the passkeys only (strands a lost phone, and revives a phishable factor); recovery codes (a second long-lived phishable secret, and a migration).

**D4 — Admins see and revoke only their own sessions; an owner can end all sessions of another admin.** The owner already sees the live-session count and does not need another admin's IP addresses.

### Technical decisions

**D5 — `webauthn4j-core` in `:backend:ktor`, no new `:infra` module.** It is a protocol library like `password4j` and `samstevens-totp`, which already live there: no network, no vendor account, no SDK, so the "no vendor SDK outside `:infra:*`" invariant does not apply. Checked 2026-12-15: latest release 0.32.1.RELEASE (2026-11-30), Apache-2.0, monthly releases, no GitHub security advisories, named in `docs/07`. Alternative: Yubico `java-webauthn-server`, equally sound, but it owns credential lookup through a repository interface we would implement only for it. Hand-written CBOR/COSE parsing is not considered for an authentication path.

**D6 — Relying party = the exact admin origin, from one setting.** `ADMIN_WEBAUTHN_ORIGIN` (non-secret, `application.conf` `${?ENV}`) gives the allowed origin, and its host is the RP ID: `api-staging.nearyou.id`, later `admin.nearyou.id`. A wider RP ID (`nearyou.id`) would let any sibling subdomain request admin passkeys. The request's own `Host` header is never used. In the local environments the default is `http://localhost:8080`. Elsewhere, unset or not an `https` origin means passkeys are unavailable: an ERROR line at startup, registration refused, passkey sign-in refused. The process still starts, because the same process serves the public API. Changing the host later invalidates every registered passkey (recovery is D3), so it is in the `docs/10` checklist. That also applies to staging if its admin panel ever moves from `api-staging` to the planned `admin-staging` host (`docs/04`).

**D7 — Both ceremonies are two ordinary form posts; no JSON endpoint.** The server renders a page or fragment that carries the WebAuthn options in a `data-` attribute and a form with two hidden fields (`challenge_id`, `credential`). One hook in `admin.js` runs `navigator.credentials.create/get` on a button click, writes `credential.toJSON()` into the field and calls `requestSubmit()`. It uses the browser's own `parseCreationOptionsFromJSON` / `parseRequestOptionsFromJSON` / `toJSON`, available in Chrome/Edge 129, Firefox 119+ and Safari 18.4, so there is no base64url code of ours; an older browser gets a plain "not supported" message. A click is required anyway: Safari wants a user gesture. The login button has `autofocus`, so Enter works. Rejected: `fetch` + JSON routes (a second request style in a panel that has none).

**D8 — The login challenge row is the proof of the first factor.** After a correct password for an account with passkeys, the server inserts an `authentication` challenge (32 SecureRandom bytes, 5 min, `admin_id`) and renders the passkey page. No cookie and no session exist yet. `POST /admin/login/passkey` claims the challenge with one statement, `UPDATE … SET consumed_at = NOW() WHERE id = ? AND ceremony = ? AND consumed_at IS NULL AND expires_at > NOW() RETURNING admin_id, challenge`, before verifying anything. So a challenge allows one attempt, success or not; that is stricter than `docs/05` ("on verify, marked consumed") and needs no attempt counter. The registration claim also matches `admin_id`, so nobody can burn another admin's challenge. Both sign-in posts refuse a request the browser marks as coming from another site (`Sec-Fetch-Site`), because neither can carry a CSRF token yet.

**D9 — What is verified.** webauthn4j checks type, challenge, origin, RP ID hash, user presence and user verification (`required`), the signature, and the signature counter. We additionally check, because the library leaves it to the caller: the credential belongs to the admin of the challenge, a returned `userHandle` equals that admin's UUID, and the admin is still active. Verification, the counter update and the session INSERT share one transaction that locks the admin's row first, so two assertions cannot both pass against one counter value and a sign-in cannot slip past an owner's reset. The password + TOTP path gets the same protection: its session INSERT locks the row and re-checks active, unchanged password hash and no passkey, because Argon2id leaves a window of about 100 ms in which a reset or a first registration could commit. A counter that goes back is logged at WARN: it is the sign of a cloned authenticator. Attestation is `none`: we do not restrict authenticator models. Algorithms: ES256 and RS256 (Windows Hello). V16 has no columns for the backup flags or user-verification history; the library accepts them as unknown, and a test pins that a synced passkey (backup-eligible) registers and signs in.

**D10 — Stored form.** `public_key` = the COSE key as CBOR, `credential_id` = raw bytes, `device_label` = the admin's name for it (1–60 characters after trimming, no control characters). `webauthn_enrolled` stays true to its documented meaning: every writer sets it to "has at least one credential" in the same transaction. Readers use the credentials table itself, so a hand-edited flag cannot unlock or lock anything.

**D11 — The restricted session is a second auth provider, not a path check.** `AdminAuthProvider` is registered twice: `admin` (everything) and `admin-enrolling` (Account security + Logout). The first refuses a session without a passkey where one is required and sends it to `/admin/security`; the second admits it. A new route lands in the strict block unless someone deliberately moves it, and there is no path-prefix comparison to bypass with an encoded or doubled slash. One route reads the admin session without either provider, `POST /internal/csam-webhook`, so it calls the same rule itself.

**D12 — "Recent sign-in" is the session's age.** Adding or removing a passkey needs `admin_sessions.created_at` within 15 minutes. It stops an unattended or stolen session from changing how the account signs in. It is checked when a registration starts (the 5-minute challenge it issues covers the finish) and on removal. Otherwise the page says to sign in again. The same rule covers the owner writes that give access (create, re-issue, reactivate, role change, reset sign-in): with the production guard gone, a stolen owner session could otherwise create an owner of its own. Deactivate and sign-out-everywhere stay available, because they only take access away.

**D13 — Throttling.** The password step keeps the slots it took (IP, email, email lockout) when it hands over to the passkey step. The passkey step takes one more slot in the same per-IP tier before touching the database. A completed sign-in returns its own slot and the two per-email ones; anything else leaves them counted, so an abandoned or failed passkey step counts as a failed attempt. The password step's IP slot is never returned: the challenge does not record the address, and after an IP change the limiter would remove somebody else's entry. A passkey sign-in therefore costs one of ten slots per 15 minutes. The passkey step needs no Argon2id, so it does not use the credential-check gate.

**D14 — Enumeration trade-off.** For an account with a passkey, a correct password now gives a visible answer (the passkey page), so a guesser learns the password is right. Every two-step sign-in has this property. It is acceptable because the password alone no longer signs in, the throttle is unchanged, and an `admin_login_passkey_pending` audit row shows that a correct password was used even when nobody finishes the second step. All other failures keep the identical generic answer. A blank TOTP on an account without a passkey is that same generic failure, so the form cannot be used to ask "does this account have a passkey?" without the password.

**D15 — Writes follow the shipped order and shape.** Own-account writes: CSRF → validation → recency where needed → repository transaction that locks the admin's row `FOR NO KEY UPDATE`, re-checks that the admin is active and the requesting session unrevoked, and writes the audit row. The re-check matters because the session gate runs before the body is read: a slow request could otherwise add a passkey after an owner's reset. Registering or removing a passkey also ends the admin's other sessions; the restriction is per admin, so a parked session opened with phished TOTP would otherwise be unlocked by the real admin's registration. Removing the last passkey is refused where one is required. Owner actions use `AdminAccountRepository`'s transaction, lock order, actor re-check, quota and audit. Both refuse the acting owner as target ("use Account security"), so no response has to end its own session. Responses are the `#account-security` fragment for HTMX and the full page otherwise.

**D16 — `ponytail:` limits accepted.** No cap on passkeys per admin, no pagination of sessions: both are bounded by a handful of people. Consumed challenge rows are kept, as `docs/05` defines the sweep.

## Standards conformance

- **Pattern Registry (`docs/11`)**: admin route → repository-owned transaction → `AdminAuditLogger` on the same connection; Pebble fragment + full page; behaviour only in vendored `admin.js`. No new pattern, so no registry amendment.
- **`docs/11` § 3.6**: built from frame 14 and its measurement annex, existing `admin.css` classes (`two-col`, `cardlet`, `tbl`, `btn`), icons vendored in `icons.peb`.
- **Version currency**: D5, dated; row in `docs/09`.
- **`docs/12`**: single complete slice (backend + admin); mobile not applicable.

## Risks / Trade-offs

- [Production origin missing or wrong at go-live locks every admin out of the panel] → fail closed on purpose; ERROR log at startup, `docs/10` checklist line; the public API is unaffected and setting the variable fixes it.
- [The last owner loses every passkey] → documented SQL recovery; the page advises registering a second passkey while only one exists.
- [The first passkey in production is registered from a password + TOTP session] → unavoidable bootstrap step, same trust as the enrollment link; audited with IP and agent.
- [Staging shares its host with the public API] → the RP ID is the API's staging host; nothing else on it serves HTML.
- [STG-27 (IP allowlist) edits the same auth files] → merge order agreed through the hub; the changes are additive.

## Migration Plan

No schema change. Deploy adds one environment variable. Existing admins keep password + TOTP on staging until they register a passkey. Rollback to the previous image returns every account to password + TOTP, since the old code ignores the credentials table. In production the order is: set `ADMIN_WEBAUTHN_ORIGIN`, deploy, the first owner signs in and registers two passkeys, then creates other admins.

## Open Questions

None.
