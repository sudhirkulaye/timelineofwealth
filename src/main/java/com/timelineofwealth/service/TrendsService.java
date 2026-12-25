package com.timelineofwealth.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Trends page, from "Macro and market trends tracker.md" (updated daily). Read again whenever the file changes.
 *
 * Used: the opening paragraph, the Global and India priority tables, the "### G1. ..." / "### I1. ..." sections, the sector
 * table, the catalysts and the newest change log entry. Tables are read by column name, so columns may move.
 * Not published: how-to-read notes, "Retire when" lines, retired trends, and other brokers' ratings; Ambit and MOSL become
 * Broker 1 and Broker 2 as on the other pages.
 */
@Service
public class TrendsService {
    private static final Logger logger = LoggerFactory.getLogger(TrendsService.class);
    static final String FILE = "C:/MyDocuments/03Business/05ResearchAndAnalysis/StockInvestments/CoworkProject/ResearchIntelligence/QualCalls/Macro and market trends tracker.md";

    private static final String OTHER_BROKERS = "(?:J\\.?P\\.? ?Morgan|Jefferies|Equirus|Elara|Morgan Stanley|Goldman(?: Sachs)?|Nomura|CLSA|Citi(?:group)?|UBS|HSBC"
            + "|Barclays|BofA|Bernstein|Macquarie|Kotak Institutional(?: Equities)?|Emkay|Nuvama|Axis (?:Capital|Securities)|ICICI Securities|IIFL (?:Capital|Securities)"
            + "|JM Financial|Prabhudas Lilladher|PL Capital|Antique|Systematix|Investec|Anand Rathi|Nirmal Bang|HDFC Securities|YES Securities|DAM Capital|Choice)";
    private static final Pattern OTHER = Pattern.compile("\\b" + OTHER_BROKERS + "\\b");
    private static final Pattern RATING = Pattern.compile("\\b(?:Buy|Sell|Hold|Add|Reduce|Accumulate|Outperform|Underperform|Overweight|Underweight"
            + "|[Uu]pgrade[sd]?|[Dd]owngrade[sd]?|[Bb]ullish|[Bb]earish|target price|price target)\\b");
    private static final Pattern AFTER_RATING = Pattern.compile("\\s+(?:after|following|on)\\s+an?\\s+" + OTHER_BROKERS + "\\s+(?:up|down)grade(?:\\s+to\\s+[A-Z][a-z]+)?");
    private static final Pattern BRACKETS = Pattern.compile("\\s*\\(([^()]*)\\)");
    private static final Pattern TREND = Pattern.compile("([GI]\\d+)\\.\\s+(.+)");
    private static final Pattern LABELLED = Pattern.compile("(?:[-*]\\s+)?\\*\\*(.+?):?\\*\\*:?\\s*(.*)");

    private final File file;
    private long loadedStamp = -1;
    private volatile Map<String, Object> page = Collections.emptyMap();

    @Autowired
    public TrendsService() { this(new File(FILE)); }
    TrendsService(File file) { this.file = file; }

