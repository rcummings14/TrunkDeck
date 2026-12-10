package p25monitor;

import p25monitor.lan.LanSecret;
import p25monitor.sdr.RtlSdr;

import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Named profiles. The usual folder is profile "Main". Extra profiles are library/profiles/name/.
 *  A window holds .instance.lock until quit so a second window must pick a different profile. */
public final class Profiles {
    public static final String NAME_KEY = "profile.name";
    public static final String DIR = "profiles";
    public static final String MAIN = "Main";
    static final int NAME_LIMIT = 60;
    static final String LOCK = ".instance.lock";
    /** Receivers this window has open. Other windows hide these keys. Removed when the window stops. */
    static final String OPEN_TUNERS = ".tuners-open";

    private Profiles() {}

    public static final class Entry {
        public final Path dir;
        public final String name;
        public final boolean inUse;
        public final String tuners;
        Entry(Path dir, String name, boolean inUse, String tuners) {
            this.dir = dir; this.name = name; this.inUse = inUse; this.tuners = tuners;
        }
    }

    /** The .instance.lock for one open window. Closing releases it. Doing that twice is safe. */
    public static final class Held implements AutoCloseable {
        private FileChannel channel;
        private FileLock lock;
        Held(FileChannel channel, FileLock lock) { this.channel = channel; this.lock = lock; }
        public synchronized void close() {
            FileLock lk = lock; FileChannel ch = channel;
            lock = null; channel = null;
            if (lk != null) try { lk.release(); } catch (IOException ignored) {}
            if (ch != null) try { ch.close(); } catch (IOException ignored) {}
        }
    }

    /** Library root for a profile. A folder whose parent is named "profiles" lives under that library. */
    public static Path libraryOf(Path profile) {
        if (profile == null) return null;
        Path parent = profile.getParent();
        if (parent != null && parent.getFileName() != null && DIR.equals(parent.getFileName().toString())) {
            Path library = parent.getParent();
            return library == null ? profile : library;
        }
        return profile;
    }

    /** Main first, even when that folder is not there yet, then each profiles/ folder by display name. */
    public static List<Entry> list(Path library) throws IOException {
        List<Entry> out = new ArrayList<>();
        for (Named n : catalog(library)) out.add(new Entry(n.dir, n.name, busy(n.dir), tunerSummary(n.settings)));
        return out;
    }

