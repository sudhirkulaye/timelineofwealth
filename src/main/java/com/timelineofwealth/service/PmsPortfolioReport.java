package com.timelineofwealth.service;

import com.itextpdf.text.*;
import com.itextpdf.text.pdf.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;

/**
 * Month-end statement for ONE portfolio (client or model), in the colours of the monthly Focus Five email:
 * navy #085dad, green #8cc739, pale panel #eaf4f0, green / red for gains and losses.
 *
 * Page 1: who / when, summary figures, returns against NIFTY, NIFTY200, BSEMidCap and BSESmallCap, growth of 100.
 * Then: holdings (cash and the liquid / gilt ETFs shown together as cash), calendar-year and monthly returns,
 * money in and out, peer funds, and a short disclaimer.
 * Reads only. Returns are the stored TWRR figures (percent), the same ones the old report printed.
 */
@Service
public class PmsPortfolioReport {
    private static final Logger logger = LoggerFactory.getLogger(PmsPortfolioReport.class);

    static final String[] INDICES = {"NIFTY", "NIFTY200", "BSEMidCap", "BSESmallCap"};
    static final String[] INDEX_LABELS = {"NIFTY 50", "NIFTY 200", "BSE MidCap", "BSE SmallCap"};
    /** MOSL cash and the ETFs used to park it, all shown as cash. */
    static final Set<String> CASH_TICKERS = new HashSet<>(Arrays.asList("MOSL_CASH", "LIQUIDBEES", "LTGILTBEES", "LIQUIDCASE"));
    static final String FUND_MANAGER = "Sudhir Kulaye, CFA";

    // email palette
    static final BaseColor NAVY = new BaseColor(0x08, 0x5d, 0xad);
    static final BaseColor GREEN = new BaseColor(0x8c, 0xc7, 0x39);
    static final BaseColor PANEL = new BaseColor(0xea, 0xf4, 0xf0);
    static final BaseColor ALT = new BaseColor(0xf5, 0xf5, 0xf5);
    static final BaseColor RULE = new BaseColor(0xc8, 0xe6, 0xc9);
    static final BaseColor TEXT = new BaseColor(0x44, 0x44, 0x44);
    static final BaseColor DARK = new BaseColor(0x33, 0x33, 0x33);
    static final BaseColor MUTED = new BaseColor(0x88, 0x88, 0x88);
    static final BaseColor POS = new BaseColor(0x2e, 0x7d, 0x32);
    static final BaseColor NEG = new BaseColor(0xc0, 0x39, 0x2b);
    static final BaseColor FOOT_TEXT = new BaseColor(0x8a, 0xae, 0xd4);
    static final BaseColor[] SERIES = {NAVY, GREEN, new BaseColor(0x8a, 0xae, 0xd4), new BaseColor(0xf3, 0x9c, 0x12),
            new BaseColor(0x9e, 0x9e, 0x9e)};

