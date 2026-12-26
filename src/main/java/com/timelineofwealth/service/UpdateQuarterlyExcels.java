package com.timelineofwealth.service;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.beans.factory.annotation.Autowired;

public class UpdateQuarterlyExcels {

    private final String BASE_PATH = "C:\\MyDocuments\\03Business\\05ResearchAndAnalysis\\StockInvestments\\QuarterResultsScreenerExcels";

    /** custom document property set in a merged workbook */
    private static final String MERGED = "CarriedOverFrom";
    /** subfolder of the quarter folder with the downloads as they were before the merge */
    private static final String BACKUP = "Backup";

    public static void main(String[] args) throws IOException, EncryptedDocumentException {
        UpdateQuarterlyExcels updateQuarterlyExcels = new UpdateQuarterlyExcels();
        Properties prop = new Properties();
        FileInputStream input = new FileInputStream(ConfigFiles.updateQuarterlyExcels());
        prop.load(input);
        input.close();

        String filesToBeUpdated = prop.getProperty("FilesToBeUpdated", "0Days").trim();
        int days = extractDurationInDays(filesToBeUpdated);
        int minutes = extractDurationInMinutes(filesToBeUpdated);

        String latestFolder = updateQuarterlyExcels.getLatestQuarterFolder();
        String previousFolder = getPreviousQuarter(latestFolder);

        File latestDir = new File(updateQuarterlyExcels.BASE_PATH + File.separator + latestFolder);
        File previousDir = new File(updateQuarterlyExcels.BASE_PATH + File.separator + previousFolder);

        if (!latestDir.exists() || !previousDir.exists()) {
            System.out.println("Required folders not found.");
            return;
        }

        List<File> filesToProcess = getRecentlyModifiedFiles(latestDir, days, minutes);
        Map<String, String> aliases = ExcelCarryOver.readAliases(new File(ConfigFiles.rowAliases()));

        for (File newFile : filesToProcess) {
            String newFileName = newFile.getName();
            if (!newFileName.endsWith(".xlsx")) continue;

            String ticker = newFileName.split("_")[0];
            String oldFileName = ticker + "_FY" + previousFolder.substring(2) + ".xlsx";
            File oldFile = new File(previousDir, oldFileName);

            if (!oldFile.exists()) {
                System.out.println("Old file " + oldFileName + " not found in " + previousFolder);
                alignNewStock(newFile);
                continue;
            }

            carryOver(oldFile, newFile, ticker, aliases);
        }

        CreateFolderStructureForIndustry.updateMCapAndPrice(latestFolder);
        new ConsolidatedResultTracker().updateResultTrackerExcel(latestFolder);
    }

    private static int extractDurationInDays(String str) {
        if (str.endsWith("Days")) {
            return Integer.parseInt(str.replace("Days", ""));
        }
        return 0;
    }

    private static int extractDurationInMinutes(String str) {
        if (str.endsWith("Min") || str.endsWith("Mins")) {
            return Integer.parseInt(str.replaceAll("Min[s]?", ""));
        }
        return 0;
    }

    private static List<File> getRecentlyModifiedFiles(File folder, int days, int minutes) {
        long now = System.currentTimeMillis();
        long threshold;

        if (days > 0) {
            threshold = now - days * 24L * 60 * 60 * 1000;
        } else if (minutes > 0) {
            threshold = now - minutes * 60L * 1000;
        } else {
            Calendar calendar = Calendar.getInstance();
            calendar.set(Calendar.HOUR_OF_DAY, 0);
            calendar.set(Calendar.MINUTE, 0);
            calendar.set(Calendar.SECOND, 0);
            calendar.set(Calendar.MILLISECOND, 0);
            threshold = calendar.getTimeInMillis();
        }

        return Arrays.stream(Objects.requireNonNull(folder.listFiles((dir, name) -> name.endsWith(".xlsx"))))
                .filter(file -> {
                    try {
                        FileTime fileTime = Files.getLastModifiedTime(file.toPath());
                        return fileTime.toMillis() >= threshold;
                    } catch (IOException e) {
                        return false;
                    }
                })
                .collect(Collectors.toList());
    }

    public String getLatestQuarterFolder() {
        File base = new File(this.BASE_PATH);
        String[] folders = base.list((dir, name) -> name.matches("\\d{4}Q[1-4]"));
        if (folders == null || folders.length < 2)
            throw new IllegalStateException("Not enough quarter folders");
        Arrays.sort(folders);
        return folders[folders.length - 1];
    }

