package com.timelineofwealth.service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A cell's text with the bold and green / red / black font of every character, as formatted in Excel.
 * Text clean-up (broker names etc.) goes through {@link #replaceAll} so the formatting stays on the right words.
 */
final class RichText {
    static final byte BOLD = 1, GREEN = 2, RED = 4;

    private final String text;
    private final byte[] style;   // one entry per character

    RichText(String text, byte[] style) {
        if (text.length() != style.length) throw new IllegalArgumentException("text and style lengths differ");
        this.text = text;
        this.style = style;
    }

    /** all of the text in one format */
    static RichText of(String text, byte style) {
        byte[] s = new byte[text.length()];
        Arrays.fill(s, style);
        return new RichText(text, s);
    }

    String text() { return text; }

    RichText append(RichText o) {
        byte[] s = Arrays.copyOf(style, style.length + o.style.length);
        System.arraycopy(o.style, 0, s, style.length, o.style.length);
        return new RichText(text + o.text, s);
    }

    /** Same result as Matcher.replaceAll; the replacement takes the format of the first character it replaces. */
    RichText replaceAll(Pattern p, String replacement) {
        Matcher m = p.matcher(text);
        StringBuffer out = new StringBuffer();
        byte[] s = new byte[0];
        int last = 0;
        while (m.find()) {
            int from = s.length, kept = m.start() - last;
            m.appendReplacement(out, replacement);
            s = Arrays.copyOf(s, out.length());
            System.arraycopy(style, last, s, from, kept);
            if (m.start() < style.length) Arrays.fill(s, from + kept, s.length, style[m.start()]);
            last = m.end();
        }
        int from = s.length;
        m.appendTail(out);
        s = Arrays.copyOf(s, out.length());
        System.arraycopy(style, last, s, from, style.length - last);
        return new RichText(out.toString(), s);
    }

    /** as String.trim() */
    RichText trim() {
        int a = 0, b = text.length();
        while (a < b && text.charAt(a) <= ' ') a++;
        while (b > a && text.charAt(b - 1) <= ' ') b--;
        return new RichText(text.substring(a, b), Arrays.copyOfRange(style, a, b));
    }

    /** [{t: text, s: "" | "b" | "g" | "r" | "gb" | "rb"}, ...] in reading order; null when nothing is formatted. */
    List<Map<String, String>> runs() {
        boolean any = false;
        for (byte x : style) any |= x != 0;
        if (!any) return null;
        List<Map<String, String>> out = new ArrayList<>();
        for (int i = 0, j; i < style.length; i = j) {
            j = i + 1;
            while (j < style.length && style[j] == style[i]) j++;
            Map<String, String> r = new LinkedHashMap<>();
            r.put("t", text.substring(i, j));
            r.put("s", ((style[i] & GREEN) != 0 ? "g" : (style[i] & RED) != 0 ? "r" : "") + ((style[i] & BOLD) != 0 ? "b" : ""));
            out.add(r);
        }
        return out;
    }

    /** GREEN or RED for a font colour such as "FF00B050"; 0 for black, grey, blue, amber and theme colours. */
    static byte colour(String argb) {
        if (argb == null || !argb.matches("[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8}")) return 0;
        int c = Integer.parseInt(argb.substring(argb.length() - 6), 16), r = c >> 16, g = c >> 8 & 255, b = c & 255;
        if (r > 2 * g && r > 2 * b) return RED;
        return g > r * 1.2 && g > b * 1.2 ? GREEN : 0;
    }
}
