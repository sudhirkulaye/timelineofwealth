package com.timelineofwealth.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Trailing PE and price to book of a stock at the end of every week, with the NIFTY 50 PE of the same day
 * (daily_data_s and index_valuation), for the valuation charts of the stock page.
 */
@Service
public class StockValuationSeriesService {

    /** The query takes about a second and the data changes once a day. */
    private static final long KEEP_MS = 60 * 60 * 1000L;

    private static class Kept {
        private final Map<String, Object> series;
        private final long at = System.currentTimeMillis();

        private Kept(Map<String, Object> series) {
            this.series = series;
        }
    }

    private final Map<String, Kept> cache = new ConcurrentHashMap<>();
    private final JdbcTemplate jdbcTemplate;

    public StockValuationSeriesService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** {d: dates, pe, pb, npe}; null where there is no positive figure (losses, no data). */
    public Map<String, Object> weekly(String ticker) {
        Kept kept = cache.get(ticker);
        if (kept == null || System.currentTimeMillis() - kept.at > KEEP_MS) {
            kept = new Kept(load(ticker));
            // unknown tickers are not kept, so made-up addresses cannot fill the memory
            if (!((List<?>) kept.series.get("d")).isEmpty()) cache.put(ticker, kept);
        }
        return kept.series;
    }

    private Map<String, Object> load(String ticker) {
        TreeMap<LocalDate, Double[]> days = new TreeMap<>();
        jdbcTemplate.query("SELECT date, pe_ttm, pb_ttm FROM daily_data_s WHERE name = ?", new Object[]{ticker}, rs -> {
            days.put(rs.getDate("date").toLocalDate(),
                    new Double[]{positive(rs.getDouble("pe_ttm")), positive(rs.getDouble("pb_ttm"))});
        });
        List<String> d = new ArrayList<>();
        List<Double> pe = new ArrayList<>(), pb = new ArrayList<>(), npe = new ArrayList<>();
        if (!days.isEmpty()) {
            TreeMap<LocalDate, Double> nifty = new TreeMap<>();
            jdbcTemplate.query("SELECT date, pe FROM index_valuation WHERE ticker = 'NIFTY' AND pe > 0 AND date >= ?",
                    new Object[]{java.sql.Date.valueOf(days.firstKey().minusDays(10))}, rs -> {
                        nifty.put(rs.getDate("date").toLocalDate(), rs.getDouble("pe"));
                    });
            for (Map.Entry<LocalDate, Double[]> e : days.entrySet()) {
                LocalDate day = e.getKey(), next = days.higherKey(day);
                if (next != null && week(next) == week(day)) continue;
                Map.Entry<LocalDate, Double> n = nifty.floorEntry(day);
                d.add(day.toString());
                pe.add(e.getValue()[0]);
                pb.add(e.getValue()[1]);
                npe.add(n == null || n.getKey().isBefore(day.minusDays(10)) ? null : n.getValue());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("d", d);
        result.put("pe", pe);
        result.put("pb", pb);
        result.put("npe", npe);
        return result;
    }

    private static Double positive(double v) {
        return v > 0 ? v : null;
    }

    private static long week(LocalDate day) {
        return Math.floorDiv(day.toEpochDay() + 3, 7L); // Monday to Sunday
    }
}
