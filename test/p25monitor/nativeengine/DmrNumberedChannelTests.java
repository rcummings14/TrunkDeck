package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import p25monitor.RadioSystem;
import p25monitor.dmr.DmrDecoderTests;
import java.nio.file.Files;
import java.util.*;

/**
 * DMR Tier III with one receiver and numbered channels next to a plain control channel ("454.3125, 321=454.0125,
 * 345=454.3125, 369=454.6125", issue #54): the control channel grants a call on channel 369, and the receiver has to
 * be listening on 454.6125 MHz to hear it. The voice repeater also carries a call on timeslot 1 that is never granted,
 * so that call shows up only when the repeater itself is decoded.
 */
public final class DmrNumberedChannelTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    static final long CC = 454_312_500L, VOICE = 454_612_500L;
    static final double RATE = 2_400_000, HALF = RATE * 0.42 - 6_250;   // an RTL dongle

    public static void main(String[] a) {
        try {
            float[][] control = DmrDecoderTests.modulate(DmrDecoderTests.tier3Control(369, 23003, 1234, 128), true, 0, 0);
            float[][] voice = DmrDecoderTests.modulate(DmrDecoderTests.repeaterDibits(23001, 777, null, 23003, 1234), true, 0, 0);
            java.nio.file.Path home = Files.createTempDirectory("td-dmrn"), profile = Files.createTempDirectory("td-dmrn-p");
            System.setProperty("trunkdeck.profile", profile.toString());
            App app = new App(home);
            app.load();
            app.settings.setProperty("listenMode", "ALL");
            hears(app, control, voice, "454.3125 with 321, 345 and 369", List.of(CC), Map.of(321, 454.0125, 345, 454.3125, 369, 454.6125), true);
            hears(app, control, voice, "only the numbered channels", List.of(454_012_500L, CC, VOICE), Map.of(321, 454.0125, 345, 454.3125, 369, 454.6125), true);
            hears(app, control, voice, "a channel too far away does not matter", List.of(CC), Map.of(345, 454.3125, 369, 454.6125, 900, 461.25), true);
            hears(app, control, voice, "the control frequency only", List.of(CC), Map.of(), false);
            // 369 listed as a frequency no single receiver reaches together with the control channel
            hears(app, control, voice, "369 out of reach", List.of(CC), Map.of(345, 454.3125, 369, 461.25), false);
            window(app, "the side with more numbered channels", List.of(CC), Map.of(1, 453.0125, 2, 453.1125, 3, 456.0125), List.of(CC, 453_012_500L, 453_112_500L));
            wide(app);
        } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("DmrNumberedChannelTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static RadioSystem system(List<Long> control, Map<Integer, Double> numbered) {
        RadioSystem s = new RadioSystem();
        s.kind = RadioSystem.DMR_TRUNK;
        s.dmrFlavor = "tier3";
        s.name = "Tier III test";
        s.controlChannelsMHz = new ArrayList<>();
        for (long f : control) s.controlChannelsMHz.add(f / 1e6);
        s.nxdnChannels = new TreeMap<>(numbered);
        return s;
    }

    static NativeEngine engine(App app, RadioSystem s, List<CallEvent> calls) {
        app.current = s;
        NativeEngine ne = new NativeEngine(app, new NativeEngine.Listener() {
            public void callStarted(CallEvent e) { calls.add(e); }
            public void callUpdated(CallEvent e) {}
            public void messages(int n, String last) {}
        });
        ne.audioSinkOverride = new ConventionalTests.Sink();
        return ne;
    }

    static boolean inside(long centre, long f) { long d = Math.abs(centre - f); return d <= HALF && d >= 25_000; }

    static void hears(App app, float[][] control, float[][] voice, String name, List<Long> cc, Map<Integer, Double> numbered, boolean expect) throws Exception {
        System.out.println(name);
        XptEngineTests.Air air = new XptEngineTests.Air();
        air.lanes.put(CC, control);
        air.lanes.put(VOICE, voice);
        List<CallEvent> calls = Collections.synchronizedList(new ArrayList<>());
        RadioSystem s = system(cc, numbered);
        NativeEngine ne = engine(app, s, calls);
        XptEngineTests.Rx rx = new XptEngineTests.Rx(air, "rtl", 0, RATE);
        ne.startCustom(s, List.of(rx));
        try {
            check(inside(rx.center, CC), "the control channel is inside the window (centre " + NativeEngine.mhz(rx.center) + ")");
            check(XptEngineTests.waitFor(() -> has(calls, 23003), 15_000), "the grant for TG 23003 is read");
            check(XptEngineTests.waitFor(() -> has(calls, 23001), expect ? 15_000 : 4_000) == expect, expect ? "454.6125 is listened to: its ungranted call is heard too" : "454.6125 is not listened to");
            boolean warned = false;
            for (String l : ne.recentLog()) if (l.contains("can't be heard")) { warned = true; if (!expect) System.out.println("        " + l); }
            check(warned != expect, expect ? "no warning about a channel out of reach" : "the log says that the call can't be heard");
            if (expect) check(inside(rx.center, VOICE), "454.6125 is inside the window");
        } finally { ne.stop(); }
    }

    static boolean has(List<CallEvent> calls, int tg) { synchronized (calls) { for (CallEvent e : calls) if (e.talkgroup == tg) return true; } return false; }

    /** A 5 MS/s receiver: the listed channels sit around the middle of its window, not against one edge. */
    static void wide(App app) throws Exception {
        System.out.println("a wideband receiver");
        RadioSystem s = system(List.of(CC), Map.of(321, 454.0125, 345, 454.3125, 369, 454.6125));
        NativeEngine ne = engine(app, s, Collections.synchronizedList(new ArrayList<>()));
        XptEngineTests.Rx rx = new XptEngineTests.Rx(new XptEngineTests.Air(), "wide", 0, 5_000_000);
        ne.startCustom(s, List.of(rx));
        try {
            check(ne.ccTuner.wideband(), "it is wideband");
            check(Math.abs(rx.center - CC) < 400_000, "the channels are around the middle (centre " + NativeEngine.mhz(rx.center) + ")");
            for (long f : List.of(454_012_500L, CC, VOICE)) check(ne.ccTuner.covers(f), NativeEngine.mhz(f) + " is inside the window");
        } finally { ne.stop(); }
    }

    static void window(App app, String name, List<Long> cc, Map<Integer, Double> numbered, List<Long> want) throws Exception {
        System.out.println(name);
        RadioSystem s = system(cc, numbered);
        NativeEngine ne = engine(app, s, Collections.synchronizedList(new ArrayList<>()));
        XptEngineTests.Rx rx = new XptEngineTests.Rx(new XptEngineTests.Air(), "rtl", 0, RATE);
        ne.startCustom(s, List.of(rx));
        try { for (long f : want) check(inside(rx.center, f), NativeEngine.mhz(f) + " is inside the window (centre " + NativeEngine.mhz(rx.center) + ")"); }
        finally { ne.stop(); }
    }
}
