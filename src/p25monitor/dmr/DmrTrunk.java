package p25monitor.dmr;

import java.util.List;

/**
 * Follows a voice grant the way a trunked receiver does, and tracks a Capacity Plus / XPT rest channel.
 * Tier III grants carry a logical physical channel number (LPCN). A grant with absolute channel parameters (a two-block
 * MBC) gives the frequency itself, and the LPCN it names is remembered, so later grants for that LPCN use it. An LPCN
 * not learned that way is turned into a frequency as {@code base + lpcn × 12.5 kHz}.
 * Connect Plus has no frequency on the air: repeater N (LCN, counting from 1) is the Nth listed frequency.
 * Capacity Plus and XPT name a repeater in the channel list. All of this is untested on a real system.
 */
public final class DmrTrunk {
    public enum Flavor { TIER3, CAPACITY_PLUS, CONNECT_PLUS, XPT }

    public static Flavor flavor(String s) {
        if (s == null) return Flavor.TIER3;
        return switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "capplus", "capacity", "capacityplus" -> Flavor.CAPACITY_PLUS;
            case "conplus", "connect", "connectplus" -> Flavor.CONNECT_PLUS;
            case "xpt" -> Flavor.XPT;
            default -> Flavor.TIER3;
        };
    }

    public final Flavor flavor;
    public int restRepeater = -1, restSlot = -1;
    public long restHz;
    public boolean restMoved;
    public Grant lastGrant;
    /** Tier III LPCN -> downlink frequency, learned from absolute channel parameters. */
    final java.util.concurrent.ConcurrentHashMap<Integer, Long> lpcnHz = new java.util.concurrent.ConcurrentHashMap<>();
    /** Channel number -> downlink Hz from the user's "number=MHz" list (0 when not listed), or null. */
    public volatile java.util.function.IntToLongFunction table;

    public DmrTrunk(Flavor flavor) { this.flavor = flavor == null ? Flavor.TIER3 : flavor; }

    /**
     * True when every repeater frequency sits in one receiver window, using the same grouping as the tuner
     * ({@code windowHz} is the full usable width). A single repeater always fits.
     */
    public static boolean repeatersFit(java.util.List<Long> hz, long windowHz) {
        if (hz == null || hz.isEmpty() || windowHz <= 0) return false;
        long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
        int n = 0;
        for (long f : hz) {
            if (f <= 0) continue;
            n++;
            if (f < min) min = f;
            if (f > max) max = f;
        }
        return n > 0 && max - min <= (long) (windowHz * 0.8);
    }

    /**
     * Capacity Plus or Connect Plus, and the repeaters all fit, so every repeater can be decoded at once.
     * Tier III stays on its control channel.
     */
    public static boolean watchAll(String flavorName, java.util.List<Long> hz, long windowHz) {
        Flavor f = flavor(flavorName);
        return (f == Flavor.CAPACITY_PLUS || f == Flavor.CONNECT_PLUS) && repeatersFit(hz, windowHz);
    }

    /** Connect Plus LCN, counting from 1. Zero when that repeater was not listed. */
    public static long lcnFrequency(int lcn, List<Long> channels) {
        if (lcn <= 0 || channels == null || lcn > channels.size()) return 0;
        long hz = channels.get(lcn - 1);
        return hz > 0 ? hz : 0;
    }

    public static final class Grant {
        /** For a private call, {@code talkgroup} is the called radio. */
        public final int talkgroup, source, lcn, slot;
        public final long hz;
        public final boolean group, emergency;
        public Grant(int talkgroup, int source, int lcn, int slot, long hz) { this(talkgroup, source, lcn, slot, hz, true, false); }
        public Grant(int talkgroup, int source, int lcn, int slot, long hz, boolean group, boolean emergency) {
            this.talkgroup = talkgroup; this.source = source; this.lcn = lcn; this.slot = slot; this.hz = hz;
            this.group = group; this.emergency = emergency;
        }
    }

    /**
     * Tier III downlink frequency of an LPCN: learned from an absolute grant, else the user's "number=MHz" list, else
     * a guess (base + LPCN x 12.5 kHz) that is right only on sites numbered that way. {@link #guessed} counts guesses.
     */
    public long tier3Hz(int lpcn, long baseHz) {
        Long hz = lpcnHz.get(lpcn);
        if (hz != null) return hz;
        java.util.function.IntToLongFunction t = table;
        long listed = t == null ? 0 : t.applyAsLong(lpcn);
        if (listed > 0) return listed;
        // a channel plan that the known channels (listed, or learned from the air) fit: base + number x step
        java.util.Map<Integer, Long> known = new java.util.HashMap<>(this.listed);
        known.putAll(lpcnHz);
        long[] plan = planOf(known);
        if (plan != null) {
            long fromPlan = plan[0] + (long) lpcn * plan[1];
            if (fromPlan > 25_000_000L && fromPlan < 1_300_000_000L) { planBase = plan[0]; planStep = plan[1]; planned++; return fromPlan; }
        }
        guessed++;
        return baseHz + (long) lpcn * 12_500L;
    }

    /** The user's numbered channels (number -> downlink Hz), which the channel plan is worked out from. */
    public volatile java.util.Map<Integer, Long> listed = java.util.Map.of();
    /** Grants whose frequency was worked out from the channel plan of the known channels (see planOf). */
    public volatile long planned;
    /** The plan used last: base Hz and step Hz. */
    public volatile long planBase, planStep;

    /**
     * The channel plan the known channels follow (TrunkDeck's own): {base Hz, step Hz} with frequency = base + number x
     * step, for a step of 12.5, 6.25 or 25 kHz, when at least two known channels fit it exactly and more fit it than any
     * other plan (12.5 kHz first on a tie). Null when no plan fits two channels. For example 321=454.0125 and
     * 345=454.3125 fit 450.0000 MHz + number x 12.5 kHz, so channel 369 is 454.6125 MHz.
     */
    public static long[] planOf(java.util.Map<Integer, Long> known) {
        long[] best = null;
        int bestCount = 1;
        for (long step : new long[]{12_500L, 6_250L, 25_000L}) {
            java.util.Map<Long, Integer> count = new java.util.HashMap<>();
            for (java.util.Map.Entry<Integer, Long> e : known.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getKey() <= 0 || e.getValue() <= 0) continue;
                count.merge(Math.round((e.getValue() - e.getKey() * step) / 100.0), 1, Integer::sum);   // bases within 100 Hz agree
            }
            for (java.util.Map.Entry<Long, Integer> c : count.entrySet())
                if (c.getValue() > bestCount) { bestCount = c.getValue(); best = new long[]{c.getKey() * 100, step}; }
        }
        return best;
    }

    /** Tier III grants whose frequency had to be guessed (no absolute parameters, LPCN not listed). */
    public volatile long guessed;
}
