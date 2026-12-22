package com.timelineofwealth.service;

import com.timelineofwealth.entities.Composite;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/** Buys, sells, corrections and cash of ModelTransactionService, on in-memory tables (no database needed). */
public class ModelTransactionServiceTest {
    // Mon 7 to Fri 11 December 2026; EOD has not run since the 7th, so all of them are open
    private static final LocalDate D0 = LocalDate.of(2026, 12, 7), D1 = D0.plusDays(1), D2 = D0.plusDays(2), D3 = D0.plusDays(3), D4 = D0.plusDays(4);
    private LocalDate today = D4, eodDate = D0;
    private final Map<String, String> values = new TreeMap<>();
    private final List<String> other = new ArrayList<>();

    private final List<Map<String, String>> holdings = new ArrayList<>(), sold = new ArrayList<>();
    private List<String> last = new ArrayList<>();
    /** mosl_transaction, by "date ticker side". */
    private final Map<String, Map<String, String>> log = new TreeMap<>();
    private boolean noCode;
    private boolean failSave, eodRunning;
    private ModelTransactionService service;

    @Before
    public void setUp() {
        Map<String, String> cash = new LinkedHashMap<>();
        cash.put("memberid", "1"); cash.put("portfolioid", "5"); cash.put("buy_date", D0.toString());
        cash.put("ticker", "MOSL_CASH"); cash.put("quantity", "1"); cash.put("market_value", "200000");
        holdings.add(cash);
        AdviserService adviser = Mockito.mock(AdviserService.class);
        Composite c = Mockito.mock(Composite.class);
        Mockito.when(c.getAdviserMemberid()).thenReturn(1L);
        Mockito.when(c.getPortfolioid()).thenReturn(5);
        Mockito.when(c.getName()).thenReturn("CLAUDE-TACTICAL");
        Mockito.when(adviser.getOwnComposite("me", 5L)).thenReturn(c);
        service = new ModelTransactionService(new FakeJdbc(), adviser, new PmsSqlScriptService("unused") {
            @Override
            public String applyAndSave(String tag, String heading, List<String> statements) {
                last = statements;
                for (String s : statements) run(s);
                if (failSave) throw new java.io.UncheckedIOException("no file", new java.io.IOException());
                return tag;
            }
        }) {
            @Override
            LocalDate today() { return today; }
        };
    }

    @Test
    public void buyTakesValueAndChargesFromCash() {
        trade("BUY", "AAA", D1, "100", "500", "150", "85.5");
        assertCash("149764.5");
        assertEquals("50235.5", lot("AAA", D1).get("total_cost"));
    }

    @Test
    public void sellUsesOldestLotsAndSplitsCosts() {
        trade("BUY", "AAA", D1, "100", "500", "150", "60");
        trade("BUY", "AAA", D2, "50", "600", "90", "35");
        trade("SELL", "AAA", D3, "120", "700", "252", "130");
        assertNull(lot("AAA", D1));
        assertEquals("30", lot("AAA", D2).get("quantity"));
        assertEquals("54", lot("AAA", D2).get("brokerage"));
        assertEquals(2, sold.size());
        assertEquals("100", sold.get(0).get("quantity"));
        assertEquals("210", sold.get(0).get("brokerage_sell"));
        assertEquals("42", sold.get(1).get("brokerage_sell"));
        assertEquals("36", sold.get(1).get("brokerage"));
        BigDecimal net = n(sold.get(0).get("net_sell")).add(n(sold.get(1).get("net_sell")));
        assertEquals(0, net.compareTo(n("83618")));                 // 84000 - 252 - 130, whatever the rounding
        assertCash("203283");                                       // 200000 - 50210 - 30125 + 83618
    }

    @Test
    public void unevenSplitStillAddsUp() {
        trade("BUY", "AAA", D1, "1", "100", "0", "0");
        trade("BUY", "AAA", D2, "2", "100", "0", "0");
        trade("SELL", "AAA", D3, "3", "111.11", "10", "1.01");
        BigDecimal b = ModelTransactionServiceTest.n("0"), net = b;
        for (Map<String, String> s : sold) { b = b.add(n(s.get("brokerage_sell"))); net = net.add(n(s.get("net_sell"))); }
        assertEquals(0, b.compareTo(n("10")));
        assertEquals(0, net.compareTo(n("322.32")));
        assertCash("200022.32");
    }

