## ADDED Requirements

### Requirement: A refused or failed HTMX request shows its reason in one live error area

On authenticated pages the shared layout SHALL render exactly one error area at the start of `<main>`: a container with `role="alert"` that is present in every full page response, holding a banner that is hidden while there is no message. Pages without a session SHALL NOT render it.

`admin.js` SHALL write the reason of every HTMX request that is answered with a `4xx` or `5xx` status, or not answered at all, into this area and make it visible. This SHALL be the panel's only mechanism for that case: HTMX SHALL NOT be configured to swap error answers, and no surface SHALL add an error handler of its own. It SHALL also work when another answer has removed the form from the page while its request was running.

The reason SHALL be chosen as follows:
- a `4xx` answer with a `text/plain` body: the body;
- a `4xx` answer with a `text/html` body: the text of its first `.outcome-message` element;
- a `4xx` answer without such a reason (empty, JSON, or an HTML page without that element): a fixed sentence for its status;
- a `5xx` answer, or no answer: a fixed sentence that asks the admin to reload the page to see whether the change was made, or, for a `GET` request, to reload the page and try again. The body SHALL NOT be shown.

The reason SHALL be written as text only (`textContent`), never as HTML. Every `403` with an empty body SHALL show the same sentence, whether the CSRF gate, a role gate or a missing session caused it.

When an HTMX request starts, the area SHALL be cleared and the outcome messages of earlier actions SHALL be removed from the page. The area SHALL stay in view while the page is scrolled. The refused form and its typed values SHALL stay as they are. When the refused form is a passkey form, the message SHALL tell the admin to reload the page, because its button and its challenge cannot be used again.

Status codes, response bodies, the session and CSRF gates, the content security policy and the behaviour of the forms without JavaScript are not changed by this requirement.

#### Scenario: Plain-text refusal

- **GIVEN** a signed-in owner on the reserved-usernames page
- **WHEN** the add form is sent through HTMX with an invalid username
- **THEN** the response SHALL be `400` with content type `text/plain`
- **AND** the error area SHALL show the body of the response
- **AND** the form SHALL still hold the typed values

#### Scenario: Fragment refusal

- **GIVEN** a signed-in owner on the feature-flags page
- **WHEN** a flag form is sent through HTMX with an invalid value
- **THEN** the response SHALL be `400` with content type `text/html` and exactly one `.outcome-message` element
- **AND** the error area SHALL show the text of that element, and the flags table SHALL stay as it was

#### Scenario: HTML characters in the input stay text

- **GIVEN** a signed-in owner in the wordlist editor
- **WHEN** a list with an over-long entry that starts with `<img src=x onerror=a()>` is published through HTMX
- **THEN** the response SHALL be `400` and SHALL contain the echoed start of the entry in escaped form only
- **AND** when a refusal with a complete `img` or `script` tag arrives, in a `text/plain` body or in an `.outcome-message` element, the error area SHALL show it as text, SHALL contain no element made from it, and no script SHALL run

#### Scenario: Empty 403

- **GIVEN** a signed-in admin
- **WHEN** an HTMX request without a valid CSRF token is sent, and separately an HTMX request that the admin's role does not allow
- **THEN** both responses SHALL be `403` with an empty body, as before
- **AND** the error area SHALL show the same sentence for both, which names neither the token nor the role as the cause

#### Scenario: Server error or no answer

- **WHEN** an HTMX form post is answered with a `5xx`, or the server cannot be reached
- **THEN** the error area SHALL ask the admin to reload the page to see whether the change was made
- **AND** for a filter or pager link (`GET`) it SHALL ask to reload the page and try again, without speaking of a change
- **AND** the area SHALL NOT say that no change was made, and SHALL NOT show the response body

#### Scenario: The next request clears the area

- **GIVEN** an error area that shows a reason
- **WHEN** the admin corrects the form and sends it again
- **THEN** the area SHALL be empty and hidden once the request starts, and SHALL stay so when the request succeeds

#### Scenario: An old outcome line does not stand next to a refusal

- **GIVEN** a page that shows the outcome message of an earlier action
- **WHEN** the next HTMX request is refused
- **THEN** the earlier outcome message SHALL be gone and the error area SHALL show the new reason

#### Scenario: The form left the page before its answer came

- **GIVEN** a row form whose request is still running
- **WHEN** the answer of another request replaces the table, and the first request is then refused
- **THEN** the error area SHALL show the reason of the refusal
- **AND** the outcome message of the other request SHALL still be there

