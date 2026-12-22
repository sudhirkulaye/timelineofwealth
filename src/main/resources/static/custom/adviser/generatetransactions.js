var module = angular.module('GenerateTransactionsManagement', ['ui.bootstrap','angular.filter']);

/*
 * Generate Transactions: for one composite, orders that bring every linked client portfolio in line with the
 * model portfolio's weights (cash included). Everything is worked out here from the holdings the server sends,
 * so the playground can change the model and see the orders at once. Nothing is written to the database.
 */
module.controller('GenerateTransactionsController', function($scope, $http, $timeout) {
    var CASH = 'MOSL_CASH';
    var urlBase = "/adviser/api";

    $scope.composites = [];
    $scope.selectedCompositeid = null;
    // cashLike: liquid / gilt ETFs used to park cash; counted as cash (model and clients), sold only to pay for buys
    $scope.settings = {threshold: 5000, costPct: 0.07, cashLike: "LIQUIDBEES, LTGILTBEES, LIQUIDCASE", usePlayground: false};
    $scope.data = null;
    $scope.targets = [];
    $scope.results = [];
    $scope.modelOrders = [];
    $scope.stocks = [];
    $scope.instructionText = "";
    $scope.lineCount = 0;
    $scope.error = "";
    $scope.saveMessage = "";
    // 'weights' (Generate Transactions) or 'trades' (What-if Trades: the model changes by trades you type in)
    $scope.mode = document.body.getAttribute('data-mode') || 'weights';
    $scope.trades = [];
    $scope.tradeWarning = "";
    $scope.newTrade = {side: 'SELL', basis: 'pct', amount: 50};

    if ($scope.mode == 'trades') loadStocks();

    $http.get(urlBase + "/getmodelportfolios").then(function (response) {
        $scope.composites = (response.data || []).filter(function (m) { return m.modelStatus == 'Active'; });
        if ($scope.composites.length) {
            $scope.selectedCompositeid = $scope.composites[0].compositeid;
            $scope.loadComposite();
        }
    });

    function num(v) { var n = Number(v); return isNaN(n) ? 0 : n; }

    // tickers treated as cash, in the model and in client portfolios
    function cashLikeSet() {
        var set = {};
        angular.forEach(String($scope.settings.cashLike || "").split(/[\s,]+/), function (t) {
            t = t.trim().toUpperCase();
            if (t) set[t] = true;
        });
        return set;
    }

    // cash, total and non-cash holdings of one portfolio
    function summarise(portfolio) {
        var cash = 0, total = 0, holdings = {};
        angular.forEach(portfolio.holdings, function (h) {
            var mv = num(h.marketValue);
            total += mv;
            if (h.ticker == CASH) { cash += mv; return; }
            holdings[h.ticker] = {ticker: h.ticker, name: h.name, qty: num(h.quantity), value: mv, price: num(h.cmp)};
        });
        return {cash: cash, total: total, holdings: holdings};
    }

    function modelTargets() {
        var s = summarise($scope.data.model), list = [], cashLike = cashLikeSet(), cash = s.cash;
        $scope.modelTotal = s.total;
        angular.forEach(s.holdings, function (h) {
            var w = s.total ? h.value / s.total * 100 : 0;
            if (cashLike[String(h.ticker).toUpperCase()]) { cash += h.value; return; }   // cash variant
            list.push({ticker: h.ticker, name: h.name, price: h.price, modelQty: h.qty,
                       currentWeight: w, weight: Math.round(w * 100) / 100});
        });
        $scope.modelCash = cash;
        $scope.modelCashWeight = s.total ? cash / s.total * 100 : 0;
        list.sort(function (a, b) { return b.currentWeight - a.currentWeight; });
        return list;
    }

    $scope.loadComposite = function () {
        $scope.error = "";
        $scope.saveMessage = "";
        if (!$scope.selectedCompositeid) return;
        $http.get(urlBase + "/getrebalancedata/" + $scope.selectedCompositeid).then(function (response) {
            $scope.data = response.data;
            $scope.trades = [];
            buildModelStockList();
            $scope.targets = modelTargets();
            $scope.recalculate();
        }, function (response) {
            $scope.data = null;
            $scope.error = (response.data && response.data.error) ? response.data.error : "Could not load the composite.";
        });
    };

    function loadStocks() {
        if ($scope.stocks.length) return;
        $http.get("/public/api/getallstocks").then(function (response) {
            $scope.stocks = (response.data || []).filter(function (s) { return num(s.latestPrice) > 0; });
        });
    }

    $scope.togglePlayground = function () {
        if (!$scope.data) return;
        $scope.targets = modelTargets();      // start from the real model either way
        if ($scope.settings.usePlayground) loadStocks();
        $scope.recalculate();
    };

    // ---------------- What-if trades: trades typed on the model, mirrored in proportion in every client

    // stocks the model holds now (not cash): the sell list and the top of the buy list. Built once per load:
    // a list rebuilt on every refresh would keep Angular from settling.
    function buildModelStockList() {
        var list = [];
        if ($scope.data) {
            var s = summarise($scope.data.model), cashLike = cashLikeSet();
            angular.forEach(s.holdings, function (h) {
                if (!cashLike[String(h.ticker).toUpperCase()] && h.qty > 0) list.push(h);
            });
            list.sort(function (a, b) { return b.value - a.value; });
        }
        $scope.modelStockList = list;
    }
    $scope.modelStockList = [];

    // buy list: the model's own stocks first, then the stock list
    $scope.buyChoices = function (text) {
        var q = String(text || "").toLowerCase(), out = [], seen = {};
        function add(ticker, name, price) {
            if (seen[ticker] || out.length >= 12) return;
            if (q && (ticker + " " + name).toLowerCase().indexOf(q) < 0) return;
            seen[ticker] = true;
            out.push({ticker: ticker, shortName: name, latestPrice: price});
        }
        angular.forEach($scope.modelStockList, function (h) { add(h.ticker, h.name, h.price); });
        angular.forEach($scope.stocks, function (st) { add(st.ticker, st.shortName || st.ticker, num(st.latestPrice)); });
        return out;
    };

    // picking from the list fills in the price (CMP); it stays editable
    $scope.setTradeStock = function (stock) {
        if (stock && stock.ticker) $scope.newTrade.price = num(stock.latestPrice) || null;
    };
    $scope.sellStockChanged = function () {
        var t = $scope.newTrade;
        angular.forEach($scope.modelStockList, function (h) { if (h.ticker == t.sellTicker) t.price = h.price; });
    };

    $scope.newTradeSideChanged = function () {
        var t = $scope.newTrade;
        t.sellTicker = null;
        t.stockText = "";
        t.price = null;
        t.basis = t.side == 'SELL' ? 'pct' : 'proceeds';
        t.amount = t.side == 'SELL' ? 50 : 100;
    };

    $scope.addTrade = function () {
        var t = $scope.newTrade, ticker = "", name = "";
        $scope.tradeWarning = "";
        if (t.side == 'SELL') {
            angular.forEach($scope.modelStockList, function (h) {
                if (h.ticker == t.sellTicker) { ticker = h.ticker; name = h.name; }
            });
        } else if (t.stockText && typeof t.stockText == 'object') {
            ticker = t.stockText.ticker;
            name = t.stockText.shortName || ticker;
        } else if (t.stockText) {                      // a ticker typed in that is not in the list
            ticker = String(t.stockText).trim().toUpperCase();
            name = ticker;
        }
        if (!ticker) { $scope.tradeWarning = "Pick or type a stock first."; return; }
        if (!(num(t.amount) > 0)) { $scope.tradeWarning = "Enter an amount above zero."; return; }
        if (!(num(t.price) > 0)) { $scope.tradeWarning = "Enter the price for " + ticker + "."; return; }
        $scope.trades.push({side: t.side, ticker: ticker, name: name, price: num(t.price), basis: t.basis, amount: num(t.amount)});
        $scope.newTrade = {side: t.side, basis: t.basis, amount: t.amount};
        $scope.recalculate();
    };

    $scope.removeTrade = function (t) {
        $scope.trades.splice($scope.trades.indexOf(t), 1);
        $scope.recalculate();
    };

    $scope.basisLabel = function (t) {
        if (t.side == 'SELL') return t.basis == 'pct' ? t.amount + "% of holding" : t.amount + " shares";
        if (t.basis == 'proceeds') return t.amount + "% of sale proceeds";
        if (t.basis == 'value') return "₹" + Number(t.amount).toLocaleString('en-IN');
        return t.amount + " shares";
    };

    /*
     * The typed trades applied to one portfolio. ratio = portfolio value / model value scales share and rupee amounts;
     * a % of a holding is the portfolio's own holding, and "% of sale proceeds" is its own proceeds.
     * Sells first. Buys are paid from cash, then from the sale proceeds, then by selling cash-like ETFs; if that is
     * still not enough the buys are scaled down together. Cost (costPct) comes off sales and is added to buys.
     * Only the traded stocks (and any cash-like ETF sold to pay) get orders.
     */
    function mirror(portfolio, ratio, threshold) {
        var s = summarise(portfolio), cashLike = cashLikeSet(), c = num($scope.settings.costPct) / 100;
        var held = {}, liquid = [], liquidValue = 0;
        angular.forEach(s.holdings, function (h, ticker) {
            if (cashLike[String(ticker).toUpperCase()]) {
                liquid.push({ticker: ticker, name: h.name || ticker, qty: h.qty, value: h.value, price: h.price,
                             weight: s.total ? h.value / s.total * 100 : 0, target: null, order: null,
                             note: "cash equivalent", cashLike: true});
                liquidValue += h.value;
            } else held[ticker] = h;
        });
        var lines = [], byTicker = {}, perTrade = [], proceeds = 0;
        function line(ticker, name, price) {
            if (!byTicker[ticker]) {
                var h = held[ticker] || {qty: 0, value: 0};
                byTicker[ticker] = {ticker: ticker, name: h.name || name, qty: h.qty, value: h.value, price: price,
                                    weight: s.total ? h.value / s.total * 100 : 0, target: null, order: null, note: ""};
                lines.push(byTicker[ticker]);
            }
            return byTicker[ticker];
        }

        angular.forEach($scope.trades, function (t, i) {
            if (t.side != 'SELL') return;
            var h = held[t.ticker], have = h ? h.qty : 0, price = h && h.price > 0 ? h.price : t.price;
            var l = line(t.ticker, t.name, price);
            var q = t.basis == 'pct' ? Math.floor(have * t.amount / 100) : Math.min(have, Math.floor(t.amount * ratio));
            var full = have > 0 && q >= have;
            perTrade[i] = {qty: 0, value: 0, note: ""};
            if (q < 1) { perTrade[i].note = l.note = have > 0 ? "nothing to sell" : "not held"; return; }
            if (q * price < threshold && !full) { perTrade[i].note = l.note = "sell " + q + " skipped (below minimum)"; return; }
            l.order = {side: 'SELL', qty: q, value: q * price, price: price};
            perTrade[i] = {qty: q, value: q * price, note: ""};
            proceeds += q * price * (1 - c);
        });

        var buys = [], needed = 0;
        angular.forEach($scope.trades, function (t, i) {
            if (t.side != 'BUY') return;
            var price = num(t.price), l = line(t.ticker, t.name, price), q;
            if (t.basis == 'qty') q = Math.floor(t.amount * ratio);
            else q = Math.floor((t.basis == 'proceeds' ? proceeds * t.amount / 100 : t.amount * ratio) / (price * (1 + c)));
            perTrade[i] = {qty: 0, value: 0, note: ""};
            if (q < 1) { perTrade[i].note = l.note = "amount buys less than one share"; return; }
            buys.push({i: i, l: l, q: q, price: price});
            needed += q * price * (1 + c);
        });

        // pay for the buys: cash, sale proceeds, then cash-like ETFs (largest first, only what is short)
        var available = s.cash + proceeds, liquidSold = 0, before = s.cash + proceeds + liquidValue * (1 - c);
        liquid.sort(function (a, b) { return b.value - a.value; });
        angular.forEach(liquid, function (l) {
            var short = needed - available;
            if (short <= 0 || l.qty <= 0 || l.price <= 0) return;
            var q = Math.min(l.qty, Math.ceil(short / (l.price * (1 - c))));
            if (q < 1) return;
            l.order = {side: 'SELL', qty: q, value: q * l.price, price: l.price};
            l.note = "sold to pay for buys";
            liquidSold += q * l.price;
            available += q * l.price * (1 - c);
        });
        var shortfall = needed > available ? needed - before : 0, scaled = false;
        var factor = needed > available && needed > 0 ? Math.max(0, available) / needed : 1;
        var bought = 0;
        angular.forEach(buys, function (b) {
            var q = Math.floor(b.q * factor), v = q * b.price;
            if (factor < 1) scaled = true;
            if (q < 1 || v < threshold) {
                perTrade[b.i].note = b.l.note = q < 1 ? "buy skipped (not enough cash)" : "buy " + q + " skipped (below minimum)";
                return;
            }
            b.l.order = {side: 'BUY', qty: q, value: v, price: b.price};
            perTrade[b.i] = {qty: q, value: v, note: factor < 1 ? "scaled down to fit cash" : ""};
            bought += v * (1 + c);
        });

        var orders = [];
        angular.forEach(lines, function (l) { if (l.order && l.order.side == 'SELL') orders.push(l); });
        angular.forEach(liquid, function (l) { if (l.order) { orders.push(l); lines.push(l); } });
        angular.forEach(lines, function (l) { if (l.order && l.order.side == 'BUY') orders.push(l); });
        orders = orders.map(function (l) { return {side: l.order.side, qty: l.order.qty, ticker: l.ticker, name: l.name, value: l.order.value}; });

        var cash = s.cash + liquidValue;
        return {total: s.total, cash: cash, cashWeight: s.total ? cash / s.total * 100 : 0,
                cashAfter: cash - liquidSold * c + proceeds - bought, lines: lines, orders: orders,
                maxDrift: 0, scaled: scaled, shortfall: shortfall, perTrade: perTrade};
    }

    // the model's weights after its own trades, shown in the model table and against each client's lines
    function targetsAfter(res) {
        var s = summarise($scope.data.model), cashLike = cashLikeSet(), cash = s.cash, rows = {}, list = [];
        angular.forEach(s.holdings, function (h) {
            if (cashLike[String(h.ticker).toUpperCase()]) { cash += h.value; return; }
            rows[h.ticker] = {ticker: h.ticker, name: h.name, price: h.price, modelQty: h.qty, newQty: h.qty,
                              currentWeight: s.total ? h.value / s.total * 100 : 0};
        });
        $scope.modelTotal = s.total;
        $scope.modelCash = cash;
        $scope.modelCashWeight = s.total ? cash / s.total * 100 : 0;
        angular.forEach(res.lines, function (l) {
            if (l.cashLike || !l.order) return;
            var r = rows[l.ticker] || (rows[l.ticker] = {ticker: l.ticker, name: l.name, price: l.order.price,
                                                         modelQty: 0, newQty: 0, currentWeight: 0});
            r.newQty += l.order.side == 'BUY' ? l.order.qty : -l.order.qty;
        });
        var total = res.cashAfter;
        angular.forEach(rows, function (r) { total += r.newQty * r.price; });
        $scope.tradeTotalAfter = total;
        angular.forEach(rows, function (r) {
            if (r.newQty <= 0 && r.modelQty <= 0) return;
            r.weight = total ? r.newQty * r.price / total * 100 : 0;
            list.push(r);
        });
        list.sort(function (a, b) { return b.weight - a.weight || b.currentWeight - a.currentWeight; });
        return list;
    }

    function recalculateTrades() {
        var model = mirror($scope.data.model, 1, 0), modelTotal = summarise($scope.data.model).total;
        angular.forEach($scope.trades, function (t, i) {
            var r = model.perTrade[i] || {qty: 0, value: 0, note: ""};
            t.qty = r.qty; t.value = r.value; t.note = r.note;
        });
        $scope.targets = targetsAfter(model);
        $scope.tradeCashAfter = model.cashAfter;
        $scope.tradeOrders = model.orders;
        $scope.tradeWarning = model.shortfall > 0
            ? "The model's cash, including the cash-like ETFs, is short by about ₹" +
              Math.round(model.shortfall).toLocaleString('en-IN') + " for these buys, so they have been scaled down."
            : "";
        var target = {};
        angular.forEach($scope.targets, function (t) { target[t.ticker] = t.weight; });
        var sum = 0;
        angular.forEach($scope.targets, function (t) { sum += num(t.weight); });
        $scope.targetCashWeight = 100 - sum;
        return ($scope.data.clients || []).map(function (client) {
            var total = summarise(client).total;
            var r = mirror(client, modelTotal > 0 ? total / modelTotal : 0, num($scope.settings.threshold));
            angular.forEach(r.lines, function (l) {
                if (!l.cashLike) l.target = target[l.ticker] == null ? 0 : target[l.ticker];
            });
            return r;
        });
    }

    // the cash-like list decides what the model's cash is, so rebuild the model targets (playground edits restart)
    $scope.cashLikeChanged = function () {
        if (!$scope.data) return;
        buildModelStockList();
        $scope.targets = modelTargets();
        $scope.recalculate();
    };

    $scope.addTarget = function (stock) {
        $scope.newStock = "";
        if (!stock) return;
        for (var i = 0; i < $scope.targets.length; i++) {
            if ($scope.targets[i].ticker == stock.ticker) return;
        }
        $scope.targets.push({ticker: stock.ticker, name: stock.shortName || stock.ticker, price: num(stock.latestPrice),
                             modelQty: 0, currentWeight: 0, weight: 0});
        $scope.recalculate();
    };

    $scope.removeTarget = function (t) {
        $scope.targets.splice($scope.targets.indexOf(t), 1);
        $scope.recalculate();
    };

    /*
     * Orders for one portfolio against the target weights.
     *  - target value = portfolio value (cash included) x target weight
     *  - a stock the target does not hold is sold in full, whatever the amount
     *  - other trades below the minimum are skipped
     *  - cost (costPct of trade value) is taken from sells' proceeds and added to buys; if buys need more cash
     *    than there is, they are scaled down together
     */
    function plan(portfolio, threshold) {
        var s = summarise(portfolio), c = num($scope.settings.costPct) / 100, cashLike = cashLikeSet();
        var byTicker = {}, lines = [], tickers = [], liquid = [], liquidValue = 0;
        angular.forEach($scope.targets, function (t) { byTicker[t.ticker] = t; tickers.push(t.ticker); });
        angular.forEach(s.holdings, function (h, ticker) {
            if (cashLike[String(ticker).toUpperCase()]) {
                var l = {ticker: ticker, name: h.name || ticker, qty: h.qty, value: h.value, price: h.price,
                         weight: s.total ? h.value / s.total * 100 : 0, target: null, order: null,
                         note: "cash equivalent", cashLike: true};
                liquid.push(l);
                liquidValue += h.value;
                return;
            }
            if (!byTicker[ticker]) tickers.push(ticker);
        });

        var sells = 0, buys = [];
        angular.forEach(tickers, function (ticker) {
            var h = s.holdings[ticker] || {qty: 0, value: 0, price: 0}, t = byTicker[ticker];
            var price = h.price > 0 ? h.price : (t ? num(t.price) : 0);
            var w = t ? num(t.weight) : 0;
            var line = {ticker: ticker, name: h.name || (t && t.name) || ticker, qty: h.qty, value: h.value,
                        weight: s.total ? h.value / s.total * 100 : 0, target: w, order: null, note: ""};
            if (h.qty <= 0 && w <= 0) return;
            lines.push(line);
            if (price <= 0) { line.note = "no price"; return; }

            if (w <= 0) {                                   // not in the model: sell everything
                line.order = {side: 'SELL', qty: h.qty, value: h.qty * price};
                sells += line.order.value;
                return;
            }
            var diff = s.total * w / 100 - h.value;
            var qty = Math.floor(Math.abs(diff) / price);
            if (diff < 0) qty = Math.min(qty, h.qty);
            var value = qty * price;
            if (qty < 1 || value < threshold) {
                if (qty >= 1) line.note = (diff < 0 ? "sell " : "buy ") + qty + " skipped (below minimum)";
                return;
            }
            line.order = {side: diff < 0 ? 'SELL' : 'BUY', qty: qty, value: value, price: price};
            if (diff < 0) sells += value; else buys.push(line);
        });

        var available = s.cash + sells * (1 - c), needed = 0, scaled = false, liquidSold = 0;
        angular.forEach(buys, function (l) { needed += l.order.value * (1 + c); });
        // pay for buys from the cash-like ETFs, largest first, selling only what is short
        liquid.sort(function (a, b) { return b.value - a.value; });
        angular.forEach(liquid, function (l) {
            var short = needed - available;
            if (short <= 0 || l.qty <= 0 || l.price <= 0) return;
            var q = Math.min(l.qty, Math.ceil(short / (l.price * (1 - c))));
            if (q < 1) return;
            l.order = {side: 'SELL', qty: q, value: q * l.price};
            l.note = "";
            liquidSold += l.order.value;
            available += l.order.value * (1 - c);
        });
        if (needed > available && needed > 0) {
            var factor = Math.max(0, available) / needed;
            scaled = true;
            angular.forEach(buys, function (l) {
                var q = Math.floor(l.order.qty * factor), v = q * l.order.price;
                if (q < 1 || v < threshold) {
                    l.note = "buy skipped (not enough cash)";
                    l.order = null;
                } else {
                    l.order.qty = q;
                    l.order.value = v;
                }
            });
        }
        var bought = 0;
        angular.forEach(buys, function (l) { if (l.order) bought += l.order.value * (1 + c); });

        var orders = [], maxDrift = 0;
        angular.forEach(liquid, function (l) {
            lines.push(l);
            if (l.order) orders.push({side: 'SELL', qty: l.order.qty, name: l.name, value: l.order.value});
        });
        angular.forEach(lines, function (l) {
            if (l.cashLike) return;
            maxDrift = Math.max(maxDrift, Math.abs(l.weight - l.target));
            if (l.order) orders.push({side: l.order.side, qty: l.order.qty, ticker: l.ticker, name: l.name, value: l.order.value});
        });
        orders.sort(function (a, b) { return a.side == b.side ? b.value - a.value : (a.side == 'SELL' ? -1 : 1); });
        lines.sort(function (a, b) {
            return (a.cashLike ? 1 : 0) - (b.cashLike ? 1 : 0) || num(b.target) - num(a.target) || b.value - a.value;
        });
        var cash = s.cash + liquidValue;
        return {total: s.total, cash: cash, cashWeight: s.total ? cash / s.total * 100 : 0,
                cashAfter: cash + (sells + liquidSold) * (1 - c) - bought - liquidSold, lines: lines, orders: orders,
                maxDrift: maxDrift, scaled: scaled};
    }

    $scope.recalculate = function () {
        if (!$scope.data) return;
        var planned;
        if ($scope.mode == 'trades') {
            planned = recalculateTrades();
        } else {
            var sum = 0;
            angular.forEach($scope.targets, function (t) { sum += num(t.weight); });
            $scope.targetCashWeight = 100 - sum;
            planned = ($scope.data.clients || []).map(function (client) { return plan(client, num($scope.settings.threshold)); });
        }

        var previous = {};
        angular.forEach($scope.results, function (r) { previous[r.memberid + '-' + r.portfolioid] = r; });
        $scope.results = ($scope.data.clients || []).map(function (client, i) {
            var r = planned[i];
            var old = previous[client.memberid + '-' + client.portfolioid];
            r.memberid = client.memberid;
            r.portfolioid = client.portfolioid;
            r.name = client.name;
            r.moslCode = client.moslCode;
            r.include = old ? old.include : true;
            r.open = old ? old.open : false;
            return r;
        });
        // the model's own orders, for the playground; no minimum so the model follows the new weights exactly
        $scope.modelOrders = $scope.mode == 'trades' ? $scope.tradeOrders
            : ($scope.settings.usePlayground ? plan($scope.data.model, 0).orders : []);
        $scope.buildText();
    };

    $scope.buildText = function () {
        var lines = [];
        angular.forEach($scope.results, function (r) {
            if (!r.include) return;
            angular.forEach(r.orders, function (o) {
                lines.push("For Client ID: " + (r.moslCode || r.memberid) + " Name: " + r.name + ", Please " +
                           o.side + " " + o.qty + " shares of " + o.name);
            });
        });
        $scope.lineCount = lines.length;
        $scope.instructionText = lines.join("\n");
    };

    $scope.copyText = function () {
        var area = document.querySelector('.gt-text');
        area.select();
        try { document.execCommand('copy'); } catch (e) { /* the text stays selected for Ctrl+C */ }
    };

    $scope.saveText = function () {
        $scope.saveMessage = "";
        $http.post(urlBase + "/savetransactionstext", {text: $scope.instructionText}).then(function (response) {
            $scope.saveMessage = "Saved " + $scope.lineCount + " line(s) to " + response.data.file;
        }, function (response) {
            $scope.error = (response.data && response.data.error) ? response.data.error : "Could not save the file.";
        });
    };
});