    @Test
    public void sameDayTradesJoinOneRow() {
        trade("BUY", "AAA", D1, "10", "100", "5", "1");
        trade("BUY", "AAA", D1, "30", "120", "5", "1");
        assertEquals("40", lot("AAA", D1).get("quantity"));
        assertEquals("115", lot("AAA", D1).get("rate"));
        trade("SELL", "AAA", D3, "10", "130", "5", "1");
        trade("SELL", "AAA", D3, "10", "150", "5", "1");
        assertEquals(1, sold.size());
        assertEquals("20", sold.get(0).get("quantity"));
        assertEquals("140", sold.get(0).get("sell_rate"));
        assertEquals("2788", sold.get(0).get("net_sell"));
        assertEquals("20", lot("AAA", D1).get("quantity"));
    }

    @Test
    public void editRemoveAndUndoGiveTheCashBack() {
        trade("BUY", "AAA", D1, "100", "500", "150", "60");
        service.editLot("me", f("ticker", "AAA", "buyDate", D1, "date", D2, "quantity", "100", "rate", "510", "brokerage", "100", "tax", "50"));
        assertNull(lot("AAA", D1));
        assertCash("148850");
        trade("SELL", "AAA", D3, "100", "600", "100", "50");
        assertCash("208700");
        LocalDate d4 = D3.plusDays(1);
        service.editSale("me", f("ticker", "AAA", "buyDate", D2, "sellDate", D3, "date", d4, "rate", "610", "brokerage", "100", "tax", "50"));
        assertEquals(1, sold.size());
        assertCash("209700");
        service.undoSale("me", f("ticker", "AAA", "buyDate", D2, "sellDate", d4));
        assertEquals(0, sold.size());
        assertCash("148850");
        service.removeLot("me", f("ticker", "AAA", "buyDate", D2));
        assertCash("200000");
        assertEquals(1, holdings.size());
    }

    @Test
    public void undoOfPartSaleRestoresTheLot() {
        trade("BUY", "AAA", D1, "90", "333.33", "33.33", "12.34");
        String cost = lot("AAA", D1).get("total_cost");
        trade("SELL", "AAA", D3, "29", "400", "25", "20");
        service.undoSale("me", f("ticker", "AAA", "buyDate", D1, "sellDate", D3));
        assertEquals("90", lot("AAA", D1).get("quantity"));
        assertEquals("33.33", lot("AAA", D1).get("brokerage"));
        assertEquals(cost, lot("AAA", D1).get("total_cost"));
    }

    @Test
    public void refusesBadTrades() {
        refused("Not enough cash", () -> trade("BUY", "AAA", D1, "1000", "500", "0", "0"));
        refused("not in the stock list", () -> trade("BUY", "NOPE", D1, "1", "1", "0", "0"));
        refused("locked", () -> trade("BUY", "AAA", D0.minusDays(3), "1", "1", "0", "0"));
        today = D4.plusDays(3);
        refused("Saturday or Sunday", () -> trade("BUY", "AAA", D4.plusDays(1), "1", "1", "0", "0"));
        refused("whole number", () -> trade("BUY", "AAA", D1, "1.5", "1", "0", "0"));
        refused("does not hold", () -> trade("SELL", "AAA", D1, "1", "1", "0", "0"));
        refused("Cash changes by itself", () -> trade("BUY", "MOSL_CASH", D1, "1", "1", "0", "0"));
        trade("BUY", "AAA", D2, "10", "100", "0", "0");
        refused("bought after that date", () -> trade("SELL", "AAA", D1, "5", "100", "0", "0"));
        refused("Enter the price", () -> trade("SELL", "AAA", D3, "5", "0", "0", "0"));
    }

    @Test
    public void failedSavePutsSoldRowsBack() {
        trade("BUY", "AAA", D1, "10", "100", "0", "0");
        trade("SELL", "AAA", D3, "4", "110", "0", "0");
        Map<String, String> before = new LinkedHashMap<>(sold.get(0));
        failSave = true;
        try { trade("SELL", "AAA", D3, "3", "120", "0", "0"); fail(); } catch (java.io.UncheckedIOException e) { /* expected */ }
        assertEquals(Collections.singletonList(before), sold);      // InnoDB rows are undone by the real rollback
    }

