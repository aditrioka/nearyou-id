## Context

The panel is server-rendered Pebble with htmx 2.0.4. htmx swaps `2xx` and `3xx` answers and ignores the body of `4xx` and `5xx` answers; it only fires `htmx:responseError` on the element that sent the request, or `htmx:sendError` when no answer came. Panel scripts live in `admin.js`, because the content security policy allows no inline script. `admin.js` already has one hook of this kind, for a failed passkey registration only.

### Every refused answer an htmx request can get today

| Status | Body | Where |
|---|---|---|
| 400 | `text/plain`, one sentence | 39 answers: account security (2), admin accounts (8), chat redaction (2), CSAM log (4), data exports (2), deletion requests (2), privacy flips (2), referral grants (2), rejected identifiers (2), report resolution (4), reserved usernames (4), subscription grace (2), username oversight (3) |
| 400 | page fragment with an `.outcome-message` line | feature flags (unknown parameter; invalid value or reason), wordlist publish (invalid; one message repeats the typed entry), account security (invalid passkey name, 2), user suspend and unban (invalid id) |
| 403 | page fragment | user unban: a permanent ban needs owner or admin, a CSAM-origin ban needs owner |
| 403 | empty | CSRF gate, role gates, missing principal |
| 403 | `text/plain` | IP allowlist |
| 404 | `text/plain` | chat redaction: no matching message |
| 404 | empty | unknown wordlist, unknown path |
| 400, 413, 500 | JSON envelope | malformed request, body over the size limit, unexpected error |
| any | the proxy's own page or text | the proxy in front of the server |

Not in the list, because they never reach an htmx request as an error: appeal review (3) and moderation-queue flagging (3) are plain forms, as are warn, ban, shadow-ban and un-shadow-ban on the user profile (their malformed id answers a `400` page), the profile and chat-redaction pages with a malformed id are plain page views, `429` exists only on the sign-in and enrollment forms, and used-up quotas answer `200` with a message. There is no `409` or `422`. An expired session answers `302` to the login page, which the browser follows, so htmx sees a `200` (see D6).

## Goals / Non-Goals

**Goals:** every refused or failed htmx request says why on the page, with one mechanism, safely, and audibly for screen readers. A refusal never looks like a success.

**Non-Goals:** changing any status code, gate or validation rule; the plain forms.

## Decisions

### D1. One listener and one error area, no swapping of error answers

`layout.peb` renders one error area at the top of `<main>` on signed-in pages. `admin.js` has one hook, on `htmx:beforeRequest`: it clears the area and then listens to the `load` and `error` events of that request (`evt.detail.xhr`). If the answer is a `4xx` or `5xx`, or there is none, the reason goes into the area. New surfaces get it for free.

The hook does not use htmx's own `htmx:responseError` and `htmx:sendError`. htmx fires those on the element that sent the request. When the answer of another request has replaced that element in the meantime, for example a table with its row forms, the event no longer reaches the document and the refusal is silent again. The request object has no such problem. A request that the browser aborts, because the admin leaves the page, fires neither event and shows nothing.

Alternatives:
- **Let htmx swap `4xx` answers** (`responseHandling` in `htmx-config`) and return a fragment from every route. Rejected: a swap throws away what the admin typed, such as staged wordlist entries or a reason. It would also put answers we did not write, such as a proxy page, into the page as HTML. And 39 answers would need a new body.
- **Swap only the plain-text answers into an error area** (`hx-target-error` or an `htmx:beforeSwap` hook). Rejected: the swap still parses the body as HTML, and a plain-text body must never be read as HTML.
- **A message next to each form.** Rejected: about 30 forms, several of them inside table rows, would each need an error slot, and a forgotten one is silent again.

### D2. How the reason is read

- Status `4xx` with `text/plain`: the body.
- Status `4xx` with `text/html`: the text of the first `.outcome-message` element. The body is parsed with `DOMParser`, which runs no script and loads nothing, and only that element's `textContent` is used.
- Anything else, and anything empty: a fixed sentence by status.

The result is written with `textContent` only. So HTML characters in a message show as characters, whatever the content type says.

Fixed sentences:

| Case | Sentence |
|---|---|
| 403 | The server refused this action (403). No change made. Reload the page and try again. If it still fails, your account may not be allowed to do it. |
| 413 | That is too much to send at once (413). No change made. |
| other 4xx | The server refused this request (`<status>`). No change made. |
| 5xx | The server could not finish this request (`<status>`). Reload the page to see whether the change was made. |
| no answer | The server could not be reached. Reload the page to see whether the change was made. |
| 5xx or no answer to a `GET` (filter, pager) | The same first sentence, then: Reload the page and try again. |

A CSRF refusal, a missing role and a missing session principal get the same `403` sentence. The status code is all the browser gets today, and the page adds nothing to it. "No change made" is true for every answer that gets a fixed `4xx` sentence, because all of them are sent before the write. The one `4xx` that can follow a write is the chat-redaction `404` when the message disappears right after its redaction. It has a text of its own, which does not say "no change", and the listener adds nothing to it.

