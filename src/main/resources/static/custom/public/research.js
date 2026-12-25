/*
 * /public/economy and /public/sectors: macro and sector summaries from the research workbook
 * (Economy and Sector sheets), served by /public/api/geteconomy and /public/api/getsectors.
 * /public/trends: the daily trends tracker, served by /public/api/gettrends.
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
    /** colour of a signal / view: Positive, Negative, Mixed, Cautiously ..., Improving, Weakening ... */
    function tone(v) {
        var s = String(v || '').toLowerCase();
        if (/^(improving|positive)/.test(s)) return 'pos';
        if (/^(weakening|worsening|negative)/.test(s)) return 'neg';
        if (/^cautiously positive/.test(s)) return 'pos';
        if (/^cautiously negative/.test(s)) return 'neg';
        if (/^(mixed|neutral)/.test(s)) return 'mix';
        return '';
    }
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

    // ===================== Languages =====================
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
    function tday(s) { return day(s).replace(/[A-Z][a-z]{2}/, T); }
    function tchip(v, cls) { return v ? '<span class="gd-chip ' + (cls || tone(v)) + '">' + esc(T(v)) + '</span>' : ''; }
    function getJson(u) { return fetch(u).then(function (r) { if (!r.ok) throw new Error(u); return r.json(); }); }

    /**
     * Loads /public/api/<api> in the reader's language and again when another is picked, puts the page's fixed words
     * (elements with data-t) in it, fills the elements <id>-lang, <id>-lang-note and <id>-asof, then calls draw(data).
     */
    function localized(id, api, what, usable, draw) {
        var root = $(id + '-root'), drawn = false, wanted = savedLang();
        var fixed = [].map.call(root.querySelectorAll('[data-t]'), function (el) { return { el: el, en: el.textContent.trim() }; });
        function frame(d) {
            root.lang = d.lang;
            fixed.forEach(function (f) { f.el.textContent = T(f.en); });
            var offered = ['en'].concat((d.languages || []).filter(function (l) { return LANGS.hasOwnProperty(l); }));
            $(id + '-lang').hidden = offered.length < 2;
            $(id + '-lang').innerHTML = offered.map(function (l) {
                return '<button type="button" data-v="' + l + '" lang="' + l + '" aria-pressed="' + (l === d.lang) + '"' + (l === d.lang ? ' class="on"' : '') + '>' + LANGS[l] + '</button>';
            }).join('');
            var note = $(id + '-lang-note');
            note.hidden = d.lang === 'en';
            note.textContent = T('Translated from English. If the two differ, the English text applies.') +
                (d.asOf !== d.updated.en ? ' ' + T('The English text has been updated since; the translation will follow.') : '') +
                (d.pending ? ' ' + T('Text not translated yet is shown in English.') : '');
            // one language: "As of 24 Dec 2026"; more: the date of each, since a translation may be older than the English
            $(id + '-asof').textContent = offered.length > 1
                ? T('Last updated') + ': ' + offered.map(function (l) { return LANGS[l] + ' ' + tday(d.updated[l]); }).join(' · ')
                : T('As of') + ' ' + tday(d.asOf);
        }
        function show(lang) {
            wanted = lang;
            getJson('/public/api/' + api + (lang === 'en' ? '' : '?lang=' + lang)).then(function (d) {
                if (!d || !usable(d)) throw new Error('no data');
                if (d.lang === 'en') return [d, {}];
                return getJson('/custom/public/i18n/' + d.lang + '.json?v=20261225c').then(function (w) { return [d, w]; });
            }).then(function (x) {
                if (wanted !== lang) return;   // another language was picked meanwhile
                words = x[1];
                frame(x[0]);
                draw(x[0]);
                drawn = true;
            }).catch(function () { if (!drawn) fail(root, what); });
        }
        $(id + '-lang').addEventListener('click', function (e) {
            var b = e.target.closest('button'); if (!b) return;
            var l = b.getAttribute('data-v');
            try { localStorage.setItem('tw-lang', l); } catch (x) { /* storage is off */ }
            history.replaceState(null, '', location.pathname + (l === 'en' ? '' : '?lang=' + l) + location.hash);
            show(l);
        });
        show(wanted);
    }

    // ===================== Economy =====================
    function economy() {
        var data = null, filter = '';
        var imp = { critical: 'crit', high: 'high' };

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
        function draw(d) {
            data = d;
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
        seg($('ec-imp'), function (v) { filter = v; if (data) drawPoints(); });
        localized('ec', 'geteconomy', 'economy', function (d) { return d.points && d.points.length; }, draw);
    }

    // ===================== Trends =====================
    function trends() {
        function links(list) {
            return (list || []).map(function (i) { return '<a href="#tr-' + esc(i) + '" class="tr-id">' + esc(i) + '</a>'; }).join(' ');
        }
        function card(t) {
            return '<details class="tr-card" id="tr-' + esc(t.id) + '"><summary><span class="tr-top"><span class="tr-id">' + esc(t.id) + '</span>' +
                tchip(t.priority, { High: 'crit', Medium: 'high' }[t.priority]) + tchip(t.direction) + '</span>' +
                '<span class="tr-name">' + esc(t.name) + '</span><span class="tr-ev">' + esc(t.evidence) + '</span>' +
                '<span class="tr-read"><b>' + esc(T('For a portfolio')) + '</b> ' + esc(t.read) + '</span>' +
                '<span class="tr-more">' + esc(T('Details')) + '</span></summary>' +
                '<div class="tr-body" lang="en">' + (t.summary ? '<p>' + esc(t.summary) + '</p>' : '') + details(t.details) + '</div></details>';
        }
        function openFromHash() {
            var el = /^#tr-[GI]\d+$/.test(location.hash) && $(location.hash.slice(1));
            if (el) { el.open = true; el.scrollIntoView({ block: 'center' }); }
        }
        function draw(d) {
            $('tr-summary').textContent = d.summary || '';
            $('tr-changed-card').hidden = !d.changed;
            $('tr-changed').textContent = d.changed || '';
            $('tr-changed-on').textContent = d.changedOn ? tday(d.changedOn) : '';
            ['Global', 'India'].forEach(function (s) {
                $('tr-' + s.toLowerCase()).innerHTML = d.trends.filter(function (t) { return t.scope === s; }).map(card).join('');
            });
            $('tr-sectors').innerHTML = (d.sectors || []).map(function (s) {
                return '<tr><td>' + esc(s.sector) + '</td><td class="tr-tilt ' + s.tone + '">' + esc(s.tilt) + '</td><td>' + esc(s.names) + '</td><td>' + links(s.trends) + '</td></tr>';
            }).join('');
            $('tr-events').innerHTML = (d.events || []).map(function (e) {
                return '<li><span class="tr-when">' + esc(e.when) + '</span><span>' + esc(e.event) + ' ' + links(e.trends) + '</span></li>';
            }).join('');
            openFromHash();
        }
        window.addEventListener('hashchange', openFromHash);
        localized('tr', 'gettrends', 'trends', function (d) { return d.trends && d.trends.length; }, draw);
    }

    // ===================== Sectors =====================
    function sectors() {
        var list = null, trend = '', find = '';
        function drawList() {
            var q = find.toLowerCase(), g = null, html = '', n = 0;
            list.forEach(function (s) {
                if (trend && s.trend !== trend) return;
                if (q && [s.sector, s.english, s.view].concat(s.details.map(function (x) { return x.text; })).join(' ').toLowerCase().indexOf(q) < 0) return;
                n++;
                if (s.group !== g) { g = s.group; html += '<div class="sc-group">' + esc(g || '') + '</div>'; }
                html += '<details class="ec-pt"><summary><span class="rk">' + s.rank + '</span><span>' +
                    '<div class="pt">' + esc(s.sector) + '</div><div class="vw">' + rich(s.view, s.viewRuns) + '</div>' +
                    '<div class="sc-brokers"><span>' + esc(T('Broker 1')) + ': <b>' + rich(s.brokerA || '—', s.brokerARuns) + '</b></span><span>' + esc(T('Broker 2')) + ': <b>' + rich(s.brokerB || '—', s.brokerBRuns) + '</b></span>' +
                    (s.updated ? '<span>' + esc(T('Last note') + ' ' + tday(s.updated)) + '</span>' : '') + '</div></span>' +
                    '<span class="chips">' + tchip(s.trend) + '</span></summary>' + details(s.details) + '</details>';
            });
            $('sc-list').innerHTML = html || '<p class="tw-muted">' + esc(T('No sectors match.')) + '</p>';
            $('sc-count').textContent = T('{n} of {m} sectors').replace('{n}', n).replace('{m}', list.length);
        }
        function draw(d) {
            list = d.sectors;
            var counts = {};
            list.forEach(function (s) { counts[s.trend] = (counts[s.trend] || 0) + 1; });
            $('sc-score').innerHTML = ['Improving', 'Stable', 'Mixed', 'Weakening'].filter(function (t) { return counts[t]; }).map(function (t) {
                return '<span class="gd-chip ' + tone(t) + '">' + esc(T(t)) + ' · ' + counts[t] + '</span>';
            }).join('');
            $('sc-q').placeholder = T('Search sectors or companies');
            drawList();
        }
        seg($('sc-trend'), function (v) { trend = v; if (list) drawList(); });
        $('sc-q').addEventListener('input', function (e) { find = e.target.value.trim(); if (list) drawList(); });
        localized('sc', 'getsectors', 'sector', function (d) { return d.sectors && d.sectors.length; }, draw);
    }

    if ($('ec-root')) economy();
    if ($('sc-root')) sectors();
    if ($('tr-root')) trends();
})();