    @Test
    public void optionBuyPriceAndWorthlessExpiry() {
        Map<String, String> b = f("side", "BUY", "ticker", "NIFTY-29DEC26-26000CE", "date", D1, "quantity", "130", "rate", "80", "brokerage", "40", "tax", "11",
                "option", "true", "name", "NIFTY 29DEC26 26000 CE (lot 65)");
        service.add("me", b);
        assertCash("189549");
        assertEquals("701020", lot("NIFTY-29DEC26-26000CE", D1).get("asset_classid"));
        service.setPrice("me", f("ticker", "NIFTY-29DEC26-26000CE", "price", "120"));
        assertEquals("15600", lot("NIFTY-29DEC26-26000CE", D1).get("market_value"));
        assertCash("189549");
        trade("SELL", "NIFTY-29DEC26-26000CE", D3, "130", "0", "0", "0");
        assertEquals("-10451", sold.get(0).get("net_profit"));
        assertCash("189549");
        assertEquals(1, holdings.size());
    }

    @Test
    public void olderTradesAreLockedAfterTheNextEod() {
        trade("BUY", "AAA", D1, "100", "500", "0", "0");
        trade("SELL", "AAA", D2, "40", "505", "0", "0");
        eodDate = D3;
        refused("locked", () -> service.editLot("me", f("ticker", "AAA", "buyDate", D1, "date", D3, "quantity", "10", "rate", "1", "brokerage", "0", "tax", "0")));
        refused("locked", () -> service.removeLot("me", f("ticker", "AAA", "buyDate", D1)));
        refused("locked", () -> service.undoSale("me", f("ticker", "AAA", "buyDate", D1, "sellDate", D2)));
        refused("locked", () -> service.editSale("me", f("ticker", "AAA", "buyDate", D1, "sellDate", D2, "date", D3, "rate", "1", "brokerage", "0", "tax", "0")));
        trade("SELL", "AAA", D3, "10", "505", "0", "0");            // selling an old holding on an open date is fine
        assertCash("175250");
    }

    @Test
    public void onSundayMondayIsOpen() {
        eodDate = D4;                                               // Friday
        today = D4.plusDays(2);                                     // Sunday
        assertEquals("2026-12-11", service.overview("me", 5).get("firstOpenDate"));
        assertEquals("2026-12-14", service.overview("me", 5).get("suggestedDate"));
        refused("Saturday or Sunday", () -> trade("BUY", "AAA", D4.plusDays(1), "1", "500", "0", "0"));
        trade("BUY", "AAA", D4.plusDays(3), "10", "500", "0", "0");
        LocalDate mon = D4.plusDays(3), tue = D4.plusDays(4);       // Monday is a holiday: move it to Tuesday
        service.editLot("me", f("ticker", "AAA", "buyDate", mon, "date", tue, "quantity", "10", "rate", "500", "brokerage", "0", "tax", "0"));
        refused("Saturday or Sunday", () -> service.editLot("me", f("ticker", "AAA", "buyDate", tue, "date", D4.plusDays(2), "quantity", "10", "rate", "500", "brokerage", "0", "tax", "0")));
        assertTrue(values.isEmpty());                               // Friday's value is not touched
        assertCash("195000");
    }

    @Test
    public void suggestsTodayAndNeverBeforeTheStart() {
        eodDate = D2;
        today = D3;
        assertEquals("2026-12-09", service.overview("me", 5).get("firstOpenDate"));
        assertEquals("2026-12-10", service.overview("me", 5).get("suggestedDate"));
        eodDate = D0.minusDays(3);                                  // EOD of the Friday before the model started
        assertEquals("2026-12-07", service.overview("me", 5).get("firstOpenDate"));
        refused("before the model", () -> trade("BUY", "AAA", D0.minusDays(3), "1", "500", "0", "0"));
    }

    @Test
    public void beforeEodNothingIsRecalculated() {
        trade("BUY", "AAA", D1, "100", "500", "0", "0");
        assertTrue(values.isEmpty());
        assertTrue(other.isEmpty());
    }

