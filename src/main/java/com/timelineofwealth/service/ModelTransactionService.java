package com.timelineofwealth.service;

import com.timelineofwealth.entities.Composite;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Buys and sells typed straight into a composite's model portfolio, with the matching change in its MOSL_CASH.
 *
 * Writes the rows ap_process_mosl_transactions would have made from a MOSL file: a buy is a lot in portfolio_holdings,
 * a sell takes the oldest lots first and moves them to portfolio_historical_holdings with their share of the costs.
 * Cash falls by value + brokerage + tax on a buy and rises by value - brokerage - tax on a sell. It is not a cash flow
 * (portfolio_cashflow), so returns stay right. EOD then values the lots like any other holding.
 *
 * Open dates: any weekday from the last date EOD processed (setup_dates.date_today) on, also ahead of today, so that
 * trades can be prepared on a weekend or moved past a holiday (there is no holiday list).
 * Older trades are locked, because the portfolio values of past days are not worked out again. The last EOD date stays
 * open until the next EOD, so a trade can be set to the price clients really got, or removed if it was not executed;
 * such a change also redoes what ap_update_wealth_data does for this portfolio on that date (value, asset allocation,
 * returns, portfolio totals).
 *
 * Every trade is also logged in mosl_transaction, where MOSL's files log the clients' trades; corrections change that row.
 *
 * Statements carry the resulting values, not differences, so running a file twice does no harm; files for the same
 * portfolio must be run in the order they were made.
 * portfolio_historical_holdings, portfolio_value_history and portfolio_asset_allocation are MyISAM and ignore rollback,
 * so their old rows are put back by hand if a save fails.
 */
@Service
public class ModelTransactionService {
    private static final Logger logger = LoggerFactory.getLogger(ModelTransactionService.class);
    static final String CASH = "MOSL_CASH";
    /** "Alternative Investments - Trading, Managed Futures": trading in stocks and F&O. */
    static final int OPTION_CLASS = 701020;
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final String ORDER_NOTE = " Run the files of a portfolio in date-time order.";

    private final JdbcTemplate jdbc;
    private final AdviserService adviserService;
    private final PmsSqlScriptService pmsSqlScriptService;

    public ModelTransactionService(JdbcTemplate jdbc, AdviserService adviserService, PmsSqlScriptService pmsSqlScriptService) {
        this.jdbc = jdbc;
        this.adviserService = adviserService;
        this.pmsSqlScriptService = pmsSqlScriptService;
    }

    /** One buy lot of portfolio_holdings. */
    static class Lot {
        LocalDate buyDate;
        String ticker, name, shortName;
        int assetClassid, subindustryid;
        BigDecimal qty, rate, brokerage, tax, total, cmp;

        Lot copy() {
            Lot l = new Lot();
            l.buyDate = buyDate; l.ticker = ticker; l.name = name; l.shortName = shortName;
            l.assetClassid = assetClassid; l.subindustryid = subindustryid;
            l.qty = qty; l.rate = rate; l.brokerage = brokerage; l.tax = tax; l.total = total; l.cmp = cmp;
            return l;
        }

        /** Takes q shares out of this lot with their share of the costs, and returns them as a lot. */
        Lot take(BigDecimal q) {
            Lot part = copy();
            if (q.compareTo(qty) < 0) {
                part.qty = q;
                part.brokerage = share(brokerage, q, qty);
                part.tax = share(tax, q, qty);
                part.total = share(total, q, qty);
            }
            qty = qty.subtract(part.qty);
            brokerage = brokerage.subtract(part.brokerage);
            tax = tax.subtract(part.tax);
            total = total.subtract(part.total);
            return part;
        }

        /** Adds shares bought on the same day: the table keeps one lot per ticker and day. */
        void add(Lot o) {
            BigDecimal q = qty.add(o.qty);
            rate = qty.multiply(rate).add(o.qty.multiply(o.rate)).divide(q, 4, RoundingMode.HALF_UP);
            qty = q;
            brokerage = brokerage.add(o.brokerage);
            tax = tax.add(o.tax);
            total = total.add(o.total);
        }
    }

    /** One sold row of portfolio_historical_holdings: the lot plus its sale. */
    static class Sale {
        Lot lot;
        LocalDate sellDate;
        BigDecimal rate, brokerage, tax, net;
    }

    /** The model portfolio being changed. */
    private static class Model {
        long compositeid, memberid;
        int portfolioid;
        /** Last date EOD has processed: the first date still open. */
        LocalDate eodDate;
        String name;
        LocalDate start;
        BigDecimal cash;

        String where() { return " WHERE memberid = " + memberid + " AND portfolioid = " + portfolioid; }
    }

    // ------------------------------------------------------------------------------------------------ read

