package com.timelineofwealth.service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * FileCopier - one-way folder sync (mirror) between the laptops, chosen from a menu at run time.
 *
 * HOW TO USE: run main(), then pick
 *   1. the SOURCE laptop (copy FROM), 2. the DESTINATION laptop (copy TO), 3. the folder.
 * It scans both sides, shows the plan, and asks before copying and again before deleting.
 * Nothing needs to change in this code: laptops and folders live in property files.
 *
 * SETUP FILES (C:\MyDocuments\03Business\11Property\filecopier\, same on every laptop):
 *   laptops.properties  laptop.<Name>=<Windows computer name>. A laptop is reached as \\<computer>\MyDocuments,
 *                       or as C:\MyDocuments when it is the computer running the program.
 *   folders.properties  folder.<Name>=<path inside MyDocuments>, share.<Name>=<other shared folder>,
 *                       pair.<Name>=<source path>|<destination path>, exclude=<patterns>.
 *
 * LOCAL FILES (C:\temp, separate on each laptop, never synced):
 *   FileCopier.log         every run appended (rotated to FileCopier.old.log past 20 MB)
 *   FileCopierState\*.txt  which files were in sync after the last run, per laptop pair. Used to tell a file
 *                          DELETED on the source (delete it on the destination too) from a file CREATED on the
 *                          destination (keep it, never deleted without a separate "yes").
 *
 * RULES
 *   - new on source                     -> copied
 *   - source newer than destination     -> replaced
 *   - destination newer than source     -> CONFLICT: listed under ATTENTION; at the very end you choose
 *                                          D (destination -> source), S (source -> destination),
 *                                          P (per file) or Enter (leave them)
 *   - same time (within 2 s)            -> in sync (listed under ATTENTION if the sizes differ)
 *   - only on destination, was synced before    -> deleted after "yes"  (deleted on source)
 *   - only on destination, never synced before  -> probably new work there: you choose C (copy to the source),
 *                                                  DELETE (delete on the destination), P (per item) or Enter (leave)
 *   - a folder that cannot be read      -> nothing under it is deleted, and the sync history is not updated
 *   Copies go to <name>.fctmp first and are renamed when complete, so a broken network copy never leaves a
 *   half file that looks newer than the source. A .fctmp left behind by an interrupted run is removed by
 *   the next run. If a copy fails and the other laptop no longer answers, the run stops: no more copies,
 *   no deletes; run it again when the connection is back and it continues with what is left.
 */
public class FileCopier {

    // =========================================================================
    //  FIXED SETTINGS
    // =========================================================================

    /** Local, laptop-specific folder for the log and the sync history (-Dfilecopier.temp=... to test). */
    private static final String TEMP_DIR  = System.getProperty("filecopier.temp", "C:\\temp");
    private static final String LOG_FILE  = TEMP_DIR + File.separator + "FileCopier.log";
    private static final String STATE_DIR = TEMP_DIR + File.separator + "FileCopierState";

    private static final long   SAME_TIME_MS       = 2000;               // FAT / some NAS keep 2 s resolution
    private static final long   LOG_ROTATE_BYTES   = 20L * 1024 * 1024;
    private static final String TMP_SUFFIX         = ".fctmp";
    private static final int    CONSOLE_LIST_LIMIT = 200;               // full lists always go to the log

    private static final DateTimeFormatter FMT       = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FMT_SHORT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    // =========================================================================
    //  CONFIG (from 11Property\filecopier)
    // =========================================================================

    private static String localRoot = "C:\\MyDocuments";
    private static String shareName = "MyDocuments";
    private static final LinkedHashMap<String, String> laptops = new LinkedHashMap<>();   // name -> computer
    private static final List<String[]> folders = new ArrayList<>();   // [kind folder|share, name, value]
    private static final List<String[]> pairs   = new ArrayList<>();   // [name, src, dst]
    private static final List<Pattern> nameExcludes = new ArrayList<>();
    private static final List<Pattern> pathExcludes = new ArrayList<>();

    // =========================================================================
    //  THE RUN
    // =========================================================================

    private static String thisComputer = "";
    private static String runTitle;
    private static Path   srcRoot, dstRoot;
    private static String stateFile;            // C:\temp\FileCopierState\<key>.txt
    private static String statePrefix = "";     // lower case, "" or ends with "\" (folder inside MyDocuments)
    private static final Set<String> lastSynced = new HashSet<>();
    private static boolean hasHistory;

    private static final class Item {
        final String rel; final Path src, dst; final long srcMs, dstMs; final String note;
        Item(String rel, Path src, Path dst, long srcMs, long dstMs, String note) {
            this.rel = rel; this.src = src; this.dst = dst; this.srcMs = srcMs; this.dstMs = dstMs; this.note = note;
        }
        boolean isFolder() { return rel.endsWith("\\"); }
    }

    private static final class Entry {
        final String name; final Path path; final boolean dir, link; final long size, ms;
        Entry(String name, Path path, BasicFileAttributes a) {
            this.name = name; this.path = path;
            this.link = a.isSymbolicLink() || a.isOther();     // junctions show up as "other" on Windows
            this.dir = a.isDirectory(); this.size = a.size(); this.ms = a.lastModifiedTime().toMillis();
        }
    }

