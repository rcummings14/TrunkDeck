package p25monitor.nativeengine;

import p25monitor.*;
import p25monitor.dsp.*;
import p25monitor.p25.*;
import p25monitor.sdr.IqSource;
import java.nio.file.Files;
import java.util.*;
import java.util.stream.IntStream;

/**
 * P25 calls that begin while the channel filter is off the channel, pulled there by a weak signal beside it, and calls next
 * to another of the system's channels. All signals are made up.
 */
public final class OffChannelTests {
    static int pass, fail;
    static synchronized void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }
    static final int RATE = 48000, BLOCK = 2621;   // what one USB read of an RTL-SDR comes to
    static final double NOISE = 0.0009;

    public static void main(String[] a) throws Exception {
        for (boolean lsm : new boolean[]{false, true})
            for (var m : new ChannelDecoder.Modulation[]{ChannelDecoder.Modulation.AUTO, ChannelDecoder.Modulation.C4FM, ChannelDecoder.Modulation.LSM}) begins(lsm, m);
        drift();
        neighbour(7500); neighbour(-7500);
        System.out.println("OffChannelTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static float[] call(int blocks, int seed, boolean lsm) {
        int[] d = DemodBench.voiceDibits(DemodTests.bank(), blocks, new ArrayList<>(), new Random(seed));
        return lsm ? new CqpskModulator().modulate(d) : new C4fmModulator().modulate(d);
    }
    static float[] noise(double seconds, int seed) {
        float[] x = new float[2 * (int) (seconds * RATE)];
        Random r = new Random(seed);
        for (int k = 0; k < x.length; k++) x[k] = (float) (NOISE * r.nextGaussian());
        return x;
    }
    static void add(float[] to, double at, float[] x, double hz, double level) {
        int from = (int) (at * RATE);
        double w = 2 * Math.PI * hz / RATE;
        for (int k = 0; k < x.length / 2 && from + k < to.length / 2; k++) {
            double c = Math.cos(w * k) * level, s = Math.sin(w * k) * level;
            to[2 * (from + k)] += (float) (x[2 * k] * c - x[2 * k + 1] * s);
            to[2 * (from + k) + 1] += (float) (x[2 * k] * s + x[2 * k + 1] * c);
        }
    }
    static void feed(ChannelDecoder d, float[] iq) {
        for (int s = 0; s + BLOCK <= iq.length / 2; s += BLOCK) {
            float[] i = new float[BLOCK], q = new float[BLOCK];
            for (int k = 0; k < BLOCK; k++) { i[k] = iq[2 * (s + k)]; q[k] = iq[2 * (s + k) + 1]; }
            d.process(i, q, BLOCK);
        }
    }

    /** Two strong calls of 16 voice blocks each, with the filter up to 7 kHz off when the first begins. */
    static void begins(boolean lsm, ChannelDecoder.Modulation m) {
        int[] heard = IntStream.rangeClosed(-14, 14).parallel().map(o -> {
            float[] c = call(16, 40, lsm), iq = noise(2 + c.length / 2.0 / RATE, 1);
            double len = 16 * 0.18;
            iq = Arrays.copyOf(iq, 2 * (int) ((2.5 + 2 * len) * RATE));
            float[] n = noise(2.5 + 2 * len, 1); System.arraycopy(n, 0, iq, 0, Math.min(n.length, iq.length));
            add(iq, 0.5, c, 100, 0.5); add(iq, 1.5 + len, c, 100, 0.5);
            int[] got = new int[1];
            feed(new ChannelDecoder(RATE, 0, 0, new P25Framer.Listener() {
                public void ldu(int nac, int duid, byte[][] f, P25Framer.LinkControl lc, P25Framer.EncryptionSync e) { got[0]++; }
            }, o * 500.0, m, false, -1), iq);
            return got[0];
        }).toArray();
        int least = Arrays.stream(heard).min().orElse(0);
        check(least >= 24, (lsm ? "LSM" : "C4FM") + " signal, demodulator " + m + ": of 32 voice blocks, at least " + least + " heard from every one of 29 filter positions");
    }

    /** Between two calls something moves the filter: it goes back to where the last call was. */
    static void drift() {
        ChannelDecoder d = new ChannelDecoder(RATE, 0, 0, new P25Framer.Listener() {}, 0, ChannelDecoder.Modulation.AUTO, false, -1);
        float[] iq = noise(4, 2);
        add(iq, 0.3, call(12, 7, false), 0, 0.5);
        feed(d, iq);
        double before = d.afcHz;
        d.afcHz = before - 2000; d.ch.setOffset(d.afcHz);
        feed(d, noise(2, 3));
        check(Math.abs(d.afcHz - before) < 1, String.format(Locale.ROOT, "between calls the filter returns to the channel (%.0f Hz from it)", d.afcHz - before));
    }

    /** Two listed channels 7.5 kHz apart: a call on one is not a call on the other, and does not spoil the next call there. */
    static void neighbour(int off) throws Exception {
        long f = 159_000_000L;
        List<CallEvent> calls = Collections.synchronizedList(new ArrayList<>());
        NativeEngine e = new NativeEngine(new App(Files.createTempDirectory("off-ch")), new NativeEngine.Listener() {
            public void callStarted(CallEvent ev) { calls.add(ev); } public void callUpdated(CallEvent ev) {} public void messages(int n, String last) {}
        });
        IqSource src = new IqSource() {
            public double sampleRate() { return RATE; } public long centerHz() { return f; } public boolean tune(long hz) { return true; }
            public String name() { return "test"; } public void start(Listener l) {} public void stop() {} public boolean running() { return true; }
        };
        e.sys = new RadioSystem(); e.sys.kind = "conventional"; e.conventional = true;
        e.ccFreqs = List.of(f, f + off);
        Tuner t = new Tuner(1, "T1", src, Tuner.Role.CONTROL);
        e.ccTuner = t; e.ccSource = src; e.tuners.add(t);
        ChannelDecoder d = e.voiceDecoder(t, f);
        float[] iq = noise(4, 4);
        add(iq, 0.5, call(16, 9, false), off, 0.5);
        feed(d, iq);
        check(calls.isEmpty(), "a call on the channel " + off + " Hz away is not shown on this one: " + calls.size() + " shown");
        long before = d.nidOk();
        iq = noise(3.6, 5);
        add(iq, 0.3, call(16, 11, false), 50, 0.5);
        feed(d, iq);
        check(!calls.isEmpty() && d.nidOk() - before >= 14 && Math.abs(d.afcHz) < 500, String.format(Locale.ROOT, "the next call on this channel is heard: %d of 16 blocks, filter %.0f Hz off", d.nidOk() - before, d.afcHz));
    }
}
