package com.timelineofwealth.apis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import javax.imageio.ImageIO;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Contact form on /public/contactus. A message is appended to a text file (contactus.file, by default
 * C:\ShareFolder\ContactUs\contactus.txt); nothing is emailed and nothing goes to the database.
 *
 * Spam protection: an image captcha kept in the HTTP session (one use, 10 minutes), a hidden "website" field that
 * people never fill, a minimum time between loading the captcha and sending, a JSON-only POST (a form on another
 * site cannot send JSON without a CORS preflight), and at most 5 messages per IP address an hour.
 */
@RestController
public class ContactApi {

    private static final Logger logger = LoggerFactory.getLogger(ContactApi.class);

    private static final String CAPTCHA_CODE = "CONTACT_CAPTCHA_CODE";
    private static final String CAPTCHA_TIME = "CONTACT_CAPTCHA_TIME";
    private static final long CAPTCHA_TTL_MS = 10 * 60 * 1000L;
    private static final long MIN_FILL_MS = 3 * 1000L;
    private static final int MAX_PER_HOUR = 5;
    /** No 0/O, 1/I/L, 2/Z, 5/S, 8/B: easy to read and to type. */
    private static final char[] CAPTCHA_CHARS = "34679ACDEFGHJKMNPQRTUVWXY".toCharArray();

    static final Pattern EMAIL = Pattern.compile(
            "^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
            + "@[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.[A-Za-z]{2,24}$");
    static final Pattern COUNTRY_CODE = Pattern.compile("^\\+[1-9][0-9]{0,3}$");
    static final Pattern INDIAN_MOBILE = Pattern.compile("^[6-9][0-9]{9}$");
    static final Pattern PHONE_DIGITS = Pattern.compile("^[0-9]{6,14}$");

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Deque<Long>> recentByIp = new ConcurrentHashMap<>();
    private final Path contactFile;

    public ContactApi(@Value("${contactus.file:C:\\ShareFolder\\ContactUs\\contactus.txt}") String contactFile) {
        this.contactFile = Paths.get(contactFile);
    }