    static final String[] MONTHS = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"};
    static final String[] MONTH_LABELS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};

    private final JdbcTemplate jdbc;
    private BaseFont regular, bold;
    private String rupee = "Rs ";

    public PmsPortfolioReport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        try {
            // Arial has the rupee sign; the PDF base fonts do not
            regular = BaseFont.createFont("C:/Windows/Fonts/arial.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
            bold = BaseFont.createFont("C:/Windows/Fonts/arialbd.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
            rupee = "\u20B9";
        } catch (Exception e) {
            try {
                regular = BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
                bold = BaseFont.createFont(BaseFont.HELVETICA_BOLD, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
            } catch (Exception e2) {
                throw new IllegalStateException(e2);
            }
        }
    }

    private Font f(float size, BaseColor c) { return new Font(regular, size, Font.NORMAL, c); }
    private Font b(float size, BaseColor c) { return new Font(bold, size, Font.NORMAL, c); }

    // =====================================================================================================
    // data
    // =====================================================================================================

    /** Everything one statement needs. */
    public static class Data {
        public long memberid;
        public int portfolioid;
        public String clientName, firstName, moslCode = "", compositeName = "", compositeDescription = "";
        public boolean model;
        public LocalDate startDate, statementDate;
        public double netInvestment, marketValue;
        public Map<String, Double> twrr = new HashMap<>();
        public TreeMap<Integer, Double[]> monthly = new TreeMap<>();      // year -> 12 months, then calendar year
        public List<Object[]> holdings = new ArrayList<>();               // name, qty, cost, value, size band, industry
        public List<Object[]> cash = new ArrayList<>();                   // name, value
        public List<Object[]> flows = new ArrayList<>();                  // date, description, amount (+ in, - out)
        public List<Map<String, Object>> benchmarks = new ArrayList<>();  // name, type, mf, 1M ... 5Y
        public Map<String, TreeMap<Integer, Double[]>> indexMonthly = new HashMap<>();
    }

    public Data load(long memberid, int portfolioid, LocalDate statementDate) {
        Data d = new Data();
        d.memberid = memberid;
        d.portfolioid = portfolioid;
        d.statementDate = statementDate;

        Map<String, Object> p = jdbc.query(
                "SELECT p.start_date, p.net_investment, p.market_value, p.compositeid, c.name, c.description, " +
                        "c.adviser_memberid, c.portfolioid AS model_portfolioid " +
                        "FROM portfolio p LEFT JOIN composite c ON c.compositeid = p.compositeid " +
                        "WHERE p.memberid = ? AND p.portfolioid = ?",
                rs -> {
                    if (!rs.next()) return null;
                    Map<String, Object> m = new HashMap<>();
                    m.put("start", rs.getDate("start_date"));
                    m.put("net", rs.getDouble("net_investment"));
                    m.put("mv", rs.getDouble("market_value"));
                    m.put("cname", rs.getString("name"));
                    m.put("cdesc", rs.getString("description"));
                    m.put("model", rs.getLong("adviser_memberid") == memberid && rs.getInt("model_portfolioid") == portfolioid);
                    return m;
                }, memberid, portfolioid);
        if (p == null) throw new IllegalArgumentException("No portfolio " + memberid + "/" + portfolioid);
        // no start date: count from the first cash flow, else a year back, so the statement still builds
        d.startDate = p.get("start") != null ? ((java.sql.Date) p.get("start")).toLocalDate() : null;
        d.netInvestment = (Double) p.get("net");
        d.marketValue = (Double) p.get("mv");
        d.compositeName = p.get("cname") == null ? "" : (String) p.get("cname");
        d.compositeDescription = p.get("cdesc") == null ? "" : (String) p.get("cdesc");
        d.model = (Boolean) p.get("model");

        jdbc.query("SELECT first_name, last_name, gender FROM member WHERE memberid = ?", (ResultSet rs) -> {
            String g = rs.getString("gender");
            String prefix = "M".equalsIgnoreCase(g) ? "Mr. " : "F".equalsIgnoreCase(g) ? "Ms. " : "";
            d.firstName = rs.getString("first_name");
            d.clientName = prefix + rs.getString("first_name") + " " + rs.getString("last_name");
        }, memberid);
        if (d.clientName == null) d.clientName = "Member " + memberid;
        List<String> codes = jdbc.queryForList("SELECT moslcode FROM moslcode_memberid WHERE memberid = ?", String.class, memberid);
        if (!codes.isEmpty()) d.moslCode = codes.get(0);

        double total = 0;
        List<Object[]> rows = new ArrayList<>();
        jdbc.query("SELECT ticker, MAX(short_name) name, SUM(quantity) q, SUM(total_cost) cost, SUM(market_value) mv " +
                        "FROM portfolio_holdings WHERE memberid = ? AND portfolioid = ? GROUP BY ticker ORDER BY SUM(market_value) DESC",
                (ResultSet rs) -> {
                    rows.add(new Object[]{rs.getString("ticker"), rs.getString("name"), rs.getDouble("q"), rs.getDouble("cost"), rs.getDouble("mv")});
                }, memberid, portfolioid);
        for (Object[] r : rows) {
            total += (Double) r[4];
            String ticker = String.valueOf(r[0]).toUpperCase(Locale.ROOT);
            if (CASH_TICKERS.contains(ticker)) {
                if ((Double) r[4] != 0) d.cash.add(new Object[]{"MOSL_CASH".equals(ticker) ? "MOSL Cash" : r[1], r[4]});
            } else {
                String[] cls = classify(String.valueOf(r[0]));
                d.holdings.add(new Object[]{r[1] == null ? r[0] : r[1], r[2], r[3], r[4], cls[0], cls[1]});
            }
        }
        if (total > 0) d.marketValue = total;

        jdbc.query("SELECT * FROM portfolio_twrr_summary WHERE memberid = ? AND portfolioid = ? ORDER BY benchmarkid LIMIT 1",
                (ResultSet rs) -> {
                    d.twrr.put("1M", num(rs, "returns_twrr_since_current_month"));
                    d.twrr.put("3M", num(rs, "returns_twrr_three_months"));
                    d.twrr.put("6M", num(rs, "returns_twrr_half_year"));
                    d.twrr.put("1Y", num(rs, "returns_twrr_one_year"));
                    d.twrr.put("YTD", num(rs, "returns_twrr_ytd"));
                    d.twrr.put("2Y", num(rs, "returns_twrr_two_year"));
                    d.twrr.put("3Y", num(rs, "returns_twrr_three_year"));
                    d.twrr.put("5Y", num(rs, "returns_twrr_five_year"));
                    d.twrr.put("SI", num(rs, "returns_twrr_since_inception"));
                }, memberid, portfolioid);

        jdbc.query("SELECT * FROM portfolio_twrr_monthly WHERE memberid = ? AND portfolioid = ? ORDER BY returns_year",
                (ResultSet rs) -> { d.monthly.put(rs.getInt("returns_year"), months(rs)); }, memberid, portfolioid);

        jdbc.query("SELECT date, cashflow, description FROM portfolio_returns_calculation_support " +
                        "WHERE memberid = ? AND portfolioid = ? AND cashflow <> 0 ORDER BY date",
                (ResultSet rs) -> {
                    // stored with money put in as a negative number
                    d.flows.add(new Object[]{rs.getDate("date").toLocalDate(), rs.getString("description"), -rs.getDouble("cashflow")});
                }, memberid, portfolioid);

        if (d.startDate == null) d.startDate = d.flows.isEmpty() ? statementDate.minusYears(1) : (LocalDate) d.flows.get(0)[0];

        jdbc.query("SELECT b.benchmark_name, b.benchmark_type, b.is_mutual_fund, s.* FROM benchmark_twrr_summary s " +
                        "JOIN benchmark b ON b.benchmarkid = s.benchmarkid ORDER BY b.benchmark_type, b.is_mutual_fund, b.benchmark_name",
                (ResultSet rs) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", rs.getString("benchmark_name"));
                    m.put("type", rs.getString("benchmark_type"));
                    m.put("mf", isYes(rs.getString("is_mutual_fund")));
                    m.put("1M", num(rs, "returns_twrr_since_current_month"));
                    m.put("3M", num(rs, "returns_twrr_three_months"));
                    m.put("6M", num(rs, "returns_twrr_half_year"));
                    m.put("1Y", num(rs, "returns_twrr_one_year"));
                    m.put("YTD", num(rs, "returns_twrr_ytd"));
                    m.put("2Y", num(rs, "returns_twrr_two_year"));
                    m.put("3Y", num(rs, "returns_twrr_three_year"));
                    m.put("5Y", num(rs, "returns_twrr_five_year"));
                    d.benchmarks.add(m);
                });

        jdbc.query("SELECT b.benchmark_name, m.* FROM benchmark_twrr_monthly m JOIN benchmark b ON b.benchmarkid = m.benchmarkid " +
                        "WHERE b.benchmark_name IN ('NIFTY', 'NIFTY200', 'BSEMidCap', 'BSESmallCap') ORDER BY m.year",
                (ResultSet rs) -> {
                    d.indexMonthly.computeIfAbsent(rs.getString("benchmark_name"), k -> new TreeMap<>()).put(rs.getInt("year"), months(rs));
                });
        return d;
    }

    /** is_mutual_fund holds 'Yes' / 'No' (or 1 / 0 in older copies). */
    private static boolean isYes(String v) {
        return v != null && (v.trim().equalsIgnoreCase("yes") || v.trim().equalsIgnoreCase("y") || v.trim().equals("1"));
    }

    /** stock_universe.asset_classid as set by JupyterProjects\\stock_universe_tool (AMFI-style ranks on Screener mcap). */
    static final Map<Integer, String> SIZE_BANDS = new LinkedHashMap<>();
    static {
        SIZE_BANDS.put(406010, "Large cap");
        SIZE_BANDS.put(406020, "Mid cap");
        SIZE_BANDS.put(406030, "Small cap");
        SIZE_BANDS.put(406040, "Micro cap");
    }

    /**
     * Size band and industry of a stock. Size: stock_universe.asset_classid, which the stock universe tool sets
     * by rank on market cap (top 100 large, 101-250 mid, 251-500 small, the rest micro). Industry: subindustry.
     */
    private String[] classify(String ticker) {
        String[] out = {"Unclassified", "Unclassified"};
        try {
        jdbc.query("SELECT su.asset_classid c, " +
                        "IFNULL(si.industry_name_display, si.sector_name_display) ind " +
                        "FROM stock_universe su " +
                        "LEFT JOIN subindustry si ON si.subindustryid = su.subindustryid " +
                        "WHERE su.ticker = ? OR su.nse_code = ? LIMIT 1",
                (ResultSet rs) -> {
                    String band = SIZE_BANDS.get(rs.getInt("c"));
                    if (band != null) out[0] = band;
                    String ind = rs.getString("ind");
                    if (ind != null && !ind.trim().isEmpty()) out[1] = ind.trim();
                }, ticker, ticker);
        } catch (Exception e) {
            // a missing table or column must not stop the statement; the stock just shows as unclassified
            logger.warn("Could not classify {}: {}", ticker, e.getMessage());
        }
        return out;
    }

    private static Double[] months(ResultSet rs) throws java.sql.SQLException {
        Double[] m = new Double[13];
        for (int i = 0; i < 12; i++) m[i] = num(rs, "returns_" + MONTHS[i]);
        m[12] = num(rs, "returns_calendar_year");
        return m;
    }

    /** Stored returns are fractions (0.2 = 20%); the report works in percent. */
    private static Double num(ResultSet rs, String col) throws java.sql.SQLException {
        BigDecimal v = rs.getBigDecimal(col);
        return v == null ? null : v.doubleValue() * 100;
    }

    // =====================================================================================================
    // the PDF
    // =====================================================================================================

    public byte[] build(Data d) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 36, 36, 54, 56);
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        writer.setPageEvent(new Frame(d));
        doc.addTitle(title(d) + " statement " + d.statementDate);
        doc.addAuthor(FUND_MANAGER);
        doc.open();

        cover(doc, d);
        summaryTiles(doc, d);
        trailingReturns(doc, d);
        growthChart(doc, writer, d);

        doc.newPage();
        holdings(doc, d);
        allocation(doc, d);
        calendarYears(doc, d);
        monthlyGrid(doc, d);

        doc.newPage();
        flows(doc, d);
        peers(doc, d);
        disclaimer(doc);

        doc.close();
        return out.toByteArray();
    }

    private String title(Data d) {
        return d.compositeName.isEmpty() ? "Portfolio " + d.portfolioid : d.compositeName;
    }

    /** Thin green bar on top, small header from page 2, split bar and navy band at the foot of every page. */
    private class Frame extends PdfPageEventHelper {
        private final Data d;
        Frame(Data d) { this.d = d; }

        @Override
        public void onEndPage(PdfWriter writer, Document doc) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = doc.getPageSize();
            float w = page.getWidth();
            cb.saveState();
            cb.setColorFill(GREEN);
            cb.rectangle(0, page.getHeight() - 6, w, 6);
            cb.fill();
            // footer: green / navy split bar, then a navy band
            cb.setColorFill(GREEN);
            cb.rectangle(0, 30, w * 0.72f, 3);
            cb.fill();
            cb.setColorFill(NAVY);
            cb.rectangle(w * 0.72f, 30, w * 0.28f, 3);
            cb.fill();
            cb.rectangle(0, 0, w, 30);
            cb.fill();
            cb.restoreState();
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase("sudhirkulaye.com", b(8, GREEN)), 36, 11, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_CENTER,
                    new Phrase("For the named client only. Not investment advice. Past performance does not guarantee future returns.", f(6.5f, FOOT_TEXT)),
                    w / 2, 11, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase("Page " + writer.getPageNumber(), f(8, FOOT_TEXT)), w - 36, 11, 0);
            if (writer.getPageNumber() > 1) {
                String who = d.model ? title(d) + " model portfolio" : d.clientName + (d.moslCode.isEmpty() ? "" : " (" + d.moslCode + ")");
                ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(title(d).toUpperCase(Locale.ROOT), b(9, NAVY)), 36, page.getHeight() - 26, 0);
                ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase(who + " · " + longDate(d.statementDate), f(8, MUTED)),
                        w - 36, page.getHeight() - 26, 0);
            }
        }
    }

    private void cover(Document doc, Data d) throws Exception {
        PdfPTable t = new PdfPTable(new float[]{1.1f, 5f, 3.4f});
        t.setWidthPercentage(100);
        PdfPCell logo = new PdfPCell();
        logo.setBorder(Rectangle.NO_BORDER);
        try {
            Image img = Image.getInstance(PmsPortfolioReport.class.getResource("/static/images/Logo.png"));
            img.scaleToFit(52, 52);
            logo.addElement(img);
        } catch (Exception e) {
            logger.debug("No logo for the report: {}", e.getMessage());
        }
        t.addCell(logo);

        PdfPCell name = new PdfPCell();
        name.setBorder(Rectangle.NO_BORDER);
        name.setVerticalAlignment(Element.ALIGN_MIDDLE);
        Paragraph p1 = new Paragraph(title(d).toUpperCase(Locale.ROOT), b(20, NAVY));
        p1.setLeading(22);
        name.addElement(p1);
        String sub = (d.model ? "MODEL PORTFOLIO" : "PORTFOLIO STATEMENT") + " · " +
                d.statementDate.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)).toUpperCase(Locale.ROOT);
        name.addElement(new Paragraph(sub, b(8.5f, GREEN)));
        t.addCell(name);

        PdfPCell right = new PdfPCell();
        right.setBorder(Rectangle.NO_BORDER);
        right.setHorizontalAlignment(Element.ALIGN_RIGHT);
        addRight(right, "Statement date", longDate(d.statementDate), true);
        if (d.model) addRight(right, "Fund manager", FUND_MANAGER, false);
        else addRight(right, "Client", d.clientName + (d.moslCode.isEmpty() ? "" : " · " + d.moslCode), false);
        addRight(right, "Portfolio", "No. " + d.portfolioid + " · since " + longDate(d.startDate), false);
        t.addCell(right);
        doc.add(t);
        doc.add(splitBar(4));
    }

    private void addRight(PdfPCell c, String label, String value, boolean strong) {
        Paragraph l = new Paragraph(label, f(7.5f, MUTED));
        l.setAlignment(Element.ALIGN_RIGHT);
        Paragraph v = new Paragraph(value, strong ? b(10, NAVY) : b(8.5f, DARK));
        v.setAlignment(Element.ALIGN_RIGHT);
        v.setSpacingAfter(2);
        c.addElement(l);
        c.addElement(v);
    }

    private PdfPTable splitBar(float height) throws DocumentException {
        PdfPTable bar = new PdfPTable(new float[]{72, 28});
        bar.setWidthPercentage(100);
        bar.setSpacingBefore(6);
        bar.setSpacingAfter(12);
        for (BaseColor c : new BaseColor[]{GREEN, NAVY}) {
            PdfPCell cell = new PdfPCell();
            cell.setFixedHeight(height);
            cell.setBorder(Rectangle.NO_BORDER);
            cell.setBackgroundColor(c);
            bar.addCell(cell);
        }
        return bar;
    }

    /** Section title with the green left rule, as in the email. */
    private PdfPTable section(String text) throws DocumentException {
        PdfPTable t = new PdfPTable(1);
        t.setWidthPercentage(100);
        t.setSpacingBefore(10);
        t.setSpacingAfter(6);
        PdfPCell c = new PdfPCell(new Phrase(text.toUpperCase(Locale.ROOT), b(8.5f, NAVY)));
        c.setBorder(Rectangle.LEFT);
        c.setBorderColorLeft(GREEN);
        c.setBorderWidthLeft(3);
        c.setPaddingLeft(8);
        c.setPaddingTop(1);
        c.setPaddingBottom(3);
        t.addCell(c);
        return t;
    }

    private void summaryTiles(Document doc, Data d) throws DocumentException {
        double gain = d.marketValue - d.netInvestment;
        Double abs = d.netInvestment > 0 ? gain / d.netInvestment * 100 : null;
        PdfPTable t = new PdfPTable(5);
        t.setWidthPercentage(100);
        t.setSpacingAfter(4);
        tile(t, "Net investment", rupee + inr(d.netInvestment), null, null);
        tile(t, "Current value", rupee + inr(d.marketValue), null, null);
        tile(t, "Gain / loss", (gain < 0 ? "-" : "") + rupee + inr(Math.abs(gain)), gain, null);
        tile(t, "Absolute return", pct(abs), abs, "on net investment");
        Double si = d.twrr.get("SI");
        tile(t, "Return p.a.", pct(si), si, "time-weighted, since " + d.startDate.getYear());
        doc.add(t);
    }

    private void tile(PdfPTable t, String label, String value, Double sign, String note) {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.BOX);
        c.setBorderColor(BaseColor.WHITE);
        c.setBorderWidth(2);
        c.setBackgroundColor(PANEL);
        c.setPadding(7);
        c.addElement(new Paragraph(label.toUpperCase(Locale.ROOT), b(6.5f, MUTED)));
        BaseColor col = sign == null ? NAVY : sign < 0 ? NEG : POS;
        Paragraph v = new Paragraph(value, b(12, col));
        v.setSpacingBefore(1);
        c.addElement(v);
        if (note != null) c.addElement(new Paragraph(note, f(6.5f, MUTED)));
        t.addCell(c);
    }

    // ---------------- returns vs indices

    private static final String[] WINDOWS = {"1M", "3M", "6M", "1Y", "YTD", "2Y", "3Y", "5Y"};
    private static final String[] WINDOW_LABELS = {"1M", "3M", "6M", "1Yr", "YTD", "2Yr", "3Yr", "5Yr"};
    private static final int[] WINDOW_MONTHS = {1, 3, 6, 12, 0, 24, 36, 60};

    private void trailingReturns(Document doc, Data d) throws DocumentException {
        doc.add(section("Performance against benchmarks (as of " + longDate(d.statementDate) + ")"));
        long ageMonths = java.time.temporal.ChronoUnit.MONTHS.between(d.startDate, d.statementDate);
        double[] chain = growth(d, null);
        int n = chain.length - 1;
        PdfPTable t = new PdfPTable(new float[]{3.2f, 1, 1, 1, 1, 1, 1, 1, 1, 1.5f});
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        head(t, "Portfolio / Index", Element.ALIGN_LEFT);
        for (String w : WINDOW_LABELS) head(t, w, Element.ALIGN_CENTER);
        head(t, "Since inception", Element.ALIGN_CENTER);

        PdfPCell nameCell = cell(new Phrase(title(d) + " \u2605", b(8, NAVY)), PANEL, Element.ALIGN_LEFT);
        nameCell.setBorder(Rectangle.LEFT);
        nameCell.setBorderColorLeft(GREEN);
        nameCell.setBorderWidthLeft(3);
        t.addCell(nameCell);
        Map<String, Object> nifty = bench(d, "NIFTY");
        for (int i = 0; i < WINDOWS.length; i++) {
            Double v = ageMonths + 1 >= WINDOW_MONTHS[i] ? d.twrr.get(WINDOWS[i]) : null;
            Double vs = nifty == null ? null : (Double) nifty.get(WINDOWS[i]);
            t.addCell(pctCell(v, PANEL, true, v != null && vs != null ? (v >= vs ? POS : NEG) : null));
        }
        t.addCell(pctCell(d.twrr.get("SI"), PANEL, true, null));

        for (int k = 0; k < INDICES.length; k++) {
            Map<String, Object> m = bench(d, INDICES[k]);
            BaseColor bg = k % 2 == 0 ? BaseColor.WHITE : ALT;
            t.addCell(cell(new Phrase(INDEX_LABELS[k], f(8, TEXT)), bg, Element.ALIGN_LEFT));
            for (String w : WINDOWS) t.addCell(pctCell(m == null ? null : (Double) m.get(w), bg, false, null));
            double[] ix = growth(d, INDICES[k]);
            Double si = ix.length > 1 && n > 0 && !Double.isNaN(ix[ix.length - 1]) ? annualise(ix[ix.length - 1] / 100, n) : null;
            t.addCell(pctCell(si, bg, false, null));
        }
        doc.add(t);
        doc.add(note("\u2605 Time-weighted returns (TWRR), so money added or taken out does not change them. Under 1 year: absolute. 1 year and longer, and since inception: per year (CAGR). " +
                "Green: ahead of NIFTY 50 over that period; red: behind it. Index returns since inception cover the same months as the portfolio."));
    }

    private Map<String, Object> bench(Data d, String name) {
        for (Map<String, Object> m : d.benchmarks) if (name.equalsIgnoreCase((String) m.get("name"))) return m;
        return null;
    }

    private static Double annualise(double ratio, int months) {
        if (months < 12) return (ratio - 1) * 100;
        return (Math.pow(ratio, 12.0 / months) - 1) * 100;
    }

    /**
     * Growth of 100 month by month from inception (index == null: the portfolio). A portfolio started after
     * the 15th is counted from the next month, for it and for the indices alike, so both cover the same months.
     */
    private double[] growth(Data d, String index) {
        YearMonthIter it = new YearMonthIter(d);
        TreeMap<Integer, Double[]> src = index == null ? d.monthly : d.indexMonthly.get(index);
        List<Double> out = new ArrayList<>();
        out.add(100.0);
        double v = 100;
        for (int[] ym = it.first(); ym != null; ym = it.next(ym)) {
            Double[] row = src == null ? null : src.get(ym[0]);
            Double r = row == null ? null : row[ym[1]];
            if (r == null) { out.add(Double.NaN); continue; }
            v *= 1 + r / 100;
            out.add(v);
        }
        double[] a = new double[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }

    /** Months counted in the growth chart and since-inception figures: [year, month index 0-11]. */
    private static class YearMonthIter {
        final int y0, m0, y1, m1;
        YearMonthIter(Data d) {
            LocalDate s = d.startDate.getDayOfMonth() > 15 ? d.startDate.plusMonths(1) : d.startDate;
            y0 = s.getYear(); m0 = s.getMonthValue() - 1;
            y1 = d.statementDate.getYear(); m1 = d.statementDate.getMonthValue() - 1;
        }
        int[] first() { return (y0 * 12 + m0) > (y1 * 12 + m1) ? null : new int[]{y0, m0}; }
        int[] next(int[] ym) {
            int k = ym[0] * 12 + ym[1] + 1;
            return k > y1 * 12 + m1 ? null : new int[]{k / 12, k % 12};
        }
        String label(int i) {
            int k = y0 * 12 + m0 + i - 1;   // point i is the end of the i-th month; point 0 is the start
            return MONTH_LABELS[Math.floorMod(k, 12)] + " " + Math.floorDiv(k, 12);
        }
    }

    private void growthChart(Document doc, PdfWriter writer, Data d) throws DocumentException {
        doc.add(section("Growth of " + rupee + "100 since inception"));
        List<double[]> series = new ArrayList<>();
        List<String> names = new ArrayList<>();
        series.add(growth(d, null));
        names.add(title(d));
        for (int k = 0; k < INDICES.length; k++) {
            double[] s = growth(d, INDICES[k]);
            boolean any = false;
            for (int i = 1; i < s.length; i++) if (!Double.isNaN(s[i])) any = true;
            if (any) { series.add(s); names.add(INDEX_LABELS[k]); }
        }
        int points = series.get(0).length;
        if (points < 3) {
            doc.add(note("The chart starts once the portfolio has two full months of returns."));
            return;
        }
        float w = 523, h = 200, left = 34, bottom = 22, top = 8, right = 8;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (double[] s : series) for (double v : s) if (!Double.isNaN(v)) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        double step = niceStep((hi - lo) / 4);
        lo = Math.floor(lo / step) * step;
        hi = Math.ceil(hi / step) * step;
        if (hi <= lo) hi = lo + step;

        PdfTemplate tp = writer.getDirectContent().createTemplate(w, h);
        float pw = w - left - right, ph = h - bottom - top;
        tp.setLineWidth(0.4f);
        for (double g = lo; g <= hi + step / 2; g += step) {
            float y = (float) (bottom + (g - lo) / (hi - lo) * ph);
            tp.setColorStroke(g == 100 ? MUTED : new BaseColor(0xe3, 0xe8, 0xe3));
            tp.moveTo(left, y);
            tp.lineTo(left + pw, y);
            tp.stroke();
            text(tp, String.valueOf((int) Math.round(g)), left - 4, y - 2.5f, Element.ALIGN_RIGHT, 6.5f, MUTED);
        }
        YearMonthIter it = new YearMonthIter(d);
        int every = points > 48 ? 12 : points > 18 ? 6 : points > 8 ? 3 : 1;
        for (int i = 1; i < points; i += every) {
            float x = left + (float) i / (points - 1) * pw;
            text(tp, it.label(i), x, 6, Element.ALIGN_CENTER, 6, MUTED);
        }
        for (int s = series.size() - 1; s >= 0; s--) {
            double[] v = series.get(s);
            tp.setColorStroke(SERIES[s % SERIES.length]);
            tp.setLineWidth(s == 0 ? 1.8f : 0.9f);
            boolean pen = false;
            for (int i = 0; i < v.length; i++) {
                if (Double.isNaN(v[i])) { pen = false; continue; }
                float x = left + (float) i / (points - 1) * pw;
                float y = (float) (bottom + (v[i] - lo) / (hi - lo) * ph);
                if (pen) tp.lineTo(x, y); else tp.moveTo(x, y);
                pen = true;
            }
            tp.stroke();
        }
        Image img = Image.getInstance(tp);
        img.setAlignment(Element.ALIGN_CENTER);
        doc.add(img);

        PdfPTable legend = new PdfPTable(series.size());
        legend.setWidthPercentage(100);
        for (int s = 0; s < series.size(); s++) {
            double[] v = series.get(s);
            double last = v[v.length - 1];
            Phrase ph2 = new Phrase();
            ph2.add(new Chunk("\u25A0 ", b(9, SERIES[s % SERIES.length])));
            ph2.add(new Chunk(names.get(s) + (Double.isNaN(last) ? "" : "  " + Math.round(last)), s == 0 ? b(7.5f, NAVY) : f(7.5f, TEXT)));
            PdfPCell c = new PdfPCell(ph2);
            c.setBorder(Rectangle.NO_BORDER);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            legend.addCell(c);
        }
        doc.add(legend);
    }

    private void text(PdfTemplate tp, String s, float x, float y, int align, float size, BaseColor c) {
        tp.beginText();
        tp.setFontAndSize(regular, size);
        tp.setColorFill(c);
        float wid = regular.getWidthPoint(s, size);
        float x0 = align == Element.ALIGN_RIGHT ? x - wid : align == Element.ALIGN_CENTER ? x - wid / 2 : x;
        tp.setTextMatrix(x0, y);
        tp.showText(s);
        tp.endText();
    }

    private static double niceStep(double raw) {
        if (raw <= 0) return 10;
        double mag = Math.pow(10, Math.floor(Math.log10(raw)));
        double n = raw / mag;
        return (n <= 1 ? 1 : n <= 2 ? 2 : n <= 5 ? 5 : 10) * mag;
    }

    // ---------------- holdings

    private void holdings(Document doc, Data d) throws DocumentException {
        doc.add(section("Holdings as of " + longDate(d.statementDate)));
        PdfPTable t = new PdfPTable(new float[]{3.4f, 1.2f, 1.3f, 1.6f, 1.6f, 1.5f, 1.1f, 2});
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        head(t, "Security", Element.ALIGN_LEFT);
        for (String h : new String[]{"Quantity", "Avg cost", "Cost", "Market value", "Gain / loss", "Return", "Weight"})
            head(t, h, Element.ALIGN_RIGHT);
        double total = d.marketValue, cost = 0, value = 0;
        int i = 0;
        for (Object[] h : d.holdings) {
            BaseColor bg = i++ % 2 == 0 ? BaseColor.WHITE : ALT;
            double q = (Double) h[1], c = (Double) h[2], v = (Double) h[3];
            cost += c;
            value += v;
            t.addCell(cell(new Phrase(String.valueOf(h[0]), f(8, DARK)), bg, Element.ALIGN_LEFT));
            t.addCell(cell(new Phrase(inr(q), f(8, TEXT)), bg, Element.ALIGN_RIGHT));
            t.addCell(cell(new Phrase(q > 0 ? inr2(c / q) : "", f(8, TEXT)), bg, Element.ALIGN_RIGHT));
            t.addCell(cell(new Phrase(inr(c), f(8, TEXT)), bg, Element.ALIGN_RIGHT));
            t.addCell(cell(new Phrase(inr(v), b(8, DARK)), bg, Element.ALIGN_RIGHT));
            t.addCell(cell(new Phrase(signedInr(v - c), f(8, v - c < 0 ? NEG : POS)), bg, Element.ALIGN_RIGHT));
            Double r = c > 0 ? (v / c - 1) * 100 : null;
            t.addCell(pctCell(r, bg, false, null, Element.ALIGN_RIGHT));
            t.addCell(weightCell(total > 0 ? v / total : 0, bg));
        }
        double cash = 0;
        List<String> parts = new ArrayList<>();
        for (Object[] c : d.cash) { cash += (Double) c[1]; parts.add(String.valueOf(c[0])); }
        Phrase cashName = new Phrase();
        cashName.add(new Chunk("Cash & equivalents", b(8, NAVY)));
        if (!parts.isEmpty()) cashName.add(new Chunk("  " + String.join(", ", parts), f(6.5f, MUTED)));
        t.addCell(cell(cashName, PANEL, Element.ALIGN_LEFT));
        for (int k = 0; k < 3; k++) t.addCell(cell(new Phrase("", f(8, TEXT)), PANEL, Element.ALIGN_RIGHT));
        t.addCell(cell(new Phrase(inr(cash), b(8, NAVY)), PANEL, Element.ALIGN_RIGHT));
        for (int k = 0; k < 2; k++) t.addCell(cell(new Phrase("", f(8, TEXT)), PANEL, Element.ALIGN_RIGHT));
        t.addCell(weightCell(total > 0 ? cash / total : 0, PANEL));

        t.addCell(totalCell("Total", Element.ALIGN_LEFT));
        t.addCell(totalCell("", Element.ALIGN_RIGHT));
        t.addCell(totalCell("", Element.ALIGN_RIGHT));
        t.addCell(totalCell(inr(cost), Element.ALIGN_RIGHT));
        t.addCell(totalCell(inr(value + cash), Element.ALIGN_RIGHT));
        t.addCell(totalCell(signedInr(value - cost), Element.ALIGN_RIGHT));
        t.addCell(totalCell(cost > 0 ? pct((value / cost - 1) * 100) : "", Element.ALIGN_RIGHT));
        t.addCell(totalCell("100%", Element.ALIGN_RIGHT));
        doc.add(t);
        doc.add(note("Gain / loss and return are on the purchase cost of the shares held now. Cash includes MOSL cash and the liquid / gilt ETFs used to hold it."));
    }

    /** Weight as text with a small green bar, drawn behind the cell. */
    private PdfPCell weightCell(final double w, BaseColor bg) {
        PdfPCell c = cell(new Phrase(String.format(Locale.ENGLISH, "%.1f%%", w * 100), f(8, TEXT)), bg, Element.ALIGN_RIGHT);
        c.setCellEvent(new PdfPCellEvent() {
            @Override
            public void cellLayout(PdfPCell cell, Rectangle r, PdfContentByte[] canvases) {
                PdfContentByte cb = canvases[PdfPTable.BACKGROUNDCANVAS];
                float maxW = (r.getWidth() - 4) * 0.55f;
                cb.saveState();
                cb.setColorFill(GREEN);
                cb.rectangle(r.getLeft() + 3, r.getBottom() + r.getHeight() / 2 - 2.5f, (float) Math.max(0, Math.min(1, w)) * maxW, 5);
                cb.fill();
                cb.restoreState();
            }
        });
        return c;
    }

    // ---------------- calendar years and months

    /** Market-cap and industry split of the portfolio, side by side; cash shown as its own line in both. */
    private void allocation(Document doc, Data d) throws DocumentException {
        if (d.holdings.isEmpty()) return;
        double cash = 0;
        for (Object[] c : d.cash) cash += (Double) c[1];
        double total = d.marketValue > 0 ? d.marketValue : 1;
        Map<String, Double> size = new LinkedHashMap<>();
        for (String k : SIZE_BANDS.values()) size.put(k, 0.0);
        Map<String, Double> industry = new HashMap<>();
        for (Object[] h : d.holdings) {
            size.merge((String) h[4], (Double) h[3], Double::sum);
            industry.merge((String) h[5], (Double) h[3], Double::sum);
        }
        List<Map.Entry<String, Double>> ind = new ArrayList<>(industry.entrySet());
        ind.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

        size.values().removeIf(v -> v == 0);
        doc.add(section("Allocation"));
        PdfPTable outer = new PdfPTable(new float[]{1, 0.06f, 1.4f});
        outer.setWidthPercentage(100);
        PdfPCell left = new PdfPCell(allocTable("Market cap", new ArrayList<>(size.entrySet()), cash, total));
        left.setBorder(Rectangle.NO_BORDER);
        left.setPadding(0);
        outer.addCell(left);
        PdfPCell gap = new PdfPCell();
        gap.setBorder(Rectangle.NO_BORDER);
        outer.addCell(gap);
        PdfPCell right = new PdfPCell(allocTable("Industry", ind, cash, total));
        right.setBorder(Rectangle.NO_BORDER);
        right.setPadding(0);
        outer.addCell(right);
        doc.add(outer);
        doc.add(note("Market cap by rank on market cap, as AMFI does: top 100 companies large cap, 101-250 mid cap, 251-500 small cap, the rest micro cap. Weights are of the whole portfolio, cash included."));
    }

    private PdfPTable allocTable(String title, List<Map.Entry<String, Double>> rows, double cash, double total) {
        PdfPTable t = new PdfPTable(new float[]{2.6f, 1.4f, 1.6f});
        t.setWidthPercentage(100);
        head(t, title, Element.ALIGN_LEFT);
        head(t, "Value", Element.ALIGN_RIGHT);
        head(t, "Weight", Element.ALIGN_RIGHT);
        int i = 0;
        for (Map.Entry<String, Double> e : rows) {
            BaseColor bg = i++ % 2 == 0 ? BaseColor.WHITE : ALT;
            t.addCell(cell(new Phrase(e.getKey(), f(8, DARK)), bg, Element.ALIGN_LEFT));
            t.addCell(cell(new Phrase(inr(e.getValue()), f(8, TEXT)), bg, Element.ALIGN_RIGHT));
            t.addCell(weightCell(e.getValue() / total, bg));
        }
        t.addCell(cell(new Phrase("Cash & equivalents", b(8, NAVY)), PANEL, Element.ALIGN_LEFT));
        t.addCell(cell(new Phrase(inr(cash), f(8, NAVY)), PANEL, Element.ALIGN_RIGHT));
        t.addCell(weightCell(cash / total, PANEL));
        return t;
    }

    private void calendarYears(Document doc, Data d) throws DocumentException {
        if (d.monthly.isEmpty()) return;
        doc.add(section("Calendar-year returns"));
        PdfPTable t = new PdfPTable(new float[]{1.4f, 1.5f, 1, 1, 1, 1});
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        head(t, "Year", Element.ALIGN_LEFT);
        head(t, title(d), Element.ALIGN_CENTER);
        for (String l : INDEX_LABELS) head(t, l, Element.ALIGN_CENTER);
        int i = 0;
        for (Integer year : d.monthly.descendingKeySet()) {
            if (year < d.startDate.getYear() || year > d.statementDate.getYear()) continue;
            BaseColor bg = i++ % 2 == 0 ? BaseColor.WHITE : ALT;
            String label = String.valueOf(year);
            if (year == d.statementDate.getYear()) label += " (YTD)";
            if (year == d.startDate.getYear()) label += " *";
            t.addCell(cell(new Phrase(label, b(8, DARK)), bg, Element.ALIGN_LEFT));
            Double p = d.monthly.get(year)[12];
            Double n = indexYear(d, "NIFTY", year);
            t.addCell(pctCell(p, PANEL, true, p != null && n != null ? (p >= n ? POS : NEG) : null));
            for (String ix : INDICES) t.addCell(pctCell(indexYear(d, ix, year), bg, false, null));
        }
        doc.add(t);
        doc.add(note("* First year from " + longDate(d.startDate) + " for the portfolio; index figures are for the full year."));
    }

    private Double indexYear(Data d, String index, int year) {
        TreeMap<Integer, Double[]> m = d.indexMonthly.get(index);
        Double[] row = m == null ? null : m.get(year);
        return row == null ? null : row[12];
    }

    private void monthlyGrid(Document doc, Data d) throws DocumentException {
        if (d.monthly.isEmpty()) return;
        doc.add(section("Monthly returns of the portfolio (%)"));
        float[] widths = new float[14];
        widths[0] = 1.1f;
        for (int i = 1; i < 13; i++) widths[i] = 1;
        widths[13] = 1.2f;
        PdfPTable t = new PdfPTable(widths);
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        head(t, "Year", Element.ALIGN_LEFT);
        for (String m : MONTH_LABELS) head(t, m, Element.ALIGN_CENTER);
        head(t, "Year", Element.ALIGN_CENTER);
        int i = 0;
        for (Integer year : d.monthly.descendingKeySet()) {
            if (year < d.startDate.getYear() || year > d.statementDate.getYear()) continue;
            BaseColor bg = i++ % 2 == 0 ? BaseColor.WHITE : ALT;
            Double[] row = d.monthly.get(year);
            t.addCell(cell(new Phrase(String.valueOf(year), b(7.5f, DARK)), bg, Element.ALIGN_LEFT));
            for (int m = 0; m < 12; m++) {
                boolean before = year == d.startDate.getYear() && m < d.startDate.getMonthValue() - 1;
                boolean after = year == d.statementDate.getYear() && m > d.statementDate.getMonthValue() - 1;
                Double v = before || after ? null : row[m];
                PdfPCell c = cell(new Phrase(v == null ? "" : String.format(Locale.ENGLISH, "%.1f", v),
                        f(7, v == null ? TEXT : v < 0 ? NEG : POS)), heat(v, bg), Element.ALIGN_CENTER);
                t.addCell(c);
            }
            t.addCell(pctCell(row[12], PANEL, true, null));
        }
        doc.add(t);
    }

    /** A light green or red tint for bigger months; small moves keep the row colour. */
    private static BaseColor heat(Double v, BaseColor bg) {
        if (v == null || Math.abs(v) < 3) return bg;
        double k = Math.min(1, (Math.abs(v) - 3) / 12);
        int[] base = v > 0 ? new int[]{0xe3, 0xf1, 0xd3} : new int[]{0xf8, 0xdf, 0xdc};
        int[] deep = v > 0 ? new int[]{0xc5, 0xe3, 0xa0} : new int[]{0xf0, 0xb9, 0xb2};
        return new BaseColor((int) (base[0] + (deep[0] - base[0]) * k), (int) (base[1] + (deep[1] - base[1]) * k),
                (int) (base[2] + (deep[2] - base[2]) * k));
    }

    // ---------------- money in and out

    private void flows(Document doc, Data d) throws DocumentException {
        doc.add(section("Money added and withdrawn"));
        PdfPTable t = new PdfPTable(new float[]{1.6f, 4, 1.8f, 1.8f});
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        head(t, "Date", Element.ALIGN_LEFT);
        head(t, "Description", Element.ALIGN_LEFT);
        head(t, "Added", Element.ALIGN_RIGHT);
        head(t, "Withdrawn", Element.ALIGN_RIGHT);
        double in = 0, out = 0;
        int i = 0;
        for (Object[] r : d.flows) {
            BaseColor bg = i++ % 2 == 0 ? BaseColor.WHITE : ALT;
            double a = (Double) r[2];
            if (a > 0) in += a; else out -= a;
            t.addCell(cell(new Phrase(longDate((LocalDate) r[0]), f(8, TEXT)), bg, Element.ALIGN_LEFT));
            t.addCell(cell(new Phrase(r[1] == null ? "" : String.valueOf(r[1]), f(8, TEXT)), bg, Element.ALIGN_LEFT));
            t.addCell(cell(new Phrase(a > 0 ? inr(a) : "", f(8, POS)), bg, Element.ALIGN_RIGHT));
            t.addCell(cell(new Phrase(a < 0 ? inr(-a) : "", f(8, NEG)), bg, Element.ALIGN_RIGHT));
        }
        if (d.flows.isEmpty()) {
            PdfPCell c = cell(new Phrase("No money added or withdrawn.", f(8, MUTED)), BaseColor.WHITE, Element.ALIGN_LEFT);
            c.setColspan(4);
            t.addCell(c);
        }
        t.addCell(totalCell("Net investment", Element.ALIGN_LEFT));
        t.addCell(totalCell(rupee + inr(in - out), Element.ALIGN_LEFT));
        t.addCell(totalCell(inr(in), Element.ALIGN_RIGHT));
        t.addCell(totalCell(inr(out), Element.ALIGN_RIGHT));
        doc.add(t);
    }

    // ---------------- peer funds

    private void peers(Document doc, Data d) throws DocumentException {
        if (d.benchmarks.isEmpty()) return;
        doc.add(section("Compared with peer mutual funds"));
        PdfPTable t = new PdfPTable(new float[]{3.6f, 1, 1, 1, 1, 1, 1, 1, 1});
        t.setWidthPercentage(100);
        t.setHeaderRows(1);
        head(t, "Fund / Index", Element.ALIGN_LEFT);
        for (String w : WINDOW_LABELS) head(t, w, Element.ALIGN_CENTER);
        PdfPCell nameCell = cell(new Phrase(title(d) + " \u2605", b(7.5f, NAVY)), PANEL, Element.ALIGN_LEFT);
        nameCell.setBorder(Rectangle.LEFT);
        nameCell.setBorderColorLeft(GREEN);
        nameCell.setBorderWidthLeft(3);
        t.addCell(nameCell);
        long ageMonths = java.time.temporal.ChronoUnit.MONTHS.between(d.startDate, d.statementDate);
        for (int i = 0; i < WINDOWS.length; i++) {
            Double v = ageMonths + 1 >= WINDOW_MONTHS[i] ? d.twrr.get(WINDOWS[i]) : null;
            t.addCell(pctCell(v, PANEL, true, null, Element.ALIGN_CENTER, 7.5f));
        }
        String type = null;
        int i = 0;
        for (Map<String, Object> m : d.benchmarks) {
            String ty = String.valueOf(m.get("type"));
            if (!ty.equals(type)) {
                type = ty;
                i = 0;
                PdfPCell band = cell(new Phrase(ty.toUpperCase(Locale.ROOT), b(7, GREEN)), NAVY, Element.ALIGN_LEFT);
                band.setColspan(9);
                band.setPaddingTop(2);
                band.setPaddingBottom(3);
                t.addCell(band);
            }
            BaseColor bg = i++ % 2 == 0 ? BaseColor.WHITE : ALT;
            boolean index = !Boolean.TRUE.equals(m.get("mf"));
            t.addCell(cell(new Phrase(indexLabel(String.valueOf(m.get("name"))), index ? b(7, DARK) : f(7, TEXT)), bg, Element.ALIGN_LEFT));
            for (String w : WINDOWS) t.addCell(pctCell((Double) m.get(w), bg, false, null, Element.ALIGN_CENTER, 7));
        }
        doc.add(t);
        doc.add(note("Direct plans, growth option. A concentrated portfolio of a few stocks is not directly comparable with diversified mutual funds."));
    }

    private static String indexLabel(String name) {
        for (int k = 0; k < INDICES.length; k++) if (INDICES[k].equalsIgnoreCase(name)) return INDEX_LABELS[k];
        return name;
    }

    private void disclaimer(Document doc) throws DocumentException {
        doc.add(section("Important"));
        Paragraph p = new Paragraph(
                "This statement is produced by our portfolio system and needs no signature. Valuations use the latest closing prices " +
                        "available to us and may differ from the depository or broker statement; trades still settling may not be reflected. " +
                        "Please tell us within 7 days of receiving it if anything looks wrong. It is for your private use only, is not investment " +
                        "advice or an offer to buy or sell any security, and should not be used for your tax returns. Investments in equities carry " +
                        "risk, including loss of capital, and past performance does not guarantee future returns. For any question, please call " +
                        FUND_MANAGER + ".", f(7, MUTED));
        p.setLeading(9.5f);
        doc.add(p);
    }

    // =====================================================================================================
    // cells and formats
    // =====================================================================================================

    private void head(PdfPTable t, String text, int align) {
        PdfPCell c = new PdfPCell(new Phrase(text, b(7.5f, BaseColor.WHITE)));
        c.setBackgroundColor(NAVY);
        c.setBorder(Rectangle.NO_BORDER);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        c.setPaddingTop(4);
        c.setPaddingBottom(5);
        c.setPaddingLeft(5);
        c.setPaddingRight(5);
        t.addCell(c);
    }

    private PdfPCell cell(Phrase p, BaseColor bg, int align) {
        PdfPCell c = new PdfPCell(p);
        c.setBackgroundColor(bg);
        c.setBorder(Rectangle.NO_BORDER);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        c.setPaddingTop(3);
        c.setPaddingBottom(4);
        c.setPaddingLeft(5);
        c.setPaddingRight(5);
        return c;
    }

    private PdfPCell totalCell(String text, int align) {
        PdfPCell c = cell(new Phrase(text, b(8, NAVY)), PANEL, align);
        c.setBorder(Rectangle.TOP);
        c.setBorderColorTop(NAVY);
        c.setBorderWidthTop(0.8f);
        return c;
    }

    private PdfPCell pctCell(Double v, BaseColor bg, boolean strong, BaseColor forced) {
        return pctCell(v, bg, strong, forced, Element.ALIGN_CENTER, 8);
    }

    private PdfPCell pctCell(Double v, BaseColor bg, boolean strong, BaseColor forced, int align) {
        return pctCell(v, bg, strong, forced, align, 8);
    }

    private PdfPCell pctCell(Double v, BaseColor bg, boolean strong, BaseColor forced, int align, float size) {
        BaseColor col = v == null ? MUTED : forced != null ? forced : v <= -0.05 ? NEG : POS;
        Font font = strong ? b(size, col) : f(size, col);
        return cell(new Phrase(v == null ? "\u2013" : pct(v), font), bg, align);
    }

    private Paragraph note(String text) {
        Paragraph p = new Paragraph(text, f(6.5f, MUTED));
        p.setSpacingBefore(3);
        p.setLeading(8.5f);
        return p;
    }

    static String pct(Double v) {
        if (v == null) return "\u2013";
        String s = String.format(Locale.ENGLISH, "%.1f", v);
        if (s.equals("-0.0")) s = "0.0";
        return s + "%";
    }

    static String longDate(LocalDate d) {
        return d == null ? "" : d.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
    }

    /** Indian digit grouping: 12,38,818. */
    static String inr(double v) {
        long n = Math.round(Math.abs(v));
        String s = Long.toString(n);
        StringBuilder out = new StringBuilder();
        if (s.length() > 3) {
            String head = s.substring(0, s.length() - 3);
            for (int i = 0; i < head.length(); i++) {
                out.append(head.charAt(i));
                int left = head.length() - 1 - i;
                if (left > 0 && left % 2 == 0) out.append(',');
            }
            out.append(',').append(s.substring(s.length() - 3));
        } else out.append(s);
        return (v < 0 && n != 0 ? "-" : "") + out;
    }

    static String inr2(double v) {
        long paise = Math.round(v * 100);
        return inr(paise / 100) + String.format(Locale.ENGLISH, ".%02d", Math.abs(paise % 100));
    }

    static String signedInr(double v) {
        return (v > 0.5 ? "+" : "") + inr(v);
    }

    /** File name for the month-end folder; the email drafter picks files by MOSL code and the _TOW ending. */
    public static String fileName(Data d) {
        String date = d.statementDate.format(DateTimeFormatter.BASIC_ISO_DATE);
        String comp = d.compositeName.isEmpty() ? "P" + d.portfolioid : d.compositeName.replaceAll("[^A-Za-z0-9+-]", "");
        if (d.model) return date + "_" + comp + "_ModelFolio.pdf";
        String first = d.firstName == null ? "" : d.firstName.replaceAll("[^A-Za-z0-9]", "");
        return date + "_" + d.memberid + "_" + (d.moslCode.isEmpty() ? "NOMOSL" : d.moslCode) + "_" + first + "_" + comp
                + "_P" + d.portfolioid + "_TOW.pdf";
    }

}