    @Test
    public void correctingTheEodDateRedoesValueAndReturns() {
        trade("BUY", "AAA", D1, "100", "500", "150", "60");
        eodDate = D1;                                               // EOD of that evening; close 505
        service.editLot("me", f("ticker", "AAA", "buyDate", D1, "date", D1, "quantity", "100", "rate", "510", "brokerage", "150", "tax", "60"));
        assertCash("148790");
        assertEquals("199290", values.get(D1.toString()));          // 148790 + 100 x 505
        assertTrue(other.contains("CALL ap_process_portfolio_returns()"));
        service.removeLot("me", f("ticker", "AAA", "buyDate", D1));  // not executed after all
        assertEquals("200000", values.get(D1.toString()));
        assertCash("200000");
    }

    @Test
    public void laterTradesStayOutOfTheEodDatesValue() {
        trade("BUY", "AAA", D0, "100", "500", "0", "0");            // the EOD date itself: 150000 + 50500
        assertEquals("200500", values.get(D0.toString()));
        trade("SELL", "AAA", D1, "60", "600", "0", "0");            // next day, big profit: not in D0's value
        trade("BUY", "AAA", D2, "10", "400", "0", "0");
        assertEquals("200500", values.get(D0.toString()));
        service.recalculate("me", f());
        assertEquals("200500", values.get(D0.toString()));
        service.editLot("me", f("ticker", "AAA", "buyDate", D0, "date", D0, "quantity", "40", "rate", "505", "brokerage", "0", "tax", "0"));
        assertEquals("200300", values.get(D0.toString()));          // 40 of the 100 cost 5 more each
    }

    @Test
    public void failedSavePutsTheValueBack() {
        trade("BUY", "AAA", D0, "100", "500", "0", "0");
        failSave = true;
        try { service.removeLot("me", f("ticker", "AAA", "buyDate", D0)); fail(); } catch (java.io.UncheckedIOException e) { /* expected */ }
        assertEquals("200500", values.get(D0.toString()));
    }

    @Test
    public void noChangesWhileEodRuns() {
        eodRunning = true;
        refused("EOD is running", () -> trade("BUY", "AAA", D1, "1", "500", "0", "0"));
        assertCash("200000");
    }

    @Test
    public void optionPriceCountsAtOnceOnlyAfterTodaysEod() {
        service.add("me", f("side", "BUY", "ticker", "X-CE", "date", D4, "quantity", "10", "rate", "100", "brokerage", "0", "tax", "0",
                "option", "true", "name", "X CE (lot 10)"));
        service.setPrice("me", f("ticker", "X-CE", "price", "150"));
        assertTrue(values.isEmpty());
        eodDate = D4;
        service.setPrice("me", f("ticker", "X-CE", "price", "120"));
        assertEquals("200200", values.get(D4.toString()));
    }

    private void assertLog(String key, String qty, String rate, String amount, String brokerage, String net) {
        Map<String, String> r = log.get(key);
        assertNotNull(key + " not in " + log.keySet(), r);
        assertEquals(Arrays.asList(qty, rate, amount, brokerage, net), Arrays.asList(r.get("quantity"), r.get("rate"), r.get("amount"), r.get("brokerage"), r.get("net_amount")));
        assertEquals(Arrays.asList("H1", "Y", "5", "MODEL"), Arrays.asList(r.get("moslcode"), r.get("is_processed"), r.get("portfolioid"), r.get("order_no")));
    }

