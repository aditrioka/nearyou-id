/*
 * NearYouID admin panel behaviour. Vendored and served same-origin so the
 * panel runs under CSP script-src 'self' with no inline scripts
 * (admin-security-headers-and-login-throttle design D3). Loaded deferred by
 * layout.peb on every admin page; each hook is a no-op where its markup is
 * absent. Pinned in htmx.min.js.SHA256SUMS: re-pin after every edit.
 */
(function () {
    'use strict';

    // CSRF: copy the session's csrf-token meta into X-CSRF-Token on every
    // HTMX request (admin-login "Authenticated layout includes CSRF meta tag
    // and HTMX configRequest hook"). The meta renders only on authenticated
    // pages, so the login page registers no listener. Read at request time so
    // a per-login rotation propagates without a page reload.
    if (document.querySelector('meta[name="csrf-token"]')) {
        document.addEventListener('htmx:configRequest', function (evt) {
            var meta = document.querySelector('meta[name="csrf-token"]');
            if (meta) {
                evt.detail.headers['X-CSRF-Token'] = meta.content;
            }
        });
    }

    // Login: password visibility toggle (design.md D3 of admin-mockup-parity).
    // Without JS the button is inert and the input stays masked (safe default).
    var btn = document.getElementById('pw-toggle');
    var input = document.getElementById('password');
    if (btn && input) {
        var eyeOn = btn.querySelector('[data-icon="visibility"]');
        var eyeOff = btn.querySelector('[data-icon="visibility_off"]');
        btn.addEventListener('click', function () {
            var show = input.type === 'password';
            input.type = show ? 'text' : 'password';
            eyeOn.style.display = show ? 'none' : '';
            eyeOff.parentElement.hidden = !show;
            btn.setAttribute('aria-pressed', show ? 'true' : 'false');
            btn.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
        });
    }

    // Passkeys (admin-account-security, admin-login "The passkey step completes
    // the sign-in"): a data-passkey button runs the browser's WebAuthn prompt with
    // the options its form carries, puts the answer in the form's `credential`
    // field and submits. Delegated, so it survives HTMX swaps. The browser's own
    // JSON methods do all base64url work; one that lacks them gets a message.
    document.addEventListener('click', function (evt) {
        var button = evt.target.closest && evt.target.closest('[data-passkey]');
        if (!button) {
            return;
        }
        var form = button.form;
        var status = document.querySelector('[data-passkey-status]');
        var create = button.dataset.passkey === 'create';
        var api = window.PublicKeyCredential;
        var parse = api && (create ? api.parseCreationOptionsFromJSON : api.parseRequestOptionsFromJSON);
        if (!parse || !api.prototype.toJSON) {
            status.textContent = 'This browser does not support passkeys. Use a current Chrome, Edge, Firefox or Safari.';
            return;
        }
        button.disabled = true;
        Promise.resolve().then(function () {
            var options = { publicKey: parse.call(api, JSON.parse(form.dataset.options)) };
            return create ? navigator.credentials.create(options) : navigator.credentials.get(options);
        }).then(function (credential) {
            form.elements.credential.value = JSON.stringify(credential);
            form.requestSubmit();
        }).catch(function (err) {
            button.disabled = false;
            status.textContent = err.name === 'InvalidStateError'
                ? 'This device already has a passkey for your account.'
                : 'The passkey prompt was cancelled or failed. Try again.';
        });
    });

    // The sign-in page answers POST /admin/login: as a GET entry, Back and reload
    // neither resend the password nor return to a used challenge.
    if (document.querySelector('[data-passkey="get"]')) {
        window.history.replaceState(null, '', '/admin/login');
    }

    // Refused requests (admin-panel-scaffold "A refused or failed HTMX request shows
    // its reason in one live error area"): HTMX swaps no 4xx or 5xx answer, so the
    // reason goes into the layout's error area. Always as text: a body can repeat what
    // the admin typed, or come from a proxy.
    function refusalReason(xhr, readOnly) {
        var status = xhr.status;
        if (status === 0 || status >= 500) {
            return (status ? 'The server could not finish this request (' + status + ').' : 'The server could not be reached.') +
                (readOnly ? ' Reload the page and try again.' : ' Reload the page to see whether the change was made.');
        }
        var type = xhr.getResponseHeader('Content-Type') || '';
        var reason = '';
        if (type.indexOf('text/plain') === 0) {
            reason = xhr.responseText.trim();
        } else if (type.indexOf('text/html') === 0) {
            // An inert document: it runs no script and loads nothing.
            var line = new DOMParser().parseFromString(xhr.responseText, 'text/html').querySelector('.outcome-message');
            reason = line ? line.textContent.trim() : '';
        }
        if (reason) {
            return reason;
        }
        if (status === 403) {
            // One sentence for every bare 403: it must not tell a CSRF refusal from a role refusal.
            return 'The server refused this action (403). No change made. Reload the page and try again. ' +
                'If it still fails, your account may not be allowed to do it.';
        }
        return status === 413
            ? 'That is too much to send at once (413). No change made.'
            : 'The server refused this request (' + status + '). No change made.';
    }

    // One hook for the whole panel. It listens to the request itself, because HTMX fires
    // its error events on the form, which another answer may have replaced by then.
    var errorArea = document.querySelector('[data-request-error]');
    if (errorArea) {
        var errorText = errorArea.querySelector('span');
        document.addEventListener('htmx:beforeRequest', function (evt) {
            var xhr = evt.detail.xhr;
            var passkeyStatus = evt.target.querySelector('[data-passkey]') && document.querySelector('[data-passkey-status]');
            errorArea.hidden = true;
            errorText.textContent = '';
            document.querySelectorAll('.outcome-message').forEach(function (line) {
                line.remove();
            });
            function report() {
                if (xhr.status > 0 && xhr.status < 400) {
                    return;
                }
                var reason = refusalReason(xhr, evt.detail.requestConfig.verb === 'get');
                if (passkeyStatus) {
                    // Its button stays disabled and its challenge is used up.
                    passkeyStatus.textContent = '';
                    if (reason.indexOf('Reload the page') === -1) {
                        reason += ' Reload the page and start again.';
                    }
                }
                errorText.textContent = reason;
                errorArea.hidden = false;
            }
            xhr.addEventListener('load', report);
            xhr.addEventListener('error', report);
        });
    }

    // Expired session: the gate's 302 is followed, so HTMX would put a whole page into
    // the form's target: the sign-in page, the dashboard (when the session is valid
    // again by then) or the security page (when a passkey is missing). Open it in the
    // window instead.
    document.addEventListener('htmx:beforeSwap', function (evt) {
        var path = evt.detail.pathInfo.responsePath;
        if (['/admin/login', '/admin/', '/admin/security'].indexOf(path) !== -1) {
            evt.preventDefault();
            window.location.assign(path);
        }
    });

    // Back/forward cache: a page restored from it never reaches the server, so
    // an admin page kept from before logout or a server-side revocation could
    // reappear. Reload every restored page; the session gate then answers it
    // (or 302s to login). Backstop for browsers that keep no-store pages in
    // that cache (admin-panel-scaffold "Authenticated admin responses are
    // never stored by the browser", #660).
    window.addEventListener('pageshow', function (evt) {
        if (evt.persisted) {
            window.location.reload();
        }
    });

    // Wordlist editor: client-side entry filter (graceful: the list renders
    // fully without JS). Delegated from document so it survives HTMX swaps of
    // #wl-content without re-binding.
    document.addEventListener('input', function (evt) {
        var filter = evt.target;
        if (!filter.matches || !filter.matches('#wl-content .wl-filter')) {
            return;
        }
        var q = filter.value.toLowerCase();
        document.querySelectorAll('#wl-content .wl-entry').forEach(function (li) {
            li.style.display = li.textContent.toLowerCase().indexOf(q) === -1 ? 'none' : '';
        });
    });
})();
