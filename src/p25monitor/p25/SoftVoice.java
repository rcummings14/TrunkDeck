package p25monitor.p25;

/**
 * Repairs a P25 Phase 1 voice frame from the levels of the symbols it came on (TrunkDeck's own; not in the standard).
 * How far a level is from the point where a bit would flip says how sure that bit is, so a few weak bits are outvoted by
 * the sure ones even where a frame has too many errors for the vocoder's own correction. The repaired frame is an ordinary
 * one: the vocoder library reads it as it would a clean one. Positive = 1, negative = 0, 0 = not known.
 */
public final class SoftVoice {
    /** With these a frame is left as received, for the vocoder to repeat or mute: the best first code word is ahead of the
     *  next by less, or this many wrong bits or more, or an error rate above. Tuned on real speech in simulated weak signals. */
    static final double MARGIN = 1.0, MOST_ERROR_RATE = 0.12;
    static final int ERRORS = 18;
    private static final int[] LENGTH = {23, 23, 23, 23, 15, 15, 15, 7};
    /** Parity of the [23, 12] Golay and [15, 11] Hamming codes (TIA-102.BABA-A clause 7.3), row 1 (the data's MSB) first. */
    private static final int[] GOLAY_ROWS = {0b11000111010, 0b01100011101, 0b11110110100, 0b01111011010, 0b00111101101, 0b11011001100,
            0b01101100110, 0b00110110011, 0b11011100011, 0b10101001011, 0b10010011111, 0b10001110101},
            HAMMING_ROWS = {0b1111, 0b1110, 0b1101, 0b1100, 0b1011, 0b1010, 0b1001, 0b0111, 0b0110, 0b0101, 0b0011};
    private static final int[] GOLAY = words(GOLAY_ROWS, 11), HAMMING = words(HAMMING_ROWS, 4);
    /** Annex H: symbol s carries bit [1] of vector [0], then bit [3] of vector [2]. */
    private static final int[][] INTERLEAVE = {
        {0, 22, 1, 21}, {2, 20, 3, 19}, {4, 10, 5, 1}, {1, 20, 0, 21}, {3, 18, 2, 19}, {5, 0, 4, 9},
        {0, 20, 1, 19}, {2, 18, 3, 17}, {4, 8, 6, 14}, {1, 18, 0, 19}, {3, 16, 2, 17}, {6, 13, 4, 7},
        {0, 18, 1, 17}, {2, 16, 3, 15}, {4, 6, 6, 12}, {1, 16, 0, 17}, {3, 14, 2, 15}, {6, 11, 4, 5},
        {0, 16, 1, 15}, {2, 14, 3, 13}, {4, 4, 6, 10}, {1, 14, 0, 15}, {3, 12, 2, 13}, {6, 9, 4, 3},
        {0, 14, 1, 13}, {2, 12, 3, 11}, {4, 2, 6, 8}, {1, 12, 0, 13}, {3, 10, 2, 11}, {6, 7, 4, 1},
        {0, 12, 1, 11}, {2, 10, 3, 9}, {4, 0, 6, 6}, {1, 10, 0, 11}, {3, 8, 2, 9}, {6, 5, 5, 14},
        {0, 10, 1, 9}, {2, 8, 3, 7}, {5, 13, 6, 4}, {1, 8, 0, 9}, {3, 6, 2, 7}, {6, 3, 5, 12},
        {0, 8, 1, 7}, {2, 6, 3, 5}, {5, 11, 6, 2}, {1, 6, 0, 7}, {3, 4, 2, 5}, {6, 1, 5, 10},
        {0, 6, 1, 5}, {2, 4, 3, 3}, {5, 9, 6, 0}, {1, 4, 0, 5}, {3, 2, 2, 3}, {7, 6, 5, 8},
        {0, 4, 1, 3}, {2, 2, 3, 1}, {5, 7, 7, 5}, {1, 2, 0, 3}, {3, 0, 2, 1}, {7, 4, 5, 6},
        {0, 2, 1, 1}, {2, 0, 4, 14}, {5, 5, 7, 3}, {1, 0, 0, 1}, {4, 13, 3, 22}, {7, 2, 5, 4},
        {0, 0, 2, 22}, {3, 21, 4, 12}, {5, 3, 7, 1}, {2, 21, 1, 22}, {4, 11, 3, 20}, {7, 0, 5, 2},
    };

    /** Every code word, at the index of its data. */
    private static int[] words(int[] rows, int parity) {
        int[] w = new int[1 << rows.length];
        for (int d = 0; d < w.length; d++) {
            int p = 0;
            for (int r = 0; r < rows.length; r++) if ((d >> (rows.length - 1 - r) & 1) != 0) p ^= rows[r];
            w[d] = d << parity | p;
        }
        return w;
    }

    private final double[] a = new double[256], b = new double[256], c = new double[256];
    private double margin, errorRate;