    // plan
    private static final List<Item>   newFolders     = new ArrayList<>();
    private static final List<Item>   newFiles       = new ArrayList<>();
    private static final List<Item>   replaceFiles   = new ArrayList<>();
    private static final List<Item>   attention      = new ArrayList<>();
    private static final List<Item>   conflicts      = new ArrayList<>();   // file on both sides, destination newer
                                                                            // (or same time, other size): can be overridden
    private static final List<Item>   deleteKnown    = new ArrayList<>();   // deleted on source since last sync
    private static final List<Item>   deleteUnknown  = new ArrayList<>();   // only on destination, never synced
    private static final List<String> readErrors     = new ArrayList<>();
    private static final List<Path>   tmpLeftovers   = new ArrayList<>();   // <name>.fctmp on the destination

    private static boolean networkLost;     // source or destination stopped answering: stop, delete nothing
    private static Path    lostRoot;
    private static final Set<String>  inSyncKeys     = new HashSet<>();     // on both sides after this run
    private static final Set<String>  extraSynced    = new HashSet<>();     // destination-only items copied to source

    private static final Scanner in = new Scanner(System.in);

    // =========================================================================
    //  MAIN
    // =========================================================================

    public static void main(String[] args) throws IOException {
        Files.createDirectories(Paths.get(TEMP_DIR));
        rotateLog();
        String env = System.getenv("COMPUTERNAME");
        thisComputer = env == null ? "" : env.trim();

        if (!loadConfig()) return;
        if (!chooseRun()) { print("Nothing chosen. Bye."); return; }
        loadHistory();

        String header = "\n=================================================" +
                "\n FileCopier  : " + runTitle +
                "\n Run Time    : " + LocalDateTime.now().format(FMT) + "   on " + thisComputer +
                "\n Source      : " + srcRoot +
                "\n Destination : " + dstRoot +
                "\n History     : " + stateFile + (hasHistory ? "" : "  (none yet - first sync of this pair)") +
                "\n=================================================";
        print(header); log(header);

        if (!checkRoots()) return;

        print("\nScanning... (nothing is changed yet)");
        long t0 = System.currentTimeMillis();
        if (Files.isDirectory(dstRoot)) compare(srcRoot, dstRoot, "");
        else addNewFolder(srcRoot, dstRoot, "");       // whole destination folder is new
        print("Scan took " + (System.currentTimeMillis() - t0) / 1000 + " s.");

        String plan = buildPlan();
        printLimited(plan); log(plan);

        // ── Leftover temp files from an interrupted earlier copy: ours, removed without asking ──
        if (!tmpLeftovers.isEmpty()) {
            int n = 0;
            for (Path p : tmpLeftovers) {
                try { clearReadOnly(p); Files.deleteIfExists(p); n++; log("  Removed leftover: " + p); }
                catch (IOException e) { report("  Could not remove leftover " + p + " - " + e); }
            }
            report("Removed " + n + " of " + tmpLeftovers.size() + " leftover " + TMP_SUFFIX + " file(s).");
        }

        // ── Copy / replace ───────────────────────────────────────────────────
        int copied = 0, replaced = 0, tried = 0;
        Set<String> copiedKeys = new HashSet<>();
        // a replaced file is on both sides whether or not its copy worked
        for (Item f : replaceFiles) copiedKeys.add(key(f.rel));
        if (newFiles.size() + replaceFiles.size() + newFolders.size() > 0) {
            if (yes("\nCopy " + newFiles.size() + " new file(s), create " + newFolders.size()
                    + " folder(s) and replace " + replaceFiles.size() + " older file(s) on the destination?")) {
                for (Item f : newFolders) {
                    if (networkLost) break;
                    try { Files.createDirectories(f.dst); copiedKeys.add(key(f.rel)); }
                    catch (IOException e) { report("  ERROR creating folder " + f.rel + " - " + e); checkStillReachable(); }
                }
                for (Item f : newFiles) {
                    if (networkLost) break;
                    tried++;
                    if (copyFile(f, "Copied  ")) { copied++; copiedKeys.add(key(f.rel)); }
                }
                for (Item f : replaceFiles) {
                    if (networkLost) break;
                    tried++;
                    if (copyFile(f, "Replaced")) replaced++;
                }
                report("Copied " + copied + " of " + newFiles.size() + " new, replaced "
                        + replaced + " of " + replaceFiles.size() + "."
                        + (networkLost ? "  " + (newFiles.size() + replaceFiles.size() - tried) + " not tried (connection lost)." : ""));
            } else {
                report("Copy / replace skipped.");
            }
        }

        // ── Delete ───────────────────────────────────────────────────────────
        Set<String> notDeleted = new HashSet<>();     // known deletions that were declined or failed
        if (networkLost) {
            for (Item d : deleteKnown) notDeleted.add(key(d.rel));
            if (deleteKnown.size() + deleteUnknown.size() > 0)
                report("Deletion step skipped (connection lost).");
        } else {
            if (!deleteKnown.isEmpty()) {
                if (yes("\nDelete the " + deleteKnown.size()
                        + " item(s) on the destination that were DELETED on the source since the last sync?"))
                    notDeleted.addAll(deleteAll(deleteKnown));
                else { report("Deletion of " + deleteKnown.size() + " item(s) skipped."); for (Item d : deleteKnown) notDeleted.add(key(d.rel)); }
            }
            if (!deleteUnknown.isEmpty() && !networkLost) resolveDestinationOnly();
        }

        // ── Last: CONFLICT files only (on both sides, destination newer or same time / other size) ──
        int resolved = resolveConflicts();

        // ── Remember what is in sync ─────────────────────────────────────────
        saveHistory(copiedKeys, notDeleted);

        String end = networkLost
                ? "\nSTOPPED: connection to " + lostRoot + " was lost. Nothing is damaged - run again when it is back;"
                  + "\nit continues with the files that were not copied."
                : "\nDone. " + (attention.size() - resolved) + " item(s) need attention"
                  + (attention.size() == resolved ? "." : " (listed above and in " + LOG_FILE + ").");
        print(end); log(end);
    }

