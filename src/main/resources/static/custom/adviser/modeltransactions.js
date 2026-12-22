/*
 * /adviser/modeltransactions: buys and sells typed straight into a composite's model portfolio.
 * Charges are worked out here (and can be typed over); the server checks cash and holdings, writes the rows and
 * the matching cash, and saves the SQL file.
 */

/* Rates in %. Checked on MOSL trade summaries of 2025-26 (delivery); options on a MOSL contract note of 3 Nov 2026. */
var MT_DEFAULTS = {
    brokeragePct: 0.30, brokerageMin: 25, brokerageCapPct: 2.5, optionPerLot: 30,
    sttStock: 0.1, sttEtfSell: 0.001, sttOptionSell: 0.15,
    exchange: 0.00307, exchangeOption: 0.03553, sebi: 0.0001,
    stampBuy: 0.015, stampOptionBuy: 0.003, gst: 18
};

/**
 * Brokerage and taxes of one order. kind: STOCK, ETF (equity, gold ETF), LIQUID (liquid / gilt ETF), OPTION.
 * brokerage null = work it out; a typed brokerage is kept and only the GST on it is worked out.
 */
function mtCharges(r, kind, side, value, lots, brokerage) {
    function r2(v) { return Math.round((v + 1e-9) * 100) / 100; }
    var buy = side === 'BUY', option = kind === 'OPTION', out = {};
    if (!(value > 0)) return {brokerage: brokerage || 0, stt: 0, exchange: 0, sebi: 0, stamp: 0, gst: 0, tax: 0};
    if (brokerage === null || brokerage === undefined) {
        brokerage = option ? r.optionPerLot * lots
            : Math.min(Math.max(value * r.brokeragePct / 100, r.brokerageMin), value * r.brokerageCapPct / 100);
    }
    out.brokerage = r2(brokerage);
    var stt = option ? (buy ? 0 : r.sttOptionSell) : kind === 'STOCK' ? r.sttStock : kind === 'ETF' && !buy ? r.sttEtfSell : 0;
    var exchange = value * (option ? r.exchangeOption : r.exchange) / 100, sebi = value * r.sebi / 100;
    out.stt = r2(value * stt / 100);
    out.exchange = r2(exchange);
    out.sebi = r2(sebi);
    out.stamp = buy ? r2(value * (option ? r.stampOptionBuy : r.stampBuy) / 100) : 0;
    out.gst = r2((out.brokerage + exchange + sebi) * r.gst / 100);
    out.tax = r2(out.stt + out.exchange + out.sebi + out.stamp + out.gst);
    return out;
}

/** STOCK, ETF or LIQUID, from the ticker, name and asset class. */
function mtKind(ticker, name, assetClassid) {
    var t = (String(ticker || '') + ' ' + String(name || '')).toUpperCase(), c = Number(assetClassid) || 0;
    if (c === 701020) return 'OPTION';
    if (/LIQUID|GILT|GSEC|OVERNIGHT|BHARATBOND|EBBETF/.test(t) || (c >= 101010 && c < 300000)) return 'LIQUID';
    if (/BEES|\bETF\b|ETF$/.test(t)) return 'ETF';
    return c >= 406010 && c <= 406040 || !c ? 'STOCK' : c >= 400000 && c < 406010 || c >= 500000 && c < 600000 ? 'ETF' : 'STOCK';
}

/** Ticker (30 characters at most) and name of an option contract. */
function mtOption(underlying, expiry, strike, type, lotSize) {
    var M = ['JAN', 'FEB', 'MAR', 'APR', 'MAY', 'JUN', 'JUL', 'AUG', 'SEP', 'OCT', 'NOV', 'DEC'];
    var u = String(underlying || '').toUpperCase().replace(/\s+/g, ''), d = expiry.getDate();
    var day = (d < 10 ? '0' : '') + d + M[expiry.getMonth()] + String(expiry.getFullYear()).slice(2);
    return {ticker: u + '-' + day + '-' + strike + type, name: u + ' ' + day + ' ' + strike + ' ' + type + ' (lot ' + lotSize + ')'};
}