For a `5xx` the body is not read at all. A plain-text `4xx` of the proxy, such as a short error code, is shown like any other plain text.

### D3. Behaviour of the area

- The wrapper has `role="alert"` and is in the page from the start, because screen readers announce changes inside an existing live region more reliably than a region that is added later. The visible banner inside it is hidden until there is a message.
- It is `position: sticky` at the top, so it is visible when the form is far down a table. It sits below the navigation drawer.
- The next htmx request clears it. So the same reason twice in a row is announced twice.
- The start of a request also removes the outcome lines of earlier actions, so an old green line does not stand next to a refusal. This happens at the start and not when a refusal arrives: a refusal must not remove the result of another request that has succeeded in between. The one-time enrollment link is a different element and is not touched.
- Without JavaScript the area stays hidden and the forms work as before.

### D4. The passkey hook joins the listener

A failed passkey registration can only be repeated after a reload, because its button is disabled and its challenge is used. The separate hook goes away; for a passkey form the common hook adds "Reload the page and start again." to the reason, unless the reason already asks for a reload. It also clears the line that says the browser is asking for a fingerprint.

### D5. Neutral style by one rule, in one template

`outcome-message.peb` renders the message line for all surfaces, with `role="status"`. It is neutral when the text contains "No change", "Nothing was" or "failed", or when the including template says that its messages are always refusals (user moderation result, user profile, CSAM metadata).

The rule reads the text on purpose: account management already works like that, the panel's texts already follow it, and a text that says "no change" can then never be green. The alternative, a flag on each of about 60 outcomes in 16 routes, is more code and can disagree with its text. The texts that lack the sentence get it: the unknown feature-flag parameter and every invalid flag value (one place in the route), the missing wordlist reason, wordlist writes unavailable, "No matching report.", "No matching queue item." and a bulk upload of reserved usernames that adds nothing.

"failed" covers the messages of an action that was started and then broke off: a data-export re-run that ends as failed, a referral grant whose dispatch failed, and a failed publish of a flag or a wordlist. For these "No change made" would be wrong and green would be wrong too. The text of the failed dispatch now says "failed" and asks to check RevenueCat, instead of saying that Premium did not activate, which is not certain when the connection broke. A dispatch that is skipped because RevenueCat is not configured stays green: the grant is recorded and nothing failed.

"Publish failed. No change made." promised too much: when the connection to Remote Config breaks after the write was sent, the value may have changed. The text becomes "Publish failed. Reload the page to see whether the change was made."

### D6. An expired session opens the sign-in page in the window

The gate answers `302` to `/admin/login`. The browser follows it, htmx sees a `200` and puts the whole sign-in page into the target of the form. That is the same kind of confusing answer that this change removes, and the fix is one small hook in the same file (found while working on this change): on `htmx:beforeSwap`, when the final address is `/admin/login` or one of the two below, cancel the swap and send the window there.

The gate can also lead to two other whole pages: to `/admin/`, when a short database failure caused the redirect and the session is valid again by the time the sign-in page is asked for, and to `/admin/security`, when a passkey is missing. The hook treats them the same way. No htmx request of the panel uses one of the three as its own address.

The final address decides, not the body: `pathInfo.responsePath` is the path and query of `xhr.responseURL`, which the browser sets and the body cannot change. The gate, its `302` and the CSRF handling are not touched. What was typed into the form is lost, as it is today; a form cannot be finished without a session.

Alternative: answer htmx requests with `HX-Redirect` in the gate. Not chosen, because it changes the gate for a problem of the page.

## Standards conformance

- **docs/11 § 3.6 (admin panel UI):** Pebble templates, htmx, vendored CSS and script, no inline script or style. The banner is the board's `.banner.err` with its `error` glyph (frame 1), the neutral line is the existing `.outcome-message.muted`.
- **Pattern Registry:** there is no registered pattern for refused admin requests today. This change adds one to § 3.6 and removes the only competing hook.
- **docs/11 § 3 (backend layering):** no new service, repository or route.
- **CSP and secrets:** unchanged.

## Cross-layer scope

Admin panel only. No API contract, no mobile surface, no read path. Nothing is deferred.

## Risks / Trade-offs

- [There is no JavaScript test runner in the repo or in CI] → A source test pins the parts that must not change (the live region, the one hook, `textContent` only, no HTML sink), route tests pin what the listener relies on (content type, the `.outcome-message` element, escaping), and a real browser check covers the behaviour before merge. A test runner for one listener is not worth a new dependency.
- [The neutral rule depends on wording] → It is one place, documented in § 3.6 and in the template, and route tests cover it. A new refusal text without the sentence would be green, as today.
- [A text rule can catch a success message that contains "failed"] → No current success message does, and the texts are constants. The only typed text in them is the wordlist entry in a refusal.
- [A deploy between page load and request] → `admin.js` and `layout.peb` ship in one image, and asset URLs carry a content hash. An old page keeps its old script and behaves as today.

## Migration Plan

Ships with the normal deploy. Rollback is a revert. No data, flag or secret is involved.

## Open Questions

None.
