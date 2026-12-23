var module = angular.module('IndexStatsManagement', ['angular.filter']);

module.controller('IndexStatController', function($scope, $http, $filter) {
    var urlBase = "/public/api";
    $scope.indexStatRecords = [];
    $scope.indexConsolidatedStatistics = [];
    $scope.indexMonthlyReturns = [];
    $scope.yearFilter = 1;
    $scope.months = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec'];

    // soft green / red cell backgrounds for the calendar-returns table (value is a fraction)
    $scope.heat = function (value) {
        if (value == null || isNaN(value)) return {};
        var a = Math.min(Math.abs(value) / 0.08, 1) * 0.30 + 0.05;
        return { 'background-color': value >= 0 ? 'rgba(27,175,122,' + a.toFixed(2) + ')' : 'rgba(208,59,59,' + a.toFixed(2) + ')' };
    };

    $http.get(urlBase + "/getindexmonthlyreturns/NIFTY").then(function (response) {
        // the data starts on 30 Dec 1999, so 1999 has no returns: leave out a year without any
        $scope.indexMonthlyReturns = ((response && response.data) || []).filter(function (r) {
            return $scope.months.some(function (m) { return r[m + 'Return']; });
        });
    });
    $http.get(urlBase + "/getindexvaluation").then(function (response) {
        $scope.indexStatRecords = (response && response.data) || [];
        drawChart();
    });
    $http.get(urlBase + "/getindexstatistics").then(function (response) {
        $scope.indexConsolidatedStatistics = (response && response.data) || [];
    });

    // bell curve: how often each level of return occurred over every 1, 3, 5 or 10-year period of the chosen index
    $scope.indexes = [];
    $scope.pick = { ticker: 'NIFTY' };
    var bellYears = 10;
    $scope.setBell = function (y) {
        var periods = $scope.bellIndex.periods;
        $scope.bell = periods.filter(function (d) { return d.years === y; })[0] || periods[periods.length - 1];
        bellYears = y; // kept when another index has no such period
        if (window.TwChart) TwChart.bell('n50-bell', $scope.bell);
        drawRolling($scope.bellIndex.ticker, $scope.bell);
    };
    // the same returns over time, against the average and the +/- 1 std dev band
    var rolling = {};
    function drawRolling(ticker, d) {
        var key = ticker + d.years;
        if (!rolling[key]) {
            $http.get(urlBase + "/getindexrollingreturns", { params: { index: ticker, years: d.years } }).then(function (response) {
                rolling[key] = response.data;
                if (rolling[key].dates && $scope.bellIndex.ticker === ticker && $scope.bell === d) drawRolling(ticker, d);
            });
            return;
        }
        TwChart.band('n50-rolling', {
            labels: rolling[key].dates, data: rolling[key].returns, name: d.years + '-year return', mean: d.mean, sd: d.sd,
            fmt: function (v, axis) { return Number(v).toFixed(axis ? 0 : 1) + '%'; }
        }, 260);
    }
    $scope.setIndex = function (ticker) {
        $scope.bellIndex = $scope.indexes.filter(function (i) { return i.ticker === ticker; })[0];
        if ($scope.bellIndex) $scope.setBell(bellYears);
    };
    $scope.span = function (from, to) { return TwChart.dShort(from) + ' to ' + TwChart.dShort(to); };
    // the data starts on the last trading day of 1999: that is "since 2000"
    $scope.year = function (from) { return from.slice(5, 7) === '12' ? +from.slice(0, 4) + 1 : from.slice(0, 4); };
    $http.get(urlBase + "/getindexreturndistribution").then(function (response) {
        $scope.indexes = (response && response.data) || [];
        $scope.setIndex($scope.pick.ticker);
        // links such as #valuation: the browser jumped before the charts above it had their height
        if (location.hash) setTimeout(function () { $scope.go(location.hash.slice(1)); }, 600);
    });

    // all indices over the same years, for the holding period chosen above
    $scope.compare = [];
    $http.get(urlBase + "/getindexcomparison").then(function (response) { $scope.compare = (response && response.data) || []; });
    $scope.period = function (index) { return index.periods.filter(function (d) { return d.years === $scope.bell.years; })[0]; };
    $scope.monthYear = function (from) { return $filter('date')(new Date(from), 'MMMM yyyy'); };
    $scope.go = function (id) {
        var el = document.getElementById(id);
        if (el) window.scrollTo({ top: el.getBoundingClientRect().top + window.pageYOffset - 80, behavior: 'smooth' }); // below the top bar
    };

    $scope.setYears = function (y) { $scope.yearFilter = y; drawChart(); };

    // lastUpdated arrives as [yyyy, m, d] (or an ISO string)
    $scope.updated = function () {
        var s = $scope.indexConsolidatedStatistics[0], u = s && s.lastUpdated;
        if (!u) return '';
        var d = Array.isArray(u) ? new Date(u[0], u[1] - 1, u[2]) : new Date(u);
        return isNaN(d) ? String(u) : $filter('date')(d, 'd MMM yyyy');
    };

    // daily points for the last year, weekly (Fridays) before that, as before
    function drawChart() {
        var recs = $scope.indexStatRecords;
        if (!recs || !recs.length || !window.TwChart) return;
        var filterDate = new Date(), oneYear = new Date();
        filterDate.setDate(filterDate.getDate() - $scope.yearFilter * 365);
        oneYear.setDate(oneYear.getDate() - 365);
        var dates = [], pe = [], value = [];
        recs.forEach(function (r) {
            var d = new Date(r.key.date);
            if (d <= filterDate) return;
            if (d > oneYear || d.getDay() === 5) {
                dates.push($filter('date')(d, 'yyyy-MM-dd'));
                pe.push(r.pe);
                value.push(r.value);
            }
        });
        TwChart.line('n50-pe-chart', {
            labels: dates,
            series: [
                { name: 'Trailing PE', data: pe, color: 0 },
                { name: 'NIFTY 50', data: value, axis: 1, index: true }
            ],
            yName: 'PE (x)', y2Name: 'Index',
            yFmt: function (v) { return Number(v).toFixed(1) + 'x'; },
            y2Fmt: function (v) { return TwChart.num(v, 0); },
            measure: 'value', height: 380
        });
    }
});
