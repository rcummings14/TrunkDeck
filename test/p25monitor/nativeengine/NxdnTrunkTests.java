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
        Run(int receivers, List<Long> listed, List<Tx> air) throws Exception { this(receivers, listed, air, air); }
        /** What the control receiver hears and what the others do: each has its own antenna. */
        Run(int receivers, List<Long> listed, List<Tx> air, List<Tx> others) throws Exception {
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
            for (int k = 1; k < receivers; k++) src.add(new Sim("voice " + k, t0, 0, others));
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
                go("busy", NxdnTrunkTests::busy), go("search", NxdnTrunkTests::search), go("twice", NxdnTrunkTests::twice),
                go("elsewhere", NxdnTrunkTests::elsewhere), go("share", NxdnTrunkTests::share), go("noise", NxdnTrunkTests::noise),
                go("secondDeaf", NxdnTrunkTests::secondDeaf), go("firstDeaf", NxdnTrunkTests::firstDeaf),
                go("silent", NxdnTrunkTests::silent), go("fade", NxdnTrunkTests::fade), go("begins", NxdnTrunkTests::begins));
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
        Thread.sleep(20_500);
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

    /** The control channel is a listed one the control receiver does not cover: the free receiver finds it and gets free again. */
    static void elsewhere() throws Exception {
        Run r = new Run(2, List.of(CC, FAR), List.of(new Tx(FAR, NxdnAir.control(40, 400, 4002, 38, 0), 0, true), new Tx(FAR2, NxdnAir.call(400, 4002, 20), 4.5, false)));
        Thread.sleep(4_300);
        check(r.logged("found on") == 1 && r.logged("no control data") == 0, "elsewhere: found by the second receiver, without a search");
        check(r.e.ccTuner.covers(FAR) && "CONTROL CHANNEL LOCKED".equals(r.e.state()), "elsewhere: the control receiver has moved to it: " + r.e.state());
        Thread.sleep(8_200);
        check(seconds(r, 400) > 4.5, String.format(Locale.ROOT, "elsewhere: and the second one is free for a call: %.1f of 6.4 s", seconds(r, 400)));
        check(r.logged("found on") == 1, "elsewhere: it stays there");
        r.e.stop();
    }

    /** The control channel is outside the first window and the second receiver does not hear it: the first has to look itself. */
    static void secondDeaf() throws Exception {
        Run r = new Run(2, List.of(CC, FAR), List.of(new Tx(FAR, NxdnAir.control(40, 0, 0, 0, 0), 0, true)), List.of());
        Thread.sleep(20_000);
        check("CONTROL CHANNEL LOCKED".equals(r.e.state()) && r.e.ccTuner.covers(FAR), "second receiver deaf: the first finds the control channel: " + r.e.state() + ", " + r.e.msgTotal + " messages");
        r.e.stop();
    }

    /** The other way round: only the second receiver hears it. It is moved to the first once, then left where it is heard. */
    static void firstDeaf() throws Exception {
        Run r = new Run(2, List.of(CC, FAR), List.of(), List.of(new Tx(FAR, NxdnAir.control(40, 0, 0, 0, 0), 0, true)));
        Thread.sleep(24_000);
        long n = r.e.msgTotal;
        Thread.sleep(5_000);
        check(r.logged("found on") == 1 && r.logged("it is left to that receiver") == 1, "first receiver deaf: tried once, then left to the second");
        check("CONTROL CHANNEL LOCKED".equals(r.e.state()) && r.e.msgTotal - n > 40, "first receiver deaf: the control channel is received all the same: " + r.e.state() + ", " + (r.e.msgTotal - n) + " messages in 5 s");
        r.e.stop();
    }

    /** A dongle-sized window, eight listed channels of which one is far away: how the search spends its time. */
    static void share() throws Exception {
        long[] listed = {453_100_000, 453_200_000, 453_300_000, 453_425_000, 453_525_000, 453_625_000, 453_775_000, 460_000_000};
        IqSource src = new IqSource() {
            public double sampleRate() { return 2_400_000; } public long centerHz() { return 0; } public boolean tune(long hz) { return true; }
            public String name() { return "test"; } public void start(Listener l) {} public void stop() {} public boolean running() { return true; }
        };
        NativeEngine e = new NativeEngine(new App(Files.createTempDirectory("nx-share")), new NativeEngine.Listener() {
            public void callStarted(CallEvent ev) {} public void callUpdated(CallEvent ev) {} public void messages(int n, String last) {}
        });
        e.sys = new RadioSystem(); e.sys.kind = RadioSystem.NXDN_TRUNK;
        e.mode = NativeEngine.Mode.RTL;
        e.ccTuner = new Tuner(1, "T1", src, Tuner.Role.CONTROL); e.ccSource = src; e.tuners.add(e.ccTuner);
        e.ccFreqs = Arrays.stream(listed).boxed().toList();
        e.ccGroups = NativeEngine.groupChannels(e.ccFreqs, (long) (2 * e.ccTuner.halfSpan()));
        e.cc.retuneTo(NativeEngine.centerFor(e.ccGroups.get(0)), "start");
        int[] heard = new int[8];
        for (int k = 0; k < 80; k++) {
            e.cc.hunt(1_000_000L + k * 6000L);
            for (int c = 0; c < 8; c++) for (ChannelDecoder d : e.ccDecoders) if (d.freqHz == listed[c]) heard[c]++;
        }
        boolean most = true; for (int c = 0; c < 7; c++) most &= heard[c] >= 65;
        check(most && heard[7] == 10, "one receiver: passes of 80 in which each channel was heard: " + Arrays.toString(heard));
        Tuner two = new Tuner(2, "T2", src, Tuner.Role.ROAMING); e.tuners.add(two);
        e.cc.retuneTo(NativeEngine.centerFor(e.ccGroups.get(0)), "again");
        e.nxdnHousekeeping(System.currentTimeMillis());
        int own = 0, either = 0;
        for (int k = 0; k < 80; k++) {
            e.cc.hunt(2_000_000L + k * 6000L);
            two.lastRetuneAt = 0;   // six seconds have passed
            e.nxdnHousekeeping(System.currentTimeMillis()); e.nxdnHousekeeping(System.currentTimeMillis());
            Set<Long> now = new HashSet<>(e.nxdnVoice.keySet());
            for (ChannelDecoder d : e.ccDecoders) { now.add(d.freqHz); if (d.freqHz == 460_000_000) own++; }
            if (now.size() == 8) either++;
        }
        check(either == 80 && own == 10, "two receivers: all eight heard by one or the other in " + either + " passes of 80, the far one by the control receiver itself in " + own);
    }

    static float[][] cut(float[][] s, double from, double to) {
        return new float[][]{Arrays.copyOfRange(s[0], (int) (from * 48_000), (int) (to * 48_000)), Arrays.copyOfRange(s[1], (int) (from * 48_000), (int) (to * 48_000))};
    }
    static long started(Run r) { synchronized (r.calls) { return r.calls.size(); } }

    /** A call that is assigned again and again and not heard at all: one call, one missed call. */
    static void silent() throws Exception {
        Run r = new Run(1, List.of(CC, NEAR), List.of(new Tx(CC, NxdnAir.control(80, 300, 4001, 11, 0), 0, false), new Tx(CC, NxdnAir.control(40, 0, 0, 0, 0), 6.4, true)));
        Thread.sleep(5_000);
        check(started(r) == 1 && r.e.missed.isEmpty(), "silent call: one call while it is assigned: " + started(r));
        Thread.sleep(6_500);
        long n = r.e.missed.values().stream().mapToLong(Long::longValue).sum();
        check(n == 1 && r.logged("no NXDN voice decoded") == 1, "silent call: counted as missed once: " + r.e.missed);
        check(started(r) == 1 && r.logged("NXDN (untested) TG 300") == 1, "silent call: one line in the call log: " + started(r));
        check(r.e.follows == 0 && r.calls.get(0).ended, "silent call: over once the assignments stop, not counted as decoded");
        r.e.stop();
    }

    /** A call that fades for two seconds and comes back without its header: both parts have its talkgroup, and nothing follows the end. */
    static void fade() throws Exception {
        float[][] call = NxdnAir.call(300, 4001, 30);
        Run r = new Run(1, List.of(CC, NEAR), List.of(new Tx(CC, NxdnAir.control(40, 300, 4001, 11, 0), 0, true),
                new Tx(NEAR, cut(call, 0, 3.5), 1.5, false), new Tx(NEAR, cut(call, 5.5, call[0].length / 48_000.0 - 0.01), 7.0, false)));
        Thread.sleep(16_000);
        StringBuilder all = new StringBuilder(); boolean named = true;
        synchronized (r.calls) { for (CallEvent c : r.calls) { all.append(" TG ").append(c.talkgroup).append(" from ").append(c.radioId); named &= c.talkgroup == 300 && c.radioId == 4001; } }
        check(started(r) == 2 && named, "fading call: its two parts, both named:" + all);
        check(r.logged("TG 0 from") == 0, "fading call: never TG 0");
        check(r.e.missed.isEmpty(), "fading call: not missed: " + r.e.missed);
        check(seconds(r, 300) > 5, String.format(Locale.ROOT, "fading call: %.1f s heard", seconds(r, 300)));
        r.e.stop();
    }

    /** A call begins on a listed channel that was quiet for minutes, stronger than the control channel: the receiver is not restarted. */
    static void begins() throws Exception {
        java.util.concurrent.atomic.AtomicInteger asks = new java.util.concurrent.atomic.AtomicInteger();
        class Src implements IqSource, IqSource.UsbRestartable {
            public double sampleRate() { return 2_400_000; } public long centerHz() { return 453_150_000L; } public boolean tune(long hz) { return true; }
            public String name() { return "test"; } public void start(Listener l) {} public void stop() {} public boolean running() { return true; }
            public void requestUsbRestart(String why) { asks.incrementAndGet(); }
        }
        NativeEngine e = new NativeEngine(new App(Files.createTempDirectory("nx-begin")), new NativeEngine.Listener() {
            public void callStarted(CallEvent ev) {} public void callUpdated(CallEvent ev) {} public void messages(int n, String last) {}
        });
        e.sys = new RadioSystem(); e.sys.kind = RadioSystem.NXDN_TRUNK;
        Src src = new Src();
        e.ccTuner = new Tuner(1, "T1", src, Tuner.Role.CONTROL); e.ccSource = src; e.tuners.add(e.ccTuner);
        ChannelDecoder cc = e.nxdnDecoder(e.ccTuner, CC), quiet = e.nxdnDecoder(e.ccTuner, NEAR);
        e.ccDecoders.clear(); e.ccDecoders.add(cc); e.ccDecoders.add(quiet);
        long t = System.currentTimeMillis();
        cc.signalDb = -47.6; cc.lastFrameAt = t;
        quiet.samples = 48_000L * 300; quiet.spread = 800; quiet.syncPower = -48.9; quiet.signalDb = -46; quiet.lastFrameAt = t - 200_000;
        check(quiet.carrierWithoutFrame(t), "a call begins: it looks like a signal without frames, as in the report");
        for (int k = 0; k < 8; k++, t += 250) { cc.lastFrameAt = t; e.watchSync(t); }
        check(asks.get() == 0 && quiet.syncResetTotal == 0, "a call begins: no reset and no receiver restart (" + quiet.syncResetTotal + ", " + asks.get() + ")");
        for (int k = 0; k < 40; k++, t += 250) { cc.lastFrameAt = t; e.watchSync(t); }
        check(asks.get() == 0 && quiet.syncResetTotal == 1, "ten seconds without a frame: its decoder is reset, the receiver is not restarted (" + quiet.syncResetTotal + ", " + asks.get() + ")");
        t += 62_000;
        for (int k = 0; k < 40; k++, t += 250) e.watchSync(t);
        check(asks.get() >= 1, "nothing decoded on any channel: the receiver is restarted as before (" + asks.get() + ")");
    }

    /** A weak NXDN channel gone quiet is not a signal without frames; one with a carrier the decoder cannot read is. */
    static void noise() throws Exception {
        ChannelDecoder d = new ChannelDecoder(48000, 0, 0, new p25monitor.p25.P25Framer.Listener() {}, 0);
        d.nxdn = new p25monitor.nxdn.NxdnDecoder(new p25monitor.nxdn.NxdnDecoder.Listener() {
            public void call(p25monitor.nxdn.NxdnMessage m, boolean control) { d.lastFrameAt = System.currentTimeMillis(); }
            public void voice(byte[][] frames) { d.lastFrameAt = System.currentTimeMillis(); }
            public void release(p25monitor.nxdn.NxdnMessage m) {}
            public void message(p25monitor.nxdn.NxdnMessage m, String text) { d.lastFrameAt = System.currentTimeMillis(); }
        });
        float[][] sig = NxdnAir.control(40, 0, 0, 0, 0);
        double p = 0; for (int k = 0; k < sig[0].length; k++) p += sig[0][k] * sig[0][k] + sig[1][k] * sig[1][k];
        double sd = Math.sqrt(p / sig[0].length / 2);
        Random r = new Random(1);
        feed(d, sig, 0.9 * sd, 3, r);
        double level = d.syncPower;
        check(!Double.isNaN(level), "weak NXDN signal: its level is measured from its own frames");
        feed(d, null, 0.9 * sd, 60, r);
        check(d.syncPower == level && d.afcHz == 0, String.format(Locale.ROOT, "a minute of noise changes neither that level nor the filter (%.1f dB, %.0f Hz)", d.syncPower, d.afcHz));
        long later = System.currentTimeMillis() + 100_000;
        check(d.signalDb >= d.syncPower - 8 && !d.resyncCarrier(later), String.format(Locale.ROOT, "noise only %.1f dB below it is not taken for a signal", d.syncPower - d.signalDb));
        float[][] tone = new float[2][48000];
        for (int k = 0; k < 48000; k++) { tone[0][k] = (float) (2 * sd * Math.cos(0.02 * Math.sin(k * 0.05))); tone[1][k] = (float) (2 * sd * Math.sin(0.02 * Math.sin(k * 0.05))); }
        feed(d, tone, 0.1 * sd, 3, r);
        check(d.resyncCarrier(later), "a carrier with no frames still gets the decoder reset");
    }
    static void feed(ChannelDecoder d, float[][] s, double sd, int seconds, Random r) {
        for (int b = 0, at = 0; b < seconds * 20; b++) {
            float[] i = new float[2400], q = new float[2400];
            for (int k = 0; k < 2400; k++) {
                if (s != null) { i[k] = s[0][at]; q[k] = s[1][at]; if (++at == s[0].length) at = 0; }
                i[k] += (float) (sd * r.nextGaussian()); q[k] += (float) (sd * r.nextGaussian());
            }
            d.process(i, q, 2400);
        }
    }
}
