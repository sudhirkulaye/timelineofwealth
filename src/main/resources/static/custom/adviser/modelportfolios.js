var module = angular.module('ModelPortfoliosManagement', ['ui.bootstrap','angular.filter']);

// Composites with their model portfolio's real holdings; a composite without one can create it.
module.controller('ModelPortfoliosController', function($scope, $http) {
    $scope.models = [];
    $scope.loaded = false;
    $scope.message = "";

    function isoDate(d) {
        var m = d.getMonth() + 1, day = d.getDate();
        return d.getFullYear() + "-" + (m < 10 ? "0" : "") + m + "-" + (day < 10 ? "0" : "") + day;
    }

    // Suggest the composite's own portfolio number unless another composite already uses it on that member;
    // then the next free number.
    function suggestPortfolioid(model) {
        var used = {}, max = 0;
        angular.forEach($scope.models, function(m) {
            if (m !== model && m.modelStatus != 'Missing' && m.modelMemberid == model.modelMemberid) {
                used[m.modelPortfolioid] = true;
                max = Math.max(max, m.modelPortfolioid);
            }
        });
        return (model.modelPortfolioid > 0 && !used[model.modelPortfolioid]) ? model.modelPortfolioid : max + 1;
    }

    function load() {
        $http.get("/adviser/api/getmodelportfolios").
            then(function (response) {
                $scope.models = (response && response.data) ? response.data : [];
                angular.forEach($scope.models, function(model) {
                    if (model.modelStatus == 'Missing') {
                        var today = new Date();
                        today.setHours(0, 0, 0, 0);
                        model.form = {modelMemberid: model.modelMemberid, modelPortfolioid: suggestPortfolioid(model),
                                      startDate: today, startingCash: 1000000, busy: false, error: ""};
                    }
                });
                $scope.loaded = true;
            }, function () {
                $scope.loaded = true;
            });
    }
    load();

    $scope.createModel = function(model) {
        var f = model.form;
        f.busy = true;
        f.error = "";
        $http.post("/adviser/api/createmodelportfolio", {
                compositeid: String(model.compositeid), modelMemberid: String(f.modelMemberid),
                modelPortfolioid: String(f.modelPortfolioid), startDate: isoDate(f.startDate),
                startingCash: String(f.startingCash)}).
            then(function (response) {
                $scope.message = "Created the model portfolio for " + model.name +
                        ". Run this file in Workbench on the other laptop: " + response.data.file;
                load();
            }, function (response) {
                f.busy = false;
                f.error = (response.data && response.data.error) ? response.data.error :
                        "Could not create the model portfolio (status " + response.status + ").";
            });
    };

    $scope.benchmarks = [];
    $scope.newComposite = {name: "", description: "", benchmarkid: null, busy: false, error: ""};
    $http.get("/adviser/api/getbenchmarks").then(function (response) {
        $scope.benchmarks = (response && response.data) ? response.data : [];
    });

    $scope.createComposite = function() {
        var c = $scope.newComposite;
        c.busy = true;
        c.error = "";
        $http.post("/adviser/api/createcomposite", {name: c.name, description: c.description || "",
                benchmarkid: String(c.benchmarkid)}).
            then(function (response) {
                $scope.message = "Added composite " + c.name + ". Create its model portfolio below. " +
                        "Run this file in Workbench on the other laptop: " + response.data.file;
                $scope.newComposite = {name: "", description: "", benchmarkid: null, busy: false, error: ""};
                load();
            }, function (response) {
                c.busy = false;
                c.error = (response.data && response.data.error) ? response.data.error :
                        "Could not add the composite (status " + response.status + ").";
            });
    };

    $scope.deleteComposite = function(model) {
        model.deleteBusy = true;
        model.deleteError = "";
        $http.post("/adviser/api/deletecomposite", {compositeid: String(model.compositeid)}).
            then(function (response) {
                $scope.message = "Deleted composite " + model.name +
                        ". Run this file in Workbench on the other laptop: " + response.data.file;
                load();
            }, function (response) {
                model.deleteBusy = false;
                model.deleteError = (response.data && response.data.error) ? response.data.error :
                        "Could not delete the composite (status " + response.status + ").";
            });
    };

    $scope.total = function(model, field) {
        var sum = 0;
        angular.forEach(model.holdings, function(h) { sum += Number(h[field] || 0); });
        return sum;
    };
});
