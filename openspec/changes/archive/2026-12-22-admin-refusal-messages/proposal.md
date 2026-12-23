## Why

When the admin panel refuses a form, often nothing happens on the screen (#709). The server answers with a status such as `400` and a short reason, but htmx does not put a `4xx` answer into the page. The admin presses the button, sees no change, and cannot tell whether the action was done, refused or lost. This affects every htmx form of the panel: 39 plain-text `400` answers, nine answers that carry a page fragment, and the empty `403` and `404` answers. The full list is in `design.md`.

A second problem is the opposite: a refusal that does reach the page ("... No change made.") is shown in the green success style on most surfaces. Only admin account management and account security use a neutral style.

## What Changes

- **One place for refused requests.** The panel layout gets one error area at the top of the page. One listener in `admin.js` writes the reason of any refused or failed htmx request there. No route, status code or response body changes for this.
- **The reason is always written as text**, never as HTML. An answer without a readable reason (empty, JSON, or an HTML page from the proxy in front of us) gets a fixed sentence chosen by its status code. All empty `403` answers share one sentence, so the page does not say more than the status does today.
- **The form keeps what the admin typed**, because nothing on the page is replaced.
- **Screen readers hear it.** The error area is a live region that is in the page from the start.
- **Refusals look neutral on every surface.** One shared template line renders all outcome messages. A message that says nothing was changed, or that something failed, gets the neutral style. Everything else keeps the success style. The few refusal texts that did not say so now end with "No change made."
- **One wrong promise is corrected.** "Publish failed. No change made." (feature flags, wordlists) can be untrue when the connection breaks during the publish. It now asks the admin to reload and look.
- **An expired session opens the sign-in page in the window.** Until now htmx put the whole sign-in page inside the form's target. The same goes for the two other pages a redirect of the gate can end at, the dashboard and the security page. Page behaviour only; the session gate answers as before.
- **Unchanged:** the forms without JavaScript, the session and CSRF gates, the content security policy, and the login page.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `admin-panel-scaffold`, ADDED: "A refused or failed HTMX request shows its reason in one live error area", "An expired session opens the sign-in page in the window" and "Outcome messages show a refusal in the neutral style".
- `admin-chat-message-redaction`, MODIFIED: "Dual-mode HTMX / no-JS response". The spec said that a message that no longer exists is reported inside the page. The shipped code has always answered `404` with a text. The spec now says so, because the new error area makes that text visible.

## Impact

- **Admin panel**: `admin/static/admin.js` and `admin.css` (with their pins in `htmx.min.js.SHA256SUMS`), `layout.peb`, a new `outcome-message.peb`, and the 19 templates that rendered the message line themselves.
- **Admin routes**: only texts (`AdminFeatureFlagsRoute`, `AdminWordlistEditorRoute`, `AdminReportResolutionRoute`, `AdminReferralGrantsRoute`, `AdminReservedUsernamesRoute`, `WordlistEditorService`) and two model flags that are no longer needed (`AdminAccountsRoute`, `AccountSecurityRoute`).
- **API, mobile, schema, secrets, configuration**: none. No migration.
- **Docs**: `docs/11` § 3.6 gets the pattern, so a new surface uses it instead of adding its own.
- Closes #709.
