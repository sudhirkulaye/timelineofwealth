package com.timelineofwealth.service.consensus;

import com.timelineofwealth.service.ConfigFiles;
import com.timelineofwealth.service.WatchlistNames;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every verified broker report (yellow Ticker cell) in the AnalystsReco sheet of AnalystViewTracker.xlsx, with its
 * target and the revenue and EPS estimates by fiscal year, for the public stock pages:
 *   - one stock's report history per broker (target, revenue and EPS movements),
 *   - peers from the same watchlists.properties sector group (101+) with each broker's latest view,
 *   - the stock list's average revenue and EPS growth by forward fiscal year.
 *
 * Y0 is the last reported full year of the report's quarter (FYyyQ4 -> FYyy, Q1-Q3 -> FYyy-1), as in the
 * analyst_reco pipeline; Y1..Y3 follow. Values in the sheet are already split / bonus adjusted.
 * Only AMBIT, MOSL, AXIS and PL count, and they leave the server only as labels 1..4 (the stock list's B1..B4).
 * The workbook is re-read when the file changes.
 */
@Service
public class BrokerEstimatesService {
    private static final Logger logger = LoggerFactory.getLogger(BrokerEstimatesService.class);
    /** broker -> public label; the same numbering as ConsensusService and the Critical factors section */
    private static final Map<String, String> LABEL = new LinkedHashMap<>();
    static {
        LABEL.put("AMBIT", "1"); LABEL.put("MOSL", "2"); LABEL.put("AXIS", "3"); LABEL.put("PL", "4");
    }
    private static final Pattern QUARTER = Pattern.compile("^FY(\\d{2})Q([1-4])");
    private static final String[] REV = {"Rev Y0", "Rev. Y1", "Rev. Y2", "Rev. Y3"};
    private static final String[] EPS = {"EPS Y0", "EPS Y1", "EPS Y2", "EPS Y3"};
    /** a broker's latest report counts for peers and the stock list only when it is this recent */
    static final int MAX_AGE_DAYS = YcBrokerViews.MAX_AGE_DAYS;

    static final class Report {
        String ticker, label, quarter, reco, fwd;
        LocalDate date;
        Double target, price;
        int baseFy;                         // 4-digit fiscal year of Y0
        Double[] rev = new Double[4], eps = new Double[4];

        Double rev(int fy) { int i = fy - baseFy; return i >= 0 && i < 4 ? rev[i] : null; }
        Double eps(int fy) { int i = fy - baseFy; return i >= 0 && i < 4 ? eps[i] : null; }
    }

    private final JdbcTemplate jdbc;
    private volatile long loadedStamp = -1;
    /** mapped ticker -> reports, oldest first */
    private volatile Map<String, List<Report>> byTicker = Collections.emptyMap();

    public BrokerEstimatesService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // =====================================================================================================
    // public views
    // =====================================================================================================

    /**
     * {ticker, brokers: [{label, reports: [{date, quarter, reco, tp, price, fwd, fy: {"FY27": {rev, eps}, ...}}]}]},
     * reports oldest first.
     */
    public Map<String, Object> history(String ticker) {
        String t = ticker.trim().toUpperCase(Locale.ROOT);
        List<Report> all = load().getOrDefault(t, Collections.emptyList());
        Map<String, List<Map<String, Object>>> byLabel = new TreeMap<>();
        for (Report r : all) byLabel.computeIfAbsent(r.label, k -> new ArrayList<>()).add(reportJson(r));
        List<Map<String, Object>> brokers = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : byLabel.entrySet()) {
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("label", e.getKey());
            b.put("reports", e.getValue());
            brokers.add(b);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ticker", t);
        out.put("brokers", brokers);
        return out;
    }

    /**
     * Peers in each public sector group (101+) of watchlists.properties that holds the stock, largest market cap first:
     * {fys: ["FY27", ...], groups: [{name, stocks: [{ticker, name, mcap, price, self, brokers: [{label, date, reco, tp,
     * upside, fwd, fy: {"FY27": {rev, eps, revG, epsG}}}]}]}]}.
     */
    public Map<String, Object> peers(String ticker) {
        String t = ticker.trim().toUpperCase(Locale.ROOT);
        Map<String, List<Report>> reports = load();
        List<String[]> groups = groupsOf(t);
        Set<String> tickers = new LinkedHashSet<>();
        for (String[] g : groups) tickers.addAll(Arrays.asList(g).subList(1, g.length));
        Map<String, Object[]> info = stockInfo(tickers);          // ticker -> {short name, mcap, latest price}
        int nowFy = fiscalYear(LocalDate.now());
        TreeSet<Integer> fySet = new TreeSet<>();
        List<Map<String, Object>> groupOut = new ArrayList<>();
        for (String[] g : groups) {
            List<String> members = new ArrayList<>(new LinkedHashSet<>(Arrays.asList(g).subList(1, g.length)));
            members.removeIf(m -> !info.containsKey(m));
            members.sort((a, b) -> Double.compare(dbl(info.get(b)[1]), dbl(info.get(a)[1])));
            List<Map<String, Object>> stocks = new ArrayList<>();
            for (String m : members) {
                Object[] in = info.get(m);
                Double price = (Double) in[2];
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("ticker", m);
                s.put("name", in[0]);
                s.put("mcap", in[1]);
                s.put("price", price);
                s.put("self", m.equals(t));
                List<Map<String, Object>> bs = new ArrayList<>();
                for (Report r : latestPerBroker(reports.getOrDefault(m, Collections.emptyList()))) {
                    Map<String, Object> b = new LinkedHashMap<>();
                    b.put("label", r.label);
                    b.put("date", r.date.toString());
                    b.put("reco", r.reco);
                    b.put("tp", r.target);
                    b.put("upside", r.target != null && price != null && price > 0 ? r.target / price - 1 : null);
                    b.put("fwd", r.fwd);
                    Map<String, Object> fy = new LinkedHashMap<>();
                    for (int y = Math.max(r.baseFy + 1, nowFy); y <= r.baseFy + 3; y++) {
                        Double eps = r.eps(y), rev = r.rev(y);
                        if (eps == null && rev == null) continue;
                        Map<String, Object> v = new LinkedHashMap<>();
                        v.put("rev", rev);
                        v.put("eps", eps);
                        v.put("revG", growth(rev, r.rev(y - 1)));
                        v.put("epsG", growth(eps, r.eps(y - 1)));
                        fy.put(fyName(y), v);
                        fySet.add(y);
                    }
                    b.put("fy", fy);
                    bs.add(b);
                }
                s.put("brokers", bs);
                stocks.add(s);
            }
            Map<String, Object> go = new LinkedHashMap<>();
            go.put("name", WatchlistNames.display(g[0]));
            go.put("stocks", stocks);
            groupOut.add(go);
        }
        List<String> fys = new ArrayList<>();
        for (int y : fySet) if (fys.size() < 3) fys.add(fyName(y));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ticker", t);
        out.put("fys", fys);
        out.put("groups", groupOut);
        return out;
    }

    /**
     * Stock list, Broker views: ticker -> {date, fys: ["FY27", "FY28", "FY29"], revAvg: [..], epsAvg: [..],
     * brokers: [{label, date, quarter, reco, tp, fwd, rev: [g1, g2, g3], eps: [g1, g2, g3]}]}.
     * Y1..Y3 are fixed fiscal years for the stock (the first year after the newest reported year, and not before the
     * current fiscal year), and every broker's growth is read for those same years: a FYxxQ3 report (Y1 = FYxx) and a
     * FYxxQ4 report (Y1 = FYxx+1) are never mixed up by position.
     */
    public Map<String, Map<String, Object>> growthByTicker() {
        Map<String, Map<String, Object>> out = new HashMap<>();
        int nowFy = fiscalYear(LocalDate.now());
        for (Map.Entry<String, List<Report>> e : load().entrySet()) {
            List<Report> latest = latestPerBroker(e.getValue());
            if (latest.isEmpty()) continue;
            int maxBase = 0;
            LocalDate last = null;
            for (Report r : latest) {
                maxBase = Math.max(maxBase, r.baseFy);
                if (last == null || r.date.isAfter(last)) last = r.date;
            }
            int y1 = Math.max(maxBase + 1, nowFy);
            int nYears = 0;                                       // years (up to 3) where any broker has an estimate
            for (int k = 0; k < 3; k++)
                for (Report r : latest) if (r.rev(y1 + k) != null || r.eps(y1 + k) != null) nYears = k + 1;
            if (nYears == 0) continue;
            List<String> fys = new ArrayList<>();
            for (int k = 0; k < nYears; k++) fys.add(fyName(y1 + k));
            List<Map<String, Object>> brokers = new ArrayList<>();
            List<List<Double>> revs = new ArrayList<>(), epss = new ArrayList<>();
            for (int k = 0; k < nYears; k++) { revs.add(new ArrayList<>()); epss.add(new ArrayList<>()); }
            for (Report r : latest) {
                Double[] rg = new Double[nYears], eg = new Double[nYears];
                for (int k = 0; k < nYears; k++) {
                    int y = y1 + k;
                    rg[k] = growth(r.rev(y), r.rev(y - 1));
                    eg[k] = growth(r.eps(y), r.eps(y - 1));
                    if (rg[k] != null) revs.get(k).add(rg[k]);
                    if (eg[k] != null) epss.get(k).add(eg[k]);
                }
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("label", r.label);
                b.put("date", r.date.toString());
                b.put("quarter", r.quarter);
                b.put("reco", r.reco);
                b.put("tp", r.target);
                b.put("fwd", r.fwd);
                b.put("rev", rg);
                b.put("eps", eg);
                brokers.add(b);
            }
            Double[] revAvg = new Double[nYears], epsAvg = new Double[nYears];
            for (int k = 0; k < nYears; k++) { revAvg[k] = mean(revs.get(k)); epsAvg[k] = mean(epss.get(k)); }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", last.toString());
            m.put("fys", fys);
            m.put("revAvg", revAvg);
            m.put("epsAvg", epsAvg);
            m.put("brokers", brokers);
            out.put(e.getKey(), m);
        }
        return out;
    }

    // =====================================================================================================
    // helpers
    // =====================================================================================================

    private static Map<String, Object> reportJson(Report r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", r.date.toString());
        m.put("quarter", r.quarter);
        m.put("reco", r.reco);
        m.put("tp", r.target);
        m.put("price", r.price);
        m.put("fwd", r.fwd);
        Map<String, Object> fy = new LinkedHashMap<>();
        for (int i = 0; i < 4; i++) {
            if (r.rev[i] == null && r.eps[i] == null) continue;
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("rev", r.rev[i]);
            v.put("eps", r.eps[i]);
            v.put("actual", i == 0);
            fy.put(fyName(r.baseFy + i), v);
        }
        m.put("fy", fy);
        return m;
    }

    /** each broker's newest report, if it is recent enough, in label order */
    private static List<Report> latestPerBroker(List<Report> all) {
        LocalDate oldest = LocalDate.now().minusDays(MAX_AGE_DAYS);
        Map<String, Report> last = new TreeMap<>();
        for (Report r : all) last.put(r.label, r);                // list is oldest first
        List<Report> out = new ArrayList<>();
        for (Report r : last.values()) if (!r.date.isBefore(oldest)) out.add(r);
        return out;
    }

    static Double growth(Double now, Double prev) {
        if (now == null || prev == null || prev <= 0) return null;
        return now / prev - 1;
    }

    private static Double mean(List<Double> v) {
        if (v.isEmpty()) return null;
        double s = 0;
        for (double x : v) s += x;
        return s / v.size();
    }

    private static double dbl(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : -1; }

    static int fiscalYear(LocalDate d) { return d.getMonthValue() >= 4 ? d.getYear() + 1 : d.getYear(); }

    static String fyName(int fy) { return "FY" + String.format("%02d", fy % 100); }

    /** {section, ticker, ticker, ...} for every public sector group (101+) that lists the stock */
    private List<String[]> groupsOf(String ticker) {
        List<String[]> out = new ArrayList<>();
        File f = new File(ConfigFiles.watchlists());
        if (!f.isFile()) return out;
        try {
            String section = null;
            Map<String, List<String>> sections = new LinkedHashMap<>();
            for (String line : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\\r?\\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.substring(1, line.length() - 1).trim();
                    sections.computeIfAbsent(section, k -> new ArrayList<>());
                    continue;
                }
                if (section != null && line.toLowerCase(Locale.ROOT).startsWith("tickers")) {
                    int eq = line.indexOf('=');
                    for (String t : (eq < 0 ? "" : line.substring(eq + 1)).split(","))
                        if (!t.trim().isEmpty()) sections.get(section).add(t.trim().toUpperCase(Locale.ROOT));
                }
            }
            for (Map.Entry<String, List<String>> e : sections.entrySet()) {
                if (WatchlistNames.code(e.getKey()) < 101 || !e.getValue().contains(ticker)) continue;
                List<String> g = new ArrayList<>();
                g.add(e.getKey());
                g.addAll(e.getValue());
                out.add(g.toArray(new String[0]));
            }
        } catch (Exception ex) {
            logger.error("Could not read {}", f, ex);
        }
        return out;
    }

    /** ticker -> {short name, market cap (Cr), latest price} from stock_universe */
    private Map<String, Object[]> stockInfo(Collection<String> tickers) {
        Map<String, Object[]> out = new HashMap<>();
        if (tickers.isEmpty()) return out;
        List<String> list = new ArrayList<>(tickers);
        StringBuilder q = new StringBuilder();
        for (int i = 0; i < list.size(); i++) q.append(i == 0 ? "?" : ",?");
        jdbc.query("SELECT ticker, short_name, marketcap, latest_price FROM stock_universe WHERE ticker IN (" + q + ")",
                list.toArray(), (ResultSet rs) -> {
                    double mc = rs.getDouble(3);
                    Double mcap = rs.wasNull() ? null : mc;
                    double p = rs.getDouble(4);
                    Double price = rs.wasNull() || p <= 0 ? null : p;
                    out.put(rs.getString(1).trim().toUpperCase(Locale.ROOT), new Object[]{rs.getString(2), mcap, price});
                });
        return out;
    }

    // =====================================================================================================
    // workbook
    // =====================================================================================================

    private synchronized Map<String, List<Report>> load() {
        File f = new File(ConfigFiles.analystViewTracker());
        if (!f.isFile()) return byTicker;
        long stamp = f.lastModified();
        if (stamp == loadedStamp) return byTicker;
        long t0 = System.currentTimeMillis();
        try {
            List<Report> all = read(f, LocalDate.now());
            Set<String> sheetTickers = new HashSet<>();
            for (Report r : all) sheetTickers.add(r.ticker);
            Map<String, String> map = new YcInputs(jdbc).tickerMap(sheetTickers);
            Map<String, List<Report>> out = new HashMap<>();
            all.sort(Comparator.comparing((Report r) -> r.date));
            for (Report r : all) {
                r.ticker = map.getOrDefault(r.ticker, r.ticker);
                out.computeIfAbsent(r.ticker, k -> new ArrayList<>()).add(r);
            }
            byTicker = out;
            loadedStamp = stamp;
            logger.debug("Loaded {} broker reports for {} stocks in {} ms", all.size(), out.size(), System.currentTimeMillis() - t0);
        } catch (Exception e) {
            logger.error("Could not read {}", f, e);
        }
        return byTicker;
    }

    private static List<Report> read(File xlsx, LocalDate today) throws Exception {
        Path tmp = Files.createTempFile("be_", ".xlsx");       // Excel may have the file open
        Files.copy(xlsx.toPath(), tmp, StandardCopyOption.REPLACE_EXISTING);
        List<Report> out = new ArrayList<>();
        try (InputStream in = Files.newInputStream(tmp); Workbook wb = new XSSFWorkbook(in)) {
            Sheet ws = wb.getSheet("AnalystsReco");
            if (ws == null) throw new IllegalStateException("No AnalystsReco sheet in " + xlsx);
            Row hr = ws.getRow(0);
            Map<String, Integer> col = new HashMap<>();
            for (int c = 0; c < hr.getLastCellNum(); c++) {
                Object v = YcBrokerViews.value(hr.getCell(c));
                if (v != null) col.putIfAbsent(v.toString().trim(), c);
            }
            int cT = col.getOrDefault("Ticker", -1), cQ = col.getOrDefault("Quarter", -1), cD = col.getOrDefault("Date", -1),
                    cB = col.getOrDefault("Broker", -1), cR = col.getOrDefault("Reco", -1), cTg = col.getOrDefault("Target", -1),
                    cP = col.getOrDefault("Price", -1), cF = col.getOrDefault("Fwd Multiple", -1);
            int[] cRev = new int[4], cEps = new int[4];
            for (int i = 0; i < 4; i++) { cRev[i] = col.getOrDefault(REV[i], -1); cEps[i] = col.getOrDefault(EPS[i], -1); }
            LocalDateTime limit = today.plusDays(1).atStartOfDay();
            for (int r = 1; r <= ws.getLastRowNum(); r++) {
                Row row = ws.getRow(r);
                if (row == null) continue;
                Cell first = row.getCell(0);
                if (YcBrokerViews.value(first) == null || !YcBrokerViews.isVerified(first)) continue;
                Object tk = at(row, cT), br = at(row, cB), q = at(row, cQ);
                if (tk == null || br == null || q == null) continue;
                String label = LABEL.get(YcBrokerViews.pyStr(br).trim().toUpperCase(Locale.ROOT));
                if (label == null) continue;
                String quarter = YcBrokerViews.pyStr(q).trim();
                Matcher m = QUARTER.matcher(quarter);
                if (!m.find()) continue;
                LocalDateTime date = (LocalDateTime) YcBrokerViews.fixReportDate(at(row, cD), quarter, today)[0];
                if (date == null || date.isAfter(limit)) continue;
                Report x = new Report();
                x.ticker = YcBrokerViews.pyStr(tk).trim().toUpperCase(Locale.ROOT);
                x.label = label;
                x.quarter = quarter;
                x.date = date.toLocalDate();
                int fy = 2000 + Integer.parseInt(m.group(1));
                x.baseFy = "4".equals(m.group(2)) ? fy : fy - 1;
                String reco = YcBrokerViews.title(YcBrokerViews.pyStr(at(row, cR)).trim());
                x.reco = "None".equals(reco) || "Nan".equals(reco) || reco.isEmpty() ? null : reco;
                x.target = pos(YcBrokerViews.targetValue(at(row, cTg)));
                x.price = pos(YcBrokerViews.targetValue(at(row, cP)));
                String fwd = YcBrokerViews.fwdMultiple(at(row, cF));
                x.fwd = fwd == null || "Not available".equalsIgnoreCase(fwd) ? null : fwd;
                for (int i = 0; i < 4; i++) { x.rev[i] = number(at(row, cRev[i])); x.eps[i] = number(at(row, cEps[i])); }
                out.add(x);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return out;
    }

    private static Object at(Row row, int c) { return c < 0 ? null : YcBrokerViews.value(row.getCell(c)); }

    private static Double pos(double v) { return Double.isNaN(v) || v <= 0 ? null : v; }

    /** a filled-in number (0 and text count as missing: unavailable estimates are left empty in the sheet) */
    private static Double number(Object v) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        return d == 0 || Double.isNaN(d) || Double.isInfinite(d) ? null : d;
    }
}
