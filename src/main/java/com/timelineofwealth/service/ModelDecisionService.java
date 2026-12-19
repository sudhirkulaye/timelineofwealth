package com.timelineofwealth.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.*;

/**
 * "How did past decisions work out": every buy and sell of a model portfolio, with the stock's move over the
 * next 1M, 3M, 6M, 1Y, 2Y and 3Y and to date, against an index over the same days.
 *
 * Decisions come from the model's lots: buys from portfolio_holdings and portfolio_historical_holdings
 * (buy_date), sells from portfolio_historical_holdings (sell_date). Lots of the same stock on the same day
 * and side are one decision. Cash and the cash-like ETFs are left out.
 *
 * Moves use the split / bonus adjusted NSE close (nse_price_history.close_price), joined across the ticker,
 * its NSE code and its old ticker; BSE close when NSE has nothing. The start price is the close on the
 * decision day (or the last close before it), not the traded rate, so splits after the trade do not distort it.
 * A buy "worked" when the stock beat the index afterwards; a sell worked when the stock lagged the index.
 */
@Service
public class ModelDecisionService {
    static final Set<String> CASH_TICKERS = new HashSet<>(Arrays.asList("MOSL_CASH", "LIQUIDBEES", "LTGILTBEES", "LIQUIDCASE"));
    static final String[] HORIZONS = {"1M", "3M", "6M", "1Y", "2Y", "3Y"};
    static final int[] HORIZON_MONTHS = {1, 3, 6, 12, 24, 36};
    static final String[] INDICES = {"NIFTY", "NIFTY200", "BSEMidCap", "BSESmallCap"};

    private final JdbcTemplate jdbc;