    @Test
    public void everyTradeIsLogged() {
        trade("BUY", "AAA", D1, "51", "1945.5", "297.66", "171.39");
        String b = D1 + " AAA Buy", s = D2 + " AAA Sell";
        assertLog(b, "51", "1945.5", "99220.5", "297.66", "99689.55");
        Map<String, String> r = log.get(b);
        assertEquals("99.221", r.get("stt_ctt"));
        assertEquals("14.883", r.get("stamp_duty"));
        assertEquals("54.145", r.get("service_tax"));
        assertEquals("3.141", r.get("txn_charges"));
        trade("SELL", "AAA", D2, "20", "2000", "120", "62");
        assertLog(b, "51", "1945.5", "99220.5", "297.66", "99689.55"); // the buy stays as it was traded
        assertLog(s, "20", "2000", "40000", "120", "39818");
        service.editLot("me", f("ticker", "AAA", "buyDate", D1, "date", D1, "quantity", "31", "rate", "1945.5", "brokerage", "180.93", "tax", "104.18"));
        assertEquals("51", log.get(b).get("quantity"));
        service.editSale("me", f("ticker", "AAA", "buyDate", D1, "sellDate", D2, "date", D3, "rate", "1990", "brokerage", "120", "tax", "62"));
        assertNull(log.get(s));
        assertLog(D3 + " AAA Sell", "20", "1990", "39800", "120", "39618");
        service.undoSale("me", f("ticker", "AAA", "buyDate", D1, "sellDate", D3));
        assertEquals(Collections.singleton(b), log.keySet());
        service.editLot("me", f("ticker", "AAA", "buyDate", D1, "date", D2, "quantity", "50", "rate", "1950", "brokerage", "0", "tax", "0"));
        assertEquals(Collections.singleton(D2 + " AAA Buy"), log.keySet());
        assertLog(D2 + " AAA Buy", "50", "1950", "97500", "0", "97500");
        service.removeLot("me", f("ticker", "AAA", "buyDate", D2));
        assertTrue(log.isEmpty());
    }

    @Test
    public void sameDayTradesAndSeveralLotsLogOneRow() {
        trade("BUY", "AAA", D1, "10", "100", "5", "1");
        trade("BUY", "AAA", D1, "30", "120", "5", "1");
        trade("BUY", "AAA", D2, "10", "100", "5", "1");
        trade("SELL", "AAA", D3, "45", "130", "9", "3");            // from both lots
        trade("SELL", "AAA", D3, "5", "130", "1", "1");
        assertEquals(3, log.size());
        assertLog(D1 + " AAA Buy", "40", "115", "4600", "10", "4612");
        assertLog(D3 + " AAA Sell", "50", "130", "6500", "10", "6486");
    }

    @Test
    public void sellingAnOldLotDoesNotLogItsBuyAndNoCodeIsRefused() {
        trade("BUY", "AAA", D1, "10", "100", "5", "1");
        log.clear();                                                // as if it came in before the log was kept
        trade("SELL", "AAA", D3, "5", "130", "1", "1");
        assertEquals(Collections.singleton(D3 + " AAA Sell"), log.keySet());
        noCode = true;
        refused("moslcode_memberid", () -> trade("SELL", "AAA", D3, "5", "130", "1", "1"));
    }

    @Test
    public void typedTaxAlwaysAddsUpAndIsNeverNegative() {
        for (String tax : new String[]{"0", "1", "150", "171.39", "500"}) {
            trade("BUY", "AAA", D1, "10", "1000", "30", tax);
            Map<String, String> r = log.get(D1 + " AAA Buy");
            BigDecimal sum = n("0");
            for (String c : new String[]{"stt_ctt", "stamp_duty", "service_tax", "txn_charges"}) {
                assertTrue(tax + r, n(r.get(c)).signum() >= 0);
                sum = sum.add(n(r.get(c)));
            }
            assertEquals(0, sum.compareTo(n(tax)));
            service.removeLot("me", f("ticker", "AAA", "buyDate", D1));
        }
    }

    @Test
    public void runningTheFileTwiceChangesNothing() {
        trade("BUY", "AAA", D1, "10", "100", "5", "1");
        trade("BUY", "AAA", D2, "10", "110", "5", "1");
        trade("SELL", "AAA", D3, "15", "120", "5", "1");
        String once = holdings.toString() + sold + log;
        for (String s : last) run(s);
        assertEquals(once, holdings.toString() + sold + log);
    }

    // ---------------------------------------------------------------- helpers

    private void trade(String side, String ticker, LocalDate date, String qty, String rate, String brokerage, String tax) {
        service.add("me", f("side", side, "ticker", ticker, "date", date, "quantity", qty, "rate", rate, "brokerage", brokerage, "tax", tax));
    }

