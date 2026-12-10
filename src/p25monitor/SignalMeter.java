package p25monitor;

import java.util.Locale;

/**
 * Scanner-style signal meter for the control channel on the main display: a short row of bars and a level in dB.
 * The level is whatever the control-channel decoder measured (dB of the receiver's full scale). There is no
 * calibration to dBm, and a missing sample stays empty rather than becoming a made-up reading.
 */
public final class SignalMeter {
    private SignalMeter() {}

    /** Segments on the glass. */
    public static final int BARS = 8;
    /**
     * Bar scale, in dB of full scale. At or below {@link #FLOOR_DB} every segment is dark; at or above
     * {@link #CEILING_DB} every segment is lit. In between, each segment is one equal step.
     */
    public static final double FLOOR_DB = -90, CEILING_DB = -20;

    /**
     * Plain-language line for Help and the on-display tooltip.
     * The meter shows how strong the control channel is, which helps with antenna placement and picking a site.
     */
    public static final String WHAT =
            "The meter shows how strong the control channel is, which helps with antenna placement and picking a site.";
    /** Tooltip: what the meter is, what the number means, and what an empty meter means. */
    public static final String EXPLAIN = WHAT
            + " The number is the level in dB (higher is stronger). A dash means this receiver is not reporting a signal level.";

    /** Meter colour: green good, yellow weak, red a problem (clipping, overload, off frequency); NONE = no reading. */
    public enum Health { NONE, GOOD, WEAK, BAD }
    /** The colour and, for the tooltip, why. */
    public record Status(Health health, String why) {}

    /** Below this the control channel is weak (yellow). */
    public static final double WEAK_DB = -55;
    /** Above this the channel itself is overloading the receiver. */
    public static final double HOT_DB = -3;
    /** Fraction of I/Q samples at the ADC's limits that counts as clipping. */
    public static final double CLIP = 0.005;
    /** Carrier this far from where the receiver expects it: the PPM is wrong. */
    public static final double OFF_HZ = 1500;

    /**
     * Meter colour from the control channel's level, the receiver's clipping ({@code clip}: fraction of samples,
     * 0 when the receiver doesn't report it) and the measured carrier offset in Hz (NaN when not known).
     * Problems win over weakness: a clipping receiver can read weak and strong at once.
     */
    public static Status status(double db, double clip, double offsetHz) { return status(db, clip, offsetHz, false); }

    /**
     * As above, with {@code clean}: the control channel is locked and decoding with few bit errors. Then clipping, a
     * very strong signal or an offset is not hurting anything (a receiver next to the tower), so the meter stays
     * green and the tooltip says what it sees.
     */
    public static Status status(double db, double clip, double offsetHz, boolean clean) {
        if (!available(db)) return new Status(Health.NONE, "");
        if (clean && (clip > CLIP || db > HOT_DB))
            return new Status(Health.GOOD, String.format(Locale.ROOT, "Green: very strong signal (%s) but decoding cleanly. If calls start showing errors, "
                    + "a 10-20 dB inline attenuator helps more than less gain.", clip > CLIP ? String.format(Locale.ROOT, "%.0f %% of samples clipping", 100 * clip) : String.format(Locale.ROOT, "%.0f dB", db)));
        if (clean && !Double.isNaN(offsetHz) && Math.abs(offsetHz) > OFF_HZ)
            return new Status(Health.GOOD, String.format(Locale.ROOT, "Green: decoding cleanly, %.1f kHz off frequency (corrected automatically; Calibrate on the Engine page fixes it for good).", offsetHz / 1000));
        if (clip > CLIP) return new Status(Health.BAD, String.format(Locale.ROOT, "Red: %.1f %% of samples are clipping - the gain is too high. Lower it, or turn on Adjust gain automatically (Engine page).", 100 * clip));
        if (db > HOT_DB) return new Status(Health.BAD, String.format(Locale.ROOT, "Red: the signal is overloading the receiver (%.0f dB) - lower the gain.", db));
        if (!Double.isNaN(offsetHz) && Math.abs(offsetHz) > OFF_HZ) return new Status(Health.BAD, String.format(Locale.ROOT, "Red: %.1f kHz off frequency - check the dongle's PPM (Engine page, Calibrate).", offsetHz / 1000));
        if (db < WEAK_DB) return new Status(Health.WEAK, "Yellow: weak signal - raise the gain, or improve the antenna or its placement.");
        return new Status(Health.GOOD, "Green: good signal.");
    }

    /** True when {@code db} is a real level. NaN and infinities are "not reporting". */
    public static boolean available(double db) { return !Double.isNaN(db) && !Double.isInfinite(db); }

    /**
     * How many segments to light, {@code 0} .. {@link #BARS}. A level that is not available lights nothing
     * (it is not drawn as a full or middle reading). A reported level at or below the floor also lights nothing;
     * the number still shows that level.
     */
    public static int bars(double db) {
        if (!available(db) || db <= FLOOR_DB) return 0;
        if (db >= CEILING_DB) return BARS;
        double step = (CEILING_DB - FLOOR_DB) / BARS;
        int n = (int) Math.ceil((db - FLOOR_DB) / step);
        if (n < 1) n = 1;
        if (n > BARS) n = BARS;
        return n;
    }

    /** {@code "-42 dB"}, or an em dash when the receiver is not reporting a level. */
    public static String text(double db) {
        if (!available(db)) return "\u2014";
        return String.format(Locale.ROOT, "%.0f dB", db);
    }

    /**
     * The control-channel level to show. {@code activeHz} is the control channel currently in use ({@code 0} if none
     * has been heard yet). Each entry is one control channel on the control tuner: its frequency, its level
     * ({@code NaN} = no sample yet) and whether it is decoding right now. The active channel wins, then a locked
     * one, then the strongest reported level. Voice and roaming receivers are not in this list.
     */
    public static double pick(long activeHz, long[] freqHz, double[] db, boolean[] locked) {
        int i = pickIndex(activeHz, freqHz, db, locked);
        return i >= 0 ? db[i] : Double.NaN;
    }

    /**
     * Which entry {@link #pick} would show: the active channel, else a locked one, else the strongest reported level.
     * -1 when nothing is reporting.
     */
    public static int pickIndex(long activeHz, long[] freqHz, double[] db, boolean[] locked) {
        if (freqHz == null || db == null || locked == null) return -1;
        int n = Math.min(freqHz.length, Math.min(db.length, locked.length));
        int active = -1, lockedBest = -1, strong = -1;
        for (int i = 0; i < n; i++) {
            if (!available(db[i])) continue;
            if (activeHz > 0 && freqHz[i] == activeHz) active = i;
            if (locked[i] && (lockedBest < 0 || db[i] > db[lockedBest])) lockedBest = i;
            if (strong < 0 || db[i] > db[strong]) strong = i;
        }
        if (active >= 0) return active;
        if (lockedBest >= 0) return lockedBest;
        return strong;
    }
}
