package com.timelineofwealth.service.visitors;

import com.timelineofwealth.service.visitors.VisitorSorter.Kind;
import org.junit.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class VisitorSorterTest {

    private static final String CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36";
    private static final String GOOGLEBOT = "Mozilla/5.0 (Linux; Android 6.0.1; Nexus 5X Build/MMB29P) Chrome/158.0 Mobile Safari/537.36 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)";
    private final List<Visit> visits = new ArrayList<>();

    private Visit visit(String ip, String agent, String path, int second) {
        Visit v = new Visit();
        v.time = LocalDateTime.of(2026, 12, 25, 10, 0, 0).plusSeconds(second);
        v.ip = ip;
        v.agent = agent;
        v.path = path;
        visits.add(v);
        return v;
    }

    private Kind only() {
        List<VisitorSorter.Visitor> out = VisitorSorter.sort(visits);
        assertEquals(1, out.size());
        return out.get(0).kind;
    }

    @Test public void personOnlyWhenThePageWasUsed() {
        visit("1.1.1.1", CHROME, "/public/stockanalysis/TCS", 0);
        assertEquals(Kind.MAYBE, only());
        visit("1.1.1.1", CHROME, "/public/stockanalysis/TCS", 4).seen = true;
        assertEquals(Kind.PEOPLE, only());
        assertEquals(1, VisitorSorter.sort(visits).get(0).views);
    }

    @Test public void anotherBrowserOnTheSameAddressIsNotConfirmed() {
        visit("1.1.1.1", CHROME, "/", 0);
        visit("1.1.1.1", CHROME, "/", 4).seen = true;
        visit("1.1.1.1", CHROME.replace("159", "120"), "/", 60);
        assertEquals(Kind.MAYBE, VisitorSorter.sort(visits).get(0).kind);
        assertEquals(Kind.PEOPLE, VisitorSorter.sort(visits).get(1).kind);
    }

    @Test public void namedVisitors() {
        String[][] all = {{"ChatGPT-User/1.0", "AI_ANSWER"}, {"Claude-User/1.0", "AI_ANSWER"}, {"GPTBot/1.2", "AI_CRAWLER"}, {"ClaudeBot/1.0", "AI_CRAWLER"},
                {"bingbot/2.0", "SEARCH"}, {"AhrefsBot/7.0", "OTHER_BOT"}, {"curl/8.0", "OTHER_BOT"}, {"python-requests/2.34.2", "OTHER_BOT"}};
        for (String[] a : all) {
            visits.clear();
            visit("2.2.2.2", "Mozilla/5.0 (compatible; " + a[0] + ")", "/", 0);
            assertEquals(a[0], Kind.valueOf(a[1]), only());
        }
    }

    @Test public void googlebotMustComeFromGoogle() {
        visit("66.249.79.67", GOOGLEBOT, "/", 0);
        assertEquals(Kind.SEARCH, only());
        visits.clear();
        visit("104.28.1.1", GOOGLEBOT, "/", 0);
        assertEquals(Kind.SUSPICIOUS, only());
    }

    @Test public void suspicious() {
        visit("3.3.3.3", "", "/", 0);
        assertEquals(Kind.SUSPICIOUS, only());
        visits.clear();
        for (int i = 0; i < 5; i++) visit("3.3.3.3", CHROME, "/public/stockanalysis/S" + i, i);
        assertEquals(Kind.SUSPICIOUS, only());
        visits.clear();
        for (int i = 0; i < 5; i++) visit("3.3.3.3", CHROME, "/public/stockanalysis/S" + i, i * 20);
        assertEquals(Kind.MAYBE, only());
    }

    @Test public void readsALineBack() {
        Visit v = VisitLogService.parse("2026-12-25 10:00:00\tS\t1.1.1.1\tIN\t/public/stockanalysis/M&M\tgoogle.com\tChrome");
        assertTrue(v.seen);
        assertEquals("/public/stockanalysis/M&M", v.path);
        assertEquals("Chrome", v.agent);
        assertNull(VisitLogService.parse("2026-12-25 10:0"));
    }
}
