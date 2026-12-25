package com.timelineofwealth.service;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/** Formatted text for the research pages: marks, sentences, clean-up, and the checks on translations. */
public class RichTextTest {
    private static List<String> split(String marked) {
        List<String> out = new ArrayList<>();
        StringBuilder joined = new StringBuilder();
        for (RichText p : RichText.parse(marked).sentences()) {
            joined.append(p.text());
            if (!p.text().trim().isEmpty()) out.add(p.marked());
        }
        assertEquals("the parts make up the text", RichText.parse(marked).text(), joined.toString());
        return out;
    }

    @Test public void marksSurviveARoundTrip() {
        for (String s : new String[]{"plain", "a <b>bold</b> word", "<g>up <b>19 percent</b> now</g>", "<g><b>x</b></g><r><b>y</b> z</r>", "<b>a</b><r>b</r>", "margin <5% and >3%"})
            assertEquals(s, RichText.parse(s).marked());
    }

    @Test public void splitsSentencesAndKeepsTheirFormat() {
        List<String> s = split("<g>Loans grow <b>7.5 percent</b>. Dr. Kumar agrees.</g> <r>U.S. rates rise vs. 5% before.</r>\n1) Next");
        assertEquals(4, s.size());
        assertEquals("<g>Loans grow <b>7.5 percent</b>.</g>", s.get(0));
        assertEquals("<g>Dr. Kumar agrees.</g>", s.get(1));
        assertEquals("<r>U.S. rates rise vs. 5% before.</r>", s.get(2));
        assertEquals("1) Next", s.get(3));
    }

    @Test public void replacementsKeepFormatOnTheRightWords() {
        RichText t = RichText.parse("ABC is <b>firm</b>; <r>ABC</r> cuts").replaceAll(Pattern.compile("ABC"), "Broker 1");
        assertEquals("Broker 1 is <b>firm</b>; <r>Broker 1</r> cuts", t.marked());
        assertEquals("<b>x</b>", RichText.parse("(r12)<b>x</b>").replaceAll(Pattern.compile("\\(r\\d+\\)"), "").marked());
    }

    @Test public void refusesTranslationsWithOtherNumbersOrMarks() {
        String en = "<g>Growth of <b>7.5 percent</b> in 2027</g>";
        assertNull(TranslationService.problem(en, "<g>2027 मध्ये <b>7.5 टक्के</b> वाढ</g>"));
        assertNotNull(TranslationService.problem(en, "<g>2027 मध्ये <b>7.6 टक्के</b> वाढ</g>"));
        assertNotNull(TranslationService.problem(en, "<g>2027 मध्ये <b>७.५ टक्के</b> वाढ</g>"));
        assertNotNull(TranslationService.problem(en, "2027 मध्ये <b>7.5 टक्के</b> वाढ"));
        assertNotNull(TranslationService.problem(en, " "));
    }
}
