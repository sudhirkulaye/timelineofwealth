var module = angular.module('GeneratePDFReportManagement', ['ui.bootstrap','angular.filter']);

module.controller('GeneratePDFReportController', function($scope, $http, $filter, $locale) {
    var urlBase="/adviser/api";
    $scope.clients = [];
    $scope.closing = {};          // the client being closed: {memberid, date, busy}
    $scope.closeMessage = "";
    $scope.closeError = "";

    showRecords();

    function showRecords(){
        $http.get(urlBase + "/getpmsclients").
            then(function (response) {
                $scope.clients = (response && response.data) ? response.data : [];
            });
    }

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
        $scope.closing = {memberid: client.memberid, date: today(), busy: false};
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
        var name = client.firstName + " " + client.lastName + " (" + client.moslCode + ")";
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
