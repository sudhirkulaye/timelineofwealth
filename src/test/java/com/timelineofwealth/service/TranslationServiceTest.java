package com.timelineofwealth.service;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

import static org.junit.Assert.*;

/** The Economy page in Marathi while the English moves on: older complete sections stay, with their date. */
public class TranslationServiceTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private AnalystViewService views;
    private TranslationService service;

    @Before public void setUp() throws Exception {
        tmp.newFolder("mr");
        views = Mockito.mock(AnalystViewService.class);
        service = new TranslationService(views, new TrendsService(new File(tmp.getRoot(), "none.md")), tmp.getRoot());
    }

    private void english(String asOf, String bottom, String... nutshell) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("asOf", asOf);
        e.put("bottomLine", bottom);
        List<Object> l = new ArrayList<>();
        for (int i = 0; i < nutshell.length; i++) {
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("rank", i + 1);
            n.put("headline", nutshell[i]);
            l.add(n);
        }
        e.put("nutshell", l);
        e.put("points", new ArrayList<>());
        e.put("indicators", new ArrayList<>());
        Mockito.when(views.getEconomy()).thenReturn(e);
    }

    /** file name, then pairs of English sentence and translation */
    private void translate(String file, String... pairs) throws Exception {
        StringJoiner j = new StringJoiner(",", "{", "}");
        for (int i = 0; i < pairs.length; i += 2) j.add("\"" + TranslationService.id(pairs[i]) + "\":\"" + pairs[i + 1] + "\"");
        Files.write(new File(tmp.getRoot(), "mr/" + file).toPath(), j.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static List<Object> headlines(Map<String, Object> page) {
        List<Object> out = new ArrayList<>();
        for (Object n : (List<?>) page.get("nutshell")) out.add(((Map<?, ?>) n).get("headline"));
        return out;
    }

    @Test public void lagsBySectionWithItsDate() throws Exception {
        english("31-Dec-26", "Growth is 7 percent.", "Oil falls", "Rates rise");
        assertEquals("no translations yet", "en", service.getEconomy("mr").get("lang"));
        translate("1.json", "Growth is 7 percent.", "वाढ 7 टक्के आहे.", "Oil falls", "तेल घसरले", "Rates rise", "दर वाढले");
        Map<String, Object> p = service.getEconomy("mr");
        assertEquals("mr", p.get("lang"));
        assertEquals("31-Dec-26", p.get("asOf"));

        // next day: new bottom line, and the nutshell items change places with one new item
        english("02-Jan-27", "Growth is 6 percent.", "Rates rise", "Rupee firm");
        p = service.getEconomy("mr");
        assertEquals("वाढ 7 टक्के आहे.", p.get("bottomLine"));
        assertEquals("the old list stays whole", Arrays.asList("तेल घसरले", "दर वाढले"), headlines(p));
        assertEquals(0, p.get("pending"));
        assertEquals("31-Dec-26", ((Map<?, ?>) p.get("updated")).get("mr"));
        assertEquals("02-Jan-27", ((Map<?, ?>) p.get("updated")).get("en"));
        assertEquals("Growth is 6 percent.", service.getEconomy("en").get("bottomLine"));

        // a restart keeps it
        service = new TranslationService(views, new TrendsService(new File(tmp.getRoot(), "none.md")), tmp.getRoot());
        assertEquals("वाढ 7 टक्के आहे.", service.getEconomy("mr").get("bottomLine"));

        // the next run brings it up to date
        translate("2.json", "Growth is 6 percent.", "वाढ 6 टक्के आहे.", "Rupee firm", "रुपया मजबूत");
        p = service.getEconomy("mr");
        assertEquals("वाढ 6 टक्के आहे.", p.get("bottomLine"));
        assertEquals(Arrays.asList("दर वाढले", "रुपया मजबूत"), headlines(p));
        assertEquals("02-Jan-27", p.get("asOf"));
    }

    private void sectors(String asOf, String... nameAndView) {
        List<Object> l = new ArrayList<>();
        for (int i = 0; i < nameAndView.length; i += 2) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("rank", i / 2 + 1);
            s.put("sector", nameAndView[i]);
            s.put("view", nameAndView[i + 1]);
            s.put("details", Collections.singletonList(Collections.singletonMap("text", "Detail of " + asOf)));
            l.add(s);
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("asOf", asOf);
        e.put("sectors", l);
        Mockito.when(views.getSectors()).thenReturn(e);
    }

    @Test public void eachSectorLagsOnItsOwn() throws Exception {
        sectors("31-Dec-2026", "Banks", "Loans grow.", "Cement", "Costs rise.");
        assertEquals("en", service.getSectors("mr").get("lang"));
        translate("1.json", "Banks", "बँका", "Loans grow.", "कर्जे वाढत आहेत.", "Cement", "सिमेंट", "Costs rise.", "खर्च वाढत आहे.", "Costs fall.", "खर्च घटत आहे.");
        assertEquals("31-Dec-2026", service.getSectors("mr").get("asOf"));

        sectors("02-Jan-2027", "Cement", "Costs fall.", "Banks", "Loans slow.");   // changed places; the banks text is not translated
        Map<String, Object> p = service.getSectors("mr");
        Map<?, ?> cement = (Map<?, ?>) ((List<?>) p.get("sectors")).get(0), banks = (Map<?, ?>) ((List<?>) p.get("sectors")).get(1);
        assertEquals("खर्च घटत आहे.", cement.get("view"));
        assertEquals("बँका", banks.get("sector"));
        assertEquals("the older text of the same sector", "कर्जे वाढत आहेत.", banks.get("view"));
        assertEquals("the current rank", 2, banks.get("rank"));
        assertTrue("the current details, in English", banks.get("details").toString().contains("02-Jan-2027"));
        assertEquals("Banks", banks.get("english"));
        assertEquals("31-Dec-2026", p.get("asOf"));
        assertEquals(0, p.get("pending"));
        assertEquals("Loans slow.", ((Map<?, ?>) ((List<?>) service.getSectors("en").get("sectors")).get(1)).get("view"));
    }

    @Test public void neverCompletedSectionMixesInEnglish() throws Exception {
        english("31-Dec-26", "Growth is 7 percent.", "Oil falls", "Rates rise");
        translate("1.json", "Growth is 7 percent.", "वाढ 7 टक्के आहे.", "Oil falls", "तेल घसरले");
        Map<String, Object> p = service.getEconomy("mr");
        assertEquals(Arrays.asList("तेल घसरले", "Rates rise"), headlines(p));
        assertEquals(1, p.get("pending"));
    }
}
