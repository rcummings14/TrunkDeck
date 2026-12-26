package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.BusySite;
import p25monitor.RadioSystem;
import p25monitor.p25.P25Framer;
import p25monitor.sdr.IqSource;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A P25 control channel that is heard but gives no messages comes back without STOP and START, and the site's other
 * listed control channel, idle, does not get the receiver restarted. Seen on a site with two control channels 12.5 kHz
 * apart; the signals and frequencies here are made up.
 */
public final class ControlRecoveryTests {
    static int pass, fail;
    static synchronized void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) throws Exception {
        try {
            Thread[] live = {live("lsm"), live("auto")};
            if (!Boolean.getBoolean("liveOnly")) { stages(); weakSite(); idleAlternate(); report(); }
            for (Thread t : live) t.join();
        } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("ControlRecoveryTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static final long CC = 414_137_500L;
    static RadioSystem system(String demod) {
        RadioSystem s = new RadioSystem();
        s.nativeModulation = demod;
        s.controlChannelsMHz = new ArrayList<>(List.of(CC / 1e6, (CC + 12_500) / 1e6));
        return s;
    }
    static NativeEngine engine() throws Exception { return new NativeEngine(new App(Files.createTempDirectory("cc-rec")), new NativeEngine.Listener() {
        public void callStarted(p25monitor.CallEvent e) {}
        public void callUpdated(p25monitor.CallEvent e) {}
        public void messages(int n, String last) {}
    }); }
    static long logged(NativeEngine e, String part) { return e.recentLog().stream().filter(x -> x.contains(part)).count(); }

    /** The whole engine on a simulated site: its decoders are swapped for ones that hear every frame and pass on no message. */
    static Thread live(String demod) {
        Thread t = new Thread(() -> {
            try {
                RadioSystem s = system(demod);
                NativeEngine e = engine();
                e.audioSinkOverride = new BusySite.VirtualSpeaker();
                e.huntable = true;
                e.startCustom(s, new SyntheticSource(s, 0x293), null);
                long until = System.currentTimeMillis() + 12_000;
                while (e.msgTotal < 40 && System.currentTimeMillis() < until) Thread.sleep(50);
                check(e.msgTotal >= 40, demod + ": the simulated control channel decodes (" + e.msgTotal + " messages)");
                synchronized (e) {
                    List<ChannelDecoder> deaf = new ArrayList<>();
                    for (ChannelDecoder d : e.ccDecoders)
                        deaf.add(new ChannelDecoder(e.ccTuner.decoderRate(), e.ccTuner.decoderCenter(d.freqHz), d.freqHz, new P25Framer.Listener() {}, 0, e.modulation(), e.lsmPreferred, -1));
                    e.ccDecoders.clear();
                    e.ccDecoders.addAll(deaf);
                }
                Thread.sleep(4500);
                long stuck = e.msgTotal;
                check(e.state().equals("SYNC - NO CONTROL DATA"), demod + ": jammed, it reads as in the report: " + e.state());
                long at = System.currentTimeMillis();
                while (e.msgTotal < stuck + 40 && System.currentTimeMillis() < at + 20_000) Thread.sleep(50);
                check(e.msgTotal >= stuck + 40, String.format(Locale.ROOT, "%s: messages again without STOP and START, %.1f s later", demod, (System.currentTimeMillis() - at) / 1000.0));
                Thread.sleep(1500);
                check(logged(e, "can be read again") == 1, demod + ": the log says so once");
                e.stop();
            } catch (Throwable x) { x.printStackTrace(); check(false, demod + ": " + x); }
        });
        t.start();
        return t;
    }

    static final class Src implements IqSource, IqSource.UsbRestartable {
        final AtomicInteger asks = new AtomicInteger();
        public void requestUsbRestart(String w) { asks.incrementAndGet(); }
        public double sampleRate() { return 480_000; }
        public long centerHz() { return CC - 100_000; }
        public String name() { return "test source"; }
        public boolean tune(long hz) { return true; }
        public void start(Listener l) {}
        public void stop() {}
        public boolean running() { return true; }
    }

    /** An engine that is not running, on made-up time: 1,000 s after START. */
    static final long T0 = 1_000_000_000L;
    static NativeEngine bench(String demod, Src src) throws Exception {
        NativeEngine e = engine();
        e.sys = system(demod);
        e.mode = NativeEngine.Mode.RTL;
        e.ccTuner = new Tuner(1, "T1", src, Tuner.Role.CONTROL);
        e.ccTuner.center = e.ccCenter = CC - 100_000;
        e.ccSource = src;
        e.tuners.add(e.ccTuner);
        e.ccFreqs = List.of(CC, CC + 12_500);
        e.ccGroups = List.of(List.of(CC, CC + 12_500));
        e.cc.buildDecoders(-1);
        e.startedAt = T0 - 1_000_000;
        e.lastTsbkAt = T0;
        e.ccFreqHz = CC;
        return e;
    }
    /** One search pass every 6 s from T0, the first channel framing all along. Returns how often the decoders were new. */
    static int pass(NativeEngine e, long from, long to) {
        int fresh = 0;
        for (long t = from; t <= to; t += 6000) {
            for (ChannelDecoder d : e.ccDecoders) if (d.freqHz == CC && d.p2 == null) d.lastFrameAt = t;
            ChannelDecoder was = e.ccDecoders.get(0);
            e.cc.hunt(t);
            if (e.ccDecoders.get(0) != was) fresh++;
        }
        return fresh;
    }

    static void stages() throws Exception {
        Src src = new Src();
        NativeEngine e = bench("lsm", src);
        check(e.ccDecoders.size() == 2, "both control channels have a decoder");
        check(pass(e, T0 + 6000, T0 + 6000) == 1 && src.asks.get() == 0, "6 s: the decoder is started again, the receiver is not");
        check(pass(e, T0 + 12000, T0 + 24000) == 0 && src.asks.get() == 0, "then it gets time to lock");
        pass(e, T0 + 30000, T0 + 30000);
        check(src.asks.get() == 1, "30 s: the receiver is restarted");
        pass(e, T0 + 36000, T0 + 600_000);
        check(src.asks.get() == 1, "not again for 10 minutes (" + src.asks.get() + ")");
        pass(e, T0 + 606_000, T0 + 660_000);
        check(src.asks.get() == 2, "then once more");
        check(e.recentLog().size() < 12, "and the log is not filled: " + e.recentLog().size() + " lines");

        src = new Src(); e = bench("lsm", src);
        ActiveCall c = new ActiveCall(); c.tuner = e.ccTuner; c.vd = e.ccDecoders.get(0); c.freq = CC;
        e.callMap.put("G1", c);
        pass(e, T0 + 6000, T0 + 60_000);
        check(e.calls.callsOn(e.ccTuner) == 1 && src.asks.get() == 0, "a call on the receiver is not cut off");
        e.callMap.clear();
        pass(e, T0 + 66_000, T0 + 66_000);
        check(src.asks.get() == 1, "the restart follows when it has ended");

        src = new Src(); e = bench("auto", src);
        pass(e, T0 + 6000, T0 + 6000);
        check(!e.ccTdma, "Auto: the first try stays on Phase 1, which is what is heard");
        pass(e, T0 + 12000, T0 + 12000);
        check(e.ccTdma, "Auto: then TDMA is tried as before");
        pass(e, T0 + 18000, T0 + 36000);
        check(src.asks.get() == 1, "Auto: the receiver is restarted too");
    }

    static void weakSite() throws Exception {
        Src src = new Src();
        NativeEngine e = bench("lsm", src);
        ChannelDecoder was = e.ccDecoders.get(0);
        for (long t = T0 + 6000; t < T0 + 300_000; t += 6000) e.cc.hunt(t);
        check(src.asks.get() == 0 && e.ccDecoders.get(0) == was, "nothing on the air: no restarts, decoders left alone");
        e.sys.kind = RadioSystem.EDACS;
        pass(e, T0 + 306_000, T0 + 400_000);
        check(src.asks.get() == 0, "other system types are as before");
    }

    static void idleAlternate() throws Exception {
        Src src = new Src();
        NativeEngine e = bench("lsm", src);
        ChannelDecoder a = e.ccDecoders.get(0), b = e.ccDecoders.get(1);
        for (long t = T0; t < T0 + 1_200_000; t += 61_000) {
            a.lastFrameAt = t; a.signalDb = -17.5; a.syncPower = -16.7; a.samples = 48_000L * 600;
            b.lastFrameAt = T0 - 200_000; b.signalDb = -39.2; b.syncPower = -40.3; b.samples = 48_000L * 600;   // the report's levels
            check0(b.carrierWithoutFrame(t));
            e.watchSync(t);
        }
        check(src.asks.get() == 0 && b.syncResetTotal == 0, "20 minutes with the other control channel idle: no resets, no receiver restarts (" + src.asks.get() + ")");
        // the site moves to the other channel, and that one is stuck
        long t = T0 + 1_300_000;
        a.signalDb = -40; b.signalDb = -17; b.syncPower = -17;
        e.watchSync(t);
        check(b.syncResetTotal == 1 && src.asks.get() == 1, "once the first one is gone, a stuck carrier on the other is reset as before");
        a.lastFrameAt = t + 61_000; a.signalDb = -40;
        e.watchSync(t + 61_000);
        check(b.syncResetTotal == 2, "frames leaking in from it on the neighbour do not hide that");
    }
    private static void check0(boolean ok) { if (!ok) check(false, "the idle channel looks like a carrier, as in the report"); }

    static void report() throws Exception {
        Src src = new Src();
        NativeEngine e = bench("lsm", src);
        e.lastTsbkAt = System.currentTimeMillis() - 42_500;
        e.msgTotal = 1234; e.tsbkBad = 56;
        String line = e.diag.hangReport().lines().filter(x -> x.startsWith("Control: ")).findFirst().orElse("none");
        check(line.equals("Control: last message 42 s ago, 1234 decoded, 56 failed CRC; Demodulator setting: LSM / CQPSK (simulcast); heard but unreadable: 0 decoder rebuild(s), 0 receiver restart(s)"), "Copy diagnostics: " + line);
    }
}
