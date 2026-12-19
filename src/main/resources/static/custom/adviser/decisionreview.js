/*
 * /adviser/decisionreview: past buys and sells of a composite's model portfolio and how the stock moved
 * afterwards against an index, from /adviser/api/getmodeldecisions/{compositeid}?index=... (adviser login only).
 * The API gives moves in percent; CsTable.pct wants fractions.
 */
(function () {
    'use strict';
    var $ = function (id) { return document.getElementById(id); };
    var T = window.CsTable, esc = T.esc;
    var D = null, side = 'ALL', view = 'stock';
    var COLS = ['1M', '3M', '6M', '1Y', '2Y', '3Y', 'ToDate'];
    var LABELS = { '1M': 'after 1M', '3M': 'after 3M', '6M': 'after 6M', '1Y': 'after 1Y', '2Y': 'after 2Y', '3Y': 'after 3Y', ToDate: 'since then' };

    function p(v) { return T.isNum(v) ? T.pct(v / 100) : ''; }

    function getJson(url) {
        return fetch(url, { credentials: 'same-origin' }).then(function (r) { if (!r.ok) throw new Error(r.status); return r.json(); });
    }

    function table() {
        var list = (D.decisions || []).filter(function (d) { return side === 'ALL' || d.side === side; });
        if (!list.length) { $('dr-table').innerHTML = '<p class="cs-note">Nothing to show.</p>'; return; }
        var h = '<table class="cs-table"><thead><tr><th class="l">Date</th><th class="l">Side</th><th class="l">Stock</th>' +
            '<th>Quantity</th><th>Amount (₹)</th><th>Close</th>';
        COLS.forEach(function (c) { h += '<th>' + LABELS[c] + '</th>'; });
        h += '</tr></thead><tbody>';
        list.forEach(function (d) {
            h += '<tr><td class="l">' + esc(T.day ? T.day(d.date) : d.date) + '</td>' +
                '<td class="l"><span class="dr-side dr-' + d.side + '">' + d.side + '</span></td>' +
                '<td class="l"><a href="/public/stockanalysis/' + encodeURIComponent(d.ticker) + '" target="_blank" rel="noopener"><b>' +
                esc(d.name) + '</b></a> <span class="cs-note">' + esc(d.ticker) + '</span>' +
                (d.note ? ' <span class="cs-note tw-neg">' + esc(d.note) + '</span>' : '') + '</td>' +
                '<td>' + T.num(d.quantity) + '</td><td>' + T.num(d.amount) + '</td><td>' + T.num(d.price, 2) + '</td>';
            COLS.forEach(function (c) {
                var m = (d.moves || {})[c];
                if (!m) { h += '<td class="cs-note">–</td>'; return; }
                var v = view === 'excess' ? m.excess : m.stock;
                // stock view: a buy was right if the stock rose afterwards, a sell if it fell; index view: the API's verdict
                var good = view === 'excess' ? m.good : (d.side === 'BUY' ? m.stock > 0 : m.stock < 0);
                var cls = good === true ? 'dr-good' : good === false ? 'dr-bad' : '';
                var tip = 'Stock ' + p(m.stock) + (T.isNum(m.index) ? ' · ' + D.index + ' ' + p(m.index) + ' · difference ' + p(m.excess) : '');
                h += '<td><span class="dr-cell ' + cls + '" title="' + esc(tip) + '">' + (T.isNum(v) ? p(v) : p(m.stock)) + '</span></td>';
            });
            h += '</tr>';
        });
        $('dr-table').innerHTML = h + '</tbody></table>';
    }

    function load() {
        var id = $('dr-composite').value, ix = $('dr-index').value;
        if (!id) return;
        $('dr-table').innerHTML = '<p class="cs-note">Loading…</p>';
        getJson('/adviser/api/getmodeldecisions/' + id + '?index=' + encodeURIComponent(ix))
            .then(function (data) {
                D = data;
                $('dr-asof').textContent = D.asOf ? 'Prices to ' + (T.day ? T.day(D.asOf) : D.asOf) : '';
                table();
            })
            .catch(function (e) {
                $('dr-table').innerHTML = '<p class="cs-note">Could not load the decisions (' + esc(e.message) + ').</p>';
            });
    }

    function seg(id, set) {
        $(id).addEventListener('click', function (ev) {
            var b = ev.target.closest('button');
            if (!b) return;
            Array.prototype.forEach.call($(id).querySelectorAll('button'), function (x) { x.classList.toggle('on', x === b); });
            set(b.getAttribute('data-v'));
            if (D) table();
        });
    }
    seg('dr-side', function (v) { side = v; });
    seg('dr-view', function (v) { view = v; });

    var savedIx = sessionStorage.getItem('decisionreview.index');
    if (savedIx) $('dr-index').value = savedIx;
    $('dr-index').addEventListener('change', function () { sessionStorage.setItem('decisionreview.index', $('dr-index').value); load(); });

    getJson('/adviser/api/getmodelportfolios')
        .then(function (models) {
            var list = (models || []).filter(function (m) { return m.modelStatus === 'Active'; });
            var sel = $('dr-composite');
            sel.innerHTML = list.map(function (m) { return '<option value="' + m.compositeid + '">' + esc(m.name) + '</option>'; }).join('');
            if (!list.length) { $('dr-table').innerHTML = '<p class="cs-note">No composite has an active model portfolio yet.</p>'; return; }
            var saved = sessionStorage.getItem('modelperformance.compositeid');
            if (saved && list.some(function (m) { return String(m.compositeid) === saved; })) sel.value = saved;
            sel.addEventListener('change', function () { sessionStorage.setItem('modelperformance.compositeid', sel.value); load(); });
            load();
        })
        .catch(function () {
            $('dr-table').innerHTML = '<p class="cs-note">Could not load the composites (are you signed in as the adviser?).</p>';
        });
})();
