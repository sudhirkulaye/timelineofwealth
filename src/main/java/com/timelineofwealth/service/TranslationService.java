package com.timelineofwealth.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regional-language versions of the research pages, from translations made outside the site (FOLDER, see the
 * Translation_Instructions.md in it).
 *
 *   to_translate_mr.json   written here: every sentence on the Economy page that has no usable translation yet
 *   translated_mr.json     written here: every sentence on it that has one, for looking up corrections
 *   the same with sectors_ and trends_ before the language (to_translate_sectors_mr.json) for the Sectors and Trends pages
 *   mr\*.json              read here: {"id": "translation", ...}; of two files with the same id the later name wins
 *
 * A sentence is known by its id, a hash of its English text and formatting, so moving it on the page changes nothing and
 * rewording it asks for a new translation. Translations whose numbers or formatting differ from the English are refused.
 *
 * The page may lag behind the English: a section (Source.sections) with sentences still to translate keeps its last complete
 * translation, saved in last_complete_mr.json with its date. Whole sections, because items change rank and an old text must
 * not end up under a new headline. Lists whose items have a name of their own (Source.items: sectors, trends) lag item by
 * item instead. A section that was never complete shows its translated paragraphs, the others in English.
 */
@Service
public class TranslationService {
    private static final Logger logger = LoggerFactory.getLogger(TranslationService.class);
    static final String FOLDER = "C:/MyDocuments/03Business/05ResearchAndAnalysis/StockInvestments/CoworkProject/Translations";
    /** languages offered; to add one, add its code here, its button in the page and its fixed words in static/custom/public/i18n */
    private static final Set<String> LANGUAGES = new LinkedHashSet<>(Collections.singletonList("mr"));

    /** A page that can be translated. */
    private static class Source {
        final String name, suffix;
        /** parts of the page data that are replaced as a whole; the first must be translated before a language is offered */
        final List<String> sections;
        /** sections that lag item by item -> the field that names an item */
        final Map<String, String> items = new HashMap<>();
        /** the fields that hold text for the reader; the rest are dates, ranks and fixed values */
        final Set<String> fields;
        /** left in English */
        final Set<String> english;

