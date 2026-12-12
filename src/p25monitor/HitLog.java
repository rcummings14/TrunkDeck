package p25monitor;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Frequency and talkgroup hit lists as CSV under the profile logs folder.
 * One folder per weekday. Each monitoring session rewrites its own pair of files.
 * UTF-8 with a byte-order mark so Excel reads the names.
 */
final class HitLog {
    private HitLog() {}

    /** Monday through Sunday, English, fixed so the folders do not follow the Windows language. */
    static final String[] DAYS = {"Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"};
    static final String[] FREQ_HEADER = {"Frequency MHz", "Hits"};
    static final String[] TG_HEADER = {"Id", "Name", "Hits"};
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT);

    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hit-log");
        t.setDaemon(true);
        return t;
    });

    static String dayName(DayOfWeek day) {
        return day.getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }

    static String stamp(LocalDateTime when) { return when.format(STAMP); }

    /** Creates logs/Monday ... logs/Sunday. Leaves trunkdeck.log where it is. */
    static void ensureDays(Path logs) throws IOException {
        if (logs == null) throw new IOException("no logs folder");
        for (String day : DAYS) Files.createDirectories(logs.resolve(day));
    }

    /**
     * Rewrites this session's files. Empty lists are skipped, so a header-only file is never written.
     * A null folder or time does nothing. Runs in the background.
     */
    static void save(Path logs, LocalDateTime when, List<String[]> frequencies, List<String[]> talkgroups, Consumer<String> onError) {
        if (logs == null || when == null) return;
        List<String[]> freq = copy(frequencies);
        List<String[]> tg = copy(talkgroups);
        WRITER.execute(() -> {
            try { saveNow(logs, when, freq, tg); }
            catch (IOException ex) { if (onError != null) onError.accept(ex.getMessage()); }
        });
    }

    /** Same write, on the calling thread. Tests use this. */
    static void saveNow(Path logs, LocalDateTime when, List<String[]> frequencies, List<String[]> talkgroups) throws IOException {
        if (logs == null || when == null) return;
        List<String[]> freq = frequencies == null ? List.of() : frequencies;
        List<String[]> tg = talkgroups == null ? List.of() : talkgroups;
        if (freq.isEmpty() && tg.isEmpty()) return;
        Path day = logs.resolve(dayName(when.getDayOfWeek()));
        Files.createDirectories(day);
        String name = stamp(when);
        if (!freq.isEmpty()) write(day.resolve("frequency-hits-" + name + ".csv"), FREQ_HEADER, freq);
        if (!tg.isEmpty()) write(day.resolve("talkgroup-hits-" + name + ".csv"), TG_HEADER, tg);
    }

    /** Waits until queued saves have finished. */
    static void flush() throws Exception { WRITER.submit(() -> {}).get(); }

    private static List<String[]> copy(List<String[]> rows) {
        if (rows == null || rows.isEmpty()) return List.of();
        List<String[]> out = new ArrayList<>(rows.size());
        for (String[] row : rows) out.add(row == null ? new String[0] : row.clone());
        return out;
    }

    /** Writes beside the file, then replaces it. Retries while Excel still has the file open. */
    private static void write(Path file, String[] header, List<String[]> rows) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        IOException last = null;
        for (int i = 0; i < 5; i++) {
            try {
                try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                    w.write(CallHistory.BOM);
                    w.write(CallHistory.line(header));
                    w.write("\r\n");
                    for (String[] row : rows) {
                        if (row == null) continue;
                        w.write(CallHistory.line(row));
                        w.write("\r\n");
                    }
                }
                try { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
                catch (IOException atomic) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
                return;
            } catch (IOException ex) {
                last = ex;
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
                try { Thread.sleep(200); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        }
        throw last == null ? new IOException("could not write " + file.getFileName()) : last;
    }
}
