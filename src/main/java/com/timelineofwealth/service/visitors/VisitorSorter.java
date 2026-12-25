package com.timelineofwealth.service.visitors;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sorts one day's visits into people, crawlers, AI tools and bots. A visitor is one address with one browser on one day.
 * Names can be faked and rules can be wrong: only "People" rests on something a simple bot does not do (its browser ran
 * the page and somebody moved, touched, typed, or kept it in view).
 */
public class VisitorSorter {

    public enum Kind {
        PEOPLE("People"), MAYBE("Not sure"), AI_ANSWER("AI answering someone"), SEARCH("Search crawlers"),
        AI_CRAWLER("AI crawlers"), OTHER_BOT("Other bots"), SUSPICIOUS("Suspicious");
        public final String label;
        Kind(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    public static class Visitor {
        public Kind kind;
        public String name = "", reason = "", ip, country = "", source = "", agent;
        public LocalDateTime first, last;
        public List<String> pages = new ArrayList<>();
        public int views;
        boolean seen;
        List<Visit> visits = new ArrayList<>();
    }

    /** First match wins, so the tools that fetch for a person come before the crawlers of the same company. */
    private static final Object[][] NAMED = {
            {Kind.AI_ANSWER, "ChatGPT-User|Claude-User|Claude-Agent|Perplexity-User|MistralAI-User|DuckAssistBot|Google-GeminiNotebook|Google-NotebookLM|GoogleAgent-URLContext|Google-Agent"},
            {Kind.AI_CRAWLER, "GPTBot|OAI-SearchBot|ClaudeBot|Claude-SearchBot|anthropic-ai|PerplexityBot|CCBot|Bytespider|meta-externalagent|meta-webindexer|Amazonbot|cohere-ai|ExaSearchBot|Google-Extended"},
            {Kind.SEARCH, "Googlebot|GoogleOther|Google-InspectionTool|bingbot|DuckDuckBot|Applebot|YandexBot|Baiduspider|PetalBot|Slurp"},
            {Kind.OTHER_BOT, "[\\w-]*(?:bot|crawl|spider|scan|detector|checker|monitor|preview)[\\w-]*|facebookexternalhit|WhatsApp|python-requests|python-urllib|aiohttp|httpx|curl|wget|Go-http-client|quic-go[\\w-]*|okhttp|Java/|HeadlessChrome|Palo Alto Networks|Epochal-Search|node-fetch|axios"}
    };
    private static final List<Map.Entry<Kind, Pattern>> NAMES = new ArrayList<>();
    static {
        for (Object[] n : NAMED) NAMES.add(new AbstractMap.SimpleEntry<>((Kind) n[0], Pattern.compile((String) n[1], Pattern.CASE_INSENSITIVE)));
    }

    public static List<Visitor> sort(List<Visit> visits) {
        Map<String, Set<String>> agentsByIp = new HashMap<>();
        Map<String, Visitor> byKey = new LinkedHashMap<>();
        for (Visit v : visits) {
            agentsByIp.computeIfAbsent(v.ip, k -> new HashSet<>()).add(v.agent);
            add(byKey.computeIfAbsent(v.ip + "\t" + v.agent, k -> new Visitor()), v);
        }
        List<Visitor> out = new ArrayList<>(byKey.values());
        out.removeIf(v -> v.views == 0);
        for (Visitor v : out) {
            v.visits.sort(Comparator.comparing(x -> x.time));
            v.first = v.visits.get(0).time;
            v.last = v.visits.get(v.visits.size() - 1).time;
            classify(v, agentsByIp.get(v.ip).size());
            v.visits = null; // sorted days are kept in memory
        }
        out.sort(Comparator.comparing((Visitor v) -> v.first).reversed());
        return out;
    }

    private static void add(Visitor o, Visit v) {
        o.ip = v.ip;
        o.agent = v.agent;
        if (o.country.isEmpty()) o.country = v.country;
        if (v.seen) { o.seen = true; o.visits.add(v); return; }
        if (o.source.isEmpty()) o.source = v.source;
        o.views++;
        o.visits.add(v);
        if (!o.pages.contains(v.path)) o.pages.add(v.path);
    }

    private static void classify(Visitor v, int agentsOnIp) {
        for (Map.Entry<Kind, Pattern> n : NAMES) {
            Matcher m = n.getValue().matcher(v.agent);
            if (!m.find()) continue;
            if (m.group().equalsIgnoreCase("Googlebot") && !fromGoogle(v.ip)) {
                set(v, Kind.SUSPICIOUS, "False Googlebot", "Calls itself Googlebot but does not come from Google");
            } else {
                set(v, n.getKey(), m.group(), "Gives its name");
            }
            return;
        }
        String name = device(v.agent);
        if (v.agent.trim().isEmpty() || v.agent.equals("null")) set(v, Kind.SUSPICIOUS, "No browser name", "Sends no browser name");
        else if (v.seen) set(v, Kind.PEOPLE, name, "Someone used the page");
        else if (fast(v.visits)) set(v, Kind.SUSPICIOUS, name, "Opened pages faster than a person can");
        else if (agentsOnIp > 2) set(v, Kind.SUSPICIOUS, name, "Kept changing its browser name");
        else if (v.agent.contains("iPhone OS 13_2_3")) set(v, Kind.SUSPICIOUS, name, "Browser name often used by bots");
        else set(v, Kind.MAYBE, name, "Looks like a browser, but nobody was seen using the page");
    }

    private static void set(Visitor v, Kind kind, String name, String reason) {
        v.kind = kind;
        v.name = name;
        v.reason = reason;
    }

    /** Five page views within 10 seconds. */
    private static boolean fast(List<Visit> visits) {
        List<LocalDateTime> t = new ArrayList<>();
        for (Visit x : visits) if (!x.seen) t.add(x.time);
        for (int i = 4; i < t.size(); i++) if (!t.get(i - 4).plusSeconds(10).isBefore(t.get(i))) return true;
        return false;
    }

    private static boolean fromGoogle(String ip) {
        return ip.startsWith("66.249.") || ip.startsWith("192.178.") || ip.startsWith("2001:4860:");
    }

    static String device(String agent) {
        String on = agent.contains("iPhone") ? "iPhone" : agent.contains("iPad") ? "iPad" : agent.contains("Android") ? "Android"
                : agent.contains("Windows") ? "Windows" : agent.contains("Mac OS X") ? "Mac" : agent.contains("Linux") ? "Linux" : "";
        String with = agent.contains("Edg") ? "Edge" : agent.contains("OPR/") ? "Opera" : agent.contains("SamsungBrowser") ? "Samsung browser"
                : agent.contains("Firefox/") || agent.contains("FxiOS") ? "Firefox" : agent.contains("Chrome/") || agent.contains("CriOS") ? "Chrome"
                : agent.contains("Safari/") ? "Safari" : "";
        if (on.isEmpty() && with.isEmpty()) return "Unknown browser";
        return on.isEmpty() ? with : with.isEmpty() ? on : on + ", " + with;
    }
}
