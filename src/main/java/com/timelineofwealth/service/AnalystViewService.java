package com.timelineofwealth.service;

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.apache.poi.xssf.usermodel.XSSFRelation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParserFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Broker views per stock from the research workbook AnalystVeiwInsight.xlsx:
 *   ConsolidatedView (one row per stock, one consolidated view per broker) and the per-broker email sheets
 *   (Ticker, Date, Name, Category / Theme, Critical Factors, ...).
 *
 * Broker names are replaced with neutral labels ("Broker 1", "Broker 2", ...) before anything leaves the server,
 * because the research is shared privately. The workbook is read with the streaming API (it is several MB)
 * and cached until the file changes.
 */
@Service
public class AnalystViewService {
    private static final Logger logger = LoggerFactory.getLogger(AnalystViewService.class);
    static final String FILE = "C:/MyDocuments/03Business/05ResearchAndAnalysis/StockInvestments/CoworkProject/ResearchIntelligence/AnalystVeiwInsight.xlsx";

    /** email sheet -> neutral label; ConsolidatedView columns are matched by the same key word. */
    private static final String[][] BROKERS = {{"Ambit Emails", "AMBIT", "Broker 1"}, {"MOSL Emails", "MOSL", "Broker 2"}};
    private static final Pattern[] SCRUB_B = {
            Pattern.compile("\\bMotilal(\\s+Oswal)?(\\s+Financial\\s+Services)?(\\s+(Limited|Ltd\\.?))?", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bOswal\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bMOFSL\\b|\\bMOSL\\b|\\bMOFS\\b", Pattern.CASE_INSENSITIVE)};
    private static final Pattern[] SCRUB_A = {
            Pattern.compile("\\bAmbit(\\s+Capital)?\\b", Pattern.CASE_INSENSITIVE)};
    private static final Pattern DUP = Pattern.compile("(Broker [1-4])\\s*\\(\\s*\\1\\s*\\)");
    /** workbook row pointers such as "(r1206)" or "(r1081–r1383)" in the summary sheets */
    private static final Pattern ROW_REF = Pattern.compile("\\s*\\(\\s*r\\d+[^)]*\\)");
    private static final Pattern MY_VIEW = Pattern.compile("\\bMyView\\b");

    private volatile long loadedStamp = -1;
    private volatile Map<String, Map<String, Object>> byTicker = Collections.emptyMap();
    private volatile Map<String, Object> economy = Collections.emptyMap();
    private volatile Map<String, Object> sectors = Collections.emptyMap();
    private volatile Map<String, Map<String, Object>> brokerTargets = Collections.emptyMap();

    /**
     * Latest rating and target per stock from the Tracker sheet, keyed by ticker, then by neutral label
     * ("1" = Ambit, "2" = MOSL, "3" = Axis, "4" = PL): {reco, tp}, plus "date". Public pages send only the label, never the name.
     */
    public Map<String, Map<String, Object>> getBrokerTargets() { ensureLoaded(); return brokerTargets; }

    /** Macro summary from the Economy sheet: bottom line, nutshell, ranked critical points, indicator dashboard. */
    public Map<String, Object> getEconomy() { ensureLoaded(); return economy; }

    /** Sector scoreboard and per-sector detail from the Sector sheet. */
    public Map<String, Object> getSectors() { ensureLoaded(); return sectors; }

    public Map<String, Object> getViews(String ticker) {
        ensureLoaded();
        Map<String, Object> v = byTicker.get(ticker.toUpperCase(Locale.ROOT));
        if (v != null) return v;
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("ticker", scrub(ticker));
        empty.put("consolidated", new ArrayList<>());
        empty.put("notes", new ArrayList<>());
        return empty;
    }

    static String scrub(String s) {
        if (s == null) return null;
        String out = s;
        for (Pattern p : SCRUB_B) out = p.matcher(out).replaceAll("Broker 2");
        for (Pattern p : SCRUB_A) out = p.matcher(out).replaceAll("Broker 1");
        return DUP.matcher(out).replaceAll("$1").trim();
    }

    /** {@link #scrub(String)} on formatted text */
    private static RichText scrub(RichText t) {
        for (Pattern p : SCRUB_B) t = t.replaceAll(p, "Broker 2");
        for (Pattern p : SCRUB_A) t = t.replaceAll(p, "Broker 1");
        return t.replaceAll(DUP, "$1").trim();
    }

    /**
     * Puts the published text of a cell under key and, when words in it are bold, green or red in the workbook, the same
     * text split by format under key + "Runs" (see {@link RichText#runs}).
     */
    private static void putText(Map<String, Object> m, String key, List<String> row, int col) {
        String text = clean(at(row, col));
        m.put(key, text);
        RichText t = row instanceof Row ? ((Row) row).rich.get(col) : null;
        if (t == null || text == null) return;
        t = scrub(t.trim().replaceAll(ROW_REF, "").replaceAll(MY_VIEW, "own view"));
        if (!t.text().equals(text)) {   // never publish anything but the cleaned text
            logger.warn("Formatting of a '{}' cell left out: its text does not match", key);
            return;
        }
        List<Map<String, String>> runs = t.runs();
        if (runs != null) m.put(key + "Runs", runs);
    }

    private synchronized void ensureLoaded() {
        File f = new File(FILE);
        if (!f.exists()) { byTicker = Collections.emptyMap(); return; }
        long stamp = f.lastModified();
        if (stamp == loadedStamp) return;
        long t0 = System.currentTimeMillis();
        try {
            Map<String, List<List<String>>> sheets = readSheets(f, new HashSet<>(Arrays.asList("ConsolidatedView", BROKERS[0][0], BROKERS[1][0], "Economy", "Sector", "Tracker")));
            byTicker = build(sheets);
            economy = buildEconomy(sheets.getOrDefault("Economy", Collections.emptyList()));
            sectors = buildSectors(sheets.getOrDefault("Sector", Collections.emptyList()));
            brokerTargets = buildBrokerTargets(sheets.getOrDefault("Tracker", Collections.emptyList()));
            loadedStamp = stamp;
            logger.debug("Loaded broker views for {} stocks in {} ms", byTicker.size(), System.currentTimeMillis() - t0);
        } catch (Exception e) {
            logger.error("Could not read {}", FILE, e);
        }
    }

    /** Tracker: Ticker, ..., "Ambit Reco", "AMBIT TP", ..., "MOSL Reco", "MOSL TP", ..., "Latest Date"; "AXIS Reco/TP" and "PL Reco/TP" are picked up when those columns are added. */
    private static Map<String, Map<String, Object>> buildBrokerTargets(List<List<String>> rows) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        if (rows.isEmpty()) return out;
        List<String> hdr = rows.get(0);
        String[][] keys = {{"AMBIT", "1"}, {"MOSL", "2"}, {"AXIS", "3"}, {"PL", "4"}};
        int cT = -1, cDate = -1;
        Map<String, int[]> cols = new LinkedHashMap<>();   // label -> {reco column, target column}
        for (String[] k : keys) cols.put(k[1], new int[]{-1, -1});
        for (int c = 0; c < hdr.size(); c++) {
            String h = hdr.get(c) == null ? "" : hdr.get(c).trim().toUpperCase(Locale.ROOT);
            if (h.equals("TICKER")) cT = c;
            if (h.equals("LATEST DATE")) cDate = c;
            for (String[] k : keys) {
                if (!h.startsWith(k[0] + " ")) continue;
                if (h.endsWith(" RECO")) cols.get(k[1])[0] = c;
                if (h.endsWith(" TP")) cols.get(k[1])[1] = c;
            }
        }
        if (cT < 0) return out;
        for (List<String> row : rows.subList(1, rows.size())) {
            String t = at(row, cT);
            if (t == null || !t.matches("[A-Za-z0-9&_-]+")) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, int[]> e : cols.entrySet()) {
                String reco = at(row, e.getValue()[0]);
                Double tp = positive(at(row, e.getValue()[1]));
                if (blank(reco) && tp == null) continue;
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("reco", blank(reco) ? null : reco);
                v.put("tp", tp);
                m.put(e.getKey(), v);
            }
            if (m.isEmpty()) continue;
            m.put("date", at(row, cDate));
            out.put(t.toUpperCase(Locale.ROOT), m);
        }
        return out;
    }