    private static String getPreviousQuarter(String latest) {
        Pattern p = Pattern.compile("(\\d{4})Q([1-4])");
        Matcher m = p.matcher(latest);
        if (!m.matches()) throw new IllegalArgumentException("Invalid quarter folder name: " + latest);

        int year = Integer.parseInt(m.group(1));
        int quarter = Integer.parseInt(m.group(2));

        if (quarter == 1) {
            return (year - 1) + "Q4";
        } else {
            return year + "Q" + (quarter - 1);
        }
    }

    /**
     * newFile is the fresh Screener download (customised template sheets + new Data Sheet). Everything typed
     * in last quarter's workbook (model inputs, assumptions, segments, other information, bank data, result
     * dates and prices, formatting) and the history Screener no longer provides is carried into it by
     * ExcelCarryOver; Analysts&Consensus is dropped. Data Sheet B1 is set to the ticker. A download whose Data Sheet
     * does not match last quarter's (another company saved under this ticker, the other consolidated / standalone view,
     * or a view Screener stopped updating) is skipped, so it can be downloaded again.
     * A workbook that was merged before is skipped too, so numbers typed or corrected in it stay. To merge again,
     * put the download back from the Backup subfolder, where every download is copied before it is changed.
     */
    static void carryOver(File oldFile, File newFile, String ticker, Map<String, String> aliases) {
        try (FileInputStream ni = new FileInputStream(newFile); XSSFWorkbook newWb = new XSSFWorkbook(ni)) {
            if (isMerged(newWb, ticker)) {
                System.out.println(newFile.getName() + ": already merged, left as it is");
                return;
            }
            merge(oldFile, newFile, newWb, ticker, aliases);
        } catch (Exception e) {
            System.err.println("Carry-over failed for " + newFile.getName() + ": " + e.getMessage());
            e.printStackTrace();
        }
    }

    /** marked by an earlier run; workbooks merged before the mark existed have the ticker in Data Sheet B1 */
    private static boolean isMerged(XSSFWorkbook wb, String ticker) {
        if (wb.getProperties().getCustomProperties().contains(MERGED)) return true;
        XSSFSheet ds = wb.getSheet("Data Sheet");
        Cell c = ds == null || ds.getRow(0) == null ? null : ds.getRow(0).getCell(1);
        return c != null && c.getCellTypeEnum() == CellType.STRING && c.getStringCellValue().trim().equals(ticker);
    }

    private static void merge(File oldFile, File newFile, XSSFWorkbook newWb, String ticker, Map<String, String> aliases) throws Exception {
        try (FileInputStream oi = new FileInputStream(oldFile); XSSFWorkbook oldWb = new XSSFWorkbook(oi)) {
            if (newWb.getSheet("HistoricalData") == null) {
                System.out.println(newFile.getName() + ": no HistoricalData sheet - download it with the customised "
                        + "template (Screener > Excel > upload template), skipped");
                return;
            }
            String mismatch = ExcelCarryOver.sameCompany(oldWb, newWb);
            if (mismatch != null) {
                System.out.println(newFile.getName() + ": SKIPPED, " + mismatch + " - re-download it from Screener");
                return;
            }
            String moved = alignQuarters(newWb);
            if (moved != null) System.out.println(newFile.getName() + ": " + moved);
            for (XSSFWorkbook wb : new XSSFWorkbook[]{oldWb, newWb}) {
                XSSFSheet ds = wb.getSheet("Data Sheet");
                if (ds == null) continue;
                Row r = ds.getRow(0) != null ? ds.getRow(0) : ds.createRow(0);
                Cell c = r.getCell(1) != null ? r.getCell(1) : r.createCell(1);
                c.setCellValue(ticker);                       // same ticker in both, so block titles match
            }
            ExcelCarryOver carry = new ExcelCarryOver(oldWb, newWb, aliases);
            String summary = carry.run();
            newWb.getProperties().getCustomProperties().addProperty(MERGED, oldFile.getName());
            File backup = backup(newFile);
            try (FileOutputStream out = new FileOutputStream(newFile)) { newWb.write(out); }
            System.out.println(newFile.getName() + " <- " + oldFile.getName() + ": " + summary + "download kept as "
                    + BACKUP + File.separator + backup.getName());
            for (String w : carry.warnings) System.out.println("    " + w);
        }
    }

    /** a stock without an old workbook (a new listing) is not merged, but its quarters are put in the right columns */
    static void alignNewStock(File file) {
        try (FileInputStream in = new FileInputStream(file); XSSFWorkbook wb = new XSSFWorkbook(in)) {
            String moved = alignQuarters(wb);
            if (moved == null) return;
            File copy = backup(file);
            try (FileOutputStream out = new FileOutputStream(file)) { wb.write(out); }
            System.out.println(file.getName() + ": " + moved + ", download kept as " + BACKUP + File.separator + copy.getName());
        } catch (Exception e) {
            System.err.println("Quarters not aligned for " + file.getName() + ": " + e.getMessage());
        }
    }