    /** Cash, open lots and sold lots of a composite's model portfolio. */
    public Map<String, Object> overview(String adviserEmail, long compositeid) {
        Model m = model(adviserEmail, compositeid, false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("compositeid", compositeid);
        out.put("name", m.name);
        out.put("memberid", m.memberid);
        out.put("portfolioid", m.portfolioid);
        out.put("startDate", m.start == null ? null : m.start.toString());
        out.put("cash", m.cash);

        // a model whose trades and cash come from MOSL files: the next upload would overwrite the cash set here
        Date mosl = jdbc.query("SELECT MAX(t.date) FROM mosl_transaction t JOIN moslcode_memberid c ON c.moslcode = t.moslcode AND t.order_no <> '" + LOG_NO + "' "
                + "WHERE c.memberid = ? AND t.portfolioid = ?", rs -> rs.next() ? rs.getDate(1) : null, m.memberid, m.portfolioid);
        out.put("lastMoslDate", mosl == null ? null : mosl.toString());
        out.put("clients", jdbc.queryForObject("SELECT COUNT(*) FROM portfolio WHERE compositeid = ? AND status = 'Active' "
                + "AND NOT (memberid = ? AND portfolioid = ?)", Integer.class, compositeid, m.memberid, m.portfolioid));

        out.put("eodDate", m.eodDate == null ? null : m.eodDate.toString());
        out.put("firstOpenDate", firstOpen(m).toString());
        LocalDate suggested = firstOpen(m).isAfter(today()) ? firstOpen(m) : today();
        while (!isOpen(m, suggested)) suggested = suggested.plusDays(1);
        out.put("suggestedDate", suggested.toString());

        List<Map<String, Object>> lots = new ArrayList<>();
        for (Lot l : lots(m, null)) {
            Map<String, Object> r = lotMap(l);
            r.put("open", isOpen(m, l.buyDate));
            if (isOpen(m, l.buyDate)) r.put("clientFills", clientFills(m, l.ticker, "BUY", l.buyDate));
            r.put("cmp", l.cmp);
            r.put("marketValue", money(l.qty.multiply(l.cmp)));
            lots.add(r);
        }
        out.put("lots", lots);

        List<Map<String, Object>> sold = new ArrayList<>();
        for (Sale s : sales(m, "ORDER BY sell_date DESC, ticker, buy_date")) {
            Map<String, Object> r = lotMap(s.lot);
            r.put("sellDate", s.sellDate.toString());
            r.put("open", isOpen(m, s.sellDate));
            if (isOpen(m, s.sellDate)) r.put("clientFills", clientFills(m, s.lot.ticker, "SELL", s.sellDate));
            r.put("sellRate", s.rate);
            r.put("brokerageSell", s.brokerage);
            r.put("taxSell", s.tax);
            r.put("netSell", s.net);
            r.put("profit", s.net.subtract(s.lot.total));
            sold.add(r);
        }
        out.put("sold", sold);
        return out;
    }

    /** What the composite's clients got from MOSL for the same stock, side and day; worst = highest buy, lowest sell. */
    private Map<String, Object> clientFills(Model m, String ticker, String side, LocalDate date) {
        List<BigDecimal> rates = new ArrayList<>();
        jdbc.query("SELECT SUM(t.amount) / SUM(t.quantity) rate FROM mosl_transaction t JOIN moslcode_memberid c ON c.moslcode = t.moslcode "
                + "JOIN portfolio p ON p.memberid = c.memberid AND p.portfolioid = t.portfolioid "
                + "WHERE p.compositeid = ? AND p.status = 'Active' AND NOT (p.memberid = ? AND p.portfolioid = ?) "
                + "AND t.script_name = ? AND TRIM(t.sell_buy) = ? AND t.date = ? AND t.quantity > 0 GROUP BY p.memberid, p.portfolioid",
                (ResultSet rs) -> { rates.add(rs.getBigDecimal(1)); }, m.compositeid, m.memberid, m.portfolioid, ticker, side, Date.valueOf(date));
        if (rates.isEmpty()) return null;
        BigDecimal low = Collections.min(rates).setScale(4, RoundingMode.HALF_UP), high = Collections.max(rates).setScale(4, RoundingMode.HALF_UP);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("count", rates.size());
        r.put("low", low);
        r.put("high", high);
        r.put("worst", "BUY".equals(side) ? high : low);
        return r;
    }

    private static Map<String, Object> lotMap(Lot l) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("ticker", l.ticker);
        r.put("name", l.shortName == null || l.shortName.isEmpty() ? l.name : l.shortName);
        r.put("option", l.assetClassid == OPTION_CLASS);
        r.put("lotSize", lotSize(l.name));
        r.put("assetClassid", l.assetClassid);
        r.put("buyDate", l.buyDate.toString());
        r.put("quantity", l.qty);
        r.put("rate", l.rate);
        r.put("brokerage", l.brokerage);
        r.put("tax", l.tax);
        r.put("totalCost", l.total);
        return r;
    }

    /** Lot size kept in an option's name, "... (lot 65)"; 0 if there is none. */
    static int lotSize(String name) {
        java.util.regex.Matcher x = java.util.regex.Pattern.compile("\\(lot (\\d+)\\)").matcher(name == null ? "" : name);
        return x.find() ? Integer.parseInt(x.group(1)) : 0;
    }

    // ------------------------------------------------------------------------------------------------ write

    /** {compositeid, side, ticker, date, quantity, rate, brokerage, tax} plus, for a new option, {option:"true", name}. */
    @Transactional
    public String add(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        boolean buy = "BUY".equalsIgnoreCase(f.get("side"));
        if (!buy && !"SELL".equalsIgnoreCase(f.get("side"))) throw new IllegalArgumentException("Choose buy or sell");
        String ticker = text(f, "ticker").toUpperCase();
        if (ticker.isEmpty()) throw new IllegalArgumentException("Pick a stock or an option");
        if (ticker.length() > 30) throw new IllegalArgumentException("The ticker is longer than 30 characters");
        if (CASH.equals(ticker)) throw new IllegalArgumentException("Cash changes by itself with each trade; use Cash In / Out for money added or taken out");
        LocalDate date = tradeDate(f, "date", m);
        BigDecimal qty = quantity(f);
        BigDecimal rate = amount(f, "rate", "Price", 4);
        BigDecimal brokerage = amount(f, "brokerage", "Brokerage", 3), tax = amount(f, "tax", "Taxes", 3);
        BigDecimal value = money(qty.multiply(rate));
        if (buy && rate.signum() == 0) throw new IllegalArgumentException("Enter the price");

        Change c = new Change(m);
        BigDecimal cashMove;
        if (buy) {
            Lot lot = security(ticker, f);
            lot.buyDate = date;
            lot.qty = qty;
            lot.rate = rate;
            lot.brokerage = brokerage;
            lot.tax = tax;
            lot.total = value.add(brokerage).add(tax);
            if (lot.cmp == null || lot.cmp.signum() <= 0) lot.cmp = rate;
            c.touch(date);
            c.log("Buy", ticker, date);
            cashMove = lot.total.negate();
            Lot same = find(lots(m, ticker), date);
            if (same != null) {
                same.add(lot);
                lot = same;
            }
            c.saveLot(lot);
        } else {
            List<Lot> lots = lots(m, ticker);
            BigDecimal held = ZERO, later = ZERO;
            for (Lot l : lots) {
                if (l.buyDate.isAfter(date)) later = later.add(l.qty);
                else held = held.add(l.qty);
            }
            if (lots.isEmpty()) throw new IllegalArgumentException("The model does not hold " + ticker);
            if (held.compareTo(qty) < 0)
                throw new IllegalArgumentException("Only " + plain(held) + " of " + ticker + " held on " + date
                        + (later.signum() > 0 ? " (" + plain(later) + " more were bought after that date)" : "") + ", cannot sell " + plain(qty));
            if (rate.signum() == 0 && lots.get(0).assetClassid != OPTION_CLASS) throw new IllegalArgumentException("Enter the price");

            c.touch(date);
            // oldest lots first; the last slice takes what rounding leaves, so the slices add up to the trade
            BigDecimal left = qty, brokerageLeft = brokerage, taxLeft = tax, valueLeft = value;
            for (Lot l : lots) {
                if (left.signum() == 0) break;
                Sale s = new Sale();
                s.lot = l.take(left.min(l.qty));
                left = left.subtract(s.lot.qty);
                boolean last = left.signum() == 0;
                s.sellDate = date;
                s.rate = rate;
                s.brokerage = last ? brokerageLeft : share(brokerage, s.lot.qty, qty);
                s.tax = last ? taxLeft : share(tax, s.lot.qty, qty);
                BigDecimal v = last ? valueLeft : share(value, s.lot.qty, qty);
                s.net = v.subtract(s.brokerage).subtract(s.tax);
                brokerageLeft = brokerageLeft.subtract(s.brokerage);
                taxLeft = taxLeft.subtract(s.tax);
                valueLeft = valueLeft.subtract(v);
                if (l.qty.signum() == 0) c.deleteLot(ticker, l.buyDate);
                else c.saveLot(l);
                c.addSale(s);
            }
            cashMove = value.subtract(brokerage).subtract(tax);
        }
        c.cash(cashMove);
        String side = buy ? "BUY" : "SELL";
        return c.apply("txn_" + m.name + "_" + side + "_" + ticker, side + " " + plain(qty) + " " + ticker + " at " + plain(rate) + " on " + date
                + ", brokerage " + plain(brokerage) + ", taxes " + plain(tax));
    }

