package com.timelineofwealth.service;

import org.apache.poi.ss.formula.FormulaParser;
import org.apache.poi.ss.formula.FormulaRenderer;
import org.apache.poi.ss.formula.FormulaType;
import org.apache.poi.ss.formula.ptg.AreaPtgBase;
import org.apache.poi.ss.formula.ptg.Ptg;
import org.apache.poi.ss.formula.ptg.RefPtgBase;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.*;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Carries everything the user added in last quarter's workbook into the newly downloaded Screener workbook
 * (same template sheets, fresh "Data Sheet"), without any row/column configuration:
 *
 *  - Rows are matched by block (title text in column B) and row label (column C, D or E); a row whose label
 *    was customised (e.g. segment names typed over "Segment1") is matched by its position inside the block.
 *  - A row renamed in the template is matched through the alias list (row_aliases.properties: standard name = old
 *    name | old name; capitals do not matter); the template's name is kept then
 *    and the old name goes to column AJ (outside the printed area).
 *  - Column AJ holds the company's own name of a row (column C / D: the generic name, the same for all peers) and
 *    column AN a note on its scope. They are carried like any typed text; column widths are never changed.
 *  - Rows with typed numbers that find no place in the new workbook, or land by position on a history row with
 *    another real name, are listed in {@link #warnings}: nothing is dropped silently.
 *  - Inside a block, columns under a period header (a row with FY26 / FY27Q2 labels) are matched by label,
 *    so a new quarter or a new financial year shifts the data automatically; other columns map one-to-one.
 *  - Typed values (numbers, text, dates) are copied with their formatting, so manual inputs (segments, other
 *    information, bank data, model assumptions, forecasts) survive. For reported periods a template formula
 *    wins over a typed/pasted value (the history must follow the Data Sheet), except Share Price and Result
 *    Date rows, and annual cash flow / balance sheet figures typed from the annual report ({@link #annualReportYears}).
 *  - Typed values of Share Price, Market Cap, EPS (Diluted) and Result Date are kept for reported periods too.
 *  - Where the new cell is empty, an old formula is copied as a formula, moved like an Excel copy (relative
 *    references follow the shifted columns), e.g. the user's formulas on the Other Information pages. Formulas
 *    that read the Data Sheet directly go in as values, which fills the history columns Screener no longer
 *    provides (the 11th/12th quarter or year); so do formulas that would now read left of the first period (the
 *    change against a quarter that has dropped out). Formulas of the new workbook are kept.
 *  - Formatting of empty cells is copied too, so custom pages keep their look.
 *  - Cost history: a typed cost item is not carried into a column where the template already takes the costs from the
 *    Data Sheet (the template leaves the other items blank there; a typed breakdown would count on top of Screener's
 *    total, as TCS's employee costs did: EBITDA margin -46 %).
 *  - A kept typed EPS that is 0 or more than 25 % off profit / shares of the new workbook (an EPS on the share basis
 *    before a bonus / split, which the website ignores anyway) gives way to the template formula again.
 *  - Bonus / split between the two downloads (Screener's adjusted shares of a common year changed): typed history
 *    carried from the old workbook goes on the new basis - Share Price and EPS / TTM EPS divided by the factor,
 *    Wt. Avg. Shares multiplied - so price x shares stays the market cap of that day.
 */
public class ExcelCarryOver {

    /** sheets never carried over: Screener's own sheets and sheets no longer used */
    public static final Set<String> SKIP_SHEETS = new HashSet<>(Arrays.asList("Data Sheet", "Customization", "Analysts&Consensus"));
    /** sheets removed from the new workbook */
    public static final Set<String> DROP_SHEETS = new HashSet<>(Collections.singletonList("Analysts&Consensus"));

    /**
     * Template errors corrected on 2026-12-26: old cells that must not bring the error back. The four quarter-number
     * rows held 2, 2, 4 instead of 2, 3, 4; the others are stray formulas, two units and misspelt headings.
     */
    private static final Map<String, Set<String>> CORRECTED = new HashMap<>();
    static {
        CORRECTED.put("HistoricalData", new HashSet<>(Arrays.asList("L89", "L131", "L220", "L360", "I544", "V568", "V570", "V571",
                "Y235", "Z235", "AA235", "AB235", "AC235", "AD235", "AE235", "AF235", "AG235", "AH235", "Y271", "Y359")));
        CORRECTED.put("Assumptions&Scenario", new HashSet<>(Arrays.asList("H94", "H112", "H147", "H159")));
        CORRECTED.put("ModelBFSI", new HashSet<>(Collections.singletonList("D163")));
    }
    /** quarterly growth rows of old workbooks that compared with the previous quarter; the template now uses the year before */
    private static final Pattern PREVIOUS_QUARTER = Pattern.compile("^IFERROR\\(([A-Z]+)(\\d+)/([A-Z]+)\\2-1, ?0\\)$");

    private static final Pattern PERIOD = Pattern.compile("^FY\\d{2}(Q[1-4])?$");
    /** rows whose typed (non-formula) values beat the template formula, annual and quarterly */
    private static final Set<String> KEEP_TYPED = new HashSet<>(Arrays.asList(
            "Share Price", "Result Date", "EPS (Diluted)", "Market Cap"));

    /** template names that are meant to be typed over */
    private static final Pattern PLACEHOLDER = Pattern.compile("^(Segment|Geography|Subsidiary) ?\\d+$");

    /** column AJ, outside the printed B:V: the company's own name of the row */
    private static final int OWN_NAME = 35;

    private final XSSFWorkbook oldWb, newWb;
    /** normalised old row name -> standard row name */
    private final Map<String, String> aliases;
    /** old rows matched by alias: the template's label stays */
    private final Set<Integer> renamed = new HashSet<>();
    /** typed data that needs a look after the merge */
    public final List<String> warnings = new ArrayList<>();
    private final FormulaEvaluator oldEv, newEv;
    /** first period column of the row being copied, in the old and the new sheet (-1: the row has no periods) */
    private int oldFirst = -1, newFirst = -1;
    private final Map<Short, XSSFCellStyle> styleCache = new HashMap<>();
    private final DataFormatter fmt = new DataFormatter();

    public int values, carried, formulas, styles;
    private final Map<Cell, CellValue> moved = new LinkedHashMap<>();
    /** new cells whose template formula was replaced by a typed old value, with that formula, and the old cell */
    private final Map<Cell, String> replaced = new LinkedHashMap<>();
    private final Map<Cell, Cell> replacedFrom = new HashMap<>();
    /** new cells that received a typed number from the old workbook */
    private final Set<Cell> typedFromOld = new HashSet<>();

    public ExcelCarryOver(XSSFWorkbook oldWb, XSSFWorkbook newWb) {
        this(oldWb, newWb, Collections.emptyMap());
    }

    /** aliases: see {@link #readAliases} */
    public ExcelCarryOver(XSSFWorkbook oldWb, XSSFWorkbook newWb, Map<String, String> aliases) {
        this.oldWb = oldWb;
        this.newWb = newWb;
        this.aliases = aliases;
        this.oldEv = oldWb.getCreationHelper().createFormulaEvaluator();
        this.newEv = newWb.getCreationHelper().createFormulaEvaluator();
    }

    /**
     * Alias list, one standard name per line: {@code BFSI = Financial services | BFS}; # starts a comment.
     * Returns normalised old name -> standard name; empty when the file does not exist.
     */
    public static Map<String, String> readAliases(java.io.File file) throws java.io.IOException {
        Map<String, String> out = new HashMap<>();
        if (!file.isFile()) return out;
        for (String line : java.nio.file.Files.readAllLines(file.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
            line = line.trim();
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq < 1) continue;
            String standard = line.substring(0, eq).trim();
            for (String old : line.substring(eq + 1).split("\\|")) {
                if (norm(old).isEmpty()) continue;
                String before = out.put(norm(old), standard);
                if (before != null && !before.equals(standard))
                    throw new java.io.IOException(file.getName() + ": '" + old.trim() + "' is listed under both '" + before + "' and '" + standard + "'");
            }
        }
        return out;
    }

    private static String norm(String s) { return s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT); }

    /** the row name used to compare renamed rows */
    private String canon(String label) { return norm(aliases.getOrDefault(norm(label), label)); }

    /** carries every sheet over and drops the unused ones; returns a one-line summary */
    public String run() {
        StringBuilder log = new StringBuilder();
        for (int i = 0; i < oldWb.getNumberOfSheets(); i++) {
            XSSFSheet os = oldWb.getSheetAt(i);
            if (SKIP_SHEETS.contains(os.getSheetName())) continue;
            XSSFSheet ns = newWb.getSheet(os.getSheetName());
            if (ns == null) { log.append(os.getSheetName()).append(": not in the new workbook; "); continue; }
            int v0 = values, c0 = carried, f0 = formulas;
            carrySheet(os, ns);
            log.append(os.getSheetName()).append(": ").append(values - v0).append(" values, ")
               .append(carried - c0).append(" carried, ").append(formulas - f0).append(" formulas; ");
        }
        int fixed = fixErrors();
        if (fixed > 0) log.append(fixed).append(" moved formulas gave errors, kept as values; ");
        String split = bonusSplit();
        if (split != null) log.append(split).append("; ");
        int eps = checkTypedEps();
        if (eps > 0) log.append(eps).append(" typed EPS off profit/shares, template formula restored; ");
        checkTally();
        for (String name : DROP_SHEETS) {
            int ix = newWb.getSheetIndex(name);
            if (ix >= 0) { newWb.removeSheetAt(ix); log.append("dropped ").append(name).append("; "); }
        }
        newWb.setForceFormulaRecalculation(true);
        return log.toString();
    }

    // ------------------------------------------------------------------ layout

    /** what we know about each row of a sheet */
    private static final class Layout {
        final Map<Integer, String> block = new HashMap<>();        // row -> block title
        final Map<Integer, Integer> offset = new HashMap<>();      // row -> rows below the block title
        final Map<Integer, String> label = new HashMap<>();        // row -> row label (may be empty)
        final Map<Integer, Integer> header = new HashMap<>();      // row -> its period header row (if any)
        final Map<Integer, Map<String, Integer>> periods = new HashMap<>();   // header row -> label -> column
        final Map<String, Integer> byKey = new HashMap<>();        // block|label#n -> row
        final Map<String, Integer> byOffset = new HashMap<>();     // block@offset -> row
        int last;
    }

    private Layout layout(Sheet s, FormulaEvaluator ev) {
        Layout l = new Layout();
        l.last = s.getLastRowNum();
        String block = "";
        int blockRow = 0, header = -1;
        Map<String, Integer> seen = new HashMap<>();
        for (int r = 0; r <= l.last; r++) {
            Row row = s.getRow(r);
            String b = text(row, 1, ev);
            if (!b.isEmpty()) {                       // a new block (company-name rows count too, harmless)
                block = b; blockRow = r; header = -1;
            }
            Map<String, Integer> p = periodsOf(row, ev);
            if (p.size() >= 3) { header = r; l.periods.put(r, p); }
            String lab = text(row, 2, ev);
            if (lab.isEmpty()) lab = text(row, 3, ev);
            if (lab.isEmpty()) lab = text(row, 4, ev);
            l.block.put(r, block);
            l.offset.put(r, r - blockRow);
            l.label.put(r, lab);
            if (header >= 0) l.header.put(r, header);
            String key = block + "|" + lab;
            int n = seen.merge(key, 1, Integer::sum);
            if (!lab.isEmpty()) l.byKey.putIfAbsent(key + "#" + n, r);
            l.byOffset.put(block + "@" + (r - blockRow), r);
        }
        return l;
    }

    /**
     * Period label -> column of a header row, keyed "section:label": section 0 is the first run of period
     * columns (history), 1 the run after the spacer columns (forecast). Matching on the key keeps history with
     * history and forecast with forecast: last quarter's forecast column FY27Q2 must not land in this quarter's
     * reported FY27Q2 column (its forecast formula would turn circular there).
     */
    private Map<String, Integer> periodsOf(Row row, FormulaEvaluator ev) {
        Map<String, Integer> p = new LinkedHashMap<>();
        if (row == null) return p;
        int section = 0, prev = -1;
        for (int c = 5; c < Math.min(row.getLastCellNum(), 60); c++) {
            String t = text(row, c, ev);
            if (!PERIOD.matcher(t).matches()) continue;
            if (prev >= 0 && c > prev + 1) section++;
            prev = c;
            p.putIfAbsent(section + ":" + t, c);
        }
        return p;
    }

    private static String label(String key) { return key.substring(key.indexOf(':') + 1); }

    /** old row -> new row: same block + label (n-th occurrence), else same position inside the same block */
    private Map<Integer, Integer> rowMap(Layout o, Layout n) {
        Map<Integer, Integer> map = new HashMap<>();
        Set<Integer> used = new HashSet<>();
        Map<String, Integer> seen = new HashMap<>();
        for (int r = 0; r <= o.last; r++) {
            String lab = o.label.get(r);
            String key = o.block.get(r) + "|" + lab;
            int k = seen.merge(key, 1, Integer::sum);
            if (lab.isEmpty()) continue;
            Integer t = n.byKey.get(key + "#" + k);
            if (t != null && used.add(t)) map.put(r, t);
        }
        // renamed rows: n-th row of the block with the same standard name
        renamed.clear();
        Map<String, Integer> byCanon = new HashMap<>();
        seen.clear();
        for (int r = 0; r <= n.last; r++) {
            if (n.label.get(r).isEmpty()) continue;
            String key = n.block.get(r) + "|" + canon(n.label.get(r));
            byCanon.put(key + "#" + seen.merge(key, 1, Integer::sum), r);
        }
        seen.clear();
        for (int r = 0; r <= o.last; r++) {
            if (o.label.get(r).isEmpty()) continue;
            String key = o.block.get(r) + "|" + canon(o.label.get(r));
            Integer t = byCanon.get(key + "#" + seen.merge(key, 1, Integer::sum));
            if (map.containsKey(r) || t == null || !aliases.containsKey(norm(o.label.get(r))) || !used.add(t)) continue;
            map.put(r, t);
            renamed.add(r);
        }
        for (int r = 0; r <= o.last; r++) {
            if (map.containsKey(r)) continue;
            Integer t = n.byOffset.get(o.block.get(r) + "@" + o.offset.get(r));
            if (t != null && !used.contains(t)) { map.put(r, t); used.add(t); }
        }
        return map;
    }

    // ------------------------------------------------------------------ copy

    /**
     * Rewrites shared formulas as ordinary per-cell formulas: overwriting the first cell of a shared group
     * would otherwise blank the formulas of every cell that shares it.
     */
    private static void unshareFormulas(XSSFSheet s) {
        for (Row r : s) for (Cell c : r) {
            if (c.getCellType() != Cell.CELL_TYPE_FORMULA || c.isPartOfArrayFormulaGroup()) continue;
            XSSFCell x = (XSSFCell) c;
            if (x.getCTCell().getF() == null || x.getCTCell().getF().getT() != org.openxmlformats.schemas
                    .spreadsheetml.x2006.main.STCellFormulaType.SHARED) continue;
            try { x.setCellFormula(x.getCellFormula()); } catch (Exception ignored) { }
        }
    }

    private void carrySheet(XSSFSheet os, XSSFSheet ns) {
        unshareFormulas(ns);
        Layout lo = layout(os, oldEv), ln = layout(ns, newEv);
        Map<Integer, Integer> rows = rowMap(lo, ln);
        checkRows(os, lo, ln, rows);
        Set<String> noCost = costGuard(ns, ln);
        Set<String> report = os.getSheetName().equals("HistoricalData") ? annualReportYears(os, ns, lo, ln, rows) : Collections.<String>emptySet();
        for (Map.Entry<Integer, Integer> e : rows.entrySet()) {
            Row or = os.getRow(e.getKey());
            if (or == null) continue;
            int nr = e.getValue();
            Row target = ns.getRow(nr);
            if (target == null) target = ns.createRow(nr);
            if (or.isFormatted() || or.getHeight() != os.getDefaultRowHeight()) target.setHeight(or.getHeight());

            Map<String, Integer> op = lo.header.containsKey(e.getKey()) ? lo.periods.get(lo.header.get(e.getKey())) : null;
            Map<String, Integer> np = ln.header.containsKey(nr) ? ln.periods.get(ln.header.get(nr)) : null;
            Map<Integer, String> colLabel = new HashMap<>();
            if (op != null) for (Map.Entry<String, Integer> p : op.entrySet()) colLabel.put(p.getValue(), p.getKey());

            oldFirst = op == null ? -1 : Collections.min(op.values());
            newFirst = np == null ? -1 : Collections.min(np.values());

            Set<String> corrected = CORRECTED.getOrDefault(os.getSheetName(), Collections.<String>emptySet());

            for (Cell oc : or) {
                int c = oc.getColumnIndex();
                int nc = c;
                if (corrected.contains(CellReference.convertNumToColString(c) + (e.getKey() + 1))) continue;
                if (previousQuarterGrowth(oc, colLabel.get(c))) continue;
                if (c >= 2 && c <= 4 && renamed.contains(e.getKey())) continue;   // keep the template's row name
                String period = colLabel.get(c);
                if (period != null) {                         // a period column: follow the label
                    Integer m = np == null ? null : np.get(period);
                    if (m == null) continue;                  // period dropped out of the window
                    nc = m;
                } else if (op != null && np != null && isBetweenPeriods(op, c)) {
                    continue;                                 // spacer column inside the period range
                }
                if (noCost.contains(nr + ":" + nc)) continue;   // cost item next to the Data Sheet costs
                Cell nc_ = target.getCell(nc);
                if (nc_ == null) nc_ = target.createCell(nc);
                // reported periods: the template's formulas (Data Sheet links and calculations) win over values
                // pasted in old workbooks; typed share prices / result dates are kept
                boolean templateWins = period != null && isActual(label(period))
                        && !(keepTyped(lo.label.get(e.getKey())) && !isZero(oc))
                        && !(oc.getCellType() == Cell.CELL_TYPE_NUMERIC && os.getSheetName().equals("HistoricalData")
                             && annualStatement(ln.block.get(nr))
                             && (!isZero(oc) || report.contains(ln.block.get(nr) + "|" + label(period))));
                copy(oc, nc_, templateWins);
            }
            if (os.getSheetName().equals("HistoricalData") && lo.label.get(e.getKey()) != null
                    && lo.label.get(e.getKey()).startsWith("Total Volume") && op != null && np != null && hasTyped(or, op.values()))
                for (Map.Entry<String, Integer> p : op.entrySet()) {      // a gap in the headcount or volume stays a gap, not revenue
                    Cell gap = or.getCell(p.getValue());
                    Cell fresh = np.get(p.getKey()) == null ? null : target.getCell(np.get(p.getKey()));
                    if ((gap == null || gap.getCellType() == Cell.CELL_TYPE_BLANK) && fresh != null && isActual(label(p.getKey()))
                            && fresh.getCellType() == Cell.CELL_TYPE_FORMULA && !fresh.isPartOfArrayFormulaGroup())
                        fresh.setCellType(Cell.CELL_TYPE_BLANK);
                }
            if (renamed.contains(e.getKey()) && (os.getSheetName().equals("HistoricalData") || os.getSheetName().equals("ModelBFSI"))) {                 // the old name is what the company calls it
                Cell own = target.getCell(OWN_NAME, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                if (own.getCellType() == Cell.CELL_TYPE_BLANK) own.setCellValue(lo.label.get(e.getKey()));
            }
        }
    }

    /**
     * Annual cash flow and balance sheet: the template maps these rows to the Data Sheet. For a stock followed closely
     * the user puts the annual report's figure over the mapping formula, so a typed number always stays. A typed 0
     * stays too when that year has annual report detail (a number in a row the template leaves blank), e.g. Other
     * Non-Current Liabilities 0 after its amounts went to their proper rows. Returns those years as "block|FY26".
     */
    private Set<String> annualReportYears(XSSFSheet os, XSSFSheet ns, Layout lo, Layout ln, Map<Integer, Integer> rows) {
        Set<String> years = new HashSet<>();
        for (Map.Entry<Integer, Integer> e : rows.entrySet()) {
            int r = e.getKey(), nr = e.getValue();
            Row or = os.getRow(r), row = ns.getRow(nr);
            if (or == null || !annualStatement(ln.block.get(nr)) || !lo.header.containsKey(r) || !ln.header.containsKey(nr)) continue;
            Map<String, Integer> np = ln.periods.get(ln.header.get(nr));
            for (Map.Entry<String, Integer> p : lo.periods.get(lo.header.get(r)).entrySet()) {
                Cell oc = or.getCell(p.getValue());
                if (oc == null || oc.getCellType() != Cell.CELL_TYPE_NUMERIC || isZero(oc) || np.get(p.getKey()) == null) continue;
                Cell nc = row == null ? null : row.getCell(np.get(p.getKey()));
                if (nc == null || nc.getCellType() != Cell.CELL_TYPE_FORMULA) years.add(ln.block.get(nr) + "|" + label(p.getKey()));
            }
        }
        return years;
    }

    private static boolean annualStatement(String block) {
        return block != null && (block.startsWith("Annual Cash Flow") || block.startsWith("Annual Balance Sheet"));
    }

    /** warns about years whose balance sheet does not tally after the merge (row "Check") */
    private void checkTally() {
        XSSFSheet s = newWb.getSheet("HistoricalData");
        if (s == null) return;
        newEv.clearAllCachedResultValues();
        Layout l = layout(s, newEv);
        for (Map.Entry<Integer, String> e : l.label.entrySet()) {
            boolean check = e.getValue().equals("Check"), total = e.getValue().equals("Total Assets");
            if (!(check || total) || !annualStatement(l.block.get(e.getKey())) || !l.header.containsKey(e.getKey())) continue;
            Map<String, Integer> periods = l.periods.get(l.header.get(e.getKey()));
            int newest = -1;
            for (Map.Entry<String, Integer> p : periods.entrySet())
                if (isActual(label(p.getKey()))) newest = Math.max(newest, p.getValue());
            Row screener = newWb.getSheet("Data Sheet").getRow(65);          // Screener's balance sheet total, newest year in K
            for (Map.Entry<String, Integer> p : periods.entrySet()) {
                Cell c = s.getRow(e.getKey()).getCell(p.getValue());
                CellValue v;
                try { v = c == null ? null : newEv.evaluate(c); } catch (Exception unsupported) { continue; }
                if (v == null || v.getCellType() != Cell.CELL_TYPE_NUMERIC) continue;
                if (total) {
                    int col = 10 - (newest - p.getValue());
                    Cell d = screener == null || col < 1 || col > 10 ? null : screener.getCell(col);
                    double t = d != null && d.getCellType() == Cell.CELL_TYPE_NUMERIC ? d.getNumericCellValue() : 0;
                    if (t > 0 && v.getNumberValue() / t > 8 && v.getNumberValue() / t < 12)
                        warnings.add("CHECK: HistoricalData balance sheet " + label(p.getKey())
                                + " is ten times Screener's total, typed in Rs. million instead of crore?");
                } else if (Math.abs(v.getNumberValue()) > 1)
                    warnings.add("CHECK: HistoricalData balance sheet " + label(p.getKey()) + " does not tally, difference "
                            + Math.round(v.getNumberValue()));
            }
        }
    }

    /** warns about rows with typed numbers that have no place in the new sheet, or sit on a row with another name */
    private void checkRows(XSSFSheet os, Layout lo, Layout ln, Map<Integer, Integer> rows) {
        for (int r = 0; r <= lo.last; r++) {
            Row row = os.getRow(r);
            if (row == null) continue;
            int typed = 0;
            for (Cell c : row)
                if (c.getColumnIndex() >= 5 && c.getCellType() == Cell.CELL_TYPE_NUMERIC && c.getNumericCellValue() != 0) typed++;
            if (typed == 0) continue;
            String was = os.getSheetName() + " row " + (r + 1) + " '" + lo.label.get(r) + "' (" + lo.block.get(r) + ", " + typed + " typed numbers)";
            Integer t = rows.get(r);
            if (t == null) { warnings.add("NOT CARRIED: " + was + " has no place in the new workbook"); continue; }
            if (!os.getSheetName().equals("HistoricalData") && !os.getSheetName().equals("ModelBFSI")) continue;   // cost names are typed over
            String a = lo.label.get(r), b = ln.label.get(t);
            if (a.isEmpty() || b.isEmpty() || canon(a).equals(canon(b)) || PLACEHOLDER.matcher(b).matches()
                    || (a.startsWith("Total Volume") && b.startsWith("Total Volume"))) continue;
            warnings.add("CHECK: " + was + " was put on row " + (t + 1) + ", named '" + b + "' in the template");
        }
    }

    /** Share Price, Market Cap, EPS, Result Date and Total Volume (units, headcount...: the template's
     *  formula there is only a placeholder = revenue) keep typed numbers */
    private static boolean keepTyped(String label) {
        return label != null && (KEEP_TYPED.contains(label) || label.startsWith("Total Volume"));
    }

    private static boolean hasTyped(Row row, Collection<Integer> columns) {
        for (int c : columns) {
            Cell cell = row.getCell(c);
            if (cell != null && cell.getCellType() == Cell.CELL_TYPE_NUMERIC && !isZero(cell)) return true;
        }
        return false;
    }

    /** a typed 0 is a placeholder, not data: the template formula is kept */
    private static boolean isZero(Cell c) {
        return c.getCellType() == Cell.CELL_TYPE_NUMERIC && c.getNumericCellValue() == 0;
    }

    private static boolean isBetweenPeriods(Map<String, Integer> p, int c) {
        int lo = Integer.MAX_VALUE, hi = -1;
        for (int v : p.values()) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        return c > lo && c < hi;
    }

    /** FY27 ends 31 Mar 2027, FY27Q2 ends 30 Sep 2026; true when that date has passed */
    private static boolean isActual(String period) {
        java.util.regex.Matcher m = Pattern.compile("^FY(\\d{2})(?:Q([1-4]))?$").matcher(period);
        if (!m.matches()) return false;
        int fy = 2000 + Integer.parseInt(m.group(1));
        Calendar cal = Calendar.getInstance();
        cal.clear();
        if (m.group(2) == null) cal.set(fy, Calendar.MARCH, 31);
        else {
            int q = Integer.parseInt(m.group(2));
            int[] month = {0, Calendar.JUNE, Calendar.SEPTEMBER, Calendar.DECEMBER, Calendar.MARCH};
            int[] day = {0, 30, 30, 31, 31};
            cal.set(q == 4 ? fy : fy - 1, month[q], day[q]);
        }
        return !cal.getTime().after(new Date());
    }

    private void copy(Cell oc, Cell nc, boolean templateWins) {
        int ot = oc.getCellType();
        boolean newHasFormula = nc.getCellType() == Cell.CELL_TYPE_FORMULA;
        if (templateWins && newHasFormula) return;
        boolean newEmpty = nc.getCellType() == Cell.CELL_TYPE_BLANK
                || (nc.getCellType() == Cell.CELL_TYPE_STRING && nc.getStringCellValue().isEmpty());
        boolean wrote = false;

        if (ot == Cell.CELL_TYPE_NUMERIC || ot == Cell.CELL_TYPE_STRING || ot == Cell.CELL_TYPE_BOOLEAN) {
            if (newHasFormula) {
                String template;
                try {
                    template = nc.getCellFormula();
                    nc.setCellType(Cell.CELL_TYPE_BLANK);
                } catch (IllegalStateException arrayPart) { return; }
                replaced.put(nc, template);
                replacedFrom.put(nc, oc);
            }
            switch (ot) {
                case Cell.CELL_TYPE_NUMERIC: nc.setCellValue(oc.getNumericCellValue()); typedFromOld.add(nc); break;
                case Cell.CELL_TYPE_STRING:  nc.setCellValue(oc.getRichStringCellValue().getString()); break;
                default:                     nc.setCellValue(oc.getBooleanCellValue());
            }
            values++;
            wrote = true;
        } else if (ot == Cell.CELL_TYPE_FORMULA && newEmpty && !newHasFormula) {
            // the user's own formula (e.g. on the Other Information pages): copy it, moved like an Excel copy so
            // relative references follow the shifted columns. Formulas reading the Data Sheet directly (and
            // array formulas) are carried as values: the Data Sheet's columns move on their own each quarter.
            String f = shiftedFormula(oc, nc.getRowIndex() - oc.getRowIndex(), nc.getColumnIndex() - oc.getColumnIndex());
            if (f != null) {
                try {
                    nc.setCellFormula(f);
                    formulas++;
                    moved.put(nc, evaluate(oc));              // checked for errors once everything is copied
                    nc.setCellStyle(style((XSSFCellStyle) oc.getCellStyle()));
                    styles++;
                    return;
                } catch (Exception bad) { nc.setCellType(Cell.CELL_TYPE_BLANK); }
            }
            CellValue v = evaluate(oc);
            if (v != null) {
                if (v.getCellType() == Cell.CELL_TYPE_NUMERIC) { nc.setCellValue(v.getNumberValue()); typedFromOld.add(nc); carried++; wrote = true; }
                else if (v.getCellType() == Cell.CELL_TYPE_STRING && !v.getStringValue().isEmpty()) { nc.setCellValue(v.getStringValue()); carried++; wrote = true; }
            }
        }
        // formatting: always for written cells, and for empty styled cells (custom pages keep their look)
        if (wrote || (ot == Cell.CELL_TYPE_BLANK && oc.getCellStyle().getIndex() != 0 && !newHasFormula)) {
            nc.setCellStyle(style((XSSFCellStyle) oc.getCellStyle()));
            styles++;
        }
    }

    /**
     * A moved formula that now gives an error (#DIV/0!, #REF!..., e.g. a TTM ratio moved next to an empty
     * column) is replaced by the old cell's value, or left empty. Unsupported functions count as fine.
     */
    private int fixErrors() {
        newEv.clearAllCachedResultValues();
        int n = 0;
        for (Map.Entry<Cell, CellValue> e : moved.entrySet()) {
            Cell c = e.getKey();
            CellValue v;
            try { v = newEv.evaluate(c); } catch (Exception ex) { continue; }
            if (v == null || v.getCellType() != Cell.CELL_TYPE_ERROR) continue;
            CellValue old = e.getValue();
            c.setCellType(Cell.CELL_TYPE_BLANK);
            if (old != null && old.getCellType() == Cell.CELL_TYPE_NUMERIC) c.setCellValue(old.getNumberValue());
            formulas--;
            n++;
        }
        return n;
    }

    /** true for a growth formula of a quarter that reads the column just before it */
    private static boolean previousQuarterGrowth(Cell c, String period) {
        if (period == null || !label(period).contains("Q") || c.getCellType() != Cell.CELL_TYPE_FORMULA) return false;
        java.util.regex.Matcher m = PREVIOUS_QUARTER.matcher(c.getCellFormula());
        return m.matches() && CellReference.convertColStringToIndex(m.group(1)) - CellReference.convertColStringToIndex(m.group(3)) == 1;
    }

    /** true when a reference to a period column would land left of the new sheet's first period */
    private boolean leavesPeriods(int col, int dCol) {
        return dCol < 0 && oldFirst >= 0 && newFirst >= 0 && col >= oldFirst && col + dCol < newFirst;
    }

    /** the old cell's formula moved by (dRow, dCol) like an Excel copy/paste; null when it must go in as a value */
    private String shiftedFormula(Cell oc, int dRow, int dCol) {
        try {
            if (oc.isPartOfArrayFormulaGroup()) return null;
            String f = oc.getCellFormula();
            if (f.contains("Data Sheet") || f.contains("Analysts&Consensus") || f.contains("[")) return null;
            int sheetIx = oldWb.getSheetIndex(oc.getSheet());
            Ptg[] ptgs = FormulaParser.parse(f, XSSFEvaluationWorkbook.create(oldWb), FormulaType.CELL, sheetIx);
            for (Ptg p : ptgs) {
                if (p instanceof RefPtgBase) {
                    RefPtgBase r = (RefPtgBase) p;
                    if (r.isRowRelative()) r.setRow(r.getRow() + dRow);
                    if (r.isColRelative()) {
                        if (leavesPeriods(r.getColumn(), dCol)) return null;
                        r.setColumn(r.getColumn() + dCol);
                    }
                    if (r.getRow() < 0 || r.getColumn() < 0) return null;
                } else if (p instanceof AreaPtgBase) {
                    AreaPtgBase a = (AreaPtgBase) p;
                    if (a.isFirstRowRelative()) a.setFirstRow(a.getFirstRow() + dRow);
                    if (a.isLastRowRelative()) a.setLastRow(a.getLastRow() + dRow);
                    if (a.isFirstColRelative()) {
                        if (leavesPeriods(a.getFirstColumn(), dCol)) return null;
                        a.setFirstColumn(a.getFirstColumn() + dCol);
                    }
                    if (a.isLastColRelative()) a.setLastColumn(a.getLastColumn() + dCol);
                    if (a.getFirstRow() < 0 || a.getFirstColumn() < 0) return null;
                }
            }
            return FormulaRenderer.toFormulaString(XSSFEvaluationWorkbook.create(newWb), ptgs);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ guards

    /**
     * "row:col" of the cost-item cells (label in column D is a formula pointing at the item name) that the template
     * leaves blank in a column where another cost item of the same block reads the Data Sheet.
     */
    private Set<String> costGuard(XSSFSheet ns, Layout ln) {
        Set<String> out = new HashSet<>();
        if (!ns.getSheetName().equals("HistoricalData")) return out;
        Map<String, List<Integer>> items = new LinkedHashMap<>();
        Set<String> ended = new HashSet<>();
        for (int r = 0; r <= ln.last; r++) {
            String b = ln.block.get(r);
            if (b == null || !(b.startsWith("Annual Cost History") || b.startsWith("Quarterly Cost Hi"))) continue;
            if (ended.contains(b)) continue;
            if (text(ns.getRow(r), 2, newEv).equals("Total Cost")) { ended.add(b); continue; }
            Row row = ns.getRow(r);
            Cell d = row == null ? null : row.getCell(3);
            if (d != null && d.getCellType() == Cell.CELL_TYPE_FORMULA) items.computeIfAbsent(b, k -> new ArrayList<>()).add(r);
        }
        for (List<Integer> rows : items.values()) {
            Set<Integer> dsCols = new HashSet<>();
            for (int r : rows)
                for (Cell c : ns.getRow(r))
                    if (c.getColumnIndex() >= 5 && c.getCellType() == Cell.CELL_TYPE_FORMULA && c.getCellFormula().contains("Data Sheet"))
                        dsCols.add(c.getColumnIndex());
            for (int r : rows)
                for (int c : dsCols) {
                    Cell x = ns.getRow(r).getCell(c);
                    if (x == null || x.getCellType() == Cell.CELL_TYPE_BLANK) out.add(r + ":" + c);
                }
        }
        return out;
    }

    /**
     * Bonus / split between the two downloads: Screener's adjusted shares of a common year moved by the same factor.
     * Typed history carried from the old workbook goes on the new basis (prices and EPS / factor, shares x factor).
     */
    private String bonusSplit() {
        Map<String, Double> o = dsRow(oldWb, "PROFIT & LOSS", "Adjusted Equity Shares in Cr", oldEv),
                n = dsRow(newWb, "PROFIT & LOSS", "Adjusted Equity Shares in Cr", newEv);
        List<Double> ratios = new ArrayList<>();
        for (Map.Entry<String, Double> e : n.entrySet()) {
            Double ov = o.get(e.getKey());
            if (ov != null && ov > 0 && e.getValue() != null && e.getValue() > 0) ratios.add(e.getValue() / ov);
        }
        if (ratios.isEmpty()) return null;
        Collections.sort(ratios);
        double f = ratios.get(ratios.size() / 2);
        if (Math.abs(f - 1) <= 0.01 || f < 0.04 || f > 25) return null;
        int k = 0;
        for (Cell c : typedFromOld) {
            if (c.getCellType() != Cell.CELL_TYPE_NUMERIC) continue;
            String s = c.getSheet().getSheetName();
            if (!s.equals("HistoricalData") && !s.equals("ModelBFSI")) continue;
            String lab = rowLabel(c.getRow());
            double v = c.getNumericCellValue();
            if (lab.equals("Share Price") || lab.equals("EPS (Diluted)") || lab.equals("TTM EPS")) c.setCellValue(v / f);
            else if (lab.equals("Wt. Avg. Shares")) c.setCellValue(v * f);
            else continue;
            k++;
        }
        return String.format("bonus/split factor %.4f: %d typed prices / EPS / shares put on the new share basis", f, k);
    }

    /**
     * A kept typed EPS gets the template formula back when it is 0, more than 25 % off profit / shares of its column,
     * or only a pasted copy of the old workbook's own profit / shares (old carry-overs pasted formula results).
     */
    private int checkTypedEps() {
        FormulaEvaluator ev = newWb.getCreationHelper().createFormulaEvaluator();
        int n = 0;
        for (Map.Entry<Cell, String> e : replaced.entrySet()) {
            Cell c = e.getKey();
            if (c.getCellType() != Cell.CELL_TYPE_NUMERIC || !rowLabel(c.getRow()).equals("EPS (Diluted)")) continue;
            Sheet s = c.getSheet();
            Integer pr = rowAbove(s, c.getRowIndex(), "Total comprehensive income", "Consolidated Profit"), sr = rowAbove(s, c.getRowIndex(), "Wt. Avg. Shares");
            if (pr == null || sr == null) continue;
            Double p = numberOf(s.getRow(pr).getCell(c.getColumnIndex()), ev), sh = numberOf(s.getRow(sr).getCell(c.getColumnIndex()), ev);
            if (p == null || sh == null || sh == 0) continue;
            double typed = c.getNumericCellValue(), calc = p / sh;
            boolean pasted = false;
            Cell oc = replacedFrom.get(c);
            if (oc != null) {
                Sheet os = oc.getSheet();
                Integer opr = rowAboveOld(os, oc.getRowIndex(), "Total comprehensive income", "Consolidated Profit"), osr = rowAboveOld(os, oc.getRowIndex(), "Wt. Avg. Shares");
                Double op = opr == null ? null : numberOf(os.getRow(opr).getCell(oc.getColumnIndex()), oldEv);
                Double osh = osr == null ? null : numberOf(os.getRow(osr).getCell(oc.getColumnIndex()), oldEv);
                pasted = op != null && osh != null && osh != 0 && Math.abs(typed - op / osh) <= 0.005 * Math.max(1e-9, Math.abs(typed));
            }
            if (!pasted && typed != 0 && Math.abs(typed - calc) <= 0.25 * Math.abs(calc)) continue;
            c.setCellType(Cell.CELL_TYPE_BLANK);
            c.setCellFormula(e.getValue());
            n++;
        }
        return n;
    }

    /**
     * null when the new download is the same company and the same consolidated / standalone view as the old workbook
     * (Sales of the common quarters and years within 2 % for at least 70 % of them) and not older than it, else why not.
     */
    public static String sameCompany(XSSFWorkbook oldWb, XSSFWorkbook newWb) {
        FormulaEvaluator oe = oldWb.getCreationHelper().createFormulaEvaluator(), ne = newWb.getCreationHelper().createFormulaEvaluator();
        Map<String, Double> oq = dsRow(oldWb, "Quarters", "Sales", oe), nq = dsRow(newWb, "Quarters", "Sales", ne);
        Map<String, Double> oa = dsRow(oldWb, "PROFIT & LOSS", "Sales", oe), na = dsRow(newWb, "PROFIT & LOSS", "Sales", ne);
        if (!oq.isEmpty() && !nq.isEmpty() && Collections.max(nq.keySet()).compareTo(Collections.max(oq.keySet())) < 0)
            return "the download ends " + Collections.max(nq.keySet()) + ", before the old workbook (" + Collections.max(oq.keySet()) + ")";
        int ok = 0, n = 0;
        for (Map<String, Double>[] p : new Map[][]{{oq, nq}, {oa, na}})
            for (Map.Entry<String, Double> e : p[1].entrySet()) {
                Double a = e.getValue(), b = p[0].get(e.getKey());
                if (a == null || b == null || a == 0 || b == 0) continue;
                n++;
                if (Math.abs(a - b) <= 0.02 * Math.max(Math.abs(a), Math.abs(b))) ok++;
            }
        if (n >= 3 && ok < 0.7 * n)
            return "its Sales match the old workbook in only " + ok + " of " + n + " periods (different company or consolidated/standalone view)";
        return null;
    }

    /** Data Sheet: Report Date (yyyy-MM-dd) -> value of the first row labelled {@code label} after the section title */
    private static Map<String, Double> dsRow(XSSFWorkbook wb, String section, String label, FormulaEvaluator ev) {
        Map<String, Double> m = new LinkedHashMap<>();
        Sheet ds = wb.getSheet("Data Sheet");
        if (ds == null) return m;
        int sec = -1, dates = -1, vals = -1;
        for (int r = 0; r <= Math.min(ds.getLastRowNum(), 120); r++) {
            Row row = ds.getRow(r);
            Cell a = row == null ? null : row.getCell(0);
            String l = a != null && a.getCellType() == Cell.CELL_TYPE_STRING ? a.getStringCellValue().trim() : "";
            if (sec < 0) { if (l.equals(section)) sec = r; continue; }
            if (dates < 0 && l.equals("Report Date")) dates = r;
            if (vals < 0 && l.equals(label)) vals = r;
            if (dates >= 0 && vals >= 0) break;
        }
        if (dates < 0 || vals < 0) return m;
        java.text.SimpleDateFormat ymd = new java.text.SimpleDateFormat("yyyy-MM-dd");
        for (int c = 1; c <= 10; c++) {
            Cell d = ds.getRow(dates).getCell(c), v = ds.getRow(vals).getCell(c);
            if (d == null || d.getCellType() != Cell.CELL_TYPE_NUMERIC || !DateUtil.isCellDateFormatted(d)) continue;
            m.put(ymd.format(d.getDateCellValue()), numberOf(v, ev));
        }
        return m;
    }

    private String rowLabel(Row row) {
        String l = text(row, 2, newEv);
        if (l.isEmpty()) l = text(row, 3, newEv);
        if (l.isEmpty()) l = text(row, 4, newEv);
        return l;
    }

    /** the nearest row above (within 12 rows) labelled with one of the labels */
    private Integer rowAbove(Sheet s, int r, String... labels) {
        for (int k = r - 1; k >= Math.max(0, r - 12); k--) {
            String l = rowLabel(s.getRow(k));
            for (String x : labels) if (l.equals(x)) return k;
        }
        return null;
    }

    /** rowAbove in the old workbook (labels evaluated there) */
    private Integer rowAboveOld(Sheet s, int r, String... labels) {
        for (int k = r - 1; k >= Math.max(0, r - 12); k--) {
            Row row = s.getRow(k);
            String l = text(row, 2, oldEv);
            if (l.isEmpty()) l = text(row, 3, oldEv);
            for (String x : labels) if (l.equals(x)) return k;
        }
        return null;
    }

    private static Double numberOf(Cell c, FormulaEvaluator ev) {
        if (c == null) return null;
        try {
            if (c.getCellType() == Cell.CELL_TYPE_NUMERIC) return c.getNumericCellValue();
            if (c.getCellType() == Cell.CELL_TYPE_FORMULA) {
                CellValue v = ev.evaluate(c);
                return v != null && v.getCellType() == Cell.CELL_TYPE_NUMERIC ? v.getNumberValue() : null;
            }
        } catch (Exception e) {
            try { return c.getCachedFormulaResultType() == Cell.CELL_TYPE_NUMERIC ? c.getNumericCellValue() : null; }
            catch (Exception ignored) { return null; }
        }
        return null;
    }

    private CellValue evaluate(Cell c) {
        try {
            return oldEv.evaluate(c);
        } catch (Exception e) {                               // unsupported function: use the cached result
            try {
                switch (c.getCachedFormulaResultType()) {
                    case Cell.CELL_TYPE_NUMERIC: return new CellValue(c.getNumericCellValue());
                    case Cell.CELL_TYPE_STRING:  return new CellValue(c.getStringCellValue());
                    default: return null;
                }
            } catch (Exception ignored) { return null; }
        }
    }

    private XSSFCellStyle style(XSSFCellStyle s) {
        return styleCache.computeIfAbsent(s.getIndex(), k -> {
            XSSFCellStyle n = newWb.createCellStyle();
            n.cloneStyleFrom(s);
            return n;
        });
    }

    private String text(Row row, int col, FormulaEvaluator ev) {
        if (row == null) return "";
        Cell c = row.getCell(col);
        if (c == null) return "";
        try {
            if (c.getCellType() == Cell.CELL_TYPE_FORMULA) {
                CellValue v = ev.evaluate(c);
                return v != null && v.getCellType() == Cell.CELL_TYPE_STRING ? v.getStringValue().trim() : "";
            }
            return c.getCellType() == Cell.CELL_TYPE_STRING ? c.getStringCellValue().trim() : "";
        } catch (Exception e) {
            try { return c.getCachedFormulaResultType() == Cell.CELL_TYPE_STRING ? c.getStringCellValue().trim() : ""; }
            catch (Exception ignored) { return ""; }
        }
    }
}
