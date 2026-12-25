/*
 * /public/economy and /public/sectors: macro and sector summaries from the research workbook
 * (Economy and Sector sheets), served by /public/api/geteconomy and /public/api/getsectors.
 * Broker names are already anonymised on the server.
 */
(function () {
    'use strict';
    var $ = function (id) { return document.getElementById(id); };
    var MON = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return '&#' + c.charCodeAt(0) + ';'; }); }
    /** "19-Nov-26", "19-Nov-2026" or "2026-11-19" -> "19 Nov 2026" */
    function day(s) {
        if (!s) return '';
        var m = /^(\d{4})-(\d{2})-(\d{2})/.exec(s);
        if (m) return (+m[3]) + ' ' + MON[+m[2] - 1] + ' ' + m[1];
        m = /^(\d{1,2})-([A-Za-z]{3})-(\d{2,4})$/.exec(s);
        if (m) return (+m[1]) + ' ' + m[2] + ' ' + (m[3].length === 2 ? '20' + m[3] : m[3]);
        m = /^([A-Za-z]{3})-(\d{2})$/.exec(s);
        if (m) return m[1] + ' 20' + m[2];
        return s;
    }
    /** chip for a signal / view: Positive, Negative, Mixed, Cautiously ..., Improving, Weakening ... */
    function tone(v) {
        var s = String(v || '').toLowerCase();
        if (/^(improving|positive)/.test(s)) return 'pos';
        if (/^(weakening|negative)/.test(s)) return 'neg';
        if (/^cautiously positive/.test(s)) return 'pos';
        if (/^cautiously negative/.test(s)) return 'neg';
        if (/^(mixed|neutral)/.test(s)) return 'mix';
        return '';
    }
    function chip(v, cls) { return v ? '<span class="gd-chip ' + (cls || tone(v)) + '">' + esc(v) + '</span>' : ''; }
    /** text with the workbook's green / red / bold words: runs = [{t, s}] from the server, else the plain text */
    function rich(text, runs) {
        function lines(t) { return esc(t).replace(/\n/g, '<br>'); }
        if (!runs || !runs.length) return lines(text);
        return '<span class="tw-rich">' + runs.map(function (r) {
            return r.s ? '<span class="' + r.s.split('').join(' ') + '">' + lines(r.t) + '</span>' : lines(r.t);
        }).join('') + '</span>';
    }
    function details(list) {
        if (!list || !list.length) return '';
        return '<dl class="ec-det">' + list.map(function (d) {
            return '<dt>' + esc(d.label) + '</dt><dd>' + rich(d.text, d.textRuns) + '</dd>';
        }).join('') + '</dl>';
    }
    function seg(el, onPick) {
        el.addEventListener('click', function (e) {
            var b = e.target.closest('button'); if (!b) return;
            [].forEach.call(el.children, function (x) { x.classList.toggle('on', x === b); });
            onPick(b.getAttribute('data-v'));
        });
    }
    function fail(el, what) { el.innerHTML = '<p class="tw-muted">The ' + what + ' summary is not available right now.</p>'; }

    // ===================== Economy =====================
    /*
     * Languages: ?lang=mr in the address, else the reader's last choice. Fixed words come from i18n/<lang>.json (keyed by the
     * English), the research text from the server. The buttons appear once the server has a translation.
     */
    var LANGS = { en: 'English', mr: 'मराठी' };
    var words = {};
    function T(s) { return words[s] || s; }
    function savedLang() {
        var m = /[?&]lang=([a-z]{2})(&|$)/.exec(location.search), l = m && m[1];
        try { l = l || localStorage.getItem('tw-lang'); } catch (e) { /* storage is off */ }
        return LANGS.hasOwnProperty(l) ? l : 'en';
    }
    function economy() {
        var root = $('ec-root'), data = null, filter = '', wanted = savedLang();
        var fixed = [].map.call(root.querySelectorAll('[data-t]'), function (el) { return { el: el, en: el.textContent.trim() }; });
        var imp = { critical: 'crit', high: 'high' };
        function tday(s) { return day(s).replace(/[A-Z][a-z]{2}/, T); }
        function tchip(v, cls) { return v ? '<span class="gd-chip ' + (cls || tone(v)) + '">' + esc(T(v)) + '</span>' : ''; }

        function drawPoints() {
            var pts = data.points.filter(function (p) { return !filter || String(p.importance).toLowerCase() === filter; });
            $('ec-points').innerHTML = pts.map(function (p) {
                return '<details class="ec-pt"><summary><span class="rk">' + p.rank + '</span><span><span class="th">' + esc(p.theme) + '</span>' +
                    '<div class="pt">' + esc(p.point) + '</div></span><span class="chips">' +
                    tchip(p.importance, imp[String(p.importance).toLowerCase()] || '') + tchip(p.impact) +
                    (p.status && p.status !== 'Active' ? '<span class="gd-chip">' + esc(T(p.status)) + '</span>' : '') +
                    '</span></summary>' + details(p.details) +
                    (p.updated ? '<p class="tw-muted tw-small" style="margin:-6px 0 12px 42px">' + esc(T('Updated') + ' ' + tday(p.updated)) + '</p>' : '') +
                    '</details>';
            }).join('') || '<p class="tw-muted">' + esc(T('No points at this level.')) + '</p>';
        }
        function drawLanguages(d) {
            var el = $('ec-lang'), offered = ['en'].concat((d.languages || []).filter(function (l) { return LANGS.hasOwnProperty(l); }));
            el.hidden = offered.length < 2;
            el.innerHTML = offered.map(function (l) {
                return '<button type="button" data-v="' + l + '" lang="' + l + '" aria-pressed="' + (l === d.lang) + '"' + (l === d.lang ? ' class="on"' : '') + '>' + LANGS[l] + '</button>';
            }).join('');
            var note = $('ec-lang-note');
            note.hidden = d.lang === 'en';
            note.textContent = T('Translated from English. If the two differ, the English text applies.') +
                (d.asOf !== d.updated.en ? ' ' + T('The English text has been updated since; the translation will follow.') : '') +
                (d.pending ? ' ' + T('Text not translated yet is shown in English.') : '');
        }
        function draw(d) {
            data = d;
            root.lang = d.lang;
            fixed.forEach(function (f) { f.el.textContent = T(f.en); });
            drawLanguages(d);
            // one language: "As of 24 Dec 2026"; more: the date of each, since a translation may be older than the English
            $('ec-asof').textContent = (d.languages || []).length
                ? T('Last updated') + ': ' + Object.keys(d.updated).map(function (l) { return LANGS[l] + ' ' + tday(d.updated[l]); }).join(' · ')
                : T('As of') + ' ' + tday(d.asOf);
            $('ec-bottom').innerHTML = rich(d.bottomLine, d.bottomLineRuns);
            $('ec-nut').innerHTML = (d.nutshell || []).map(function (n) {
                return '<li><span class="n">' + n.rank + '</span><b>' + esc(n.headline) + '</b><span>' + rich(n.text, n.textRuns) + '</span></li>';
            }).join('');
            drawPoints();
            var g = null, rows = '';
            (d.indicators || []).forEach(function (i) {
                if (i.group !== g) { g = i.group; rows += '<tr class="grp"><td colspan="4">' + esc(g || '') + '</td></tr>'; }
                rows += '<tr><td>' + esc(i.indicator) + '</td><td>' + rich(i.latest, i.latestRuns) + '</td><td>' + tchip(i.signal) + '</td><td class="tw-muted" style="white-space:nowrap">' + esc(tday(i.asOf)) + '</td></tr>';
            });
            $('ec-ind').innerHTML = rows;
        }
        function getJson(u) { return fetch(u).then(function (r) { if (!r.ok) throw new Error(u); return r.json(); }); }
        function show(lang) {
            wanted = lang;
            getJson('/public/api/geteconomy' + (lang === 'en' ? '' : '?lang=' + lang)).then(function (d) {
                if (!d || !d.points || !d.points.length) throw new Error('no data');
                if (d.lang === 'en') return [d, {}];
                return getJson('/custom/public/i18n/' + d.lang + '.json?v=20261225').then(function (w) { return [d, w]; });
            }).then(function (x) {
                if (wanted !== lang) return;   // another language was picked meanwhile
                words = x[1];
                draw(x[0]);
            }).catch(function () { if (!data) fail(root, 'economy'); });
        }
        seg($('ec-imp'), function (v) { filter = v; if (data) drawPoints(); });
        $('ec-lang').addEventListener('click', function (e) {
            var b = e.target.closest('button'); if (!b) return;
            var l = b.getAttribute('data-v');
            try { localStorage.setItem('tw-lang', l); } catch (x) { /* storage is off */ }
            history.replaceState(null, '', location.pathname + (l === 'en' ? '' : '?lang=' + l) + location.hash);
            show(l);
        });
        show(wanted);
    }

    // ===================== Sectors =====================
    function sectors() {
        fetch('/public/api/getsectors').then(function (r) { return r.json(); }).then(function (d) {
            var list = (d && d.sectors) || [];
            if (!list.length) { fail($('sc-root'), 'sector'); return; }
            $('sc-asof').textContent = 'As of ' + day(d.asOf);
            var counts = {};
            list.forEach(function (s) { counts[s.trend] = (counts[s.trend] || 0) + 1; });
            $('sc-score').innerHTML = ['Improving', 'Stable', 'Mixed', 'Weakening'].filter(function (t) { return counts[t]; }).map(function (t) {
                return '<span class="gd-chip ' + tone(t) + '">' + t + ' · ' + counts[t] + '</span>';
            }).join('');
            var state = { trend: '', q: '' };
            var draw = function () {
                var q = state.q.toLowerCase(), g = null, html = '', n = 0;
                list.forEach(function (s) {
                    if (state.trend && s.trend !== state.trend) return;
                    if (q && (s.sector + ' ' + s.view + ' ' + s.details.map(function (x) { return x.text; }).join(' ')).toLowerCase().indexOf(q) < 0) return;
                    n++;
                    if (s.group !== g) { g = s.group; html += '<div class="sc-group">' + esc(g || '') + '</div>'; }
                    html += '<details class="ec-pt"><summary><span class="rk">' + s.rank + '</span><span>' +
                        '<div class="pt">' + esc(s.sector) + '</div><div class="vw">' + rich(s.view, s.viewRuns) + '</div>' +
                        '<div class="sc-brokers"><span>Broker 1: <b>' + rich(s.brokerA || '—', s.brokerARuns) + '</b></span><span>Broker 2: <b>' + rich(s.brokerB || '—', s.brokerBRuns) + '</b></span>' +
                        (s.updated ? '<span>Last note ' + esc(day(s.updated)) + '</span>' : '') + '</div></span>' +
                        '<span class="chips">' + chip(s.trend) + '</span></summary>' + details(s.details) + '</details>';
                });
                $('sc-list').innerHTML = html || '<p class="tw-muted">No sectors match.</p>';
                $('sc-count').textContent = n + ' of ' + list.length + ' sectors';
            };
            draw();
            seg($('sc-trend'), function (v) { state.trend = v; draw(); });
            $('sc-q').addEventListener('input', function (e) { state.q = e.target.value.trim(); draw(); });
        }).catch(function () { fail($('sc-root'), 'sector'); });
    }

    if ($('ec-root')) economy();
    if ($('sc-root')) sectors();
})();
