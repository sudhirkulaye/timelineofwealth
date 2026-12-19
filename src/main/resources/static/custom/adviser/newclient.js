/*
 * /adviser/newclient: new PMS client (login, member, MOSL code, optional first portfolio) and new portfolio for an
 * existing client. Both write the local DB and save a SQL file for the other laptop (/adviser/api/createclient, /createportfolio).
 */
var module = angular.module('NewClientManagement', []);

module.controller('NewClientController', function ($scope, $http) {
    var urlBase = "/adviser/api";
    $scope.setup = {composites: [], clients: []};
    $scope.busy = false;

    function today() {
        var d = $scope.setup.processingDate ? new Date($scope.setup.processingDate + "T00:00:00") : new Date();
        d.setHours(0, 0, 0, 0);
        return d;
    }
    function blankClient() {
        return {email: "", firstName: "", lastName: "", gender: "M", relationship: "Self", cellno: "", birthDate: null,
            moslCode: "", withPortfolio: true, compositeid: null, startDate: today(), startingCash: null};
    }
    function blankPortfolio() {
        return {memberid: null, compositeid: null, startDate: today(), startingCash: null};
    }
    function isoDate(d) {
        if (!d) return "";
        var m = d.getMonth() + 1, day = d.getDate();
        return d.getFullYear() + "-" + (m < 10 ? "0" : "") + m + "-" + (day < 10 ? "0" : "") + day;
    }

    function load(reset) {
        $http.get(urlBase + "/getclientsetup").then(function (response) {
            $scope.setup = response.data || {composites: [], clients: []};
            if (reset) {
                $scope.c = blankClient();
                $scope.p = blankPortfolio();
            }
        }, function (response) {
            $scope.error = "Could not load the composites and clients (status " + response.status + ").";
        });
    }
    $scope.c = blankClient();
    $scope.p = blankPortfolio();
    load(true);

    $scope.chosenClient = function () {
        return ($scope.setup.clients || []).filter(function (x) { return x.memberid === $scope.p.memberid; })[0];
    };

    function done(text) {
        return function (response) {
            $scope.busy = false;
            $scope.error = "";
            $scope.message = text + " Run this file in Workbench on the other laptop: " + response.data.file;
            load(true);
        };
    }
    function failed(response) {
        $scope.busy = false;
        $scope.message = "";
        $scope.error = (response.data && response.data.error) ? response.data.error : "Could not save (status " + response.status + ").";
    }

    $scope.createClient = function () {
        var c = $scope.c;
        if (c.withPortfolio && (!c.compositeid || !c.startDate || !c.startingCash)) {
            $scope.error = "For the first portfolio, choose the composite, start date and starting cash (or untick it).";
            return;
        }
        $scope.busy = true;
        var body = {
            email: c.email, firstName: c.firstName, lastName: c.lastName, gender: c.gender, relationship: c.relationship,
            cellno: c.cellno || "", birthDate: isoDate(c.birthDate), moslCode: c.moslCode,
            compositeid: c.withPortfolio ? String(c.compositeid) : "",
            startDate: c.withPortfolio ? isoDate(c.startDate) : "", startingCash: c.withPortfolio ? String(c.startingCash) : ""
        };
        $http.post(urlBase + "/createclient", body).then(
            done("Created client " + c.firstName + " " + c.lastName + " (" + c.moslCode + ")" + (c.withPortfolio ? " with portfolio 1." : ".")),
            failed);
    };

    $scope.createPortfolio = function () {
        var p = $scope.p, who = $scope.chosenClient();
        $scope.busy = true;
        $http.post(urlBase + "/createportfolio", {
            memberid: String(p.memberid), compositeid: String(p.compositeid),
            startDate: isoDate(p.startDate), startingCash: String(p.startingCash)
        }).then(done("Created portfolio " + (who ? who.nextPortfolioid : "") + " for " + (who ? who.name : "the client") + "."), failed);
    };
});
