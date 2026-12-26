/*
 * /public/stockanalysis/{ticker} — chart-first stock page (Apache ECharts 5).
 *   Price:        /public/api/getstockohlc/{t}     (nse_price_history); result-day markers from the
 *                 "Result Date" rows in /public/api/getstockfinancials/{t}
 *   Details:      /public/api/getstockdetails/{t}  (sector, market cap, ratios)
 *   Fundamentals: /public/api/getstockpnl/{t}, /public/api/getstockquarter/{t}
 *   Consensus:    /public/api/getconsensus/{t}     (yahoo_consensus)
 *   Brokers:      /public/api/getbrokerestimates/{t}, /public/api/getbrokerpeers/{t}  (AnalystViewTracker.xlsx)
 *   Indices:      /public/api/home/markets          (Yahoo, delayed)
 */
(function () {
    'use strict';
    var root = document.getElementById('sa');
    if (!root || !window.echarts) return;
    var TICKER = root.getAttribute('data-ticker');

    // ---------- helpers ----------
    var $ = function (id) { return document.getElementById(id); };
    var MON = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    function css(name) { return getComputedStyle(document.documentElement).getPropertyValue(name).trim(); }
    function pal() {
        return {
            ink: css('--ink'), ink2: css('--ink2'), muted: css('--muted'), grid: css('--grid'), axis: css('--axis'),
            surface: css('--surface'), page: css('--page'), s1: css('--s1'), s2: css('--s2'), s3: css('--s3'), s4: css('--s4'),
            pos: css('--pos'), neg: css('--neg'), accent: css('--accent') || css('--s1'),
            font: css('--font') || 'Inter, system-ui, sans-serif'
        };
    }
    function parseD(s) { var p = s.split('-'); return new Date(+p[0], +p[1] - 1, +p[2]); }
    function fmtD(s) { var d = parseD(s); return d.getDate() + ' ' + MON[d.getMonth()] + ' ' + d.getFullYear(); }
    function fmtShort(s) { var d = parseD(s); return MON[d.getMonth()] + ' ' + String(d.getFullYear()).slice(2); }
    function num(v, dp) {
        if (v == null || isNaN(v)) return '–';
        return Number(v).toLocaleString('en-IN', { minimumFractionDigits: dp || 0, maximumFractionDigits: dp || 0 });
    }
    function px(v) { return v == null ? '–' : '₹' + num(v, v < 100 ? 2 : (v < 1000 ? 1 : 0)); }
    function pct(v, dp) { if (v == null || !isFinite(v)) return '–'; return (v > 0 ? '+' : '') + (v * 100).toFixed(dp == null ? 1 : dp) + '%'; }
    function cls(v) { return v > 0 ? 'tw-pos' : (v < 0 ? 'tw-neg' : ''); }
    function cr(v) {
        if (v == null || isNaN(v)) return '–';
        var a = Math.abs(v);
        if (a >= 100000) return '₹' + num(v / 100000, 2) + ' L Cr';
        return '₹' + num(v, 0) + ' Cr';
    }
    function compact(v) {
        var a = Math.abs(v);
        if (a >= 1e7) return (v / 1e7).toFixed(a >= 1e8 ? 0 : 1) + ' Cr';
        if (a >= 1e5) return (v / 1e5).toFixed(a >= 1e6 ? 0 : 1) + ' L';
        if (a >= 1e3) return (v / 1e3).toFixed(0) + 'K';
        return String(Math.round(v));
    }
    function axisNum(v) {
        var a = Math.abs(v);
        if (a >= 100000) return num(v / 1000, 0) + 'K';
        return num(v, a < 10 && a !== 0 ? 1 : 0);
    }
    function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return '&#' + c.charCodeAt(0) + ';'; }); }
    function getJSON(url) {
        return fetch(url).then(function (r) { if (!r.ok) throw new Error(r.status + ' ' + url); return r.json(); });
    }
    function tile(label, value, sub, valueCls) {
        return '<div class="tw-tile"><div class="tl">' + esc(label) + '</div><div class="tv ' + (valueCls || '') + '">' + value +
            '</div>' + (sub ? '<div class="ts">' + sub + '</div>' : '') + '</div>';
    }
    function empty(el, msg) { el.innerHTML = '<div class="sa-empty">' + esc(msg) + '</div>'; }
    function baseText(P) { return { color: P.muted, fontFamily: P.font, fontSize: 11 }; }
    function tooltipBase(P) {
        return {
            backgroundColor: P.surface, borderColor: P.grid, borderWidth: 1, padding: [8, 10],
            textStyle: { color: P.ink, fontFamily: P.font, fontSize: 12 },
            extraCssText: 'box-shadow:0 8px 24px rgba(0,0,0,.14);border-radius:10px;'
        };
    }
    function alpha(hex, a) {
        var h = hex.replace('#', '');
        if (h.length === 3) h = h.replace(/./g, '$&$&');
        var n = parseInt(h, 16);
        return 'rgba(' + (n >> 16 & 255) + ',' + (n >> 8 & 255) + ',' + (n & 255) + ',' + a + ')';
    }

    var charts = {};
    function chart(id) {
        var el = $(id);
        if (!charts[id] || charts[id].isDisposed()) charts[id] = echarts.init(el, null, { renderer: 'canvas' });
        return charts[id];
    }
    window.addEventListener('resize', function () { Object.keys(charts).forEach(function (k) { charts[k].resize(); }); });

    // ---------- state ----------
    var S = { ohlc: null, details: null, pnl: null, qtr: null, cons: null, range: '1Y', period: 'A', wbPeriod: 'Q', stKind: 'incomeA',
              sel: null, pending: null, drag: null, res: true, mcap: true };

    // =====================================================================
    // Price chart
    // =====================================================================
    function sliceRange() {
        var d = S.ohlc.d, n = d.length;
        if (!n) return { from: 0, to: -1 };
        if (S.range === 'MAX') return { from: 0, to: n - 1 };
        var last = parseD(d[n - 1]);
        var months = { '1M': 1, '6M': 6, '1Y': 12, '3Y': 36, '5Y': 60 }[S.range];
        var start = new Date(last.getFullYear(), last.getMonth() - months, last.getDate());
        var i = 0;
        while (i < n - 1 && parseD(d[i]) < start) i++;
        return { from: i, to: n - 1 };
    }

    function viewData() {
        var r = sliceRange(), o = S.ohlc;
        return {
            from: r.from,
            d: o.d.slice(r.from, r.to + 1), o: o.o.slice(r.from, r.to + 1), h: o.h.slice(r.from, r.to + 1),
            l: o.l.slice(r.from, r.to + 1), c: o.c.slice(r.from, r.to + 1), v: o.v.slice(r.from, r.to + 1)
        };
    }

    // ---------- result days: "Result Date" rows of the result workbook (quarterly and annual blocks) ----------
    /** [{date, q: 'FY27Q2', a: 'FY26'}] by date. A date that is not 1-200 days after its period end (typed with
     *  the wrong year) is left out. Q4 and annual results declared together share one entry. */
    function resultDays() {
        var F = S.fin, by = {};
        if (!F) return [];
        [['quarterly', 'q'], ['annual', 'a']].forEach(function (pk) {
            var s = F[pk[0]] || {}, d = s.d || [], rd = s.resultDate || [], lab = s.label || [];
            for (var k = 0; k < d.length; k++) {
                var r = rd[k];
                if (!r) continue;
                var lag = (parseD(r) - parseD(d[k])) / 864e5;
                if (!(lag > 0 && lag <= 200)) continue;
                (by[r] || (by[r] = { date: r }))[pk[1]] = lab[k];
            }
        });
        return Object.keys(by).sort().map(function (k) { return by[k]; });
    }
    var RES_COLOR = '#8e5bf0';   // result-day markers (also .sa-res-ico in stockanalysis.css)
    function resultText(e) { return e.q ? e.q + ' result' + (e.a ? ' (' + e.a + ' annual)' : '') : e.a + ' annual result'; }
    function lowerBound(a, x) {   // first index with a[i] >= x (ISO dates sort as text)
        var lo = 0, hi = a.length;
        while (lo < hi) { var m = (lo + hi) >> 1; if (a[m] < x) lo = m + 1; else hi = m; }
        return lo;
    }
    /** Result days in the view, keyed by view index: each sits on the first trading day on or after the date. */
    function resultMarks(V) {
        var out = {}, D = S.ohlc.d;
        if (!S.res) return out;
        resultDays().forEach(function (e) {
            var j = lowerBound(D, e.date);
            if (j >= D.length || (parseD(D[j]) - parseD(e.date)) / 864e5 > 7) return;   // no close near it
            var i = j - V.from;
            if (i < 0 || i >= V.d.length) return;
            out[i] = Object.assign(out[i] || {}, e);
        });
        return out;
    }

    // ---------- market cap: close x the workbook's share count for that fiscal year ----------
    /** {FY26: shares in crore} from the annual "Wt. Avg. Shares" row; the running FY from the quarterly block */
    function sharesByFy() {
        var F = S.fin || {}, m = {};
        [F.annual, F.quarterly].forEach(function (s) {
            if (!s || !s.shares) return;
            s.label.forEach(function (l, k) { var fy = l.slice(0, 4), v = s.shares[k]; if (v > 0 && m[fy] == null) m[fy] = v; });
        });
        return m;
    }
    /** daily market cap (Rs crore) for the view, or null when no share count is known */
    function mcapSeries(V) {
        var m = sharesByFy(), keys = Object.keys(m).sort(), now = sharesCr();
        if (!keys.length && !now) return null;
        var cache = {};
        function sharesFor(d) {
            var fy = fyLabel(d);
            if (cache[fy] != null) return cache[fy];
            var v = m[fy];
            if (v == null && keys.length) v = m[fy < keys[0] ? keys[0] : keys[keys.length - 1]];   // nearest year
            if (v == null) v = now;
            return (cache[fy] = v);
        }
        return V.c.map(function (c, i) { return c * sharesFor(V.d[i]); });
    }
    function kcr(v) { return '₹' + num(v / 1000, v < 10000 ? 1 : 0) + 'K Cr'; }

    function renderPrice() {
        var el = $('sa-price-chart');
        if (!S.ohlc || !S.ohlc.d.length) { empty(el, 'No NSE price history for ' + TICKER + '.'); $('sa-readout').innerHTML = '&#160;'; return; }
        var P = pal(), V = viewData(), n = V.d.length;
        attachIndex(V);
        S.view = V;
        var cmp = !!V.ix;                                   // compare mode: both lines as % return from range start
        var yv = function (i) { return cmp ? V.c[i] / V.c[0] - 1 : V.c[i]; };
        var first = V.c[0], last = V.c[n - 1], up = last >= first;
        var lineCol = up ? P.pos : P.neg;
        var sel = S.sel;
        var selUp = sel ? V.c[sel[1]] >= V.c[sel[0]] : up;
        var selCol = selUp ? P.pos : P.neg;
        var M = resultMarks(V), mI = Object.keys(M).map(Number), at = {};
        V.d.forEach(function (d, k) { at[d] = k; });
        var mc = !cmp && S.mcap ? mcapSeries(V) : null;     // market cap line on its own right-hand axis

        var volColors = V.c.map(function (c, i) { return (i === 0 ? c >= V.o[i] : c >= V.c[i - 1]) ? alpha(P.pos, .45) : alpha(P.neg, .45); });
        var mainSeries, extraSeries = [];
        if (cmp) {
            mainSeries = {
                name: TICKER, type: 'line', xAxisIndex: 0, yAxisIndex: 0, data: V.c.map(function (_, i) { return yv(i); }),
                showSymbol: false, lineStyle: { width: 2, color: lineCol }, itemStyle: { color: lineCol }, emphasis: { disabled: true }
            };
            extraSeries.push({
                name: V.ixName, type: 'line', xAxisIndex: 0, yAxisIndex: 0, showSymbol: false, emphasis: { disabled: true },
                data: V.ix.map(function (v) { return v == null ? null : v / V.ix0 - 1; }), connectNulls: true,
                lineStyle: { width: 1.6, color: P.ink2, type: [5, 3] }, itemStyle: { color: P.ink2 }, z: 1
            });
        } else {
            mainSeries = {
                name: 'Price', type: 'line', xAxisIndex: 0, yAxisIndex: 0, data: V.c, showSymbol: false, symbolSize: 7,
                lineStyle: { width: 2, color: lineCol }, itemStyle: { color: lineCol },
                areaStyle: { color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
                    { offset: 0, color: alpha(lineCol, .22) }, { offset: 1, color: alpha(lineCol, 0) }]) },
                emphasis: { disabled: true }
            };
        }
        // selection overlay
        var a = sel ? sel : (S.pending != null ? [S.pending, S.pending] : null);
        if (a) {
            mainSeries.markArea = sel ? {
                silent: true, itemStyle: { color: alpha(selCol, .10) },
                data: [[{ xAxis: V.d[a[0]] }, { xAxis: V.d[a[1]] }]]
            } : undefined;
            mainSeries.markLine = {
                silent: true, symbol: 'none', label: { show: false },
                lineStyle: { color: sel ? selCol : P.ink2, type: 'solid', width: 1 },
                data: (sel ? [a[0], a[1]] : [a[0]]).map(function (i) { return { xAxis: V.d[i] }; })
            };
            mainSeries.markPoint = {
                silent: true, symbol: 'circle', symbolSize: 9,
                itemStyle: { color: sel ? selCol : P.ink2, borderColor: P.surface, borderWidth: 2 }, label: { show: false },
                data: (sel ? [a[0], a[1]] : [a[0]]).map(function (i) { return { coord: [V.d[i], yv(i)] }; })
            };
        }
        // result days: ▲ on the price line (larger for annual results)
        var markSeries = [];
        if (mc) markSeries.push({
            name: 'MCap', type: 'line', xAxisIndex: 0, yAxisIndex: 2, data: mc, showSymbol: false, z: 3,
            lineStyle: { width: 1.3, color: P.s4, type: [5, 3], opacity: .9 }, itemStyle: { color: P.s4 }, emphasis: { disabled: true }
        });
        if (mI.length) markSeries.push({
            name: 'Results', type: 'scatter', xAxisIndex: 0, yAxisIndex: 0, silent: true, z: 6, symbol: 'triangle',
            // violet: stands apart from both the green and the red price line, in light and dark themes
            itemStyle: { color: RES_COLOR, borderColor: P.surface, borderWidth: 1.5, shadowBlur: 4, shadowColor: 'rgba(0,0,0,.35)' },
            data: mI.map(function (i) { return { value: [V.d[i], yv(i)], symbolSize: M[i].a ? 18 : 14 }; })
        });

        var c = chart('sa-price-chart');
        c.setOption({
            animation: false,
            textStyle: { fontFamily: P.font },
            axisPointer: { link: [{ xAxisIndex: 'all' }], lineStyle: { color: P.axis }, label: { backgroundColor: P.ink2 } },
            tooltip: Object.assign(tooltipBase(P), {
                trigger: 'axis', confine: true, axisPointer: { type: 'line', lineStyle: { color: P.axis } },
                formatter: function (ps) {
                    var i = at[ps[0].axisValue];
                    if (i == null) i = ps[0].dataIndex;
                    var chg = i > 0 ? V.c[i] / V.c[i - 1] - 1 : null;
                    var m = M[i];
                    var s = (m ? '<div style="font-weight:600;color:' + P.accent + ';margin-bottom:2px">▲ ' + esc(resultText(m)) + '</div>' : '') +
                        '<div style="font-weight:600;margin-bottom:4px">' + fmtD(V.d[i]) + '</div>';
                    s += 'Close <b>' + px(V.c[i]) + '</b>';
                    if (chg != null) s += ' <span style="color:' + (chg >= 0 ? P.pos : P.neg) + '">' + pct(chg, 2) + '</span>';
                    if (mc && mc[i] != null) s += '<br/><span style="color:' + P.s4 + '">●</span> MCap <b>' + kcr(mc[i]) + '</b>';
                    if (cmp) {
                        var rs = V.c[i] / V.c[0] - 1, ri = V.ix[i] != null ? V.ix[i] / V.ix0 - 1 : null;
                        s += '<br/>Since ' + fmtD(V.d[0]) + ': ' + TICKER + ' <b style="color:' + (rs >= 0 ? P.pos : P.neg) + '">' + pct(rs, 1) + '</b>' +
                            (ri != null ? ' · ' + V.ixName + ' <b>' + pct(ri, 1) + '</b>' : '');
                    }
                    s += '<br/><span style="color:' + P.muted + '">Volume ' + compact(V.v[i]) + '</span>';
                    return s;
                }
            }),
            // with the market cap line the price axis moves to the left and MCap (K Cr) takes the right
            grid: [{ left: mc ? 58 : 8, right: 64, top: mc ? 24 : 10, height: mc ? '66%' : '70%' },
                   { left: mc ? 58 : 8, right: 64, top: '80%', bottom: 26 }],
            xAxis: [
                { type: 'category', data: V.d, boundaryGap: false, axisLine: { lineStyle: { color: P.axis } },
                  axisTick: { show: false }, axisLabel: { show: false }, splitLine: { show: false } },
                { type: 'category', gridIndex: 1, data: V.d, boundaryGap: false, axisLine: { lineStyle: { color: P.axis } },
                  axisTick: { show: false }, splitLine: { show: false },
                  axisLabel: Object.assign(baseText(P), { hideOverlap: true,
                      formatter: function (s) { return n <= 40 ? fmtD(s).replace(/ \d{4}$/, '') : fmtShort(s); } }) }
            ],
            yAxis: [
                { scale: true, position: mc ? 'left' : 'right', splitNumber: 5,
                  name: mc ? 'Price ₹' : '', nameTextStyle: Object.assign(baseText(P), { align: 'left' }),
                  axisLabel: Object.assign(baseText(P), { formatter: cmp ? function (v) { return (v > 0 ? '+' : '') + Math.round(v * 100) + '%'; } : axisNum }),
                  splitLine: { lineStyle: { color: P.grid } }, axisLine: { show: false } },
                { gridIndex: 1, position: 'right', splitNumber: 2, axisLabel: Object.assign(baseText(P), { formatter: compact }),
                  splitLine: { show: false }, axisLine: { show: false } },
                { gridIndex: 0, scale: true, position: 'right', splitNumber: 5, show: !!mc,
                  name: 'MCap K Cr', nameTextStyle: Object.assign(baseText(P), { color: P.s4, align: 'right' }),
                  axisLabel: Object.assign(baseText(P), { color: P.s4, formatter: function (v) { return num(v / 1000, v < 10000 ? 1 : 0); } }),
                  splitLine: { show: false }, axisLine: { show: false } }
            ],
            series: extraSeries.concat([
                mainSeries,
                { name: 'Volume', type: 'bar', xAxisIndex: 1, yAxisIndex: 1, barCategoryGap: '20%', large: n > 600,
                  data: V.v.map(function (v, i) { return { value: v, itemStyle: { color: volColors[i] } }; }) }
            ], markSeries)
        }, true);
        renderReadout();
    }

    // ---------- index comparison ----------
    var INDEX_NAMES = { NIFTY: 'NIFTY 50', BSEMidCap: 'BSE Midcap', BSESmallCap: 'BSE Smallcap', NIFTY200: 'NIFTY 200' };
    S.idx = {};
    /** Aligns the chosen index to the visible trading days (last level on or before each day). */
    function attachIndex(V) {
        var I = S.cmp && S.idx[S.cmp];
        if (!I || !I.d.length) return;
        var out = [], j = 0, lastV = null;
        for (var i = 0; i < V.d.length; i++) {
            while (j < I.d.length && I.d[j] <= V.d[i]) { lastV = I.v[j]; j++; }
            out.push(lastV);
        }
        var base = null;
        for (var k = 0; k < out.length; k++) if (out[k] != null) { base = out[k]; break; }
        if (base == null) return;
        for (var m = 0; m < out.length && out[m] == null; m++) out[m] = base;
        V.ix = out; V.ix0 = base; V.ixName = INDEX_NAMES[S.cmp] || S.cmp;
    }
    function onCompare() {
        var k = S.cmp;
        if (!k || S.idx[k]) { renderPrice(); return; }
        getJSON('/public/api/getindexhistory/' + encodeURIComponent(k))
            .then(function (r) { S.idx[k] = r; }).catch(function () { S.idx[k] = { d: [], v: [] }; })
            .then(renderPrice);
    }

    function renderReadout() {
        var V = S.view, el = $('sa-readout');
        if (!V || !V.d.length) return;
        var n = V.d.length;
        function span(i, j, label) {
            var r = V.c[j] / V.c[i] - 1, abs = V.c[j] - V.c[i];
            var days = Math.round((parseD(V.d[j]) - parseD(V.d[i])) / 864e5);
            var cagr = days > 400 ? Math.pow(V.c[j] / V.c[i], 365 / days) - 1 : null;
            return (label ? '<span>' + label + '</span>' : '') +
                '<span class="big ' + cls(r) + '">' + pct(r, 2) + '</span>' +
                '<span class="' + cls(abs) + '">' + (abs >= 0 ? '+' : '−') + px(Math.abs(abs)) + '</span>' +
                '<span><b>' + fmtD(V.d[i]) + '</b> ' + px(V.c[i]) + ' → <b>' + fmtD(V.d[j]) + '</b> ' + px(V.c[j]) + '</span>' +
                '<span>' + num(days) + ' days' + (cagr != null ? ' · CAGR <b class="' + cls(cagr) + '">' + pct(cagr, 1) + '</b>' : '') + '</span>' +
                benchmark(i, j, r);
        }
        function benchmark(i, j, r) {
            if (!V.ix || V.ix[i] == null || V.ix[j] == null) return '';
            var ri = V.ix[j] / V.ix[i] - 1, diff = r - ri;
            return '<span>' + V.ixName + ' <b class="' + cls(ri) + '">' + pct(ri, 2) + '</b> · ' +
                (diff >= 0 ? 'outperformed' : 'underperformed') + ' by <b class="' + cls(diff) + '">' + Math.abs(diff * 100).toFixed(1) + ' pp</b></span>';
        }
        if (S.sel) {
            var i = Math.min(S.sel[0], S.sel[1]), j = Math.max(S.sel[0], S.sel[1]);
            el.innerHTML = span(i, j, '<i class="fa fa-arrows-h"></i> Selected') +
                '<button class="x" type="button" id="sa-clear" title="Clear selection (Esc)">✕ Clear</button>';
            $('sa-clear').onclick = clearSel;
        } else if (S.pending != null) {
            el.innerHTML = '<span><i class="fa fa-crosshairs"></i> Start: <b>' + fmtD(V.d[S.pending]) + '</b> ' + px(V.c[S.pending]) +
                '</span><span class="tw-muted">Click a second point to measure the return.</span>' +
                '<button class="x" type="button" id="sa-clear">✕ Cancel</button>';
            $('sa-clear').onclick = clearSel;
        } else {
            el.innerHTML = span(0, n - 1, '<b>' + (S.range === 'MAX' ? 'Max' : S.range) + '</b>');
        }
    }

    function clearSel() { S.sel = null; S.pending = null; S.drag = null; renderPrice(); }

    function idxAt(c, x) {
        var V = S.view; if (!V) return null;
        var v = c.convertFromPixel({ xAxisIndex: 0 }, x);
        if (v == null || isNaN(v)) return null;
        return Math.max(0, Math.min(V.d.length - 1, Math.round(v)));
    }
    function inPlot(c, e) { return c.containPixel({ gridIndex: 0 }, [e.offsetX, e.offsetY]) || c.containPixel({ gridIndex: 1 }, [e.offsetX, e.offsetY]); }

    function bindMeasure() {
        var c = chart('sa-price-chart'), zr = c.getZr();
        zr.on('mousedown', function (e) {
            if (!S.view || !inPlot(c, e)) return;
            var i = idxAt(c, e.offsetX); if (i == null) return;
            S.drag = { start: i, x: e.offsetX, moved: false };
        });
        zr.on('mousemove', function (e) {
            if (!S.drag) return;
            if (Math.abs(e.offsetX - S.drag.x) < 6 && !S.drag.moved) return;
            var i = idxAt(c, e.offsetX); if (i == null) return;
            S.drag.moved = true; S.pending = null;
            var next = [Math.min(S.drag.start, i), Math.max(S.drag.start, i)];
            if (next[0] === next[1]) return;
            if (!S.sel || S.sel[0] !== next[0] || S.sel[1] !== next[1]) { S.sel = next; renderPrice(); }
        });
        function up(e) {
            if (!S.drag) return;
            var d = S.drag; S.drag = null;
            if (d.moved) return;                         // drag finished; selection already shown
            var i = d.start;                             // a click: two clicks make a selection
            if (S.pending == null || S.sel) { S.sel = null; S.pending = i; }
            else if (i !== S.pending) { S.sel = [Math.min(S.pending, i), Math.max(S.pending, i)]; S.pending = null; }
            renderPrice();
        }
        zr.on('mouseup', up);
        zr.on('globalout', function () { if (S.drag && S.drag.moved) S.drag = null; });
        document.addEventListener('keydown', function (e) { if (e.key === 'Escape' && (S.sel || S.pending != null)) clearSel(); });
    }

    function bindSeg(id, attr, key, cb) {
        $(id).addEventListener('click', function (e) {
            var b = e.target.closest('button'); if (!b) return;
            Array.prototype.forEach.call(this.querySelectorAll('button'), function (x) { x.classList.toggle('on', x === b); });
            S[key] = b.getAttribute(attr); cb();
        });
    }

    // =====================================================================
    // Header + tiles
    // =====================================================================
    function renderHeader() {
        var D = S.details, O = S.ohlc;
        if (D) {
            if (D.name) $('sa-name').textContent = D.name;
            var crumbs = [D.sectorNameDisplay, D.industryNameDisplay, D.subIndustryNameDisplay].filter(Boolean);
            $('sa-crumbs').textContent = crumbs.join('  ›  ') || ' ';
            var idx = D.includedIndexName || (D.isNifty50 ? 'NIFTY 50' : '');
            if (idx) { $('sa-index').hidden = false; $('sa-index').textContent = idx; }
        }
        if (S.live) renderLive();
        else if (O && O.d.length) {
            var n = O.d.length, last = O.c[n - 1], prev = n > 1 ? O.c[n - 2] : null;
            $('sa-price').textContent = px(last);
            if (prev) {
                var ch = last - prev, r = last / prev - 1;
                $('sa-chg').className = 'sa-chg ' + cls(ch);
                $('sa-chg').textContent = (ch >= 0 ? '+' : '−') + px(Math.abs(ch)).replace('₹', '₹') + '  (' + pct(r, 2) + ')  1D';
            }
            $('sa-asof').textContent = 'NSE close · ' + fmtD(O.d[n - 1]);
        }
        syncSticky();
        renderTiles();
    }

    // ---------- pinned company bar: copies the header's name and price; shown once the header scrolls away ----------
    function syncSticky() {
        $('sa-st-name').textContent = $('sa-name').textContent;
        $('sa-st-p').textContent = $('sa-price').textContent;
        var c = $('sa-chg'), up = c.classList.contains('up') || c.classList.contains('tw-pos'),
            down = c.classList.contains('down') || c.classList.contains('tw-neg');
        $('sa-st-c').textContent = c.textContent.replace(/\s+1D$/, '');
        $('sa-st-c').className = 'sa-st-c ' + (up ? 'tw-pos' : (down ? 'tw-neg' : ''));
    }
    var stickyHead = document.querySelector('.sa-head'), stickyQueued = false;
    function placeSticky() {
        stickyQueued = false;
        $('sa-sticky').classList.toggle('sa-on', stickyHead.getBoundingClientRect().bottom < 64);
    }
    window.addEventListener('scroll', function () {   // capture: also catches a scrolling container
        if (!stickyQueued) { stickyQueued = true; setTimeout(placeSticky, 30); }
    }, true);
    window.addEventListener('resize', placeSticky);
    placeSticky();

    // ---------- current market price (delayed, display only): /public/api/getlivequotes ----------
    function renderLive() {
        var q = S.live, up = q.ch > 0, down = q.ch < 0;
        $('sa-price').textContent = px(q.p);
        $('sa-chg').className = 'sa-chg sa-chg-live ' + (up ? 'up' : (down ? 'down' : ''));
        $('sa-chg').textContent = (up ? '▲ +' : (down ? '▼ −' : '')) + px(Math.abs(q.ch)) + '  (' + pct(q.r, 2) + ')';
        var t = q.t ? new Date(q.t * 1000) : null, when = '';
        if (t) {
            try {
                when = t.toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit', hour12: true, timeZone: 'Asia/Kolkata' });
            } catch (e) { when = t.getDate() + ' ' + MON[t.getMonth()]; }
        }
        $('sa-asof').innerHTML = '<span class="sa-live-dot"></span>CMP (delayed)' + (when ? ' · ' + esc(when) : '') +
            ' · prev close ' + esc(px(q.pc));
        syncSticky();
    }
    function loadLive() {
        if (document.hidden) return;
        getJSON('/public/api/getlivequotes?t=' + encodeURIComponent(TICKER)).then(function (r) {
            var q = r && r[TICKER];
            if (q && q.p > 0) { S.live = q; renderLive(); }
        }).catch(function () {});
    }

    function renderTiles() {
        var D = S.details, O = S.ohlc, html = '';
        var dd = D && D.dailyDataS;
        if (dd) {
            html += tile('Market cap', cr(dd.marketCap), D.marketcapRank ? 'Rank ' + D.marketcapRank : '');
            html += tile('P/E (TTM)', dd.peTtm ? num(dd.peTtm, 1) + '×' : '–', dd.historicalPe3years ? '3Y avg ' + num(dd.historicalPe3years, 1) + '×' : '');
            html += tile('P/B', dd.pbTtm ? num(dd.pbTtm, 1) + '×' : '–', '');
            html += tile('ROCE', dd.roce != null ? num(dd.roce, 1) + '%' : '–', dd.avgRoce3years != null ? '3Y avg ' + num(dd.avgRoce3years, 1) + '%' : '');
            html += tile('ROE', dd.roe != null ? num(dd.roe, 1) + '%' : '–', dd.avgRoe3years != null ? '3Y avg ' + num(dd.avgRoe3years, 1) + '%' : '');
        }
        if (O && O.d.length) {
            var n = O.d.length, lastD = parseD(O.d[n - 1]);
            var yAgo = new Date(lastD.getFullYear() - 1, lastD.getMonth(), lastD.getDate());
            var hi = -Infinity, lo = Infinity;
            for (var i = n - 1; i >= 0 && parseD(O.d[i]) >= yAgo; i--) { hi = Math.max(hi, O.h[i]); lo = Math.min(lo, O.l[i]); }
            var last = O.c[n - 1];
            html += tile('52-week range', px(lo) + ' – ' + px(hi), pct(last / hi - 1, 1) + ' from high');
        }
        var C = S.cons;
        if (C && C.dates && C.dates.length) {
            var k = C.dates.length - 1, tp = C.tpAvg[k], price = O && O.c.length ? O.c[O.c.length - 1] : C.price[k];
            if (tp && price) html += tile('Consensus TP', px(tp), '<span class="' + cls(tp / price - 1) + '">' + pct(tp / price - 1, 1) + '</span> upside · ' + (C.analysts[k] || '–') + ' analysts');
        }
        $('sa-tiles').innerHTML = html;
    }

    // =====================================================================
    // Fundamentals
    // =====================================================================
    function fyLabel(dateStr) { var d = parseD(dateStr); var y = d.getMonth() >= 3 ? d.getFullYear() + 1 : d.getFullYear(); return 'FY' + String(y).slice(2); }
    // Indian fiscal quarters: Apr-Jun = Q1 ... Jan-Mar = Q4 of the FY ending that March
    function qName(dateStr) { var m = parseD(dateStr).getMonth(); return 'Q' + (m >= 3 ? Math.floor((m - 3) / 3) + 1 : 4) + ' ' + fyLabel(dateStr); }
    function qLabel(dateStr) { return qName(dateStr); }
    function isFinancial() {
        var D = S.details || {};
        return /financ|bank/i.test((D.sectorNameDisplay || '') + ' ' + (D.industryNameDisplay || ''));
    }
    // share count (crore) for split-consistent EPS: today's market cap / today's price (both post any split or bonus)
    function sharesCr() {
        var dd = S.details && S.details.dailyDataS, O = S.ohlc;
        if (dd && dd.marketCap > 0 && O && O.c.length) return dd.marketCap / O.c[O.c.length - 1];
        return null;
    }

    // ---------- lenders and other financials: ModelBFSI sheet ----------
    // ModelBFSI's profit / EPS rows are filled for every company, so it is used for financials (by sector) and for
    // any company whose ModelBFSI reports net interest income; everyone else gets the HistoricalData P&L
    function useBfsi() { return !!(S.fin && S.fin.bfsi && (S.fin.bfsiHasNii || isFinancial())); }
    function bfsiBlock(kind, period) {
        var B = (S.fin && S.fin.bfsi) || [];
        for (var i = 0; i < B.length; i++) if (B[i].period === period && B[i].block.indexOf(kind) >= 0) return B[i];
        return null;
    }
    function bfsiRow(blk, re) {
        if (!blk) return null;
        for (var i = 0; i < blk.rows.length; i++) if (re.test(blk.rows[i].label)) return blk.rows[i].values;
        return null;
    }
    function bfsiLabel(l) { var m = /^FY(\d{2})Q([1-4])$/.exec(l); return m ? 'Q' + m[2] + ' FY' + m[1] : l; }
    function setTitles(t1, t2, t3, title) {
        $('sa-t1').innerHTML = t1; $('sa-t2').innerHTML = t2; $('sa-t3').innerHTML = t3; $('sa-fin-title').textContent = title;
    }

    function renderBankFundamentals() {
        var annual = S.period === 'A', per = annual ? 'A' : 'Q';
        var inc = bfsiBlock('Income Expense', per), bank = bfsiBlock('Banking', per);
        var all = inc ? inc.labels : [], take = annual ? 10 : 12, from = Math.max(0, all.length - take);
        var labels = all.slice(from).map(bfsiLabel), nAct = labels.length;
        var sl = function (v) { return v ? v.slice(from) : labels.map(function () { return null; }); };
        var has = function (v) { return v && v.some(function (x) { return x != null && x !== 0; }); };
        var pat = bfsiRow(inc, /^Consolidated Profit/) || bfsiRow(inc, /^Standalone Profit/);
        // chart 1: net interest income (lenders); else total income; else revenue from HistoricalData (insurers, AMCs)
        var nii = bfsiRow(inc, /^Net Interest Income/), t1 = 'Net interest income <span class="tw-muted">&#8377; Cr &#183; line = NIM</span>', l1 = null;
        if (has(nii)) l1 = sl(bfsiRow(inc, /^Net Interest Margin/));
        else if (has(bfsiRow(inc, /^Total Income/))) { nii = bfsiRow(inc, /^Total Income/); t1 = 'Total income <span class="tw-muted">&#8377; Cr</span>'; }
        else {
            var H = (annual ? (S.fin.annual || {}) : (S.fin.quarterly || {})), hl = H.label || [];
            nii = all.map(function (l) { var i = hl.indexOf(l); return i >= 0 ? H.sales[i] : null; });
            t1 = 'Revenue <span class="tw-muted">&#8377; Cr</span>';
        }
        nii = sl(nii);
        // chart 2: pre-provision profit with cost to income (lenders); else net profit
        var ppop = bfsiRow(inc, /^Pre Provision Profit/), t2 = 'Pre-provision profit <span class="tw-muted">&#8377; Cr &#183; line = cost to income</span>', l2 = null;
        if (has(ppop)) l2 = sl(bfsiRow(bank, /^Cost to Core Income/));
        else { ppop = pat; t2 = 'Net profit <span class="tw-muted">&#8377; Cr</span>'; }
        ppop = sl(ppop);
        setTitles(t1, t2, 'EPS <span class="tw-muted">&#8377;</span>',
                  has(bfsiRow(inc, /^Net Interest Income/)) ? 'Net interest income, operating profit and EPS' : 'Income, profit and EPS');
        var nim = l1, cti = l2;
        var sh = sharesCr(), eps = sl(pat).map(function (p) { return sh && p != null ? p / sh : null; });

        var C = S.cons;
        if (annual && C && C.dates && C.dates.length && nAct) {
            var lastFy = +labels[nAct - 1].slice(2), k = C.dates.length - 1;
            Object.keys(C.fy).sort().forEach(function (fy) {
                if (!(+fy.replace(/\D/g, '') > lastFy)) return;
                labels.push(fy + 'E'); eps.push(C.fy[fy].epsAvg[k]);
            });
        }
        var lastEnd = inc && inc.ends.length ? inc.ends[inc.ends.length - 1] : null;
        $('sa-fin-asof').textContent = lastEnd ? 'Data as of ' + labels[nAct - 1] + ' (' + fmtD(lastEnd) + ')' : 'No data';
        $('sa-fin-sub').textContent = (annual ? 'Fiscal years (April to March)' + (labels.length > nAct ? ', plus consensus EPS (E)' : '') : 'Last 12 quarters') + '. Hover for YoY growth.';
        $('sa-fin-note').textContent = 'Source: ModelBFSI sheet of ' + S.fin.file + '.' +
            (sh ? ' EPS = consolidated profit ÷ current share count.' : '') +
            (bank && bank.rows.length ? ' Asset quality, deposits and loan mix are under Business details.' : '');
        if (!nAct) { ['sa-rev', 'sa-ebitda', 'sa-eps'].forEach(function (id) { if (charts[id]) charts[id].dispose(); empty($(id), 'No data in ModelBFSI.'); }); return; }
        var lag = annual ? 1 : 4;
        bars('sa-rev', labels.slice(0, nAct), nii, nAct, lag, 's1', 0, has(nim) ? nim : null);
        bars('sa-ebitda', labels.slice(0, nAct), ppop, nAct, lag, 's3', 0, has(cti) ? cti : null);
        if (sh) bars('sa-eps', labels, eps, nAct, lag, 's4', 1);
        else { if (charts['sa-eps']) charts['sa-eps'].dispose(); empty($('sa-eps'), 'EPS not available.'); }
    }

    /** Bank-specific charts for the Business details card, in the same shape as getstockdetails.excelCharts. */
    function bfsiCharts() {
        if (!useBfsi()) return [];
        var out = [];
        ['Q', 'A'].forEach(function (per) {
            var pre = per === 'A' ? 'Annual ' : 'Quarterly ';
            var bank = bfsiBlock('Banking', per), loans = bfsiBlock('Loan Distribution', per);
            function add(title, blk, specs, type, stacked) {
                if (!blk) return;
                var series = [];
                specs.forEach(function (sp) { var v = bfsiRow(blk, sp[1]); if (v && v.some(function (x) { return x != null; })) series.push({ label: sp[0], values: v, chartType: type }); });
                if (series.length) out.push({ title: pre + title, labels: blk.labels, series: series, chartType: type, stacked: !!stacked, bank: true });
            }
            add('Deposits and loans (Rs. Cr)', bank, [['Deposits', /^Deposits$/], ['Loans / AUM', /^Loans \/ AUM$/]], 'bar');
            add('Deposit and loan growth (%)', bank, [['Deposits', /^Deposits Growth/], ['Loans / AUM', /^Loan\/AUM Growth/]], 'line');
            add('Asset quality (%)', bank, [['GNPA', /^GNPA%/], ['NNPA', /^NNPA%/], ['Slippages', /^Slippages%/]], 'line');
            add('Provision coverage and CASA (%)', bank, [['PCR', /^PCR/], ['CASA', /^CASA/]], 'line');
            add('Return ratios (%)', bank, [['RoE', /^RoE%/], ['RoA', /^RoA%/]], 'line');
            add('Cost to income and capital (%)', bank, [['Cost to core income', /^Cost to Core Income/], ['CAR (Tier-1)', /^CAR/]], 'line');
            if (loans) {
                var leaf = loans.rows.filter(function (r) { return !/^(Total|Corporate Total|Contribution:|Growth:)/.test(r.label); });
                add('Loan book mix (Rs. Cr)', loans, leaf.map(function (r) { return [r.label, new RegExp('^' + r.label.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&') + '$')]; }), 'bar', true);
                var contrib = loans.rows.filter(function (r) { return /^Contribution:/.test(r.label); });
                add('Loan book share (%)', loans, contrib.map(function (r) { return [r.label.replace('Contribution: ', ''), new RegExp('^' + r.label.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&') + '$')]; }), 'line');
                var growth = loans.rows.filter(function (r) { return /^Growth:/.test(r.label); });
                add('Loan growth by segment (%)', loans, growth.map(function (r) { return [r.label.replace('Growth: ', ''), new RegExp('^' + r.label.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&') + '$')]; }), 'line');
            }
            var dist = bank ? [['Branches', /^Branches/], ['Employees', /^Employee/]] : [];
            add('Branches and employees', bank, dist, 'line');
        });
        return out;
    }

    function renderFundamentals() {
        if (useBfsi()) { renderBankFundamentals(); return; }
        setTitles('Revenue <span class="tw-muted">&#8377; Cr</span>', 'EBITDA <span class="tw-muted">&#8377; Cr &#183; line = EBITDA margin</span>',
                  'EPS <span class="tw-muted">&#8377;</span>', 'Revenue, EBITDA and EPS');
        var F = S.fin || {}, annual = S.period === 'A';
        var src = (annual ? F.annual : F.quarterly) || { d: [] };
        var fin = isFinancial(), sh = sharesCr();
        var take = annual ? 10 : 12, from = Math.max(0, src.d.length - take);
        var dates = src.d.slice(from);
        var labels = dates.map(function (d) { return annual ? fyLabel(d) : qLabel(d); });
        var rev = src.sales.slice(from);
        var ebitda = src.ebitda.slice(from);
        // EBITDA margin and EPS come from the HistoricalData sheet; fall back to computing them
        var sheetMargin = (src.ebitdaMargin || []).slice(from);
        var margin = ebitda.map(function (e, i) {
            var m = sheetMargin[i];
            return m != null && isFinite(m) ? m : (e != null && rev[i] ? e / rev[i] : null);
        });
        var np = src.np.slice(from), patM = (src.patMargin || []).slice(from), repEps = (src.eps || []).slice(from);
        // charted EPS = net profit / current share count (comparable across splits and bonuses);
        // without a share count, the workbook's reported diluted EPS
        var eps = np.map(function (v, i) { return sh && v != null ? v / sh : (repEps[i] != null ? repEps[i] : null); });
        var epsTip = np.map(function (v, i) {
            var t = [];
            if (sh && repEps[i] != null) t.push('Reported diluted EPS <b>' + num(repEps[i], 1) + '</b>');
            if (v != null) t.push('Net profit <b>' + num(v, 0) + '</b> Cr' + (patM[i] != null && isFinite(patM[i]) ? ' · PAT margin <b>' + (patM[i] * 100).toFixed(1) + '%</b>' : ''));
            return t.join('<br/>');
        });
        var nAct = dates.length;
        var rows = dates;

        // append consensus estimates (annual view only)
        var C = S.cons;
        if (annual && C && C.dates && C.dates.length && nAct) {
            var lastFy = +labels[nAct - 1].slice(2), k = C.dates.length - 1;
            Object.keys(C.fy).sort().forEach(function (fy) {
                var y = +fy.replace(/\D/g, ''); if (!(y > lastFy)) return;
                labels.push(fy + 'E');
                var f = C.fy[fy];
                rev.push(f.revAvg[k]); ebitda.push(null); eps.push(f.epsAvg[k]);
            });
        }

        var last = nAct ? dates[nAct - 1] : null;
        $('sa-fin-asof').textContent = last ? 'Data as of ' + (annual ? labels[nAct - 1] + ' (' + fmtD(last) + ')' : qName(last) + ' (' + fmtD(last) + ')') : 'No data';
        $('sa-fin-sub').textContent = annual ? 'Fiscal years (April to March)' + (labels.length > nAct ? ', plus consensus estimates (E)' : '') + '. Hover for YoY growth.'
            : 'Last 12 quarters. Hover for YoY growth.';
        var notes = [];
        notes.push(F.source === 'excel' ? 'Source: HistoricalData sheet of the company result workbook (' + F.file + ').' : '');
        if (sh) notes.push('EPS = net profit ÷ current share count, so it is comparable across splits and bonuses; hover for the reported diluted EPS.');
        if (fin) notes.push('Financial company: EBITDA is not meaningful for lenders; a dedicated banking view is planned.');
        if (last && (Date.now() - parseD(last)) / 864e5 > (annual ? 550 : 200)) notes.push('These financials have not been refreshed recently.');
        $('sa-fin-note').textContent = notes.filter(Boolean).join(' ');

        if (!rows.length) {
            ['sa-rev', 'sa-ebitda', 'sa-eps'].forEach(function (id) { if (charts[id]) charts[id].dispose(); empty($(id), 'No result workbook for this stock yet.'); });
            return;
        }
        var lag = annual ? 1 : 4;
        bars('sa-rev', labels, rev, nAct, lag, 's1');
        if (fin) { if (charts['sa-ebitda']) charts['sa-ebitda'].dispose(); empty($('sa-ebitda'), 'Not shown for financial companies.'); }
        else bars('sa-ebitda', labels.slice(0, nAct), ebitda.slice(0, nAct), nAct, lag, 's3', 0, margin);
        if (eps.some(function (v) { return v != null; })) bars('sa-eps', labels, eps, nAct, lag, 's4', 1, null, epsTip);
        else { if (charts['sa-eps']) charts['sa-eps'].dispose(); empty($('sa-eps'), 'EPS not available.'); }
    }

    // bar chart; optional `margin` adds a % line on a right-hand axis (EBITDA margin);
    // optional `tip` adds an HTML line per bar to the tooltip
    function bars(id, labels, vals, nAct, lag, colorVar, dp, margin, tip) {
        var P = pal(), col = P[colorVar];
        var el = $(id);
        if (el.querySelector('.sa-empty')) { el.innerHTML = ''; if (charts[id]) charts[id].dispose(); }
        var yAxes = [{ type: 'value', splitNumber: 3, axisLabel: Object.assign(baseText(P), { formatter: axisNum }),
                       splitLine: { lineStyle: { color: P.grid } } }];
        var extra = [];
        if (margin) {
            var ms = margin.filter(function (m) { return m != null; });
            var lo = Math.min.apply(null, ms), hi = Math.max.apply(null, ms), pad = Math.max(0.02, (hi - lo) * 0.6);
            yAxes.push({ type: 'value', position: 'right', splitNumber: 3, splitLine: { show: false },
                         min: Math.floor((lo - pad) * 100) / 100, max: Math.ceil((hi + pad) * 100) / 100,
                         axisLabel: Object.assign(baseText(P), { formatter: function (v) { return Math.round(v * 100) + '%'; } }) });
            extra.push({ name: 'EBITDA margin', type: 'line', yAxisIndex: 1, data: margin, symbol: 'circle', symbolSize: 5,
                         lineStyle: { width: 2, color: P.ink2 }, itemStyle: { color: P.ink2, borderColor: P.surface, borderWidth: 1 }, z: 5 });
        }
        chart(id).setOption({
            animationDuration: 300,
            textStyle: { fontFamily: P.font },
            grid: { left: 4, right: 6, top: 18, bottom: 4, containLabel: true },
            tooltip: Object.assign(tooltipBase(P), {
                trigger: 'axis', axisPointer: { type: 'shadow', shadowStyle: { color: alpha(P.ink, .04) } },
                formatter: function (ps) {
                    var i = ps[0].dataIndex, v = vals[i], prev = i - lag >= 0 ? vals[i - lag] : null;
                    var g = (v != null && prev) ? v / prev - 1 : null;
                    return '<b>' + labels[i] + '</b>' + (i >= nAct ? ' <span style="color:' + P.muted + '">consensus</span>' : '') +
                        '<br/>' + num(v, dp || 0) + (g != null && prev > 0 ? ' <span style="color:' + (g >= 0 ? P.pos : P.neg) + '">' + pct(g, 1) + ' YoY</span>' : '') +
                        (margin && margin[i] != null ? '<br/>Margin <b>' + (margin[i] * 100).toFixed(1) + '%</b>' +
                            (i - lag >= 0 && margin[i - lag] != null ? ' <span style="color:' + P.muted + '">(' + ((margin[i] - margin[i - lag]) * 10000 >= 0 ? '+' : '') +
                                Math.round((margin[i] - margin[i - lag]) * 10000) + ' bps YoY)</span>' : '') : '') +
                        (tip && tip[i] ? '<br/>' + tip[i] : '');
                }
            }),
            xAxis: { type: 'category', data: labels, axisTick: { show: false }, axisLine: { lineStyle: { color: P.axis } },
                     axisLabel: Object.assign(baseText(P), { hideOverlap: true, interval: 'auto' }) },
            yAxis: yAxes,
            series: extra.concat([{
                type: 'bar', barMaxWidth: 26,
                data: vals.map(function (v, i) {
                    var est = i >= nAct;
                    return { value: v, itemStyle: {
                        color: est ? alpha(col, .18) : (v < 0 ? P.neg : col),
                        borderColor: est ? col : 'transparent', borderWidth: est ? 1 : 0, borderType: 'dashed',
                        borderRadius: v < 0 ? [0, 0, 3, 3] : [3, 3, 0, 0] } };
                })
            }])
        }, true);
    }

    // =====================================================================
    // Financial statements: income statement, balance sheet and cash flow of the workbook's HistoricalData sheet
    // =====================================================================
    // plain names for template lines; the "not split" ones hold whatever Screener does not break up
    var ST_NAMES = {
        'Revolver/Borrowings': 'Short-term borrowings', 'Senior Secured Term Debt': 'Long-term borrowings',
        'Borrowings': 'Long-term borrowings and other liabilities', 'Other Non-Current Liabilities': 'Other liabilities, not split',
        'Other Gain (FX or Lease Modification)': 'Other, not split', 'Revolver Issuance / (Repayment)': 'Borrowings, leases and other, not split',
        'CAPEX (PP&E, right, intangible)': 'Capex', 'Free Cash Flow (Operating Cash Flow - Capex)': 'Free cash flow (operating cash flow less capex)',
        'EBT': 'Profit before tax', 'Net Income': 'Net profit', 'Common Shares Issuance/ (Buy-Back)': 'Shares issued / (bought back)', 'Common Dividends': 'Dividends paid',
        'Total Net PP&E': 'Fixed assets', 'Operating Profit Margin%': 'EBITDA margin', '(Ex-Other Inc.) Op. Profit Margin%': 'EBITDA margin excl. other income',
        '(Ex-Other Inc.) EBIT Margin%': 'EBIT margin excl. other income', 'EBIT Margin%': 'EBIT margin', 'PAT Margin%': 'Net profit margin', 'Tax Rate%': 'Tax rate',
        'Wt. Avg. Shares': 'Shares (crore)', 'EPS (Diluted)': 'EPS (₹)', 'Inventory': 'Inventories', 'Accounts Receivable': 'Trade receivables', 'Accounts Payable': 'Trade payables'
    };
    var ST_TOTAL = /^(total (assets|current|long term|liabilities|costs)|revenue$|ebitda$|ebit$|ebt$|net income$|(operating|investing|financing|free) cash flow|shareholder|change in the cash)/i;

    function renderStatements() {
        var card = $('sa-st-card'), all = (S.fin && S.fin.statements) || [], kind = S.stKind;
        var parts = all.filter(function (s) { return s.statement + s.period === kind; });
        card.hidden = !all.length || useBfsi();        // lenders have their own banking view
        if (card.hidden) return;
        if (!parts.length) { empty($('sa-st-body'), 'Not in the result workbook.'); $('sa-st-note').textContent = ''; return; }
        // assets and liabilities can start in different years: show every year of either
        var labels = [], detailed = {};
        parts.forEach(function (s) { s.labels.forEach(function (l, i) { if (labels.indexOf(l) < 0) labels.push(l); if (s.detailed[i]) detailed[l] = true; }); });
        labels.sort();
        var income = kind.indexOf('income') === 0, anyDetail = !income && labels.some(function (l) { return detailed[l]; });
        var body = parts.map(function (s, b) {
            return s.rows.filter(function (r) { return !/^(total volume|total comprehensive income)/i.test(r.label); }).map(function (r) {
                var pc = /%$/.test(r.label), top = r.level === 0;
                var name = r.label === 'Other' && r.level === 1 && kind === 'balanceA' ? (b === 0 ? 'Other long-term assets' : 'Other current liabilities') : ST_NAMES[r.label] || r.label;
                if (r.label === 'Net Income' && kind === 'cashA') name = 'Profit (starting line)';
                if (!r.values) return '<tr class="head"><td class="l">' + esc(name) + '</td><td colspan="' + labels.length + '"></td></tr>';
                var dp = r.label === 'Wt. Avg. Shares' ? 2 : (r.label === 'EPS (Diluted)' ? 1 : 0);
                return '<tr class="l' + r.level + (pc ? ' pc' : '') + (ST_TOTAL.test(r.label) ? ' tot' : '') + '"><td class="l">' + esc(name) + '</td>' + labels.map(function (l) {
                    var i = s.labels.indexOf(l), v = i < 0 ? null : r.values[i];
                    return '<td>' + (v == null || Math.abs(v) < (pc ? 0.0005 : 0.05) ? '–' : pc ? (v * 100).toFixed(1) + '%' : num(v, dp || (Math.abs(v) < 10 ? 1 : 0))) + '</td>';
                }).join('') + '</tr>';
            }).join('');
        }).join('');
        $('sa-st-body').innerHTML = '<table class="sa-tbl sa-st"><thead><tr><th class="l">₹ Cr</th>' + labels.map(function (l) {
            return '<th>' + esc(bfsiLabel(l)) + (detailed[l] && !income ? '*' : '') + '</th>';
        }).join('') + '</tr></thead><tbody>' + body + '</tbody></table>';
        $('sa-st-body').scrollLeft = 1e6;              // latest period in view on narrow screens
        $('sa-st-sub').textContent = kind === 'incomeQ' ? 'By quarter, as reported.' : 'By fiscal year (April to March).';
        $('sa-st-note').textContent = 'Source: result workbook (' + S.fin.file + ').' + (income ? '' : anyDetail
            ? ' * split as in the annual report; the other years show Screener.in summary lines, with the rest under “not split”.'
            : ' Screener.in summary lines, with the rest under “not split”.');
    }

    // =====================================================================
    // Business details: extra charts configured per ticker for the result workbook
    // (ChartForSheet&Row.property / TickerChartCombination.property), delivered in getstockdetails.excelCharts
    // =====================================================================
    // generic series (mostly repeat the Revenue / EBITDA / EPS card): shown only with "Show all".
    // Market cap is deliberately not here: it stays with the company-specific charts.
    // The generic balance-sheet / return / valuation charts of the default set (HistoricalData) are here too.
    var WB_CORE = /(noplat|revenue \(rs|ttm revenue|revenue growth|total revenue|\bopm\b|\bpat\b|net profit margin|roic|ev \/ ebit|invested capital|avg\. borrowings|total equity and liabilities|borrowings \(rs|property, plant|inventories \(rs|cash and cash|trade receivables|implied forward pe|ttm pe|return on equity|\broce\b|interest coverage|net debt|debt to equity|cash flow|annual capex|(inventory|receivable|payable) days)/i;

    function wbIsAnnual(c) { return /^(annual|annaul)\b/i.test(c.title); }
    function wbTitle(t) { return t.replace(/^annaul/i, 'Annual').replace(/^(Quarterly|Annual)\s+/i, ''); }
    function wbPct(c, series) {
        if (!/%/.test(c.title)) return false;
        if (c.bank) return true;          // ModelBFSI ratios are always fractions
        var a = [];
        series.forEach(function (s) { (s.values || []).forEach(function (v) { if (v != null && isFinite(v)) a.push(Math.abs(v)); }); });
        a.sort(function (x, y) { return x - y; });
        return !a.length || a[a.length >> 1] <= 3;   // stored as fractions; the middle value, so one jump of 400% does not decide
    }
    function wbFmt(v, isPct) {
        if (v == null || !isFinite(v)) return '–';
        if (isPct) return (v * 100).toFixed(1) + '%';
        var a = Math.abs(v);
        return num(v, a >= 100 ? 0 : (a >= 10 ? 1 : 2));
    }

    function renderWorkbook() {
        var card = $('sa-wb-card'), grid = $('sa-wb-grid');
        // bank metrics first, then the workbook's company-specific charts (segments, geography, capacity...),
        // then (with "Show all") the generic ones that repeat the P&L card (market cap, revenue, OPM, PAT)
        var xl = (S.details && S.details.excelCharts) || [];
        var bank = bfsiCharts();
        // for lenders the ModelBFSI charts already cover the workbook's generic bank series, so those go behind "Show all"
        var isCore = function (c) { return bank.length ? true : WB_CORE.test(c.title); };
        var all = bank
            .concat(xl.filter(function (c) { return !isCore(c); }))
            .concat(xl.filter(isCore));
        Object.keys(charts).forEach(function (k) { if (k.indexOf('sa-wb-') === 0) { charts[k].dispose(); delete charts[k]; } });
        if (!all.length) { card.hidden = true; return; }
        card.hidden = false;
        var showAll = $('sa-wb-all').checked, annual = S.wbPeriod === 'A';
        var list = all.filter(function (c) { return wbIsAnnual(c) === annual && (c.bank || showAll || !isCore(c)); });
        if (!list.length) {
            grid.innerHTML = '<div class="sa-empty" style="grid-column:1/-1;height:80px">No ' + (annual ? 'annual' : 'quarterly') +
                ' business charts' + (showAll ? '' : ' beyond the ones above; tick “Show all”') + '.</div>';
            return;
        }
        grid.innerHTML = list.map(function (c, i) {
            return '<div class="sa-wb-item"><h3 class="sa-mini">' + esc(wbTitle(c.title)) + '</h3><div class="sa-wb-latest" id="sa-wb-l' + i + '"></div>' +
                '<div class="sa-chart sa-chart-wb" id="sa-wb-' + i + '"></div></div>';
        }).join('');

        var P = pal(), palette = [P.s1, P.s2, P.s3, P.s4, P.ink2, P.muted, alpha(P.s1, .55), alpha(P.s2, .55)];
        list.forEach(function (c, i) {
            var series = (c.series && c.series.length) ? c.series
                : [{ label: c.fieldName || wbTitle(c.title), values: c.values, chartType: c.chartType || 'line' }];
            // the company's own name (workbook column AJ) with the generic name used on the compare page
            series = series.map(function (s) {
                return s.ownName && s.ownName !== s.label ? Object.assign({}, s, { label: s.ownName + ' [' + s.label + ']' }) : s;
            });
            var scope = series.filter(function (s) { return s.scopeNote; }).map(function (s) { return s.label + ': ' + s.scopeNote; });
            var n = Math.max.apply(null, series.map(function (s) { return (s.values || []).length; }).concat([(c.labels || []).length]));
            var labels = (c.labels || []).slice(-n);
            while (labels.length < n) labels.unshift('');
            labels = labels.map(function (l) {   // FY26Q2 -> Q2 FY26; 2026-09-30 -> Q2 FY27 (or FY27 for annual charts)
                var s = String(l), m = /^FY(\d{2})Q([1-4])$/.exec(s);
                if (m) return 'Q' + m[2] + ' FY' + m[1];
                if (/^\d{4}-\d{2}-\d{2}/.test(s)) return wbIsAnnual(c) ? fyLabel(s.slice(0, 10)) : qName(s.slice(0, 10));
                return s;
            });
            var isPct = wbPct(c, series), stacked = c.stacked === true;
            var firstType = (series[0].chartType || c.chartType) === 'bar' ? 'bar' : 'line';
            // notes: how the server derived a value (Market Cap from NSE closes), aligned like the labels
            var notes = c.notes ? c.notes.slice(-n) : null;
            while (notes && notes.length < n) notes.unshift(null);
            var tip = Object.assign(tooltipBase(P), {
                trigger: 'axis', confine: true,
                axisPointer: { type: firstType === 'bar' ? 'shadow' : 'line', shadowStyle: { color: alpha(P.ink, .04) }, lineStyle: { color: P.axis } },
                valueFormatter: function (v) { return wbFmt(v, isPct); }
            });
            if (notes) tip.formatter = function (ps) {
                var k = ps[0].dataIndex;
                return '<b>' + esc(labels[k]) + '</b>' + ps.map(function (q) {
                    return q.value == null ? '' : '<br/>' + q.marker + esc(q.seriesName) + ' <b>' + wbFmt(q.value, isPct) + '</b>';
                }).join('') + (notes[k] ? '<br/><span style="color:' + P.muted + ';font-size:11px">' +
                    esc(notes[k]).replace(' × ', '<br/>× ') + '</span>' : '');
            };

            $('sa-wb-l' + i).innerHTML = series.slice(0, 6).map(function (s, j) {
                var v = null, sv = s.values || [], at = '';
                for (var k = sv.length - 1; k >= 0; k--) if (sv[k] != null && isFinite(sv[k])) {
                    v = sv[k];
                    if (k < sv.length - 1) at = ' (' + labels[labels.length - sv.length + k] + ')';   // no longer reported: say how old it is
                    break;
                }
                return (series.length > 1 ? '<span style="color:' + palette[j % palette.length] + '">●</span> ' + esc(s.label) + ' ' : 'Latest ') +
                    '<b>' + wbFmt(v, isPct) + '</b>' + esc(at);
            }).join(' &nbsp; ') + (labels.length ? ' <span class="tw-muted">· ' + esc(labels[labels.length - 1]) + '</span>' : '') +
                (scope.length ? '<br><span class="tw-muted">' + esc(scope.join(' · ')) + '</span>' : '');

            chart('sa-wb-' + i).setOption({
                animationDuration: 300, textStyle: { fontFamily: P.font }, color: palette,
                grid: { left: 4, right: 8, top: series.length > 1 ? 30 : 12, bottom: 4, containLabel: true },
                legend: series.length > 1 ? { top: 0, left: 0, type: 'scroll', icon: 'roundRect', itemWidth: 10, itemHeight: 8,
                                              textStyle: { color: P.ink2, fontSize: 11, fontFamily: P.font },
                                              pageTextStyle: { color: P.muted } } : { show: false },
                tooltip: tip,
                xAxis: { type: 'category', data: labels, axisTick: { show: false }, axisLine: { lineStyle: { color: P.axis } },
                         axisLabel: Object.assign(baseText(P), { hideOverlap: true }) },
                yAxis: { type: 'value', scale: !stacked && firstType === 'line', splitNumber: 3,
                         axisLabel: Object.assign(baseText(P), { formatter: function (v) { return isPct ? +(v * 100).toFixed(1) + '%' : axisNum(v); } }),
                         splitLine: { lineStyle: { color: P.grid } } },
                series: series.map(function (s) {
                    var type = (s.chartType || c.chartType) === 'bar' ? 'bar' : 'line';
                    var vals = (s.values || []).slice(-n);
                    while (vals.length < n) vals.unshift(null);
                    return type === 'bar'
                        ? { name: s.label, type: 'bar', stack: stacked ? 'all' : undefined, data: vals, barMaxWidth: 22 }
                        : { name: s.label, type: 'line', data: vals, symbol: 'circle', symbolSize: 4, showSymbol: n <= 16,
                            connectNulls: true, lineStyle: { width: 2 } };
                })
            }, true);
        });
    }

    // =====================================================================
    // Critical factors: consolidated view per broker (names replaced with "Broker 1/2" on the server)
    // =====================================================================
    /** text with the workbook's green / red / bold words: runs = [{t, s}] from the server, else the plain text */
    function rich(text, runs) {
        function lines(t) { return esc(t).replace(/\n/g, '<br>'); }
        if (!runs || !runs.length) return lines(text);
        return '<span class="tw-rich">' + runs.map(function (r) {
            return r.s ? '<span class="' + r.s.split('').join(' ') + '">' + lines(r.t) + '</span>' : lines(r.t);
        }).join('') + '</span>';
    }
    function renderViews() {
        var A = S.views, card = $('sa-views-card');
        if (!A || !A.consolidated || !A.consolidated.length) { card.hidden = true; return; }
        card.hidden = false;
        $('sa-views-cons').innerHTML = A.consolidated.map(function (c) {
            return '<div class="sa-view"><h4>' + esc(c.broker) + ' · consolidated view</h4><p>' + rich(c.view, c.viewRuns) + '</p></div>';
        }).join('');
    }

    // =====================================================================
    // Market indices strip: /public/api/home/markets (Yahoo, delayed; the home page's cached feed)
    // =====================================================================
    var MKT = { '^NSEI': 'NIFTY 50', '^BSESN': 'SENSEX', '^NSEBANK': 'BANK NIFTY', 'NIFTYMIDCAP150.NS': 'NIFTY Midcap 150', 'NIFTYSMLCAP250.NS': 'NIFTY Smallcap 250' };
    (function () {   // a slot for the index chips in the fixed top bar, between the search box and the buttons
        var sp = document.querySelector('.nav_menu nav .tw-topnav-spacer');
        if (!sp) return;
        var d = document.createElement('div');
        d.id = 'sa-mkt-nav';
        d.className = 'sa-mkt-nav';
        sp.parentNode.insertBefore(d, sp);
    })();
    function loadMarkets() {
        if (document.hidden) return;
        getJSON('/public/api/home/markets').then(function (r) {
            var items = ((r && r.india) || []).filter(function (m) { return MKT[m.s] && m.p > 0; });
            var el = $('sa-mkt');
            if (!items.length) { el.hidden = true; return; }
            var chips = items.map(function (m) {
                var ch = m.pc > 0 ? m.p / m.pc - 1 : m.r;
                return '<span class="sa-mi" title="' + esc(m.n) + (m.pc ? ' · prev close ' + num(m.pc, 2) : '') + ' · delayed"><span class="n">' + esc(MKT[m.s]) +
                    '</span><span class="v">' + num(m.p, 0) + '<b class="' + cls(ch) + '">' + (ch != null ? pct(ch, 2) : '') + '</b></span></span>';
            }).join('');
            if ($('sa-mkt-nav')) $('sa-mkt-nav').innerHTML = chips;
            $('sa-st-mkt').innerHTML = chips;
            var last = 0;
            el.innerHTML = items.map(function (m) {
                if (m.t > last) last = m.t;
                var ch = m.pc > 0 ? m.p / m.pc - 1 : m.r;
                return '<div class="sa-mkt-i" title="' + esc(m.n) + (m.pc ? ' · prev close ' + num(m.pc, 2) : '') + '"><span class="n">' + esc(MKT[m.s]) +
                    '</span><span class="v">' + num(m.p, 2) + '</span><span class="c ' + cls(ch) + '">' + (ch != null ? pct(ch, 2) : '') + '</span></div>';
            }).join('') + (last ? '<span class="sa-mkt-t">' + esc(new Date(last * 1000).toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit', hour12: true, timeZone: 'Asia/Kolkata' })) + ' · delayed</span>' : '');
            el.hidden = false;
        }).catch(function () {});
    }

    // =====================================================================
    // Broker targets and estimates: /public/api/getbrokerestimates/{t} (AnalystViewTracker.xlsx; brokers as B1..B4)
    // =====================================================================
    function bColor(P, label) { return [P.s1, P.s2, P.s3, P.s4][(+label - 1) % 4] || P.ink2; }
    function bChip(P, label) { return '<span class="sa-bchip" style="background:' + bColor(P, label) + '">B' + esc(label) + '</span>'; }
    function nowFy() { var d = new Date(); return 'FY' + String(d.getMonth() >= 3 ? d.getFullYear() + 1 : d.getFullYear()).slice(2); }
    function recoCls(r) { r = String(r || '').toLowerCase(); return /buy|add|accum|outperform/.test(r) ? 'tw-pos' : (/sell|reduce|underperform/.test(r) ? 'tw-neg' : ''); }
    function chgSmall(now, prev) {
        if (now == null || prev == null || !prev) return '';
        var r = now / prev - 1;
        if (Math.abs(r) < 0.0005) return '<small class="tw-muted">0%</small>';
        return '<small class="' + cls(r) + '">' + pct(r, 1) + '</small>';
    }
    function beFys() {
        var B = S.be, set = {}, floor = nowFy();
        B.brokers.forEach(function (b) {
            var r = b.reports[b.reports.length - 1];
            Object.keys(r.fy).forEach(function (fy) { if (!r.fy[fy].actual && fy >= floor) set[fy] = 1; });
        });
        return Object.keys(set).sort().slice(0, 3);
    }
    function renderBroker() {
        var B = S.be, card = $('sa-be-card');
        if (!B || !B.brokers || !B.brokers.length) { card.hidden = true; return; }
        card.hidden = false;
        var P = pal(), fys = beFys();
        if (!S.beFy || fys.indexOf(S.beFy) < 0) S.beFy = fys[0];
        $('sa-be-fy').innerHTML = fys.map(function (fy) { return '<button data-f="' + fy + '"' + (fy === S.beFy ? ' class="on"' : '') + '>' + fy + 'E</button>'; }).join('');
        $('sa-be-fy').hidden = fys.length < 2;
        var lastDate = '';
        B.brokers.forEach(function (b) { var d = b.reports[b.reports.length - 1].date; if (d > lastDate) lastDate = d; });
        $('sa-be-asof').textContent = lastDate ? 'Latest report ' + fmtD(lastDate) : '';
        S.beOff = S.beOff || {};
        $('sa-be-pick').innerHTML = B.brokers.map(function (b) {
            return '<button type="button" data-b="' + esc(b.label) + '" class="' + (S.beOff[b.label] ? '' : 'on') + '" style="--c:' + bColor(P, b.label) + '"><i></i>B' + esc(b.label) + '</button>';
        }).join('') + '<button type="button" data-b="P" class="' + (S.beOff.P ? '' : 'on') + '" style="--c:' + P.muted + '" title="Share price on the target chart"><i></i>Price</button>';
        var shown = B.brokers.filter(function (b) { return !S.beOff[b.label]; });
        var today = new Date(), todayS = today.getFullYear() + '-' + String(today.getMonth() + 1).padStart(2, '0') + '-' + String(today.getDate()).padStart(2, '0');
        var first = (shown.length ? shown : B.brokers).reduce(function (m, b) { return b.reports[0].date < m ? b.reports[0].date : m; }, todayS);

        function stepSeries(pick, fmt) {
            return shown.map(function (b) {
                var pts = [];
                b.reports.forEach(function (r) { var v = pick(r); if (v != null) pts.push([r.date, v, r]); });
                if (pts.length) pts.push([todayS, pts[pts.length - 1][1], null]);
                var c = bColor(P, b.label);
                return { name: 'B' + b.label, type: 'line', step: 'end', data: pts.map(function (p) { return { value: [p[0], p[1]], r: p[2], symbol: p[2] ? 'circle' : 'none' }; }),
                         symbolSize: 6, lineStyle: { width: 2, color: c }, itemStyle: { color: c }, connectNulls: true, labelLayout: { moveOverlap: 'shiftY' },
                         endLabel: { show: pts.length > 0, formatter: function () { return fmt(pts[pts.length - 1][1]); }, color: c, fontSize: 11, fontWeight: 600 } };
            });
        }
        function beChart(id, series, fmt, extra) {
            chart(id).setOption({
                animationDuration: 300, textStyle: { fontFamily: P.font },
                grid: { left: 4, right: 58, top: 12, bottom: 4, containLabel: true },
                tooltip: Object.assign(tooltipBase(P), {
                    trigger: 'item',
                    formatter: function (p) {
                        var r = p.data && p.data.r;
                        if (!r) return p.seriesName === 'Price' ? '<b>' + fmtD(p.value[0]) + '</b><br/>Price ' + px(p.value[1]) : '';
                        return '<b>' + esc(p.seriesName) + ' · ' + fmtD(r.date) + '</b> <span style="color:' + P.muted + '">' + esc(r.quarter) + '</span><br/>' +
                            (r.reco ? esc(r.reco) + ' · ' : '') + 'value <b>' + fmt(p.value[1]) + '</b>' + (r.fwd ? '<br/><span style="color:' + P.muted + '">' + esc(r.fwd) + '</span>' : '');
                    }
                }),
                xAxis: { type: 'time', min: first, max: todayS, axisTick: { show: false }, axisLine: { lineStyle: { color: P.axis } },
                         axisLabel: Object.assign(baseText(P), { hideOverlap: true, formatter: function (v) { var d = new Date(v); return MON[d.getMonth()] + ' ' + String(d.getFullYear()).slice(2); } }),
                         splitLine: { show: false } },
                yAxis: { type: 'value', scale: true, splitNumber: 4, axisLabel: Object.assign(baseText(P), { formatter: axisNum }), splitLine: { lineStyle: { color: P.grid } } },
                series: (extra || []).concat(series)
            }, true);
        }
        var priceLine = [];
        if (S.ohlc && S.ohlc.d.length && !S.beOff.P) {
            for (var i = lowerBound(S.ohlc.d, first); i < S.ohlc.d.length; i++) priceLine.push([S.ohlc.d[i], S.ohlc.c[i]]);
        }
        beChart('sa-be-tp', stepSeries(function (r) { return r.tp; }, px), px,
            [{ name: 'Price', type: 'line', data: priceLine, symbol: 'none', lineStyle: { width: 1.2, color: P.muted, opacity: .7 }, z: 1 }]);
        var fy = S.beFy;
        $('sa-be-rev-t').innerHTML = esc(fy || '') + 'E revenue estimate <span class="tw-muted">₹ Cr</span>';
        $('sa-be-eps-t').innerHTML = esc(fy || '') + 'E EPS estimate <span class="tw-muted">₹</span>';
        beChart('sa-be-rev', stepSeries(function (r) { return r.fy[fy] ? r.fy[fy].rev : null; }, function (v) { return num(v, 0); }), function (v) { return '₹' + num(v, 0) + ' Cr'; });
        beChart('sa-be-eps', stepSeries(function (r) { return r.fy[fy] ? r.fy[fy].eps : null; }, function (v) { return num(v, 1); }), function (v) { return '₹' + num(v, 1); });

        // one table per broker, newest report first; changes against the same broker's previous report
        $('sa-be-tables').innerHTML = shown.map(function (b, bi) {
            var latest = b.reports[b.reports.length - 1];
            var cols = Object.keys(latest.fy).filter(function (f) { return !latest.fy[f].actual; }).sort();
            var rows = b.reports.slice().reverse().map(function (r, k, arr) {
                var prev = arr[k + 1];
                var tds = '<td class="l">' + fmtD(r.date) + '<small class="tw-muted" style="font-weight:400">' + esc(r.quarter) + '</small></td>' +
                    '<td class="l ' + recoCls(r.reco) + '"><b>' + esc(r.reco || '–') + '</b></td>' +
                    '<td>' + px(r.tp) + chgSmall(r.tp, prev && prev.tp) + '</td>' +
                    '<td>' + (r.tp && r.price ? '<span class="' + cls(r.tp / r.price - 1) + '">' + pct(r.tp / r.price - 1, 1) + '</span>' : '–') + '</td>';
                cols.forEach(function (f) {
                    var v = r.fy[f], pv = prev && prev.fy[f];
                    tds += '<td>' + (v && v.rev != null ? num(v.rev, 0) + chgSmall(v.rev, pv && pv.rev) : '–') + '</td>' +
                           '<td>' + (v && v.eps != null ? num(v.eps, 1) + chgSmall(v.eps, pv && pv.eps) : '–') + '</td>';
                });
                tds += '<td class="l"><span class="fwd" title="' + esc(r.fwd || '') + '">' + esc(r.fwd || '') + '</span></td>';
                return '<tr' + (k >= 4 ? ' class="sa-old"' : '') + '>' + tds + '</tr>';
            }).join('');
            var head = '<thead><tr class="grp"><th colspan="4"></th>' + cols.map(function (f) { return '<th colspan="2">' + esc(f) + 'E</th>'; }).join('') + '<th></th></tr>' +
                '<tr><th class="l">Report</th><th class="l">Rating</th><th>Target</th><th>Upside then</th>' +
                cols.map(function () { return '<th>Revenue ₹ Cr</th><th>EPS ₹</th>'; }).join('') + '<th class="l">Valuation basis</th></tr></thead>';
            return '<details' + (bi < 4 ? ' open' : '') + '><summary>' + bChip(P, b.label) + ' Broker ' + esc(b.label) + ' · ' + b.reports.length + ' report' + (b.reports.length > 1 ? 's' : '') +
                ' · latest ' + esc(latest.reco || '') + ' ' + px(latest.tp) + '</summary><div class="sa-tbl-wrap"><table class="sa-tbl">' + head + '<tbody>' + rows + '</tbody></table></div>' +
                (b.reports.length > 4 ? '<button type="button" class="sa-more">Show all ' + b.reports.length + ' reports</button>' : '') + '</details>';
        }).join('');
    }

    // =====================================================================
    // Peers through the brokers' eyes: /public/api/getbrokerpeers/{t}
    // =====================================================================
    function renderPeers() {
        var R = S.peers, card = $('sa-peer-card');
        if (!R || !R.groups || !R.groups.length || !R.groups.some(function (g) { return g.stocks.length > 1; })) { card.hidden = true; return; }
        card.hidden = false;
        var P = pal(), fys = R.fys || [];
        function g(v) { return v == null ? '–' : '<span class="' + cls(v) + '">' + pct(v, 1) + '</span>'; }
        var head = '<thead><tr class="grp"><th colspan="9"></th>' + fys.map(function (f) { return '<th colspan="2">' + esc(f) + 'E</th>'; }).join('') + '</tr>' +
            '<tr><th class="l">Stock</th><th>MCap ₹ Cr</th><th>Price</th><th class="l">Broker</th><th class="l">Report</th><th class="l">Rating</th><th>Target</th><th>Upside</th>' +
            '<th class="l">Valuation basis</th>' + fys.map(function () { return '<th>Rev g</th><th>EPS g</th>'; }).join('') + '</tr></thead>';
        var nCols = 9 + fys.length * 2;
        $('sa-peer-body').innerHTML = R.groups.map(function (grp) {
            var body = grp.stocks.map(function (s) {
                var bs = s.brokers, rows = [];
                var link = '<a href="/public/stockanalysis/' + encodeURIComponent(s.ticker) + '" target="_blank" rel="noopener">' + esc(s.name || s.ticker) + '</a><span class="t">' + esc(s.ticker) + '</span>';
                var lead = function (span) {
                    return '<td class="l stock" rowspan="' + span + '">' + link + '</td><td rowspan="' + span + '">' + (s.mcap != null ? num(s.mcap, 0) : '–') + '</td>' +
                        '<td rowspan="' + span + '">' + px(s.price) + '</td>';
                };
                if (!bs.length) return '<tbody class="stk' + (s.self ? ' self' : '') + '"><tr>' + lead(1) + '<td class="l tw-muted" colspan="' + (nCols - 3) + '">No recent broker report</td></tr></tbody>';
                bs.forEach(function (b, i) {
                    var tds = (i === 0 ? lead(bs.length) : '') +
                        '<td class="l">' + bChip(P, b.label) + '</td><td class="l">' + fmtD(b.date) + '</td>' +
                        '<td class="l ' + recoCls(b.reco) + '"><b>' + esc(b.reco || '–') + '</b></td>' +
                        '<td>' + px(b.tp) + '</td><td>' + g(b.upside) + '</td>' +
                        '<td class="l"><span class="fwd" title="' + esc(b.fwd || '') + '">' + esc(b.fwd || '–') + '</span></td>';
                    fys.forEach(function (f) { var v = b.fy[f] || {}; tds += '<td>' + g(v.revG) + '</td><td>' + g(v.epsG) + '</td>'; });
                    rows.push('<tr>' + tds + '</tr>');
                });
                return '<tbody class="stk' + (s.self ? ' self' : '') + '">' + rows.join('') + '</tbody>';
            }).join('');
            return '<div class="sa-peer-grp">' + esc(grp.name) + ' <span class="tw-muted" style="font-weight:400">· ' + grp.stocks.length + ' stocks</span></div>' +
                '<div class="sa-tbl-wrap"><table class="sa-tbl">' + head + body + '</table></div>';
        }).join('');
    }

    // =====================================================================
    // Consensus
    // =====================================================================
    function renderConsensus() {
        var C = S.cons, card = $('sa-cons-card');
        if (!C || !C.dates || !C.dates.length) { card.hidden = true; return; }
        card.hidden = false;
        var P = pal(), d = C.dates, k = d.length - 1;
        $('sa-cons-asof').textContent = 'As of ' + fmtD(d[k]) + ' · ' + d.length + ' weeks';

        // tiles
        var price = C.price[k], html = '';
        function chg(arr, weeks) { var j = k - weeks; return j >= 0 && arr[j] ? arr[k] / arr[j] - 1 : null; }
        if (C.tpAvg[k]) {
            html += tile('Target price (avg)', px(C.tpAvg[k]), price ? '<span class="' + cls(C.tpAvg[k] / price - 1) + '">' + pct(C.tpAvg[k] / price - 1, 1) + '</span> vs ' + px(price) : '');
            html += tile('Target range', px(C.tpMin[k]) + ' – ' + px(C.tpMax[k]), C.tpAvg[k] ? 'spread ' + pct((C.tpMax[k] - C.tpMin[k]) / C.tpAvg[k], 0).replace('+', '') : '');
            var t13 = chg(C.tpAvg, 13);
            html += tile('TP change, 13 weeks', '<span class="' + cls(t13) + '">' + pct(t13, 1) + '</span>', '4 weeks: ' + pct(chg(C.tpAvg, 4), 1));
        }
        html += tile('Analysts', C.analysts[k] != null ? String(C.analysts[k]) : '–', k >= 13 && C.analysts[k - 13] != null ? (C.analysts[k] - C.analysts[k - 13] >= 0 ? '+' : '') + (C.analysts[k] - C.analysts[k - 13]) + ' in 13 weeks' : '');
        var fys = Object.keys(C.fy).sort().filter(function (fy) { return C.fy[fy].epsAvg[k] != null; });
        fys.slice(0, 2).forEach(function (fy) {
            var e = C.fy[fy].epsAvg, c13 = chg(e, 13);
            html += tile(fy + ' EPS (avg)', '₹' + num(e[k], 1), '13W revision <span class="' + cls(c13) + '">' + pct(c13, 1) + '</span>');
        });
        fys.slice(0, 2).forEach(function (fy) {
            var f = C.fy[fy], lo = f.epsMin[k], hi = f.epsMax[k], avg = f.epsAvg[k];
            if (lo == null || hi == null) return;
            html += tile(fy + ' EPS range', '₹' + num(lo, 1) + ' – ' + num(hi, 1), avg ? 'spread ' + pct((hi - lo) / Math.abs(avg), 0).replace('+', '') : '');
        });
        $('sa-cons-tiles').innerHTML = html;

        // price vs target: band = tpMin + (tpMax - tpMin) stacked
        var labels = d;
        chart('sa-cons-tp').setOption({
            animationDuration: 300, textStyle: { fontFamily: P.font },
            grid: { left: 4, right: 58, top: 12, bottom: 4, containLabel: true },
            tooltip: Object.assign(tooltipBase(P), {
                trigger: 'axis', axisPointer: { lineStyle: { color: P.axis } },
                formatter: function (ps) {
                    var i = ps[0].dataIndex;
                    return '<b>' + fmtD(d[i]) + '</b><br/>Price ' + px(C.price[i]) + '<br/>TP avg <b>' + px(C.tpAvg[i]) + '</b>' +
                        (C.price[i] && C.tpAvg[i] ? ' <span style="color:' + (C.tpAvg[i] >= C.price[i] ? P.pos : P.neg) + '">' + pct(C.tpAvg[i] / C.price[i] - 1, 1) + '</span>' : '') +
                        '<br/><span style="color:' + P.muted + '">Range ' + px(C.tpMin[i]) + ' – ' + px(C.tpMax[i]) + ' · ' + (C.analysts[i] || '–') + ' analysts</span>';
                }
            }),
            xAxis: { type: 'category', data: labels, boundaryGap: false, axisTick: { show: false }, axisLine: { lineStyle: { color: P.axis } },
                     axisLabel: Object.assign(baseText(P), { hideOverlap: true, formatter: fmtShort }) },
            yAxis: { type: 'value', scale: true, splitNumber: 4, axisLabel: Object.assign(baseText(P), { formatter: axisNum }), splitLine: { lineStyle: { color: P.grid } } },
            series: [
                { name: 'min', type: 'line', stack: 'band', data: C.tpMin, symbol: 'none', lineStyle: { opacity: 0 }, silent: true },
                { name: 'range', type: 'line', stack: 'band', symbol: 'none', lineStyle: { opacity: 0 }, silent: true,
                  areaStyle: { color: alpha(P.s2, .14) },
                  data: C.tpMax.map(function (v, i) { return v != null && C.tpMin[i] != null ? v - C.tpMin[i] : null; }) },
                { name: 'TP avg', type: 'line', data: C.tpAvg, symbol: 'none', lineStyle: { width: 2, color: P.s2 }, itemStyle: { color: P.s2 },
                  endLabel: { show: true, formatter: function () { return px(C.tpAvg[k]); }, color: P.s2, fontSize: 11, fontWeight: 600 } },
                { name: 'Price', type: 'line', data: C.price, symbol: 'none', lineStyle: { width: 2, color: P.s1 }, itemStyle: { color: P.s1 },
                  endLabel: { show: true, formatter: function () { return px(C.price[k]); }, color: P.s1, fontSize: 11, fontWeight: 600 } }
            ]
        }, true);

        // EPS by FY: show the fiscal years that still have a current estimate (max 3)
        var cols = [P.s1, P.s2, P.s3];
        var show = fys.slice(0, 3);
        $('sa-cons-eps-legend').innerHTML = show.map(function (fy, i) { return '<span><i style="background:' + cols[i] + '"></i>' + esc(fy) + ' EPS (avg)</span>'; }).join('') +
            '<span style="opacity:.75">Shaded: analysts\' low – high estimate</span>';
        chart('sa-cons-eps').setOption({
            animationDuration: 300, textStyle: { fontFamily: P.font },
            grid: { left: 4, right: 44, top: 12, bottom: 4, containLabel: true },
            tooltip: Object.assign(tooltipBase(P), {
                trigger: 'axis', axisPointer: { lineStyle: { color: P.axis } },
                formatter: function (ps) {
                    var i = ps[0].dataIndex, s = '<b>' + fmtD(d[i]) + '</b>';
                    show.forEach(function (fy, j) {
                        var f = C.fy[fy]; if (f.epsAvg[i] == null) return;
                        s += '<br/><span style="color:' + cols[j] + '">●</span> ' + fy + ' <b>₹' + num(f.epsAvg[i], 1) + '</b>' +
                            ' <span style="color:' + P.muted + '">(' + num(f.epsMin[i], 1) + '–' + num(f.epsMax[i], 1) + ')</span>';
                    });
                    return s;
                }
            }),
            xAxis: { type: 'category', data: labels, boundaryGap: false, axisTick: { show: false }, axisLine: { lineStyle: { color: P.axis } },
                     axisLabel: Object.assign(baseText(P), { hideOverlap: true, formatter: fmtShort }) },
            yAxis: { type: 'value', scale: true, splitNumber: 4, axisLabel: Object.assign(baseText(P), { formatter: function (v) { return num(v, v < 10 ? 1 : 0); } }), splitLine: { lineStyle: { color: P.grid } } },
            // low-high band per fiscal year (as on the target chart), then the average line
            series: show.slice(0, 2).reduce(function (acc, fy, i) {
                var f = C.fy[fy];
                acc.push({ name: fy + ' low', type: 'line', stack: 'eps' + i, data: f.epsMin, symbol: 'none', lineStyle: { opacity: 0 }, silent: true });
                acc.push({ name: fy + ' range', type: 'line', stack: 'eps' + i, symbol: 'none', lineStyle: { opacity: 0 }, silent: true,
                           areaStyle: { color: alpha(cols[i], .12) },
                           data: f.epsMax.map(function (v, j) { return v != null && f.epsMin[j] != null ? v - f.epsMin[j] : null; }) });
                return acc;
            }, []).concat(show.map(function (fy, i) {
                return { name: fy, type: 'line', data: C.fy[fy].epsAvg, symbol: 'none', connectNulls: false,
                         lineStyle: { width: 2, color: cols[i] }, itemStyle: { color: cols[i] },
                         endLabel: { show: true, formatter: fy, color: cols[i], fontSize: 11, fontWeight: 600 } };
            }))
        }, true);
    }

    // =====================================================================
    // boot
    // =====================================================================
    function renderAll() {
        renderHeader();
        if (S.ohlc) renderPrice();
        if (S.fin) renderFundamentals();
        if (S.details) renderWorkbook();
        renderConsensus();
        if (S.be) renderBroker();
        if (S.peers) renderPeers();
    }

    bindSeg('sa-range', 'data-r', 'range', function () { S.sel = null; S.pending = null; renderPrice(); });
    bindSeg('sa-cmp', 'data-c', 'cmp', onCompare);
    bindSeg('sa-period', 'data-p', 'period', renderFundamentals);
    bindSeg('sa-wb-period', 'data-p', 'wbPeriod', renderWorkbook);
    bindSeg('sa-st-kind', 'data-s', 'stKind', renderStatements);
    $('sa-wb-all').addEventListener('change', renderWorkbook);
    $('sa-be-tables').addEventListener('click', function (e) {   // older reports of a broker: show / hide
        var b = e.target.closest('button.sa-more');
        if (!b) return;
        var tbl = b.parentNode.querySelector('table'), all = tbl.classList.toggle('all');
        b.textContent = all ? 'Show latest 4 reports' : 'Show all ' + tbl.tBodies[0].rows.length + ' reports';
    });
    function bePick(e, only) {
        var b = e.target.closest('button[data-b]');
        if (!b || !S.be) return;
        var k = b.getAttribute('data-b');
        if (only) {   // double-click: this broker only (the price line stays as it is)
            S.be.brokers.forEach(function (x) { S.beOff[x.label] = x.label !== k; });
            if (k === 'P') S.beOff.P = false;
        } else S.beOff[k] = !S.beOff[k];
        renderBroker();
    }
    $('sa-be-pick').addEventListener('click', function (e) { if (e.detail < 2) bePick(e, false); });
    $('sa-be-pick').addEventListener('dblclick', function (e) { bePick(e, true); });
    $('sa-be-fy').addEventListener('click', function (e) {
        var b = e.target.closest('button[data-f]');
        if (!b) return;
        S.beFy = b.getAttribute('data-f');
        renderBroker();
    });
    ['sa-res', 'sa-mcap'].forEach(function (id) {       // on/off toggles: result-day markers, market cap line
        var key = id === 'sa-res' ? 'res' : 'mcap';
        $(id).addEventListener('click', function () {
            S[key] = !S[key];
            this.classList.toggle('on', S[key]);
            this.setAttribute('aria-pressed', String(S[key]));
            renderPrice();
        });
    });
    // =====================================================================
    // Returns and risk (closing prices) and valuation history (/public/api/getstockvaluationseries/{t}); TwChart draws
    // them and follows the theme on its own
    // =====================================================================
    var pct1 = function (v, axis) { return Number(v).toFixed(axis ? 0 : 1) + '%'; };
    var times = function (v) { return num(v, v < 10 ? 1 : 0) + '×'; };

    /** Return from the last close on or before the same date a month earlier, for every trading day, in %. */
    function monthReturns(O) {
        var out = { d: [], r: [] }, j = 0;
        O.d.forEach(function (s, i) {
            var d = parseD(s), t = new Date(d.getFullYear(), d.getMonth() - 1, 1);
            t.setDate(Math.min(d.getDate(), new Date(t.getFullYear(), t.getMonth() + 1, 0).getDate()));
            if (parseD(O.d[0]) > t) return;
            while (parseD(O.d[j + 1]) <= t) j++;
            if (t - parseD(O.d[j]) > 15 * 864e5 || !(O.c[j] > 0)) return;   // a hole in the prices
            out.d.push(s);
            out.r.push((O.c[i] / O.c[j] - 1) * 100);
        });
        return out;
    }

    /**
     * Closes fit for returns: single days still at the price before a split (they jump and come straight back) are left
     * out, and the history starts after the last break too large for trading (a split or demerger never adjusted).
     */
    function cleanCloses(O) {
        var d = [], c = [], i, k, from = 0;
        for (i = 0; i < O.c.length; i++) {
            var a = c[c.length - 1], v = O.c[i], b = O.c[i + 1];
            if (!(v > 0)) continue;
            if (a && b && Math.abs(b / a - 1) < 0.25 && (v / a > 1.4 && v / b > 1.4 || v / a < 0.7 && v / b < 0.7)) continue;
            d.push(O.d[i]);
            c.push(v);
        }
        for (k = 1; k < c.length; k++) if (c[k] / c[k - 1] < 0.58 || c[k] / c[k - 1] > 1.6) from = k;
        return { d: d.slice(from), c: c.slice(from) };
    }

    function renderRisk() {
        var O = S.ohlc && cleanCloses(S.ohlc);
        if (!O || O.d.length < 250 || !window.TwChart) return;   // under a year says little
        var m = monthReturns(O), st = TwChart.stats(m.r, 34);
        if (!st) return;
        $('sa-risk-card').hidden = false;
        st.years = 1;
        st.period = '1-month';
        var view = function () {
            if (S.riskView === 'time') TwChart.band('sa-risk-1', { labels: m.d, data: m.r, name: '1-month return', mean: st.mean, sd: st.sd, fmt: pct1 }, 280);
            else TwChart.bell('sa-risk-1', st, 280);
        };
        $('sa-risk-n1').textContent = 'Latest ' + pct1(st.latest) + ', higher than ' + Math.round(st.belowLatestPct) + '% of months since ' +
            O.d[0].slice(0, 4) + '. Average ' + pct1(st.mean) + '; shaded range ' + pct1(st.mean - st.sd) + ' to ' + pct1(st.mean + st.sd) + '.';
        bindSeg('sa-risk-view', 'data-v', 'riskView', view);
        view();

        var peak = -Infinity, worst = 0, worstI = 0, peakI = 0, dd = O.c.map(function (c, i) {
            if (c >= peak) { peak = c; peakI = i; }
            var v = (c / peak - 1) * 100;
            if (v < worst) { worst = v; worstI = i; }
            return v;
        });
        var now = dd[dd.length - 1], deeper = 100 * dd.filter(function (v) { return v < now; }).length / dd.length;
        $('sa-risk-n2').textContent = 'Since ' + fmtShort(O.d[0]) + ': ' + (now > -0.05 ? 'at its highest close now.' : 'now ' + pct1(now) + ' from the highest close (' + fmtD(O.d[peakI]) + '); it was lower than this ' +
            Math.round(deeper) + '% of the time.') + ' Deepest fall ' + pct1(worst) + ' (' + fmtD(O.d[worstI]) + '). A past low is not a floor.';
        TwChart.band('sa-risk-2', { labels: O.d, data: dd, name: 'From peak', area: true, fmt: pct1 }, 280);
    }

    /** Price / consensus EPS of the next 12 months (this and next fiscal year weighted by time), per consensus week. */
    function forwardPe(dates) {
        var C = S.cons, at = {};
        if (!C || !C.dates) return null;
        C.dates.forEach(function (s, k) {
            var d = parseD(s), y = d.getMonth() >= 3 ? d.getFullYear() + 1 : d.getFullYear();
            var f = function (yy) { var x = C.fy['FY' + String(yy).slice(2)]; return x ? x.epsAvg[k] : null; };
            var left = (new Date(y, 2, 31) - d) / (365 * 864e5), e1 = f(y), e2 = f(y + 1);
            var eps = e1 != null && e2 != null ? e1 * left + e2 * (1 - left) : null;
            if (eps > 0 && C.price[k] > 0) at[s] = C.price[k] / eps;
        });
        var keys = Object.keys(at).sort(), j = 0;
        if (keys.length < 8) return null;
        return dates.map(function (s) {   // the week's value on the closest earlier consensus day, at most 10 days old
            while (j < keys.length - 1 && keys[j + 1] <= s) j++;
            return keys[j] <= s && parseD(s) - parseD(keys[j]) <= 10 * 864e5 ? at[keys[j]] : null;
        });
    }

    function renderValuation() {
        var V = S.valn;
        if (!V || !V.d || V.d.length < 52 || !window.TwChart) return;
        var bank = isFinancial(), count = function (a) { return a.filter(function (v) { return v != null; }).length; };
        // left out: a PE after a collapse in profit (says nothing about value and flattens the rest of the chart) and
        // a single week that jumps and comes straight back (wrong source data)
        var cap = function (a) {
            var st = TwChart.stats(a);
            return st ? a.map(function (v, i) {
                var b = a[i - 1], n = a[i + 1];
                var spike = v != null && b && n && (v / b > 1.3 && v / n > 1.3 || v / b < 0.77 && v / n < 0.77);
                return v != null && (v > 5 * st.median || spike) ? null : v;
            }) : a;
        };
        var pe = cap(V.pe), pb = cap(V.pb), drawn = 0;
        var put = function (i, title, data, extra, note) {
            var ok = count(data) >= 52, st = ok ? TwChart.stats(data) : null;
            $('sa-val-t' + i).parentNode.hidden = !ok;
            if (!ok) return;
            drawn++;
            $('sa-val-card').hidden = false;
            $('sa-val-t' + i).textContent = title;
            $('sa-val-n' + i).textContent = 'Latest ' + times(st.latest) + ', average ' + times(st.mean) + '; higher than ' + Math.round(st.belowLatestPct) + '% of weeks.' + (note || '');
            TwChart.band('sa-val-' + i, { labels: V.d, data: data, name: title, mean: st.mean, sd: st.sd, fmt: times, extra: extra }, 280);
        };
        var fwd = forwardPe(V.d), fx = fwd && count(fwd) ? [{ name: 'Forward PE (consensus)', data: cap(fwd) }] : [];
        if (bank) {
            put(1, 'Price to book', pb, []);
            put(2, 'PE (TTM)', pe, fx);
        } else {
            put(1, 'PE (TTM)', pe, fx);
            put(2, 'PE compared with NIFTY 50', pe.map(function (v, k) { return v != null && V.npe[k] ? v / V.npe[k] : null; }), [], ' 1× = same PE as the NIFTY 50.');
        }
        if (drawn) $('sa-val-sub').textContent = 'Week by week since ' + fmtShort(V.d[0]) + '. Dashed = its own average, shaded = average ± 1 standard deviation.';
    }

    document.addEventListener('tw-themechange', renderAll);
    if (window.matchMedia) {
        var mq = window.matchMedia('(prefers-color-scheme: dark)');
        (mq.addEventListener ? mq.addEventListener.bind(mq, 'change') : mq.addListener.bind(mq))(renderAll);
    }

    chart('sa-price-chart').showLoading('default', { text: '', color: pal().s1, maskColor: 'transparent' });
    bindMeasure();

    var t = encodeURIComponent(TICKER);
    var pOhlc = getJSON('/public/api/getstockohlc/' + t).then(function (r) { S.ohlc = r; }).catch(function () { S.ohlc = { d: [] }; })
        .then(function () { chart('sa-price-chart').hideLoading(); renderHeader(); renderPrice(); });
    var pDet = getJSON('/public/api/getstockdetails/' + t).then(function (r) { S.details = r; renderHeader(); }).catch(function () {});
    var pCons = getJSON('/public/api/getconsensus/' + t).then(function (r) { S.cons = r; }).catch(function () { S.cons = null; });
    var pFin = getJSON('/public/api/getstockfinancials/' + t).then(function (r) { S.fin = r; }).catch(function () { S.fin = null; });
    pOhlc.then(renderRisk);
    var pVal = getJSON('/public/api/getstockvaluationseries/' + t).then(function (r) { S.valn = r; }).catch(function () { S.valn = null; });
    Promise.all([pVal, pDet, pCons]).then(renderValuation);
    loadLive();
    setInterval(loadLive, 120000);   // the server caches quotes for 2 minutes
    loadMarkets();
    setInterval(loadMarkets, 120000);   // the server caches index quotes for 2 minutes
    getJSON('/public/api/getanalystviews/' + t).then(function (r) { S.views = r; renderViews(); }).catch(function () {});
    var pBe = getJSON('/public/api/getbrokerestimates/' + t).then(function (r) { S.be = r; }).catch(function () { S.be = null; });
    Promise.all([pBe, pOhlc]).then(renderBroker);   // the target chart draws the price behind the targets
    getJSON('/public/api/getbrokerpeers/' + t).then(function (r) { S.peers = r; renderPeers(); }).catch(function () {});
    Promise.all([pFin, pOhlc]).then(function () {   // result-day markers need the workbook's dates and the prices
        var any = S.ohlc.d.length > 0 && resultDays().length > 0;
        $('sa-res').hidden = !any;
        $('sa-res-hint').hidden = !any;
        $('sa-toggles').hidden = $('sa-res').hidden && $('sa-mcap').hidden;
        if (any) renderPrice();
    });
    Promise.all([pDet, pFin, pOhlc]).then(function () {   // market cap needs a share count (workbook or today's)
        var any = S.ohlc.d.length > 0 && !!mcapSeries({ c: [1], d: [S.ohlc.d[S.ohlc.d.length - 1]] });
        $('sa-mcap').hidden = !any;
        $('sa-toggles').hidden = $('sa-res').hidden && $('sa-mcap').hidden;
        if (any) renderPrice();
    });
    Promise.all([pDet, pCons, pFin, pOhlc]).then(function () { renderTiles(); renderFundamentals(); renderStatements(); renderWorkbook(); renderConsensus(); });
})();
