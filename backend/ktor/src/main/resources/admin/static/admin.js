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

    // HTMX swaps no error answer, so a failed finishing post would leave the
    // confirm button disabled and silent.
    ['htmx:responseError', 'htmx:sendError'].forEach(function (name) {
        document.addEventListener(name, function (evt) {
            var status = document.querySelector('[data-passkey-status]');
            if (status && evt.target.querySelector('[data-passkey]')) {
                status.textContent = 'The passkey could not be registered. Reload the page and start again.';
            }
        });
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
