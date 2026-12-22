## 1. Tests first

- [x] 1.1 `AdminTemplateStyleTest`: the `admin.js` and layout source checks of "The script writes text only" (the hook finds the area that the layout renders, the old passkey hook is gone), and "One template renders the line".
- [x] 1.2 New `AdminRefusalMessagesTest`: the error area on signed-in and signed-out pages.
- [x] 1.3 `AdminRefusalMessagesTest`: one route test per body kind: plain text (reserved usernames), fragment (feature flags), fragment with HTML characters (wordlist publish), empty `403` for CSRF and for role, JSON (`413`), and the chat-redaction `404`.
- [x] 1.4 Neutral and success style: feature flags (no-op, success, failed publish), chat redaction, unknown user profile, rejected referral grant, failed data-export re-run. Adjust the exact-markup assertions of admin accounts for `role="status"`.

- [x] 1.5 Expired session: the gate still answers `302` to `/admin/login`; `admin.js` source check.

## 2. Error area

- [x] 2.1 `layout.peb`: the live error area at the start of `<main>` on signed-in pages.
- [x] 2.2 `admin.js`: the one hook with its clearing and the passkey sentence; remove the separate passkey hook.
- [x] 2.3 `admin.css`: sticky position, hidden state.
- [x] 2.4 `admin.js`: an answer that ends at `/admin/login` is not swapped; the window goes there (design D6).
- [x] 2.5 Re-pin `admin.js` and `admin.css` in `htmx.min.js.SHA256SUMS`.

## 3. Neutral refusals

- [x] 3.1 `outcome-message.peb`; include it from the 19 templates.
- [x] 3.2 Remove the `refused` and `applied` model flags of admin accounts and account security.
- [x] 3.3 Add "No change made." to the refusal texts that lack it (design D5), reword the failed publish and the undispatched referral grant, and mark the user moderation result, the user profile and the CSAM metadata.

## 4. Docs

- [x] 4.1 `docs/11` § 3.6: register the error area and the outcome-message template.

## 5. Verification

- [x] 5.1 Real browser against a local server, before and after, at 1280 px and at 390 px (the panel has no dark theme, so one theme is enough). Real answers: reserved usernames (plain text, a row far down the page, corrected and sent again, an old outcome line), chat redaction (plain text, already redacted), user unban as moderator (fragment 403), empty 403 for a broken CSRF token and for a missing role, 413, no connection, refused passkey registration, a form without JavaScript, a form sent after the session ended, a filter without a connection. Answers that the local server cannot give are fed to the browser by request interception: complete `img` and `script` tags in a plain-text body and in a fragment, a proxy page, a 502, a refusal whose form was replaced in the meantime, and a redirect that ends at the dashboard.
- [ ] 5.2 Full gate on fresh containers: `./gradlew --no-daemon ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, plus the static-asset pin check.
- [ ] 5.3 Implementation review; apply its findings.

## Preflight

**Human-required tasks:** none. No credential, no provisioning, no migration, no device. The merge needs the operator's yes, through the hub.

**Counterpart layers:** none missing. Admin panel only.

**Scenario to test map:**

| Scenario | Covered by |
|---|---|
| Plain-text refusal | 1.3 (answer), 5.1 (page) |
| Fragment refusal | 1.3 (answer), 5.1 (page) |
| HTML characters in the input stay text | 1.3 (answer), 5.1 (page) |
| Empty 403 | 1.3 (answer), 5.1 (page) |
| Server error or no answer | 5.1 |
| The next request clears the area; an old outcome line; the form left the page before its answer came; a row far down the page; refused passkey registration | 5.1 |
| Only signed-in pages have the area | 1.2 |
| The script writes text only | 1.1 |
| Refusals are neutral, successes stay green, a marked message | 1.4 |
| Not-found redaction (chat) | 1.3 |
| One template renders the line | 1.1 |
| A form is sent after the session ended | 1.5 (answer), 5.1 (page) |
| The session is valid again before the sign-in page is asked for | 5.1 |
| The script checks the final address | 1.5 |