    /** The frame repaired, or {@code frame} itself when it has no errors or too many. */
    byte[] repair(byte[] frame, double[] sure) {
        int[] raw = new int[8];
        double[][] y = new double[8][];
        for (int i = 0; i < 8; i++) y[i] = new double[LENGTH[i]];
        for (int s = 0; s < 72; s++) {
            int[] t = INTERLEAVE[s];
            raw[t[0]] |= (frame[s >> 2] >> (7 - 2 * (s & 3)) & 1) << t[1];
            raw[t[2]] |= (frame[s >> 2] >> (6 - 2 * (s & 3)) & 1) << t[3];
            y[t[0]][t[1]] = sure[2 * s];
            y[t[2]][t[3]] = sure[2 * s + 1];
        }
        int[] sent = new int[8];
        int u0 = best(GOLAY, y[0]);
        double ahead = margin;
        sent[0] = GOLAY[u0];
        int errors = Integer.bitCount(raw[0] ^ sent[0]), pr = 16 * u0;
        for (int i = 1; i < 7; i++) {
            int mask = 0;                                                               // the modulation, clause 7.4
            for (int k = 0; k < LENGTH[i]; k++) { pr = 173 * pr + 13849 & 0xFFFF; mask = mask << 1 | pr >>> 15; }
            for (int k = 0; k < LENGTH[i]; k++) if ((mask >> k & 1) != 0) y[i][k] = -y[i][k];
            int[] code = i < 4 ? GOLAY : HAMMING;
            sent[i] = code[best(code, y[i])] ^ mask;
            errors += Integer.bitCount(raw[i] ^ sent[i]);
        }
        sent[7] = raw[7];
        errorRate = 0.95 * errorRate + 0.000365 * errors;
        if (errors == 0 || errors >= ERRORS || ahead < MARGIN || errorRate > MOST_ERROR_RATE) return frame;
        byte[] f = new byte[18];
        for (int s = 0; s < 72; s++) {
            int[] t = INTERLEAVE[s];
            f[s >> 2] |= (byte) ((sent[t[0]] >> t[1] & 1) << (7 - 2 * (s & 3)) | (sent[t[2]] >> t[3] & 1) << (6 - 2 * (s & 3)));
        }
        return f;
    }

    /** The data of the code word that agrees best with all the bits ({@code y[0]}: the last one); {@code margin}: how far ahead it is. */
    private int best(int[] words, double[] y) {
        sums(a, y, 0); sums(b, y, 8); sums(c, y, 16);
        double first = -1e300, second = -1e300;
        int at = 0;
        for (int d = 0; d < words.length; d++) {
            int w = words[d];
            double s = a[w & 255] + b[w >> 8 & 255] + c[w >> 16];
            if (s > first) { second = first; first = s; at = d; } else if (s > second) second = s;
        }
        margin = 2 * (first - second);
        return at;
    }

    /** The sum of y over the 1 bits, for each value of the 8 bits from {@code from}. */
    private static void sums(double[] t, double[] y, int from) {
        t[0] = 0;
        for (int v = 1; v < 256; v++) {
            int low = Integer.numberOfTrailingZeros(v);
            t[v] = t[v & (v - 1)] + (from + low < y.length ? y[from + low] : 0);
        }
    }

    /**
     * The two bits of a C4FM symbol, put at {@code y[at]} and {@code y[at + 1]}. The curves follow how often such a level
     * was right in weak C4FM reception (measured with TrunkDeck's own demodulator): a level beyond the outer one is a
     * noise spike, so above about 3.2 it is trusted less the further out it is.
     */
    public static void c4fm(float level, double[] y, int at) {
        double v = level;
        if (!(v >= -1e6 && v <= 1e6)) { y[at] = y[at + 1] = 0; return; }                // NaN: nothing is known
        double a = Math.abs(v);
        double sign = a <= 3.2 ? Math.min(a, 1.5) : Math.max(0, 1.5 * (5.6 - a) / 2.4);
        y[at] = v < 0 ? sign : -sign;                                                  // first bit: the sign
        y[at + 1] = a <= 4.4 ? Math.max(-1.25, Math.min(1.3, a - 2)) : Math.max(0, 1.3 * (6 - a) / 1.6);   // second: outer or inner
    }

    /**
     * The same for a phase-modulated symbol (CQPSK / LSM, Phase 2): the level is the phase step in units of 45 degrees, so
     * it goes round at 4, where +3 and -3 are neighbours: there the first bit is unsure and the second is not.
     */
    public static void psk(float level, double[] y, int at) {
        double v = level;
        if (!(v >= -4.5 && v <= 4.5)) { y[at] = y[at + 1] = 0; return; }
        double a = Math.abs(v), sign = Math.max(0, Math.min(a, 4 - a));
        y[at] = v < 0 ? sign : -sign;
        y[at + 1] = a - 2;
    }

    /**
     * The mean distance of C4FM symbols from their nearest level, each counted as at most 2: below 0.6 on a weak signal, about
     * 0.9 on static. {@code n} levels from {@code from} on, round the end of the array.
     */
    public static double c4fmSpread(float[] levels, long from, int n) {
        double sum = 0;
        for (int k = 0; k < n; k++) {
            double a = Math.abs(levels[Math.floorMod(from + k, levels.length)]), d = Math.abs(a - (a >= 2 ? 3 : 1));
            sum += d <= 2 ? d : 2;                                                     // (also NaN)
        }
        return sum / Math.max(n, 1);
    }

    /** As {@link #c4fmSpread} for phase-modulated symbols: 0.5 on static, whose phases can be anything. */
    public static double pskSpread(float[] levels, long from, int n) {
        double sum = 0;
        for (int k = 0; k < n; k++) {
            double d = Math.abs(Math.abs(Math.abs((double) levels[Math.floorMod(from + k, levels.length)]) - 2) - 1);
            sum += d <= 1 ? d : 1;
        }
        return sum / Math.max(n, 1);
    }

    /** Symbols spread wider than this are static, not a weak signal. */
    public static final double C4FM_STATIC = 0.72, PSK_STATIC = 0.42;
}
