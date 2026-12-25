package com.timelineofwealth.controllers;

import com.timelineofwealth.service.visitors.VisitLogService;
import com.timelineofwealth.service.visitors.VisitorSorter.Kind;
import com.timelineofwealth.service.visitors.VisitorSorter.Visitor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/** Admin > Visitors: who opened the public pages - people, crawlers, AI tools or bots. Shows this laptop's visits only. */
@Controller
public class AdminVisitorsController {

    private static final int MAX_ROWS = 100;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH);

    private final VisitLogService visits;

    public AdminVisitorsController(VisitLogService visits) {
        this.visits = visits;
    }

    @RequestMapping(value = "/admin/visitors", method = RequestMethod.GET)
    public String page(Model model, @RequestParam(value = "days", defaultValue = "7") int days) throws IOException {
        if (days != 1 && days != 30) days = 7;
        LocalDate today = LocalDate.now();
        List<Visitor> all = new ArrayList<>();
        List<Map<String, Object>> byDay = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            LocalDate d = today.minusDays(i);
            List<Visitor> v = visits.visitors(d);
            if (v.isEmpty()) continue;
            all.addAll(v);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", d.format(DAY));
            List<Integer> counts = new ArrayList<>();
            for (Kind k : Kind.values()) counts.add((int) v.stream().filter(x -> x.kind == k).count());
            row.put("counts", counts);
            byDay.add(row);
        }
        Map<Kind, List<Visitor>> kinds = all.stream().collect(Collectors.groupingBy(v -> v.kind, () -> new EnumMap<>(Kind.class), Collectors.toList()));
        List<Map<String, Object>> tiles = new ArrayList<>();
        for (Kind k : Kind.values()) {
            List<Visitor> v = kinds.getOrDefault(k, Collections.emptyList());
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("label", k.label);
            t.put("visitors", v.size());
            t.put("pages", v.stream().mapToInt(x -> x.views).sum());
            tiles.add(t);
        }
        List<Visitor> people = kinds.getOrDefault(Kind.PEOPLE, Collections.emptyList());
        List<Visitor> answers = kinds.getOrDefault(Kind.AI_ANSWER, Collections.emptyList());
        model.addAttribute("title", "Visitors");
        model.addAttribute("days", days);
        model.addAttribute("kinds", Kind.values());
        model.addAttribute("tiles", tiles);
        model.addAttribute("byDay", byDay);
        model.addAttribute("people", rows(people));
        model.addAttribute("maybe", rows(kinds.getOrDefault(Kind.MAYBE, Collections.emptyList())));
        model.addAttribute("peoplePages", topPages(people));
        model.addAttribute("peopleSources", top(people.stream().map(v -> v.source.isEmpty() ? "Direct or unknown" : v.source).collect(Collectors.toList())));
        model.addAttribute("peopleCountries", top(people.stream().map(v -> country(v.country)).collect(Collectors.toList())));
        model.addAttribute("answerPages", topPages(answers));
        List<Object[]> bots = new ArrayList<>();
        for (Kind k : new Kind[]{Kind.AI_ANSWER, Kind.SEARCH, Kind.AI_CRAWLER, Kind.OTHER_BOT}) {
            Map<String, Integer> pages = new HashMap<>();
            for (Visitor v : kinds.getOrDefault(k, Collections.emptyList())) pages.merge(v.name, v.views, Integer::sum);
            pages.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(12)
                    .forEach(e -> bots.add(new Object[]{k.label, e.getKey(), e.getValue()}));
        }
        model.addAttribute("bots", bots);
        model.addAttribute("reasons", top(kinds.getOrDefault(Kind.SUSPICIOUS, Collections.emptyList()).stream().map(v -> v.reason).collect(Collectors.toList())));
        return "admin/visitors";
    }

    private static List<Map<String, Object>> rows(List<Visitor> visitors) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Visitor v : visitors.stream().sorted(Comparator.comparing((Visitor x) -> x.first).reversed()).limit(MAX_ROWS).collect(Collectors.toList())) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("time", v.first.format(TIME));
            r.put("country", country(v.country));
            r.put("device", v.name);
            r.put("source", v.source.isEmpty() ? "Direct or unknown" : v.source);
            r.put("pages", v.pages.stream().limit(8).collect(Collectors.joining(", ")) + (v.pages.size() > 8 ? " and " + (v.pages.size() - 8) + " more" : ""));
            r.put("ip", v.ip);
            out.add(r);
        }
        return out;
    }

    private static List<Object[]> topPages(List<Visitor> visitors) {
        return top(visitors.stream().flatMap(v -> v.pages.stream()).collect(Collectors.toList()));
    }

    private static List<Object[]> top(List<String> names) {
        return names.stream().collect(Collectors.groupingBy(n -> n, Collectors.counting())).entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).limit(15)
                .map(e -> new Object[]{e.getKey(), e.getValue()}).collect(Collectors.toList());
    }

    private static String country(String code) {
        if (code.isEmpty() || code.equals("XX")) return "Unknown";
        return code.equals("T1") ? "Hidden (Tor)" : new Locale("", code).getDisplayCountry(Locale.ENGLISH);
    }
}
