package p25monitor;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * The last calls heard, kept in memory so they can be played back without recording them. Nothing is written to disk:
 * the calls are gone when TrunkDeck closes, when newer calls push them out, or when this is switched off on the
 * Recordings page. A saved recording of the same call is always played first.
 */
public final class CallMemory {
    /** How many calls are kept. */
    public static final int MAX_CALLS = 50;
    /** And at most this much sound (16-bit, 8 kHz: about 70 minutes), so a few very long calls cannot use up memory. */
    static final long MAX_BYTES = 64L << 20;
    /** Setting on the Recordings page; on unless switched off. */
    public static final String SETTING = "recordings.memory";

    /** One call: its name is what a recording of it would be called, with ".mem" in place of ".mp3". */
    public record Call(String name, int tg, long at, long freq, byte[] pcm16) {
        /** Stands for this call in the player, which tells calls apart by file. It is never created on disk. */
        public File key() { return new File(DIR, name); }
        public int rate() { return 8000; }
    }

    static final File DIR = new File(System.getProperty("java.io.tmpdir", "."), "TrunkDeck call memory (not on disk)");
    private static final ArrayDeque<Call> calls = new ArrayDeque<>();
    private static long bytes;
    private static volatile boolean enabled = true;

    private CallMemory() {}

    public static boolean enabled() { return enabled; }

    /** Off forgets every call kept so far. */
    public static void setEnabled(boolean on) {
        enabled = on;
        if (!on) clear();
    }

    public static void clear() { synchronized (calls) { calls.clear(); bytes = 0; } }

    public static int size() { synchronized (calls) { return calls.size(); } }

    /** A finished call, as decoded (before the speaker volume): stamp and names as {@code Recorder.write} uses them. */
    public static void add(String stamp, int tg, int src, long startMs, byte[] pcm16) { add(stamp, tg, src, startMs, pcm16, 0); }

    /** As above, with the call's channel, so a call with no talkgroup (analog FM, Show talkgroups off) can be found by it. */
    public static void add(String stamp, int tg, int src, long startMs, byte[] pcm16, long freqHz) {
        if (!enabled || pcm16 == null || pcm16.length < 2 || tg < 0) return;
        Call c = new Call(stamp + "_TrunkDeck_TO_" + tg + (src > 0 ? "_FROM_" + src : "") + ".mem", tg, startMs, Math.max(0, freqHz), pcm16);
        synchronized (calls) {
            calls.addLast(c);
            bytes += pcm16.length;
            while (calls.size() > MAX_CALLS || (bytes > MAX_BYTES && calls.size() > 1)) bytes -= calls.pollFirst().pcm16.length;
        }
    }

    /** The call a live-log row stands for (same rules as {@link RecordingFiles#find}), or null. */
    public static Call find(String timestamp, int tg, int radioId) {
        String stamp = RecordingFiles.fileStamp(timestamp);
        if (stamp.isEmpty() || tg < 0) return null;
        String prefix = stamp + "_TrunkDeck_TO_" + tg, exact = prefix + (radioId > 0 ? "_FROM_" + radioId : "") + ".mem";
        Call loose = null;
        synchronized (calls) {
            for (Iterator<Call> it = calls.descendingIterator(); it.hasNext(); ) {
                Call c = it.next();
                if (c.name.equals(exact)) return c;
                if (loose == null && (c.name.startsWith(prefix + "_") || c.name.startsWith(prefix + "."))) loose = c;
            }
        }
        return loose;
    }

    /** Two frequencies are one channel (within 1 kHz). */
    public static boolean sameChannel(long a, long b) { return a > 0 && b > 0 && Math.abs(a - b) <= 1000; }

    /**
     * A call with no talkgroup (analog FM, or a channel with Show talkgroups off), found by its call-log time and channel.
     * The log shows whole seconds and is stamped as the call starts, so the closest call on that channel within 2 s is it.
     */
    public static Call findOnChannel(String timestamp, long freqHz) {
        if (timestamp == null || timestamp.trim().length() < 19 || freqHz <= 0) return null;
        long t;
        try { t = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").parse(timestamp.trim().substring(0, 19)).getTime() + 500; }
        catch (java.text.ParseException x) { return null; }
        Call best = null;
        synchronized (calls) {
            for (Call c : calls)
                if (sameChannel(c.freq, freqHz) && Math.abs(c.at - t) <= 2000 && (best == null || Math.abs(c.at - t) <= Math.abs(best.at - t))) best = c;
        }
        return best;
    }

    /** The newest call kept on this channel, or null. */
    public static Call latestOnChannel(long freqHz) {
        synchronized (calls) {
            for (Iterator<Call> it = calls.descendingIterator(); it.hasNext(); ) { Call c = it.next(); if (sameChannel(c.freq, freqHz)) return c; }
        }
        return null;
    }

    /** The kept call the player knows by this key, or null. */
    public static Call byKey(File key) {
        if (key == null) return null;
        synchronized (calls) { for (Call c : calls) if (c.key().equals(key)) return c; }
        return null;
    }

    /** The newest call kept for this talkgroup, or null. */
    public static Call latest(int tg) {
        synchronized (calls) {
            for (Iterator<Call> it = calls.descendingIterator(); it.hasNext(); ) { Call c = it.next(); if (c.tg == tg) return c; }
        }
        return null;
    }
}