    private static Map<String, String> f(Object... kv) {
        Map<String, String> m = new HashMap<>();
        m.put("compositeid", "5");
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], String.valueOf(kv[i + 1]));
        return m;
    }

    private static void refused(String text, Runnable r) {
        try { r.run(); } catch (IllegalArgumentException e) { assertTrue(e.getMessage(), e.getMessage().contains(text)); return; }
        fail("should be refused: " + text);
    }

    private static BigDecimal n(String s) { return new BigDecimal(s); }

    private void assertCash(String v) { assertEquals(v, lot("MOSL_CASH", D0).get("market_value")); }

    private Map<String, String> lot(String ticker, LocalDate d) {
        for (Map<String, String> r : holdings) if (r.get("ticker").equals(ticker) && r.get("buy_date").equals(d.toString())) return r;
        return null;
    }

    /** Runs the service's own INSERT ... ON DUPLICATE KEY, UPDATE cash and DELETE statements. */
    private void run(String sql) {
        if (sql.contains("portfolio_value_history")) {
            Matcher m = Pattern.compile("INSERT .*VALUES \\(1, 5, '([-0-9]+)', (\\S+)\\) ON DUPLICATE KEY UPDATE value = \\2").matcher(sql);
            if (m.matches()) values.put(m.group(1), m.group(2)); else { assertTrue(sql, sql.startsWith("DELETE")); values.clear(); }
            return;
        }
        if (sql.startsWith("CALL") || sql.contains("portfolio_asset_allocation") || sql.startsWith("UPDATE portfolio SET") || sql.startsWith("UPDATE portfolio a")) {
            other.add(sql);
            return;
        }
        if (sql.contains("mosl_transaction")) {
            if (sql.startsWith("DELETE")) {
                Matcher d = Pattern.compile("DELETE FROM mosl_transaction WHERE moslcode = 'H1' AND portfolioid = 5 AND date = '(.*?)' AND script_name = '(.*?)' AND sell_buy = '(.*?)'").matcher(sql);
                assertTrue(sql, d.matches());
                log.remove(d.group(1) + " " + d.group(2) + " " + d.group(3));
                return;
            }
            Matcher i = Pattern.compile("INSERT INTO mosl_transaction \\((.*?)\\) VALUES \\((.*)\\)").matcher(sql);
            assertTrue(sql, i.matches());
            String[] c = i.group(1).split(", "), v = i.group(2).split(", ");
            assertEquals(c.length, v.length);
            Map<String, String> r = new LinkedHashMap<>();
            for (int k = 0; k < c.length; k++) r.put(c[k], v[k].replace("'", ""));
            assertNull(sql, log.put(r.get("date") + " " + r.get("script_name") + " " + r.get("sell_buy"), r));
            return;
        }
        List<Map<String, String>> table = sql.contains("portfolio_historical_holdings") ? sold : holdings;
        if (sql.startsWith("INSERT")) {
            Matcher m = Pattern.compile("INSERT INTO \\w+ \\((.*?)\\) VALUES \\((.*)\\) ON DUPLICATE KEY UPDATE .*").matcher(sql);
            assertTrue(sql, m.matches());
            String[] cols = m.group(1).split(", "), vals = m.group(2).split(", (?=(?:[^']*'[^']*')*[^']*$)");
            assertEquals(sql, cols.length, vals.length);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < cols.length; i++) row.put(cols[i], vals[i].replaceAll("^'|'$", "").replace("''", "'"));
            for (Map<String, String> r : table) if (sameKey(r, row)) { r.putAll(row); return; }
            table.add(row);
        } else if (sql.startsWith("DELETE")) {
            table.removeIf(r -> matches(r, sql));
        } else {
            for (Map<String, String> r : table) if (matches(r, sql)) {
                Matcher m = Pattern.compile("market_value = (\\S+)").matcher(sql);
                assertTrue(m.find());
                r.put("market_value", m.group(1));
            }
        }
    }

    private static boolean sameKey(Map<String, String> a, Map<String, String> b) {
        for (String k : new String[]{"memberid", "portfolioid", "buy_date", "ticker", "sell_date"}) if (!Objects.equals(a.get(k), b.get(k))) return false;
        return true;
    }

    private static boolean matches(Map<String, String> r, String sql) {
        for (String k : new String[]{"ticker", "buy_date", "sell_date"}) {
            Matcher m = Pattern.compile("AND " + k + " = '([^']*)'").matcher(sql);
            if (m.find() && !m.group(1).equals(r.get(k))) return false;
        }
        return true;
    }

    private class FakeJdbc extends JdbcTemplate {
        private List<Map<String, String>> select(String sql) {
            List<Map<String, String>> out = new ArrayList<>();
            if (sql.contains("FROM portfolio WHERE")) {
                out.add(new LinkedHashMap<>(Collections.singletonMap("start_date", D0.toString())));
            } else {
                for (Map<String, String> r : sql.contains("portfolio_historical_holdings") ? sold : holdings)
                    if (matches(r, sql) && !(sql.contains("ticker <> 'MOSL_CASH'") && r.get("ticker").equals("MOSL_CASH"))) out.add(r);
                out.sort(Comparator.comparing((Map<String, String> r) -> r.get("buy_date")));
            }
            return out;
        }

        @Override
        public <T> T query(String sql, ResultSetExtractor<T> x, Object... args) {
            try { return x.extractData(rs(rows(sql, args))); } catch (java.sql.SQLException e) { throw new RuntimeException(e); }
        }

        @Override
        public void query(String sql, RowCallbackHandler h, Object... args) {
            ResultSet rs = rs(rows(sql, args));
            try { while (rs.next()) h.processRow(rs); } catch (java.sql.SQLException e) { throw new RuntimeException(e); }
        }

        private List<Map<String, String>> rows(String sql, Object... args) {
            if (sql.contains("FROM moslcode_memberid"))
                return noCode ? Collections.emptyList() : Collections.singletonList(Collections.singletonMap("moslcode", "H1"));
            if (sql.contains("portfolio_asset_allocation") || sql.contains("mosl_transaction")) return Collections.emptyList();
            if (sql.contains("portfolio_value_history")) {
                String v = values.get(eodDate.toString());
                return v == null ? Collections.emptyList() : Collections.singletonList(Collections.singletonMap("value", v));
            }
            if (!sql.contains("FROM stock_universe")) {
                List<Map<String, String>> out = select(sql);
                Matcher m = Pattern.compile("sell_date > '([^']*)'").matcher(sql);
                if (m.find()) out.removeIf(r -> r.get("sell_date").compareTo(m.group(1)) <= 0);
                return out;
            }
            if (!"AAA".equals(args[0])) return Collections.emptyList();
            Map<String, String> r = new LinkedHashMap<>();
            if (!sql.startsWith("SELECT latest_price")) {
                r.put("ticker", "AAA"); r.put("name", "Aaa's, Ltd"); r.put("short_name", "Aaa"); r.put("asset_classid", "406010"); r.put("subindustryid", "10");
            }
            r.put("latest_price", "505");
            return Collections.singletonList(r);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            List<T> out = new ArrayList<>();
            for (Map<String, String> r : select(sql)) out.add((T) n(r.get("market_value")));
            return out;
        }

        @Override
        public int update(String sql) { run(sql); return 1; }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T queryForObject(String sql, Class<T> type) {
            return type == Date.class ? (T) Date.valueOf(eodDate) : (T) Integer.valueOf(eodRunning ? 0 : 1);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T queryForObject(String sql, Class<T> type, Object... args) { return (T) Integer.valueOf(0); }

        private ResultSet rs(List<Map<String, String>> source) {
            List<Map<String, String>> rows = new ArrayList<>(source);
            int[] at = {-1};
            return (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{ResultSet.class}, (p, m, a) -> {
                if (m.getName().equals("next")) return ++at[0] < rows.size();
                Map<String, String> r = rows.get(at[0]);
                String v = a[0] instanceof Integer ? new ArrayList<>(r.values()).get((Integer) a[0] - 1) : r.get(a[0]);
                switch (m.getName()) {
                    case "getString": return v;
                    case "getBigDecimal": return v == null ? null : n(v);
                    case "getInt": return Integer.parseInt(v);
                    case "getDate": return v == null ? null : Date.valueOf(v);
                    default: throw new UnsupportedOperationException(m.getName());
                }
            });
        }
    }
}
