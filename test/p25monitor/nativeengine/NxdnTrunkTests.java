package p25monitor.nativeengine;

import p25monitor.*;
import p25monitor.nxdn.NxdnAir;
import p25monitor.sdr.IqSource;
import java.nio.file.Files;
import java.util.*;

/**
 * NXDN Type-C trunking with the whole engine on simulated receivers: a call outside the control receiver's window goes
 * to the second one, the search for a control channel does not cut a call off, and the counters count. The signals and
 * the site are made up.
 */
public final class NxdnTrunkTests {
    static int pass, fail;
    static synchronized void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    static final long CC = 453_100_000L, NEAR = 453_200_000L, FAR = 460_100_000L, FAR2 = 461_500_000L;
    static final int RATE = 480_000;

    /** A transmission: 48 kHz I/Q on a frequency, from {@code at} seconds, over and over or once. */
    record Tx(long hz, float[][] iq, double at, boolean loop) {}

    /** A receiver that can be tuned anywhere on a made-up band. */
    static final class Sim implements IqSource {
        final List<Tx> air; final String name; final long t0;
        volatile long center; volatile boolean run; Thread th;
        Sim(String name, long t0, long center, List<Tx> air) { this.name = name; this.t0 = t0; this.center = center; this.air = air; }
        public double sampleRate() { return RATE; }
        public long centerHz() { return center; }
        public boolean tune(long hz) { center = hz; return true; }
        public String name() { return name; }
        public boolean running() { return run; }
        public void stop() { run = false; }
        public void start(Listener l) {
            run = true;
            th = new Thread(() -> {
                Random r = new Random(name.hashCode());
                int n = RATE / 50, up = RATE / 48_000;
                for (long block = 0; run; block++) {
                    long due = t0 + (block + 1) * 20_000_000L, c = center;
                    float[] oi = new float[n], oq = new float[n];
                    for (int k = 0; k < n; k++) { oi[k] = (float) r.nextGaussian() * 0.003f; oq[k] = (float) r.nextGaussian() * 0.003f; }
                    for (Tx x : air) {
                        double off = x.hz - c;
                        if (Math.abs(off) > RATE * 0.48) continue;
                        long first = block * n - Math.round(x.at * RATE);
                        int len = x.iq[0].length;
                        double step = 2 * Math.PI * off / RATE, ph = step * ((block * n) % RATE);
                        for (int k = 0; k < n; k++, ph += step) {
                            long s = first + k;
                            if (s < 0) continue;
                            long at = s / up;
                            if (at >= len - 1) { if (!x.loop) break; at %= len - 1; }
                            float w = (s % up) / (float) up;
                            int a = (int) at;
                            float i = x.iq[0][a] * (1 - w) + x.iq[0][a + 1] * w, q = x.iq[1][a] * (1 - w) + x.iq[1][a + 1] * w;
                            float cs = (float) Math.cos(ph), sn = (float) Math.sin(ph);
                            oi[k] += i * cs - q * sn; oq[k] += i * sn + q * cs;
                        }
                    }
                    l.samples(oi, oq, n);
                    long wait = due - System.nanoTime();
                    if (wait > 0) try { Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000)); } catch (InterruptedException e) { return; }
                }
            }, name);
            th.setDaemon(true);
            th.start();
        }
    }

    static final class Run {
        final NativeEngine e; final List<CallEvent> calls = Collections.synchronizedList(new ArrayList<>());
        Run(int receivers, List<Long> listed, List<Tx> air) throws Exception {
            e = new NativeEngine(new App(Files.createTempDirectory("nx-trunk")), new NativeEngine.Listener() {
                public void callStarted(CallEvent ev) { calls.add(ev); }
                public void callUpdated(CallEvent ev) {}
                public void messages(int n, String last) {}
            });
            RadioSystem s = new RadioSystem();
            s.kind = RadioSystem.NXDN_TRUNK;
            s.controlChannelsMHz = new ArrayList<>();
            for (long f : listed) s.controlChannelsMHz.add(f / 1e6);
            s.nxdnChannels.put(11, NEAR / 1e6); s.nxdnChannels.put(37, FAR / 1e6); s.nxdnChannels.put(38, FAR2 / 1e6);
            long t0 = System.nanoTime() + 200_000_000L;
            List<IqSource> src = new ArrayList<>();
            src.add(new Sim("control", t0, 453_150_000L, air));
            for (int k = 1; k < receivers; k++) src.add(new Sim("voice " + k, t0, 0, air));
            e.audioSinkOverride = new BusySite.VirtualSpeaker();
            e.huntable = true;
            e.startCustom(s, src);
        }
        long logged(String part) { return e.recentLog().stream().filter(x -> x.contains(part)).count(); }
    }

    interface Body { void run() throws Exception; }
    static Thread go(String name, Body b) {
        Thread t = new Thread(() -> { try { b.run(); } catch (Throwable x) { x.printStackTrace(); check(false, name + ": " + x); } }, name);
        t.start();
        return t;
    }

    public static void main(String[] a) throws Exception {
        System.setProperty("trunkdeck.profile", Files.createTempDirectory("td-nxt").toString());
        List<Thread> all = List.of(go("second", NxdnTrunkTests::second), go("single", NxdnTrunkTests::single),
                go("busy", NxdnTrunkTests::busy), go("search", NxdnTrunkTests::search), go("twice", NxdnTrunkTests::twice));
        for (Thread t : all) t.join();
        System.out.println("NxdnTrunkTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static double seconds(Run r, int tg) { double s = 0; synchronized (r.calls) { for (CallEvent c : r.calls) if (c.talkgroup == tg) s += c.durationMs / 1000.0; } return s; }

    /** A call far outside the control receiver's window, with a second receiver; every 5th control message damaged. */
    static void second() throws Exception {
        Run r = new Run(2, List.of(CC), List.of(new Tx(CC, NxdnAir.control(40, 300, 4001, 37, 5), 0, true), new Tx(FAR, NxdnAir.call(300, 4001, 20), 1.5, false)));
        Thread.sleep(9_500);
        check(r.logged("Voice tuner T2 ->") >= 1, "second receiver: moved to the call's channel");
        check(seconds(r, 300) > 4.5, String.format(Locale.ROOT, "second receiver: %.1f s heard of a 6.4 s call", seconds(r, 300)));
        check(r.e.follows == 1, "calls decoded this session: " + r.e.follows + " (1 made)");
        check(r.e.missed.isEmpty() && r.logged("not followed") == 0, "nothing reported as missed: " + r.e.missed);
        check(r.e.peakConcurrent == 1, "peak calls at once: " + r.e.peakConcurrent);
        check(r.e.tsbkBad >= 10 && r.e.tsbkBad < r.e.msgTotal, "failed CRC counted: " + r.e.tsbkBad + " beside " + r.e.msgTotal + " decoded");
        check(r.logged("no control data") == 0, "the control receiver stays on its control channel");
        r.e.stop();
    }

    /** The same call with one receiver. */
    static void single() throws Exception {
        Run r = new Run(1, List.of(CC), List.of(new Tx(CC, NxdnAir.control(40, 300, 4001, 37, 0), 0, true), new Tx(FAR, NxdnAir.call(300, 4001, 10), 1.5, false)));
        Thread.sleep(6_000);
        check(r.logged("there is no second receiver") == 1, "one receiver: the log says so once");
        check(r.e.missed.values().stream().mapToLong(Long::longValue).sum() == 1, "one receiver: counted as a missed call: " + r.e.missed);
        check(r.e.usage.getOrDefault(FAR, 0.0) <= 1.01, "a repeated assignment is one use of its channel: " + r.e.usage);
        check(r.e.follows == 0 && r.e.tsbkBad <= 2, "no call and no failures counted: " + r.e.follows + ", " + r.e.tsbkBad);
        r.e.stop();
    }

    /** The second receiver is on a call when another talkgroup is assigned elsewhere: it is not taken away. */
    static void busy() throws Exception {
        float[][] one = NxdnAir.control(40, 300, 4001, 37, 0), two = NxdnAir.control(40, 400, 4002, 38, 0);
        Run r = new Run(2, List.of(CC), List.of(new Tx(CC, one, 0, false), new Tx(CC, two, 3.4, true),
                new Tx(FAR, NxdnAir.call(300, 4001, 20), 1.0, false), new Tx(FAR2, NxdnAir.call(400, 4002, 28), 3.4, false)));
        Thread.sleep(14_500);
        check(seconds(r, 300) > 4.5, String.format(Locale.ROOT, "busy receiver: the first call is heard to its end (%.1f of 6.4 s)", seconds(r, 300)));
        check(r.logged("no other receiver is free") == 1, "busy receiver: the log says none is free");
        check(seconds(r, 400) > 2, String.format(Locale.ROOT, "then it takes the other call (%.1f s heard)", seconds(r, 400)));
        r.e.stop();
    }

    /** No control channel on the air, and a call on another listed channel. */
    static void search() throws Exception {
        Run r = new Run(1, List.of(CC, NEAR, FAR), List.of(new Tx(NEAR, NxdnAir.call(300, 4001, 40), 3, false)));
        Thread.sleep(14_800);
        boolean moved = r.logged("no control data") > 0;
        check(!moved, "search: the receiver is not moved during a call");
        Thread.sleep(8_500);
        check(r.logged("no control data") >= 1, "search: it goes on after the call");
        check(seconds(r, 300) > 11.5, String.format(Locale.ROOT, "search: %.1f s heard of a 12.8 s call", seconds(r, 300)));
        check(r.e.follows == 1, "search: one call counted: " + r.e.follows);
        r.e.stop();
    }

    /** The voice channel is listed as a control channel too, and assigned: its voice must not be played twice. */
    static void twice() throws Exception {
        Run r = new Run(1, List.of(CC, NEAR), List.of(new Tx(CC, NxdnAir.control(40, 300, 4001, 11, 0), 0, true), new Tx(NEAR, NxdnAir.call(300, 4001, 15), 1.5, false)));
        Thread.sleep(8_500);
        double s = seconds(r, 300);
        check(s > 3.5 && s < 6.5, String.format(Locale.ROOT, "voice channel listed as a control channel: %.1f s of a 4.8 s call", s));
        r.e.stop();
    }
}