    /** "₹ 2,547" or "2547" -> 2547.0; blank, "-" or 0 (not filled in) -> null. */
    private static Double positive(String s) {
        if (s == null) return null;
        String d = s.replaceAll("[^0-9.]", "");
        if (d.isEmpty() || d.equals(".")) return null;
        try {
            double v = Double.parseDouble(d);
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<String, Map<String, Object>> build(Map<String, List<List<String>>> sheets) {
        Map<String, Map<String, Object>> out = new HashMap<>();

        // ConsolidatedView: Industry, Sub-Industry, Stock, Ticker, ..., "<BROKER> Consolidated View"
        List<List<String>> cv = sheets.getOrDefault("ConsolidatedView", Collections.emptyList());
        if (!cv.isEmpty()) {
            List<String> hdr = cv.get(0);
            int tickerCol = hdr.indexOf("Ticker");
            for (List<String> row : cv.subList(1, cv.size())) {
                String t = at(row, tickerCol);
                if (t == null || t.isEmpty()) continue;
                Map<String, Object> m = entry(out, t);
                m.put("industry", at(row, 0));
                m.put("subIndustry", at(row, 1));
                for (String[] b : BROKERS) {
                    for (int c = 0; c < hdr.size(); c++) {
                        String h = hdr.get(c);
                        if (h != null && h.toUpperCase(Locale.ROOT).contains(b[1]) && h.toLowerCase(Locale.ROOT).contains("consolidated")) {
                            String view = at(row, c);
                            if (view != null && !view.isEmpty()) {
                                Map<String, Object> x = new LinkedHashMap<>();
                                x.put("broker", b[2]);
                                putText(x, "view", row, c);
                                list(m, "consolidated").add(x);
                            }
                        }
                    }
                }
            }
        }

        // broker email sheets: Ticker, Date, Name, Category / Theme, Critical Factors
        for (String[] b : BROKERS) {
            List<List<String>> rows = sheets.getOrDefault(b[0], Collections.emptyList());
            if (rows.isEmpty()) continue;
            List<String> hdr = rows.get(0);
            int cT = hdr.indexOf("Ticker"), cD = hdr.indexOf("Date"), cTheme = hdr.indexOf("Category / Theme"), cF = hdr.indexOf("Critical Factors");
            for (List<String> row : rows.subList(1, rows.size())) {
                String t = at(row, cT);
                if (t == null || t.isEmpty()) continue;
                String theme = at(row, cTheme), factors = at(row, cF);
                if ((theme == null || theme.isEmpty()) && (factors == null || factors.isEmpty())) continue;
                Map<String, String> note = new LinkedHashMap<>();
                note.put("broker", b[2]);
                note.put("date", at(row, cD));
                note.put("theme", scrub(theme));
                note.put("factors", scrub(factors));
                list(entry(out, t), "notes").add(note);
            }
        }
        // newest first
        for (Map<String, Object> m : out.values()) {
            @SuppressWarnings("unchecked")
            List<Map<String, String>> notes = (List<Map<String, String>>) (List<?>) list(m, "notes");
            notes.sort((a, c) -> String.valueOf(c.get("date")).compareTo(String.valueOf(a.get("date"))));
        }
        return out;
    }

    // ---------- Economy / Sector summary sheets ----------
    // Layout: column B holds section titles (upper case) and row labels, column A the rank (1, 2, ...) of a point,
    // columns C.. the values. Internal bookkeeping (source coverage, source rows, change log) is not published.

    /** text for publication: broker names anonymised, row pointers removed */
    static String clean(String s) {
        if (s == null) return null;
        String out = ROW_REF.matcher(s).replaceAll("");
        out = MY_VIEW.matcher(out).replaceAll("own view");
        return scrub(out);
    }
    private static boolean blank(String s) { return s == null || s.isEmpty(); }
    private static boolean isRank(String s) { return s != null && s.matches("\\d+(\\.0)?"); }
    private static int rank(String s) { return (int) Double.parseDouble(s); }
    private static boolean isTitle(List<String> row) {
        String b = at(row, 1);
        if (!blank(at(row, 0)) || blank(b) || !blank(at(row, 2))) return false;
        String head = b.split("\\s+[—–-]\\s+")[0];   // "MARKET IN A NUTSHELL — most critical first"
        return head.equals(head.toUpperCase(Locale.ROOT)) && head.matches(".*[A-Z].*");
    }
    private static String sectionOf(String title, String current) {
        String u = title.toUpperCase(Locale.ROOT);
        if (u.startsWith("BOTTOM LINE")) return "bottom";
        if (u.startsWith("MARKET IN A NUTSHELL")) return "nutshell";
        if (u.startsWith("CRITICAL POINTS")) return "points";
        if (u.startsWith("KEY INDICATORS")) return "dash";
        if (u.startsWith("SECTOR SCOREBOARD")) return "score";
        if (u.startsWith("SECTOR DETAIL")) return "detail";
        if (u.startsWith("CHANGE LOG") || u.startsWith("SOURCE COVERAGE") || u.contains("SUMMARY")) return "skip";
        return current;   // a group heading inside the current section
    }
    private static String titleCase(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : s.toLowerCase(Locale.ROOT).split(" ")) {
            if (b.length() > 0) b.append(' ');
            if (w.equals("&") || w.equals("and") || w.equals("of")) b.append(w);
            else if (!w.isEmpty()) b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }
    /** a detail line: label in column B, text in column C */
    private static Map<String, Object> pair(List<String> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", clean(at(row, 1)));
        putText(m, "text", row, 2);
        return m;
    }

    private Map<String, Object> buildEconomy(List<List<String>> rows) {
        Map<String, Object> out = new LinkedHashMap<>(), bottom = new LinkedHashMap<>();
        List<Map<String, Object>> nutshell = new ArrayList<>(), points = new ArrayList<>(), dash = new ArrayList<>();
        String section = null, group = null, asOf = null;
        Map<String, Object> cur = null;
        for (List<String> row : rows) {
            String a = at(row, 0), b = at(row, 1), c = at(row, 2);
            if (blank(b)) continue;
            if ("As of".equalsIgnoreCase(b)) { asOf = c; continue; }
            if (isTitle(row)) {
                String s = sectionOf(b, section);
                if (s != null && s.equals(section) && "dash".equals(s)) group = titleCase(b);
                section = s;
                continue;
            }
            if (section == null || "skip".equals(section) || "#".equals(a)) continue;
            switch (section) {
                case "bottom":
                    if ("View".equalsIgnoreCase(b)) putText(bottom, "bottomLine", row, 2);
                    break;
                case "nutshell":
                    if (isRank(a)) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("rank", rank(a)); m.put("headline", clean(b)); putText(m, "text", row, 2);
                        nutshell.add(m);
                    }
                    break;
                case "points":
                    if (isRank(a)) {
                        cur = new LinkedHashMap<>();
                        cur.put("rank", rank(a)); cur.put("theme", clean(b)); cur.put("point", clean(c));
                        cur.put("importance", at(row, 3)); cur.put("impact", at(row, 4));
                        cur.put("status", at(row, 5)); cur.put("updated", at(row, 6));
                        cur.put("details", new ArrayList<Map<String, Object>>());
                        points.add(cur);
                    } else if (cur != null && !blank(c) && !b.toLowerCase(Locale.ROOT).startsWith("source")) {
                        @SuppressWarnings("unchecked") List<Map<String, Object>> d = (List<Map<String, Object>>) cur.get("details");
                        d.add(pair(row));
                    }
                    break;
                case "dash":
                    if ("Indicator".equalsIgnoreCase(b)) break;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("group", group); m.put("indicator", clean(b)); putText(m, "latest", row, 2);
                    m.put("signal", at(row, 3)); m.put("asOf", at(row, 4));
                    dash.add(m);
                    break;
                default:
            }
        }
        out.put("asOf", asOf);
        out.put("bottomLine", null);
        out.putAll(bottom);
        out.put("nutshell", nutshell);
        out.put("points", points);
        out.put("indicators", dash);
        return out;
    }

    private Map<String, Object> buildSectors(List<List<String>> rows) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        Map<Integer, Map<String, Object>> byRank = new HashMap<>();
        Map<String, Map<String, Object>> byName = new HashMap<>();
        String section = null, group = null, asOf = null;
        Map<String, Object> cur = null;
        for (List<String> row : rows) {
            String a = at(row, 0), b = at(row, 1), c = at(row, 2);
            if (blank(b)) continue;
            if ("As of".equalsIgnoreCase(b)) { asOf = c; continue; }
            if (isTitle(row)) {
                String s = sectionOf(b, section);
                if (s != null && s.equals(section)) group = titleCase(b);
                section = s;
                continue;
            }
            if (section == null || "skip".equals(section) || "#".equals(a)) continue;
            if ("score".equals(section) && isRank(a)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("rank", rank(a)); m.put("group", group); m.put("sector", clean(b)); putText(m, "view", row, 2);
                putText(m, "brokerB", row, 3);   // MOSL column
                putText(m, "brokerA", row, 4);   // Ambit column
                m.put("trend", at(row, 5)); m.put("updated", at(row, 6));
                m.put("details", new ArrayList<Map<String, Object>>());
                list.add(m);
                byRank.put(rank(a), m);
                byName.put(sectorKey(clean(b)), m);
            } else if ("detail".equals(section)) {
                if (isRank(a)) cur = detailTarget(byRank, byName, rank(a), b);
                else if (cur != null && !blank(c) && !b.toLowerCase(Locale.ROOT).startsWith("source")) {
                    @SuppressWarnings("unchecked") List<Map<String, Object>> d = (List<Map<String, Object>>) cur.get("details");
                    d.add(pair(row));
                }
            }
        }
        out.put("asOf", asOf);
        out.put("sectors", list);
        return out;
    }

