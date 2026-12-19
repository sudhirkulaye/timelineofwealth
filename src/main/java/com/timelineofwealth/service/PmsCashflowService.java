package com.timelineofwealth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Money added to or taken out of a PMS portfolio (portfolio_cashflow), and a check for days where the value
 * jumped with no cash flow recorded - usually a withdrawal or top-up nobody entered.
 *
 * portfolio_cashflow stores money IN as a negative number and money OUT as positive, one row per portfolio per day.
 * The returns procedure values each flow with portfolio_value_history on the same date, so a flow must be on a
 * date that has a value, or on today's processing date (the next EOD values it). Changes go to the local database
 * and to a SQL file for the other laptop (PmsSqlScriptService); returns follow at the next EOD.
 * The MOSL_CASH holding is not touched: every EOD sets it from MOSL's own cash balance.
 */
@Service
public class PmsCashflowService {
    private final Logger logger = LoggerFactory.getLogger(PmsCashflowService.class);

    /**
     * A day is flagged when the portfolio's value moved by at least the threshold (default 10%, set on the page) more
     * than NIFTY did that day, up or down, with no cash flow recorded this many days either side. Small payouts stay
     * under it; only a major cash in or out shows.
     */
    static final double DEFAULT_THRESHOLD = 10;
    static final int NEAR_DAYS = 5;

    private final JdbcTemplate jdbc;
    private final AdviserService adviserService;
    private final PmsSqlScriptService pmsSqlScriptService;

    public PmsCashflowService(JdbcTemplate jdbc, AdviserService adviserService, PmsSqlScriptService pmsSqlScriptService) {
        this.jdbc = jdbc;
        this.adviserService = adviserService;
        this.pmsSqlScriptService = pmsSqlScriptService;
    }

    /** All active portfolios (models and clients) with their cash flows and flagged days, grouped by composite. */
    public Map<String, Object> overview(String adviserEmail, Double thresholdPct) {
        double threshold = thresholdPct == null || thresholdPct <= 0 || thresholdPct > 90 ? DEFAULT_THRESHOLD / 100 : thresholdPct / 100;
        LocalDate today = processingDate();
        TreeMap<LocalDate, Double> nifty = new TreeMap<>();
        jdbc.query("SELECT date, value FROM index_valuation WHERE ticker = 'NIFTY' AND value > 0",
                (ResultSet rs) -> { nifty.put(rs.getDate(1).toLocalDate(), rs.getDouble(2)); });

        List<Map<String, Object>> groups = adviserService.getPdfPortfolios(adviserEmail);
        int flagged = 0;
        for (Map<String, Object> g : groups) {
            List<Map<String, Object>> rows = new ArrayList<>();
            if (g.get("model") != null) {
                Map<String, Object> m = (Map<String, Object>) g.get("model");
                m.put("model", true);
                rows.add(m);
            }
            rows.addAll((List<Map<String, Object>>) g.get("rows"));
            for (Map<String, Object> r : rows) {
                long memberid = ((Number) r.get("memberid")).longValue();
                int portfolioid = ((Number) r.get("portfolioid")).intValue();
                List<Map<String, Object>> flows = flows(memberid, portfolioid);
                r.put("flows", flows);
                List<Map<String, Object>> flags = flags(memberid, portfolioid, flows, nifty, threshold);
                r.put("flags", flags);
                flagged += flags.size();
            }
            g.put("all", rows);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("processingDate", today.toString());
        out.put("groups", groups);
        out.put("flagged", flagged);
        out.put("threshold", threshold * 100);
        out.put("rule", "Flagged: the portfolio's value moved at least " + pct(threshold) + " more than NIFTY in a day, "
                + "up (likely money in) or down (likely money out), with no cash flow recorded within " + NEAR_DAYS + " days.");
        return out;
    }

    private List<Map<String, Object>> flows(long memberid, int portfolioid) {
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query("SELECT date, cashflow, description FROM portfolio_cashflow WHERE memberid = ? AND portfolioid = ? ORDER BY date",
                (ResultSet rs) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("date", rs.getDate(1).toLocalDate().toString());
                    double c = rs.getDouble(2);
                    m.put("type", c < 0 ? "IN" : "OUT");
                    m.put("amount", Math.abs(c));
                    m.put("description", rs.getString(3));
                    out.add(m);
                }, memberid, portfolioid);
        return out;
    }

