/*
 * /adviser/cashflows: money in / out per portfolio (portfolio_cashflow), with days whose value jumped and no flow
 * is recorded. Writes go through /adviser/api/addcashflow and /deletecashflow (local DB plus a SQL file).
 */
var module = angular.module('CashflowManagement', []);

module.controller('CashflowController', function ($scope, $http) {
    var urlBase = "/adviser/api";
    $scope.data = {groups: []};
    $scope.onlyFlagged = false;
    $scope.threshold = Number(sessionStorage.getItem("cashflows.threshold")) || 10;
    $scope.search = "";
    $scope.open = null;        // "memberid/portfolioid" of the open row
    $scope.form = {};
    $scope.busy = false;
    $scope.loading = true;
    $scope.ui = {removing: null};

    function key(r) { return r.memberid + "/" + r.portfolioid; }

    function load() {
        $scope.loading = true;
        $http.get(urlBase + "/getcashflows", {params: {threshold: $scope.threshold}}).then(function (response) {
            $scope.data = response.data || {groups: []};
            $scope.loading = false;
        }, function (response) {
            $scope.loading = false;
            $scope.error = "Could not load the portfolios (status " + response.status + ").";
        });
    }
    load();

    $scope.reload = function () {
        sessionStorage.setItem("cashflows.threshold", String($scope.threshold));
        load();
    };

    $scope.visible = function (g) {
        var q = ($scope.search || "").toLowerCase();
        return (g.all || []).filter(function (r) {
            if ($scope.onlyFlagged && !(r.flags && r.flags.length)) return false;
            if (!q) return true;
            return (String(r.name) + " " + String(r.moslCode) + " " + r.memberid).toLowerCase().indexOf(q) >= 0;
        });
    };

    $scope.isOpen = function (r) { return $scope.open === key(r); };

    function blankForm() {
        var d = $scope.data.processingDate ? new Date($scope.data.processingDate + "T00:00:00") : new Date();
        return {date: d, type: "OUT", amount: null, description: ""};
    }

    $scope.toggle = function (r) {
        if ($scope.isOpen(r)) { $scope.open = null; return; }
        $scope.open = key(r);
        $scope.form = blankForm();
        $scope.ui = {removing: null};
        $scope.message = "";
        $scope.error = "";
    };

    $scope.useFlag = function (f) {
        $scope.form = {
            date: new Date(f.date + "T00:00:00"),
            type: f.type,
            amount: f.suggested,
            description: f.type === "OUT" ? "Withdrawal (entered later)" : "Addition (entered later)"
        };
    };

    function isoDate(d) {
        if (!d) return "";
        var m = d.getMonth() + 1, day = d.getDate();
        return d.getFullYear() + "-" + (m < 10 ? "0" : "") + m + "-" + (day < 10 ? "0" : "") + day;
    }

    function done(text) {
        return function (response) {
            $scope.busy = false;
            $scope.ui = {removing: null};
            $scope.error = "";
            $scope.message = text + " Run this file in Workbench on the other laptop: " + response.data.file;
            $scope.form = blankForm();
            load();
        };
    }

    function failed(response) {
        $scope.busy = false;
        $scope.error = (response.data && response.data.error) ? response.data.error :
            "Could not save (status " + response.status + ").";
    }

    $scope.save = function (r) {
        if (!$scope.form.date || !$scope.form.amount) {
            $scope.error = "Please give the date and the amount.";
            return;
        }
        $scope.busy = true;
        $scope.message = "";
        var body = {
            memberid: String(r.memberid), portfolioid: String(r.portfolioid), date: isoDate($scope.form.date),
            type: $scope.form.type, amount: String($scope.form.amount), description: $scope.form.description || ""
        };
        var who = r.model ? "the model portfolio" : r.name;
        $http.post(urlBase + "/addcashflow", body).then(
            done("Saved money " + (body.type === "IN" ? "in" : "out") + " of " + body.amount + " on " + body.date + " for " + who + "."),
            failed);
    };

    $scope.remove = function (r, c) {
        $scope.busy = true;
        $scope.message = "";
        $http.post(urlBase + "/deletecashflow", {memberid: String(r.memberid), portfolioid: String(r.portfolioid), date: c.date}).then(
            done("Removed the cash flow on " + c.date + "."), failed);
    };
});
