package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import p25monitor.RadioSystem;
import p25monitor.p25.P25Framer;
import java.nio.file.Files;
import java.util.*;

/** Every radio that talks on a call stays in its line of the call log, on each kind of system. */
public final class RadioListTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("RadioListTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static boolean heard(ActiveCall c, int... radios) {
        return c != null && Arrays.equals(c.ev.radios(), radios) && c.src == radios[radios.length - 1]
                && c.ev.radioId == c.src && c.ev.from.equals(String.valueOf(c.src));
    }
    static String said(ActiveCall c) { return c == null ? "no call" : Arrays.toString(c.ev.radios()); }

    static P25Framer.LinkControl lc(int tg, int src) {
        byte[] raw = {0, 0, 0, 0, (byte) (tg >> 8), (byte) tg, (byte) (src >> 16), (byte) (src >> 8), (byte) src};
        return new P25Framer.LinkControl(P25Framer.hexbits(raw, 12));
    }

    static p25monitor.p25.P2Mac mac(int tg, int src) throws Exception {
        var make = p25monitor.p25.P2Mac.class.getDeclaredConstructor(byte[].class, boolean.class, boolean.class, int.class);
        make.setAccessible(true);
        var m = make.newInstance(new byte[400], true, true, 0);
        m.group = tg; m.source = src;
        return m;
    }

    static void run() throws Exception {
        var home = Files.createTempDirectory("td-radios");
        System.setProperty("trunkdeck.profile", home.resolve("p").toString());
        List<CallEvent> started = new ArrayList<>();
        int[] updates = {0};
        NativeEngine ne = new NativeEngine(new App(home), new NativeEngine.Listener() {
            public void callStarted(CallEvent ev) { started.add(ev); }
            public void callUpdated(CallEvent ev) { updates[0]++; }
            public void messages(int count, String last) {}
        });
        byte[][] none = new byte[0][];
        ne.sys = new RadioSystem();

        // P25 trunked: two units and dispatch on one call, then the first unit again
        synchronized (ne) { ne.cc.grant(4501, 3120, 1, 0, false, false); }
        ActiveCall p = ne.callMap.get("G4501");
        check(heard(p, 3120), "P25: the radio in the grant: " + said(p));
        for (int src : new int[]{3120, 3144, 3144, 3001}) ne.voice.onVoice(p, none, lc(4501, src), null);
        check(heard(p, 3120, 3144, 3001), "P25: both units and dispatch, dispatch last: " + said(p));
        check(updates[0] == 2, "P25: the log is told once for each new talker (" + updates[0] + ")");
        ne.voice.onVoice(p, none, lc(4501, 3120), null);
        check(heard(p, 3144, 3001, 3120), "P25: a radio that talks again is listed once, at the end: " + said(p));
        ne.voice.onVoice(p, none, lc(4501, 0), null);
        check(heard(p, 3144, 3001, 3120), "P25: a frame without a radio ID changes nothing");
        synchronized (ne) { ne.cc.grant(4501, 3144, 1, 0, false, false); }
        check(heard(p, 3144, 3001, 3120), "P25: a repeated grant does not reorder the list");
        check(started.size() == 1, "P25: still one line in the log");
        ne.calls.endCall(p, "test");
        ne.recentlyEnded.clear();
        synchronized (ne) { ne.cc.grant(4501, 3001, 1, 0, false, false); }
        check(ne.callMap.get("G4501") != p && heard(ne.callMap.get("G4501"), 3001), "P25: the next call starts its own list");

        // a grant without a radio ID
        synchronized (ne) { ne.cc.grant(4502, 0, 2, 0, false, false); }
        ActiveCall q = ne.callMap.get("G4502");
        check(q != null && q.ev.radios().length == 0, "P25: no radio known yet: an empty list");
        ne.voice.onVoice(q, none, lc(4502, 77), null);
        check(heard(q, 77), "P25: the radio read from the voice channel: " + said(q));

        // P25 Phase 2: the radio comes in the channel's MAC messages; FFFFFF at the end of a transmission is nobody
        for (int src : new int[]{78, 0xFFFFFF, 79}) ne.voice.onP2Mac(q, mac(4502, src));
        check(heard(q, 77, 78, 79), "P25 Phase 2: each radio, and not the end-of-transmission filler: " + said(q));

        // Motorola Type II analog: only the grants name the radios
        ne.sys = new RadioSystem(); ne.sys.kind = RadioSystem.TYPE2;
        ne.cc.type2Grant(2432, 0, 4002, 0x11, 851_437_500L, false, false);
        ne.cc.type2Grant(2432, 0, 4010, 0x11, 851_437_500L, false, false);
        ne.cc.type2Grant(2432, 0, 0, 0x11, 851_437_500L, null, true);
        ActiveCall t = ne.callMap.get("G2432");
        check(heard(t, 4002, 4010), "Type II analog: a reply on the same channel is added: " + said(t));

        // EDACS
        ne.sys = new RadioSystem(); ne.sys.kind = RadioSystem.EDACS;
        ne.cc.edacsGrant(501, 61, 3, 866_000_000L, false, false, false);
        ne.cc.edacsGrant(501, 62, 3, 866_000_000L, false, false, true);
        check(heard(ne.callMap.get("G501"), 61, 62), "EDACS: both radios: " + said(ne.callMap.get("G501")));

        // DMR: the end of the first transmission was missed
        ne.sys = new RadioSystem(); ne.sys.kind = RadioSystem.DMR;
        long f = 451_000_000L;
        ne.voice.onDmr(f, 1, 1, 100, 11, true, none);
        ne.voice.onDmr(f, 1, 1, 100, 11, true, none);
        ne.voice.onDmr(f, 1, 1, 100, 12, true, none);
        ne.voice.onDmr(f, 1, 1, 999, 13, true, none);
        ne.voice.onDmr(f, 2, 1, 100, 14, true, none);
        check(heard(ne.callMap.get("D" + f + "/1"), 11, 12), "DMR: both radios, and none from another talkgroup or slot: " + said(ne.callMap.get("D" + f + "/1")));

        // P25 conventional
        ne.sys = new RadioSystem(); ne.sys.kind = RadioSystem.CONVENTIONAL; ne.conventional = true;
        long k = 155_250_000L;
        ne.voice.onConventional(k, 0x2D5, none, lc(1, 0x1111), null);
        ne.voice.onConventional(k, 0x2D5, none, lc(1, 0x2222), null);
        check(heard(ne.callMap.get("C" + k), 0x1111, 0x2222), "P25 conventional: both radios: " + said(ne.callMap.get("C" + k)));
    }
}