    private List<Map<String, Object>> flags(long memberid, int portfolioid, List<Map<String, Object>> flows,
                                            TreeMap<LocalDate, Double> nifty, double threshold) {
        TreeMap<LocalDate, Double> v = new TreeMap<>();
        jdbc.query("SELECT date, value FROM portfolio_value_history WHERE memberid = ? AND portfolioid = ? AND value > 0 ORDER BY date",
                (ResultSet rs) -> { v.put(rs.getDate(1).toLocalDate(), rs.getDouble(2)); }, memberid, portfolioid);
        List<LocalDate> flowDates = new ArrayList<>();
        for (Map<String, Object> f : flows) flowDates.add(LocalDate.parse((String) f.get("date")));

        List<Map<String, Object>> out = new ArrayList<>();
        Map.Entry<LocalDate, Double> prev = null;
        for (Map.Entry<LocalDate, Double> e : v.entrySet()) {
            if (prev != null) {
                double move = e.getValue() / prev.getValue() - 1;
                Double n0 = at(nifty, prev.getKey()), n1 = at(nifty, e.getKey());
                double ix = n0 != null && n1 != null ? n1 / n0 - 1 : 0;
                boolean near = false;
                for (LocalDate fd : flowDates) {
                    if (Math.abs(ChronoUnit.DAYS.between(fd, e.getKey())) <= NEAR_DAYS) near = true;
                }
                if (!near && Math.abs(move - ix) >= threshold) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("date", e.getKey().toString());
                    m.put("previousDate", prev.getKey().toString());
                    m.put("before", prev.getValue());
                    m.put("after", e.getValue());
                    m.put("move", move * 100);
                    m.put("nifty", ix * 100);
                    // what the value would have been had it moved with NIFTY; the rest is the likely cash flow
                    double expected = prev.getValue() * (1 + ix);
                    double gap = expected - e.getValue();
                    m.put("type", gap > 0 ? "OUT" : "IN");
                    m.put("suggested", Math.round(Math.abs(gap) / 1000.0) * 1000.0);
                    out.add(m);
                }
            }
            prev = e;
        }
        return out;
    }

    /**
     * Adds money in or out on a date. A flow already on that date is added to (the table keeps one per day);
     * the SQL file writes the resulting total, so running it on the other laptop gives the same row.
     */
    @Transactional
    public String addFlow(String adviserEmail, long memberid, int portfolioid, String dateText, String type,
                          String amountText, String description) {
        check(adviserEmail, memberid, portfolioid);
        LocalDate date = parseDate(dateText);
        boolean in = "IN".equalsIgnoreCase(type);
        if (!in && !"OUT".equalsIgnoreCase(type)) throw new IllegalArgumentException("Choose money in or money out");
        BigDecimal amount;
        try {
            amount = new BigDecimal(String.valueOf(amountText).replace(",", "").trim()).setScale(2, RoundingMode.HALF_UP);
        } catch (Exception e) {
            throw new IllegalArgumentException("Amount must be a number");
        }
        if (amount.signum() <= 0) throw new IllegalArgumentException("Amount must be more than zero");

        Date start = jdbc.query("SELECT start_date FROM portfolio WHERE memberid = ? AND portfolioid = ?",
                rs -> rs.next() ? rs.getDate(1) : null, memberid, portfolioid);
        if (start != null && date.isBefore(start.toLocalDate()))
            throw new IllegalArgumentException("The date is before the portfolio started (" + start + ")");
        LocalDate today = processingDate();
        if (date.isAfter(today))
            throw new IllegalArgumentException("The date is after today's processing date (" + today + ")");
        Integer valued = jdbc.queryForObject("SELECT COUNT(*) FROM portfolio_value_history WHERE memberid = ? AND portfolioid = ? AND date = ?",
                Integer.class, memberid, portfolioid, Date.valueOf(date));
        if ((valued == null || valued == 0) && !date.equals(today)) {
            LocalDate before = jdbc.query("SELECT MAX(date) FROM portfolio_value_history WHERE memberid = ? AND portfolioid = ? AND date < ?",
                    rs -> rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null, memberid, portfolioid, Date.valueOf(date));
            LocalDate after = jdbc.query("SELECT MIN(date) FROM portfolio_value_history WHERE memberid = ? AND portfolioid = ? AND date > ?",
                    rs -> rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null, memberid, portfolioid, Date.valueOf(date));
            throw new IllegalArgumentException("There is no portfolio value on " + date + " (holiday, or before EOD ran), and the returns "
                    + "need one on the day of the flow. Nearest valued days: " + (before == null ? "none" : before) + " and "
                    + (after == null ? "none" : after) + ".");
        }

        BigDecimal existing = jdbc.query("SELECT cashflow FROM portfolio_cashflow WHERE memberid = ? AND portfolioid = ? AND date = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : null, memberid, portfolioid, Date.valueOf(date));
        String oldText = jdbc.query("SELECT description FROM portfolio_cashflow WHERE memberid = ? AND portfolioid = ? AND date = ?",
                rs -> rs.next() ? rs.getString(1) : null, memberid, portfolioid, Date.valueOf(date));
        BigDecimal signed = in ? amount.negate() : amount;
        BigDecimal total = existing == null ? signed : existing.add(signed);
        String text = clean(description);
        if (text.isEmpty()) text = in ? "Cash In" : "Cash Out";
        if (oldText != null && !oldText.trim().isEmpty()) text = oldText.trim() + "; " + text;
        if (text.length() > 500) text = text.substring(0, 500);

        List<String> statements = new ArrayList<>();
        if (total.signum() == 0) {
            statements.add("DELETE FROM portfolio_cashflow WHERE memberid = " + memberid + " AND portfolioid = " + portfolioid
                    + " AND date = '" + date + "'");
        } else {
            statements.add("INSERT INTO portfolio_cashflow (memberid, portfolioid, date, cashflow, description) VALUES ("
                    + memberid + ", " + portfolioid + ", '" + date + "', " + total.toPlainString() + ", '" + sql(text) + "')"
                    + " ON DUPLICATE KEY UPDATE cashflow = " + total.toPlainString() + ", description = '" + sql(text) + "'");
        }
        statements.add(netInvestment(memberid, portfolioid));
        String heading = (in ? "Money in " : "Money out ") + amount.toPlainString() + " on " + date + " for member " + memberid
                + " portfolio " + portfolioid + (existing == null ? "" : " (that day's total is now " + total.toPlainString()
                + ", negative = in)") + ". Returns update at the next EOD.";
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave("cashflow_" + memberid + "_" + portfolioid + "_" + date.toString().replace("-", ""),
                heading, statements);
    }

    /** Removes the cash flow on a date (a wrong entry). The very first flow of a portfolio cannot be removed. */
    @Transactional
    public String deleteFlow(String adviserEmail, long memberid, int portfolioid, String dateText) {
        check(adviserEmail, memberid, portfolioid);
        LocalDate date = parseDate(dateText);
        Date first = jdbc.query("SELECT MIN(date) FROM portfolio_cashflow WHERE memberid = ? AND portfolioid = ?",
                rs -> rs.next() ? rs.getDate(1) : null, memberid, portfolioid);
        if (first != null && first.toLocalDate().equals(date))
            throw new IllegalArgumentException("That is the portfolio's first cash flow, which the returns start from; it cannot be removed here.");
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM portfolio_cashflow WHERE memberid = ? AND portfolioid = ? AND date = ?",
                Integer.class, memberid, portfolioid, Date.valueOf(date));
        if (n == null || n == 0) throw new IllegalArgumentException("No cash flow on " + date);
        List<String> statements = new ArrayList<>();
        statements.add("DELETE FROM portfolio_cashflow WHERE memberid = " + memberid + " AND portfolioid = " + portfolioid
                + " AND date = '" + date + "'");
        statements.add(netInvestment(memberid, portfolioid));
        String heading = "Remove the cash flow on " + date + " for member " + memberid + " portfolio " + portfolioid
                + ". Returns update at the next EOD.";
        logger.info(heading);
        return pmsSqlScriptService.applyAndSave("cashflow_remove_" + memberid + "_" + portfolioid + "_" + date.toString().replace("-", ""),
                heading, statements);
    }

    /** Same rule as ap_update_wealth_data: net investment = minus the sum of the flows. */
    private static String netInvestment(long memberid, int portfolioid) {
        return "UPDATE portfolio SET net_investment = (SELECT IFNULL(SUM(cashflow), 0) * -1 FROM portfolio_cashflow WHERE memberid = "
                + memberid + " AND portfolioid = " + portfolioid + ") WHERE memberid = " + memberid + " AND portfolioid = " + portfolioid;
    }

    private void check(String adviserEmail, long memberid, int portfolioid) {
        if (!adviserService.canSeePortfolio(adviserEmail, memberid, portfolioid))
            throw new IllegalArgumentException("Portfolio " + memberid + "/" + portfolioid + " is not one of yours");
    }

    private LocalDate processingDate() {
        Date d = jdbc.query("SELECT MAX(date_today) FROM setup_dates", rs -> rs.next() ? rs.getDate(1) : null);
        return d == null ? LocalDate.now() : d.toLocalDate();
    }

    private static LocalDate parseDate(String s) {
        try {
            return LocalDate.parse(String.valueOf(s).trim().substring(0, 10));
        } catch (Exception e) {
            throw new IllegalArgumentException("Date must be like 2026-12-19");
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n\\t]", " ").trim();
    }

    private static String sql(String s) {
        return s.replace("\\", "\\\\").replace("'", "''");
    }

    private static Double at(TreeMap<LocalDate, Double> s, LocalDate d) {
        Map.Entry<LocalDate, Double> e = s.floorEntry(d);
        return e == null || e.getKey().isBefore(d.minusDays(7)) ? null : e.getValue();
    }

    private static String pct(double v) {
        return Math.round(v * 100) + "%";
    }
}