    /**
     * Items only on the destination that were never synced: probably NEW work done on the destination.
     *   C      = copy them to the SOURCE (so both laptops have them)
     *   DELETE = delete them on the destination
     *   P      = choose per file / top folder
     *   Enter  = leave them
     */
    private static void resolveDestinationOnly() {
        // group by top item: a destination-only folder is offered as one item with everything inside it
        LinkedHashMap<String, List<Item>> groups = new LinkedHashMap<>();
        List<Item> folderItems = new ArrayList<>();
        for (Item it : deleteUnknown) if (it.isFolder()) folderItems.add(it);
        for (Item it : deleteUnknown) {
            String top = it.rel;
            for (Item f : folderItems)
                if (it.rel.startsWith(f.rel) && f.rel.length() < top.length()) top = f.rel;   // outermost folder
            List<Item> g = groups.get(top);
            if (g == null) { g = new ArrayList<>(); groups.put(top, g); }
            g.add(it);
        }

        print("\n================ ONLY ON DESTINATION ================");
        print(deleteUnknown.size() + " item(s) exist ONLY on the destination and were never synced before"
                + (hasHistory ? "" : " (no history yet for this pair)") + ".\nThey may be NEW work done on the destination laptop:");
        int i = 0;
        for (Map.Entry<String, List<Item>> g : groups.entrySet())
            print(String.format("  %3d. %s%s", ++i, g.getKey(),
                    g.getKey().endsWith("\\") ? "   (folder, " + (g.getValue().size() - 1) + " item(s) inside)" : ""));
        print("What do you want to do with them?"
                + "\n  C      = COPY them to the SOURCE (keep them on both laptops)"
                + "\n  DELETE = delete them on the destination"
                + "\n  P      = pick C / DELETE for each one"
                + "\n  Enter  = leave them as they are");
        String a = ask("Choose C, DELETE, P or Enter: ").toUpperCase();

        List<Item> toSource = new ArrayList<>(), toDelete = new ArrayList<>();
        for (Map.Entry<String, List<Item>> g : groups.entrySet()) {
            String x = a;
            if (a.equals("P")) x = ask("  " + g.getKey() + "   C / DELETE / Enter=leave: ").toUpperCase();
            if (x.equals("C")) toSource.addAll(g.getValue());
            else if (x.equals("DELETE")) toDelete.addAll(g.getValue());
        }
        if (toSource.isEmpty() && toDelete.isEmpty()) { report("Kept " + deleteUnknown.size() + " destination-only item(s)."); return; }

        if (!toSource.isEmpty()) {
            int done = 0, files = 0;
            for (Item it : toSource) {                   // folders first, so empty folders come across too
                if (networkLost || !it.isFolder()) continue;
                try { Files.createDirectories(srcRoot.resolve(trimSlash(it.rel))); extraSynced.add(key(it.rel)); }
                catch (IOException e) { report("  ERROR creating folder on source " + it.rel + " - " + e); checkStillReachable(); }
            }
            for (Item it : toSource) {
                if (networkLost || it.isFolder()) continue;
                files++;
                Item back = new Item(it.rel, it.dst, srcRoot.resolve(it.rel), it.dstMs, 0, null);
                if (copyFile(back, "Dest -> Source")) { done++; extraSynced.add(key(it.rel)); }
            }
            report("Copied " + done + " of " + files + " destination-only file(s) to the source.");
        }
        if (!toDelete.isEmpty() && !networkLost) deleteAll(toDelete);
    }