    public ModelDecisionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> decisions(long memberid, int portfolioid, String index) {
        if (!Arrays.asList(INDICES).contains(index)) index = "NIFTY";

        // ---- decisions: key date|ticker|side
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        jdbc.query("SELECT buy_date d, ticker, MAX(short_name) name, SUM(quantity) q, SUM(total_cost) amt FROM portfolio_holdings " +
                        "WHERE memberid = ? AND portfolioid = ? GROUP BY buy_date, ticker",
                (ResultSet rs) -> { add(byKey, rs, "BUY"); }, memberid, portfolioid);
        jdbc.query("SELECT buy_date d, ticker, MAX(short_name) name, SUM(quantity) q, SUM(total_cost) amt FROM portfolio_historical_holdings " +
                        "WHERE memberid = ? AND portfolioid = ? GROUP BY buy_date, ticker",
                (ResultSet rs) -> { add(byKey, rs, "BUY"); }, memberid, portfolioid);
        jdbc.query("SELECT sell_date d, ticker, MAX(short_name) name, SUM(quantity) q, SUM(net_sell) amt FROM portfolio_historical_holdings " +
                        "WHERE memberid = ? AND portfolioid = ? AND sell_date IS NOT NULL GROUP BY sell_date, ticker",
                (ResultSet rs) -> { add(byKey, rs, "SELL"); }, memberid, portfolioid);
        List<Map<String, Object>> rows = new ArrayList<>(byKey.values());
        rows.sort((a, b) -> ((String) b.get("date")).compareTo((String) a.get("date")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", index);
        out.put("horizons", HORIZONS);
        out.put("decisions", rows);
        if (rows.isEmpty()) {
            return out;
        }

        LocalDate from = LocalDate.parse((String) rows.get(rows.size() - 1).get("date")).minusDays(15);
        TreeMap<LocalDate, Double> ix = new TreeMap<>();
        jdbc.query("SELECT date, value FROM index_valuation WHERE ticker = ? AND date >= ? AND value > 0",
                (ResultSet rs) -> { ix.put(rs.getDate(1).toLocalDate(), rs.getDouble(2)); }, index, Date.valueOf(from));
        LocalDate lastIndex = ix.isEmpty() ? null : ix.lastKey();

        Map<String, TreeMap<LocalDate, Double>> prices = new HashMap<>();
        for (Map<String, Object> r : rows) {
            String t = (String) r.get("ticker");
            if (!prices.containsKey(t)) prices.put(t, priceSeries(t, from));
        }
        LocalDate asOf = null;
        for (TreeMap<LocalDate, Double> s : prices.values()) if (!s.isEmpty() && (asOf == null || s.lastKey().isAfter(asOf))) asOf = s.lastKey();
        if (lastIndex != null && (asOf == null || lastIndex.isBefore(asOf))) asOf = lastIndex;
        out.put("asOf", asOf == null ? null : asOf.toString());

        for (Map<String, Object> r : rows) {
            LocalDate d = LocalDate.parse((String) r.get("date"));
            TreeMap<LocalDate, Double> s = prices.get(r.get("ticker"));
            Double p0 = at(s, d), i0 = at(ix, d);
            r.put("price", p0);
            Map<String, Object> moves = new LinkedHashMap<>();
            for (int k = 0; k <= HORIZONS.length; k++) {
                String h = k < HORIZONS.length ? HORIZONS[k] : "ToDate";
                LocalDate end = k < HORIZONS.length ? d.plusMonths(HORIZON_MONTHS[k]) : asOf;
                if (asOf == null || end == null || end.isAfter(asOf) || !end.isAfter(d) || p0 == null) continue;
                Double p1 = at(s, end), i1 = at(ix, end);
                // a series that stopped long before the end date (delisted, renamed without a link) gives no answer
                if (p1 == null || s.floorKey(end).isBefore(end.minusDays(10))) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                double stock = (p1 / p0 - 1) * 100;
                m.put("stock", stock);
                if (i0 != null && i1 != null) {
                    double idx = (i1 / i0 - 1) * 100;
                    m.put("index", idx);
                    m.put("excess", stock - idx);
                    boolean good = "BUY".equals(r.get("side")) ? stock > idx : stock < idx;
                    m.put("good", good);
                }
                moves.put(h, m);
            }
            r.put("moves", moves);
            if (p0 == null) r.put("note", "No price history for this ticker");
        }

        return out;
    }

    private static void add(Map<String, Map<String, Object>> byKey, ResultSet rs, String side) throws java.sql.SQLException {
        String ticker = rs.getString("ticker");
        if (ticker == null || CASH_TICKERS.contains(ticker.toUpperCase(Locale.ROOT)) || rs.getDate("d") == null) return;
        String date = rs.getDate("d").toLocalDate().toString();
        String key = date + "|" + ticker + "|" + side;
        Map<String, Object> r = byKey.get(key);
        if (r == null) {
            r = new LinkedHashMap<>();
            r.put("date", date);
            r.put("ticker", ticker);
            r.put("name", rs.getString("name") == null ? ticker : rs.getString("name"));
            r.put("side", side);
            r.put("quantity", 0.0);
            r.put("amount", 0.0);
            byKey.put(key, r);
        }
        r.put("quantity", (Double) r.get("quantity") + rs.getDouble("q"));
        r.put("amount", (Double) r.get("amount") + rs.getDouble("amt"));
    }

    /** Adjusted close by date: NSE across ticker / NSE code / old ticker, else BSE. */
    private TreeMap<LocalDate, Double> priceSeries(String ticker, LocalDate from) {
        Set<String> nse = new LinkedHashSet<>();
        nse.add(ticker);
        final String[] bse = {null};
        jdbc.query("SELECT ticker, nse_code, ticker_old, bse_code FROM stock_universe WHERE ticker = ? OR nse_code = ?",
                (ResultSet rs) -> {
                    for (String c : new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}) if (c != null && !c.trim().isEmpty()) nse.add(c.trim());
                    if (rs.getString(4) != null && !rs.getString(4).trim().isEmpty()) bse[0] = rs.getString(4).trim();
                }, ticker, ticker);
        TreeMap<LocalDate, Double> s = new TreeMap<>();
        String in = String.join(",", Collections.nCopies(nse.size(), "?"));
        List<Object> args = new ArrayList<>(nse);
        args.add(Date.valueOf(from));
        jdbc.query("SELECT date, MAX(close_price) FROM nse_price_history WHERE nse_ticker IN (" + in + ") AND date >= ? " +
                        "AND close_price > 0 GROUP BY date",
                (ResultSet rs) -> { s.put(rs.getDate(1).toLocalDate(), rs.getDouble(2)); }, args.toArray());
        if (s.isEmpty() && bse[0] != null) {
            jdbc.query("SELECT date, close_price FROM bse_price_history WHERE bse_ticker = ? AND date >= ? AND close_price > 0",
                    (ResultSet rs) -> { s.put(rs.getDate(1).toLocalDate(), rs.getDouble(2)); }, bse[0], Date.valueOf(from));
        }
        return s;
    }

    /** Close on the day, else the last close within 10 days before it. */
    private static Double at(TreeMap<LocalDate, Double> s, LocalDate d) {
        Map.Entry<LocalDate, Double> e = s.floorEntry(d);
        if (e == null || e.getKey().isBefore(d.minusDays(10))) return null;
        return e.getValue();
    }
}
