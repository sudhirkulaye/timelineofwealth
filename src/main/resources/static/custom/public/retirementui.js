/*
 * RetireUI: pieces shared by the two retirement tools: rupee formatting and parsing, inputs bound to a state
 * object, page state in the URL hash, the Simple / Detailed switch, the asset-mix panel, the assumptions editor
 * and ECharts charts in the site theme. Needs RetireEngine; charts need window.echarts.
 */
(function () {
    'use strict';
    var E = window.RetireEngine;

    // ---------------------------------------------------------------- formatting
    function trim(s) { return s.indexOf('.') >= 0 ? s.replace(/\.?0+$/, '') : s; }
    /** compact Indian rupees: 3.25 Cr, 12.5 L, 85,000 */
    function money(v, noSymbol) {
        if (v == null || isNaN(v)) return '–';
        if (!isFinite(v)) return v > 0 ? 'no limit' : '–';
        var a = Math.abs(v), s;
        if (a >= 1e7) s = trim((a / 1e7).toFixed(a >= 1e9 ? 0 : (a >= 1e8 ? 1 : 2))) + ' Cr';
        else if (a >= 1e5) s = trim((a / 1e5).toFixed(a >= 1e6 ? 1 : 2)) + ' L';
        else s = Math.round(a).toLocaleString('en-IN');
        return (v < 0 ? '−' : '') + (noSymbol ? '' : '₹') + s;
    }
    function inr(v) { return money(v, false); }
    function inrFull(v) { return isFinite(v) ? (v < 0 ? '−' : '') + '₹' + Math.round(Math.abs(v)).toLocaleString('en-IN') : '–'; }
    function pct(v, dp) { return v == null || !isFinite(v) ? '–' : (v * 100).toFixed(dp == null ? 1 : dp) + '%'; }
    function signed(v, dp) { return v == null || !isFinite(v) ? '–' : (v > 0 ? '+' : (v < 0 ? '−' : '')) + Math.abs(v * 100).toFixed(dp == null ? 1 : dp) + '%'; }
    function chance(p) {
        if (p == null || isNaN(p)) return '–';
        if (p >= 0.995) return '>99%';
        if (p < 0.005) return '<1%';
        return Math.round(p * 100) + '%';
    }
    function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return '&#' + c.charCodeAt(0) + ';'; }); }

    /** "3 Cr", "45 lakh", "85k", "₹ 85,000", "1.2crore" -> rupees (NaN if unreadable) */
    function parseAmount(s) {
        if (typeof s === 'number') return s;
        s = String(s == null ? '' : s).toLowerCase().replace(/[₹,\s]/g, '').replace(/^(rs\.?|inr)/, '');
        var m = s.match(/^(\d*\.?\d+)(k|th|thousand|l|lac|lacs|lakh|lakhs|cr|crs|crore|crores|m|mn|million)?$/);
        if (!m) return NaN;
        var u = m[2] || '', mult = /^(k|th)/.test(u) ? 1e3 : (/^l/.test(u) ? 1e5 : (/^c/.test(u) ? 1e7 : (/^m/.test(u) ? 1e6 : 1)));
        return parseFloat(m[1]) * mult;
    }

    // ---------------------------------------------------------------- inputs
    function $(id) { return document.getElementById(id); }
    function numText(v) { return String(Math.round(v * 100) / 100); }

    /** number box; o: {min, max, int} */
    function bindNum(el, get, set, o) {
        if (!el) return;
        o = o || {};
        el.value = numText(get());
        el.addEventListener('input', function () {
            var v = parseFloat(el.value);
            var ok = el.value.trim() !== '' && !isNaN(v) && (o.min == null || v >= o.min) && (o.max == null || v <= o.max);
            el.classList.toggle('bad', !ok);
            el.setAttribute('aria-invalid', ok ? 'false' : 'true');
            if (ok) set(o.int ? Math.round(v) : v);
        });
        el.addEventListener('blur', function () { el.classList.remove('bad'); el.removeAttribute('aria-invalid'); el.value = numText(get()); });
        return { refresh: function () { if (document.activeElement !== el) el.value = numText(get()); } };
    }
    /** rupee box that accepts "3 Cr", "12 lakh", "85k"; echo shows the full figure. o: {min, max, scale} */
    function bindAmount(el, echo, get, set, o) {
        if (!el) return;
        o = o || {};
        var scale = function () { return o.scale ? o.scale() : 1; };
        function show() { el.value = money(get() / scale(), true); if (echo) echo.textContent = get() ? '= ' + inrFull(get() / scale()) : ''; }
        show();
        el.addEventListener('input', function () {
            var v = parseAmount(el.value), ok = !isNaN(v) && v >= (o.min || 0) && (o.max == null || v <= o.max);
            el.classList.toggle('bad', !ok);
            el.setAttribute('aria-invalid', ok ? 'false' : 'true');
            if (echo) echo.textContent = ok ? '= ' + inrFull(v) : 'Type an amount, e.g. 3 Cr, 45 lakh or 85,000';
            if (ok) set(v * scale());
        });
        el.addEventListener('blur', function () { el.classList.remove('bad'); el.removeAttribute('aria-invalid'); show(); });
        return { refresh: function () { if (document.activeElement !== el) show(); } };
    }
    /** segmented buttons with data-v */
    function bindSeg(el, get, set) {
        if (!el) return;
        function paint() { [].forEach.call(el.querySelectorAll('button'), function (b) { var on = b.getAttribute('data-v') === String(get()); b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false'); }); }
        el.addEventListener('click', function (e) {
            var b = e.target.closest('button');
            if (!b || !el.contains(b)) return;
            set(b.getAttribute('data-v'));
            paint();
        });
        paint();
        return { refresh: paint };
    }
    function bindSelect(el, get, set) {
        if (!el) return;
        el.value = String(get());
        el.addEventListener('change', function () { set(el.value); });
        return { refresh: function () { el.value = String(get()); } };
    }
    function bindCheck(el, get, set) {
        if (!el) return;
        el.checked = !!get();
        el.addEventListener('change', function () { set(el.checked ? 1 : 0); });
        return { refresh: function () { el.checked = !!get(); } };
    }

    // ---------------------------------------------------------------- state in the URL hash
    // spec: key -> 'n' number | 's' string | 'a' number list | 'm' matrix | 'l' list of {age, amt}
    function enc(type, v) {
        if (v == null) return '';
        if (type === 'a') return v.join(',');
        if (type === 'm') return v.map(function (r) { return r.join(','); }).join(';');
        if (type === 'l') return v.map(function (x) { return x.age + ':' + Math.round(x.amt); }).join(';');
        return encodeURIComponent(String(v));
    }
    function dec(type, s) {
        var nums = function (t) { return t.split(',').map(parseFloat); };
        if (type === 'n') { var v = parseFloat(s); return isNaN(v) ? undefined : v; }
        if (type === 'a') { var a = nums(s); return a.some(isNaN) ? undefined : a; }
        if (type === 'm') { var m = s.split(';').map(nums); return m.some(function (r) { return r.some(isNaN); }) ? undefined : m; }
        if (type === 'l') {
            if (!s) return [];
            var out = s.split(';').map(function (p) { var q = p.split(':'); return { age: parseFloat(q[0]), amt: parseFloat(q[1]) }; });
            return out.some(function (x) { return isNaN(x.age) || isNaN(x.amt); }) ? undefined : out;
        }
        return decodeURIComponent(s);
    }
    function readHash(spec) {
        var out = {};
        (location.hash || '').replace(/^#/, '').split('&').forEach(function (kv) {
            var i = kv.indexOf('='); if (i < 1) return;
            var k = kv.slice(0, i);
            if (!spec.hasOwnProperty(k)) return;
            try { var v = dec(spec[k], kv.slice(i + 1)); if (v !== undefined) out[k] = v; } catch (e) { /* ignore a bad value */ }
        });
        return out;
    }
    function writeHash(state, defaults, spec) {
        var parts = [];
        Object.keys(spec).forEach(function (k) {
            if (JSON.stringify(state[k]) !== JSON.stringify(defaults[k])) parts.push(k + '=' + enc(spec[k], state[k]));
        });
        var h = parts.length ? '#' + parts.join('&') : '';
        if (h !== (location.hash || '')) {
            try { history.replaceState(null, '', location.pathname + location.search + h); } catch (e) { /* file:// */ }
        }
    }

    /** '#k=v&...' for every key of obj that spec knows: links that carry inputs over to the other tool */
    function hashOf(obj, spec) {
        var parts = [];
        Object.keys(obj).forEach(function (k) { if (spec[k] && obj[k] != null) parts.push(k + '=' + enc(spec[k], obj[k])); });
        return parts.length ? '#' + parts.join('&') : '';
    }

    function copyLink(btn) {
        var url = location.href, done = function () {
            var t = btn.innerHTML;
            btn.innerHTML = '<i class="fa fa-check" aria-hidden="true"></i> Link copied';
            setTimeout(function () { btn.innerHTML = t; }, 1600);
        };
        if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(url).then(done, function () { window.prompt('Copy this link', url); });
        else window.prompt('Copy this link', url);
    }

    /** Simple / Detailed switch, remembered per browser */
    function modeSwitch(root, seg, onChange) {
        var m = 'simple';
        try { m = localStorage.getItem('rt-mode') || 'simple'; } catch (e) { /* private mode */ }
        function apply(v) {
            m = v === 'pro' ? 'pro' : 'simple';
            root.setAttribute('data-mode', m);
            [].forEach.call(seg.querySelectorAll('button'), function (b) { var on = b.getAttribute('data-v') === m; b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false'); });
            try { localStorage.setItem('rt-mode', m); } catch (e) { /* private mode */ }
            if (onChange) onChange(m);
        }
        seg.addEventListener('click', function (e) { var b = e.target.closest('button'); if (b) apply(b.getAttribute('data-v')); });
        apply(m);
        return { get: function () { return m; } };
    }

    function debounce(fn, ms) { var t; return function () { clearTimeout(t); t = setTimeout(fn, ms); }; }

    /**
     * Inputs beside results when the page is wide enough (the sidebar may be open or closed); stacked otherwise,
     * with the input cards in two columns when there is room, and a bar that keeps the answer in view until the
     * results scroll into sight.
     */
    function layout(root, out, bar) {
        var last = '';
        function fit() {
            var w = root.clientWidth, cls = w >= 900 ? '' : w >= 680 ? 'rt-stack rt-two' : 'rt-stack';
            if (cls === last) return;
            last = cls;
            root.classList.toggle('rt-stack', cls.indexOf('rt-stack') >= 0);
            root.classList.toggle('rt-two', cls.indexOf('rt-two') >= 0);
            setTimeout(resizeAll, 0);
        }
        fit();
        if (window.ResizeObserver) new ResizeObserver(fit).observe(root);
        else window.addEventListener('resize', fit);
        if (!bar || !out) return;
        var link = bar.querySelector('a');
        if (link) link.addEventListener('click', function (e) {
            e.preventDefault();          // a #fragment would replace the inputs kept in the URL
            out.scrollIntoView({ behavior: 'smooth', block: 'start' });
        });
        if (window.IntersectionObserver) {
            new IntersectionObserver(function (es) { bar.classList.toggle('off', es[es.length - 1].isIntersecting); }).observe(out);
        }
    }

    // a click on a box's unit or ₹ sign focuses its input
    document.addEventListener('mousedown', function (e) {
        var t = e.target;
        if (!t || !t.closest || t.tagName === 'INPUT') return;
        var b = t.closest('.rt-box'), i = b && b.querySelector('input');
        if (i) { e.preventDefault(); i.focus(); }
    });

    function csvDownload(name, rows) {
        var csv = rows.map(function (r) {
            return r.map(function (c) { var s = String(c == null ? '' : c); return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s; }).join(',');
        }).join('\r\n');
        var blob = new Blob([csv], { type: 'text/csv;charset=utf-8' }), a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = name;
        document.body.appendChild(a);
        a.click();
        setTimeout(function () { URL.revokeObjectURL(a.href); a.remove(); }, 0);
    }

    // ---------------------------------------------------------------- the investment mix
    function presetOf(w) {
        for (var i = 0; i < E.PRESETS.length; i++) {
            if (E.PRESETS[i].w.join() === w.join()) return E.PRESETS[i].key;
        }
        return 'custom';
    }
    function equityShare(w) {
        var s = 0, e = 0;
        E.ASSETS.forEach(function (a, i) { s += w[i]; if (a.eq) e += w[i]; });
        return s > 0 ? e / s : 0;
    }
    /** scale weights to total 100 in whole numbers */
    function to100(w) {
        var s = w.reduce(function (a, b) { return a + b; }, 0);
        if (!(s > 0)) return w.slice();
        var out = w.map(function (v) { return Math.round(v * 100 / s); }), r = 100 - out.reduce(function (a, b) { return a + b; }, 0);
        if (r) { var big = out.indexOf(Math.max.apply(null, out)); out[big] += r; }
        return out;
    }

    /**
     * Mix of investments with live statistics.
     * cfg: {state, prefix: key prefix ('' or 'pre'), onChange, inflation(): % a year, direct: allow own return,
     *       label: aria label}
     * State keys used: [prefix]mm ('mix' | 'direct'), [prefix]w (weights %), [prefix]dret, [prefix]dvol, cma, corr, drag.
     */
    var ASSET_ROLE = {
        lc: "Shares of India's largest companies, the core of most long-term portfolios.",
        ms: 'Shares of smaller Indian companies: they can grow faster, but fall harder in bad years.',
        intl: 'Shares outside India, mostly in the US. They spread risk beyond India and gain when the rupee weakens.',
        debt: 'Steady interest with small ups and downs. They soften the fall in years when shares drop.',
        gold: 'Gold has often held up when shares fell, but it pays no interest or dividends.',
        cash: 'Money you can use at once, with the lowest return.'
    };
    function allocation(el, cfg) {
        var S = cfg.state, k = function (n) { return (cfg.prefix || '') + n; }, id = 'al' + Math.random().toString(36).slice(2, 7);
        function assetTip(i) {      // follows the return assumptions, which Detailed mode can change
            var a = E.assetsFrom(S.cma)[i];
            return (ASSET_ROLE[E.ASSETS[i].key] || '') + ' Assumed to earn ' + pct(a.ret) + ' a year over the long run before fees and taxes, with typical yearly swings of ±' + pct(a.vol, 0) + '.';
        }
        var html = '';
        if (cfg.direct !== false) {
            html += '<div class="tw-seg rt-al-mode" role="group" aria-label="How to set returns">' +
                '<button type="button" data-v="mix">Choose a mix</button><button type="button" data-v="direct">Enter return yourself</button></div>';
        }
        html += '<div class="rt-al-mix">' +
            '<div class="rt-presets" role="group" aria-label="Ready-made mixes">' +
            E.PRESETS.map(function (p) {
                return '<button type="button" data-p="' + p.key + '"><b>' + esc(p.name) + '</b><small>' + Math.round(equityShare(p.w) * 100) + '% in shares</small></button>';
            }).join('') + '</div>' +
            '<div class="rt-segbar" aria-hidden="true"></div>' +
            '<div class="rt-wtable">' +
            E.ASSETS.map(function (a, i) {
                return '<div class="rt-wrow">' +
                    '<i class="rt-sw" style="background:var(--a' + (i + 1) + ')"></i>' +
                    '<label class="rt-wname" for="' + id + 'n' + i + '" data-tip="' + esc(assetTip(i)) + '"><b>' + esc(a.short) + '</b><small>' + esc(a.eg) + '</small></label>' +
                    '<input type="range" min="0" max="100" step="5" data-i="' + i + '" aria-label="' + esc(a.short) + ' share" />' +
                    '<div class="rt-box rt-wbox"><input type="number" id="' + id + 'n' + i + '" min="0" max="100" step="1" data-i="' + i + '" inputmode="numeric" /><span class="u">%</span></div>' +
                    '</div>';
            }).join('') +
            '<div class="rt-wtotal"></div></div></div>' +
            '<div class="rt-al-direct" hidden>' +
            '<div class="rt-f"><label for="' + id + 'dr" data-tip="The steady yearly rate that would grow your money to the same end value (compound annual growth rate). Example: ₹1 L that grows to ₹2.16 L in 10 years has a CAGR of 8%.">Expected return (CAGR)</label><div class="rt-box"><input type="number" id="' + id + 'dr" min="0" max="25" step="0.1" /><span class="u">% a yr</span></div>' +
            '<p class="rt-h">Long-run compound return of the whole fund, before fees and taxes. FD-heavy funds: 6–7%; balanced: 8–10%; mostly shares: 10–12%.</p></div>' +
            '<div class="rt-f"><label for="' + id + 'dv" data-tip="How far a typical year lands from the average. At 10% with 15% here, about two years in three fall between −5% and +25%; the rest are better or worse.">Ups and downs (volatility)</label><div class="rt-box"><input type="number" id="' + id + 'dv" min="0" max="60" step="0.5" /><span class="u">%</span></div>' +
            '<p class="rt-h">Standard deviation of yearly returns. FD-heavy: 2–5%; balanced: 8–11%; mostly shares: 15–20%.</p></div>' +
            '</div>' +
            '<div class="rt-al-stats" aria-live="polite"></div>' +
            '<p class="rt-pro rt-al-line"></p>';
        el.innerHTML = html;

        var seg = el.querySelector('.rt-al-mode'), mixPane = el.querySelector('.rt-al-mix'), dirPane = el.querySelector('.rt-al-direct');
        var ranges = el.querySelectorAll('input[type=range]'), boxes = el.querySelectorAll('.rt-wbox input');
        var bar = el.querySelector('.rt-segbar'), total = el.querySelector('.rt-wtotal'), stats = el.querySelector('.rt-al-stats');
        var line = el.querySelector('.rt-al-line');

        function setW(i, v) {
            var w = S[k('w')].slice();
            w[i] = Math.max(0, Math.min(100, Math.round(v)));
            S[k('w')] = w;
            paint(i);
            cfg.onChange();
        }
        [].forEach.call(ranges, function (r) { r.addEventListener('input', function () { setW(+r.getAttribute('data-i'), +r.value); }); });
        [].forEach.call(boxes, function (b) {
            b.addEventListener('input', function () {
                var v = parseFloat(b.value);
                if (b.value.trim() === '' || isNaN(v) || v < 0 || v > 100) { b.classList.add('bad'); return; }
                b.classList.remove('bad');
                setW(+b.getAttribute('data-i'), v);
            });
            b.addEventListener('blur', function () { b.classList.remove('bad'); paint(); });
        });
        el.querySelector('.rt-presets').addEventListener('click', function (e) {
            var b = e.target.closest('button[data-p]'); if (!b) return;
            S[k('w')] = E.preset(b.getAttribute('data-p')).w.slice();
            paint();
            cfg.onChange();
        });
        total.addEventListener('click', function (e) {
            if (!e.target.closest('button')) return;
            S[k('w')] = to100(S[k('w')]);
            paint();
            cfg.onChange();
        });
        var dr = bindNum(el.querySelector('#' + id + 'dr'), function () { return S[k('dret')]; }, function (v) { S[k('dret')] = v; paint(); cfg.onChange(); }, { min: 0, max: 25 });
        var dv = bindNum(el.querySelector('#' + id + 'dv'), function () { return S[k('dvol')]; }, function (v) { S[k('dvol')] = v; paint(); cfg.onChange(); }, { min: 0, max: 60 });
        var segB = seg ? bindSeg(seg, function () { return S[k('mm')]; }, function (v) { S[k('mm')] = v; paint(); cfg.onChange(); }) : null;

        function paint(skip) {
            var w = S[k('w')], sum = w.reduce(function (a, b) { return a + b; }, 0), direct = S[k('mm')] === 'direct';
            if (segB) segB.refresh();
            mixPane.hidden = direct;
            dirPane.hidden = !direct;
            [].forEach.call(ranges, function (r, i) { r.value = w[i]; });
            [].forEach.call(el.querySelectorAll('.rt-wname'), function (lb, i) { lb.setAttribute('data-tip', assetTip(i)); });
            [].forEach.call(boxes, function (b, i) { if (i !== skip || document.activeElement !== b) b.value = w[i]; });
            var pk = presetOf(w);
            [].forEach.call(el.querySelectorAll('.rt-presets button'), function (b) {
                var on = b.getAttribute('data-p') === pk; b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false');
            });
            bar.innerHTML = sum > 0 ? w.map(function (v, i) {
                return v > 0 ? '<i style="flex:' + v + ' 1 0;background:var(--a' + (i + 1) + ')"></i>' : '';
            }).join('') : '';
            total.innerHTML = sum === 100 ? '<span>Total <b>100%</b> · ' + Math.round(equityShare(w) * 100) + '% in shares' + (pk === 'custom' ? ' · your own mix' : '') + '</span>'
                : '<span class="rt-warn">Total <b>' + sum + '%</b>: results use this mix scaled to 100%.</span> <button type="button" class="rt-linkbtn">Make it 100%</button>';
            if (dr) dr.refresh();
            if (dv) dv.refresh();
            var st = statsOf(S, cfg.prefix), real = (1 + st.cagr) / (1 + cfg.inflation() / 100) - 1;
            stats.innerHTML =
                tile('Expected return', pct(st.cagr), 'a year over the long run, after fees and taxes') +
                tile('Ups and downs', '±' + pct(st.vol, 0), 'typical swing in a year (volatility)') +
                tile('A bad year', signed(st.bad, 0), '1 year in 20 is this bad or worse') +
                tile('After inflation', signed(real), 'what the money really earns a year');
            line.textContent = 'Average yearly return ' + pct(st.mean) + ' · chance of a losing year ' + chance(st.pLoss) +
                (direct ? '' : ' · ' + Math.round(st.equity * 100) + '% in shares') + ' · fees and taxes ' + pct((S.drag || 0) / 100, 2) + ' a year' +
                (st.shrink < 1 ? ' · correlations scaled by ' + st.shrink + ' to be consistent' : '') + '.';
        }
        paint();
        return { refresh: function () { paint(); }, stats: function () { return statsOf(S, cfg.prefix); } };
    }
    function tile(label, value, sub) {
        return '<div class="tw-tile"><div class="tl">' + esc(label) + '</div><div class="tv">' + esc(value) + '</div><div class="ts">' + esc(sub) + '</div></div>';
    }
    /** "₹7 L a year" or "₹58,333 a month" for a yearly amount, as the user entered it */
    function perText(v, per) { return per === 'm' ? inr(v / 12) + ' a month' : inr(v) + ' a year'; }
    /**
     * Warning for income that already covers the first year's spending: most often the spending went into the
     * income box. a: {inc, incPer, spend, spendPer, health, real}, yearly amounts in today's money.
     */
    function incomeAlert(el, a) {
        if (!el) return;
        var show = a.inc > 0 && a.inc >= a.spend + a.health;
        el.hidden = !show;
        if (!show) { el.innerHTML = ''; return; }
        var incT = esc(perText(a.inc, a.incPer));
        el.innerHTML = '<i class="fa fa-exclamation-triangle" aria-hidden="true"></i><div>Your income of <b>' + incT + '</b> is more than your ' +
            (a.health > 0 ? 'spending and health costs' : 'spending') + ' of <b>' + esc(perText(a.spend + a.health, a.spendPer)) +
            '</b>, so the fund has little or nothing to pay for' + (a.real ? '' : ' until rising prices overtake the income, which stays fixed') +
            '. If ' + incT + ' is what you spend, enter it under <b>Spending</b> and set the income to 0.</div>';
    }

    // ---------------------------------------------------------------- help tips beside labels
    /**
     * Puts a "?" button after every element under root that has data-tip (a field label, a group's .rt-l, a card
     * heading) and shows the text in one shared bubble on hover, keyboard focus or tap. The text is read when the
     * bubble opens, so a page can update data-tip at any time. Safe to call again for elements added later.
     */
    var tipBox = null, tipFor = null, tipPinned = false;
    function tips(root) {
        [].forEach.call((root || document).querySelectorAll('[data-tip]'), function (el) {
            if (el.getAttribute('data-tipped')) return;
            el.setAttribute('data-tipped', '1');
            var wrap = document.createElement('div'), b = document.createElement('button');
            wrap.className = 'rt-lab';
            el.parentNode.insertBefore(wrap, el);
            wrap.appendChild(el);
            b.type = 'button';
            b.className = 'rt-tip';
            b.textContent = '?';
            b.setAttribute('aria-label', 'About ' + tipName(el));
            b._tipOf = el;
            wrap.appendChild(b);
        });
        if (!tipBox) tipInit();
    }
    function tipName(el) {      // the label's own words, without inputs or the muted aside of a checkbox
        var c = el.cloneNode(true);
        [].forEach.call(c.querySelectorAll('input, small, .tw-muted'), function (x) { x.parentNode.removeChild(x); });
        return c.textContent.replace(/\s+/g, ' ').trim();
    }
    function tipInit() {
        tipBox = document.createElement('div');
        tipBox.className = 'rt-tipbox';
        tipBox.id = 'rt-tipbox';
        tipBox.setAttribute('role', 'tooltip');
        tipBox.hidden = true;
        document.body.appendChild(tipBox);
        function btn(e) { return e.target && e.target.closest ? e.target.closest('.rt-tip') : null; }
        document.addEventListener('mouseover', function (e) { var b = btn(e); if (b && !tipPinned) tipShow(b); });
        document.addEventListener('mouseout', function (e) {
            var b = btn(e);
            if (b && b === tipFor && !tipPinned && !b.contains(e.relatedTarget)) tipHide();
        });
        document.addEventListener('focusin', function (e) { var b = btn(e); if (b && b !== tipFor) { tipPinned = false; tipShow(b); } });
        document.addEventListener('focusout', function (e) { var b = btn(e); if (b && b === tipFor) tipHide(); });
        // a tap or click keeps the bubble open until the next tap anywhere else
        document.addEventListener('click', function (e) {
            var b = btn(e);
            if (b) {
                e.preventDefault();
                if (tipPinned && tipFor === b) tipHide();
                else { tipShow(b); tipPinned = true; }
            } else if (tipFor) tipHide();
        });
        document.addEventListener('keydown', function (e) { if (tipFor && (e.key === 'Escape' || e.key === 'Esc')) tipHide(); });
        window.addEventListener('scroll', tipPlace, true);
        window.addEventListener('resize', tipPlace);
    }
    function tipShow(b) {
        if (tipFor && tipFor !== b) tipFor.removeAttribute('aria-describedby');
        tipFor = b;
        tipBox.textContent = b._tipOf.getAttribute('data-tip') || '';
        tipBox.hidden = false;
        b.setAttribute('aria-describedby', 'rt-tipbox');
        tipPlace();
    }
    function tipHide() {
        if (tipFor) tipFor.removeAttribute('aria-describedby');
        tipFor = null;
        tipPinned = false;
        if (tipBox) tipBox.hidden = true;
    }
    /** below the button (above when there is no room), inside the window, with the arrow on the button */
    function tipPlace() {
        if (!tipFor || tipBox.hidden) return;
        var r = tipFor.getBoundingClientRect();
        if (!r.width && !r.height) { tipHide(); return; }      // its field was hidden, e.g. by Simple mode
        var vw = document.documentElement.clientWidth, vh = window.innerHeight;
        var w = tipBox.offsetWidth, h = tipBox.offsetHeight, cx = r.left + r.width / 2;
        var left = Math.max(8, Math.min(cx - 20, vw - w - 8));
        var below = r.bottom + 10 + h <= vh - 8 || r.top - 10 - h < 8;
        tipBox.style.left = left + 'px';
        tipBox.style.top = (below ? r.bottom + 10 : r.top - 10 - h) + 'px';
        tipBox.style.setProperty('--ax', Math.max(10, Math.min(cx - left - 5, w - 20)) + 'px');
        tipBox.classList.toggle('up', !below);
    }

    /** engine inputs for a mix held in the page state */
    function mixInputs(S, prefix, weights) {
        var k = function (n) { return (prefix || '') + n; };
        if (S[k('mm')] === 'direct') {
            return { assets: [{ ret: S[k('dret')] / 100, vol: S[k('dvol')] / 100 }], weights: [1], corr: [[1]] };
        }
        return { assets: E.assetsFrom(S.cma), weights: weights || S[k('w')], corr: E.corrFrom(S.corr) };
    }
    function statsOf(S, prefix, weights) {
        var m = mixInputs(S, prefix, weights);
        return E.portfolioStats(m.assets, m.weights, m.corr, (S.drag || 0) / 100);
    }

    // ---------------------------------------------------------------- assumptions editor (Detailed view)
    var histStats = null;   // /public/api/getindexreturnstats, loaded once
    function loadHistory(cb) {
        if (histStats) { cb(histStats); return; }
        fetch('/public/api/getindexreturnstats').then(function (r) { return r.ok ? r.json() : []; }).then(function (rows) {
            histStats = {};
            (rows || []).forEach(function (r) { histStats[r.ticker] = r; });
            cb(histStats);
        }).catch(function () { /* the note simply stays empty */ });
    }
    function historyNote(r, label) {
        if (!r) return '';
        return label + ' since 2000 (price index, before dividends): 10-year returns averaged <b>' + pct(r.meanReturns10yr) + '</b> a year; ' +
            '1-year returns swung by <b>±' + pct(r.standardDeviation1yr, 0) + '</b>; worst 12 months <b>' + pct(r.minimumReturns1yr, 0) + '</b>.';
    }

    function assumptions(el, cfg) {
        var S = cfg.state, A = E.ASSETS, n = A.length;
        function cma(i) { return S.cma ? S.cma[i] : [A[i].ret, A[i].vol]; }
        function corr(i, j) { return (S.corr || E.CORR)[i][j]; }
        var html = '<div class="tw-scroll"><table class="table rt-cma"><thead><tr><th>Asset class</th><th class="tw-num">Return (CAGR)</th><th class="tw-num">Volatility</th></tr></thead><tbody>' +
            A.map(function (a, i) {
                return '<tr><td><i class="rt-sw" style="background:var(--a' + (i + 1) + ')"></i>' + esc(a.name) +
                    '<div class="rt-hist" data-h="' + a.key + '"></div></td>' +
                    '<td class="tw-num"><div class="rt-box rt-sm"><input type="number" step="0.1" min="-5" max="30" data-c="' + i + ',0" aria-label="' + esc(a.short) + ' return" /><span class="u">%</span></div></td>' +
                    '<td class="tw-num"><div class="rt-box rt-sm"><input type="number" step="0.5" min="0" max="80" data-c="' + i + ',1" aria-label="' + esc(a.short) + ' volatility" /><span class="u">%</span></div></td></tr>';
            }).join('') + '</tbody></table></div>' +
            '<details class="rt-corr"><summary>Correlations between asset classes</summary>' +
            '<p class="rt-h">How closely two asset classes move together, from −1 (opposite) to +1 (in step). Edit the upper half; the lower half mirrors it.</p>' +
            '<div class="tw-scroll"><table class="table rt-corrt"><thead><tr><th></th>' +
            A.map(function (a) { return '<th class="tw-num">' + esc(a.short) + '</th>'; }).join('') + '</tr></thead><tbody>' +
            A.map(function (a, i) {
                return '<tr><th>' + esc(a.short) + '</th>' + A.map(function (b, j) {
                    if (j === i) return '<td class="tw-num rt-dim">1</td>';
                    if (j < i) return '<td class="tw-num rt-dim" data-m="' + j + ',' + i + '"></td>';
                    return '<td class="tw-num"><input type="number" class="rt-cin" step="0.05" min="-1" max="1" data-r="' + i + ',' + j + '" aria-label="' + esc(a.short + ' and ' + b.short) + '" /></td>';
                }).join('') + '</tr>';
            }).join('') + '</tbody></table></div></details>' +
            '<div class="rt-actions"><button type="button" class="btn btn-default btn-sm rt-reset">Reset to site assumptions</button>' +
            '<span class="tw-muted tw-small">Long-run, nominal, in rupees, before fees and taxes. Reviewed December 2026.</span></div>';
        el.innerHTML = html;

        function paint() {
            [].forEach.call(el.querySelectorAll('input[data-c]'), function (inp) {
                if (document.activeElement === inp) return;
                var p = inp.getAttribute('data-c').split(','); inp.value = cma(+p[0])[+p[1]];
            });
            [].forEach.call(el.querySelectorAll('input[data-r]'), function (inp) {
                if (document.activeElement === inp) return;
                var p = inp.getAttribute('data-r').split(','); inp.value = corr(+p[0], +p[1]);
            });
            [].forEach.call(el.querySelectorAll('td[data-m]'), function (td) {
                var p = td.getAttribute('data-m').split(','); td.textContent = corr(+p[0], +p[1]);
            });
        }
        el.addEventListener('input', function (e) {
            var inp = e.target, v = parseFloat(inp.value), p;
            if (inp.hasAttribute('data-c')) {
                p = inp.getAttribute('data-c').split(',');
                var lim = +p[1] === 0 ? [-5, 30] : [0, 80];
                if (isNaN(v) || v < lim[0] || v > lim[1]) { inp.classList.add('bad'); return; }
                inp.classList.remove('bad');
                var c = (S.cma || A.map(function (a) { return [a.ret, a.vol]; })).map(function (r) { return r.slice(); });
                c[+p[0]][+p[1]] = v;
                S.cma = c;
            } else if (inp.hasAttribute('data-r')) {
                p = inp.getAttribute('data-r').split(',');
                if (isNaN(v) || v < -1 || v > 1) { inp.classList.add('bad'); return; }
                inp.classList.remove('bad');
                var m = (S.corr || E.CORR).map(function (r) { return r.slice(); });
                m[+p[0]][+p[1]] = v; m[+p[1]][+p[0]] = v;
                S.corr = m;
            } else return;
            paint();
            cfg.onChange();
        });
        el.querySelector('.rt-reset').addEventListener('click', function () { S.cma = null; S.corr = null; paint(); cfg.onChange(); });
        paint();
        loadHistory(function (h) {
            var lc = el.querySelector('[data-h="lc"]'), ms = el.querySelector('[data-h="ms"]');
            if (lc) lc.innerHTML = historyNote(h.NIFTY, 'NIFTY 50');
            if (ms) ms.innerHTML = [historyNote(h.BSEMidCap, 'BSE Midcap'), historyNote(h.BSESmallCap, 'BSE Smallcap')].filter(Boolean).join('<br />');
        });
        return { refresh: paint };
    }

    // ---------------------------------------------------------------- charts (ECharts in the site theme)
    var registry = [];
    function css(n) { return getComputedStyle(document.documentElement).getPropertyValue(n).trim(); }
    function theme() {
        return {
            ink: css('--ink'), ink2: css('--ink2'), muted: css('--muted'), grid: css('--grid'), axis: css('--axis'),
            surface: css('--surface'), accent: css('--accent'), claret: css('--claret'), font: css('--font') || 'Inter, system-ui, sans-serif'
        };
    }
    function alpha(hex, a) {
        var h = String(hex).replace('#', '');
        if (h.length === 3) h = h.replace(/./g, '$&$&');
        var n = parseInt(h, 16);
        return isNaN(n) ? hex : 'rgba(' + (n >> 16 & 255) + ',' + (n >> 8 & 255) + ',' + (n & 255) + ',' + a + ')';
    }
    function Chart(el, build) {
        this.el = el; this.build = build;
        if (!window.echarts) { el.innerHTML = '<p class="tw-muted tw-small">The chart could not load. The table below has the same figures.</p>'; this.chart = null; return; }
        this.chart = echarts.init(el, null, { renderer: 'canvas' });
        registry.push(this);
        this.draw();
    }
    Chart.prototype.draw = function () { if (this.chart) this.chart.setOption(this.build(theme()), true); };
    Chart.prototype.set = function (build) { this.build = build; this.draw(); };
    Chart.prototype.resize = function () { if (this.chart) this.chart.resize(); };
    function chart(el, build) { return new Chart(el, build); }
    function redrawAll() { registry.forEach(function (c) { c.draw(); }); }
    function resizeAll() { registry.forEach(function (c) { c.resize(); }); }
    window.addEventListener('resize', debounce(resizeAll, 120));
    document.addEventListener('tw-themechange', function () { setTimeout(redrawAll, 0); });
    if (window.matchMedia) {
        var mq = window.matchMedia('(prefers-color-scheme: dark)');
        if (mq.addEventListener) mq.addEventListener('change', function () { setTimeout(redrawAll, 0); });
    }

    function base(P, o) {
        return {
            animation: false,
            textStyle: { fontFamily: P.font },
            grid: { left: 6, right: 18, top: 22, bottom: o.xName ? 26 : 6, containLabel: true },
            tooltip: {
                trigger: 'axis', backgroundColor: P.surface, borderColor: P.grid, borderWidth: 1, padding: [8, 10],
                textStyle: { color: P.ink, fontFamily: P.font, fontSize: 12 }, confine: true,
                extraCssText: 'box-shadow:0 8px 24px rgba(0,0,0,.14);border-radius:10px;',
                axisPointer: { type: 'line', lineStyle: { color: P.axis } }
            },
            xAxis: {
                type: o.xType || 'category', data: o.x, boundaryGap: false, name: o.xName || '', nameLocation: 'middle', nameGap: 24,
                nameTextStyle: { color: P.muted, fontSize: 11 },
                axisLabel: { color: P.muted, fontSize: 11, hideOverlap: true, formatter: o.xFmt },
                axisLine: { lineStyle: { color: P.axis } }, axisTick: { show: false }, splitLine: { show: false },
                min: o.xMin, max: o.xMax
            },
            yAxis: {
                type: 'value', min: o.yMin, max: o.yMax, axisLabel: { color: P.muted, fontSize: 11, formatter: o.yFmt },
                splitLine: { lineStyle: { color: P.grid } }, axisLine: { show: false }, axisTick: { show: false }
            }
        };
    }
    function tipRow(color, value, label, dashed) {
        return '<div style="display:flex;align-items:center;gap:8px;line-height:1.7"><i style="display:inline-block;width:12px;height:0;border-top:2px ' +
            (dashed ? 'dashed ' : 'solid ') + color + '"></i><b style="font-variant-numeric:tabular-nums">' + esc(value) + '</b><span style="opacity:.75">' + esc(label) + '</span></div>';
    }
    function tipBand(color, value, label) {
        return '<div style="display:flex;align-items:center;gap:8px;line-height:1.7"><i style="display:inline-block;width:12px;height:8px;border-radius:2px;background:' +
            color + '"></i><b style="font-variant-numeric:tabular-nums">' + esc(value) + '</b><span style="opacity:.75">' + esc(label) + '</span></div>';
    }
    function markX(P, x, label) {
        return {
            silent: true, symbol: 'none', animation: false,
            lineStyle: { color: P.muted, type: 'solid', width: 1 },
            label: { formatter: label, color: P.ink2, fontSize: 11, position: 'insideEndTop', distance: 4 },
            data: [{ xAxis: x }]
        };
    }
    function diff(lo, hi) { return lo.map(function (v, i) { return Math.max(0, hi[i] - v); }); }

    /**
     * Fan of outcomes over time.
     * c: {x (category names), outer/inner:{lo,hi,hiLabel,loLabel}, mid:{data,label}, steady:{data,label}|null, mark:{x,label}|null,
     *     target:{value,label}|null, yFmt, tipTitle(i), fmt(v)}
     */
    function fanOption(c) {
        return function (P) {
            var col = P.accent, o = base(P, c);
            var outerCol = alpha(col, 0.13), innerCol = alpha(col, 0.24);
            o.series = [
                { type: 'line', data: c.outer.lo, stack: 'o', symbol: 'none', lineStyle: { width: 0 }, silent: true, z: 1 },
                { type: 'line', data: diff(c.outer.lo, c.outer.hi), stack: 'o', symbol: 'none', lineStyle: { width: 0 }, areaStyle: { color: outerCol, opacity: 1 }, silent: true, z: 1 },
                { type: 'line', data: c.inner.lo, stack: 'i', symbol: 'none', lineStyle: { width: 0 }, silent: true, z: 2 },
                { type: 'line', data: diff(c.inner.lo, c.inner.hi), stack: 'i', symbol: 'none', lineStyle: { width: 0 }, areaStyle: { color: innerCol, opacity: 1 }, silent: true, z: 2 },
                { type: 'line', data: c.mid.data, symbol: 'none', lineStyle: { width: 2, color: col, cap: 'round', join: 'round' }, itemStyle: { color: col }, z: 4,
                  markLine: c.mark ? markX(P, c.mark.x, c.mark.label) : undefined }
            ];
            if (c.steady) {
                o.series.push({ type: 'line', data: c.steady.data, symbol: 'none', lineStyle: { width: 1.5, color: P.ink2, type: [5, 4] }, itemStyle: { color: P.ink2 }, z: 3 });
            }
            if (c.target) {
                o.series[4].markLine = {
                    silent: true, symbol: 'none', animation: false,
                    lineStyle: { color: P.claret, type: 'solid', width: 1.5 },
                    label: { formatter: c.target.label, color: P.ink, fontSize: 11, position: 'insideStartTop' },
                    data: [{ yAxis: c.target.value }]
                };
            }
            o.tooltip.formatter = function (ps) {
                var i = ps && ps.length ? ps[0].dataIndex : 0, f = c.fmt;
                var h = '<div style="color:' + P.muted + ';margin-bottom:3px">' + esc(c.tipTitle(i)) + '</div>' +
                    tipBand(outerCol, f(c.outer.hi[i]), c.outer.hiLabel) +
                    tipBand(innerCol, f(c.inner.hi[i]), c.inner.hiLabel) +
                    tipRow(col, f(c.mid.data[i]), c.mid.label) +
                    tipBand(innerCol, f(c.inner.lo[i]), c.inner.loLabel) +
                    tipBand(outerCol, f(c.outer.lo[i]), c.outer.loLabel);
                if (c.steady) h += tipRow(P.ink2, f(c.steady.data[i]), c.steady.label, true);
                if (c.tipExtra) h += c.tipExtra(i);
                return h;
            };
            return o;
        };
    }

    /** One line of chances (0-100) against age, with the plan age marked. c: {x (category names), y, mark:{x, y, label, value}, tipTitle, label} */
    function chanceOption(c) {
        return function (P) {
            var col = P.accent, o = base(P, { x: c.x, yMin: 0, yMax: 100, yFmt: '{value}%', xName: c.xName });
            var s = {
                type: 'line', data: c.y, symbol: 'none', lineStyle: { width: 2, color: col, cap: 'round' }, itemStyle: { color: col },
                areaStyle: { color: alpha(col, 0.10) }, z: 3
            };
            if (c.mark) {
                s.markLine = markX(P, c.mark.x, c.mark.label);
                s.markPoint = {
                    symbol: 'circle', symbolSize: 10, silent: true, animation: false,
                    itemStyle: { color: col, borderColor: P.surface, borderWidth: 2 },
                    label: { show: true, position: 'right', distance: 6, color: P.ink, fontSize: 12, fontWeight: 600, formatter: c.mark.value },
                    data: [{ coord: [c.mark.x, c.mark.y] }]
                };
            }
            o.series = [s];
            o.tooltip.formatter = function (ps) {
                var i = ps && ps.length ? ps[0].dataIndex : 0;
                return '<div style="color:' + P.muted + ';margin-bottom:3px">' + esc(c.tipTitle(i)) + '</div>' + tipRow(col, chance(c.y[i] / 100), c.label);
            };
            return o;
        };
    }

    /** Chance of lasting (y, %) against the fund at retirement (x, rupees). c: {pts:[[x,y]], target:{x,y,label}, fmt, label} */
    function sCurveOption(c) {
        return function (P) {
            var col = P.accent, o = base(P, { xType: 'value', yMin: 0, yMax: 100, yFmt: '{value}%', xFmt: function (v) { return c.fmt(v); },
                xMin: c.pts.length ? c.pts[0][0] : 0, xMax: c.pts.length ? c.pts[c.pts.length - 1][0] : 1, xName: c.xName });
            o.xAxis.splitNumber = 5;
            o.series = [{
                type: 'line', data: c.pts, symbol: 'none', lineStyle: { width: 2, color: col, cap: 'round' }, itemStyle: { color: col },
                areaStyle: { color: alpha(col, 0.10) }, z: 3,
                markPoint: c.target ? {
                    symbol: 'circle', symbolSize: 10, silent: true, animation: false,
                    itemStyle: { color: col, borderColor: P.surface, borderWidth: 2 },
                    label: { show: true, position: 'left', distance: 8, color: P.ink, fontSize: 12, fontWeight: 600, formatter: c.target.label },
                    data: [{ coord: [c.target.x, c.target.y] }]
                } : undefined,
                markLine: c.target ? {
                    silent: true, symbol: 'none', animation: false, lineStyle: { color: P.muted, type: 'solid', width: 1 }, label: { show: false },
                    data: [[{ coord: [c.target.x, 0] }, { coord: [c.target.x, c.target.y] }]]
                } : undefined
            }];
            o.tooltip.formatter = function (ps) {
                var p = ps && ps.length ? ps[0].value : null;
                if (!p) return '';
                return '<div style="color:' + P.muted + ';margin-bottom:3px">With ' + esc(c.fmt(p[0], true)) + ' at retirement</div>' + tipRow(col, chance(p[1] / 100), c.label);
            };
            return o;
        };
    }

    window.RetireUI = {
        money: money, inr: inr, inrFull: inrFull, pct: pct, signed: signed, chance: chance, esc: esc, parseAmount: parseAmount,
        $: $, bindNum: bindNum, bindAmount: bindAmount, bindSeg: bindSeg, bindSelect: bindSelect, bindCheck: bindCheck,
        readHash: readHash, writeHash: writeHash, hashOf: hashOf, copyLink: copyLink, modeSwitch: modeSwitch, debounce: debounce, csvDownload: csvDownload, layout: layout,
        allocation: allocation, assumptions: assumptions, mixInputs: mixInputs, statsOf: statsOf, presetOf: presetOf, equityShare: equityShare,
        chart: chart, fanOption: fanOption, chanceOption: chanceOption, sCurveOption: sCurveOption, resizeAll: resizeAll, alpha: alpha, tile: tile,
        perText: perText, incomeAlert: incomeAlert, tips: tips
    };
})();
