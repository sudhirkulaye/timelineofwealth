var module = angular.module('GeneratePDFReportManagement', ['ui.bootstrap','angular.filter']);

module.controller('GeneratePDFReportController', function($scope, $http, $filter, $locale) {
    var urlBase="/adviser/api";
    $scope.groups = [];          // composites, each {name, model, rows}
    $scope.saving = false;
    $scope.saveResult = null;
    $scope.saveError = "";
    $scope.closing = {};          // the client being closed: {memberid, date, busy}
    $scope.closeMessage = "";
    $scope.closeError = "";

    showRecords();

    function showRecords(){
        $http.get(urlBase + "/getpdfportfolios").
            then(function (response) {
                $scope.groups = (response && response.data) ? response.data : [];
            });
    }

    $scope.totalPortfolios = function() {
        var n = 0;
        angular.forEach($scope.groups, function(g) { n += (g.model ? 1 : 0) + g.rows.length; });
        return n;
    };

    $scope.saveFailures = function() {
        var n = 0;
        if ($scope.saveResult) angular.forEach($scope.saveResult.results, function(r) { if (r.error) n++; });
        return n;
    };

    $scope.saveAll = function() {
        $scope.saving = true;
        $scope.saveError = "";
        $scope.saveResult = null;
        $http.post(urlBase + "/generateallportfoliopdfs", {}).
            then(function (response) {
                $scope.saving = false;
                if (response.data.error) $scope.saveError = response.data.error;
                else $scope.saveResult = response.data;
            }, function (response) {
                $scope.saving = false;
                $scope.saveError = "Could not save the statements (status " + response.status + ").";
            });
    };

    function today() {
        var d = new Date();
        d.setHours(0, 0, 0, 0);
        return d;
    }

    function isoDate(d) {
        var m = d.getMonth() + 1, day = d.getDate();
        return d.getFullYear() + "-" + (m < 10 ? "0" : "") + m + "-" + (day < 10 ? "0" : "") + day;
    }

    $scope.startClose = function(client) {
        $scope.closing = {memberid: client.memberid, portfolioid: client.portfolioid, date: today(), busy: false};
        $scope.closeMessage = "";
        $scope.closeError = "";
    };

    $scope.cancelClose = function() {
        $scope.closing = {};
    };

    $scope.confirmClose = function(client) {
        if (!$scope.closing.date) {
            $scope.closeError = "Please pick the close date.";
            return;
        }
        var name = client.name + " (" + client.moslCode + ")";
        var dateText = isoDate($scope.closing.date);
        // no window.confirm: some browsers (like the app's built-in one) block popups; the row itself
        // already asks for the date and a second click on "Confirm close"
        $scope.closing.busy = true;
        $http.post(urlBase + "/closeclient", {memberid: String(client.memberid), closeDate: dateText}).
            then(function (response) {
                $scope.closing = {};
                $scope.closeError = "";
                $scope.closeMessage = "Closed " + name + " on " + dateText +
                        ". Run this file in Workbench on the other laptop: " + response.data.file;
                showRecords();
            }, function (response) {
                $scope.closing.busy = false;
                $scope.closeError = (response.data && response.data.error) ? response.data.error :
                        "Could not close the client (status " + response.status + ").";
            });
    };
});
