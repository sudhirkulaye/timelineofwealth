package com.timelineofwealth.service.visitors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

/**
 * Keeps the visits in one text file a day (visits.folder, by default C:\\ShareFolder\\Visits); nothing goes to the database.
 * Files are deleted after 90 days. Each laptop has its own files.
 */
@Service
public class VisitLogService {

    private static final Logger logger = LoggerFactory.getLogger(VisitLogService.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int KEEP_DAYS = 90;
    /** A flood of requests must not fill the disk. */
    private static final int MAX_LINES_A_DAY = 200_000;

    private final Path folder;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(5000),
            r -> { Thread t = new Thread(r, "visit-log"); t.setDaemon(true); return t; },
            new ThreadPoolExecutor.DiscardPolicy()); // never slows down or fails a page
    private final Map<LocalDate, List<VisitorSorter.Visitor>> finishedDays = new ConcurrentHashMap<>();

    // used by the writer thread only
    private LocalDate writingDay;
    private int lines;
    private boolean failed;

    public VisitLogService(@Value("${visits.folder:C:\\ShareFolder\\Visits}") String folder) {
        this.folder = Paths.get(folder);
    }

    public void record(Visit v) {
        writer.execute(() -> write(v));
    }

    @PreDestroy
    void close() throws InterruptedException {
        writer.shutdown();
        writer.awaitTermination(3, TimeUnit.SECONDS);
    }

    private void write(Visit v) {
        try {
            LocalDate day = v.time.toLocalDate();
            Path file = file(day);
            if (!day.equals(writingDay)) {
                Files.createDirectories(folder);
                try (Stream<String> old = Files.exists(file) ? Files.lines(file, StandardCharsets.UTF_8) : Stream.empty()) {
                    lines = (int) old.count();
                }
                writingDay = day;
                deleteOld(day);
            }
            if (++lines > MAX_LINES_A_DAY) return;
            String line = String.join("\t", v.time.format(TIME), v.seen ? "S" : "V", clean(v.ip, 45), clean(v.country, 2),
                    clean(v.path, 200), clean(v.source, 100), clean(v.agent, 400)) + "\n";
            Files.write(file, line.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            failed = false;
        } catch (IOException | RuntimeException e) {
            if (!failed) logger.error("Visits: could not write to " + folder, e); // once, not for every page
            failed = true;
        }
    }

    private void deleteOld(LocalDate today) throws IOException {
        for (LocalDate d : days()) if (d.isBefore(today.minusDays(KEEP_DAYS))) Files.deleteIfExists(file(d));
    }

    private Path file(LocalDate day) {
        return folder.resolve("visits-" + day + ".txt");
    }

    private TreeSet<LocalDate> days() throws IOException {
        TreeSet<LocalDate> out = new TreeSet<>();
        if (!Files.isDirectory(folder)) return out;
        try (Stream<Path> files = Files.list(folder)) {
            files.map(f -> f.getFileName().toString()).filter(n -> n.matches("visits-\\d{4}-\\d\\d-\\d\\d\\.txt"))
                    .forEach(n -> out.add(LocalDate.parse(n.substring(7, 17))));
        }
        return out;
    }

    static String clean(String s, int max) {
        if (s == null) return "";
        s = s.replaceAll("\\p{Cntrl}", " ").trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Visitors of one day, latest first; empty when nothing was recorded. */
    public List<VisitorSorter.Visitor> visitors(LocalDate day) throws IOException {
        List<VisitorSorter.Visitor> done = finishedDays.get(day);
        if (done != null) return done;
        List<Visit> visits = new ArrayList<>();
        Path file = file(day);
        if (Files.exists(file)) {
            // InputStreamReader replaces broken characters; Files.newBufferedReader would fail on them
            try (BufferedReader r = new BufferedReader(new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) {
                    Visit v = parse(l);
                    if (v != null) visits.add(v);
                }
            }
        }
        List<VisitorSorter.Visitor> out = Collections.unmodifiableList(VisitorSorter.sort(visits));
        if (day.isBefore(LocalDate.now().minusDays(1))) finishedDays.put(day, out); // yesterday may still get a late line
        return out;
    }

    static Visit parse(String line) {
        String[] c = line.split("\t", -1);
        if (c.length != 7) return null;
        try {
            Visit v = new Visit();
            v.time = LocalDateTime.parse(c[0], TIME);
            v.seen = c[1].equals("S");
            v.ip = c[2];
            v.country = c[3];
            v.path = c[4];
            v.source = c[5];
            v.agent = c[6];
            return v;
        } catch (RuntimeException e) {
            return null; // a half-written line
        }
    }

    /** This laptop or the home network. */
    public static boolean isLocal(String ip) {
        return ip.startsWith("127.") || ip.startsWith("192.168.") || ip.startsWith("10.") || ip.matches("172\\.(1[6-9]|2\\d|3[01])\\..*")
                || ip.equals("::1") || ip.equals("0:0:0:0:0:0:0:1") || ip.startsWith("fe80:");
    }
}
