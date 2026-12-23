package com.timelineofwealth.service;

import com.timelineofwealth.entities.IndexStatistics;
import com.timelineofwealth.entities.IndexValuation;
import com.timelineofwealth.repositories.IndexValuationRepository;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How often an index gave each level of return over every 1, 3, 5 and 10-year holding period (the "bell curve" on
 * /public/nifty50stats). Same method as JupyterProjects\Index&amp;StockReturns\IndexReturns.ipynb: for every trading
 * day, the return from the last trading day on or before the same date N years earlier, as a % a year.
 */
@Service
public class IndexReturnDistributionService {

    private static final int[] YEARS = {1, 3, 5, 10};
    /** Width of a bar in % points: the first that needs at most 34 bars (short periods are spread much wider). */
    private static final int[] BAR_WIDTHS = {1, 2, 5, 10, 20, 50};
    /** ticker in index_valuation, name on the page. An index without enough current history is left out.
     *  NIFTY200 is not listed: some of its values around 1-8 Apr 2021 look like NIFTY 50 values; add it once corrected. */
    private static final String[][] INDEXES = {
            {"NIFTY", "NIFTY 50"}, {"BSEMidCap", "BSE MidCap"}, {"BSESmallCap", "BSE SmallCap"}
    };
    /** Fewest periods worth drawing: about two years of end dates. */
    private static final int MIN_PERIODS = 500;
    /** The start value may be a few days old (holidays), but not come from the other side of a hole in the data. */
    private static final int MAX_GAP_DAYS = 15;

    private final IndexValuationRepository repository;

    private final Map<String, IndexReturns> cache = new HashMap<>();

    public IndexReturnDistributionService(IndexValuationRepository repository) {
        this.repository = repository;
    }

    public static class IndexReturns {
        public String ticker, name, lastDate;
        /** One entry per holding period, 1 year first. */
        public List<Distribution> periods = new ArrayList<>();
        private double lastValue;
        private List<LocalDate> dates;
        private List<Double> values;
        /** Trailing PE over the last 1, 3, 5, 10 years and the whole history (key 0). */
        private final Map<Integer, PeStats> pe = new HashMap<>();
    }

    /** All returns are % a year (12.6 = 12.6% a year). */
    public static class Distribution {
        public int years;
        public int periods;
        public double mean, median, sd, min, max, latest;
        /** % of periods that made money, and % of periods with a lower return than the latest one. */
        public double positivePct, belowLatestPct;
        /** Start and end of the worst, best and latest periods, and the first day of the data (yyyy-MM-dd). */
        public String minFrom, minTo, maxFrom, maxTo, latestFrom, latestTo, dataFrom;
        public int barWidth;
        public List<Bar> bars = new ArrayList<>();
        /** The return at the end of every week, for the chart over time; sent by its own feed. */
        private final List<String> weekDates = new ArrayList<>();
        private final List<Double> weekReturns = new ArrayList<>();
    }

    /** Return over the holding period, week by week. */
    public static class Rolling {
        public List<String> dates;
        public List<Double> returns;
    }

    private static class PeStats {
        double current, mean, median, min, max;
    }

    /** Share of periods (in %) with a return from "from" up to, but not including, "to". */
    public static class Bar {
        public int from, to;
        public double pct;
    }

    /** Every index with enough history, NIFTY 50 first. */
    public List<IndexReturns> all() {
        List<IndexReturns> result = new ArrayList<>();
        LocalDate newest = null;
        for (String[] index : INDEXES) {
            IndexReturns r = returns(index[0], index[1]);
            if (r == null || r.periods.isEmpty()) continue;
            LocalDate last = LocalDate.parse(r.lastDate);
            if (newest == null) newest = last;
            if (last.isBefore(newest.minusDays(30))) continue; // no longer updated
            result.add(r);
        }
        return result;
    }

    public List<Distribution> nifty() {
        IndexReturns r = returns(INDEXES[0][0], INDEXES[0][1]);
        return r == null ? Collections.emptyList() : r.periods;
    }