    /** Corrects an open lot; cash changes by the difference in cost. {compositeid, ticker, buyDate, date, quantity, rate, brokerage, tax} */
    @Transactional
    public String editLot(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        Lot old = lot(m, f);
        requireOpen(m, old.buyDate);
        LocalDate date = tradeDate(f, "date", m);
        Lot lot = old.copy();
        lot.buyDate = date;
        lot.qty = quantity(f);
        lot.rate = amount(f, "rate", "Price", 4);
        if (lot.rate.signum() == 0) throw new IllegalArgumentException("Enter the price");
        lot.brokerage = amount(f, "brokerage", "Brokerage", 3);
        lot.tax = amount(f, "tax", "Taxes", 3);
        lot.total = money(lot.qty.multiply(lot.rate)).add(lot.brokerage).add(lot.tax);
        Change c = new Change(m);
        c.touch(old.buyDate);
        c.touch(date);
        c.log("Buy", old.ticker, old.buyDate);
        c.log("Buy", old.ticker, date);
        if (!date.equals(old.buyDate)) {
            if (find(lots(m, old.ticker), date) != null)
                throw new IllegalArgumentException("There is already a " + old.ticker + " buy on " + date + "; edit that one instead");
            c.deleteLot(old.ticker, old.buyDate);
        }
        c.saveLot(lot);
        c.cash(old.total.subtract(lot.total));
        return c.apply("txn_" + m.name + "_EDIT_BUY_" + old.ticker, "Correct the " + old.buyDate + " buy of " + old.ticker + " to " + plain(lot.qty)
                + " at " + plain(lot.rate) + " on " + date + ", brokerage " + plain(lot.brokerage) + ", taxes " + plain(lot.tax));
    }

    /** Removes a wrongly entered open lot and gives its cost back to cash. {compositeid, ticker, buyDate} */
    @Transactional
    public String removeLot(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        Lot old = lot(m, f);
        requireOpen(m, old.buyDate);
        Change c = new Change(m);
        c.touch(old.buyDate);
        c.log("Buy", old.ticker, old.buyDate);
        c.deleteLot(old.ticker, old.buyDate);
        c.cash(old.total);
        return c.apply("txn_" + m.name + "_REMOVE_BUY_" + old.ticker, "Remove the " + old.buyDate + " buy of " + plain(old.qty) + " " + old.ticker);
    }

    /** Corrects date, price and charges of a sold row. {compositeid, ticker, buyDate, sellDate, date, rate, brokerage, tax} */
    @Transactional
    public String editSale(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        Sale s = sale(m, f);
        requireOpen(m, s.sellDate);
        LocalDate oldDate = s.sellDate, date = tradeDate(f, "date", m);
        if (date.isBefore(s.lot.buyDate)) throw new IllegalArgumentException("The sale is before the buy on " + s.lot.buyDate);
        BigDecimal oldNet = s.net;
        Change c = new Change(m);
        c.touch(oldDate);
        c.touch(date);
        if (!date.equals(oldDate)) {
            if (findSale(m, s.lot.ticker, s.lot.buyDate, date) != null)
                throw new IllegalArgumentException("There is already a sale of that lot on " + date + "; edit that one instead");
            c.deleteSale(s);
        }
        s.sellDate = date;
        s.rate = amount(f, "rate", "Price", 4);
        if (s.rate.signum() == 0 && s.lot.assetClassid != OPTION_CLASS) throw new IllegalArgumentException("Enter the price");
        s.brokerage = amount(f, "brokerage", "Brokerage", 3);
        s.tax = amount(f, "tax", "Taxes", 3);
        s.net = money(s.lot.qty.multiply(s.rate)).subtract(s.brokerage).subtract(s.tax);
        c.saveSale(s);
        c.cash(s.net.subtract(oldNet));
        return c.apply("txn_" + m.name + "_EDIT_SELL_" + s.lot.ticker, "Correct the " + oldDate + " sale of " + s.lot.ticker + " (bought " + s.lot.buyDate
                + ") to " + plain(s.rate) + " on " + date + ", brokerage " + plain(s.brokerage) + ", taxes " + plain(s.tax));
    }

