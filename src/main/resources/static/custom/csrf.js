/*
 * CSRF protection helper, loaded on every page by fragments/header.html.
 * Spring Security (WebSecurityConfigurer) puts a token in the XSRF-TOKEN cookie and refuses POST/PUT/DELETE requests
 * that do not send it back. AngularJS $http sends it on its own (X-XSRF-TOKEN header); this script covers the rest:
 *   - fetch() and jQuery ajax calls to this site get the X-XSRF-TOKEN header;
 *   - HTML forms that post to this site get a hidden _csrf field when submitted.
 */
(function () {
    'use strict';

    function token() {
        var m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/);
        return m ? decodeURIComponent(m[1]) : null;
    }
    function sameOrigin(url) {
        try { return new URL(url, location.href).origin === location.origin; } catch (e) { return false; }
    }
    function unsafe(method) { return !/^(GET|HEAD|OPTIONS|TRACE)$/i.test(method || 'GET'); }

    // fetch()
    if (window.fetch) {
        var origFetch = window.fetch;
        window.fetch = function (input, init) {
            init = init || {};
            var url = typeof input === 'string' ? input : (input && input.url);
            var method = init.method || (input && input.method) || 'GET';
            var t = token();
            if (t && unsafe(method) && sameOrigin(url)) {
                var h = new Headers(init.headers || (input && input.headers) || {});
                if (!h.has('X-XSRF-TOKEN')) h.set('X-XSRF-TOKEN', t);
                init.headers = h;
            }
            return origFetch.call(this, input, init);
        };
    }

    // plain XMLHttpRequest (also used by jQuery)
    var X = XMLHttpRequest.prototype, origOpen = X.open, origSend = X.send, origSet = X.setRequestHeader;
    X.open = function (method, url) {
        this.__csrf = unsafe(method) && sameOrigin(url);
        this.__csrfSet = false;
        return origOpen.apply(this, arguments);
    };
    X.setRequestHeader = function (name) {
        if (String(name).toLowerCase() === 'x-xsrf-token') this.__csrfSet = true; // AngularJS sets it itself
        return origSet.apply(this, arguments);
    };
    X.send = function () {
        var t = token();
        if (this.__csrf && !this.__csrfSet && t) origSet.call(this, 'X-XSRF-TOKEN', t);
        return origSend.apply(this, arguments);
    };

    // HTML forms: a normal submit fires the submit event; form.submit() from scripts does not, so patch it too
    var origSubmit = HTMLFormElement.prototype.submit;
    HTMLFormElement.prototype.submit = function () { addField(this); return origSubmit.apply(this, arguments); };
    document.addEventListener('submit', function (e) { addField(e.target); }, true);

    function addField(form) {
        if (!form || form.tagName !== 'FORM' || !unsafe(form.method)) return;
        if (!sameOrigin(form.getAttribute('action') || location.href)) return;
        var t = token();
        if (!t) return;
        var input = form.querySelector('input[name="_csrf"]');
        if (!input) {
            input = document.createElement('input');
            input.type = 'hidden';
            input.name = '_csrf';
            form.appendChild(input);
        }
        if (!input.value) input.value = t;
    }
})();