    /**
     * The template reads the ten quarters of the Data Sheet by position, but Screener sometimes puts a quarter in the
     * wrong column when others are missing (a new listing: Sep 2025 between Dec 2025 and Jun 2026). Every quarter is moved
     * to the column of its own Report Date, counted back from the last one; a quarter without figures stays blank.
     * Returns what was moved, or null when all dates were in place.
     */
    static String alignQuarters(XSSFWorkbook wb) {
        XSSFSheet ds = wb.getSheet("Data Sheet");
        if (ds == null) return null;
        int first = -1;
        for (int r = 0; r <= ds.getLastRowNum() && first < 0; r++) {
            Row row = ds.getRow(r), next = ds.getRow(r + 1);
            if (label(row).equals("Quarters") && label(next).equals("Report Date")) first = r + 1;
        }
        if (first < 0) return null;
        final int from = 1, to = 10;
        Row dates = ds.getRow(first);
        int[] month = new int[to + 1];
        for (int c = from; c <= to; c++) {
            Cell d = dates.getCell(c);
            if (d == null || d.getCellTypeEnum() != CellType.NUMERIC) return null;
            Calendar cal = Calendar.getInstance();
            cal.setTime(d.getDateCellValue());
            month[c] = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH);
        }
        int last = first;
        while (!label(ds.getRow(last + 1)).isEmpty()) last++;
        int[] source = new int[to + 1];                       // for each column, the column its quarter is in now
        boolean inPlace = true;
        for (int c = from; c <= to; c++) {
            int want = month[to] - 3 * (to - c);
            if (month[c] != want) inPlace = false;
            for (int k = from; k <= to; k++)
                if (month[k] == want && (source[c] == 0 || (!hasFigures(ds, first, last, source[c]) && hasFigures(ds, first, last, k)))) source[c] = k;
        }
        if (inPlace) return null;
        Set<Integer> used = new HashSet<>();
        for (int k : source) used.add(k);
        for (int k = from; k <= to; k++)
            if (!used.contains(k) && hasFigures(ds, first, last, k)) return "CHECK the Report Dates of the quarters in the Data Sheet, they do not fit";

        StringBuilder what = new StringBuilder();
        for (int r = first + 1; r <= last; r++) {
            Row row = ds.getRow(r);
            Double[] v = new Double[to + 1];
            for (int c = from; c <= to; c++) {
                Cell cell = row.getCell(c);
                v[c] = cell != null && cell.getCellTypeEnum() == CellType.NUMERIC ? cell.getNumericCellValue() : null;
            }
            for (int c = from; c <= to; c++) {
                if (source[c] == c) continue;
                Cell cell = row.getCell(c, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                Double x = source[c] == 0 ? null : v[source[c]];
                if (x == null) cell.setCellType(CellType.BLANK); else cell.setCellValue(x);
            }
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MMM yyyy", Locale.ENGLISH);
        for (int c = from; c <= to; c++) {
            Calendar cal = Calendar.getInstance();
            cal.clear();
            int want = month[to] - 3 * (to - c);
            cal.set(want / 12, want % 12, 1);
            cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH));
            if (source[c] != c) what.append(what.length() == 0 ? "" : ", ").append(f.format(cal.getTime()))
                    .append(source[c] == 0 ? " has no figures from Screener" : " moved to its own column");
            if (month[c] != want) dates.getCell(c).setCellValue(cal.getTime());
        }
        return "quarters put in order: " + what;
    }

    private static String label(Row row) {
        Cell c = row == null ? null : row.getCell(0);
        return c != null && c.getCellTypeEnum() == CellType.STRING ? c.getStringCellValue().trim() : "";
    }

    private static boolean hasFigures(XSSFSheet ds, int first, int last, int c) {
        for (int r = first + 1; r <= last; r++) {
            Cell cell = ds.getRow(r).getCell(c);
            if (cell != null && cell.getCellTypeEnum() == CellType.NUMERIC) return true;
        }
        return false;
    }

    private static File backup(File file) throws IOException {
        File dir = new File(file.getParentFile(), BACKUP);
        Files.createDirectories(dir.toPath());
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
        File copy = new File(dir, file.getName().replace(".xlsx", "_download_" + stamp + ".xlsx"));
        Files.copy(file.toPath(), copy.toPath());
        return copy;
    }
}