    /** sector name for matching: case, spacing and punctuation ignored */
    private static String sectorKey(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
    }

    /**
     * The scoreboard entry a SECTOR DETAIL block belongs to: the one with the same rank when its sector name matches
     * (or the detail row has no name), otherwise the one with the same sector name, so a renumbered scoreboard or detail
     * block still lands on the right sector. A block that matches neither is logged and skipped.
     */
    private static Map<String, Object> detailTarget(Map<Integer, Map<String, Object>> byRank,
                                                    Map<String, Map<String, Object>> byName, int rank, String sector) {
        String key = sectorKey(clean(sector));
        Map<String, Object> m = byRank.get(rank);
        if (m != null && (key.isEmpty() || key.equals(sectorKey((String) m.get("sector"))))) return m;
        Map<String, Object> n = key.isEmpty() ? null : byName.get(key);
        if (n != null) {
            logger.warn("Sector sheet: detail block #{} '{}' matched by name to scoreboard #{}", rank, sector, n.get("rank"));
            return n;
        }
        if (m != null) {
            logger.warn("Sector sheet: detail block #{} '{}' has no scoreboard sector of that name; attached to #{} '{}' by rank",
                    rank, sector, rank, m.get("sector"));
            return m;
        }
        logger.warn("Sector sheet: detail block #{} '{}' matches no scoreboard sector; skipped", rank, sector);
        return null;
    }

