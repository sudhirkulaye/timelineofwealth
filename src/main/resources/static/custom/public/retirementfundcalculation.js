/*
 * Retirement fund calculator (/public/retirementfundcalculation): the fund needed on the day of retirement, as a range
 * across thousands of simulated futures for markets and inflation, and whether savings are on track to reach it.
 * Inputs live in the URL hash so a plan can be shared.
 */
(function () {
    'use strict';
    var E = window.RetireEngine, U = window.RetireUI, $ = U.$;
    if (!E || !U) return;

    var CONFS = [50, 75, 90, 95, 99], TABLE_CONFS = [50, 75, 80, 85, 90, 95, 99];
    var DEF = {
        age: 35, ret: 60, plan: 90, spend: 12e5, sper: 'm', infl: 6, isd: 1.5, iphi: 0.5, health: 0, hx: 4,
        inc: 0, iper: 'm', incage: 60, increal: 1, lumps: [],
        mm: 'mix', w: E.preset('bal').w.slice(), dret: 8.5, dvol: 10, cma: null, corr: null,
        savings: 20e5, sip: 3e4, stepup: 10, pmix: 'gro', pret: 11, pvol: 14,
        drag: 0.75, timing: 'start', tails: 'normal', sims: 5000, seed: 1, band: 10, conf: 90
    };
    var SPEC = {
        age: 'n', ret: 'n', plan: 'n', spend: 'n', sper: 's', infl: 'n', isd: 'n', iphi: 'n', health: 'n', hx: 'n',
        inc: 'n', iper: 's', incage: 'n', increal: 'n', lumps: 'l', mm: 's', w: 'a', dret: 'n', dvol: 'n', cma: 'm', corr: 'm',
        savings: 'n', sip: 'n', stepup: 'n', pmix: 's', pret: 'n', pvol: 'n',
        drag: 'n', timing: 's', tails: 's', sims: 'n', seed: 'n', band: 'n', conf: 'n'
    };
    var S = JSON.parse(JSON.stringify(DEF)), fromHash = U.readHash(SPEC);
    Object.keys(fromHash).forEach(function (k) { S[k] = fromHash[k]; });
    sanitize();

    function sanitize() {
        var n = E.ASSETS.length;
        if (!(S.w instanceof Array) || S.w.length !== n) S.w = DEF.w.slice();
        if (S.cma && (S.cma.length !== n || S.cma.some(function (r) { return r.length !== 2; }))) S.cma = null;
        if (S.corr && (S.corr.length !== n || S.corr.some(function (r) { return r.length !== n; }))) S.corr = null;
        if ([1000, 2000, 5000, 10000].indexOf(S.sims) < 0) S.sims = DEF.sims;
        if (['start', 'mid', 'end'].indexOf(S.timing) < 0) S.timing = DEF.timing;
        if (['normal', 'fat'].indexOf(S.tails) < 0) S.tails = DEF.tails;
        if (['mix', 'direct'].indexOf(S.mm) < 0) S.mm = DEF.mm;
        if (['m', 'y'].indexOf(S.sper) < 0) S.sper = 'm';
        if (['m', 'y'].indexOf(S.iper) < 0) S.iper = 'm';
        if ([5, 10].indexOf(S.band) < 0) S.band = 10;
        if (CONFS.indexOf(S.conf) < 0) S.conf = 90;
        if (S.pmix !== 'own' && !E.preset(S.pmix)) S.pmix = DEF.pmix;
        S.seed = Math.max(1, Math.round(S.seed) || 1);
        S.lumps = (S.lumps || []).slice(0, 5);
    }

    // ---------------------------------------------------------------- inputs
    function g(k) { return function () { return S[k]; }; }
    function s(k) { return function (v) { S[k] = v; changed(); }; }
    var perSpend = function () { return S.sper === 'm' ? 12 : 1; }, perInc = function () { return S.iper === 'm' ? 12 : 1; };
    var B = {};
    B.age = U.bindNum($('fc-age'), g('age'), s('age'), { min: 18, max: 80, int: true });
    B.ret = U.bindNum($('fc-ret'), g('ret'), s('ret'), { min: 30, max: 85, int: true });
    B.plan = U.bindNum($('fc-plan'), g('plan'), s('plan'), { min: 40, max: 110, int: true });
    B.spend = U.bindAmount($('fc-spend'), $('fc-spend-echo'), g('spend'), s('spend'), { min: 0, max: 1e10, scale: perSpend });
    B.infl = U.bindNum($('fc-infl'), g('infl'), s('infl'), { min: 0, max: 15 });
    B.isd = U.bindNum($('fc-isd'), g('isd'), s('isd'), { min: 0, max: 6 });
    B.iphi = U.bindNum($('fc-iphi'), g('iphi'), s('iphi'), { min: 0, max: 0.9 });
    B.health = U.bindAmount($('fc-health'), $('fc-health-echo'), g('health'), s('health'), { min: 0, max: 1e10 });
    B.hx = U.bindNum($('fc-hx'), g('hx'), s('hx'), { min: 0, max: 10 });
    B.inc = U.bindAmount($('fc-inc'), $('fc-inc-echo'), g('inc'), s('inc'), { min: 0, max: 1e10, scale: perInc });
    B.incage = U.bindNum($('fc-incage'), g('incage'), s('incage'), { min: 30, max: 110, int: true });
    B.increal = U.bindCheck($('fc-increal'), g('increal'), s('increal'));
    B.savings = U.bindAmount($('fc-savings'), $('fc-savings-echo'), g('savings'), s('savings'), { min: 0, max: 1e11 });
    B.sip = U.bindAmount($('fc-sip'), $('fc-sip-echo'), g('sip'), s('sip'), { min: 0, max: 1e9 });
    B.stepup = U.bindNum($('fc-stepup'), g('stepup'), s('stepup'), { min: 0, max: 30 });
    B.pret = U.bindNum($('fc-pret'), g('pret'), function (v) { S.pret = v; paintPre(); changed(); }, { min: 0, max: 25 });
    B.pvol = U.bindNum($('fc-pvol'), g('pvol'), function (v) { S.pvol = v; paintPre(); changed(); }, { min: 0, max: 60 });
    B.timing = U.bindSelect($('fc-timing'), g('timing'), s('timing'));
    B.tails = U.bindSeg($('fc-tails'), g('tails'), s('tails'));
    B.drag = U.bindNum($('fc-drag'), g('drag'), function (v) { S.drag = v; paintPre(); changed(); }, { min: 0, max: 5 });
    B.sims = U.bindSelect($('fc-sims'), g('sims'), function (v) { S.sims = +v; changed(); });
    B.seed = U.bindNum($('fc-seed'), g('seed'), s('seed'), { min: 1, max: 999999, int: true });
    B.band = U.bindSeg($('fc-band'), g('band'), function (v) { S.band = +v; drawCharts(); U.writeHash(S, DEF, SPEC); });
    U.bindSeg($('fc-sper'), g('sper'), function (v) { S.sper = v; B.spend.refresh(); U.writeHash(S, DEF, SPEC); });
    U.bindSeg($('fc-iper'), g('iper'), function (v) { S.iper = v; B.inc.refresh(); U.writeHash(S, DEF, SPEC); });
    $('fc-redraw').addEventListener('click', function () { S.seed = 1 + Math.floor(Math.random() * 999998); B.seed.refresh(); changed(); });
    $('rt-share').addEventListener('click', function () { U.copyLink(this); });

    // the mix held until retirement: a ready-made mix, or a return of the user's own
    var pm = $('fc-pmix');
    pm.innerHTML = E.PRESETS.map(function (p) {
        return '<option value="' + p.key + '">' + U.esc(p.name) + ' (' + Math.round(U.equityShare(p.w) * 100) + '% in shares)</option>';
    }).join('') + '<option value="own">Enter return yourself</option>';
    B.pmix = U.bindSelect(pm, g('pmix'), function (v) { S.pmix = v; paintPre(); changed(); });
    function preInputs(key) {
        key = key || S.pmix;
        if (key === 'own') return { assets: [{ ret: S.pret / 100, vol: S.pvol / 100 }], weights: [1], corr: [[1]] };
        return { assets: E.assetsFrom(S.cma), weights: E.preset(key).w, corr: E.corrFrom(S.corr) };
    }
    function preStats(key) { var m = preInputs(key); return E.portfolioStats(m.assets, m.weights, m.corr, (S.drag || 0) / 100); }
    function preName(key) {
        key = key || S.pmix;
        return key === 'own' ? 'your own return of ' + U.pct(S.pret / 100) : 'a ' + E.preset(key).name + ' mix';
    }
    function paintPre() {
        $('fc-pown').hidden = S.pmix !== 'own';
        var st = preStats();
        $('fc-pstats').textContent = 'Expected return ' + U.pct(st.cagr) + ' a year after fees and taxes · ups and downs ±' + U.pct(st.vol, 0) +
            ' · a bad year (1 in 20) ' + U.signed(st.bad, 0) + '.';
    }

    var alloc = U.allocation($('fc-alloc'), { state: S, prefix: '', onChange: changed, inflation: function () { return S.infl; } });
    U.assumptions($('fc-cma'), { state: S, onChange: function () { alloc.refresh(); paintPre(); changed(); } });
    U.modeSwitch($('rt'), $('rt-mode'), function () { setTimeout(U.resizeAll, 0); });
    U.layout($('rt'), $('rt-out'), $('rt-sticky'));
    U.tips($('rt'));
    paintPre();

    // one-off expenses in retirement
    function drawLumps() {
        var box = $('fc-lumps'), early = S.lumps.some(function (l) { return l.age < S.ret; });
        box.innerHTML = S.lumps.map(function (l, i) {
            return '<div class="rt-lump" data-i="' + i + '">' +
                '<div class="rt-box"><input type="number" min="18" max="110" step="1" value="' + l.age + '" data-f="age" aria-label="Age" /><span class="u">age</span></div>' +
                '<div class="rt-box rt-rupee"><span class="p">₹</span><input type="text" inputmode="decimal" value="' + U.money(l.amt, true) + '" data-f="amt" aria-label="Amount at today\'s prices" /></div>' +
                '<button type="button" class="rt-x" aria-label="Remove this expense">✕</button></div>';
        }).join('') + (early ? '<p class="rt-h rt-warn">Expenses before age ' + S.ret + ' are not counted: this page plans for the years after you retire.</p>' : '');
        $('fc-lump-add').hidden = S.lumps.length >= 5;
    }
    $('fc-lumps').addEventListener('input', function (e) {
        var row = e.target.closest('.rt-lump'); if (!row) return;
        var i = +row.getAttribute('data-i'), f = e.target.getAttribute('data-f');
        var v = f === 'amt' ? U.parseAmount(e.target.value) : parseFloat(e.target.value);
        var ok = !isNaN(v) && (f === 'amt' ? v >= 0 : v >= 18 && v <= 110);
        e.target.classList.toggle('bad', !ok);
        if (!ok) return;
        S.lumps[i][f] = f === 'age' ? Math.round(v) : v;
        changed();
    });
    $('fc-lumps').addEventListener('focusout', function (e) { if (e.target.getAttribute('data-f')) drawLumps(); });
    $('fc-lumps').addEventListener('click', function (e) {
        var b = e.target.closest('.rt-x'); if (!b) return;
        S.lumps.splice(+b.closest('.rt-lump').getAttribute('data-i'), 1);
        drawLumps(); changed();
    });
    $('fc-lump-add').addEventListener('click', function () {
        S.lumps.push({ age: Math.min(S.ret + 5, S.plan - 1), amt: 1e6 });
        drawLumps(); changed();
        var rows = $('fc-lumps').querySelectorAll('.rt-lump');
        if (rows.length) rows[rows.length - 1].querySelector('input').focus();
    });
    drawLumps();

    // ---------------------------------------------------------------- running the simulation
    var runId = 0, last = null, wi = null;
    var schedule = U.debounce(run, 250);
    function changed() { alloc.refresh(); schedule(); }

    function validate() {
        var L = E.LIMITS;
        if (S.ret <= S.age) return 'Retire at age must be above your age. Already retired? <a href="/public/retirementfundlasting">How long will my money last?</a> works it out from what you have today.';
        if (S.plan <= S.ret) return 'Plan until age must be above your retirement age.';
        if (S.ret - S.age > L.saveYears) return 'The tool covers up to ' + L.saveYears + ' years until retirement.';
        if (S.plan - S.ret > L.retireYears) return 'The tool covers up to ' + L.retireYears + ' years of retirement. Raise the retirement age or lower the plan age.';
        if (S.plan - S.age > L.inflYears) return 'The tool covers up to ' + L.inflYears + ' years from today. Lower the plan age.';
        if (S.mm === 'mix' && S.w.reduce(function (a, b) { return a + b; }, 0) <= 0) return 'Give at least one investment a share above 0%.';
        return '';
    }
    function retPost(weights, tails) {
        var m = U.mixInputs(S, '', weights);
        return E.portfolioReturns({ assets: m.assets, weights: m.weights, corr: m.corr, drag: S.drag / 100, tails: tails || S.tails,
            nSims: S.sims, years: E.LIMITS.retireYears, seed: S.seed, id: 1 });
    }
    function retPre(key, tails) {
        var m = preInputs(key);
        return E.portfolioReturns({ assets: m.assets, weights: m.weights, corr: m.corr, drag: S.drag / 100, tails: tails || S.tails,
            nSims: S.sims, years: E.LIMITS.saveYears, seed: S.seed, id: 2 });
    }
    function inflation() { return E.inflationDevs({ sd: S.isd / 100, phi: S.iphi, nSims: S.sims, years: E.LIMITS.inflYears, seed: S.seed }); }
    /** engine inputs; x overrides ret, plan, spend or infl (what-if rows) */
    function planObj(x, full) {
        x = x || {};
        var ret = x.ret != null ? x.ret : S.ret, plan = x.plan != null ? x.plan : S.plan, T = plan - ret;
        return {
            nSims: S.sims, N: T, T: T, Y: ret - S.age,
            spend: x.spend != null ? x.spend : S.spend, health: S.health, healthExtra: S.hx / 100,
            income: S.inc, incomeReal: !!S.increal, incomeStart: Math.max(1, S.incage - ret + 1),
            lumps: S.lumps.filter(function (l) { return l.age >= ret && l.amt > 0; }).map(function (l) { return { t: l.age - ret + 1, amount: l.amt }; }),
            timing: S.timing, rule: 'fixed', inflMean: (x.infl != null ? x.infl : S.infl) / 100,
            savings: S.savings, sip: S.sip, stepUp: S.stepup / 100, full: !!full
        };
    }
    function lifecycleOf(x, full) {
        x = x || {};
        return E.lifecycle(planObj(x, full), retPost(x.w, x.tails), E.LIMITS.retireYears, retPre(x.pmix, x.tails), E.LIMITS.saveYears,
            inflation(), E.LIMITS.inflYears);
    }
    /** savings with steady returns at rate r, in today's money (inflation steady too) */
    function steadySavings(r, Y) {
        var V = S.savings, P = 1, out = [S.savings], up = S.stepup / 100, k;
        for (k = 1; k <= Y; k++) {
            V = V * (1 + r) + 12 * S.sip * Math.pow(1 + up, k - 1) * Math.sqrt(1 + r);
            P *= 1 + S.infl / 100;
            out.push(V / P);
        }
        return out;
    }

    function run() {
        U.writeHash(S, DEF, SPEC);
        var msg = validate();
        $('fc-err').hidden = !msg;
        $('fc-err').querySelector('p').innerHTML = msg;
        $('fc-results').hidden = !!msg;
        if (msg) { $('rt-sticky-t').textContent = $('fc-err').querySelector('p').textContent; return; }
        var my = ++runId;
        $('rt-out').classList.add('rt-busy');
        setTimeout(function () {
            if (my !== runId) return;
            var o = planObj({}, true), res = lifecycleOf({}, true), post = U.statsOf(S, ''), pre = preStats();
            var gY = Math.pow(1 + S.infl / 100, o.Y);
            var sd = E.steady({
                nSims: 1, N: o.T, T: o.T, off: o.Y, corpus: 0, spend: o.spend, health: o.health, healthExtra: o.healthExtra,
                income: o.income, incomeReal: o.incomeReal, incomeStart: o.incomeStart, lumps: o.lumps, timing: o.timing,
                rule: 'fixed', inflMean: o.inflMean
            }, post.cagr);
            last = { o: o, res: res, post: post, pre: pre, gY: gY, steadyReq: sd.req / gY, steadyPath: steadySavings(pre.cagr, o.Y) };
            renderAll();
            $('rt-out').classList.remove('rt-busy');
            whatIf(my);
        }, 15);
    }
    function renderAll() {
        renderHero();
        renderTrack();
        drawCharts();
        renderRules();
        renderConfTable();
        renderYears();
        crossLink();
    }
    function setConf(x) {
        if (x === S.conf || CONFS.indexOf(x) < 0) return;
        S.conf = x;
        U.writeHash(S, DEF, SPEC);
        if (!last) return;
        renderAll();
        drawWhatIf();
    }

    // ---------------------------------------------------------------- results
    function q(a, p) { return E.quantile(a, p); }
    function need(res, c) { return q(res.reqReal, c); }
    function perMonth(v) { return U.perText(v, S.sper); }
    function yearAt() { return new Date().getFullYear() + (S.ret - S.age); }
    var CONF_WORDS = { 50: 'enough in half of all futures', 75: 'enough in 3 futures out of 4', 80: 'enough in 4 futures out of 5',
        85: 'enough in 17 futures out of 20', 90: 'enough in 9 futures out of 10', 95: 'enough in 19 futures out of 20', 99: 'enough in 99 futures out of 100' };
    var RUNG_NOTE = { 50: 'the typical future', 75: '3 futures in 4', 90: '9 in 10: a common target', 95: '19 futures in 20', 99: '99 futures in 100' };
    function confWords(x) { return CONF_WORDS[x] || ''; }

    function renderHero() {
        var r = last.res, c = S.conf / 100, nd = need(r, c), mid = need(r, 0.5), yr = yearAt();
        $('fc-hero-k').textContent = 'The fund you need at ' + S.ret + ", in today's money";
        $('fc-big').innerHTML = U.esc(U.inr(nd)) + ' <small>for a ' + S.conf + '% chance</small>';
        // health costs on the day you retire, in today's money (they rise faster than prices)
        var hl = S.health * Math.pow((1 + S.infl / 100 + S.hx / 100) / (1 + S.infl / 100), r.Y);
        // income that covers all the spending usually means an amount went into the wrong box: say so up front
        U.incomeAlert($('fc-alert'), { inc: S.incage <= S.ret ? S.inc : 0, incPer: S.iper, spend: S.spend, spendPer: S.sper, health: hl, real: S.increal });
        var incTxt = S.inc > 0 ? ', with your income of <b>' + U.esc(U.perText(S.inc, S.iper)) + '</b>' + (S.incage > S.ret ? ' from age ' + S.incage : '') + ' paying part of it' : '';
        var lede;
        if (nd <= 0) {
            lede = S.inc > 0 ? 'Your income of <b>' + U.esc(U.perText(S.inc, S.iper)) + '</b> covers your spending of <b>' + U.esc(perMonth(S.spend)) +
                '</b>, so you need no fund for it in ' + confWords(S.conf).replace('enough in ', '') + '.' : 'With no spending entered, there is nothing for a fund to pay for.';
        } else {
            lede = 'To spend <b>' + U.esc(perMonth(S.spend)) + '</b> at today\'s prices from ' + S.ret + ' to ' + S.plan + ', rising with inflation' + incTxt + ', you need about <b>' +
                U.esc(U.inr(nd)) + "</b> in today's money on the day you retire: " + confWords(S.conf) + '. That is about <b>' + U.esc(U.inr(nd * last.gY)) +
                '</b> in the rupees of ' + yr + (S.spend > 0 ? ', or <b>' + Math.round(nd / S.spend) + ' times</b> a year\'s spending.' : '.');
            if (S.conf !== 50) lede += ' In a typical future, <b>' + U.esc(U.inr(mid)) + '</b> would be enough.';
        }
        $('fc-lede').innerHTML = lede;

        var rungs = CONFS.map(function (x) { return { x: x, v: need(r, x / 100) }; }), top = rungs[rungs.length - 1].v || 1;
        $('fc-ladder').innerHTML = rungs.map(function (g) {
            var on = g.x === S.conf;
            return '<button type="button" class="rt-rung' + (on ? ' on' : '') + '" data-c="' + g.x + '" aria-pressed="' + on + '">' +
                '<span class="lb"><b>' + g.x + '% sure</b><small>' + U.esc(RUNG_NOTE[g.x]) + '</small></span>' +
                '<span class="tr"><span class="bar" style="width:' + Math.max(1, g.v / top * 100).toFixed(1) + '%"></span></span>' +
                '<span class="v">' + U.esc(U.inr(g.v)) + '<small>' + U.esc(U.inr(g.v * last.gY)) + ' in ' + yr + '</small></span></button>';
        }).join('');

        var net1 = S.spend + hl - (S.incage <= S.ret ? S.inc : 0);
        $('fc-tiles').innerHTML =
            U.tile('Typical future', U.inr(mid), "half of all futures need less (today's money)") +
            U.tile('In future rupees', U.inr(nd * last.gY), 'the same fund in ' + yr + ', at ' + S.infl + '% inflation') +
            U.tile("Times a year's spending", S.spend > 0 ? (nd / S.spend).toFixed(1) + '×' : '–', 'a common rule of thumb says 25×');
        $('fc-stat').textContent = 'Fund needed in today\'s money: 5th percentile ' + U.inr(need(r, 0.05)) + ', 25th ' + U.inr(need(r, 0.25)) +
            ', median ' + U.inr(mid) + ', 75th ' + U.inr(need(r, 0.75)) + ', 95th ' + U.inr(need(r, 0.95)) + '. First-year withdrawal from the ' +
            S.conf + '% fund: ' + (nd > 0 ? U.pct(Math.max(net1, 0) / nd) : '–') + '. Returns after retirement ' + U.pct(last.post.cagr) + ' a year (±' +
            U.pct(last.post.vol, 0) + '), before ' + U.pct(last.pre.cagr) + ' (±' + U.pct(last.pre.vol, 0) + '), after fees and taxes. ' +
            S.sims.toLocaleString('en-IN') + ' futures, seed ' + S.seed + '.';
    }
    $('fc-ladder').addEventListener('click', function (e) {
        var b = e.target.closest('.rt-rung'); if (b) setConf(+b.getAttribute('data-c'));
    });

    function verdictOf(ok, c) {
        if (ok >= c) return { cls: 'good', icon: 'fa-check-circle', word: 'On track' };
        if (ok >= c - 0.15) return { cls: 'warn', icon: 'fa-exclamation-circle', word: 'Nearly there' };
        return { cls: 'bad', icon: 'fa-times-circle', word: 'Off track' };
    }
    function renderTrack() {
        var r = last.res, c = S.conf / 100, ok = r.success, v = verdictOf(ok, c), nd = need(r, c);
        var el = $('fc-verdict');
        el.className = 'rt-verdict ' + v.cls;
        el.innerHTML = '<i class="fa ' + v.icon + '" aria-hidden="true"></i> ' + v.word + ': ' + U.chance(ok) + ' chance (target ' + S.conf + '%)';

        var lo = S.band === 5 ? 0.05 : 0.1, hi = 1 - lo, inN = S.band === 5 ? '9 futures out of 10' : '8 futures out of 10';
        var pm = q(r.projReal, 0.5), step = S.stepup > 0 ? ' (rising ' + S.stepup + '% a year)' : '';
        var lede;
        if (S.savings <= 0 && S.sip <= 0) {
            lede = 'You have not entered any savings or SIP yet. Enter them in step ' + (document.getElementById('rt').getAttribute('data-mode') === 'pro' ? 5 : 4) +
                ' to see how close you are; below is what it takes to get there from zero.';
        } else {
            var parts = [];
            if (S.savings > 0) parts.push('<b>' + U.esc(U.inr(S.savings)) + '</b> of savings');
            if (S.sip > 0) parts.push('<b>' + U.esc(U.inr(S.sip)) + ' a month</b>' + step);
            lede = 'Your ' + parts.join(' plus ') + ', invested in ' + U.esc(preName()) + ', will typically grow to <b>' + U.esc(U.inr(pm)) +
                "</b> in today's money by " + S.ret + ' (' + U.esc(U.inr(q(r.proj, 0.5))) + ' in ' + yearAt() + ' rupees). In ' + inN + ' it ends up between <b>' +
                U.esc(U.inr(q(r.projReal, lo))) + '</b> and <b>' + U.esc(U.inr(q(r.projReal, hi))) + '</b>.';
        }
        $('fc-tlede').innerHTML = lede;

        var sipN = q(r.sipNeed, c), sipF = q(r.sipFlat, c), lump = q(r.lumpNeed, c), fix;
        if (nd <= 0) fix = '<i class="fa fa-check" aria-hidden="true"></i> Your income covers your spending, so there is no fund to save for at this level.';
        else if (ok >= c) {
            fix = '<i class="fa fa-check" aria-hidden="true"></i> You are on track for a ' + S.conf + '% chance.' +
                (sipN < S.sip ? ' A SIP of <b>' + U.esc(U.inr(sipN)) + ' a month</b>' + step + ' would already be enough.' : '');
        } else {
            fix = 'For a ' + S.conf + '% chance, ' + (S.sip > 0 ? 'raise your SIP to' : 'start a SIP of') + ' <b>' + U.esc(U.inr(sipN)) + ' a month</b>' + step +
                (S.stepup > 0 ? ', or <b>' + U.esc(U.inr(sipF)) + '</b> a month with no step-ups' : '') +
                ', or invest <b>' + U.esc(U.inr(lump)) + '</b> more today' + (S.sip > 0 ? ' on top of your SIP' : '') + '. Retiring later also helps: see the table below.';
        }
        $('fc-fix').innerHTML = fix;
        $('fc-ttiles').innerHTML =
            U.tile('Chance you get there', U.chance(ok), 'futures where your savings cover what that future needs') +
            U.tile('Typical at ' + S.ret, U.inr(pm), "your savings, in today's money") +
            U.tile('SIP for ' + S.conf + '%', U.inr(sipN), 'a month' + (S.stepup > 0 ? ', rising ' + S.stepup + '% a year' : '')) +
            U.tile('Or add today', U.inr(lump), 'a lump sum, with your current SIP');
        $('rt-sticky-t').innerHTML = 'Need <b>' + U.esc(U.inr(nd)) + '</b> in today\'s money (' + S.conf + '%) · <b>' + U.chance(ok) + '</b> chance you get there';
    }

    var c1 = null, c2 = null;
    function drawCharts() {
        if (!last) return;
        var r = last.res, c = S.conf / 100, nd = need(r, c), i;
        // chance of lasting against the fund at retirement (today's money): the share of futures whose need it covers
        var lo = need(r, 0.005), hi = need(r, 0.995), x0 = Math.max(0, lo * 0.8), x1 = Math.max(hi * 1.1, x0 + Math.max(S.spend, 1e5)), pts = [];
        for (i = 0; i <= 80; i++) {
            var xv = x0 + (x1 - x0) * i / 80;
            pts.push([xv, Math.round(E.cdf(r.reqReal, xv) * 1000) / 10]);
        }
        var cfg1 = {
            pts: pts, xName: 'Fund at ' + S.ret + " (today's money)", label: 'chance the money lasts to ' + S.plan,
            fmt: function (v) { return U.inr(v); },
            target: nd > 0 ? { x: nd, y: Math.round(E.cdf(r.reqReal, nd) * 1000) / 10, label: S.conf + '%: ' + U.inr(nd) } : null
        };
        if (!c1) c1 = U.chart($('fc-c1'), U.sCurveOption(cfg1)); else c1.set(U.sCurveOption(cfg1));
        $('fc-c1sub').textContent = 'Chance the money lasts to ' + S.plan + ', by the fund you have at ' + S.ret + " (in today's money).";

        // savings until retirement, in today's money, against the fund needed
        var ages = [];
        for (i = 0; i <= r.Y; i++) ages.push(String(S.age + i));
        var lk = S.band === 5 ? 'p5' : 'p10', hk = S.band === 5 ? 'p95' : 'p90';
        var col = function (k) { return r.fanReal.map(function (x) { return x[k]; }); };
        var outerName = S.band === 5 ? '9 in 10 futures (5th–95th percentile)' : '8 in 10 futures (10th–90th percentile)';
        var cfg2 = {
            x: ages, xName: 'Age', yMin: 0, yMax: function (v) { return Math.max(v.max, nd * 1.08); },
            yFmt: function (v) { return U.inr(v); }, fmt: U.inr,
            outer: { lo: col(lk), hi: col(hk), hiLabel: 'Good markets (' + hk.slice(1) + 'th)', loLabel: 'Bad markets (' + lk.slice(1) + 'th)' },
            inner: { lo: col('p25'), hi: col('p75'), hiLabel: '75th percentile', loLabel: '25th percentile' },
            mid: { data: col('p50'), label: 'Typical (median)' },
            steady: { data: last.steadyPath, label: 'Steady returns' },
            target: nd > 0 ? { value: nd, label: 'Needed for ' + S.conf + '%: ' + U.inr(nd) } : null,
            tipTitle: function (k) { return 'Age ' + ages[k] + (k ? ' · end of year ' + k : ' · today'); }
        };
        if (!c2) c2 = U.chart($('fc-c2'), U.fanOption(cfg2)); else c2.set(U.fanOption(cfg2));
        $('fc-c2leg').innerHTML = '<span><i class="ln"></i>Typical (median)</span><span><i class="b1"></i>Middle half of futures</span>' +
            '<span><i class="b2"></i>' + U.esc(outerName) + '</span><span><i class="dash"></i>Steady returns at ' + U.pct(last.pre.cagr) + ' a year</span>' +
            (nd > 0 ? '<span><i class="tg"></i>Fund needed for ' + S.conf + '%</span>' : '');
        $('fc-c2note').textContent = 'Where the shading is above the line, those futures have enough. The fund needed also varies from future to future; ' +
            'the chance you get there compares the two future by future.';
    }

    function renderRules() {
        var r = last.res, c = S.conf / 100, nd = need(r, c), post = last.post, ii = S.infl / 100;
        var hl = S.health * Math.pow((1 + ii + S.hx / 100) / (1 + ii), r.Y);
        var net = Math.max(0, S.spend + hl - (S.incage <= S.ret ? S.inc : 0));
        var perp = post.cagr > ii ? net / (post.cagr - ii) : Infinity;
        var rows = [
            { m: 'This tool, ' + S.conf + '% sure', v: nd, note: confWords(S.conf) + ', allowing for ups and downs in markets and inflation', base: true },
            { m: 'This tool, typical future', v: need(r, 0.5), note: 'half of all futures need more' },
            { m: 'Steady returns', v: last.steadyReq, note: 'lasts exactly to ' + S.plan + ' if the fund earned ' + U.pct(post.cagr) + ' every year and prices rose ' + S.infl + '% every year' },
            { m: 'Money that lasts for ever', v: perp, note: 'first-year spending ÷ (return − inflation), the formula this page used before: it never touches the capital' },
            { m: '25 times spending', v: 25 * net, note: 'the "4% rule", from US data for 30-year retirements' }
        ];
        $('fc-rules').innerHTML = '<thead><tr><th>Method</th><th class="tw-num">Fund, today\'s ₹</th><th class="tw-num">Compared with ' + S.conf + '%</th><th>How it is worked out</th></tr></thead><tbody>' +
            rows.map(function (x) {
                var val = isFinite(x.v) ? U.inr(x.v) : 'not possible', d = isFinite(x.v) && nd > 0 ? x.v / nd - 1 : NaN;
                var dTxt = x.base ? '–' : (isFinite(d) ? (d > 0 ? '+' : (d < 0 ? '−' : '')) + Math.round(Math.abs(d) * 100) + '%' : '–');
                var note = isFinite(x.v) ? x.note : 'returns after fees (' + U.pct(post.cagr) + ') do not beat inflation (' + S.infl + '%), so no fund lasts for ever';
                return '<tr' + (x.base ? ' class="base"' : '') + '><td>' + U.esc(x.m) + '</td><td class="tw-num">' + U.esc(val) + '</td><td class="tw-num">' + dTxt +
                    '</td><td class="tw-muted">' + U.esc(note) + '</td></tr>';
            }).join('') + '</tbody>';
    }

    function renderConfTable() {
        var r = last.res, yr = yearAt();
        $('fc-ctable').innerHTML = '<thead><tr><th>Certainty</th><th class="tw-num">Fund needed, today\'s ₹</th><th class="tw-num">In ' + yr + ' rupees</th>' +
            '<th class="tw-num">× a year\'s spending</th><th class="tw-num">SIP' + (S.stepup > 0 ? ', rising ' + S.stepup + '%' : '') + '</th>' +
            (S.stepup > 0 ? '<th class="tw-num">SIP, same every year</th>' : '') + '<th class="tw-num">Or add today</th></tr></thead><tbody>' +
            TABLE_CONFS.map(function (x) {
                var c = x / 100, nd = need(r, c);
                return '<tr' + (x === S.conf ? ' class="base"' : '') + '><td>' + x + '% <span class="tw-muted">' + U.esc(confWords(x).replace('enough in ', '')) + '</span></td>' +
                    '<td class="tw-num">' + U.inr(nd) + '</td><td class="tw-num">' + U.inr(nd * last.gY) + '</td>' +
                    '<td class="tw-num">' + (S.spend > 0 ? (nd / S.spend).toFixed(1) + '×' : '–') + '</td><td class="tw-num">' + U.inr(q(r.sipNeed, c)) + '</td>' +
                    (S.stepup > 0 ? '<td class="tw-num">' + U.inr(q(r.sipFlat, c)) + '</td>' : '') + '<td class="tw-num">' + U.inr(q(r.lumpNeed, c)) + '</td></tr>';
            }).join('') + '</tbody>';
    }

    function renderYears() {
        var r = last.res, rows = [], k, up = S.stepup / 100;
        var head = '<thead><tr><th>Age</th><th>Year</th><th>SIP a month</th><th>Savings, bad (10th)</th><th>Savings, typical</th><th>Savings, good (90th)</th>' +
            '<th>Typical, today\'s ₹</th></tr></thead>';
        rows.push('<tr><td>' + S.age + '</td><td>Now</td><td>–</td><td>' + U.inr(S.savings) + '</td><td>' + U.inr(S.savings) + '</td><td>' + U.inr(S.savings) +
            '</td><td>' + U.inr(S.savings) + '</td></tr>');
        for (k = 1; k <= r.Y; k++) {
            var f = r.fan[k];
            rows.push('<tr' + (k === r.Y ? ' class="plan"' : '') + '><td>' + (S.age + k) + '</td><td>' + k + '</td><td>' + U.inr(S.sip * Math.pow(1 + up, k - 1)) + '</td><td>' +
                U.inr(f.p10) + '</td><td>' + U.inr(f.p50) + '</td><td>' + U.inr(f.p90) + '</td><td>' + U.inr(r.fanReal[k].p50) + '</td></tr>');
        }
        $('fc-years').innerHTML = head + '<tbody>' + rows.join('') + '</tbody>';
    }
    $('fc-csv').addEventListener('click', function () {
        if (!last) return;
        var r = last.res, up = S.stepup / 100, k, out = [['Age', 'Year', 'SIP a month', 'Savings p5', 'Savings p10', 'Savings p25', 'Savings median',
            'Savings p75', 'Savings p90', 'Savings p95', "Savings median, today's money"]];
        out.push([S.age, 0, '', S.savings, S.savings, S.savings, S.savings, S.savings, S.savings, S.savings, S.savings]);
        for (k = 1; k <= r.Y; k++) {
            var f = r.fan[k];
            out.push([S.age + k, k, Math.round(S.sip * Math.pow(1 + up, k - 1)), Math.round(f.p5), Math.round(f.p10), Math.round(f.p25), Math.round(f.p50),
                Math.round(f.p75), Math.round(f.p90), Math.round(f.p95), Math.round(r.fanReal[k].p50)]);
        }
        U.csvDownload('retirement-savings-' + S.age + '-to-' + S.ret + '.csv', out);
    });

    // ---------------------------------------------------------------- what-if table
    function mixLabel(p) { return p.name + ' (' + Math.round(U.equityShare(p.w) * 100) + '% in shares)'; }
    function buildRows() {
        var rows = [], cur = U.presetOf(S.w), L = E.LIMITS, i1 = Math.round((S.infl - 1) * 100) / 100, i2 = Math.round((S.infl + 1) * 100) / 100;
        rows.push({ g: 'When you retire' });
        if (S.ret + 2 < S.plan && S.ret + 2 - S.age <= L.saveYears) rows.push({ label: 'Retire 2 years later, at ' + (S.ret + 2), x: { ret: S.ret + 2 } });
        if (S.ret - 2 > S.age && S.plan - S.ret + 2 <= L.retireYears) rows.push({ label: 'Retire 2 years earlier, at ' + (S.ret - 2), x: { ret: S.ret - 2 } });
        rows.push({ g: 'Spending' }, { label: 'Spend 10% less (' + perMonth(S.spend * 0.9) + ')', x: { spend: S.spend * 0.9 } },
            { label: 'Spend 10% more (' + perMonth(S.spend * 1.1) + ')', x: { spend: S.spend * 1.1 } });
        rows.push({ g: 'Inflation' });
        if (S.infl >= 1) rows.push({ label: 'Inflation 1 point lower (' + i1 + '%)', x: { infl: i1 } });
        rows.push({ label: 'Inflation 1 point higher (' + i2 + '%)', x: { infl: i2 } });
        if (S.plan + 5 - S.ret <= L.retireYears && S.plan + 5 - S.age <= L.inflYears) rows.push({ g: 'Living longer' }, { label: 'Plan to age ' + (S.plan + 5), x: { plan: S.plan + 5 } });
        if (S.mm === 'mix') {
            rows.push({ g: 'Investing after you retire' });
            E.PRESETS.forEach(function (p) { if (p.key !== cur) rows.push({ label: mixLabel(p), x: { w: p.w } }); });
        }
        rows.push({ g: 'Investing until you retire' });
        E.PRESETS.forEach(function (p) { if (p.key !== S.pmix) rows.push({ label: mixLabel(p), x: { pmix: p.key } }); });
        rows.push({ g: 'Markets' }, S.tails === 'fat' ? { label: 'Normal markets', x: { tails: 'normal' } } : { label: 'Wilder markets (fat tails)', x: { tails: 'fat' } });
        return rows;
    }
    function wiCells(res, x, isBase) {
        var c = S.conf / 100, base = last.res, nd = need(res, c), nd0 = need(base, c), plan = x && x.plan ? x.plan : S.plan;
        var dN = nd0 > 0 ? nd / nd0 - 1 : 0, d = Math.round((res.success - base.success) * 100), nTxt = '', dTxt = '';
        if (!isBase) {
            nTxt = Math.round(dN * 100) ? '<span class="d ' + (dN < 0 ? 'tw-pos' : 'tw-neg') + '">' + (dN > 0 ? '+' : '−') + Math.round(Math.abs(dN) * 100) + '%</span>'
                : '<span class="d tw-muted">same</span>';
            dTxt = plan !== S.plan ? '<span class="d tw-muted">(to ' + plan + ')</span>' :
                (d ? '<span class="d ' + (d > 0 ? 'tw-pos' : 'tw-neg') + '">' + (d > 0 ? '+' : '−') + Math.abs(d) + ' pts</span>' : '<span class="d tw-muted">same</span>');
        }
        return '<td class="tw-num">' + U.esc(U.inr(nd)) + nTxt + '</td>' +
            '<td><span class="meter"><i style="width:' + Math.round(res.success * 100) + '%"></i></span><b>' + U.chance(res.success) + '</b>' + dTxt + '</td>' +
            '<td class="tw-num">' + U.esc(U.inr(q(res.sipNeed, c))) + '</td>';
    }
    function drawWhatIf() {
        if (!wi || !last) return;
        var head = '<thead><tr><th>Change</th><th class="tw-num">Fund needed (' + S.conf + '%)</th><th>Chance you get there</th><th class="tw-num">SIP for ' +
            S.conf + '%</th></tr></thead>';
        var html = ['<tr class="base"><td>Your plan as entered</td>' + wiCells(last.res, null, true) + '</tr>'];
        wi.rows.forEach(function (row, i) {
            if (row.g) { html.push('<tr class="grp"><td colspan="4">' + U.esc(row.g) + '</td></tr>'); return; }
            html.push('<tr data-w="' + i + '"><td>' + U.esc(row.label) + '</td>' +
                (wi.res[i] ? wiCells(wi.res[i], row.x) : '<td colspan="3" class="tw-muted">…</td>') + '</tr>');
        });
        $('fc-whatif').innerHTML = head + '<tbody>' + html.join('') + '</tbody>';
    }
    function whatIf(my) {
        wi = { rows: buildRows(), res: [] };
        drawWhatIf();
        var todo = wi.rows.map(function (row, i) { return row.g ? -1 : i; }).filter(function (i) { return i >= 0; }), k = 0, table = $('fc-whatif');
        (function next() {
            if (my !== runId || k >= todo.length) return;
            var i = todo[k++], row = wi.rows[i];
            wi.res[i] = lifecycleOf(row.x);
            var tr = table.querySelector('tr[data-w="' + i + '"]');
            if (tr) tr.innerHTML = '<td>' + U.esc(row.label) + '</td>' + wiCells(wi.res[i], row.x);
            setTimeout(next, 0);
        })();
    }

    // ---------------------------------------------------------------- link to "How long will my money last?", carrying the plan
    var LASTING_SPEC = {
        age: 'n', plan: 'n', corpus: 'n', spend: 'n', sper: 's', infl: 'n', isd: 'n', iphi: 'n', health: 'n', hx: 'n', inc: 'n', iper: 's', incage: 'n',
        increal: 'n', lumps: 'l', mm: 's', w: 'a', dret: 'n', dvol: 'n', cma: 'm', corr: 'm', drag: 'n', timing: 's', tails: 's', sims: 'n', seed: 'n', band: 'n'
    };
    var SHARED = ['isd', 'iphi', 'hx', 'inc', 'iper', 'incage', 'increal', 'lumps', 'mm', 'w', 'dret', 'dvol', 'cma', 'corr', 'drag', 'timing', 'tails', 'sims', 'seed', 'band'];
    function crossLink() {
        var o = { age: S.ret, plan: S.plan, spend: Math.round(S.spend), sper: S.sper, infl: S.infl };
        SHARED.forEach(function (k) { if (JSON.stringify(S[k]) !== JSON.stringify(DEF[k])) o[k] = S[k]; });
        if (S.health > 0) {   // health costs at the prices of the retirement year, in today's money
            o.health = Math.round(S.health * Math.pow((1 + S.infl / 100 + S.hx / 100) / (1 + S.infl / 100), S.ret - S.age));
        }
        if (last && !validate()) {
            var nd = need(last.res, S.conf / 100);
            if (nd > 0) o.corpus = Math.round(nd / 1e5) * 1e5;
        }
        $('rt-cross').href = '/public/retirementfundlasting' + U.hashOf(o, LASTING_SPEC);
    }
    crossLink();

    run();
})();