    /** A new captcha image; each load replaces the code in the session. */
    @RequestMapping(value = "/public/api/contact/captcha", method = RequestMethod.GET)
    public ResponseEntity<byte[]> captcha(HttpSession session) throws IOException {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 6; i++) code.append(CAPTCHA_CHARS[random.nextInt(CAPTCHA_CHARS.length)]);
        session.setAttribute(CAPTCHA_CODE, code.toString());
        session.setAttribute(CAPTCHA_TIME, System.currentTimeMillis());
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore())
                .body(drawCaptcha(code.toString()));
    }

    @RequestMapping(value = "/public/api/contact", method = RequestMethod.POST, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> send(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        HttpSession session = request.getSession(false);
        String ip = request.getRemoteAddr();

        String name = clean(body.get("name"), 100);
        String email = clean(body.get("email"), 254);
        String countryCode = clean(body.get("countryCode"), 5).replace(" ", "");
        String phone = clean(body.get("phone"), 30).replaceAll("[\\s().-]", "");
        String subject = clean(body.get("subject"), 150);
        String message = cleanMultiline(body.get("message"), 5000);
        String captcha = clean(body.get("captcha"), 20).toUpperCase(Locale.ROOT);
        String website = clean(body.get("website"), 200);

        if (name.length() < 2) errors.put("name", "Please enter your name.");
        if (!EMAIL.matcher(email).matches() || email.contains("..")) errors.put("email", "Please enter a valid email address, like name@example.com.");
        if (!COUNTRY_CODE.matcher(countryCode).matches()) {
            errors.put("phone", "Country code should look like +91.");
        } else if ("+91".equals(countryCode) ? !INDIAN_MOBILE.matcher(phone).matches() : !PHONE_DIGITS.matcher(phone).matches()) {
            errors.put("phone", "+91".equals(countryCode)
                    ? "Please enter a 10-digit Indian mobile number."
                    : "Please enter a phone number of 6 to 14 digits.");
        }
        if (subject.length() < 3) errors.put("subject", "Please add a subject.");
        if (message.length() < 10) errors.put("message", "Please write a little more (at least 10 characters).");

        String expected = session == null ? null : (String) session.getAttribute(CAPTCHA_CODE);
        Long issued = session == null ? null : (Long) session.getAttribute(CAPTCHA_TIME);
        long now = System.currentTimeMillis();
        if (expected == null || issued == null || now - issued > CAPTCHA_TTL_MS) {
            errors.put("captcha", "This code has expired or was already used. Please type the new code.");
        } else if (!expected.equals(captcha)) {
            errors.put("captcha", "The code does not match. Please try the new code.");
        }

        if (!errors.isEmpty()) {
            if (errors.containsKey("captcha") && session != null) session.removeAttribute(CAPTCHA_CODE);
            return reply(HttpStatus.BAD_REQUEST, false, "Please check the highlighted fields.", errors);
        }
        // one use per code, whatever happens next
        session.removeAttribute(CAPTCHA_CODE);

        if (!website.isEmpty() || now - issued < MIN_FILL_MS) {
            logger.info("Contact form: dropped likely bot submission from " + ip);
            return reply(HttpStatus.OK, true, "Thank you. Your message has been received.", errors); // say nothing to bots
        }
        if (!allow(ip, now)) {
            return reply(HttpStatus.TOO_MANY_REQUESTS, false, "Too many messages from your network. Please try again in an hour.", errors);
        }

        try {
            save(ZonedDateTime.now(ZoneId.of("Asia/Kolkata")), ip, request.getHeader("User-Agent"),
                    name, email, countryCode + " " + phone, subject, message);
        } catch (IOException e) {
            logger.error("Contact form: could not write " + contactFile, e);
            return reply(HttpStatus.INTERNAL_SERVER_ERROR, false, "Sorry, your message could not be saved. Please try again later.", errors);
        }
        logger.info("Contact form: saved message from " + ip);
        return reply(HttpStatus.OK, true, "Thank you, " + name + ". Your message has been received; I will reply by email or phone.", errors);
    }

    private ResponseEntity<Map<String, Object>> reply(HttpStatus status, boolean ok, String text, Map<String, String> errors) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("message", text);
        out.put("errors", errors);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(out);
    }

    private boolean allow(String ip, long now) {
        Deque<Long> times = recentByIp.computeIfAbsent(ip, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > 3600_000L) times.pollFirst();
            if (times.size() >= MAX_PER_HOUR) return false;
            times.addLast(now);
        }
        if (recentByIp.size() > 10_000) recentByIp.clear(); // keep memory bounded
        return true;
    }

    private synchronized void save(ZonedDateTime at, String ip, String userAgent, String name, String email,
                                   String phone, String subject, String message) throws IOException {
        Path dir = contactFile.getParent();
        if (dir != null) Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder();
        sb.append("==================================================").append(System.lineSeparator());
        sb.append("Received : ").append(at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'IST'"))).append(System.lineSeparator());
        sb.append("Name     : ").append(name).append(System.lineSeparator());
        sb.append("Email    : ").append(email).append(System.lineSeparator());
        sb.append("Phone    : ").append(phone).append(System.lineSeparator());
        sb.append("Subject  : ").append(subject).append(System.lineSeparator());
        sb.append("IP       : ").append(ip).append(System.lineSeparator());
        sb.append("Browser  : ").append(clean(userAgent, 300)).append(System.lineSeparator());
        sb.append("Message  :").append(System.lineSeparator());
        for (String line : message.split("\n", -1)) sb.append("    ").append(line).append(System.lineSeparator());
        sb.append(System.lineSeparator());
        try (Writer w = Files.newBufferedWriter(contactFile, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
            w.write(sb.toString());
        }
    }

    /** One line: control characters removed, spaces collapsed, trimmed, cut to max. */
    private static String clean(Object value, int max) {
        if (value == null) return "";
        String s = String.valueOf(value).replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ").replaceAll("\\s+", " ").trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Several lines: \n kept, other control characters removed, trimmed, cut to max. */
    private static String cleanMultiline(Object value, int max) {
        if (value == null) return "";
        String s = String.valueOf(value).replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").replace('\t', ' ').trim();
        s = s.replaceAll("\n{4,}", "\n\n\n");
        return s.length() > max ? s.substring(0, max) : s;
    }

    private byte[] drawCaptcha(String code) throws IOException {
        int w = 190, h = 60;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0xFFF8F1));
        g.fillRect(0, 0, w, h);
        for (int i = 0; i < 90; i++) { // speckle
            g.setColor(new Color(150 + random.nextInt(80), 130 + random.nextInt(80), 110 + random.nextInt(80)));
            g.fillOval(random.nextInt(w), random.nextInt(h), 2, 2);
        }
        for (int i = 0; i < 5; i++) { // background curves
            g.setColor(new Color(120 + random.nextInt(100), 120 + random.nextInt(100), 140 + random.nextInt(100)));
            g.setStroke(new BasicStroke(1f + random.nextFloat()));
            g.drawArc(random.nextInt(w) - 40, random.nextInt(h) - 30, 80 + random.nextInt(120), 40 + random.nextInt(50),
                    random.nextInt(360), 90 + random.nextInt(180));
        }
        Color[] inks = {new Color(0x12579B), new Color(0x9B1C3A), new Color(0x211D1A), new Color(0x0B7A3E), new Color(0x57504A)};
        int x = 14;
        for (char c : code.toCharArray()) {
            Font f = new Font(Font.SANS_SERIF, Font.BOLD, 29 + random.nextInt(4));
            AffineTransform t = new AffineTransform();
            t.rotate((random.nextDouble() - 0.5) * 0.45);
            t.shear((random.nextDouble() - 0.5) * 0.2, 0);
            g.setFont(f.deriveFont(t));
            g.setColor(inks[random.nextInt(inks.length)]);
            g.drawString(String.valueOf(c), x, 40 + random.nextInt(6));
            x += 26 + random.nextInt(4);
        }
        g.setStroke(new BasicStroke(1.6f)); // strike-through lines
        for (int i = 0; i < 2; i++) {
            g.setColor(inks[random.nextInt(inks.length)]);
            g.drawLine(0, 15 + random.nextInt(30), w, 15 + random.nextInt(30));
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