    /**
     * The same figures for every index over the same years: from the first day that all of them have data. The indices
     * start in different years, so their full histories cannot be compared. Without the bars.
     */
    public List<IndexReturns> comparison() {
        List<IndexReturns> indexes = all(), result = new ArrayList<>();
        LocalDate start = LocalDate.MIN;
        for (IndexReturns r : indexes) if (r.dates.get(0).isAfter(start)) start = r.dates.get(0);
        for (IndexReturns r : indexes) {
            int first = 0;
            while (r.dates.get(first).isBefore(start)) first++;
            IndexReturns c = new IndexReturns();
            c.ticker = r.ticker;
            c.name = r.name;
            c.lastDate = r.lastDate;
            for (int years : YEARS) {
                Distribution d = compute(r.dates.subList(first, r.dates.size()), r.values.subList(first, r.values.size()), years);
                if (d == null) continue;
                d.bars = Collections.emptyList();
                c.periods.add(d);
            }
            result.add(c);
        }
        return result;
    }

    /** Week-by-week returns of one index and holding period; null when there are none. */
    public Rolling rolling(String ticker, int years) {
        for (IndexReturns r : all()) {
            if (!r.ticker.equals(ticker)) continue;
            for (Distribution d : r.periods) {
                if (d.years != years) continue;
                Rolling result = new Rolling();
                result.dates = d.weekDates;
                result.returns = d.weekReturns;
                return result;
            }
        }
        return null;
    }

    /**
     * The rows of index_statistics with the figures recalculated from the daily values. The stored return figures skip
     * every period whose start date was a holiday, and the stored PE figures have not been updated since 29 Sep 2023.
     */
    public List<IndexStatistics> refresh(List<IndexStatistics> stored) {
        List<IndexStatistics> result = new ArrayList<>();
        for (IndexStatistics row : stored) {
            IndexStatistics copy = new IndexStatistics(); // never change the row itself: it could be saved
            BeanUtils.copyProperties(row, copy);
            for (String[] index : INDEXES) {
                IndexReturns r = index[0].equals(row.getTicker()) ? returns(index[0], index[1]) : null;
                if (r == null) continue;
                BeanWrapperImpl bean = new BeanWrapperImpl(copy);
                for (Distribution d : r.periods) {
                    String y = d.years + "yr";
                    bean.setPropertyValue("meanReturns" + y, scaled(d.mean / 100, 4));
                    bean.setPropertyValue("medianReturns" + y, scaled(d.median / 100, 4));
                    bean.setPropertyValue("standardDeviation" + y, scaled(d.sd / 100, 4));
                    bean.setPropertyValue("minimumReturns" + y, scaled(d.min / 100, 4));
                    bean.setPropertyValue("maximumReturns" + y, scaled(d.max / 100, 4));
                    bean.setPropertyValue("minimumReturns" + y + "Duration", d.minFrom + "-to-" + d.minTo);
                    bean.setPropertyValue("maximumReturns" + y + "Duration", d.maxFrom + "-to-" + d.maxTo);
                }
                for (Map.Entry<Integer, PeStats> e : r.pe.entrySet()) {
                    String y = e.getKey() == 0 ? "" : e.getKey() + "yr";
                    bean.setPropertyValue("meanPe" + y, scaled(e.getValue().mean, 4));
                    bean.setPropertyValue("medianPe" + y, scaled(e.getValue().median, 4));
                    bean.setPropertyValue("minimumPe" + y, scaled(e.getValue().min, 4));
                    bean.setPropertyValue("maximumPe" + y, scaled(e.getValue().max, 4));
                    bean.setPropertyValue("currentPe", scaled(e.getValue().current, 4));
                }
                bean.setPropertyValue("lastUpdated", java.sql.Date.valueOf(r.lastDate));
            }
            result.add(copy);
        }
        return result;
    }