    /**
     * Asked at the very end, for conflict files only: which copy wins?
     *   D = destination -> source (the newer destination file is copied back to the source)
     *   S = source -> destination (the older source file overwrites the destination)
     *   P = choose per file, Enter = leave both as they are.
     * Returns how many conflicts were settled.
     */
    private static int resolveConflicts() {
        if (conflicts.isEmpty() || networkLost) return 0;
        print("\n================ CONFLICTS ================");
        print(conflicts.size() + " file(s) are on both sides but the DESTINATION copy is newer"
                + " (or has the same time and another size):");
        for (int i = 0; i < conflicts.size(); i++) {
            Item c = conflicts.get(i);
            print(String.format("  %3d. %s   [src %s  dst %s]", i + 1, c.rel, msToDate(c.srcMs), msToDate(c.dstMs)));
        }
        print("What do you want to do with them?"
                + "\n  D = copy DESTINATION -> SOURCE  (keep the newer destination copy on both laptops)"
                + "\n  S = copy SOURCE -> DESTINATION  (overwrite the destination with the older source copy)"
                + "\n  P = pick D / S for each file"
                + "\n  Enter = leave them as they are");
        String a = ask("Choose D, S, P or Enter: ").toUpperCase();

        List<Item> toSource = new ArrayList<>(), toDest = new ArrayList<>();
        if (a.equals("D")) toSource.addAll(conflicts);
        else if (a.equals("S")) toDest.addAll(conflicts);
        else if (a.equals("P")) {
            for (Item c : conflicts) {
                String x = ask("  " + c.rel + "  [src " + msToDate(c.srcMs) + "  dst " + msToDate(c.dstMs)
                        + "]  D / S / Enter=leave: ").toUpperCase();
                if (x.equals("D")) toSource.add(c);
                else if (x.equals("S")) toDest.add(c);
            }
        }
        if (toSource.isEmpty() && toDest.isEmpty()) {
            report("Conflicts left as they are (" + conflicts.size() + ").");
            return 0;
        }
        int done = 0;
        for (Item c : toSource) {
            if (networkLost) break;
            if (copyFile(new Item(c.rel, c.dst, c.src, c.dstMs, c.srcMs, null), "Dest -> Source")) done++;
        }
        for (Item c : toDest) {
            if (networkLost) break;
            if (copyFile(c, "Source -> Dest")) done++;
        }
        report("Conflicts: " + done + " of " + (toSource.size() + toDest.size()) + " copied ("
                + toSource.size() + " destination -> source, " + toDest.size() + " source -> destination).");
        return done;
    }

    // =========================================================================
    //  CONFIG
    // =========================================================================

    private static boolean loadConfig() {
        String lapFile = ConfigFiles.fileCopierLaptops();
        String folFile = ConfigFiles.fileCopierFolders();
        List<String[]> lap = readKeyValues(lapFile), fol = readKeyValues(folFile);
        if (lap == null || fol == null) return false;

        for (String[] kv : lap) {
            String k = kv[0], v = kv[1];
            if (k.equalsIgnoreCase("localRoot"))      localRoot = trimSlash(v);
            else if (k.equalsIgnoreCase("shareName")) shareName = trimSlash(v);
            else if (k.startsWith("laptop."))         laptops.put(k.substring(7).trim(), v.replace("\\", "").trim());
            else print("Warning: unknown line in " + lapFile + ": " + k);
        }
        nameExcludes.add(glob("*" + TMP_SUFFIX));
        for (String[] kv : fol) {
            String k = kv[0], v = kv[1];
            if (k.startsWith("folder."))      folders.add(new String[]{"folder", k.substring(7).trim(), trimSlash(v.replace('/', '\\'))});
            else if (k.startsWith("share."))  folders.add(new String[]{"share",  k.substring(6).trim(), trimSlash(v.replace('/', '\\'))});
            else if (k.startsWith("pair.")) {
                String[] sd = v.split("\\|");
                if (sd.length != 2) { print("Warning: pair needs source|destination: " + k); continue; }
                pairs.add(new String[]{k.substring(5).trim(), trimSlash(sd[0].trim()), trimSlash(sd[1].trim())});
            } else if (k.equalsIgnoreCase("exclude")) {
                for (String p : v.split(";")) {
                    p = trimSlash(p.trim().replace('/', '\\'));
                    if (p.isEmpty()) continue;
                    (p.contains("\\") ? pathExcludes : nameExcludes).add(glob(p));
                }
            } else print("Warning: unknown line in " + folFile + ": " + k);
        }
        if (laptops.size() < 2 && pairs.isEmpty()) {
            print("ERROR: " + lapFile + " needs at least two laptop.<Name>=<computer name> lines.");
            return false;
        }
        return true;
    }

