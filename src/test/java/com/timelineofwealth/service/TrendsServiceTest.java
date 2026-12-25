package com.timelineofwealth.service;

import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/** The trends tracker as page data, and what must not be published. */
public class TrendsServiceTest {
    private static final List<String> FILE = Arrays.asList(
            "# Macro and market trends tracker", "", "Last updated Dec 24, 2026 · @Someone", "",
            "## How to read this tracker", "", "Returns have to come from earnings. This tracker follows the trends behind that view.", "", "- **Coverage:** news", "",
            "## Top priorities right now", "", "Trends push the same way.", "", "**Global**", "",
            "| # | Trend | Priority | Direction | Latest evidence | Portfolio read |", "| --- | --- | --- | --- | --- | --- |",
            "| G1 | Oil risk | High | Worsening | Brent near $90 | Watch the rupee |", "", "**India**", "",
            "| # | Trend | Priority | Direction | Latest evidence | Portfolio read |", "| --- | --- | --- | --- | --- | --- |",
            "| I1 | Tight money | Medium | Improving | Repo 6.0% | Large banks |", "",
            "### G1. Oil and conflict", "", "No decisive outcome.", "", "- **Oil:** Brent rose (WSJ, 24 Dec).", "", "**Watch:** Brent above $95.", "", "**Retire when:** Brent stays below $80.", "",
            "### Sector read-across for Indian equities", "", "| Sector | Tilt | Driving trends | Names in the news |", "| --- | --- | --- | --- |",
            "| Pharma | Positive | G1, I1 | Laurus (Jefferies upgrade to Buy, up 155%); Poly (new MOSL Buy) |", "",
            "### Upcoming catalysts", "", "| When | Event | Trend |", "| --- | --- | --- |", "| 25 Dec 2026 | Bank credit | I1 |", "",
            "## Change log", "", "| Date | Change |", "| --- | --- |",
            "| 24 Dec 2026 | Oil direction unchanged. GDP removed from catalysts. |", "| 23 Dec 2026 | Older entry. |");

    @Test public void readsTheTracker() {
        Map<String, Object> p = TrendsService.parse(FILE);
        assertEquals("2026-12-24", p.get("asOf"));
        assertEquals("Returns have to come from earnings.", p.get("summary"));
        assertEquals("Oil direction unchanged.", p.get("changed"));
        assertEquals("2026-12-24", p.get("changedOn"));
        List<?> trends = (List<?>) p.get("trends");
        assertEquals(2, trends.size());
        Map<?, ?> g1 = (Map<?, ?>) trends.get(0);
        assertEquals("Oil risk", g1.get("name"));
        assertEquals("Worsening", g1.get("direction"));
        assertEquals("No decisive outcome.", g1.get("summary"));
        assertEquals("Oil and Watch, not Retire when", 2, ((List<?>) g1.get("details")).size());
        assertEquals("India", ((Map<?, ?>) trends.get(1)).get("scope"));
        Map<?, ?> s = (Map<?, ?>) ((List<?>) p.get("sectors")).get(0);
        assertEquals(Arrays.asList("G1", "I1"), s.get("trends"));
        assertEquals("Laurus (up 155%); Poly (new Broker 2 Buy)", s.get("names"));
        assertEquals("Bank credit", ((Map<?, ?>) ((List<?>) p.get("events")).get(0)).get("event"));
        assertFalse(p.toString().contains("Someone"));
    }

    @Test public void leavesOutOtherBrokersRatings() {
        assertEquals("IIFL Finance down 15% in two days (MD confident)", TrendsService.publish("IIFL Finance down 15% in two days after a JPMorgan downgrade (MD confident)"));
        assertEquals("Jubilant (care deal); refrigerants (R-125 duty)", TrendsService.publish("Jubilant (care deal; Equirus Buy); refrigerants (R-125 duty)"));
        assertEquals("Sugar names (Balrampur Chini) benefit.", TrendsService.publish("Sugar names (Elara is bullish for FY28; Balrampur Chini) benefit."));
        assertEquals("Hotels (preferred by Broker 2)", TrendsService.publish("Hotels (preferred by Motilal Oswal)"));
        assertEquals("Oil fell. Demand holds.", TrendsService.publish("Oil fell. Jefferies cut it to Sell. Demand holds."));
        assertEquals("a view on the economy stays", "Barclays cites cheaper oil.", TrendsService.publish("Barclays cites cheaper oil."));
    }
}
