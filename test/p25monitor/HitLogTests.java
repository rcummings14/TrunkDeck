package p25monitor;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.*;

/** Weekday folders and session CSV files for the frequency and talkgroup hit lists. */
public final class HitLogTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("HitLogTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void run() throws Exception {
        Path root = Files.createTempDirectory("td-hitlog");
        try {
            folders(root.resolve("logs"));
            session(root.resolve("session"));
            empties(root.resolve("empty"));
            nulls(root.resolve("nulls"));
            async(root.resolve("async"));
            refused(root.resolve("refused"));
        } finally {
            delete(root);
        }
    }

    static void folders(Path logs) throws Exception {
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("trunkdeck.log"), "keep");
        HitLog.ensureDays(logs);
        Set<String> names;
        try (var listed = Files.list(logs)) {
            names = listed.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
        }
        check(names.equals(Set.of("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday", "trunkdeck.log")),
                "seven weekday folders beside trunkdeck.log (" + names + ")");
        for (String day : HitLog.DAYS) check(Files.isDirectory(logs.resolve(day)), day + " is a folder");
        check(HitLog.DAYS.length == 7, "seven day names");
        check("Monday".equals(HitLog.dayName(DayOfWeek.MONDAY)) && "Sunday".equals(HitLog.dayName(DayOfWeek.SUNDAY)), "English weekday names");
        check("keep".equals(Files.readString(logs.resolve("trunkdeck.log"))), "trunkdeck.log is left in place");
    }

    static void session(Path logs) throws Exception {
        LocalDateTime start = LocalDateTime.of(2026, 12, 14, 18, 30, 42);
        check("2026-12-14-183042".equals(HitLog.stamp(start)) && start.getDayOfWeek() == DayOfWeek.MONDAY, "Monday 18:30:42 stamp");
        List<String[]> freq = List.of(new String[]{"460.30000", "3"}, new String[]{"453.73750", "0"});
        List<String[]> tg = List.of(new String[]{"101", "City FD", "2"}, new String[]{"", "City, \"FD\"", "1"});
        HitLog.saveNow(logs, start, freq, tg);
        Path monday = logs.resolve("Monday");
        Path freqFile = monday.resolve("frequency-hits-2026-12-14-183042.csv");
        Path tgFile = monday.resolve("talkgroup-hits-2026-12-14-183042.csv");
        check(Files.isRegularFile(freqFile) && Files.isRegularFile(tgFile), "session files land in Monday");
        check(!Files.exists(logs.resolve("Tuesday")), "Tuesday is not created for a Monday session");
        check(!Files.exists(monday.resolve("frequency-hits-2026-12-14-183042.csv.tmp")), "no temporary frequency file left behind");
        check(!Files.exists(monday.resolve("talkgroup-hits-2026-12-14-183042.csv.tmp")), "no temporary talkgroup file left behind");
        String freqText = text(freqFile);
        String tgText = text(tgFile);
        check(freqText.equals("\uFEFFFrequency MHz,Hits\r\n460.30000,3\r\n453.73750,0\r\n"), "frequency file: mark, header, zeros, CRLF (" + show(freqText) + ")");
        check(!freqText.toLowerCase(Locale.ROOT).contains("bit error"), "frequency file has no bit error rate");
        check(tgText.equals("\uFEFFId,Name,Hits\r\n101,City FD,2\r\n,\"City, \"\"FD\"\"\",1\r\n"), "talkgroup file quotes commas and quotes (" + show(tgText) + ")");

        HitLog.saveNow(logs, start, List.<String[]>of(new String[]{"460.30000", "4"}), List.<String[]>of(new String[]{"101", "City FD", "5"}));
        String replaced = text(freqFile);
        String tgReplaced = text(tgFile);
        check(replaced.contains("460.30000,4") && !replaced.contains("460.30000,3"), "the same session stamp replaces the counts");
        check(tgReplaced.contains("101,City FD,5") && !tgReplaced.contains("101,City FD,2"), "talkgroup counts are replaced too");
        check(!Files.exists(monday.resolve("frequency-hits-2026-12-14-183042.csv.tmp")), "replace leaves no temporary file");

        LocalDateTime later = LocalDateTime.of(2026, 12, 14, 19, 0, 0);
        HitLog.saveNow(logs, later, List.<String[]>of(new String[]{"460.30000", "9"}), List.<String[]>of(new String[]{"101", "City FD", "8"}));
        Path second = monday.resolve("frequency-hits-2026-12-14-190000.csv");
        check(Files.isRegularFile(second) && text(second).contains("460.30000,9"), "a later session writes a second file");
        check(text(freqFile).contains("460.30000,4"), "the first session file stays");

        LocalDateTime saturday = LocalDateTime.of(2026, 12, 12, 9, 0, 0);
        HitLog.saveNow(logs, saturday, List.<String[]>of(new String[]{"155.37000", "1"}), List.<String[]>of());
        check(Files.isRegularFile(logs.resolve("Saturday").resolve("frequency-hits-2026-12-12-090000.csv")), "Saturday uses the Saturday folder");
        check(!Files.exists(logs.resolve("Saturday").resolve("talkgroup-hits-2026-12-12-090000.csv")), "an empty talkgroup list writes no talkgroup file");
    }

    static void empties(Path logs) throws Exception {
        LocalDateTime when = LocalDateTime.of(2026, 12, 14, 18, 30, 42);
        HitLog.saveNow(logs, when, List.of(), List.of());
        check(!Files.exists(logs), "both lists empty writes nothing");
        HitLog.saveNow(logs, when, List.<String[]>of(new String[]{"460.30000", "1"}), List.<String[]>of());
        check(Files.isRegularFile(logs.resolve("Monday").resolve("frequency-hits-2026-12-14-183042.csv")), "frequencies alone still write");
        check(!Files.exists(logs.resolve("Monday").resolve("talkgroup-hits-2026-12-14-183042.csv")), "no talkgroup file when that list is empty");
    }

    static void nulls(Path logs) throws Exception {
        LocalDateTime when = LocalDateTime.of(2026, 12, 14, 18, 30, 42);
        HitLog.saveNow(null, when, List.<String[]>of(new String[]{"460.30000", "1"}), List.<String[]>of());
        HitLog.save(null, when, List.<String[]>of(new String[]{"460.30000", "1"}), List.<String[]>of(), null);
        HitLog.save(logs, null, List.<String[]>of(new String[]{"460.30000", "1"}), List.<String[]>of(), null);
        HitLog.flush();
        check(!Files.exists(logs), "a null folder or time does nothing");
    }

    static void async(Path logs) throws Exception {
        LocalDateTime when = LocalDateTime.of(2026, 12, 14, 18, 30, 42);
        String[] err = {null};
        HitLog.save(logs, when, List.<String[]>of(new String[]{"460.30000", "2"}), List.<String[]>of(new String[]{"7", "Tac", "2"}), m -> err[0] = m);
        HitLog.flush();
        Path file = logs.resolve("Monday").resolve("frequency-hits-2026-12-14-183042.csv");
        check(err[0] == null && Files.isRegularFile(file) && text(file).contains("460.30000,2"), "a background save finishes before flush");
    }

    static void refused(Path logs) throws Exception {
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("Monday"), "not a folder");
        String[] err = {null};
        HitLog.save(logs, LocalDateTime.of(2026, 12, 14, 18, 30, 42), List.<String[]>of(new String[]{"460.30000", "1"}), List.<String[]>of(), m -> err[0] = m);
        HitLog.flush();
        check(err[0] != null, "a save that cannot create the weekday folder reports the error");
    }

    static String text(Path file) throws Exception { return Files.readString(file, StandardCharsets.UTF_8); }

    static String show(String s) { return s.replace("\r", "\\r").replace("\n", "\\n").replace("\uFEFF", "BOM"); }

    static void delete(Path root) {
        try {
            if (!Files.exists(root)) return;
            List<Path> all;
            try (var walk = Files.walk(root)) { all = walk.sorted(Comparator.reverseOrder()).toList(); }
            for (Path p : all) Files.deleteIfExists(p);
        } catch (Exception ignored) {}
    }
}