    /** key=value lines in file order; # comments; backslashes are kept as written (not java.util.Properties). */
    private static List<String[]> readKeyValues(String file) {
        List<String[]> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(Paths.get(file), StandardCharsets.UTF_8)) {
                line = line.trim();
                if (line.startsWith("\uFEFF")) line = line.substring(1);
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq < 0) { print("Warning: no '=' in line, ignored: " + line + "  (" + file + ")"); continue; }
                out.add(new String[]{line.substring(0, eq).trim(), line.substring(eq + 1).trim()});
            }
            return out;
        } catch (IOException e) {
            print("ERROR: cannot read " + file + " - " + e);
            return null;
        }
    }

    // =========================================================================
    //  MENU
    // =========================================================================

    private static boolean chooseRun() {
        List<String> names = new ArrayList<>(laptops.keySet());
        print("\nFileCopier - this computer is " + thisComputer);

        // ── Source ───────────────────────────────────────────────────────────
        print("\nSOURCE laptop (copy FROM):");
        for (int i = 0; i < names.size(); i++) print("  " + (i + 1) + ". " + laptopLine(names.get(i)));
        if (!pairs.isEmpty()) print("  P. Fixed folder pair (pair. lines in folders.properties)");
        String a = askChoice("Choose source (Q to quit): ", names.size(), !pairs.isEmpty());
        if (a == null) return false;
        if (a.equals("P")) return choosePair();
        String src = names.get(Integer.parseInt(a) - 1);

        // ── Destination ──────────────────────────────────────────────────────
        List<String> others = new ArrayList<>(names);
        others.remove(src);
        print("\nDESTINATION laptop (copy TO):");
        for (int i = 0; i < others.size(); i++) print("  " + (i + 1) + ". " + laptopLine(others.get(i)));
        a = askChoice("Choose destination (Q to quit): ", others.size(), false);
        if (a == null) return false;
        String dst = others.get(Integer.parseInt(a) - 1);

        // ── Folder ───────────────────────────────────────────────────────────
        print("\nFOLDER to sync:");
        for (int i = 0; i < folders.size(); i++) {
            String[] f = folders.get(i);
            String where = f[0].equals("share") ? "\\\\<laptop>\\" + f[2]
                    : (f[2].isEmpty() ? shareName + " (everything)" : shareName + "\\" + f[2]);
            print(String.format("  %2d. %-22s %s", i + 1, f[1], where));
        }
        print("   C. Type a folder path inside " + shareName);
        String kind, name, value;
        while (true) {
            String c = ask("Choose folder (Q to quit): ").toUpperCase();
            if (c.isEmpty() || c.equals("Q")) return false;
            if (c.equals("C")) {
                value = trimSlash(ask("Path inside " + shareName + " (e.g. 03Business\\03DailyData): ").replace('/', '\\'));
                kind = "folder"; name = value.isEmpty() ? "everything" : value;
                break;
            }
            int n = toInt(c);
            if (n >= 1 && n <= folders.size()) { String[] f = folders.get(n - 1); kind = f[0]; name = f[1]; value = f[2]; break; }
            print("  Please enter 1-" + folders.size() + ", C or Q.");
        }

        String pairKey = src.compareToIgnoreCase(dst) < 0 ? src + "_" + dst : dst + "_" + src;
        if (kind.equals("share")) {
            srcRoot = Paths.get("\\\\" + laptops.get(src) + "\\" + value);
            dstRoot = Paths.get("\\\\" + laptops.get(dst) + "\\" + value);
            stateFile = stateFileFor("share_" + value + "_" + pairKey);
            statePrefix = "";
        } else {
            srcRoot = Paths.get(join(laptopRoot(src), value));
            dstRoot = Paths.get(join(laptopRoot(dst), value));
            // one history per laptop pair for all of MyDocuments; a sub-folder run updates only its part
            stateFile = stateFileFor(shareName + "_" + pairKey);
            statePrefix = value.isEmpty() ? "" : value.toLowerCase() + "\\";
        }
        runTitle = src + " -> " + dst + "  |  " + name;
        return true;
    }

    private static boolean choosePair() {
        print("\nFIXED FOLDER PAIRS:");
        for (int i = 0; i < pairs.size(); i++) {
            String[] p = pairs.get(i);
            print("  " + (i + 1) + ". " + p[0] + "\n       " + p[1] + "\n    -> " + p[2]);
        }
        String a = askChoice("Choose pair (Q to quit): ", pairs.size(), false);
        if (a == null) return false;
        String[] p = pairs.get(Integer.parseInt(a) - 1);
        srcRoot = Paths.get(p[1]);
        dstRoot = Paths.get(p[2]);
        stateFile = stateFileFor("pair_" + p[0]);
        statePrefix = "";
        runTitle = "pair " + p[0];
        return true;
    }

    private static String laptopLine(String name) {
        String host = laptops.get(name);
        return String.format("%-8s %-18s %s", name, host, isLocal(host) ? "(this computer: " + localRoot + ")" : "\\\\" + host + "\\" + shareName);
    }

    private static String laptopRoot(String name) {
        String host = laptops.get(name);
        return isLocal(host) ? localRoot : "\\\\" + host + "\\" + shareName;
    }

    private static boolean isLocal(String host) { return host.equalsIgnoreCase(thisComputer); }

    /** returns "1".."max", "P" (when allowed) or null for quit */
    private static String askChoice(String q, int max, boolean allowP) {
        while (true) {
            String a = ask(q).toUpperCase();
            if (a.isEmpty() || a.equals("Q")) return null;
            if (allowP && a.equals("P")) return "P";
            int n = toInt(a);
            if (n >= 1 && n <= max) return String.valueOf(n);
            print("  Please enter 1-" + max + (allowP ? ", P" : "") + " or Q.");
        }
    }

    private static boolean checkRoots() {
        if (!Files.isDirectory(srcRoot)) {
            report("ERROR: source folder not found / laptop not reachable: " + srcRoot);
            return false;
        }
        if (!Files.isDirectory(dstRoot)) {
            Path parent = dstRoot.getParent();
            if (parent == null || !Files.isDirectory(parent)) {
                report("ERROR: destination not found / laptop not reachable: " + dstRoot);
                return false;
            }
            report("Destination folder does not exist yet - it will be created: " + dstRoot);
        }
        if (srcRoot.toAbsolutePath().normalize().toString().equalsIgnoreCase(dstRoot.toAbsolutePath().normalize().toString())) {
            report("ERROR: source and destination are the same folder.");
            return false;
        }
        return true;
    }

    // =========================================================================
    //  SCAN
    // =========================================================================

    /** Both folders exist: compare their contents. rel = path below the roots ("" or ends with "\"). */
    private static void compare(Path src, Path dst, String rel) {
        Map<String, Entry> s = list(src), d = list(dst);
        if (s == null || d == null) return;       // unreadable: change nothing below here

        for (Entry se : s.values()) {
            String r = rel + se.name;
            if (excluded(se.name, r)) continue;
            if (se.link) { attention.add(new Item(r, se.path, null, se.ms, 0, "link / junction on source - skipped")); continue; }
            Entry de = d.get(lc(se.name));
            if (de != null && de.link) { attention.add(new Item(r, se.path, de.path, se.ms, de.ms, "link / junction on destination - skipped")); continue; }

            if (se.dir) {
                if (de == null)       addNewFolder(se.path, dst.resolve(se.name), r + "\\");
                else if (!de.dir)     attention.add(new Item(r, se.path, de.path, se.ms, de.ms, "folder on source, FILE on destination - skipped"));
                else                  { inSyncKeys.add(key(r + "\\")); compare(se.path, de.path, r + "\\"); }
                continue;
            }
            if (de == null)           { newFiles.add(new Item(r, se.path, dst.resolve(se.name), se.ms, 0, null)); continue; }
            if (de.dir)               { attention.add(new Item(r, se.path, de.path, se.ms, de.ms, "file on source, FOLDER on destination - skipped")); continue; }

            long diff = se.ms - de.ms;
            if (Math.abs(diff) <= SAME_TIME_MS) {
                inSyncKeys.add(key(r));
                if (se.size != de.size) {
                    Item c = new Item(r, se.path, de.path, se.ms, de.ms,
                            "same time but different size (" + se.size + " vs " + de.size + " bytes) - check manually");
                    attention.add(c); conflicts.add(c);
                }
            } else if (diff > 0) {
                replaceFiles.add(new Item(r, se.path, de.path, se.ms, de.ms, null));
            } else {
                inSyncKeys.add(key(r));
                Item c = new Item(r, se.path, de.path, se.ms, de.ms, "destination is NEWER - not replaced");
                attention.add(c); conflicts.add(c);
            }
        }

        for (Entry de : d.values()) {
            if (isLeftover(de)) { tmpLeftovers.add(de.path); continue; }
            if (s.containsKey(lc(de.name))) continue;
            if (excluded(de.name, rel + de.name) || de.link) continue;
            collectDestinationOnly(de, rel + de.name + (de.dir ? "\\" : ""));
        }
    }

    /** A source folder missing on the destination: everything in it is new. */
    private static void addNewFolder(Path src, Path dst, String rel) {
        Map<String, Entry> s = list(src);
        if (s == null) return;
        if (!rel.isEmpty()) newFolders.add(new Item(rel, src, dst, 0, 0, null));
        else newFolders.add(new Item("\\", src, dst, 0, 0, null));     // the destination root itself
        for (Entry se : s.values()) {
            String r = rel + se.name;
            if (excluded(se.name, r)) continue;
            if (se.link) { attention.add(new Item(r, se.path, null, se.ms, 0, "link / junction on source - skipped")); continue; }
            if (se.dir) addNewFolder(se.path, dst.resolve(se.name), r + "\\");
            else newFiles.add(new Item(r, se.path, dst.resolve(se.name), se.ms, 0, null));
        }
    }

    /** Only on the destination. Children first, so folders come after their contents when deleting. */
    private static void collectDestinationOnly(Entry de, String rel) {
        if (de.dir) {
            Map<String, Entry> d = list(de.path);
            if (d == null) return;      // cannot see inside: do not offer to delete it
            for (Entry c : d.values()) {
                if (isLeftover(c)) { tmpLeftovers.add(c.path); continue; }
                if (excluded(c.name, rel + c.name) || c.link) continue;
                collectDestinationOnly(c, rel + c.name + (c.dir ? "\\" : ""));
            }
        }
        Item it = new Item(rel, null, de.path, 0, de.ms, null);
        if (lastSynced.contains(key(rel))) deleteKnown.add(it);
        else deleteUnknown.add(it);
    }

    /** A half copy left on the destination when an earlier run was interrupted. */
    private static boolean isLeftover(Entry e) {
        return !e.dir && !e.link && lc(e.name).endsWith(TMP_SUFFIX);
    }

    /** Folder listing keyed by lower-case name (Windows names ignore case); null when it cannot be read. */
    private static Map<String, Entry> list(Path dir) {
        Map<String, Entry> m = new LinkedHashMap<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    String n = p.getFileName().toString();
                    m.put(lc(n), new Entry(n, p, a));
                } catch (IOException e) {
                    readErrors.add(p + " - " + e);
                    return null;      // one unreadable entry makes the whole folder untrusted
                }
            }
            return m;
        } catch (IOException | DirectoryIteratorException e) {
            readErrors.add(dir + " - " + e);
            return null;
        }
    }

    // =========================================================================
    //  PLAN
    // =========================================================================

    private static String buildPlan() {
        StringBuilder sb = new StringBuilder("\n================ PLAN ================\n");
        List<Item> realNewFolders = new ArrayList<>();
        for (Item f : newFolders) if (!f.rel.equals("\\")) realNewFolders.add(f);

        section(sb, "NEW folders to create", realNewFolders, "+", false);
        section(sb, "NEW files to copy", newFiles, "+", false);
        section(sb, "OLDER files to replace (source is newer)", replaceFiles, "~", true);
        section(sb, "DELETED on source since last sync -> delete on destination", deleteKnown, "-", false);
        section(sb, "ONLY on destination, never synced (you choose at the end: copy to source, delete or leave)", deleteUnknown, "?", false);
        section(sb, "ATTENTION - nothing done", attention, "!", true);
        if (!tmpLeftovers.isEmpty()) {
            sb.append("\nLEFTOVER half copies from an interrupted run (removed automatically): ")
              .append(tmpLeftovers.size()).append("\n");
            for (Path p : tmpLeftovers) sb.append("  x ").append(p).append("\n");
        }
        if (!readErrors.isEmpty()) {
            sb.append("\nCOULD NOT READ (nothing under these is deleted; sync history not updated): ")
              .append(readErrors.size()).append("\n");
            for (String e : readErrors) sb.append("  x ").append(e).append("\n");
        }
        sb.append("\n======================================\n");
        sb.append(String.format("Summary: %d new folder(s), %d new file(s), %d to replace, %d deleted on source, "
                        + "%d only on destination, %d attention, %d read error(s)%n",
                realNewFolders.size(), newFiles.size(), replaceFiles.size(), deleteKnown.size(),
                deleteUnknown.size(), attention.size(), readErrors.size()));
        return sb.toString();
    }

    private static void section(StringBuilder sb, String title, List<Item> items, String mark, boolean dates) {
        if (items.isEmpty()) return;
        sb.append("\n").append(title).append(": ").append(items.size()).append("\n");
        for (Item it : items) {
            sb.append("  ").append(mark).append(" ").append(it.rel);
            if (dates && it.srcMs > 0)
                sb.append("   [src ").append(msToDate(it.srcMs)).append("  dst ").append(msToDate(it.dstMs)).append("]");
            if (it.note != null) sb.append("   ").append(it.note);
            sb.append("\n");
        }
    }

    // =========================================================================
    //  ACTIONS
    // =========================================================================

    /** Copy to <name>.fctmp, then rename over the target: an interrupted copy never leaves a half file. */
    private static boolean copyFile(Item f, String label) {
        Path tmp = f.dst.resolveSibling(f.dst.getFileName().toString() + TMP_SUFFIX);
        try {
            Files.createDirectories(f.dst.getParent());
            Files.copy(f.src, tmp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            clearReadOnly(tmp);
            if (Files.exists(f.dst)) clearReadOnly(f.dst);
            Files.move(tmp, f.dst, StandardCopyOption.REPLACE_EXISTING);
            log("  " + label + ": " + f.rel);
            print("  " + label + ": " + f.rel);
            return true;
        } catch (IOException e) {
            report("  ERROR " + label.trim() + ": " + f.rel + " - " + e);
            try { Files.deleteIfExists(tmp); } catch (IOException ignore) { }   // if not, the next run removes it
            checkStillReachable();
            return false;
        }
    }

    /**
     * After an error: is it just this file (open in Excel, access denied) or is the other laptop gone?
     * If the source or destination drive / share no longer answers, stop: no more copies, no deletes.
     */
    private static void checkStillReachable() {
        for (Path root : new Path[]{ srcRoot.getRoot(), dstRoot.getRoot() }) {
            if (root != null && !Files.isDirectory(root)) {
                networkLost = true;
                lostRoot = root;
                report("\n  *** " + root + " is not reachable any more - stopping. ***");
                return;
            }
        }
    }

    /** Deletes files first, then folders that are now empty. Returns the keys of items NOT deleted. */
    private static Set<String> deleteAll(List<Item> items) {
        Set<String> kept = new HashSet<>();
        int n = 0;
        for (Item it : items) {
            if (it.isFolder()) continue;
            if (networkLost) { kept.add(key(it.rel)); continue; }
            try { clearReadOnly(it.dst); Files.deleteIfExists(it.dst); n++; log("  Deleted file  : " + it.rel); }
            catch (IOException e) { kept.add(key(it.rel)); report("  FAILED to delete " + it.rel + " - " + e); checkStillReachable(); }
        }
        for (Item it : items) {                         // already deepest-first
            if (!it.isFolder()) continue;
            if (networkLost) { kept.add(key(it.rel)); continue; }
            try { Files.deleteIfExists(it.dst); n++; log("  Deleted folder: " + it.rel); }
            catch (DirectoryNotEmptyException e) { kept.add(key(it.rel)); report("  Kept folder (not empty): " + it.rel); }
            catch (IOException e) { kept.add(key(it.rel)); report("  FAILED to delete " + it.rel + " - " + e); checkStillReachable(); }
        }
        report("Deleted " + n + " of " + items.size() + " item(s).");
        return kept;
    }

    private static void clearReadOnly(Path p) {
        try { Files.setAttribute(p, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS); } catch (Exception ignore) { }
    }

    // =========================================================================
    //  SYNC HISTORY (C:\temp\FileCopierState)
    //  One line per file / folder (folders end with "\") that was on both sides after the last run,
    //  lower case, relative to MyDocuments (or to the share / pair folder).
    // =========================================================================

    private static String stateFileFor(String key) {
        return STATE_DIR + File.separator + key.replaceAll("[^A-Za-z0-9._-]+", "_") + ".txt";
    }

    private static void loadHistory() {
        Path p = Paths.get(stateFile);
        hasHistory = Files.isRegularFile(p);
        if (!hasHistory) return;
        try {
            for (String l : Files.readAllLines(p, StandardCharsets.UTF_8))
                if (!l.isEmpty() && !l.startsWith("#")) lastSynced.add(l);
        } catch (IOException e) {
            hasHistory = false;
            print("Warning: cannot read sync history " + stateFile + " - " + e);
        }
    }

    private static void saveHistory(Set<String> copiedKeys, Set<String> notDeleted) {
        if (!readErrors.isEmpty()) {
            report("Sync history NOT updated (some folders could not be read).");
            return;
        }
        TreeSet<String> out = new TreeSet<>();
        for (String k : lastSynced) if (!k.startsWith(statePrefix)) out.add(k);   // other folders: unchanged
        out.addAll(inSyncKeys);
        out.addAll(copiedKeys);
        out.addAll(notDeleted);
        out.addAll(extraSynced);
        out.remove(key("\\"));
        // the chosen folder and its parents are on both sides now
        for (int i = statePrefix.indexOf('\\'); i >= 0; i = statePrefix.indexOf('\\', i + 1))
            out.add(statePrefix.substring(0, i + 1));
        try {
            Files.createDirectories(Paths.get(STATE_DIR));
            List<String> lines = new ArrayList<>();
            lines.add("# FileCopier sync history - written " + LocalDateTime.now().format(FMT) + " by " + thisComputer
                    + " (" + runTitle + "). Delete this file to forget it.");
            lines.addAll(out);
            Files.write(Paths.get(stateFile), lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            report("Warning: cannot write sync history " + stateFile + " - " + e);
        }
    }

    private static String key(String rel) { return (statePrefix + rel).toLowerCase(); }

    // =========================================================================
    //  EXCLUDES
    // =========================================================================

    private static boolean excluded(String name, String rel) {
        for (Pattern p : nameExcludes) if (p.matcher(name).matches()) return true;
        if (!pathExcludes.isEmpty()) {
            String full = statePrefix + (rel.endsWith("\\") ? rel.substring(0, rel.length() - 1) : rel);
            for (Pattern p : pathExcludes) if (p.matcher(full).matches()) return true;
        }
        return false;
    }

    /** * = any characters, ? = one character, case ignored */
    private static Pattern glob(String g) {
        StringBuilder sb = new StringBuilder();
        for (char c : g.toCharArray()) {
            if (c == '*') sb.append(".*");
            else if (c == '?') sb.append('.');
            else sb.append(Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    // =========================================================================
    //  LOG + CONSOLE
    // =========================================================================

    private static void rotateLog() {
        try {
            Path log = Paths.get(LOG_FILE);
            if (Files.isRegularFile(log) && Files.size(log) > LOG_ROTATE_BYTES)
                Files.move(log, Paths.get(TEMP_DIR, "FileCopier.old.log"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignore) { }
    }

    private static void log(String text) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(LOG_FILE, true), StandardCharsets.UTF_8)) {
            w.write(text);
            w.write(System.lineSeparator());
        } catch (IOException e) {
            System.out.println("Warning: cannot write log " + LOG_FILE + " - " + e.getMessage());
        }
    }

    private static void report(String msg) { print(msg); log(msg); }

    private static void print(String msg) { System.out.println(msg); }

    /** Long plans: the console shows the first lines of each list, the log has everything. */
    private static void printLimited(String text) {
        int shown = 0;
        int hidden = 0;
        for (String line : text.split("\n", -1)) {
            boolean listLine = line.startsWith("  ");
            if (!listLine) {
                if (hidden > 0) { print("  ... " + hidden + " more (see " + LOG_FILE + ")"); hidden = 0; }
                shown = 0;
                print(line);
            } else if (shown++ < CONSOLE_LIST_LIMIT) print(line);
            else hidden++;
        }
        if (hidden > 0) print("  ... " + hidden + " more (see " + LOG_FILE + ")");
    }

    private static String ask(String q) {
        System.out.print(q);
        System.out.flush();
        String a = in.hasNextLine() ? in.nextLine().trim() : "";
        log(q + a);
        return a;
    }

    private static boolean yes(String q) {
        String a = ask(q + " (yes/no): ").toLowerCase();
        return a.equals("yes") || a.equals("y");
    }

    // =========================================================================
    //  HELPERS
    // =========================================================================

    private static String lc(String s) { return s.toLowerCase(); }

    private static int toInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return -1; }
    }

    private static String trimSlash(String s) {
        s = s.trim();
        while (s.endsWith("\\") && !s.endsWith(":\\") && s.length() > 1) s = s.substring(0, s.length() - 1);
        while (s.startsWith("\\") && !s.startsWith("\\\\")) s = s.substring(1);
        return s;
    }

    private static String join(String root, String rel) { return rel.isEmpty() ? root : root + "\\" + rel; }

    private static String msToDate(long ms) {
        if (ms <= 0) return "---";
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).format(FMT_SHORT);
    }
}