    /** Undoes a sale: the shares go back to the open lot, the proceeds come out of cash. {compositeid, ticker, buyDate, sellDate} */
    @Transactional
    public String undoSale(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        Sale s = sale(m, f);
        requireOpen(m, s.sellDate);
        Lot lot = s.lot.copy();
        Lot open = find(lots(m, lot.ticker), lot.buyDate);
        if (open != null) {
            open.add(lot);
            lot = open;
        } else {
            BigDecimal price = latestPrice(lot.ticker);
            lot.cmp = price == null ? s.rate : price;
        }
        Change c = new Change(m);
        c.touch(s.sellDate);
        c.deleteSale(s);
        c.saveLot(lot);
        c.cash(s.net.negate());
        return c.apply("txn_" + m.name + "_UNDO_SELL_" + lot.ticker, "Undo the " + s.sellDate + " sale of " + plain(s.lot.qty) + " " + lot.ticker);
    }

    /** Latest premium of an option: EOD has no price file for it. {compositeid, ticker, price} */
    @Transactional
    public String setPrice(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        String ticker = text(f, "ticker").toUpperCase();
        List<Lot> lots = lots(m, ticker);
        if (lots.isEmpty()) throw new IllegalArgumentException("The model does not hold " + ticker);
        if (lots.get(0).assetClassid != OPTION_CLASS) throw new IllegalArgumentException(ticker + " gets its price from the EOD files");
        BigDecimal price = amount(f, "price", "Price", 4);
        Change c = new Change(m);
        for (Lot l : lots) {
            l.cmp = price;
            c.saveLot(l);
        }
        // EOD already ran today: put the price into today's value. Otherwise it is for the EOD to come.
        if (today().equals(m.eodDate)) c.touch(m.eodDate);
        return c.apply("price_" + m.name + "_" + ticker, "Price of " + ticker + " set to " + plain(price));
    }

    /** Works out the value and returns of the last EOD date again, with no change to the trades. {compositeid} */
    @Transactional
    public String recalculate(String adviserEmail, Map<String, String> f) {
        Model m = model(adviserEmail, number(f, "compositeid", "Composite").longValue(), true);
        if (m.eodDate == null || m.start != null && m.eodDate.isBefore(m.start))
            throw new IllegalArgumentException("EOD has not processed this portfolio yet; the next EOD will value it");
        Change c = new Change(m);
        c.touch(m.eodDate);
        return c.apply("recalculate_" + m.name, "Recalculate");
    }

    // ------------------------------------------------------------------------------------------------ statements

    /** Order and trade number of the mosl_transaction rows written here; rows from MOSL's files have real numbers. */
    static final String LOG_NO = "MODEL";

    /** STT, stamp duty, GST and the rest (exchange and SEBI fees) of a trade's total tax, by the page's standard rates. */
    static BigDecimal[] splitTax(Lot l, boolean buy, BigDecimal amount, BigDecimal brokerage, BigDecimal tax) {
        String t = (l.ticker + " " + l.name).toUpperCase();
        int c = l.assetClassid;
        boolean option = c == OPTION_CLASS;
        boolean liquid = !option && (t.matches(".*(LIQUID|GILT|GSEC|OVERNIGHT|BHARATBOND|EBBETF).*") || c >= 101010 && c < 300000);
        boolean etf = !option && !liquid && (t.matches(".*(BEES|\\bETF\\b|ETF$).*") || c >= 400000 && c < 406010 || c >= 500000 && c < 600000);
        double a = amount.doubleValue(), fees = a * ((option ? 0.03553 : 0.00307) + 0.0001) / 100;
        double stt = a * (option ? (buy ? 0 : 0.15) : liquid ? 0 : etf ? (buy ? 0 : 0.001) : 0.1) / 100;
        double stamp = buy ? a * (option ? 0.003 : 0.015) / 100 : 0;
        double gst = (brokerage.doubleValue() + fees) * 0.18, all = stt + stamp + gst + fees;
        // less tax typed than the rates give: every part shrinks alike
        double by = all > 0 && tax.doubleValue() < all - fees ? tax.doubleValue() / all : 1;
        BigDecimal s = scale3(stt * by), d = scale3(stamp * by), g = scale3(gst * by);
        return new BigDecimal[]{s, d, g, tax.subtract(s).subtract(d).subtract(g)};
    }

    private static BigDecimal scale3(double v) { return BigDecimal.valueOf(v).setScale(3, RoundingMode.HALF_UP); }

    /** Collects the statements of one change, and what it takes to put the MyISAM rows back. */
    private class Change {
        final Model m;
        final List<String> statements = new ArrayList<>(), undo = new ArrayList<>();
        /** The portfolio as it will be after the statements, to value it on the EOD date. */
        final Map<String, Lot> lotsAfter = new LinkedHashMap<>();
        final Map<String, Sale> salesAfter = new LinkedHashMap<>();
        /** Sold rows this change writes (or removes: null), and the days whose buys or sells must be logged again. */
        final Map<String, Sale> salesChanged = new LinkedHashMap<>();
        final Set<String> logged = new LinkedHashSet<>();
        BigDecimal cashAfter;
        boolean eodDateTouched;

        Change(Model m) {
            this.m = m;
            this.cashAfter = m.cash;
            for (Lot l : lots(m, null)) lotsAfter.put(l.ticker + "|" + l.buyDate, l);
            // only sales after the EOD date matter for that day's value
            if (m.eodDate != null) for (Sale s : sales(m, "AND sell_date > '" + m.eodDate + "'")) salesAfter.put(key(s), s);
        }

        private String key(Sale s) { return s.lot.ticker + "|" + s.lot.buyDate + "|" + s.sellDate; }

        /** A trade on this date is added, changed or removed. If EOD has processed the date, its value and returns are redone. */
        void touch(LocalDate date) {
            if (date.equals(m.eodDate)) eodDateTouched = true;
        }

        /** The trade log (mosl_transaction) of this stock, side and day is written again from the result of this change. */
        void log(String side, String ticker, LocalDate date) {
            logged.add(side + "|" + date + "|" + ticker);
        }

