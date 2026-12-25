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

    static RichText fromRuns(List<Map<String, String>> runs) {
        RichText out = of("", (byte) 0);
        for (Map<String, String> r : runs) {
            String s = r.get("s");
            out = out.append(of(r.get("t"), (byte) ((s.contains("b") ? BOLD : 0) | (s.contains("g") ? GREEN : 0) | (s.contains("r") ? RED : 0))));
        }
        return out;
    }

    // ---------- text for translators: "<g>Loans are growing <b>19 percent</b>.</g>" ----------
    static final Pattern MARK = Pattern.compile("</?[grb]>");

    /** the text with its format as marks: g green, r red, b bold (always inside g or r) */
    String marked() {
        StringBuilder b = new StringBuilder();
        int now = 0;
        for (int i = 0; i <= style.length; i++) {
            int next = i < style.length ? style[i] : 0;
            if (next != now) {
                boolean colour = (next & ~BOLD) != (now & ~BOLD);
                if ((now & BOLD) != 0 && (colour || (next & BOLD) == 0)) { b.append("</b>"); now &= ~BOLD; }
                if (colour && now != 0) b.append((now & GREEN) != 0 ? "</g>" : "</r>");
                if (colour && (next & ~BOLD) != 0) b.append((next & GREEN) != 0 ? "<g>" : "<r>");
                if ((next & BOLD) != 0 && (now & BOLD) == 0) b.append("<b>");
                now = next;
            }
            if (i < style.length) b.append(text.charAt(i));
        }
        return b.toString();
    }

    /** reads {@link #marked} text back */
    static RichText parse(String marked) {
        RichText out = of("", (byte) 0);
        Matcher m = MARK.matcher(marked);
        int last = 0, now = 0;
        while (m.find()) {
            out = out.append(of(marked.substring(last, m.start()), (byte) now));
            String k = m.group();
            int bit = k.contains("b") ? BOLD : k.contains("g") ? GREEN : RED;
            now = k.startsWith("</") ? now & ~bit : now | bit;
            last = m.end();
        }
        return out.append(of(marked.substring(last), (byte) now));
    }

    /** the gap between two sentences; "Dr. Kumar", "U.S. rates" and "vs. 5%" are not ends of a sentence */
    private static final Pattern GAP = Pattern.compile(
            "\\s*\\n\\s*|(?<=[.!?])(?<!\\b(?:Dr|Mr|Ms|Mrs|Prof|No|Rs|St|vs|approx|[A-Z])\\.)\\s+(?=[\\p{Lu}\\d₹$~\"'“‘(])");

    /** sentences and the gaps between them, in order: joined together they are this text */
    List<RichText> sentences() {
        List<RichText> out = new ArrayList<>();
        Matcher m = GAP.matcher(text);
        int last = 0;
        while (m.find()) {
            if (m.start() > last) out.add(part(last, m.start()));
            out.add(part(m.start(), m.end()));
            last = m.end();
        }
        if (last < text.length()) out.add(part(last, text.length()));
        return out;
    }
    private RichText part(int a, int b) { return new RichText(text.substring(a, b), Arrays.copyOfRange(style, a, b)); }

    /** GREEN or RED for a font colour such as "FF00B050"; 0 for black, grey, blue, amber and theme colours. */
    static byte colour(String argb) {
        if (argb == null || !argb.matches("[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8}")) return 0;
        int c = Integer.parseInt(argb.substring(argb.length() - 6), 16), r = c >> 16, g = c >> 8 & 255, b = c & 255;
        if (r > 2 * g && r > 2 * b) return RED;
        return g > r * 1.2 && g > b * 1.2 ? GREEN : 0;
    }
}
