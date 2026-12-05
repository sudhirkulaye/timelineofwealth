/*
 * RetireEngine: the Monte Carlo engine behind the two retirement tools
 *   /public/retirementfundcalculation  (how much fund you need, as a range)
 *   /public/retirementfundlasting      (how long a fund lasts)
 * Ported from the Jupyter notebooks MonteCarloRetirementSimulator / RetirementFundSimulation and extended.
 * No DOM and plain ES5, so it also runs under jjs for testing.
 *
 * One simulated year:
 *   - every asset class returns a lognormal draw that matches its long-run CAGR and volatility; asset classes
 *     move together through a Cholesky factor of the correlation table; the portfolio is rebalanced to its
 *     target mix every year and fees and taxes come off;
 *   - "fat tails": 1 year in 10 is turbulent (every shock x2.06) and the rest calm (x0.8); same variance,
 *     more extreme years;
 *   - inflation is AR(1) around its long-run mean (persistence phi), independent of returns;
 *   - spending rises with that year's inflation, health costs rise faster, pension or rent comes in, one-off
 *     expenses go out, and money is withdrawn at the start, middle or end of the year.
 * Scenarios come from a seeded generator and are cached, so changing an input never reshuffles the dice.
 */
(function (root) {
    'use strict';

    // ---------------------------------------------------------------- assumptions
    // Long-run, nominal, in rupees, before fees and taxes. ret = CAGR, vol = SD of yearly returns.
    var ASSETS = [
        { key: 'lc', name: 'Indian equity: large cap', short: 'Large cap', ret: 11.0, vol: 20, eq: true,
          eg: 'NIFTY 50 index funds, large-cap and flexi-cap funds' },
        { key: 'ms', name: 'Indian equity: mid and small cap', short: 'Mid & small cap', ret: 12.0, vol: 28, eq: true,
          eg: 'Mid-cap and small-cap funds' },
        { key: 'intl', name: 'International equity', short: 'International', ret: 10.0, vol: 16, eq: true,
          eg: 'US and global equity funds, in rupees' },
        { key: 'debt', name: 'Bonds and deposits', short: 'Bonds & FDs', ret: 7.0, vol: 4,
          eg: 'FDs, debt funds, PPF, EPF, SCSS, government bonds' },
        { key: 'gold', name: 'Gold', short: 'Gold', ret: 8.0, vol: 15,
          eg: 'Gold ETFs and funds, sovereign gold bonds' },
        { key: 'cash', name: 'Cash and liquid funds', short: 'Cash', ret: 5.5, vol: 1,
          eg: 'Savings account, liquid and overnight funds' }
    ];
    // correlations of yearly (log) returns, same order as ASSETS
    var CORR = [
        [1.00, 0.85, 0.45, 0.10, -0.05, 0.00],
        [0.85, 1.00, 0.40, 0.05, -0.05, 0.00],
        [0.45, 0.40, 1.00, 0.00, 0.15, 0.00],
        [0.10, 0.05, 0.00, 1.00, 0.10, 0.30],
        [-0.05, -0.05, 0.15, 0.10, 1.00, 0.00],
        [0.00, 0.00, 0.00, 0.30, 0.00, 1.00]
    ];
    // weights in %, same order as ASSETS
    var PRESETS = [
        { key: 'fd', name: 'Deposits only', w: [0, 0, 0, 85, 0, 15], note: 'FDs, bonds and cash; no shares or gold' },
        { key: 'con', name: 'Conservative', w: [20, 5, 0, 60, 5, 10], note: 'About a quarter in shares' },
        { key: 'bal', name: 'Balanced', w: [30, 10, 5, 40, 10, 5], note: 'About half in shares' },
        { key: 'gro', name: 'Growth', w: [40, 15, 10, 25, 5, 5], note: 'About two-thirds in shares' },
        { key: 'agg', name: 'Aggressive', w: [50, 25, 10, 10, 5, 0], note: 'Mostly shares' }
    ];
    var LIMITS = { retireYears: 75, saveYears: 60, inflYears: 100 };   // stored years per scenario
    var FAT = { p: 0.1, calm: 0.8, wild: Math.sqrt((1 - 0.9 * 0.64) / 0.1) };

    // ---------------------------------------------------------------- small maths
    function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
    function num(v, d) { v = +v; return isFinite(v) ? v : d; }

    function normCdf(x) {   // Abramowitz-Stegun 7.1.26
        var t = 1 / (1 + 0.3275911 * Math.abs(x) / Math.SQRT2);
        var y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t *
            Math.exp(-x * x / 2);
        return x >= 0 ? (1 + y) / 2 : (1 - y) / 2;
    }

    /** Lognormal parameters (of ln(1+R)) for a given CAGR and SD of simple yearly returns (both as fractions). */
    function lnParams(cagr, vol) {
        var g1 = 1 + Math.max(cagr, -0.9), v = Math.max(vol, 0);
        var x = (1 + Math.sqrt(1 + 4 * v * v / (g1 * g1))) / 2;
        return { m: Math.log(g1), s: Math.sqrt(Math.log(x)) };
    }

    function cholesky(A) {
        var n = A.length, L = [], i, j, k, s;
        for (i = 0; i < n; i++) { L.push([]); for (j = 0; j < n; j++) L[i].push(0); }
        for (i = 0; i < n; i++) {
            for (j = 0; j <= i; j++) {
                s = A[i][j];
                for (k = 0; k < j; k++) s -= L[i][k] * L[j][k];
                if (i === j) {
                    if (!(s > 1e-9)) return null;
                    L[i][i] = Math.sqrt(s);
                } else {
                    L[i][j] = s / L[j][j];
                }
            }
        }
        return L;
    }

    /** Cholesky of a correlation table; if it is not a valid one, shrink the off-diagonals towards 0 until it is. */
    function corrFactor(C) {
        var n = C.length, lam, i, j, A, L;
        for (lam = 1; lam > -0.001; lam -= 0.05) {
            A = [];
            for (i = 0; i < n; i++) {
                A.push([]);
                for (j = 0; j < n; j++) A[i].push(i === j ? 1 : clamp(num(C[i][j], 0), -1, 1) * lam);
            }
            L = cholesky(A);
            if (L) return { L: L, used: A, shrink: Math.round(lam * 100) / 100 };
        }
        return { L: cholesky(identity(n)), used: identity(n), shrink: 0 };
    }
    function identity(n) {
        var A = [], i, j;
        for (i = 0; i < n; i++) { A.push([]); for (j = 0; j < n; j++) A[i].push(i === j ? 1 : 0); }
        return A;
    }

    function normWeights(w) {
        var s = 0, i, out = [];
        for (i = 0; i < w.length; i++) s += Math.max(0, num(w[i], 0));
        for (i = 0; i < w.length; i++) out.push(s > 0 ? Math.max(0, num(w[i], 0)) / s : 1 / w.length);
        return out;
    }

    /**
     * Expected behaviour of a mix, worked out analytically (no simulation).
     * assets: [{ret, vol}] as fractions; weights: any scale; drag: fraction a year.
     * Returns fractions: mean (average yearly return), vol, cagr (long-run compound return), bad / good (1-in-20 year),
     * pLoss (chance of a losing year), equity (share in equity classes).
     */
    function portfolioStats(assets, weights, corr, drag) {
        var n = assets.length, w = normWeights(weights), F = corrFactor(corr || identity(n)), C = F.used;
        var m = [], s = [], E = [], i, j, mean = 0, v = 0, eq = 0;
        for (i = 0; i < n; i++) {
            var p = lnParams(assets[i].ret, assets[i].vol);
            m.push(p.m); s.push(p.s); E.push(Math.exp(p.m + p.s * p.s / 2) - 1);
            mean += w[i] * E[i];
            if (assets[i].eq) eq += w[i];
        }
        for (i = 0; i < n; i++) {
            for (j = 0; j < n; j++) {
                v += w[i] * w[j] * (1 + E[i]) * (1 + E[j]) * (Math.exp(C[i][j] * s[i] * s[j]) - 1);
            }
        }
        var keep = 1 - (drag || 0);
        mean = (1 + mean) * keep - 1;
        v = v * keep * keep;
        var s2 = Math.log(1 + v / ((1 + mean) * (1 + mean))), sp = Math.sqrt(s2), mp = Math.log(1 + mean) - s2 / 2;
        return {
            mean: mean, vol: Math.sqrt(v), cagr: Math.exp(mp) - 1,
            bad: Math.exp(mp - 1.6449 * sp) - 1, good: Math.exp(mp + 1.6449 * sp) - 1,
            pLoss: sp > 0 ? normCdf(-mp / sp) : (mp < 0 ? 1 : 0), equity: eq, shrink: F.shrink
        };
    }

    // ---------------------------------------------------------------- random numbers
    function sfc32(a, b, c, d) {
        return function () {
            a |= 0; b |= 0; c |= 0; d |= 0;
            var t = (a + b | 0) + d | 0;
            d = d + 1 | 0;
            a = b ^ b >>> 9;
            b = c + (c << 3) | 0;
            c = c << 21 | c >>> 11;
            c = c + t | 0;
            return (t >>> 0) / 4294967296;
        };
    }
    function stream(seed, id) {
        var r = sfc32(0x9E3779B9 ^ seed, 0x243F6A88 + id * 0x1000193, 0xB7E15162 ^ (id * 2654435761), seed * 31 + id), i;
        for (i = 0; i < 20; i++) r();
        return r;
    }
    function normals(rng) {
        var spare = 0, has = false;
        return function () {
            if (has) { has = false; return spare; }
            var u = 1 - rng(), v = rng(), r = Math.sqrt(-2 * Math.log(u)), th = 2 * Math.PI * v;
            spare = r * Math.sin(th); has = true;
            return r * Math.cos(th);
        };
    }

    // scenario arrays are cached by their inputs; the least recently used goes first (a page's main arrays stay
    // while its what-if rows try other mixes)
    var cache = {}, cacheOrder = [], CACHE_MAX = 16;
    function cached(key, make) {
        var i = cacheOrder.indexOf(key);
        if (i >= 0) { cacheOrder.splice(i, 1); cacheOrder.push(key); return cache[key]; }
        var v = make();
        if (cacheOrder.length >= CACHE_MAX) delete cache[cacheOrder.shift()];
        cacheOrder.push(key);
        return (cache[key] = v);
    }

    /**
     * Yearly portfolio returns for nSims scenarios x years (Float32Array, scenario-major), net of drag.
     * o: {assets:[{ret,vol}] fractions, weights, corr, drag, tails:'normal'|'fat', nSims, years, seed, id}
     * Every scenario draws a full set of shocks for every asset class whatever the weights, so two mixes face the
     * same markets (common random numbers).
     */
    function portfolioReturns(o) {
        var key = 'R' + JSON.stringify([o.assets, o.weights, o.corr, o.drag, o.tails, o.nSims, o.years, o.seed, o.id]);
        return cached(key, function () {
            var n = o.assets.length, N = o.nSims, Y = o.years, out = new Float32Array(N * Y);
            var L = corrFactor(o.corr || identity(n)).L, w = normWeights(o.weights), m = [], s = [], i, j, p, t, idx = 0;
            for (i = 0; i < n; i++) { var q = lnParams(o.assets[i].ret, o.assets[i].vol); m.push(q.m); s.push(q.s); }
            var nrm = normals(stream(o.seed, o.id)), reg = stream(o.seed, o.id + 50), z = [], keep = 1 - (o.drag || 0);
            var fat = o.tails === 'fat';
            for (p = 0; p < N; p++) {
                for (t = 0; t < Y; t++, idx++) {
                    for (i = 0; i < n; i++) z[i] = nrm();
                    var u = reg(), k = fat ? (u < FAT.p ? FAT.wild : FAT.calm) : 1, R = 0;
                    for (i = 0; i < n; i++) {
                        if (w[i] === 0) continue;
                        var y = 0;
                        for (j = 0; j <= i; j++) y += L[i][j] * z[j];
                        R += w[i] * (Math.exp(m[i] + s[i] * k * y) - 1);
                    }
                    out[idx] = (1 + R) * keep - 1;
                }
            }
            return out;
        });
    }

    /** Inflation deviations from the long-run mean, AR(1) starting from its long-run spread (Float32Array). */
    function inflationDevs(o) {
        var key = 'I' + JSON.stringify([o.sd, o.phi, o.nSims, o.years, o.seed]);
        return cached(key, function () {
            var N = o.nSims, Y = o.years, out = new Float32Array(N * Y), phi = clamp(o.phi || 0, 0, 0.95);
            var e = o.sd * Math.sqrt(1 - phi * phi), nrm = normals(stream(o.seed, 7)), p, t, d, idx = 0;
            for (p = 0; p < N; p++) {
                d = o.sd * nrm();
                out[idx++] = d;
                for (t = 1; t < Y; t++) { d = phi * d + e * nrm(); out[idx++] = d; }
            }
            return out;
        });
    }

    // ---------------------------------------------------------------- statistics
    var NATIVE_SORT = typeof Float64Array !== 'undefined' && typeof Float64Array.prototype.sort === 'function';
    /** ascending copy of a typed array (typed-array sort is numeric and puts Infinity last) */
    function sorted(a) {
        var c = new Float64Array(a.length), i;
        for (i = 0; i < a.length; i++) c[i] = a[i];
        if (NATIVE_SORT) return c.sort();
        return Array.prototype.sort.call(c, function (x, y) { return x === y ? 0 : (x < y ? -1 : 1); });
    }
    function sortNum(a) {
        if (NATIVE_SORT) return a.sort();
        return Array.prototype.sort.call(a, function (x, y) { return x === y ? 0 : (x < y ? -1 : 1); });
    }
    /** q in [0,1] of an ascending array; +-Infinity entries are allowed (censored values). */
    function quantile(sorted, q) {
        var n = sorted.length;
        if (!n) return NaN;
        var pos = clamp(q, 0, 1) * (n - 1), lo = Math.floor(pos), hi = Math.ceil(pos), a = sorted[lo], b = sorted[hi];
        if (lo === hi || a === b) return a;
        if (!isFinite(a) || !isFinite(b)) return pos - lo < 0.5 ? a : b;
        return a + (b - a) * (pos - lo);
    }
    /** share of an ascending array that is <= x */
    function cdf(sorted, x) {
        var lo = 0, hi = sorted.length;
        while (lo < hi) { var mid = (lo + hi) >> 1; if (sorted[mid] <= x) lo = mid + 1; else hi = mid; }
        return sorted.length ? lo / sorted.length : NaN;
    }
    var PCTS = [0.05, 0.10, 0.25, 0.50, 0.75, 0.90, 0.95];
    function columnPercentiles(store, nSims, width, t) {
        var col = new Float64Array(nSims), p, out = {};
        for (p = 0; p < nSims; p++) col[p] = store[p * width + t];
        sortNum(col);
        for (p = 0; p < PCTS.length; p++) out['p' + Math.round(PCTS[p] * 100)] = quantile(col, PCTS[p]);
        return out;
    }
    /** median of one year across scenarios, skipping NaN (scenarios with nothing to report that year); NaN if none */
    function columnMedian(store, nSims, width, t) {
        var col = [], p, v;
        for (p = 0; p < nSims; p++) { v = store[p * width + t]; if (v === v) col.push(v); }
        return col.length ? quantile(sorted(col), 0.5) : NaN;   // sorted() copies into a typed array: numeric order
    }

    // ---------------------------------------------------------------- retirement years
    /**
     * Run the retirement years of every scenario.
     * o: {
     *   nSims, N: years to simulate, T: years to the plan age (<= N), off: years from today to retirement in the
     *   inflation path (0 when retiring now),
     *   corpus: fund at retirement (nominal),
     *   spend, health, income: yearly amounts in today's money; healthExtra: extra yearly inflation on health costs;
     *   incomeReal: pension/rent rises with inflation; incomeStart: first retirement year (1-based) it is paid;
     *   lumps: [{t, amount}] one-off expenses in today's money, t = retirement year (1-based);
     *   timing: 'start' | 'mid' | 'end'; rule: 'fixed' | 'skip' | 'guard'; inflMean;
     *   full: keep per-year percentiles (charts and tables)
     * }
     * ret: yearly returns with stride rs per scenario; infl: inflation deviations with stride is.
     */
    function retirement(o, ret, rs, infl, is) {
        var NS = o.nSims, N = o.N, T = Math.min(o.T, N), off = o.off || 0, C0 = o.corpus || 0;
        var spend0 = o.spend || 0, health0 = o.health || 0, inc0 = o.income || 0, hx = o.healthExtra || 0;
        var t0 = Math.max(1, o.incomeStart || 1), mean = o.inflMean, timing = o.timing || 'start', rule = o.rule || 'fixed';
        var lumpAt = [], i, p, t;
        for (t = 0; t <= N + 1; t++) lumpAt.push(0);
        (o.lumps || []).forEach(function (l) { if (l.t >= 1 && l.t <= N) lumpAt[l.t] += l.amount; });

        var W1 = N + 1, full = !!o.full;
        var nom = full ? new Float32Array(NS * W1) : null, real = full ? new Float32Array(NS * W1) : null;
        var wd = full ? new Float32Array(NS * N) : null, plannedSt = full ? new Float32Array(NS * N) : null;
        var incSt = full ? new Float32Array(NS * N) : null, priceSt = full ? new Float32Array(NS * W1) : null;
        var lasting = new Float64Array(NS), req = new Float64Array(NS), maxSpend = new Float64Array(NS);
        var endReal = new Float64Array(NS), minRatio = new Float64Array(NS), avgRatio = new Float64Array(NS);
        var survive = new Float64Array(N + 1);

        for (p = 0; p < NS; p++) {
            var rb = p * rs, ib = p * is, P = 1, H = 1, k;
            for (k = 0; k < off; k++) {   // price level on the day of retirement
                var pi0 = Math.max(mean + infl[ib + k], -0.5);
                P *= 1 + pi0; H *= 1 + pi0 + hx;
            }
            var C = C0, alive = true, last = N, cur = spend0 * P, incFix = 0, WR0 = 0;
            var G = 1, A = 0, B = 0, reqP = 0, maxS = Infinity, sumCur = 0, sumPlan = 0, minR = Infinity;
            if (full) { nom[p * W1] = C0; real[p * W1] = C0 / P; priceSt[p * W1] = P; }
            for (t = 1; t <= N; t++) {
                var r = ret[rb + t - 1], pi = Math.max(mean + infl[ib + off + t - 1], -0.5);
                var planned = spend0 * P, hl = health0 * H, lump = lumpAt[t] * P, inc = 0;
                if (t >= t0) {
                    if (t === t0) incFix = inc0 * P;
                    inc = o.incomeReal ? inc0 * P : incFix;
                }
                // spending rules move this year's lifestyle spending (cur); 'fixed' keeps it on plan
                if (rule === 'fixed') cur = planned;
                else if (rule === 'guard' && t > 1 && alive && WR0 > 0 && C > 0) {
                    // guardrails: one-off expenses do not count towards the withdrawal rate
                    var rate = (cur + hl - inc) / C;
                    if (rate > WR0 * 1.2) cur *= 0.9;
                    else if (rate < WR0 * 0.8) cur *= 1.1;
                    cur = clamp(cur, planned * 0.75, planned * 1.5);
                }
                var W = cur + hl + lump - inc;
                if (t === 1 && C0 > 0) WR0 = (cur + hl - inc) / C0;
                var g = 1 + r, h = Math.sqrt(Math.max(g, 0));

                // fixed-rule solver: smallest corpus, and largest first-year spending, that fund every year to T
                if (t <= T) {
                    var f = timing === 'start' ? G : (timing === 'mid' ? G * h : G * g);
                    A += P / f; B += (hl + lump - inc) / f;
                    var D = spend0 * A + B;
                    if (D > reqP) reqP = D;
                    var sMax = (C0 - B) / A;
                    if (sMax < maxS) maxS = sMax;
                }
                G *= g;

                if (alive) {
                    var X = timing === 'start' ? C : (timing === 'mid' ? C * h : C * g);
                    if (X >= W) {
                        X -= W;
                        C = timing === 'start' ? X * g : (timing === 'mid' ? X * h : X);
                        sumCur += cur; sumPlan += planned;
                        if (planned > 0 && cur / planned < minR) minR = cur / planned;
                    } else {
                        alive = false;
                        last = t - 1 + (W > 0 ? Math.max(X, 0) / W : 0);
                        C = 0;
                    }
                }
                if (full) {
                    var q = p * N + t - 1;
                    wd[q] = alive ? W : NaN;      // withdrawals are summarised over the scenarios still paying
                    plannedSt[q] = planned + hl + lump;
                    incSt[q] = inc;
                }
                if (rule === 'skip') { if (r >= 0) cur *= 1 + pi; }
                else if (rule === 'guard') cur *= 1 + pi;
                P *= 1 + pi; H *= 1 + pi + hx;
                if (full) { nom[p * W1 + t] = C; real[p * W1 + t] = C / P; priceSt[p * W1 + t] = P; }
                if (t === T) endReal[p] = C / P;
            }
            lasting[p] = alive ? Infinity : last;
            req[p] = reqP;
            maxSpend[p] = maxS;
            minRatio[p] = minR === Infinity ? 1 : minR;
            avgRatio[p] = sumPlan > 0 ? sumCur / sumPlan : 1;
            for (t = 0; t <= N; t++) { if (lasting[p] >= t) survive[t] += 1; }
        }
        for (t = 0; t <= N; t++) survive[t] /= NS;

        var res = {
            N: N, T: T, nSims: NS, survival: survive,
            raw: { lasting: lasting, req: req, maxSpend: maxSpend },   // scenario order, for pairing with other results
            lasting: sorted(lasting), req: sorted(req), maxSpend: sorted(maxSpend),
            endReal: sortNum(endReal), minRatio: sortNum(minRatio), avgRatio: sortNum(avgRatio)
        };
        res.success = survive[T];
        if (full) {
            res.nominal = []; res.real = []; res.wdMed = []; res.plannedMed = []; res.incomeMed = []; res.priceMed = [];
            for (t = 0; t <= N; t++) {
                res.nominal.push(columnPercentiles(nom, NS, W1, t));
                res.real.push(columnPercentiles(real, NS, W1, t));
                res.priceMed.push(columnPercentiles(priceSt, NS, W1, t).p50);
            }
            for (t = 0; t < N; t++) {
                res.wdMed.push(columnMedian(wd, NS, N, t));
                res.plannedMed.push(columnPercentiles(plannedSt, NS, N, t).p50);
                res.incomeMed.push(columnPercentiles(incSt, NS, N, t).p50);
            }
        }
        return res;
    }

    /** One scenario with steady returns and steady inflation: the deterministic notebook, generalised. */
    function steady(o, rate) {
        var N = o.N, Y = (o.off || 0) + N, ret = new Float32Array(N), infl = new Float32Array(Y), t;
        for (t = 0; t < N; t++) ret[t] = rate;
        var oo = {}, k;
        for (k in o) if (o.hasOwnProperty(k)) oo[k] = o[k];
        oo.nSims = 1; oo.full = true;
        var r = retirement(oo, ret, N, infl, Y);
        return {
            nominal: r.nominal.map(function (x) { return x.p50; }),
            real: r.real.map(function (x) { return x.p50; }),
            lasting: r.lasting[0], req: r.req[0], maxSpend: r.maxSpend[0], planned: r.plannedMed, income: r.incomeMed
        };
    }

    // ---------------------------------------------------------------- savings years + retirement (fund needed)
    /**
     * For every scenario: the fund needed on the day of retirement to pay for every year to the plan age, what the
     * current savings and monthly SIP grow to by then, and the SIP / lump sum that would close the gap.
     * o: retirement() fields (spend etc. in today's money) plus
     *   Y: years to retirement, savings, sip (monthly), stepUp (yearly SIP increase), retPre (returns before retirement),
     *   full: keep the savings fan
     */
    function lifecycle(o, retPost, rsPost, retPre, rsPre, infl, is) {
        var NS = o.nSims, Y = o.Y, p, k, key, dec = {};
        for (key in o) if (o.hasOwnProperty(key)) dec[key] = o[key];
        dec.off = Y; dec.N = o.T; dec.corpus = 0; dec.rule = 'fixed'; dec.full = false;
        var need = retirement(dec, retPost, rsPost, infl, is).raw.req;   // nominal, on the day of retirement

        var S0 = o.savings || 0, sip = o.sip || 0, up = o.stepUp || 0, W = Y + 1;
        var fan = o.full && Y > 0 ? new Float32Array(NS * W) : null, fanReal = fan ? new Float32Array(NS * W) : null;
        var reqReal = new Float64Array(NS), proj = new Float64Array(NS), projReal = new Float64Array(NS);
        var sipNeed = new Float64Array(NS), sipFlat = new Float64Array(NS), lumpNeed = new Float64Array(NS);
        var PY = new Float64Array(NS), ok = 0, steps = [];
        for (k = 1; k <= Y; k++) steps.push(Math.pow(1 + up, k - 1));
        for (p = 0; p < NS; p++) {
            var ib = p * is, rb = p * rsPre, P = 1, ga = 1, b1 = 0, b0 = 0, V = S0;
            if (fan) { fan[p * W] = S0; fanReal[p * W] = S0; }
            for (k = 1; k <= Y; k++) {
                // monthly SIP: a year's 12 instalments go in, on average, mid-year
                var g = 1 + retPre[rb + k - 1], h = Math.sqrt(Math.max(g, 0)), c = steps[k - 1];
                b1 = b1 * g + 12 * c * h; b0 = b0 * g + 12 * h; ga *= g;
                V = V * g + 12 * sip * c * h;
                P *= 1 + Math.max(o.inflMean + infl[ib + k - 1], -0.5);
                if (fan) { fan[p * W + k] = V; fanReal[p * W + k] = V / P; }
            }
            PY[p] = P;
            reqReal[p] = need[p] / P;
            proj[p] = V;
            projReal[p] = V / P;
            if (V >= need[p]) ok++;
            var gap = need[p] - S0 * ga;
            sipNeed[p] = gap <= 0 ? 0 : (b1 > 0 ? gap / b1 : Infinity);
            sipFlat[p] = gap <= 0 ? 0 : (b0 > 0 ? gap / b0 : Infinity);
            lumpNeed[p] = Math.max(0, (need[p] - sip * b1) / ga - S0);
        }
        var res = {
            Y: Y, T: o.T, nSims: NS, success: ok / NS,
            reqNom: sorted(need), reqReal: sortNum(reqReal), proj: sortNum(proj), projReal: sortNum(projReal),
            sipNeed: sortNum(sipNeed), sipFlat: sortNum(sipFlat), lumpNeed: sortNum(lumpNeed), priceY: sortNum(PY)
        };
        if (fan) {
            res.fan = []; res.fanReal = [];
            for (k = 0; k <= Y; k++) {
                res.fan.push(columnPercentiles(fan, NS, W, k));
                res.fanReal.push(columnPercentiles(fanReal, NS, W, k));
            }
        }
        return res;
    }

    // ---------------------------------------------------------------- helpers for the pages
    function assetsFrom(cma) {   // cma: [[ret%, vol%], ...] or null -> ASSETS as fractions
        return ASSETS.map(function (a, i) {
            var c = cma && cma[i];
            return { ret: (c ? num(c[0], a.ret) : a.ret) / 100, vol: (c ? num(c[1], a.vol) : a.vol) / 100, eq: !!a.eq };
        });
    }
    function corrFrom(corr) { return corr || CORR; }
    function preset(key) { for (var i = 0; i < PRESETS.length; i++) if (PRESETS[i].key === key) return PRESETS[i]; return null; }

    var api = {
        ASSETS: ASSETS, CORR: CORR, PRESETS: PRESETS, LIMITS: LIMITS, FAT: FAT,
        lnParams: lnParams, corrFactor: corrFactor, portfolioStats: portfolioStats, normCdf: normCdf,
        portfolioReturns: portfolioReturns, inflationDevs: inflationDevs,
        retirement: retirement, steady: steady, lifecycle: lifecycle,
        quantile: quantile, cdf: cdf, assetsFrom: assetsFrom, corrFrom: corrFrom, preset: preset,
        clearCache: function () { cache = {}; cacheOrder = []; }
    };
    root.RetireEngine = api;
    if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(this);