        /**
         * One mosl_transaction row per stock, side and day, already processed ('Y') so that ap_process_mosl_transactions
         * leaves it alone. A day's buys are what is still held of them plus what has been sold since.
         */
        void writeLog() {
            if (logged.isEmpty()) return;
            List<String> codes = new ArrayList<>();
            jdbc.query("SELECT c.moslcode FROM moslcode_memberid c LEFT JOIN mosl_transaction t ON t.moslcode = c.moslcode AND t.portfolioid = ? "
                    + "WHERE c.memberid = ? GROUP BY c.moslcode ORDER BY MAX(t.date) DESC, c.moslcode",
                    (ResultSet rs) -> { codes.add(rs.getString(1)); }, m.portfolioid, m.memberid);
            if (codes.isEmpty())
                throw new IllegalArgumentException("Member " + m.memberid + " has no code in moslcode_memberid, so the trade cannot be logged in mosl_transaction");
            String code = "'" + sql(codes.get(0)) + "'";
            for (String k : logged) {
                String[] p = k.split("\\|", 3);
                boolean buy = "Buy".equals(p[0]);
                String date = p[1], ticker = p[2];
                Map<String, Sale> sold = new LinkedHashMap<>();
                for (Sale s : sales(m, "AND ticker = '" + sql(ticker) + "' AND " + (buy ? "buy_date" : "sell_date") + " = '" + date + "'")) sold.put(key(s), s);
                for (Map.Entry<String, Sale> e : salesChanged.entrySet()) {
                    Sale s = e.getValue();
                    if (s == null) sold.remove(e.getKey());
                    else if (s.lot.ticker.equals(ticker) && (buy ? s.lot.buyDate : s.sellDate).toString().equals(date)) sold.put(e.getKey(), s);
                }
                Lot any = buy ? lotsAfter.get(ticker + "|" + date) : null;
                BigDecimal qty = ZERO, brokerage = ZERO, tax = ZERO, net = ZERO;
                if (any != null) { qty = any.qty; brokerage = any.brokerage; tax = any.tax; net = any.total; }
                for (Sale s : sold.values()) {
                    any = s.lot;
                    qty = qty.add(s.lot.qty);
                    brokerage = brokerage.add(buy ? s.lot.brokerage : s.brokerage);
                    tax = tax.add(buy ? s.lot.tax : s.tax);
                    net = net.add(buy ? s.lot.total : s.net);
                }
                statements.add("DELETE FROM mosl_transaction WHERE moslcode = " + code + " AND portfolioid = " + m.portfolioid + " AND date = '" + date
                        + "' AND script_name = '" + sql(ticker) + "' AND sell_buy = '" + p[0] + "'");
                if (any == null) continue;
                BigDecimal amount = buy ? net.subtract(brokerage).subtract(tax) : net.add(brokerage).add(tax);
                BigDecimal[] t = splitTax(any, buy, amount, brokerage, tax);
                statements.add("INSERT INTO mosl_transaction (moslcode, exchange, date, script_name, sell_buy, quantity, rate, amount, brokerage, txn_charges, "
                        + "service_tax, stamp_duty, stt_ctt, net_rate, net_amount, order_no, trade_no, is_processed, portfolioid) VALUES (" + code + ", '"
                        + (any.assetClassid == OPTION_CLASS ? "NSE-FO" : "NSE-EQ") + "', '" + date + "', '" + sql(ticker) + "', '" + p[0] + "', " + plain(qty) + ", "
                        + plain(amount.divide(qty, 4, RoundingMode.HALF_UP)) + ", " + plain(amount) + ", " + plain(brokerage) + ", " + plain(t[3]) + ", " + plain(t[2])
                        + ", " + plain(t[1]) + ", " + plain(t[0]) + ", " + plain(net.divide(qty, 4, RoundingMode.HALF_UP)) + ", " + plain(net) + ", '" + LOG_NO + "', '"
                        + LOG_NO + "', 'Y', " + m.portfolioid + ")");
            }
        }

        /** Value at the close of the EOD date: trades entered for later days are taken out again. */
        BigDecimal valueOnEodDate() {
            BigDecimal value = cashAfter;
            for (Lot l : lotsAfter.values())
                value = value.add(l.buyDate.isAfter(m.eodDate) ? l.total : money(l.qty.multiply(l.cmp)));
            for (Sale s : salesAfter.values()) {
                if (!s.sellDate.isAfter(m.eodDate)) continue;
                value = value.subtract(s.net);
                if (s.lot.buyDate.isAfter(m.eodDate)) {
                    value = value.add(s.lot.total);
                } else {
                    BigDecimal price = null;
                    for (Lot l : lotsAfter.values()) if (l.ticker.equals(s.lot.ticker)) price = l.cmp;
                    if (price == null) price = latestPrice(s.lot.ticker);
                    value = value.add(money(s.lot.qty.multiply(price == null ? s.rate : price)));
                }
            }
            return value.setScale(2, RoundingMode.DOWN);
        }

        /** The portfolio part of ap_update_wealth_data, for this portfolio on the EOD date. */
        void recalculateEodDate() {
            String date = "'" + m.eodDate + "'", value = plain(valueOnEodDate());
            String on = m.where() + " AND date = " + date, ids = m.memberid + ", " + m.portfolioid + ", ";
            BigDecimal old = jdbc.query("SELECT value FROM portfolio_value_history" + on + " AND 1 = ?",
                    rs -> rs.next() ? rs.getBigDecimal(1) : null, 1);
            undo.add(old == null ? "DELETE FROM portfolio_value_history" + on : valueSql(ids, date, plain(old)));
            undo.add("DELETE FROM portfolio_asset_allocation" + on);
            jdbc.query("SELECT asset_class_group, value, value_percent FROM portfolio_asset_allocation" + on + " AND 1 = ?", (ResultSet rs) -> {
                undo.add("INSERT INTO portfolio_asset_allocation (memberid, portfolioid, date, asset_class_group, value, value_percent) VALUES ("
                        + ids + date + ", '" + sql(rs.getString(1)) + "', " + plain(nz(rs.getBigDecimal(2))) + ", " + plain(nz(rs.getBigDecimal(3))) + ")");
            }, 1);

            statements.add(valueSql(ids, date, value));
            statements.add("DELETE FROM portfolio_asset_allocation" + on);
            statements.add("INSERT INTO portfolio_asset_allocation (memberid, portfolioid, date, asset_class_group, value, value_percent) SELECT "
                    + ids + date + ", b.asset_class_group, ROUND(SUM(a.market_value), 2), ROUND(SUM(a.market_value) / " + value + ", 4) "
                    + "FROM portfolio_holdings a JOIN asset_classification b ON a.asset_classid = b.classid WHERE a.memberid = " + m.memberid
                    + " AND a.portfolioid = " + m.portfolioid + " GROUP BY b.asset_class_group");
            statements.add("CALL ap_process_portfolio_returns()");
            statements.add("UPDATE portfolio SET market_value = " + value + ", net_profit = " + value + " - net_investment, "
                    + "holding_period = ROUND(DATEDIFF(" + date + ", start_date) / 365.25, 2), "
                    + "absolute_return = ROUND(" + value + " / NULLIF(net_investment, 0) - 1, 4)" + m.where());
            statements.add("UPDATE portfolio a JOIN portfolio_twrr_summary b ON a.memberid = b.memberid AND a.portfolioid = b.portfolioid "
                    + "SET a.annualized_return = b.returns_twrr_since_inception WHERE b.benchmarkid = 0 AND a.memberid = " + m.memberid
                    + " AND a.portfolioid = " + m.portfolioid);
        }

