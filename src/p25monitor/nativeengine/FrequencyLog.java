package p25monitor.nativeengine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * Hits and bit error rate per frequency for one engine run.
 * A hit is one decoded transmission, not a grant and not a scan dwell.
 * Callers that already hold the engine lock take this lock second.
 */
final class FrequencyLog {
    /** How often a locked channel contributes one bit-error sample. */
    static final long SAMPLE_MS = 1000;
    /** How often a changed summary is written to the engine log. */
    static final long REPORT_MS = 5 * 60 * 1000L;

    static final class Row {
        final long hz;
        int hits;
        double berSum;
        int berN;
        int noSync;
        int seenResets;
        ChannelDecoder decoder;
        long lastBerAt;

        Row(long hz) { this.hz = hz; }
    }

    private final TreeMap<Long, Row> rows = new TreeMap<>();
    private String lastReport = "";
    private long lastReportAt;

    synchronized void reset() {
        rows.clear();
        lastReport = "";
        lastReportAt = 0;
    }

    /** Conventional channels start at zero so an unscanned frequency is still listed. */
    synchronized void seed(List<Long> freqs) {
        if (freqs == null) return;
        for (long f : freqs) if (f > 0) rows.computeIfAbsent(f, Row::new);
    }

    /** Each frequency and its hit count, lowest frequency first. The side list sorts this for display. */
    synchronized List<long[]> hits() {
        List<long[]> out = new ArrayList<>(rows.size());
        for (Row row : rows.values()) out.add(new long[]{row.hz, row.hits});
        return out;
    }

    /** One decoded transmission. A finite bit error rate on this decoder is kept even inside {@link #SAMPLE_MS}. */
    synchronized void noteHit(long hz, ChannelDecoder d, long now) {
        if (hz <= 0) return;
        Row row = rows.computeIfAbsent(hz, Row::new);
        row.hits++;
        addBer(row, d, now, true);
    }

    /**
     * Housekeeping sample for a frequency that already has a row.
     * A replaced decoder keeps the no-sync count already accumulated and starts its own reset total from zero.
     */
    synchronized void observe(ChannelDecoder d, long now) {
        if (d == null || d.freqHz <= 0) return;
        Row row = rows.get(d.freqHz);
        if (row == null) return;
        if (row.decoder != d) {
            row.decoder = d;
            row.seenResets = 0;
            row.lastBerAt = 0;
        }
        int total = d.syncResetTotal;
        if (total < row.seenResets) row.noSync += total;
        else row.noSync += total - row.seenResets;
        row.seenResets = total;
        if (!d.locked(now)) return;
        addBer(row, d, now, false);
    }

    private static void addBer(Row row, ChannelDecoder d, long now, boolean force) {
        if (d == null || d.freqHz != row.hz) return;
        if (!force && now - row.lastBerAt < SAMPLE_MS) return;
        double ber = d.ber();
        if (!Double.isFinite(ber)) return;
        row.berSum += ber;
        row.berN++;
        row.lastBerAt = now;
    }

    /** Empty when nothing has been seeded or heard, so a trunked system does not show a blank section. */
    synchronized List<String[]> section() {
        if (rows.isEmpty()) return List.of();
        List<String[]> out = new ArrayList<>(rows.size() + 1);
        out.add(new String[]{"\u2014 Frequencies", "hits and bit error rate this session"});
        for (Row row : rows.values())
            out.add(new String[]{NativeEngine.mhz(row.hz) + " MHz", valueText(row)});
        return out;
    }

    static String valueText(int hits, double ber, int noSync) {
        String rate = Double.isFinite(ber) ? String.format(Locale.ROOT, "%.1f %%", 100.0 * ber) : "-";
        String s = hits + (hits == 1 ? " hit" : " hits") + ", bit error rate " + rate;
        if (noSync > 0) s += ", no frame sync \u00d7 " + noSync;
        return s;
    }

    private static String valueText(Row row) {
        return valueText(row.hits, row.berN == 0 ? Double.NaN : row.berSum / row.berN, row.noSync);
    }

    /**
     * One log line when the text changed, at most every {@link #REPORT_MS}.
     * An all-zero table returns null without starting that timer, so the first real activity is logged on the next check.
     */
    synchronized String report(long now) {
        if (rows.isEmpty()) return null;
        if (lastReportAt != 0 && now - lastReportAt < REPORT_MS) return null;
        boolean any = false;
        for (Row row : rows.values()) if (row.hits > 0 || row.noSync > 0 || row.berN > 0) { any = true; break; }
        if (!any) return null;
        StringBuilder sb = new StringBuilder("Frequencies: ");
        boolean first = true;
        for (Row row : rows.values()) {
            if (!first) sb.append("; ");
            first = false;
            sb.append(NativeEngine.mhz(row.hz)).append(" MHz ").append(valueText(row));
        }
        String line = sb.toString();
        if (line.equals(lastReport)) { lastReportAt = now; return null; }
        lastReport = line;
        lastReportAt = now;
        return line;
    }
}