    /** Common questions about the indices with their answers from the current figures, for the index page. */
    public Map<String, String> questions() {
        Map<String, String> q = new LinkedHashMap<>();
        IndexReturns nifty = returns(INDEXES[0][0], INDEXES[0][1]);
        if (nifty == null) return q;
        PeStats pe = nifty.pe.get(10);
        if (pe != null) {
            q.put("What is the NIFTY 50 PE ratio now?", "The trailing PE of the NIFTY 50 was " + one(pe.current) + " on "
                    + day(nifty.lastDate) + ". Over the last 10 years its median was " + one(pe.median) + ", the lowest "
                    + one(pe.min) + " and the highest " + one(pe.max) + ".");
        }
        Distribution ten = period(nifty, 10), five = period(nifty, 5), one = period(nifty, 1);
        if (ten != null) {
            q.put("What is the average 10-year return of the NIFTY 50?", "Over all 10-year periods since 2000, the NIFTY 50 returned "
                    + one(ten.mean) + "% a year on average, before dividends. The best 10 years gave " + one(ten.max) + "% a year ("
                    + span(ten.maxFrom, ten.maxTo) + ") and the worst " + one(ten.min) + "% (" + span(ten.minFrom, ten.minTo) + ").");
        }
        if (ten != null && five != null) {
            q.put("Has the NIFTY 50 ever lost money over 5 or 10 years?", (ten.min > 0
                    ? "Not over 10 years: every 10-year period since 2000 ended with a gain. "
                    : "Yes: " + one(100 - ten.positivePct) + "% of the 10-year periods since 2000 ended with a loss. ")
                    + (five.min > 0 ? "Every 5-year period also ended with a gain." : "Over 5 years it did, but rarely: "
                    + one(100 - five.positivePct) + "% of the periods ended with a loss, the worst " + one(five.min) + "% a year ("
                    + span(five.minFrom, five.minTo) + ")."));
        }
        if (one != null) {
            q.put("What is the worst 1-year return of the NIFTY 50?", "It was " + one(one.min) + "%, from " + day(one.minFrom) + " to "
                    + day(one.minTo) + ". The best 1-year return was " + one(one.max) + "%, from " + day(one.maxFrom) + " to " + day(one.maxTo)
                    + ". " + one(one.positivePct) + "% of all 1-year periods since 2000 ended with a gain.");
        }
        List<String> parts = new ArrayList<>();
        String from = null;
        for (IndexReturns r : comparison()) {
            Distribution d = period(r, 10);
            if (d == null) continue;
            from = d.dataFrom;
            parts.add("the " + r.name + " " + one(d.mean) + "% a year (worst " + one(d.min) + "%)");
        }
        if (parts.size() == 3) {
            q.put("Do midcap and smallcap indices return more than the NIFTY 50?", "Over all 10-year periods since "
                    + LocalDate.parse(from).format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)) + ", the average return was: "
                    + parts.get(0) + ", " + parts.get(1) + " and " + parts.get(2) + ". Midcap and smallcap returns also varied more from period to period.");
        }
        return q;
    }

    private static Distribution period(IndexReturns r, int years) {
        for (Distribution d : r.periods) if (d.years == years) return d;
        return null;
    }

    private static String one(double v) {
        return String.format(Locale.ENGLISH, "%.1f", v);
    }

    private static String day(String date) {
        return LocalDate.parse(date).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
    }

    private static String span(String from, String to) {
        DateTimeFormatter month = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);
        return LocalDate.parse(from).format(month) + " to " + LocalDate.parse(to).format(month);
    }

    private static BigDecimal scaled(double v, int places) {
        return BigDecimal.valueOf(v).setScale(places, RoundingMode.HALF_UP);
    }

    private static double median(double[] sorted) {
        int n = sorted.length;
        return n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2;
    }

    /** Days without a PE (0) are left out. Null when there is none since "from". */
    private static PeStats peStats(List<LocalDate> dates, List<Double> pe, LocalDate from) {
        double[] x = new double[pe.size()];
        int n = 0;
        double sum = 0;
        PeStats s = new PeStats();
        for (int i = 0; i < pe.size(); i++) {
            if (pe.get(i) <= 0) continue;
            s.current = pe.get(i);
            if (dates.get(i).isBefore(from)) continue;
            x[n++] = pe.get(i);
            sum += pe.get(i);
        }
        if (n == 0) return null;
        double[] sorted = Arrays.copyOf(x, n);
        Arrays.sort(sorted);
        s.mean = sum / n;
        s.median = median(sorted);
        s.min = sorted[0];
        s.max = sorted[n - 1];
        return s;
    }

    /** Kept until a new closing value arrives. */
    private synchronized IndexReturns returns(String ticker, String name) {
        java.sql.Date lastDate = repository.findMaxKeyDateForKeyTicker(ticker);
        if (lastDate == null) return null;
        IndexValuation newest = repository.findByKeyTickerAndKeyDate(ticker, lastDate);
        double lastValue = newest == null ? 0 : number(newest);
        IndexReturns r = cache.get(ticker);
        if (r != null && r.lastDate.equals(lastDate.toString()) && r.lastValue == lastValue) return r;

        List<LocalDate> dates = new ArrayList<>();
        List<Double> values = new ArrayList<>(), pe = new ArrayList<>();
        for (IndexValuation v : repository.findAllByKeyTickerOrderByKeyDate(ticker)) {
            double value = number(v);
            if (value <= 0) continue;
            dates.add(LocalDate.parse(v.getKey().getDate().toString().substring(0, 10)));
            values.add(value);
            pe.add(v.getPe() == null ? 0 : v.getPe().doubleValue());
        }
        r = new IndexReturns();
        r.ticker = ticker;
        r.name = name;
        r.lastDate = lastDate.toString();
        r.lastValue = lastValue;
        r.dates = dates;
        r.values = values;
        for (int years : YEARS) {
            Distribution d = compute(dates, values, years);
            if (d != null) r.periods.add(d);
        }
        for (int years : new int[]{1, 3, 5, 10, 0}) {
            PeStats ps = peStats(dates, pe, years == 0 ? LocalDate.MIN : lastDate.toLocalDate().minusYears(years));
            if (ps != null) r.pe.put(years, ps);
        }
        cache.put(ticker, r);
        return r;
    }

    private static double number(IndexValuation v) {
        String s = String.valueOf(v.getValue());
        return "null".equals(s) ? 0 : Double.parseDouble(s);
    }

    static Distribution compute(List<LocalDate> dates, List<Double> values, int years) {
        int n = dates.size(), start = -1;
        double[] returns = new double[n];
        int[] from = new int[n];
        int[] to = new int[n];
        int count = 0;
        for (int end = 0; end < n; end++) {
            LocalDate target = dates.get(end).minusYears(years);
            while (start + 1 < n && !dates.get(start + 1).isAfter(target)) start++;
            if (start < 0 || dates.get(start).isBefore(target.minusDays(MAX_GAP_DAYS))) continue;
            from[count] = start;
            to[count] = end;
            returns[count++] = (Math.pow(values.get(end) / values.get(start), 1.0 / years) - 1) * 100;
        }
        if (count < MIN_PERIODS) return null;

        Distribution d = new Distribution();
        d.years = years;
        d.periods = count;
        d.dataFrom = dates.get(0).toString();
        d.latest = returns[count - 1];
        int lo = 0, hi = 0, positive = 0, below = 0;
        double sum = 0;
        for (int i = 0; i < count; i++) {
            sum += returns[i];
            if (returns[i] < returns[lo]) lo = i;
            if (returns[i] > returns[hi]) hi = i;
            if (returns[i] > 0) positive++;
            if (returns[i] < d.latest) below++;
        }
        d.mean = sum / count;
        double squares = 0;
        for (int i = 0; i < count; i++) squares += (returns[i] - d.mean) * (returns[i] - d.mean);
        d.sd = Math.sqrt(squares / count);
        double[] sorted = Arrays.copyOf(returns, count);
        Arrays.sort(sorted);
        d.median = median(sorted);
        d.min = returns[lo];
        d.max = returns[hi];
        d.positivePct = 100.0 * positive / count;
        d.belowLatestPct = 100.0 * below / count;
        d.minFrom = dates.get(from[lo]).toString();
        d.minTo = dates.get(to[lo]).toString();
        d.maxFrom = dates.get(from[hi]).toString();
        d.maxTo = dates.get(to[hi]).toString();
        d.latestFrom = dates.get(from[count - 1]).toString();
        d.latestTo = dates.get(to[count - 1]).toString();

        int barWidth = BAR_WIDTHS[BAR_WIDTHS.length - 1];
        for (int i = BAR_WIDTHS.length - 1; i >= 0; i--) {
            if ((d.max - d.min) / BAR_WIDTHS[i] <= 34) barWidth = BAR_WIDTHS[i];
        }
        d.barWidth = barWidth;
        int first = (int) Math.floor(d.min / barWidth), lastBar = (int) Math.floor(d.max / barWidth);
        int[] hits = new int[lastBar - first + 1];
        for (int i = 0; i < count; i++) hits[(int) Math.floor(returns[i] / barWidth) - first]++;
        for (int i = 0; i < hits.length; i++) {
            Bar bar = new Bar();
            bar.from = (first + i) * barWidth;
            bar.to = bar.from + barWidth;
            bar.pct = 100.0 * hits[i] / count;
            d.bars.add(bar);
        }
        for (int i = 0; i < count; i++) { // the last trading day of every week
            LocalDate day = dates.get(to[i]);
            if (i < count - 1 && week(dates.get(to[i + 1])) == week(day)) continue;
            d.weekDates.add(day.toString());
            d.weekReturns.add(Math.round(returns[i] * 100) / 100.0);
        }
        return d;
    }

    private static long week(LocalDate day) {
        return Math.floorDiv(day.toEpochDay() + 3, 7L); // Monday to Sunday
    }
}