angular.module('ModelTransactions', ['ui.bootstrap']).controller('ModelTransactionsController', function ($scope, $http) {
    var urlBase = '/adviser/api', STORE = 'modeltransactions.';
    $scope.composites = [];
    $scope.sel = {compositeid: null};
    $scope.data = null;
    $scope.stocks = [];
    $scope.busy = false;
    $scope.ui = {rates: false, edit: null, confirm: null};
    $scope.rates = angular.extend({}, MT_DEFAULTS, read('rates') || {});
    if ($scope.rates.optionPerLot === 20) $scope.rates.optionPerLot = MT_DEFAULTS.optionPerLot; // saved before MOSL's 30 a lot was known
    $scope.form = blank('BUY');

    function read(k) { try { return JSON.parse(localStorage.getItem(STORE + k)); } catch (e) { return null; } }
    function write(k, v) { try { localStorage.setItem(STORE + k, JSON.stringify(v)); } catch (e) { /* private window */ } }
    function num(v) { var n = Number(v); return isNaN(n) ? 0 : n; }
    function iso(d) {
        if (!d) return '';
        var m = d.getMonth() + 1, day = d.getDate();
        return d.getFullYear() + '-' + (m < 10 ? '0' : '') + m + '-' + (day < 10 ? '0' : '') + day;
    }
    function toDate(s) { return new Date(s + 'T00:00:00'); }
    function today() { return toDate(iso(new Date())); }

    function blank(side, keep) {
        return {side: side, type: keep ? keep.type : 'STOCK', date: keep ? keep.date : today(), stock: null, sellTicker: null, kind: 'STOCK',
                qty: null, price: null, spend: null, brokerage: null, tax: null, brokerageTyped: false, taxTyped: false, taxPct: null,
                opt: {underlying: '', expiry: null, strike: null, cp: 'CE', lotSize: null, lots: 1}};
    }

    // ---------------------------------------------------------------- load
    $http.get(urlBase + '/getmodelportfolios').then(function (response) {
        $scope.composites = (response.data || []).filter(function (m) { return m.modelStatus === 'Active'; });
        var saved = read('compositeid'), pick = null;
        angular.forEach($scope.composites, function (c) { if (c.compositeid === saved) pick = c; });
        if (!pick) angular.forEach($scope.composites, function (c) { if (/CLAUDE/i.test(c.name)) pick = c; });
        pick = pick || $scope.composites[0];
        if (pick) { $scope.sel.compositeid = pick.compositeid; load(); }
        else $scope.error = 'No composite with an active model portfolio yet.';
    }, failed);
    $http.get('/public/api/getallstocks').then(function (response) { $scope.stocks = response.data || []; });

    function load() {
        $http.get(urlBase + '/getmodeltransactions/' + $scope.sel.compositeid).then(function (response) {
            var d = response.data, total = num(d.cash), gain = 0, held = {}, sellList = [];
            angular.forEach(d.lots, function (l) {
                total += num(l.marketValue);
                gain += num(l.marketValue) - num(l.totalCost);
                if (!held[l.ticker]) {
                    held[l.ticker] = {ticker: l.ticker, name: l.name, qty: 0, option: l.option, lotSize: l.lotSize, cmp: l.cmp,
                                      kind: l.option ? 'OPTION' : mtKind(l.ticker, l.name, l.assetClassid)};
                    sellList.push(held[l.ticker]);
                }
                held[l.ticker].qty += num(l.quantity);
            });
            d.total = total;
            d.gain = gain;
            d.clientTotal = d.clients;
            // a date still allowed stays; otherwise today, or the next weekday
            if (d.suggestedDate && !$scope.isOpen($scope.form.date)) $scope.form.date = toDate(d.suggestedDate);
            d.sellList = sellList;
            d.options = sellList.filter(function (h) { return h.option; });
            $scope.data = d;
        }, function (response) { $scope.data = null; failed(response); });
    }

    $scope.compositeChanged = function () {
        write('compositeid', $scope.sel.compositeid);
        $scope.message = $scope.error = '';
        $scope.form = blank($scope.form.side);
        $scope.ui.edit = $scope.ui.confirm = null;
        load();
    };

    // ---------------------------------------------------------------- the form
    $scope.setSide = function (side) { $scope.form = blank(side, $scope.form); $scope.error = ''; };
    $scope.setType = function (type) {
        $scope.form = blank($scope.form.side, $scope.form);
        $scope.form.type = type;
        if (type === 'OPTION') $scope.form.kind = 'OPTION';
    };

    $scope.choices = function (text) {
        var q = String(text || '').toLowerCase(), first = [], rest = [];
        for (var i = 0; i < $scope.stocks.length && first.length < 12; i++) {
            var s = $scope.stocks[i], t = String(s.ticker).toLowerCase();
            if (t.indexOf(q) === 0) first.push(s);
            else if (rest.length < 12 && String(s.shortName || s.name || '').toLowerCase().indexOf(q) >= 0) rest.push(s);
        }
        return first.concat(rest).slice(0, 12);
    };
    $scope.stockPicked = function (s) {
        var f = $scope.form;
        f.price = num(s.latestPrice) || null;
        f.kind = mtKind(s.ticker, s.name || s.shortName, s.assetClassid);
        $scope.recalc();
    };
    $scope.heldPicked = function () {
        var f = $scope.form, h = $scope.holding();
        if (!h) return;
        f.price = num(h.cmp) || null;
        f.kind = h.kind;
        f.type = h.option ? 'OPTION' : 'STOCK';
        f.opt.lotSize = h.lotSize || null;
        f.qty = null;
        f.brokerageTyped = f.taxTyped = false;
        $scope.recalc();
    };
    $scope.holding = function () {
        var out = null;
        angular.forEach(($scope.data || {}).sellList, function (h) { if (h.ticker === $scope.form.sellTicker) out = h; });
        return out;
    };
    $scope.sellAll = function () { var h = $scope.holding(); if (h) { $scope.form.qty = h.qty; $scope.recalc(); } };

    /** Whole shares that the rupees typed can buy, leaving room for the charges. */
    $scope.spendChanged = function () {
        var f = $scope.form, price = num(f.price), spend = num(f.spend);
        if (!(price > 0) || !(spend > 0)) return;
        var q = Math.floor(spend / price);
        while (q > 0) {
            var c = mtCharges($scope.rates, f.kind, 'BUY', q * price, 0, null);
            if (q * price + c.brokerage + c.tax <= spend) break;
            q--;
        }
        f.qty = q;
        f.brokerageTyped = f.taxTyped = false;
        $scope.recalc();
    };

    $scope.recalc = function () {
        var f = $scope.form, isOption = f.type === 'OPTION';
        if (isOption && f.side === 'BUY') f.qty = num(f.opt.lots) * num(f.opt.lotSize) || null;
        f.value = num(f.qty) * num(f.price);
        f.lots = isOption && num(f.opt.lotSize) > 0 ? Math.ceil(num(f.qty) / num(f.opt.lotSize)) : 0;
        var c = mtCharges($scope.rates, isOption ? 'OPTION' : f.kind, f.side, f.value, f.lots, f.brokerageTyped ? num(f.brokerage) : null);
        f.parts = c;
        if (!f.brokerageTyped) f.brokerage = c.brokerage;
        if (!f.taxTyped) { f.tax = c.tax; f.taxPct = f.value ? Math.round(c.tax / f.value * 1e5) / 1e3 : null; }
        f.net = f.side === 'BUY' ? f.value + num(f.brokerage) + num(f.tax) : f.value - num(f.brokerage) - num(f.tax);
        f.cashAfter = num(($scope.data || {}).cash) + (f.side === 'BUY' ? -f.net : f.net);
    };
    $scope.brokerageTyped = function () { $scope.form.brokerageTyped = true; $scope.recalc(); };
    $scope.taxTyped = function () {
        var f = $scope.form;
        f.taxTyped = true;
        f.taxPct = f.value ? Math.round(num(f.tax) / f.value * 1e5) / 1e3 : null;
        $scope.recalc();
    };
    $scope.taxPctTyped = function () {
        var f = $scope.form;
        f.taxTyped = true;
        f.tax = Math.round(f.value * num(f.taxPct)) / 100;
        $scope.recalc();
    };
    $scope.autoCharges = function () { $scope.form.brokerageTyped = $scope.form.taxTyped = false; $scope.recalc(); };
    $scope.ratesChanged = function () { write('rates', $scope.rates); $scope.recalc(); };
    $scope.resetRates = function () { $scope.rates = angular.extend({}, MT_DEFAULTS); $scope.ratesChanged(); };

    $scope.save = function () {
        var f = $scope.form, body = {side: f.side, date: iso(f.date)};
        $scope.message = $scope.error = '';
        if (f.side === 'SELL') {
            body.ticker = f.sellTicker;
        } else if (f.type === 'OPTION') {
            var o = f.opt;
            if (!o.underlying || !o.expiry || !(num(o.strike) > 0) || !(num(o.lotSize) > 0) || !(num(o.lots) > 0)) {
                $scope.error = 'Fill in the underlying, expiry, strike, lot size and lots.'; return;
            }
            if (o.expiry < f.date) { $scope.error = 'The option expired before the trade date.'; return; }
            var c = mtOption(o.underlying, o.expiry, num(o.strike), o.cp, num(o.lotSize));
            body.ticker = c.ticker; body.name = c.name; body.option = 'true';
        } else {
            body.ticker = f.stock && f.stock.ticker ? f.stock.ticker : String(f.stock || '').trim().toUpperCase();
        }
        if (!body.ticker) { $scope.error = 'Pick a stock first.'; return; }
        if (!body.date) { $scope.error = 'Enter the date.'; return; }
        if (!(num(f.qty) > 0)) { $scope.error = 'Enter the quantity.'; return; }
        $scope.recalc();
        body.quantity = String(num(f.qty)); body.rate = String(num(f.price));
        body.brokerage = String(num(f.brokerage)); body.tax = String(num(f.tax));
        post('/addmodeltransaction', body, (f.side === 'BUY' ? 'Bought ' : 'Sold ') + num(f.qty) + ' ' + body.ticker + '.', function () {
            $scope.form = blank(f.side, f);
            if (f.type === 'OPTION') $scope.form.kind = 'OPTION';
        });
    };

    function post(url, body, text, after) {
        if ($scope.busy) return;
        $scope.busy = true;
        $scope.message = $scope.error = '';
        body.compositeid = String($scope.sel.compositeid);
        $http.post(urlBase + url, body).then(function (response) {
            $scope.busy = false;
            $scope.message = text + ' Run this file in Workbench on the other laptop: ' + response.data.file;
            $scope.ui.edit = $scope.ui.confirm = null;
            if (after) after();
            load();
        }, function (response) { $scope.busy = false; failed(response); });
    }
    function failed(response) {
        $scope.error = response.data && response.data.error ? response.data.error
            : 'That did not work (status ' + response.status + '). If you were signed out, sign in and try again.';
    }

    // ---------------------------------------------------------------- open buys and sales
    /** Any weekday from the last EOD date (or the model's start) on. */
    $scope.isOpen = function (d) {
        if (!$scope.data || !d || iso(d) < $scope.data.firstOpenDate) return false;
        var day = toDate(iso(d)).getDay();
        return iso(d) === $scope.data.eodDate || day > 0 && day < 6;
    };
    /** True when a change on this date makes the server redo that day's value and returns. */
    $scope.redoes = function (d) { return !!$scope.data && iso(d) === $scope.data.eodDate; };
    $scope.recalculate = function () {
        post('/recalculatemodel', {}, 'Value and returns of ' + $scope.data.eodDate + ' worked out again.');
    };

    $scope.key = function (r) { return r.ticker + '|' + r.buyDate + '|' + (r.sellDate || ''); };
    $scope.startEdit = function (r) {
        var sale = !!r.sellDate;
        $scope.ui.edit = $scope.key(r);
        $scope.ui.confirm = null;
        $scope.edit = {date: toDate(sale ? r.sellDate : r.buyDate), quantity: num(r.quantity), rate: num(sale ? r.sellRate : r.rate),
                       brokerage: num(sale ? r.brokerageSell : r.brokerage), tax: num(sale ? r.taxSell : r.tax)};
    };
    /** New price or quantity: charges move with the trade value, except an option's brokerage (per lot) and the minimum. */
    $scope.editValueChanged = function (r) {
        var e = $scope.edit, sale = !!r.sellDate, oldQty = num(r.quantity), oldValue = oldQty * num(sale ? r.sellRate : r.rate);
        var oldBrokerage = num(sale ? r.brokerageSell : r.brokerage), oldTax = num(sale ? r.taxSell : r.tax);
        if (!(oldValue > 0)) return;
        var by = num(e.quantity) * num(e.rate) / oldValue;
        e.brokerage = r.option ? Math.round(oldBrokerage * num(e.quantity) / oldQty * 100) / 100
            : oldBrokerage === num($scope.rates.brokerageMin) ? oldBrokerage : Math.round(oldBrokerage * by * 100) / 100;
        e.tax = Math.round(oldTax * by * 100) / 100;
    };
    $scope.useWorst = function (r) { $scope.edit.rate = num(r.clientFills.worst); $scope.editValueChanged(r); };
    $scope.editNet = function (r) {
        var e = $scope.edit || {}, v = num(e.quantity) * num(e.rate), c = num(e.brokerage) + num(e.tax);
        return r.sellDate ? v - c : v + c;
    };
    $scope.saveEdit = function (r) {
        var e = $scope.edit, body = {ticker: r.ticker, buyDate: r.buyDate, date: iso(e.date), quantity: String(num(e.quantity)),
                                     rate: String(num(e.rate)), brokerage: String(num(e.brokerage)), tax: String(num(e.tax))};
        if (r.sellDate) body.sellDate = r.sellDate;
        post(r.sellDate ? '/editmodelsale' : '/editmodelbuy', body, 'Corrected ' + r.ticker + '.');
    };
    $scope.confirmRemove = function (r) {
        if (r.sellDate) post('/undomodelsale', {ticker: r.ticker, buyDate: r.buyDate, sellDate: r.sellDate}, 'Undid the sale of ' + r.ticker + '.');
        else post('/removemodelbuy', {ticker: r.ticker, buyDate: r.buyDate}, 'Removed the buy of ' + r.ticker + '.');
    };
    $scope.setPrice = function (h) {
        post('/setmodeloptionprice', {ticker: h.ticker, price: String(num(h.newPrice))}, 'Price of ' + h.ticker + ' updated.');
    };
});