    /**
     * {asOf, summary, changedOn, changed, trends: [{id, scope, name, priority, direction, evidence, read, summary,
     * details: [{label, text}]}], sectors: [{sector, tilt, tone, trends, names}], events: [{when, event, trends}]}; empty without a file.
     */
    public synchronized Map<String, Object> getTrends() {
        long stamp = file.lastModified();
        if (stamp == 0 || stamp == loadedStamp) return page;
        try {
            Map<String, Object> p = parse(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            if (((List<?>) p.get("trends")).isEmpty()) logger.error("Trends: no priority table found in {}; the page keeps the previous version", file);
            else page = p;
        } catch (Exception e) {
            logger.error("Trends: could not read {}; the page keeps the previous version", file, e);
        }
        loadedStamp = stamp;
        return page;
    }

    static Map<String, Object> parse(List<String> lines) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Map<String, Object>> trends = new LinkedHashMap<>();
        Map<String, List<Map<String, String>>> details = new HashMap<>();
        Map<String, String> summaries = new HashMap<>();
        List<Map<String, Object>> sectors = new ArrayList<>(), events = new ArrayList<>();
        String asOf = null, summary = null, changed = null, changedOn = null;
        String section = "", trend = null;
        List<String> header = null;
        for (String raw : lines) {
            String line = raw.replace("\uFEFF", "").trim();
            if (line.startsWith("#")) {
                String h = plain(line.replaceFirst("^#+\\s*", ""));
                Matcher t = TREND.matcher(h);
                trend = t.matches() ? t.group(1) : null;
                section = h.toLowerCase(Locale.ROOT);
                header = null;
                continue;
            }
            if (line.toLowerCase(Locale.ROOT).startsWith("last updated")) { asOf = date(line); continue; }
            if (line.isEmpty()) { header = null; continue; }
            if (line.startsWith("|")) {
                List<String> cells = cells(line);
                if (header == null) { header = cells; continue; }
                if (cells.stream().allMatch(c -> c.matches("[:\\-\\s]*"))) continue;   // the --- line
                Map<String, String> row = new HashMap<>();
                for (int i = 0; i < header.size() && i < cells.size(); i++) row.put(header.get(i).toLowerCase(Locale.ROOT), cells.get(i));
                if (section.startsWith("top priorities") && row.get("#") != null && row.get("#").matches("[GI]\\d+")) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    String id = row.get("#");
                    m.put("id", id);
                    m.put("scope", id.startsWith("G") ? "Global" : "India");
                    m.put("name", publish(row.get("trend")));
                    m.put("priority", row.get("priority"));
                    m.put("direction", row.get("direction"));
                    m.put("evidence", publish(row.get("latest evidence")));
                    m.put("read", publish(row.get("portfolio read")));
                    trends.put(id, m);
                } else if (section.startsWith("sector") && row.get("sector") != null) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("sector", publish(row.get("sector")));
                    m.put("tilt", publish(row.get("tilt")));
                    m.put("tone", tone(row.get("tilt")));
                    m.put("trends", ids(row.get("driving trends")));
                    m.put("names", publish(row.get("names in the news")));
                    sectors.add(m);
                } else if (section.startsWith("upcoming") && row.get("event") != null) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("when", row.get("when"));
                    m.put("event", publish(row.get("event")));
                    m.put("trends", ids(row.get("trend")));
                    events.add(m);
                } else if (section.startsWith("change log") && changed == null && row.get("change") != null) {   // newest first
                    changedOn = date(row.get("date"));
                    changed = without(publish(row.get("change")), "sources|catalysts|sector table");
                }
                continue;
            }
            if (section.startsWith("how to read") && summary == null) summary = without(publish(plain(line)), "[Tt]his tracker");
            if (trend == null) continue;
            Matcher l = LABELLED.matcher(line);
            if (!l.matches()) { summaries.putIfAbsent(trend, publish(plain(line))); continue; }
            if (l.group(1).toLowerCase(Locale.ROOT).startsWith("retire when")) continue;
            Map<String, String> d = new LinkedHashMap<>();
            d.put("label", publish(plain(l.group(1))));
            d.put("text", publish(plain(l.group(2))));
            details.computeIfAbsent(trend, k -> new ArrayList<>()).add(d);
        }
        for (Map.Entry<String, Map<String, Object>> e : trends.entrySet()) {
            e.getValue().put("summary", summaries.get(e.getKey()));
            e.getValue().put("details", details.getOrDefault(e.getKey(), new ArrayList<>()));
        }
        out.put("asOf", asOf);
        out.put("summary", summary);
        out.put("changedOn", changedOn);
        out.put("changed", changed);
        out.put("trends", new ArrayList<>(trends.values()));
        out.put("sectors", sectors);
        out.put("events", events);
        return out;
    }

    /** text as published: neutral broker labels, other brokers' ratings left out */
    static String publish(String s) {
        if (s == null) return null;
        String t = AFTER_RATING.matcher(s).replaceAll("");
        StringBuffer b = new StringBuffer();
        Matcher m = BRACKETS.matcher(t);
        while (m.find()) {   // "(devices, Jefferies Buy, up 28%)" -> "(devices, up 28%)"
            String in = m.group(1);
            if (rating(in)) {
                List<String> keep = new ArrayList<>();
                for (String part : in.split("(?<=[;,])\\s+")) if (!rating(part)) keep.add(part);
                in = String.join(" ", keep).replaceAll("[;,]\\s*$", "");
                m.appendReplacement(b, Matcher.quoteReplacement(in.isEmpty() ? "" : " (" + in + ")"));
            }
        }
        t = m.appendTail(b).toString();
        if (rating(t)) {   // still there: leave out the sentence or list item
            List<String> keep = new ArrayList<>();
            for (String part : t.split("(?<=[.;])\\s+")) if (!rating(part)) keep.add(part);
            t = String.join(" ", keep).replaceAll(";\\s*$", "");
        }
        return AnalystViewService.scrub(t);
    }
    private static boolean rating(String s) { return OTHER.matcher(s).find() && RATING.matcher(s).find(); }

    /** leaves out the sentences with these words: notes on how the tracker is kept */
    private static String without(String s, String words) {
        Pattern p = Pattern.compile("(?:" + words + ")");
        StringBuilder b = new StringBuilder();
        for (RichText part : RichText.of(s, (byte) 0).sentences()) if (!p.matcher(part.text()).find()) b.append(part.text());
        return b.toString().trim().replaceAll("\\s{2,}", " ");
    }

    /** colour of a tilt: "Positive, stock-specific" pos, "Negative for incumbents" neg, "Neutral to negative" and "Mixed" mix */
    private static String tone(String s) {
        String t = s == null ? "" : s.toLowerCase(Locale.ROOT);
        return t.startsWith("positive") ? "pos" : t.startsWith("negative") ? "neg" : t.startsWith("neutral") || t.startsWith("mixed") ? "mix" : "";
    }

    /** markdown marks removed */
    private static String plain(String s) {
        return s.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replaceAll("^[-*]\\s+", "").replaceAll("\\*\\*|__|`", "").trim();
    }
    private static List<String> cells(String line) {
        List<String> out = new ArrayList<>();
        for (String c : line.replaceAll("^\\||\\|$", "").split("(?<!\\\\)\\|", -1)) out.add(plain(c.replace("\\|", "|").trim()));
        return out;
    }
    private static List<String> ids(String s) {
        List<String> out = new ArrayList<>();
        for (Matcher m = Pattern.compile("\\b[GI]\\d+\\b").matcher(s == null ? "" : s); m.find(); ) out.add(m.group());
        return out;
    }
    /** "Last updated Dec 24, 2026" or "24 Dec 2026" -> 2026-12-24 */
    private static String date(String s) {
        Matcher a = Pattern.compile("([A-Z][a-z]{2})[a-z]* (\\d{1,2}), (\\d{4})").matcher(s);
        Matcher b = Pattern.compile("(\\d{1,2}) ([A-Z][a-z]{2})[a-z]* (\\d{4})").matcher(s);
        String d = a.find() ? a.group(2) + " " + a.group(1) + " " + a.group(3) : b.find() ? b.group(1) + " " + b.group(2) + " " + b.group(3) : null;
        try {
            return d == null ? null : LocalDate.parse(d, DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)).toString();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }
}
