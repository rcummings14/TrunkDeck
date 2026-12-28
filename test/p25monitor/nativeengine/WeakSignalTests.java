package p25monitor.nativeengine;

import p25monitor.DemodBench;
import p25monitor.dsp.*;
import p25monitor.p25.*;
import java.util.*;

/** P25 Phase 1 voice from weak, fading and distorted signals (all made up): how much of it comes out right. */
public final class WeakSignalTests {
    /** Name, signal to noise (dB), fades per second (0 = steady), echo (us, 0 = none), CQPSK, least share of right voice frames (%), of voice blocks. */
    record Case(String name, double snr, double fades, double echo, boolean cqpsk, double right, double blocks) {}
    static final Case[] CASES = {
        new Case("good signal", 14, 0, 0, false, 99.5, 100), new Case("weak", 9, 0, 0, false, 93, 100), new Case("very weak", 7, 0, 0, false, 75, 98),
        new Case("fading", 20, 8, 0, false, 92, 98), new Case("weak and fading", 15, 8, 0, false, 82, 98), new Case("fast fading", 20, 40, 0, false, 90, 98),
        new Case("strong with an echo", 35, 0, 60, false, 74, 99), new Case("CQPSK, fading", 18, 8, 0, true, 91, 98)};

    public static void main(String[] a) {
        List<byte[]> bank = DemodTests.bank();
        int bad = 0;
        for (var r : Arrays.stream(CASES).parallel().map(c -> run(c, bank)).toList()) { System.out.println(r); if (r.startsWith("  FAIL")) bad++; }
        String n = noise(); System.out.println(n); if (n.startsWith("  FAIL")) bad++;
        System.out.println("WeakSignalTests: " + (CASES.length + 1 - bad) + " passed, " + bad + " failed");
        System.exit(bad == 0 ? 0 : 1);
    }

    static String run(Case c, List<byte[]> bank) {
        Random r = new Random(5);
        List<byte[]> sent = new ArrayList<>();
        int[] dibits = DemodBench.voiceDibits(bank, 220, sent, r);
        float[] x = c.cqpsk ? new CqpskModulator().modulate(dibits) : new C4fmModulator().modulate(dibits);
        if (c.fades > 0) x = fade(x, c.fades, r);
        double[][] paths = c.echo > 0 ? new double[][]{{0, 1, 0}, {c.echo, 0.75, 3}} : new double[][]{{0, 1, 0}};
        int[] got = decode(DemodBench.channel(x, paths, 200, c.snr, 0, r), sent);
        double right = 100.0 * got[0] / sent.size(), blocks = 100.0 * got[1] / 220;
        return String.format(Locale.ROOT, "%s%s: %.1f %% of the voice right (at least %.1f), %.1f %% of the blocks (at least %.0f)", right >= c.right && blocks >= c.blocks ? "  ok    " : "  FAIL  ", c.name, right, c.right, blocks, c.blocks);
    }

    /** After a transmission, static: not one voice block may be made of it. */
    static String noise() {
        Random r = new Random(3);
        List<byte[]> sent = new ArrayList<>();
        float[] x = new C4fmModulator().modulate(DemodBench.voiceDibits(DemodTests.bank(), 21, sent, r));
        float[] y = Arrays.copyOf(DemodBench.channel(x, new double[][]{{0, 1, 0}}, 0, 20, 0, r), x.length + 2 * 48000 * 60);
        for (int k = x.length; k < y.length; k++) y[k] = (float) (0.3 * r.nextGaussian());
        int[] got = decode(y, sent);
        return (got[1] == 21 ? "  ok    " : "  FAIL  ") + "a minute of static after a transmission of 21 blocks: " + got[1] + " blocks";
    }

    /** {right voice frames, voice blocks}; a frame is right when the vocoder's own correction would read it as it was sent. */
    static int[] decode(float[] sig, List<byte[]> sent) {
        Set<String> want = new HashSet<>();
        for (byte[] s : sent) want.add(Arrays.toString(s));
        int[] got = new int[2];
        ChannelDecoder d = new ChannelDecoder(48000, 0, 0, new P25Framer.Listener() {
            public void ldu(int nac, int duid, byte[][] f, P25Framer.LinkControl lc, P25Framer.EncryptionSync e) { got[1]++; for (byte[] x : f) if (want.contains(Arrays.toString(x))) got[0]++; }
        }, 0, ChannelDecoder.Modulation.AUTO, false, -1);
        for (int s = 0, n = sig.length / 2; s < n; s += 2400) {
            int m = Math.min(2400, n - s);
            float[] i = new float[m], q = new float[m];
            for (int k = 0; k < m; k++) { i[k] = sig[2 * (s + k)]; q[k] = sig[2 * (s + k) + 1]; }
            d.process(i, q, m);
        }
        return got;
    }

    /** Fading as on a moving radio: many paths of about equal strength. */
    static float[] fade(float[] x, double hz, Random r) {
        int paths = 12;
        double[] f = new double[paths], at = new double[paths];
        for (int k = 0; k < paths; k++) { f[k] = hz * Math.cos(2 * Math.PI * (k + r.nextDouble()) / paths); at[k] = r.nextDouble() * 2 * Math.PI; }
        float[] y = new float[x.length];
        for (int i = 0; i < x.length / 2; i++) {
            double re = 0, im = 0;
            for (int k = 0; k < paths; k++) { double p = 2 * Math.PI * f[k] * i / 48000 + at[k]; re += Math.cos(p); im += Math.sin(p); }
            re /= Math.sqrt(paths); im /= Math.sqrt(paths);
            y[2 * i] = (float) (x[2 * i] * re - x[2 * i + 1] * im); y[2 * i + 1] = (float) (x[2 * i] * im + x[2 * i + 1] * re);
        }
        return y;
    }
}