    private static Map<String, Object> entry(Map<String, Map<String, Object>> out, String ticker) {
        return out.computeIfAbsent(ticker.trim().toUpperCase(Locale.ROOT), k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ticker", scrub(k));   // some rows are topics, not tickers (e.g. a broker's conference)
            m.put("consolidated", new ArrayList<>());
            m.put("notes", new ArrayList<>());
            return m;
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Map<String, Object> m, String key) { return (List<Object>) m.get(key); }

    private static String at(List<String> row, int i) {
        if (i < 0 || i >= row.size()) return null;
        String s = row.get(i);
        return s == null ? null : s.trim();
    }

    // ---------- streaming reader ----------
    private static Map<String, List<List<String>>> readSheets(File f, Set<String> wanted) throws Exception {
        Map<String, List<List<String>>> result = new HashMap<>();
        try (OPCPackage pkg = OPCPackage.open(f, PackageAccess.READ)) {
            XSSFReader reader = new XSSFReader(pkg);
            ReadOnlySharedStringsTable sst = new ReadOnlySharedStringsTable(pkg);
            List<RichText> richStrings = readRichStrings(pkg);
            StylesTable styles = reader.getStylesTable();
            DataFormatter fmt = new IsoDateFormatter();
            XSSFReader.SheetIterator it = (XSSFReader.SheetIterator) reader.getSheetsData();
            while (it.hasNext()) {
                try (InputStream in = it.next()) {
                    String name = it.getSheetName();
                    if (!wanted.contains(name)) continue;
                    List<List<String>> rows = new ArrayList<>();
                    SAXParserFactory spf = SAXParserFactory.newInstance();
                    spf.setNamespaceAware(true);   // POI's sheet handler matches on namespace-qualified element names
                    XMLReader xml = spf.newSAXParser().getXMLReader();
                    Collector collector = new Collector(rows);
                    xml.setContentHandler(new FormatTracker(
                            new XSSFSheetXMLHandler(styles, null, sst, collector, fmt, false), collector, richStrings));
                    xml.parse(new InputSource(in));
                    result.put(name, rows);
                }
            }
        }
        return result;
    }

    /** Formats date cells as yyyy-MM-dd so notes sort and parse reliably. */
    private static class IsoDateFormatter extends DataFormatter {
        @Override
        public String formatRawCellContents(double value, int formatIndex, String formatString) {
            // only full dates; month-year cells ("Nov-26") keep their display text
            if (DateUtil.isADateFormat(formatIndex, formatString) && DateUtil.isValidExcelDate(value)
                    && formatString != null && formatString.toLowerCase(Locale.ROOT).contains("d")) {
                return new SimpleDateFormat("yyyy-MM-dd").format(DateUtil.getJavaDate(value));
            }
            return super.formatRawCellContents(value, formatIndex, formatString);
        }
    }

    /** A row's cell texts, plus the formatted text of the cells with bold, green or red words. */
    private static class Row extends ArrayList<String> {
        final transient Map<Integer, RichText> rich = new HashMap<>();
    }

    /** Follows the font of the rich text run being read: bold and colour from r/rPr. */
    private static class RunReader extends DefaultHandler {
        byte style;
        private boolean inProps;

        void start(String name, Attributes a) {
            if (name.equals("r") || name.equals("si") || name.equals("c")) style = 0;
            else if (name.equals("rPr")) inProps = true;
            else if (inProps && name.equals("b")) {
                String v = a.getValue("val");
                if (!"0".equals(v) && !"false".equals(v)) style |= RichText.BOLD;
            } else if (inProps && name.equals("color")) style |= RichText.colour(a.getValue("rgb"));
        }
        void end(String name) { if (name.equals("rPr")) inProps = false; }
    }

    /** Formatted text by shared string index; null for strings without bold, green or red words. */
    private static List<RichText> readRichStrings(OPCPackage pkg) throws Exception {
        List<RichText> out = new ArrayList<>();
        for (PackagePart part : pkg.getPartsByContentType(XSSFRelation.SHARED_STRINGS.getContentType())) {
            SAXParserFactory spf = SAXParserFactory.newInstance();
            spf.setNamespaceAware(true);
            try (InputStream in = part.getInputStream()) {
                spf.newSAXParser().parse(in, new RunReader() {
                    private final StringBuilder text = new StringBuilder();
                    private final ByteArrayOutputStream styles = new ByteArrayOutputStream();
                    private boolean inText, phonetic, formatted;

                    @Override public void startElement(String uri, String name, String q, Attributes a) {
                        start(name, a);
                        if (name.equals("si")) { text.setLength(0); styles.reset(); formatted = false; }
                        else if (name.equals("rPh")) phonetic = true;
                        else if (name.equals("t")) inText = !phonetic;
                    }
                    @Override public void characters(char[] ch, int from, int n) {
                        if (!inText) return;
                        text.append(ch, from, n);
                        for (int i = 0; i < n; i++) styles.write(style);
                        formatted |= style != 0;
                    }
                    @Override public void endElement(String uri, String name, String q) {
                        end(name);
                        if (name.equals("t")) inText = false;
                        else if (name.equals("rPh")) phonetic = false;
                        else if (name.equals("si")) out.add(formatted ? new RichText(text.toString(), styles.toByteArray()) : null);
                    }
                });
            }
        }
        return out;
    }

    /** Passes the sheet XML on to POI's handler, which reports text only, and tells the collector the format of each text. */
    private static class FormatTracker extends RunReader {
        private final ContentHandler poi;
        private final Collector collector;
        private final List<RichText> richStrings;
        private final StringBuilder index = new StringBuilder();
        private boolean shared, inValue;

        FormatTracker(ContentHandler poi, Collector collector, List<RichText> richStrings) {
            this.poi = poi;
            this.collector = collector;
            this.richStrings = richStrings;
        }
        @Override public void startElement(String uri, String name, String q, Attributes a) throws SAXException {
            start(name, a);
            if (name.equals("c")) shared = "s".equals(a.getValue("t"));
            else if (name.equals("v")) { inValue = true; index.setLength(0); }
            poi.startElement(uri, name, q, a);
        }
        @Override public void characters(char[] ch, int from, int n) throws SAXException {
            if (inValue) index.append(ch, from, n);
            poi.characters(ch, from, n);
        }
        @Override public void endElement(String uri, String name, String q) throws SAXException {
            end(name);
            collector.sharedText = null;
            if (name.equals("v")) {
                inValue = false;
                if (shared) {
                    int i = Integer.parseInt(index.toString().trim());
                    if (i < richStrings.size()) collector.sharedText = richStrings.get(i);
                }
            }
            collector.inlineStyle = style;
            poi.endElement(uri, name, q);
        }
    }

    private static class Collector implements XSSFSheetXMLHandler.SheetContentsHandler {
        private final List<List<String>> rows;
        private Row cur;
        RichText sharedText;   // both set by FormatTracker just before cell() is called
        byte inlineStyle;

        Collector(List<List<String>> rows) { this.rows = rows; }

        @Override public void startRow(int rowNum) {
            while (rows.size() < rowNum) rows.add(new ArrayList<>());   // keep row positions
            cur = new Row();
        }
        @Override public void endRow(int rowNum) { rows.add(cur); }
        @Override public void cell(String ref, String value, XSSFComment comment) {
            int col = new CellReference(ref).getCol();
            if (value != null && col == cur.size() - 1) {   // POI reports inline rich text run by run: join the runs of one cell
                String had = cur.get(col) == null ? "" : cur.get(col);
                RichText before = cur.rich.get(col);
                if (before == null) before = RichText.of(had, (byte) 0);
                cur.rich.put(col, before.append(RichText.of(value, inlineStyle)));
                cur.set(col, had + value);
                return;
            }
            while (cur.size() < col) cur.add(null);
            cur.add(value);
            if (value == null) return;
            if (sharedText != null && sharedText.text().equals(value)) cur.rich.put(col, sharedText);
            else if (inlineStyle != 0) cur.rich.put(col, RichText.of(value, inlineStyle));
        }
        @Override public void headerFooter(String text, boolean isHeader, String tagName) { /* not used */ }
    }
}