#### Scenario: The reason is visible from a row far down the page

- **GIVEN** a table that is longer than the window, scrolled to a row near its end
- **WHEN** the form in that row is refused
- **THEN** the error area SHALL be inside the visible part of the window without scrolling

#### Scenario: Refused passkey registration

- **GIVEN** an admin who has answered the browser's passkey prompt on the account-security page
- **WHEN** the finishing request is refused
- **THEN** the error area SHALL show the reason and SHALL tell the admin to reload the page

#### Scenario: Only signed-in pages have the area

- **WHEN** `GET /admin/` is served to a signed-in admin and `GET /admin/login` to a visitor
- **THEN** the first page SHALL contain exactly one `role="alert"` error area, hidden and without text
- **AND** the login page SHALL contain none

#### Scenario: The script writes text only

- **WHEN** the source of `admin.js` is scanned
- **THEN** it SHALL have exactly one hook that writes into the error area, and no `htmx:responseError` or `htmx:sendError` handler
- **AND** it SHALL contain no `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `createContextualFragment`, `importNode`, `adoptNode`, `document.write` or `htmx.swap`
- **AND** the layout's `htmx-config` SHALL contain no `responseHandling` entry

### Requirement: An expired session opens the sign-in page in the window

When the final address of an HTMX answer is `/admin/login`, `admin.js` SHALL NOT let HTMX swap that answer into the page and SHALL send the whole window there. The same SHALL hold for the two other whole pages at which a request can end after a redirect of the session gate: `/admin/` (the session is valid again when the sign-in page is asked for) and `/admin/security` (a passkey is missing). This is page behaviour only: the session gate SHALL keep answering `302` to `/admin/login`, and the session, cookie and CSRF rules SHALL stay as they are.

#### Scenario: A form is sent after the session ended

- **GIVEN** a page of the panel whose session has ended in the meantime
- **WHEN** a form on it is sent through HTMX
- **THEN** the gate SHALL answer `302` to `/admin/login`, as before
- **AND** the window SHALL show the sign-in page at `/admin/login`, and the sign-in form SHALL NOT appear inside the earlier page

#### Scenario: The session is valid again before the sign-in page is asked for

- **GIVEN** a form post that the gate answered with `302` to `/admin/login` because of a short database failure
- **WHEN** the browser follows it and the sign-in page answers `302` to `/admin/`, because the session is still valid
- **THEN** the window SHALL show the dashboard, and the dashboard SHALL NOT appear inside the earlier page

#### Scenario: The script checks the final address

- **WHEN** the source of `admin.js` is scanned
- **THEN** it SHALL have exactly one `htmx:beforeSwap` hook, which compares the final address with these three fixed addresses, cancels the swap and sends the window there

### Requirement: Outcome messages show a refusal in the neutral style

Every in-page outcome message of the admin panel SHALL be rendered by one shared template, as an element with the class `outcome-message` and `role="status"`. The template SHALL add the class `muted` (neutral style) when the message says that nothing was changed or that the action failed, that is, when it contains "No change", "Nothing was" or "failed", or when the including surface marks its messages as refusals. All other messages SHALL keep the success style.

A message that reports a refusal or a failure SHALL either contain one of these phrases or be marked by its surface. It SHALL say that nothing was changed only when that is certain; a failed publish to Remote Config SHALL ask the admin to reload instead.

#### Scenario: Refusals are neutral

- **WHEN** a feature flag is set to the value it already has, and separately a chat message that is already redacted is redacted again
- **THEN** each response SHALL be `200` and its outcome message SHALL carry the classes `outcome-message muted`

#### Scenario: Successes stay green

- **WHEN** a feature flag is changed, and separately a chat message is redacted
- **THEN** the outcome message SHALL carry the class `outcome-message` without `muted`

#### Scenario: Failures and marked surfaces are neutral

- **WHEN** a referral grant is recorded but rejected by RevenueCat, separately a flag publish fails, and separately the profile page of an unknown user id is requested
- **THEN** each outcome message SHALL carry the classes `outcome-message muted`
- **AND** the message of the failed publish SHALL NOT say that no change was made

#### Scenario: One template renders the line

- **WHEN** the admin templates are scanned
- **THEN** only the shared template SHALL contain an element with the class `outcome-message`
