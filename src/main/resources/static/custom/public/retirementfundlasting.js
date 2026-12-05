/*
 * How long will my money last? (/public/retirementfundlasting): how long a retirement fund lasts across thousands of
 * simulated futures for markets and inflation. Inputs live in the URL hash so a scenario can be shared.
 */
(function () {
    'use strict';
    var E = window.RetireEngine, U = window.RetireUI, $ = U.$;
    if (!E || !U) return;

    var DEF = {
        age: 60, plan: 90, corpus: 3e7, spend: 12e5, sper: 'm', infl: 6, isd: 1.5, iphi: 0.5, health: 0, hx: 4,
        inc: 0, iper: 'm', incage: 60, increal: 1, lumps: [],
        mm: 'mix', w: E.preset('bal').w.slice(), dret: 8.5, dvol: 10, cma: null, corr: null,
        drag: 0.75, timing: 'start', rule: 'fixed', tails: 'normal', sims: 5000, seed: 1, band: 10, view: 'real', conf: 90
    };
    var SPEC = {
        age: 'n', plan: 'n', corpus: 'n', spend: 'n', sper: 's', infl: 'n', isd: 'n', iphi: 'n', health: 'n', hx: 'n',
        inc: 'n', iper: 's', incage: 'n', increal: 'n', lumps: 'l', mm: 's', w: 'a', dret: 'n', dvol: 'n', cma: 'm', corr: 'm',
        drag: 'n', timing: 's', rule: 's', tails: 's', sims: 'n', seed: 'n', band: 'n', view: 's', conf: 'n'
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
        if (['fixed', 'skip', 'guard'].indexOf(S.rule) < 0) S.rule = DEF.rule;
        if (['normal', 'fat'].indexOf(S.tails) < 0) S.tails = DEF.tails;
        if (['mix', 'direct'].indexOf(S.mm) < 0) S.mm = DEF.mm;
        if (['m', 'y'].indexOf(S.sper) < 0) S.sper = 'm';
        if (['m', 'y'].indexOf(S.iper) < 0) S.iper = 'm';
        if ([5, 10].indexOf(S.band) < 0) S.band = 10;
        if (['real', 'nominal'].indexOf(S.view) < 0) S.view = 'real';
        if ([75, 80, 85, 90, 95].indexOf(S.conf) < 0) S.conf = 90;
        S.seed = Math.max(1, Math.round(S.seed) || 1);
        S.lumps = (S.lumps || []).slice(0, 5);
    }

    // ---------------------------------------------------------------- inputs
    function g(k) { return function () { return S[k]; }; }
    function s(k) { return function (v) { S[k] = v; changed(); }; }
    var perSpend = function () { return S.sper === 'm' ? 12 : 1; }, perInc = function () { return S.iper === 'm' ? 12 : 1; };
    var binds = [
        U.bindNum($('fl-age'), g('age'), s('age'), { min: 30, max: 95, int: true }),
        U.bindNum($('fl-plan'), g('plan'), s('plan'), { min: 40, max: 110, int: true }),
        U.bindAmount($('fl-corpus'), $('fl-corpus-echo'), g('corpus'), s('corpus'), { min: 1, max: 1e11 }),
        U.bindAmount($('fl-spend'), $('fl-spend-echo'), g('spend'), s('spend'), { min: 0, max: 1e10, scale: perSpend }),
        U.bindNum($('fl-infl'), g('infl'), s('infl'), { min: 0, max: 15 }),
        U.bindNum($('fl-isd'), g('isd'), s('isd'), { min: 0, max: 6 }),
        U.bindNum($('fl-iphi'), g('iphi'), s('iphi'), { min: 0, max: 0.9 }),
        U.bindAmount($('fl-health'), $('fl-health-echo'), g('health'), s('health'), { min: 0, max: 1e10 }),
        U.bindNum($('fl-hx'), g('hx'), s('hx'), { min: 0, max: 10 }),
        U.bindAmount($('fl-inc'), $('fl-inc-echo'), g('inc'), s('inc'), { min: 0, max: 1e10, scale: perInc }),
        U.bindNum($('fl-incage'), g('incage'), s('incage'), { min: 30, max: 110, int: true }),
        U.bindCheck($('fl-increal'), g('increal'), s('increal')),
        U.bindSelect($('fl-rule'), g('rule'), s('rule')),
        U.bindSelect($('fl-timing'), g('timing'), s('timing')),
        U.bindSeg($('fl-tails'), g('tails'), s('tails')),
        U.bindNum($('fl-drag'), g('drag'), function (v) { S.drag = v; alloc.refresh(); changed(); }, { min: 0, max: 5 }),
        U.bindSelect($('fl-sims'), g('sims'), function (v) { S.sims = +v; changed(); }),
        U.bindNum($('fl-seed'), g('seed'), s('seed'), { min: 1, max: 999999, int: true }),
        U.bindSeg($('fl-band'), g('band'), function (v) { S.band = +v; drawCharts(); U.writeHash(S, DEF, SPEC); }),
        U.bindSeg($('fl-view'), g('view'), function (v) { S.view = v; drawCharts(); U.writeHash(S, DEF, SPEC); })
    ];
    var spendBind = binds[3], incBind = binds[9];
    U.bindSeg($('fl-sper'), g('sper'), function (v) { S.sper = v; spendBind.refresh(); U.writeHash(S, DEF, SPEC); });
    U.bindSeg($('fl-iper'), g('iper'), function (v) { S.iper = v; incBind.refresh(); U.writeHash(S, DEF, SPEC); });
    $('fl-redraw').addEventListener('click', function () { S.seed = 1 + Math.floor(Math.random() * 999998); binds[17].refresh(); changed(); });
    $('rt-share').addEventListener('click', function () { U.copyLink(this); });

    var alloc = U.allocation($('fl-alloc'), { state: S, prefix: '', onChange: changed, inflation: function () { return S.infl; } });
    U.assumptions($('fl-cma'), { state: S, onChange: function () { alloc.refresh(); changed(); } });
    U.modeSwitch($('rt'), $('rt-mode'), function () { setTimeout(U.resizeAll, 0); });
    U.layout($('rt'), $('rt-out'), $('rt-sticky'));
    U.tips($('rt'));

    // one-off expenses
    function drawLumps() {
        var box = $('fl-lumps');
        box.innerHTML = S.lumps.map(function (l, i) {
            return '<div class="rt-lump" data-i="' + i + '">' +
                '<div class="rt-box"><input type="number" min="30" max="110" step="1" value="' + l.age + '" data-f="age" aria-label="Age" /><span class="u">age</span></div>' +
                '<div class="rt-box rt-rupee"><span class="p">₹</span><input type="text" inputmode="decimal" value="' + U.money(l.amt, true) + '" data-f="amt" aria-label="Amount at today\'s prices" /></div>' +
                '<button type="button" class="rt-x" aria-label="Remove this expense">✕</button></div>';
        }).join('');
        $('fl-lump-add').hidden = S.lumps.length >= 5;
    }
    $('fl-lumps').addEventListener('input', function (e) {
        var row = e.target.closest('.rt-lump'); if (!row) return;
        var i = +row.getAttribute('data-i'), f = e.target.getAttribute('data-f');
        var v = f === 'amt' ? U.parseAmount(e.target.value) : parseFloat(e.target.value);
        var ok = !isNaN(v) && (f === 'amt' ? v >= 0 : v >= 30 && v <= 110);
        e.target.classList.toggle('bad', !ok);
        if (!ok) return;
        S.lumps[i][f] = f === 'age' ? Math.round(v) : v;
        changed();
    });
    $('fl-lumps').addEventListener('focusout', function (e) { if (e.target.getAttribute('data-f') === 'amt') drawLumps(); });
    $('fl-lumps').addEventListener('click', function (e) {
        var b = e.target.closest('.rt-x'); if (!b) return;
        S.lumps.splice(+b.closest('.rt-lump').getAttribute('data-i'), 1);
        drawLumps(); changed();
    });
    $('fl-lump-add').addEventListener('click', function () {
        S.lumps.push({ age: Math.min(S.age + 5, S.plan - 1), amt: 1e6 });
        drawLumps(); changed();
        var rows = $('fl-lumps').querySelectorAll('.rt-lump');
        if (rows.length) rows[rows.length - 1].querySelector('input').focus();
    });
    drawLumps();

    // ---------------------------------------------------------------- running the simulation
    var runId = 0, last = null;
    var schedule = U.debounce(run, 200);
    function changed() { alloc.refresh(); schedule(); }

    function validate() {
        if (S.plan <= S.age) return 'Plan until age must be above your age.';
        if (S.plan - S.age > E.LIMITS.retireYears) return 'The plan can cover at most ' + E.LIMITS.retireYears + ' years. Raise your age or lower the plan age.';
        if (!(S.corpus > 0)) return 'Enter your retirement fund.';
        if (S.mm === 'mix' && S.w.reduce(function (a, b) { return a + b; }, 0) <= 0) return 'Give at least one investment a share above 0%.';
        return '';
    }
    function horizon(plan) { return Math.min(E.LIMITS.retireYears, Math.max(plan, 100) - S.age); }
    function market(weights, tails) {
        var m = U.mixInputs(S, '', weights);
        return E.portfolioReturns({ assets: m.assets, weights: m.weights, corr: m.corr, drag: S.drag / 100, tails: tails || S.tails,
            nSims: S.sims, years: E.LIMITS.retireYears, seed: S.seed, id: 1 });
    }
    function inflation() { return E.inflationDevs({ sd: S.isd / 100, phi: S.iphi, nSims: S.sims, years: E.LIMITS.inflYears, seed: S.seed }); }
    function planObj(x) {
        x = x || {};
        var age = S.age, plan = x.plan || S.plan;
        return {
            nSims: S.sims, N: horizon(plan), T: plan - age, off: 0,
            corpus: x.corpus != null ? x.corpus : S.corpus, spend: x.spend != null ? x.spend : S.spend,
            health: S.health, healthExtra: S.hx / 100,
            income: S.inc, incomeReal: !!S.increal, incomeStart: Math.max(1, S.incage - age + 1),
            lumps: S.lumps.filter(function (l) { return l.age >= age && l.amt > 0; }).map(function (l) { return { t: l.age - age + 1, amount: l.amt }; }),
            timing: S.timing, rule: x.rule || S.rule, inflMean: (x.infl != null ? x.infl : S.infl) / 100, full: !!x.full
        };
    }

    function run() {
        U.writeHash(S, DEF, SPEC);
        crossLink();
        var msg = validate();
        $('fl-err').hidden = !msg;
        $('fl-err').querySelector('p').textContent = msg;
        $('fl-results').hidden = !!msg;
        if (msg) { $('rt-sticky-t').textContent = msg; return; }
        var my = ++runId;
        $('rt-out').classList.add('rt-busy');
        setTimeout(function () {
            if (my !== runId) return;
            var o = planObj({ full: true }), st = U.statsOf(S, '');
            var res = E.retirement(o, market(), E.LIMITS.retireYears, inflation(), E.LIMITS.inflYears);
            var stdy = E.steady(planObj({ rule: 'fixed' }), st.cagr);
            last = { o: o, res: res, steady: stdy, stats: st };
            renderHero();
            drawCharts();
            renderYears();
            $('rt-out').classList.remove('rt-busy');
            whatIf(my);
        }, 15);
    }

    // ---------------------------------------------------------------- results
    function q(a, p) { return E.quantile(a, p); }
    function ageAt(years, N) {   // lasting years -> {age, beyond}
        if (!isFinite(years) || years >= N) return { age: S.age + N, beyond: true };
        return { age: Math.floor(S.age + years), beyond: false };
    }
    function ageText(a) { return a.beyond ? 'beyond ' + a.age : 'age ' + a.age; }
    function ageShort(a) { return a.beyond ? a.age + '+' : String(a.age); }
    function perMonth(v) { return U.perText(v, S.sper); }

    function renderHero() {
        var r = last.res, N = r.N, plan = S.plan, c = S.conf / 100;
        var mid = ageAt(q(r.lasting, 0.5), N), bad = ageAt(q(r.lasting, 0.1), N), good = ageAt(q(r.lasting, 0.9), N);
        var big = $('fl-big');
        big.innerHTML = mid.beyond ? 'beyond ' + mid.age : 'age ' + mid.age;
        var cls = r.success >= 0.85 ? 'good' : (r.success >= 0.7 ? 'warn' : 'bad');
        var icon = cls === 'good' ? 'fa-check-circle' : (cls === 'warn' ? 'fa-exclamation-circle' : 'fa-times-circle');
        var word = cls === 'good' ? 'On track' : (cls === 'warn' ? 'Borderline' : 'At risk');
        var v = $('fl-verdict');
        v.className = 'rt-verdict ' + cls;
        v.innerHTML = '<i class="fa ' + icon + '" aria-hidden="true"></i> ' + word + ': ' + U.chance(r.success) + ' chance it lasts to ' + plan;

        // income that covers all the spending usually means an amount went into the wrong box: say so up front
        U.incomeAlert($('fl-alert'), { inc: S.incage <= S.age ? S.inc : 0, incPer: S.iper, spend: S.spend, spendPer: S.sper, health: S.health, real: S.increal });
        var incTxt = S.inc > 0 ? ', with your income of <b>' + U.esc(U.perText(S.inc, S.iper)) + '</b>' + (S.incage > S.age ? ' from age ' + S.incage : '') + ',' : '';
        var lede = 'In a typical future, <b>' + U.esc(U.inr(S.corpus)) + '</b>' + incTxt + ' pays for spending of <b>' + U.esc(perMonth(S.spend)) + '</b>' +
            ' (rising with inflation) ' + (mid.beyond ? 'and is still there at <b>' + mid.age + '</b>.' : 'until about <b>age ' + mid.age + '</b>.');
        if (bad.beyond) lede += ' Even in a bad future (1 in 10) the money is still there at <b>' + bad.age + '</b>.';
        else lede += ' In a bad one (1 in 10) it runs out around <b>age ' + bad.age + '</b>' +
            (good.beyond ? '; in a good one it is still there at <b>' + good.age + '</b>.' : '; in a good one it lasts to about <b>age ' + good.age + '</b>.');
        $('fl-lede').innerHTML = lede;

        var o = last.o, inc1 = o.incomeStart <= 1 ? S.inc : 0, draw1 = S.spend + S.health - inc1;
        var endMid = q(r.endReal, 0.5);
        $('fl-tiles').innerHTML =
            U.tile('Chance it lasts to ' + plan, U.chance(r.success), 'share of the ' + S.sims.toLocaleString('en-IN') + ' futures') +
            U.tile('Bad market (1 in 10)', ageText(bad), bad.beyond ? 'money left even then' : '1 future in 10 runs out by then') +
            U.tile('Left at ' + plan + ', typical', endMid > 0 ? U.inr(endMid) : 'nothing', "in today's money (median)") +
            U.tile('From the fund in year 1', draw1 > 0 ? U.pct(draw1 / S.corpus) : 'nothing',
                draw1 > 0 ? U.inr(draw1) + ' of ' + U.inr(S.corpus) + '; lower is safer' : 'your income covers your spending');

        // what it takes to reach the chosen confidence (fixed, inflation-linked spending)
        var spendOk = q(r.maxSpend, 1 - c), fundOk = q(r.req, c), pick = '';
        var confSel = '<select class="rt-sel rt-inline" id="fl-conf" aria-label="Target chance">' + [75, 80, 85, 90, 95].map(function (x) {
            return '<option value="' + x + '"' + (x === S.conf ? ' selected' : '') + '>' + x + '%</option>';
        }).join('') + '</select>';
        var target = '<span class="rt-pro">' + confSel + '</span><span class="rt-simple-only">' + S.conf + '%</span> chance of lasting to ' + plan;
        if (spendOk <= 0) {
            pick = 'For a ' + target + ', health costs and one-off expenses alone would use up the fund in too many futures. Start with at least <b>' +
                U.esc(U.inr(fundOk)) + '</b>, or trim those costs.';
        } else if (r.success >= c) {
            pick = '<i class="fa fa-check" aria-hidden="true"></i> Your plan clears a ' + target + '. At that level you could spend up to <b>' +
                U.esc(perMonth(spendOk)) + '</b>' + (fundOk > 0 ? ', or the same spending would need a fund of only <b>' + U.esc(U.inr(fundOk)) + '</b>.'
                : ', and your income alone would pay for the spending you entered.');
        } else {
            pick = 'For a ' + target + ': spend up to <b>' + U.esc(perMonth(spendOk)) + '</b>, or start with <b>' + U.esc(U.inr(fundOk)) +
                '</b>, or see below how a different mix changes things.';
        }
        if (S.rule !== 'fixed') pick += ' <span class="tw-muted">(These figures assume spending that rises with inflation every year.)</span>';
        $('fl-fix').innerHTML = pick;
        var cs = $('fl-conf');
        if (cs) cs.addEventListener('change', function () { S.conf = +cs.value; renderHero(); U.writeHash(S, DEF, SPEC); });

        var stat = 'Years the money lasts: median ' + yrs(q(r.lasting, 0.5), N) + ', 25th percentile ' + yrs(q(r.lasting, 0.25), N) +
            ', 10th ' + yrs(q(r.lasting, 0.1), N) + ', 5th ' + yrs(q(r.lasting, 0.05), N) + '. Steady-return path: ' +
            (isFinite(last.steady.lasting) ? 'runs out after ' + last.steady.lasting.toFixed(1) + ' years' : 'never runs out') +
            ' at ' + U.pct(last.stats.cagr) + ' a year. ' + S.sims.toLocaleString('en-IN') + ' futures, seed ' + S.seed + '.';
        if (S.rule !== 'fixed') {
            stat += ' With this spending rule, the lowest spending in a bad future (1 in 10) is ' + U.pct(q(r.minRatio, 0.1), 0) +
                ' of plan; a typical future spends ' + U.pct(q(r.avgRatio, 0.5), 0) + ' of plan on average.';
        }
        $('fl-stat').textContent = stat;
        $('rt-sticky-t').innerHTML = 'Typical: lasts to <b>' + U.esc(ageText(mid)) + '</b> · <b>' + U.chance(r.success) + '</b> to ' + plan;
    }
    function yrs(v, N) { return !isFinite(v) || v >= N ? N + '+' : v.toFixed(1); }

    var c1 = null, c2 = null;
    function drawCharts() {
        if (!last) return;
        var r = last.res, N = r.N, ages = [], i;
        for (i = 0; i <= N; i++) ages.push(String(S.age + i));
        var T = Math.min(S.plan - S.age, N);
        var surv = Array.prototype.map.call(r.survival, function (v) { return Math.round(v * 1000) / 10; });
        var cfg1 = {
            x: ages, y: surv, label: 'chance the money lasts to this age', xName: 'Age',
            mark: { x: String(S.plan), y: surv[T], label: 'Plan age ' + S.plan, value: U.chance(r.success) },
            tipTitle: function (k) { return 'Age ' + ages[k]; }
        };
        if (!c1) c1 = U.chart($('fl-c1'), U.chanceOption(cfg1)); else c1.set(U.chanceOption(cfg1));

        var real = S.view === 'real', src = real ? r.real : r.nominal, lo = S.band === 5 ? 'p5' : 'p10', hi = S.band === 5 ? 'p95' : 'p90';
        var col = function (k) { return src.map(function (x) { return x[k]; }); };
        var stdy = real ? last.steady.real : last.steady.nominal;
        var outerName = S.band === 5 ? '9 in 10 futures (5th–95th percentile)' : '8 in 10 futures (10th–90th percentile)';
        var cfg2 = {
            x: ages, xName: 'Age', yMin: 0, yFmt: function (v) { return U.inr(v); }, fmt: U.inr,
            outer: { lo: col(lo), hi: col(hi), hiLabel: 'Good market (' + hi.slice(1) + 'th)', loLabel: 'Bad market (' + lo.slice(1) + 'th)' },
            inner: { lo: col('p25'), hi: col('p75'), hiLabel: '75th percentile', loLabel: '25th percentile' },
            mid: { data: col('p50'), label: 'Typical (median)' },
            steady: { data: stdy, label: 'Steady returns' },
            mark: { x: String(S.plan), label: 'Plan age ' + S.plan },
            tipTitle: function (k) { return 'Age ' + ages[k] + (k ? ' · end of year ' + k : ' · start'); }
        };
        if (!c2) c2 = U.chart($('fl-c2'), U.fanOption(cfg2)); else c2.set(U.fanOption(cfg2));
        $('fl-c2leg').innerHTML = '<span><i class="ln"></i>Typical (median)</span><span><i class="b1"></i>Middle half of futures</span>' +
            '<span><i class="b2"></i>' + U.esc(outerName) + '</span><span><i class="dash"></i>Steady returns at ' + U.pct(last.stats.cagr) + ' a year</span>';
        $('fl-c2sub').textContent = real ? "What is left at the end of each year, in today's money." : "What is left at the end of each year, in the rupees of that year.";
        $('fl-c2note').textContent = real
            ? "Today's money removes inflation, so ₹1 Cr at 85 buys what ₹1 Cr buys today. A line at zero means the money has run out."
            : 'Future rupees include inflation, so large late numbers buy far less than they seem. A line at zero means the money has run out.';
    }

    function renderYears() {
        var r = last.res, N = r.N, rows = [], t;
        var head = '<thead><tr><th>Age</th><th>Year</th><th>Spending</th><th>Income</th><th title="Typical withdrawal in the futures where money is left; a minus sign means income above spending was added to the fund">From the fund</th>' +
            '<th>Fund, bad (10th)</th><th>Fund, typical</th><th>Fund, good (90th)</th><th>Typical, today\'s ₹</th><th>Chance left</th></tr></thead>';
        rows.push('<tr><td>' + S.age + '</td><td>Start</td><td>–</td><td>–</td><td>–</td><td>' + U.inr(S.corpus) + '</td><td>' + U.inr(S.corpus) +
            '</td><td>' + U.inr(S.corpus) + '</td><td>' + U.inr(S.corpus) + '</td><td>100%</td></tr>');
        for (t = 1; t <= N; t++) {
            var a = S.age + t, cls = a === S.plan ? ' class="plan"' : (r.survival[t] < 0.005 ? ' class="gone"' : '');
            rows.push('<tr' + cls + '><td>' + a + '</td><td>' + t + '</td><td>' + U.inr(r.plannedMed[t - 1]) + '</td><td>' + U.inr(r.incomeMed[t - 1]) +
                '</td><td>' + (isFinite(r.wdMed[t - 1]) ? U.inr(r.wdMed[t - 1]) : '–') + '</td><td>' + U.inr(r.nominal[t].p10) + '</td><td>' + U.inr(r.nominal[t].p50) + '</td><td>' +
                U.inr(r.nominal[t].p90) + '</td><td>' + U.inr(r.real[t].p50) + '</td><td>' + U.chance(r.survival[t]) + '</td></tr>');
        }
        $('fl-years').innerHTML = head + '<tbody>' + rows.join('') + '</tbody>';
    }
    $('fl-csv').addEventListener('click', function () {
        if (!last) return;
        var r = last.res, out = [['Age', 'Year', 'Spending (median, that year)', 'Income (median)', 'From the fund (median where money is left)', 'Fund p5', 'Fund p10', 'Fund p25',
            'Fund median', 'Fund p75', 'Fund p90', 'Fund p95', "Fund median, today's money", 'Chance money left']], t;
        out.push([S.age, 0, '', '', '', S.corpus, S.corpus, S.corpus, S.corpus, S.corpus, S.corpus, S.corpus, S.corpus, 1]);
        for (t = 1; t <= r.N; t++) {
            var n = r.nominal[t];
            out.push([S.age + t, t, Math.round(r.plannedMed[t - 1]), Math.round(r.incomeMed[t - 1]), isFinite(r.wdMed[t - 1]) ? Math.round(r.wdMed[t - 1]) : '',
                Math.round(n.p5), Math.round(n.p10), Math.round(n.p25), Math.round(n.p50), Math.round(n.p75), Math.round(n.p90), Math.round(n.p95),
                Math.round(r.real[t].p50), Math.round(r.survival[t] * 10000) / 10000]);
        }
        U.csvDownload('fund-lasting-' + S.age + '-to-' + S.plan + '.csv', out);
    });

    // ---------------------------------------------------------------- what-if table
    function whatIf(my) {
        var r0 = last.res, rows = [], cur = U.presetOf(S.w);
        rows.push({ g: 'Spending' }, { label: 'Spend 10% less (' + perMonth(S.spend * 0.9) + ')', x: { spend: S.spend * 0.9 } },
            { label: 'Spend 10% more (' + perMonth(S.spend * 1.1) + ')', x: { spend: S.spend * 1.1 } });
        rows.push({ g: 'Fund' }, { label: 'Start with 20% more (' + U.inr(S.corpus * 1.2) + ')', x: { corpus: S.corpus * 1.2 } },
            { label: 'Start with 20% less (' + U.inr(S.corpus * 0.8) + ')', x: { corpus: S.corpus * 0.8 } });
        rows.push({ g: 'Inflation' });
        if (S.infl >= 1) rows.push({ label: 'Inflation 1 point lower (' + (S.infl - 1) + '%)', x: { infl: S.infl - 1 } });
        rows.push({ label: 'Inflation 1 point higher (' + (S.infl + 1) + '%)', x: { infl: S.infl + 1 } });
        if (S.mm === 'mix') {
            rows.push({ g: 'Investment mix' });
            E.PRESETS.forEach(function (p) {
                if (p.key === cur) return;
                rows.push({ label: p.name + ' (' + Math.round(U.equityShare(p.w) * 100) + '% in shares)', w: p.w });
            });
        }
        rows.push({ g: 'Markets' }, S.tails === 'fat' ? { label: 'Normal markets', tails: 'normal' } : { label: 'Wilder markets (fat tails)', tails: 'fat' });
        if (S.plan + 5 - S.age <= E.LIMITS.retireYears) rows.push({ g: 'Living longer' }, { label: 'Plan to age ' + (S.plan + 5), x: { plan: S.plan + 5 } });

        var table = $('fl-whatif');
        var head = '<thead><tr><th>Change</th><th>Chance it lasts to ' + S.plan + '</th><th class="tw-num">Typical: lasts to</th><th class="tw-num">Bad market (1 in 10)</th></tr></thead>';
        function cells(res, plan) {
            var N = res.N, d = Math.round((res.success - r0.success) * 100), mid = ageAt(q(res.lasting, 0.5), N), bad = ageAt(q(res.lasting, 0.1), N);
            var dTxt = plan !== S.plan ? '<span class="d tw-muted">(to ' + plan + ')</span>' :
                (d ? '<span class="d ' + (d > 0 ? 'tw-pos' : 'tw-neg') + '">' + (d > 0 ? '+' : '−') + Math.abs(d) + ' pts</span>' : '<span class="d tw-muted">same</span>');
            return '<td><span class="meter"><i style="width:' + Math.round(res.success * 100) + '%"></i></span><b>' + U.chance(res.success) + '</b>' + dTxt + '</td>' +
                '<td class="tw-num">' + ageShort(mid) + '</td><td class="tw-num">' + ageShort(bad) + '</td>';
        }
        var html = ['<tr class="base"><td>Your plan as entered</td>' + cells(r0, S.plan) + '</tr>'];
        rows.forEach(function (row, i) {
            html.push(row.g ? '<tr class="grp"><td colspan="4">' + U.esc(row.g) + '</td></tr>'
                : '<tr data-w="' + i + '"><td>' + U.esc(row.label) + '</td><td colspan="3" class="tw-muted">…</td></tr>');
        });
        table.innerHTML = head + '<tbody>' + html.join('') + '</tbody>';
        var todo = rows.map(function (row, i) { return row.g ? -1 : i; }).filter(function (i) { return i >= 0; }), k = 0;
        (function next() {
            if (my !== runId || k >= todo.length) return;
            var i = todo[k++], row = rows[i], x = row.x || {}, plan = x.plan || S.plan;
            var res = E.retirement(planObj(x), market(row.w, row.tails), E.LIMITS.retireYears, inflation(), E.LIMITS.inflYears);
            var tr = table.querySelector('tr[data-w="' + i + '"]');
            if (tr) tr.innerHTML = '<td>' + U.esc(row.label) + '</td>' + cells(res, plan);
            setTimeout(next, 0);
        })();
    }

    // link to the calculator, carrying the plan (this page's starting age is the retirement age there)
    var CALC_SPEC = {
        ret: 'n', plan: 'n', spend: 'n', sper: 's', infl: 'n', isd: 'n', iphi: 'n', health: 'n', hx: 'n', inc: 'n', iper: 's', incage: 'n',
        increal: 'n', lumps: 'l', mm: 's', w: 'a', dret: 'n', dvol: 'n', cma: 'm', corr: 'm', drag: 'n', timing: 's', tails: 's', sims: 'n', seed: 'n', band: 'n'
    };
    var SHARED = ['plan', 'spend', 'sper', 'infl', 'isd', 'iphi', 'health', 'hx', 'inc', 'iper', 'incage', 'increal', 'lumps', 'mm', 'w', 'dret', 'dvol',
        'cma', 'corr', 'drag', 'timing', 'tails', 'sims', 'seed', 'band'];
    function crossLink() {
        var o = {};
        SHARED.forEach(function (k) { if (JSON.stringify(S[k]) !== JSON.stringify(DEF[k])) o[k] = S[k]; });
        if (S.age !== DEF.age && S.age >= 40) o.ret = S.age;   // the calculator starts from age 35
        $('rt-cross').href = '/public/retirementfundcalculation' + U.hashOf(o, CALC_SPEC);
    }
    crossLink();

    run();
})();