        private String valueSql(String ids, String date, String value) {
            return "INSERT INTO portfolio_value_history (memberid, portfolioid, date, value) VALUES (" + ids + date + ", " + value
                    + ") ON DUPLICATE KEY UPDATE value = " + value;
        }

        void deleteLot(String ticker, LocalDate buyDate) {
            lotsAfter.remove(ticker + "|" + buyDate);
            statements.add("DELETE FROM portfolio_holdings" + m.where() + " AND buy_date = '" + buyDate + "' AND ticker = '" + sql(ticker) + "'");
        }

        void saveLot(Lot l) {
            lotsAfter.put(l.ticker + "|" + l.buyDate, l);
            BigDecimal mv = money(l.qty.multiply(l.cmp));
            double years = years(l.buyDate, today()), ret = ret(mv, l.total);
            Map<String, String> v = lotColumns(m, l);
            v.put("cmp", plain(l.cmp));
            v.put("market_value", plain(mv));
            v.put("holding_period", dec(years));
            v.put("net_profit", plain(mv.subtract(l.total)));
            v.put("absolute_return", dec(ret));
            v.put("annualized_return", dec(annual(ret, years)));
            statements.add(upsert("portfolio_holdings", v));
        }

        void deleteSale(Sale s) {
            salesAfter.remove(key(s));
            salesChanged.put(key(s), null);
            log("Sell", s.lot.ticker, s.sellDate);
            statements.add(deleteSaleSql(s));
            undo.add(saleSql(s));
        }

        /** A second sale of the same lot on the same day joins the row already there (one row per lot and sell date). */
        void addSale(Sale s) {
            Sale old = findSale(m, s.lot.ticker, s.lot.buyDate, s.sellDate);
            if (old != null) {
                BigDecimal q = old.lot.qty.add(s.lot.qty);
                s.rate = old.lot.qty.multiply(old.rate).add(s.lot.qty.multiply(s.rate)).divide(q, 4, RoundingMode.HALF_UP);
                s.brokerage = s.brokerage.add(old.brokerage);
                s.tax = s.tax.add(old.tax);
                s.net = s.net.add(old.net);
                s.lot.add(old.lot);
            }
            saveSale(s);
        }

        void saveSale(Sale s) {
            salesAfter.put(key(s), s);
            salesChanged.put(key(s), s);
            log("Sell", s.lot.ticker, s.sellDate);
            Sale old = findSale(m, s.lot.ticker, s.lot.buyDate, s.sellDate);
            undo.add(old == null ? deleteSaleSql(s) : saleSql(old));
            statements.add(saleSql(s));
        }

        String deleteSaleSql(Sale s) {
            return "DELETE FROM portfolio_historical_holdings" + m.where() + " AND buy_date = '" + s.lot.buyDate + "' AND ticker = '"
                    + sql(s.lot.ticker) + "' AND sell_date = '" + s.sellDate + "'";
        }

        String saleSql(Sale s) {
            double years = years(s.lot.buyDate, s.sellDate), ret = ret(s.net, s.lot.total);
            Map<String, String> v = lotColumns(m, s.lot);
            v.put("sell_date", "'" + s.sellDate + "'");
            v.put("sell_rate", plain(s.rate));
            v.put("brokerage_sell", plain(s.brokerage));
            v.put("tax_sell", plain(s.tax));
            v.put("net_sell", plain(s.net));
            v.put("net_sell_rate", plain(s.net.divide(s.lot.qty, 4, RoundingMode.HALF_UP)));
            v.put("holding_period", dec(years));
            v.put("net_profit", plain(s.net.subtract(s.lot.total)));
            v.put("absolute_return", dec(ret));
            v.put("annualized_return", dec(annual(ret, years)));
            v.put("fin_year", "'" + finYear(s.sellDate) + "'");
            return upsert("portfolio_historical_holdings", v);
        }

        void cash(BigDecimal move) {
            cashAfter = m.cash.add(move);
            if (cashAfter.signum() < 0)
                throw new IllegalArgumentException("Not enough cash: this needs " + plain(move.negate()) + " and the model has " + plain(m.cash)
                        + " (short by " + plain(cashAfter.negate()) + ")");
            String c = plain(cashAfter);
            statements.add("UPDATE portfolio_holdings SET quantity = 1, rate = " + c + ", total_cost = " + c + ", net_rate = " + c + ", cmp = " + c
                    + ", market_value = " + c + m.where() + " AND ticker = '" + CASH + "'");
        }

        String apply(String tag, String what) {
            Integer free = jdbc.queryForObject("SELECT IFNULL(IS_FREE_LOCK('timelineofwealth_eod'), 1)", Integer.class);
            if (free != null && free == 0) throw new IllegalArgumentException("EOD is running; try again when it has finished");
            writeLog();
            if (eodDateTouched) recalculateEodDate();
            String heading = m.name + " model (member " + m.memberid + " portfolio " + m.portfolioid + "): " + what
                    + ". Cash " + plain(m.cash) + " -> " + plain(cashAfter) + "."
                    + (eodDateTouched ? " Value and returns of " + m.eodDate + " worked out again." : "") + ORDER_NOTE;
            try {
                String file = pmsSqlScriptService.applyAndSave(tag, heading.replaceAll("[\\r\\n]", " "), statements);
                logger.info(heading);
                return file;
            } catch (RuntimeException e) {
                for (String u : undo) {
                    try {
                        jdbc.update(u);
                    } catch (RuntimeException x) {
                        logger.error("Could not put back a row, run by hand: {}", u, x);
                    }
                }
                if (e instanceof IllegalArgumentException || e instanceof java.io.UncheckedIOException) throw e;
                logger.error("Not saved: {}", heading, e);
                Throwable root = e;
                while (root.getCause() != null) root = root.getCause();
                throw new IllegalArgumentException("Nothing was saved. The database said: " + root.getMessage(), e);
            }
        }
    }

