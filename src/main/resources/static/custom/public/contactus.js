/* Contact form: checks fields in the browser, then posts JSON to /public/api/contact (ContactApi.java checks again). */
(function () {
    'use strict';
    var EMAIL = /^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*@[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\.[A-Za-z]{2,24}$/;
    var CC = /^\+[1-9][0-9]{0,3}$/;

    function $(id) { return document.getElementById(id); }
    var form = $('ct-form'), status = $('ct-status'), send = $('ct-send');
    var f = { name: $('ct-name'), email: $('ct-email'), cc: $('ct-cc'), phone: $('ct-phone'),
              subject: $('ct-subject'), message: $('ct-message'), captcha: $('ct-captcha'), website: $('ct-website') };

    function newCaptcha() {
        $('ct-capimg').src = '/public/api/contact/captcha?t=' + Date.now();
        f.captcha.value = '';
    }
    function digits(s) { return s.replace(/[\s().-]/g, ''); }

    function setErr(field, msg) {
        var box = form.querySelector('.ct-f[data-f="' + field + '"]');
        if (!box) return;
        box.classList.toggle('bad', !!msg);
        box.querySelector('.ct-err').textContent = msg || '';
        box.querySelectorAll('input,textarea').forEach(function (el) {
            if (el.id !== 'ct-website') el.setAttribute('aria-invalid', msg ? 'true' : 'false');
        });
    }

    function check(field) {
        var v, msg = '';
        switch (field) {
            case 'name': if (f.name.value.trim().length < 2) msg = 'Please enter your name.'; break;
            case 'email':
                v = f.email.value.trim();
                if (!v) msg = 'Please enter your email address.';
                else if (!EMAIL.test(v) || v.indexOf('..') >= 0) msg = 'Please enter a valid email address, like name@example.com.';
                break;
            case 'phone':
                var cc = f.cc.value.replace(/\s/g, ''); v = digits(f.phone.value.trim());
                if (!CC.test(cc)) msg = 'Country code should look like +91.';
                else if (!v) msg = 'Please enter your phone number.';
                else if (cc === '+91' ? !/^[6-9][0-9]{9}$/.test(v) : !/^[0-9]{6,14}$/.test(v))
                    msg = cc === '+91' ? 'Please enter a 10-digit Indian mobile number.' : 'Please enter a phone number of 6 to 14 digits.';
                break;
            case 'subject': if (f.subject.value.trim().length < 3) msg = 'Please add a subject.'; break;
            case 'message': if (f.message.value.trim().length < 10) msg = 'Please write a little more (at least 10 characters).'; break;
            case 'captcha': if (f.captcha.value.trim().length !== 6) msg = 'Please type the 6-character code.'; break;
        }
        setErr(field, msg);
        return !msg;
    }
    var FIELDS = ['name', 'email', 'phone', 'subject', 'message', 'captcha'];

    // check a field when the visitor leaves it, and clear its error as soon as it is fixed
    FIELDS.forEach(function (name) {
        var els = name === 'phone' ? [f.cc, f.phone] : [f[name]];
        els.forEach(function (el) {
            el.addEventListener('blur', function () { if (el.value.trim()) check(name); });
            el.addEventListener('input', function () {
                if (el.closest('.ct-f').classList.contains('bad')) check(name);
            });
        });
    });

    f.cc.addEventListener('input', function () {
        f.phone.placeholder = f.cc.value.replace(/\s/g, '') === '+91' ? '10-digit mobile number' : 'Phone number';
    });
    f.cc.addEventListener('blur', function () {
        var v = f.cc.value.replace(/[^\d+]/g, '');
        if (v && v.charAt(0) !== '+') v = '+' + v;
        f.cc.value = v;
    });

    var topics = $('ct-topics');
    topics.addEventListener('click', function (e) {
        var b = e.target.closest('button');
        if (!b) return;
        topics.querySelectorAll('button').forEach(function (x) { x.classList.toggle('on', x === b); });
        f.subject.value = b.textContent === 'Something else' ? '' : b.textContent;
        f.subject.focus();
        if (f.subject.value) check('subject');
    });
    f.subject.addEventListener('input', function () {
        topics.querySelectorAll('button').forEach(function (x) { x.classList.toggle('on', x.textContent === f.subject.value); });
    });

    f.message.addEventListener('input', function () { $('ct-count').textContent = f.message.value.length + ' / 5000'; });
    $('ct-capnew').addEventListener('click', function () { newCaptcha(); f.captcha.focus(); });

    function showStatus(kind, text) {
        status.className = 'ct-status show ' + kind;
        status.textContent = text;
    }

    form.addEventListener('submit', function (e) {
        e.preventDefault();
        var ok = true, first = null;
        FIELDS.forEach(function (n) {
            if (!check(n)) { ok = false; if (!first) first = n === 'phone' ? f.phone : f[n]; }
        });
        if (!ok) { status.className = 'ct-status'; first.focus(); return; }

        send.disabled = true;
        send.innerHTML = '<i class="fa fa-spinner fa-spin" aria-hidden="true"></i> Sending';
        var body = {
            name: f.name.value, email: f.email.value.trim(), countryCode: f.cc.value, phone: f.phone.value,
            subject: f.subject.value, message: f.message.value, captcha: f.captcha.value, website: f.website.value
        };
        fetch('/public/api/contact', {
            method: 'POST', credentials: 'same-origin',
            headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body)
        }).then(function (r) {
            return r.json().catch(function () { return { ok: false, message: 'Sorry, something went wrong. Please try again.' }; });
        }).then(function (res) {
            if (res.ok) {
                $('ct-done-text').textContent = res.message;
                $('ct-formwrap').hidden = true;
                $('ct-done').hidden = false;
                return;
            }
            var errs = res.errors || {};
            Object.keys(errs).forEach(function (k) { setErr(k, errs[k]); });
            showStatus('no', res.message || 'Please check the highlighted fields.');
            if (errs.captcha) newCaptcha();
            var bad = form.querySelector('.ct-f.bad input, .ct-f.bad textarea');
            if (bad) bad.focus();
        }).catch(function () {
            showStatus('no', 'Could not reach the server. Please check your connection and try again.');
            newCaptcha();
        }).then(function () {
            send.disabled = false;
            send.innerHTML = '<i class="fa fa-paper-plane" aria-hidden="true"></i> Send message';
        });
    });

    $('ct-again').addEventListener('click', function () {
        form.reset();
        f.cc.value = '+91';
        topics.querySelectorAll('button').forEach(function (x) { x.classList.remove('on'); });
        $('ct-count').textContent = '0 / 5000';
        status.className = 'ct-status';
        FIELDS.forEach(function (n) { setErr(n, ''); });
        newCaptcha();
        $('ct-done').hidden = true;
        $('ct-formwrap').hidden = false;
        f.name.focus();
    });

    newCaptcha();
})();