        Source(String name, String suffix, List<String> sections, List<String> fields, List<String> english) {
            this.name = name;
            this.suffix = suffix;
            this.sections = sections;
            this.fields = new HashSet<>(fields);
            this.english = new HashSet<>(english);
        }
        Source items(String section, String by) { items.put(section, by); return this; }
    }
    private static final Source ECONOMY = new Source("economy", "", Arrays.asList("bottomLine", "nutshell", "points", "indicators"),
            Arrays.asList("bottomLine", "headline", "text", "theme", "point", "label", "group", "indicator", "latest"), Collections.emptyList());
    /** the details of the 39 sectors are very long, so they stay in English; to translate them, take "details" out and add "label" and "text" */
    private static final Source SECTORS = new Source("sectors", "sectors_", Collections.singletonList("sectors"),
            Arrays.asList("group", "sector", "view", "brokerA", "brokerB"), Collections.singletonList("details")).items("sectors", "sector");
    /** changes daily, so the long details of a trend stay in English */
    private static final Source TRENDS = new Source("trends", "trends_", Arrays.asList("trends", "summary", "changed", "sectors", "events"),
            Arrays.asList("summary", "changed", "name", "evidence", "read", "sector", "tilt", "names", "when", "event"), Collections.singletonList("details"))
            .items("trends", "name").items("sectors", "sector");
    /** of an item that lags, these are still the current ones */
    private static final List<String> CURRENT = Arrays.asList("rank", "group", "details");

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)*");

    private final AnalystViewService analystViews;
    private final TrendsService trends;
    private final File folder;
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Map<String, Cached> cache = new HashMap<>();

    private static class Cached { Object source; String files; Map<String, Object> page; boolean ready; }

    @Autowired
    public TranslationService(AnalystViewService analystViews, TrendsService trends) { this(analystViews, trends, new File(FOLDER)); }

    TranslationService(AnalystViewService analystViews, TrendsService trends, File folder) {
        this.analystViews = analystViews;
        this.trends = trends;
        this.folder = folder;
    }

    /**
     * The Economy summary in a language: the same structure as {@link AnalystViewService#getEconomy}, plus "lang",
     * "pending" (texts shown in English for want of a translation), "languages" (those ready to be offered) and "updated"
     * (language -> date of its text). Unknown languages get English.
     */
    public Map<String, Object> getEconomy(String lang) { return get(ECONOMY, analystViews.getEconomy(), lang); }

    /** The sector scoreboard in a language: {@link AnalystViewService#getSectors} with the same additions. */
    public Map<String, Object> getSectors(String lang) { return get(SECTORS, analystViews.getSectors(), lang); }

    /** The trends tracker in a language: {@link TrendsService#getTrends} with the same additions. */
    public Map<String, Object> getTrends(String lang) { return get(TRENDS, trends.getTrends(), lang); }

    private Map<String, Object> get(Source source, Map<String, Object> english, String lang) {
        List<String> ready = new ArrayList<>();
        Map<String, Object> updated = new LinkedHashMap<>();
        updated.put("en", english.get("asOf"));
        Map<String, Object> out = null;
        for (String l : LANGUAGES) {
            Cached c = page(source, l, english);
            if (c == null || !c.ready) continue;
            Map<String, Object> page = c.page;
            ready.add(l);
            updated.put(l, page.get("asOf"));
            if (l.equals(lang)) out = new LinkedHashMap<>(page);
        }
        if (out == null) {
            out = new LinkedHashMap<>(english);
            out.put("lang", "en");
        }
        out.put("languages", ready);
        out.put("updated", updated);
        return out;
    }

    private synchronized Cached page(Source source, String lang, Map<String, Object> english) {
        if (english.isEmpty() || !folder.isDirectory()) return null;
        File[] files = new File(folder, lang).listFiles((d, n) -> n.endsWith(".json"));
        if (files == null) files = new File[0];
        Arrays.sort(files, Comparator.comparing(File::getName));
        StringBuilder state = new StringBuilder();
        for (File f : files) state.append(f.getName()).append(f.lastModified()).append('/').append(f.length()).append('|');
        Cached c = cache.computeIfAbsent(source.suffix + lang, k -> new Cached());
        if (c.source == english && state.toString().equals(c.files)) return c;

        Map<String, String> translations = new HashMap<>();
        for (File f : files) {
            try {
                Map<String, String> m = json.readValue(f, new TypeReference<Map<String, String>>() { });
                translations.putAll(m);
            } catch (Exception e) {
                logger.error("Translations: could not read {}: {}", f, e.getMessage());
            }
        }
        Pass pass = new Pass(source, translations);
        String completeFile = "last_complete_" + source.suffix + lang + ".json";
        Map<String, Map<String, Object>> complete = readComplete(completeFile), before = new LinkedHashMap<>(complete);
        Map<String, Object> page = new LinkedHashMap<>(english);
        String oldest = (String) english.get("asOf");
        int pending = 0;
        for (String section : source.sections) {
            String by = source.items.get(section);
            if (by != null) {
                List<Object> list = new ArrayList<>();
                Set<String> names = new HashSet<>();
                List<?> items = english.get(section) == null ? Collections.emptyList() : (List<?>) english.get(section);
                for (Object o : items) {
                    Map<?, ?> item = (Map<?, ?>) o;
                    String key = section + "/" + item.get(by);
                    names.add(key);
                    int counted = pass.pending;
                    Map<String, Object> out = pass.map(item, section);
                    int open = pass.pending - counted;
                    if (open == 0) {
                        Map<String, Object> done = new LinkedHashMap<>(out);
                        done.keySet().removeAll(CURRENT);
                        done.put("asOf", english.get("asOf"));
                        complete.put(key, done);
                    } else if (complete.get(key) != null) {
                        Map<String, Object> older = new LinkedHashMap<>(complete.get(key));
                        for (String k : CURRENT) if (out.containsKey(k)) older.put(k, out.get(k));
                        out = older;
                        if (day((String) out.get("asOf")).isBefore(day(oldest))) oldest = (String) out.get("asOf");
                    } else pending += open;
                    out.put("english", item.get(by));   // so that a search for the English name finds it
                    list.add(out);
                }
                complete.keySet().removeIf(k -> k.startsWith(section + "/") && !names.contains(k));
                page.put(section, list);
                continue;
            }
            Map<String, Object> in = new LinkedHashMap<>();
            for (String k : Arrays.asList(section, section + "Runs", section + "On")) if (english.get(k) != null) in.put(k, english.get(k));
            int counted = pass.pending;
            Map<String, Object> out = pass.map(in, "");
            int open = pass.pending - counted;
            if (open == 0) {
                out.put("asOf", english.get("asOf"));
                complete.put(section, out);
            } else if (complete.get(section) != null) {
                out = complete.get(section);
                String date = (String) out.get("asOf");
                if (day(date).isBefore(day(oldest))) oldest = date;
            } else pending += open;
            page.remove(section + "Runs");
            page.putAll(out);
        }
        page.put("asOf", oldest);
        page.put("lang", lang);
        page.put("pending", pending);
        write("to_translate_" + source.suffix + lang + ".json", sentences(source, lang, pass.missing.values()));
        write("translated_" + source.suffix + lang + ".json", sentences(source, lang, pass.done.values()));
        if (!complete.equals(before)) write(completeFile, complete);
        c.source = english;
        c.files = state.toString();
        c.page = page;
        String first = source.sections.get(0);
        c.ready = complete.keySet().stream().anyMatch(k -> k.equals(first) || k.startsWith(first + "/"));
        return c;
    }

    /** the sheet's "As of": 24-Dec-26, 24-Dec-2026 or 2026-12-24; anything else counts as the latest */
    private static LocalDate day(String s) {
        for (String f : new String[]{"d-MMM-yy", "d-MMM-yyyy", "yyyy-MM-dd"}) {
            try {
                return LocalDate.parse(s == null ? "" : s.trim(), DateTimeFormatter.ofPattern(f, Locale.ENGLISH));
            } catch (DateTimeParseException e) { /* try the next format */ }
        }
        return LocalDate.MAX;
    }

    /** section -> its last complete translation and "asOf", the date of the English it was made from */
    private Map<String, Map<String, Object>> readComplete(String name) {
        File f = new File(folder, name);
        if (f.exists()) {
            try {
                return json.readValue(f, new TypeReference<LinkedHashMap<String, Map<String, Object>>>() { });
            } catch (Exception e) {
                logger.error("Translations: could not read {}: {}", f, e.getMessage());
            }
        }
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> sentences(Source source, String lang, Collection<Map<String, String>> sentences) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("language", lang);
        out.put("page", source.name);
        out.put("written", LocalDateTime.now().withNano(0).toString());
        out.put("count", sentences.size());
        out.put("sentences", sentences);
        return out;
    }

    private void write(String name, Object content) {
        try {
            Path tmp = new File(folder, name + ".tmp").toPath();
            Files.write(tmp, json.writeValueAsBytes(content));
            Files.move(tmp, new File(folder, name).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            logger.error("Translations: could not write {}: {}", name, e.getMessage());
        }
    }

    /** One walk over the page data: a translated copy, and the sentences with and without a translation. */
    private static class Pass {
        final Map<String, String> translations;
        final Map<String, Map<String, String>> missing = new LinkedHashMap<>(), done = new LinkedHashMap<>();
        int pending;

        final Source source;

        Pass(Source source, Map<String, String> translations) {
            this.source = source;
            this.translations = translations;
        }

        Map<String, Object> map(Map<?, ?> in, String where) {
            Map<String, Object> out = new LinkedHashMap<>();
            // names the place for the translator: "points 3 Inflation" / "nutshell 2"
            String here = in.get("rank") == null ? where
                    : (where + " " + in.get("rank") + (in.get("theme") == null ? "" : " " + in.get("theme"))).trim();
            for (String k : Arrays.asList("id", "sector")) if (in.get(k) != null) here = (where + " " + in.get(k)).trim();
            if (in.get("label") != null) here += ", " + in.get("label");
            for (Map.Entry<?, ?> e : in.entrySet()) {
                String key = (String) e.getKey();
                Object v = e.getValue();
                if (key.endsWith("Runs")) continue;   // follows its text below
                if (source.english.contains(key)) out.put(key, v);
                else if (v instanceof String && source.fields.contains(key)) {
                    text(out, key, (String) v, in.get(key + "Runs"), here.isEmpty() ? key : here);
                } else if (v instanceof List) {
                    List<Object> l = new ArrayList<>();
                    for (Object x : (List<?>) v) l.add(x instanceof Map ? map((Map<?, ?>) x, key.equals("details") ? here : key) : x);
                    out.put(key, l);
                } else out.put(key, v);
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        private void text(Map<String, Object> out, String key, String text, Object runs, String where) {
            RichText whole = runs == null ? RichText.of(text, (byte) 0) : RichText.fromRuns((List<Map<String, String>>) runs);
            RichText result = RichText.of("", (byte) 0);
            boolean all = true;
            for (RichText part : whole.sentences()) {
                if (!part.text().matches("(?s).*[A-Za-z].*")) { result = result.append(part); continue; }   // spaces, plain figures
                String en = part.marked(), id = id(en), tr = translations.get(id);
                String problem = tr == null ? null : problem(en, tr);
                Map<String, String> s = new LinkedHashMap<>();
                s.put("id", id);
                s.put("where", where);
                s.put("en", en);
                if (tr == null || problem != null) {
                    all = false;
                    if (problem != null) { s.put("refused", tr); s.put("problem", problem); }
                    missing.putIfAbsent(id, s);
                } else {
                    s.put("translation", tr);
                    done.putIfAbsent(id, s);
                    result = result.append(RichText.parse(tr));
                }
            }
            if (!all) {
                pending++;
                result = whole;
            }
            out.put(key, result.text());
            List<Map<String, String>> r = result.runs();
            if (r != null) out.put(key + "Runs", r);
        }
    }

    /** Why a translation cannot be used, or null: it must keep every number and every formatting mark of the English. */
    static String problem(String en, String tr) {
        if (tr.trim().isEmpty()) return "empty";
        if (tr.matches("(?s).*[\\u0966-\\u096F\\u0AE6-\\u0AEF\\u0BE6-\\u0BEF].*")) return "write numbers with the digits 0-9";
        if (!sorted(NUMBER, RichText.parse(en).text()).equals(sorted(NUMBER, RichText.parse(tr).text())))
            return "numbers differ: English " + sorted(NUMBER, RichText.parse(en).text()) + ", translation " + sorted(NUMBER, RichText.parse(tr).text());
        if (!sorted(RichText.MARK, en).equals(sorted(RichText.MARK, tr))) return "formatting marks <g> <r> <b> differ";
        return null;
    }
    private static List<String> sorted(Pattern p, String s) {
        List<String> l = new ArrayList<>();
        for (Matcher m = p.matcher(s); m.find(); ) l.add(m.group());
        Collections.sort(l);
        return l;
    }

    static String id(String en) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(en.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 5; i++) b.append(String.format("%02x", h[i]));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