    private static Map<String, String> lotColumns(Model m, Lot l) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("memberid", String.valueOf(m.memberid));
        v.put("portfolioid", String.valueOf(m.portfolioid));
        v.put("buy_date", "'" + l.buyDate + "'");
        v.put("ticker", "'" + sql(l.ticker) + "'");
        v.put("name", "'" + sql(l.name) + "'");
        v.put("short_name", "'" + sql(l.shortName) + "'");
        v.put("asset_classid", String.valueOf(l.assetClassid));
        v.put("subindustryid", String.valueOf(l.subindustryid));
        v.put("quantity", plain(l.qty));
        v.put("rate", plain(l.rate));
        v.put("brokerage", plain(l.brokerage));
        v.put("tax", plain(l.tax));
        v.put("total_cost", plain(l.total));
        v.put("net_rate", plain(l.total.divide(l.qty, 4, RoundingMode.HALF_UP)));
        return v;
    }

    private static String upsert(String table, Map<String, String> v) {
        Set<String> key = new HashSet<>(Arrays.asList("memberid", "portfolioid", "buy_date", "ticker", "sell_date"));
        StringJoiner set = new StringJoiner(", ");
        for (Map.Entry<String, String> e : v.entrySet()) if (!key.contains(e.getKey())) set.add(e.getKey() + " = " + e.getValue());
        return "INSERT INTO " + table + " (" + String.join(", ", v.keySet()) + ") VALUES (" + String.join(", ", v.values())
                + ") ON DUPLICATE KEY UPDATE " + set;
    }

    // ------------------------------------------------------------------------------------------------ lookups

    private Model model(String adviserEmail, long compositeid, boolean lock) {
        Composite comp = adviserService.getOwnComposite(adviserEmail, compositeid);
        Model m = new Model();
        m.compositeid = compositeid;
        m.memberid = comp.getAdviserMemberid();
        m.portfolioid = comp.getPortfolioid();
        m.name = comp.getName();
        Boolean exists = jdbc.query("SELECT start_date FROM portfolio WHERE memberid = ? AND portfolioid = ?", rs -> {
            if (!rs.next()) return false;
            m.start = rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate();
            return true;
        }, m.memberid, m.portfolioid);
        if (!exists) throw new IllegalArgumentException(m.name + " has no model portfolio yet; create it on Composites & Models");
        // the lock makes a second save wait for the first, so both see the right cash
        List<BigDecimal> cash = jdbc.queryForList("SELECT market_value FROM portfolio_holdings WHERE memberid = ? AND portfolioid = ? AND ticker = '"
                + CASH + "'" + (lock ? " FOR UPDATE" : ""), BigDecimal.class, m.memberid, m.portfolioid);
        if (cash.size() != 1) throw new IllegalArgumentException(m.name + " model portfolio should have one " + CASH + " row but has " + cash.size());
        m.cash = nz(cash.get(0));
        Date eod = jdbc.queryForObject("SELECT MAX(date_today) FROM setup_dates", Date.class);
        m.eodDate = eod == null ? null : eod.toLocalDate();
        return m;
    }

    private List<Lot> lots(Model m, String ticker) {
        List<Lot> out = new ArrayList<>();
        jdbc.query("SELECT * FROM portfolio_holdings WHERE memberid = ? AND portfolioid = ? AND ticker <> '" + CASH + "' AND quantity > 0"
                        + (ticker == null ? "" : " AND ticker = '" + sql(ticker) + "'") + " ORDER BY ticker, buy_date",
                (ResultSet rs) -> {
                    Lot l = readLot(rs);
                    l.cmp = nz(rs.getBigDecimal("cmp"));
                    out.add(l);
                }, m.memberid, m.portfolioid);
        return out;
    }

    private List<Sale> sales(Model m, String tail) {
        List<Sale> out = new ArrayList<>();
        jdbc.query("SELECT * FROM portfolio_historical_holdings WHERE memberid = ? AND portfolioid = ? AND quantity > 0 " + tail, (ResultSet rs) -> {
            Sale s = new Sale();
            s.lot = readLot(rs);
            s.sellDate = rs.getDate("sell_date").toLocalDate();
            s.rate = nz(rs.getBigDecimal("sell_rate"));
            s.brokerage = nz(rs.getBigDecimal("brokerage_sell"));
            s.tax = nz(rs.getBigDecimal("tax_sell"));
            s.net = nz(rs.getBigDecimal("net_sell"));
            out.add(s);
        }, m.memberid, m.portfolioid);
        return out;
    }

    private static Lot readLot(ResultSet rs) throws SQLException {
        Lot l = new Lot();
        l.buyDate = rs.getDate("buy_date").toLocalDate();
        l.ticker = rs.getString("ticker");
        l.name = rs.getString("name");
        l.shortName = rs.getString("short_name");
        l.assetClassid = rs.getInt("asset_classid");
        l.subindustryid = rs.getInt("subindustryid");
        l.qty = rs.getBigDecimal("quantity");
        l.rate = nz(rs.getBigDecimal("rate"));
        l.brokerage = nz(rs.getBigDecimal("brokerage"));
        l.tax = nz(rs.getBigDecimal("tax"));
        l.total = nz(rs.getBigDecimal("total_cost"));
        return l;
    }

    private static Lot find(List<Lot> lots, LocalDate buyDate) {
        for (Lot l : lots) if (l.buyDate.equals(buyDate)) return l;
        return null;
    }

    private Lot lot(Model m, Map<String, String> f) {
        Lot l = find(lots(m, text(f, "ticker")), date(f, "buyDate"));
        if (l == null) throw new IllegalArgumentException("That buy is no longer there; reload the page");
        return l;
    }

    private Sale findSale(Model m, String ticker, LocalDate buyDate, LocalDate sellDate) {
        List<Sale> l = sales(m, "AND ticker = '" + sql(ticker) + "' AND buy_date = '" + buyDate + "' AND sell_date = '" + sellDate + "'");
        return l.isEmpty() ? null : l.get(0);
    }

    private Sale sale(Model m, Map<String, String> f) {
        Sale s = findSale(m, text(f, "ticker"), date(f, "buyDate"), date(f, "sellDate"));
        if (s == null) throw new IllegalArgumentException("That sale is no longer there; reload the page");
        return s;
    }

    /** Name, classes and latest price: from stock_universe, or from the page for an option. */
    private Lot security(String ticker, Map<String, String> f) {
        Lot l = new Lot();
        if ("true".equals(f.get("option"))) {
            l.ticker = ticker;
            l.name = text(f, "name");
            if (l.name.isEmpty() || l.name.length() > 100) throw new IllegalArgumentException("The option needs a name of up to 100 characters");
            if (lotSize(l.name) <= 0) throw new IllegalArgumentException("Enter the option's lot size");
            l.shortName = l.name;
            l.assetClassid = OPTION_CLASS;
            return l;
        }
        jdbc.query("SELECT ticker, name, short_name, asset_classid, subindustryid, latest_price FROM stock_universe WHERE ticker = ?", (ResultSet rs) -> {
            l.ticker = rs.getString(1);
            l.name = rs.getString(2);
            l.shortName = rs.getString(3);
            l.assetClassid = rs.getInt(4);
            l.subindustryid = rs.getInt(5);
            l.cmp = rs.getBigDecimal(6);
        }, ticker);
        if (l.ticker == null) throw new IllegalArgumentException(ticker + " is not in the stock list, so EOD could not price it. Add it to stock_universe first.");
        if (l.name == null) l.name = l.ticker;
        if (l.shortName == null) l.shortName = l.name;
        return l;
    }

    private BigDecimal latestPrice(String ticker) {
        BigDecimal p = jdbc.query("SELECT latest_price FROM stock_universe WHERE ticker = ?", rs -> rs.next() ? rs.getBigDecimal(1) : null, ticker);
        return p == null || p.signum() <= 0 ? null : p;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Overridden in tests. */
    LocalDate today() { return LocalDate.now(); }

    private LocalDate firstOpen(Model m) {
        LocalDate first = m.eodDate == null ? today() : m.eodDate;
        return m.start != null && m.start.isAfter(first) ? m.start : first;
    }

    private boolean isOpen(Model m, LocalDate d) {
        // the EOD date had prices, so it was a trading day even if it is a Saturday or Sunday
        return !d.isBefore(firstOpen(m)) && (d.equals(m.eodDate) || weekday(d));
    }

    private static boolean weekday(LocalDate d) {
        return d.getDayOfWeek().getValue() < 6;
    }

    private void requireOpen(Model m, LocalDate d) {
        if (isOpen(m, d)) return;
        if (m.eodDate != null && d.isBefore(m.eodDate))
            throw new IllegalArgumentException(d + " is locked: EOD has moved on to " + m.eodDate
                    + ", and changing older trades would no longer match the cash and values of the days since");
        if (m.start != null && d.isBefore(m.start))
            throw new IllegalArgumentException(d + " is before the model portfolio started (" + m.start + ")");
        throw new IllegalArgumentException(d + " is a Saturday or Sunday");
    }

    private LocalDate tradeDate(Map<String, String> f, String key, Model m) {
        LocalDate d = date(f, key);
        requireOpen(m, d);
        return d;
    }

    private static LocalDate date(Map<String, String> f, String key) {
        try {
            return LocalDate.parse(text(f, key).substring(0, 10));
        } catch (Exception e) {
            throw new IllegalArgumentException("Enter the date");
        }
    }

    private static BigDecimal quantity(Map<String, String> f) {
        BigDecimal q = number(f, "quantity", "Quantity").setScale(4, RoundingMode.HALF_UP);
        if (q.signum() <= 0) throw new IllegalArgumentException("Quantity must be more than zero");
        if (q.stripTrailingZeros().scale() > 0) throw new IllegalArgumentException("Quantity must be a whole number");
        return q;
    }

    private static BigDecimal amount(Map<String, String> f, String key, String label, int scale) {
        BigDecimal v = number(f, key, label).setScale(scale, RoundingMode.HALF_UP);
        if (v.signum() < 0) throw new IllegalArgumentException(label + " cannot be negative");
        return v;
    }

    private static BigDecimal number(Map<String, String> f, String key, String label) {
        try {
            return new BigDecimal(text(f, key).replace(",", ""));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a number");
        }
    }

    private static String text(Map<String, String> f, String key) {
        String s = f.get(key);
        return s == null ? "" : s.replaceAll("[\\r\\n\\t]", " ").trim();
    }

    static BigDecimal share(BigDecimal amount, BigDecimal part, BigDecimal whole) {
        return amount.multiply(part).divide(whole, 3, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal v) { return v.setScale(3, RoundingMode.HALF_UP); }

    private static BigDecimal nz(BigDecimal v) { return v == null ? ZERO : v; }

    private static String plain(BigDecimal v) {
        return v.signum() == 0 ? "0" : v.stripTrailingZeros().toPlainString();
    }

    private static String dec(double v) {
        return BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private static double years(LocalDate from, LocalDate to) {
        return Math.max(0, Math.round(ChronoUnit.DAYS.between(from, to) / 365.25 * 100) / 100.0);
    }

    private static double ret(BigDecimal value, BigDecimal cost) {
        return cost.signum() == 0 ? 0 : value.doubleValue() / cost.doubleValue() - 1;
    }

    /** Same rule as EOD: per year only when held for more than a year. */
    private static double annual(double ret, double years) {
        return years > 1 && ret > -1 ? Math.pow(1 + ret, 1 / years) - 1 : ret;
    }

    static String finYear(LocalDate d) {
        return "FY" + (d.getMonthValue() < 4 ? d.getYear() : d.getYear() + 1);
    }

    private static String sql(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "''");
    }
}