    /** Lock this profile for the current process, or null when another window already has it. */
    public static Held tryLock(Path dir) throws IOException {
        Files.createDirectories(dir);
        FileChannel ch = FileChannel.open(dir.resolve(LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock fl;
        try {
            fl = ch.tryLock();
        } catch (OverlappingFileLockException ex) {
            closeQuietly(ch);
            return null;
        } catch (IOException ex) {
            closeQuietly(ch);
            throw ex;
        }
        if (fl == null) { closeQuietly(ch); return null; }
        return new Held(ch, fl);
    }

    /** Trimmed name, or IllegalArgumentException when it is blank, too long, multi-line, or already used. */
    public static String checkName(Path library, Path self, String name) throws IOException {
        if (name != null && (name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0))
            throw new IllegalArgumentException("That name cannot use more than one line.");
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Type a profile name.");
        if (trimmed.length() > NAME_LIMIT) throw new IllegalArgumentException("That name is too long.");
        for (Named n : catalog(library)) {
            if (self != null && samePath(self, n.dir)) continue;
            if (n.name.equalsIgnoreCase(trimmed))
                throw new IllegalArgumentException("A profile named " + n.name + " already exists.");
        }
        return trimmed;
    }

    /** A blank profile: its own name, home-network port, and recordings folder. No systems yet. */
    public static Path create(Path library, String name) throws IOException {
        String checked = checkName(library, null, name);
        Path dir = uniqueFolder(library, slug(checked));
        int port = assignPort(library, dir);
        Properties p = new Properties();
        p.setProperty(NAME_KEY, checked);
        if (port != LanSecret.DEFAULT_PORT) p.setProperty(LanSecret.PORT, Integer.toString(port));
        p.setProperty("recordings.dir", recordingsDir(dir));
        writeSettings(dir, p);
        return dir;
    }

    /** Copy settings, streams, systems, RadioReference login, and the remote display into a new profile. */
    public static Path duplicate(Path library, Path source, String name) throws IOException {
        String checked = checkName(library, null, name);
        Path dir = uniqueFolder(library, slug(checked));
        copyAllow(source, dir);
        Properties p = readSettings(dir.resolve("settings.properties"));
        p.setProperty(NAME_KEY, checked);
        int port = assignPort(library, dir);
        if (port == LanSecret.DEFAULT_PORT) p.remove(LanSecret.PORT);
        else p.setProperty(LanSecret.PORT, Integer.toString(port));
        p.setProperty("recordings.dir", recordingsDir(dir));
        writeSettings(dir, p);
        return dir;
    }

    /** Write a new display name. Does not move the folder. The window updates its own settings instead. */
    public static void rename(Path library, Path dir, String name) throws IOException {
        String checked = checkName(library, dir, name);
        Properties p = readSettings(dir.resolve("settings.properties"));
        p.setProperty(NAME_KEY, checked);
        writeSettings(dir, p);
    }

    /**
     * Remove a saved copy this process does not have open. The usual profile stays.
     * A profile open in another window stays. Recordings live outside the profile and stay.
     */
    public static void delete(Path library, Path dir) throws IOException {
        requireSavedCopy(library, dir);
        Held held = tryLock(dir);
        if (held == null) throw new IOException("That profile is already open in another TrunkDeck window.");
        try {
            removeContentsExceptLock(dir);
            held.close();
            held = null;
            finishRemove(dir);
        } finally {
            if (held != null) held.close();
        }
    }

    /**
     * Remove the saved copy this window already holds. Monitoring must be stopped and the diagnostic
     * log detached first, or Windows cannot remove the folder. The hold is closed here.
     */
    public static void deleteHeld(Path library, Path dir, Held held) throws IOException {
        requireSavedCopy(library, dir);
        if (held == null) throw new IOException("That profile is already open in another TrunkDeck window.");
        removeContentsExceptLock(dir);
        held.close();
        finishRemove(dir);
    }

    /** Dongle roles that are actually set, other than off. "no dongles chosen" when there are none. */
    public static String tunerSummary(Properties p) {
        if (p == null) return "no dongles chosen";
        List<String> labels = new ArrayList<>();
        for (String key : p.stringPropertyNames()) {
            if (!key.startsWith("native.tuner.") || !key.endsWith(".role")) continue;
            String role = p.getProperty(key, "");
            if (role == null || role.isBlank() || role.trim().equalsIgnoreCase("off")) continue;
            String tuner = key.substring("native.tuner.".length(), key.length() - ".role".length());
            if (tuner.isEmpty()) continue;
            String label = prettyTuner(tuner);
            if (!label.isBlank()) labels.add(label);
        }
        labels.sort(String.CASE_INSENSITIVE_ORDER);
        return labels.isEmpty() ? "no dongles chosen" : String.join(", ", labels);
    }

    /** Dongle keys a window has open right now, mapped to that profile's name. Off is not in use. */
    public static Map<String, String> tunersInUse(Path library) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        for (Named n : catalog(library)) {
            if (!busy(n.dir)) continue;
            for (String key : n.settings.stringPropertyNames()) {
                if (!key.startsWith("native.tuner.") || !key.endsWith(".role")) continue;
                String role = n.settings.getProperty(key, "");
                if (role == null || role.isBlank() || role.trim().equalsIgnoreCase("off")) continue;
                String tuner = key.substring("native.tuner.".length(), key.length() - ".role".length());
                if (!tuner.isEmpty()) out.putIfAbsent(tuner, n.name);
            }
        }
        return out;
    }

    /**
     * Writes the receivers this window has open, one per line. An RTL line is the key, a tab, and
     * the enumeration index. An empty list removes the file. A crash leaves the file, and other
     * windows ignore it once the profile lock is free.
     */
    public static void setOpenTuners(Path dir, Collection<String> keys) {
        if (dir == null) return;
        try {
            Path file = dir.resolve(OPEN_TUNERS);
            LinkedHashSet<String> lines = new LinkedHashSet<>();
            if (keys != null) for (String key : keys) {
                if (key == null) continue;
                String t = key.trim();
                if (t.isEmpty() || t.indexOf('\n') >= 0 || t.indexOf('\r') >= 0) continue;
                lines.add(t);
            }
            if (lines.isEmpty()) {
                Files.deleteIfExists(file);
                try { Files.deleteIfExists(dir.resolve(OPEN_TUNERS + ".tmp")); } catch (IOException ignored) {}
                return;
            }
            Files.createDirectories(dir);
            StringBuilder body = new StringBuilder();
            for (String line : lines) body.append(line).append('\n');
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            Path tmp = dir.resolve(OPEN_TUNERS + ".tmp");
            Files.write(tmp, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try { Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (IOException ex) {
                try { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
                catch (IOException ex2) {
                    Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
                    try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
                }
            }
        } catch (IOException ignored) {}
    }

    /** Keys another open window has actually opened, mapped to that profile's name. This window is left out.
     *  A line may end with a tab and an RTL index; only the key is returned. */
    public static Map<String, String> tunersOpenElsewhere(Path library, Path self) {
        Map<String, String> out = new LinkedHashMap<>();
        if (library == null) return out;
        try {
            for (Named n : catalog(library)) {
                if (samePath(n.dir, self)) continue;
                if (!busy(n.dir)) continue;
                for (String line : readOpenTuners(n.dir)) {
                    String key = claimKey(line);
                    if (!key.isEmpty()) out.putIfAbsent(key, n.name);
                }
            }
        } catch (IOException ignored) {}
        return out;
    }

    /** Claim line for an RTL dongle: the settings key, a tab, and the enumeration index. */
    public static String rtlClaimLine(String key, int index) {
        if (key == null) return "";
        String t = key.trim();
        if (t.isEmpty() || t.indexOf('\t') >= 0 || t.indexOf('\n') >= 0 || t.indexOf('\r') >= 0) return "";
        if (index < 0) return t;
        return t + "\t" + index;
    }

    /** RTL enumeration index to the serial key another open window published with that index. */
    public static Map<Integer, String> rtlClaimsByIndex(Path library, Path self) {
        Map<Integer, String> out = new LinkedHashMap<>();
        if (library == null) return out;
        try {
            for (Named n : catalog(library)) {
                if (samePath(n.dir, self)) continue;
                if (!busy(n.dir)) continue;
                for (String line : readOpenTuners(n.dir)) {
                    int tab = line.indexOf('\t');
                    if (tab <= 0 || tab >= line.length() - 1) continue;
                    String key = line.substring(0, tab).trim();
                    if (!key.startsWith("sn") || key.length() < 3) continue;
                    String serial = key.substring(2);
                    if (serial.isBlank() || serial.equals("0") || serial.equals("00000001")) continue;
                    int idx;
                    try { idx = Integer.parseInt(line.substring(tab + 1).trim()); }
                    catch (NumberFormatException ex) { continue; }
                    if (idx < 0) continue;
                    out.putIfAbsent(idx, key);
                }
            }
        } catch (IOException ignored) {}
        return out;
    }

    /**
     * A dongle another window has open comes back from the driver with a blank serial, so its key
     * would be the index and would miss the serial claim. When that window recorded the index, put
     * the serial back. A dongle that still reads a serial is left alone, and a serial already on
     * another row is not copied onto the blank one.
     */
    public static void restoreClaimedRtlSerials(List<RtlSdr.Info> list, Path library, Path self) {
        if (list == null || list.isEmpty() || library == null) return;
        try {
            Map<Integer, String> byIndex = rtlClaimsByIndex(library, self);
            if (byIndex.isEmpty()) return;
            Set<String> present = new HashSet<>();
            for (RtlSdr.Info d : list) {
                if (d == null || d.serial == null) continue;
                String s = d.serial.trim();
                if (!s.isEmpty() && !s.equals("0") && !s.equals("00000001")) present.add(s);
            }
            for (RtlSdr.Info d : list) {
                if (d == null || (d.serial != null && !d.serial.isBlank())) continue;
                String key = byIndex.get(d.index);
                if (key == null || key.length() < 3) continue;
                String serial = key.substring(2);
                if (present.contains(serial)) continue;
                d.serial = serial;
                present.add(serial);
            }
        } catch (RuntimeException ignored) {}
    }

    /** A claim line is a settings key, or that key, a tab, and the RTL enumeration index. */
    private static String claimKey(String line) {
        if (line == null) return "";
        String t = line.trim();
        int tab = t.indexOf('\t');
        if (tab >= 0) t = t.substring(0, tab).trim();
        return t;
    }

    /** One key per line. A missing file, or anything that is not a regular file, is empty. */
    private static List<String> readOpenTuners(Path dir) {
        List<String> out = new ArrayList<>();
        try {
            Path file = dir.resolve(OPEN_TUNERS);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return out;
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line == null) continue;
                String t = line.trim();
                if (!t.isEmpty()) out.add(t);
            }
        } catch (IOException ignored) {}
        return out;
    }

    /** Saved role for this dongle, or blank when this profile has not chosen one. */
    public static String savedRole(Path dir, String key) throws IOException {
        if (dir == null || key == null || key.isBlank()) return "";
        String v = readSettings(dir.resolve("settings.properties")).getProperty("native.tuner." + key + ".role", "");
        return v == null ? "" : v.trim();
    }

    /** Write each dongle's role. Other settings, including gain and PPM, stay. */
    public static void setTunerRoles(Path dir, Map<String, String> roles) throws IOException {
        if (roles == null || roles.isEmpty()) return;
        Properties p = readSettings(dir.resolve("settings.properties"));
        for (Map.Entry<String, String> e : roles.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) continue;
            p.setProperty("native.tuner." + e.getKey() + ".role", e.getValue());
        }
        writeSettings(dir, p);
    }

    private static String recordingsDir(Path dir) {
        String folder = dir.getFileName() == null ? "profile" : dir.getFileName().toString();
        String root = System.getProperty("trunkdeck.recordings.root");
        Path parent = root != null && !root.isBlank() ? Paths.get(root) : App.defaultRecordingDir();
        return parent.resolve(folder).toString();
    }

    private static final class Named {
        final Path dir; final String name; final Properties settings;
        Named(Path dir, String name, Properties settings) { this.dir = dir; this.name = name; this.settings = settings; }
    }

    /** Names and settings only. Does not lock, so checking a name does not create .instance.lock. */
    private static List<Named> catalog(Path library) throws IOException {
        List<Named> out = new ArrayList<>();
        Properties root = readSettings(library.resolve("settings.properties"));
        out.add(new Named(library, displayName(root, true, library), root));
        Path dir = library.resolve(DIR);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return out;
        List<Named> kids = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path d : ds) {
                if (!Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS)) continue;
                Properties p = readSettings(d.resolve("settings.properties"));
                kids.add(new Named(d, displayName(p, false, d), p));
            }
        }
        kids.sort(Comparator.comparing((Named n) -> n.name, String.CASE_INSENSITIVE_ORDER).thenComparing(n -> n.dir.toString()));
        out.addAll(kids);
        return out;
    }

    private static String displayName(Properties p, boolean root, Path dir) {
        String n = p.getProperty(NAME_KEY, "");
        if (n != null && !n.isBlank()) return n.trim();
        if (root) return MAIN;
        Path file = dir.getFileName();
        return file == null ? MAIN : file.toString();
    }

    private static boolean busy(Path dir) {
        try (Held held = tryLock(dir)) { return held == null; }
        catch (IOException ex) { return true; }
    }

    private static int assignPort(Path library, Path self) throws IOException {
        Set<Integer> used = new HashSet<>();
        if (!samePath(library, self)) used.add(portOf(readSettings(library.resolve("settings.properties"))));
        Path dir = library.resolve(DIR);
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path d : ds) {
                    if (!Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS)) continue;
                    if (samePath(d, self)) continue;
                    used.add(portOf(readSettings(d.resolve("settings.properties"))));
                }
            }
        }
        for (int port = LanSecret.DEFAULT_PORT; port <= 65535; port++) if (!used.contains(port)) return port;
        throw new IOException("No free home-network port.");
    }

    private static int portOf(Properties p) {
        String v = p.getProperty(LanSecret.PORT, "");
        if (v == null || v.isBlank()) return LanSecret.DEFAULT_PORT;
        try {
            int n = Integer.parseInt(v.trim());
            if (n < 1 || n > 65535) return LanSecret.DEFAULT_PORT;
            return n;
        } catch (NumberFormatException ex) { return LanSecret.DEFAULT_PORT; }
    }

    private static String slug(String name) {
        StringBuilder sb = new StringBuilder();
        boolean hyphen = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char) (c - 'A' + 'a');
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (ok) {
                if (sb.length() >= 40) break;
                sb.append(c);
                hyphen = false;
            } else if (!hyphen && sb.length() > 0 && sb.length() < 40) {
                sb.append('-');
                hyphen = true;
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') sb.setLength(sb.length() - 1);
        return sb.length() == 0 ? "profile" : sb.toString();
    }

    /** Windows device names (CON, COM1, ...) get a -2 suffix. Never probes those names with exists. */
    private static Path uniqueFolder(Path library, String base) throws IOException {
        Path parent = library.resolve(DIR);
        int n = 2;
        String candidate = base;
        while (n <= 10000) {
            if (reserved(candidate)) { candidate = base + "-" + n++; continue; }
            Path dir = parent.resolve(candidate);
            if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return dir;
            candidate = base + "-" + n++;
        }
        throw new IOException("Could not choose a folder for that profile.");
    }

    private static boolean reserved(String name) {
        if (name.equals("con") || name.equals("prn") || name.equals("aux") || name.equals("nul")) return true;
        if (name.length() == 4 && (name.startsWith("com") || name.startsWith("lpt"))) {
            char d = name.charAt(3);
            return d >= '1' && d <= '9';
        }
        return false;
    }

    private static final String[] COPY_FILES = {
            "settings.properties", "streams.properties", "rr-login.properties", "remote-display.properties" };

    private static void copyAllow(Path source, Path dest) throws IOException {
        for (String name : COPY_FILES) {
            Path from = source.resolve(name);
            if (Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)) copyFile(from, dest.resolve(name));
        }
        Path systems = source.resolve("systems");
        if (Files.isDirectory(systems, LinkOption.NOFOLLOW_LINKS)) copyTree(systems, dest.resolve("systems"));
    }

    private static void copyFile(Path from, Path to) throws IOException {
        if (Files.isSymbolicLink(from)) return;
        Path parent = to.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (var walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                if (Files.isSymbolicLink(p)) continue;
                Path dest = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(dest);
                else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) copyFile(p, dest);
            }
        }
    }

    private static Properties readSettings(Path file) throws IOException {
        Properties p = new Properties();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return p;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
        catch (IllegalArgumentException ex) { throw new IOException("Could not read " + file.getFileName(), ex); }
        return p;
    }

    private static void writeSettings(Path dir, Properties p) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve("settings.properties");
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { p.store(w, App.NAME + " settings"); }
        if (p.getProperty(LanSecret.KEY) != null) Util.restrictToOwner(file);
    }

    private static String prettyTuner(String key) {
        if (key.regionMatches(true, 0, "airspy-", 0, 7)) return "Airspy " + key.substring(7);
        if (key.regionMatches(true, 0, "soapy-", 0, 6)) return key.substring(6).replace('-', ' ');
        if (key.startsWith("idx") && key.length() > 3 && digits(key.substring(3))) return "RTL " + key.substring(3);
        if (key.regionMatches(true, 0, "sn", 0, 2) && key.length() > 2) return "RTL " + key.substring(2);
        return key;
    }

    private static boolean digits(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    private static boolean samePath(Path a, Path b) {
        if (a == null || b == null) return false;
        try {
            if (Files.exists(a) && Files.exists(b)) return Files.isSameFile(a, b);
        } catch (IOException ignored) {}
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    /** A direct child of library/profiles. The usual profile, a link, and anything outside are refused. */
    private static void requireSavedCopy(Path library, Path dir) throws IOException {
        if (library == null || dir == null || samePath(library, dir))
            throw new IOException("The usual profile stays. Delete a saved copy instead.");
        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("That profile cannot be deleted.");
        Path profiles = library.resolve(DIR);
        if (Files.isSymbolicLink(profiles) || !Files.isDirectory(profiles, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("That profile cannot be deleted.");
        Path parent = dir.toAbsolutePath().normalize().getParent();
        if (parent == null || !parent.equals(profiles.toAbsolutePath().normalize()))
            throw new IOException("That profile cannot be deleted.");
        Path realDir = dir.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path realProfiles = profiles.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (realDir.getParent() == null || !realDir.getParent().equals(realProfiles))
            throw new IOException("That profile cannot be deleted.");
    }

    /** Files and folders inside the profile, deepest first. The lock stays until the caller closes it. A link is removed and its target is not. */
    private static void removeContentsExceptLock(Path dir) throws IOException {
        Path realRoot = dir.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path lock = dir.resolve(LOCK);
        List<Path> paths;
        try (var walk = Files.walk(dir)) { paths = walk.toList(); }
        for (Path p : paths) {
            if (p.equals(dir) || p.equals(lock) || Files.isSymbolicLink(p)) continue;
            Path real = p.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (!real.startsWith(realRoot)) throw new IOException("That profile cannot be deleted.");
        }
        for (int i = paths.size() - 1; i >= 0; i--) {
            Path p = paths.get(i);
            if (p.equals(dir) || p.equals(lock)) continue;
            if (Files.isSymbolicLink(p)) { Files.deleteIfExists(p); continue; }
            Path real = p.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (!real.startsWith(realRoot)) throw new IOException("That profile cannot be deleted.");
            Files.deleteIfExists(p);
        }
    }

    private static void finishRemove(Path dir) throws IOException {
        Files.deleteIfExists(dir.resolve(LOCK));
        Files.deleteIfExists(dir);
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Could not delete that profile.");
    }

    private static void closeQuietly(Closeable c) {
        try { c.close(); } catch (IOException ignored) {}
    }
}
