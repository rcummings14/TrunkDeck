package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import p25monitor.RadioSystem;
import java.nio.file.*;
import java.util.*;

/**
 * Queue mode: the display names only the call being heard (reported by enforcer52). Real calls (DMR, Fusion or analog)
 * that overlap are started, played and ended as the decoders do it, into a sound card with a 200 ms buffer. Every name
 * put on the display is compared with the time the listener first hears that call.
 */
public final class QueueDisplayTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok   " : "  FAIL ") + what); }
    static final long LATENCY = 200_000_000L;

    record Mark(long at, String who) {}
    static final float[] AMP = {0.1f, 0.25f, 0.45f, 0.7f};
    static final List<Mark> heard = Collections.synchronizedList(new ArrayList<>()), shown = Collections.synchronizedList(new ArrayList<>()), page = Collections.synchronizedList(new ArrayList<>());
    static NativeEngine ne;

    static void mark(List<Mark> l, long at, String who) { synchronized (l) { if (l.isEmpty() || !l.get(l.size() - 1).who.equals(who)) l.add(new Mark(at, who)); } }

    /** Paced by the clock; a block is heard once the 200 ms before it have been played. */
    static final class Card implements AudioOut.Sink {
        long t0, n;
        public void open(int rate) { t0 = System.nanoTime(); }
        public void write(byte[] b, int off, int len) {
            int p = 0; for (int i = off; i < off + len; i += 2) p = Math.max(p, Math.abs((short) ((b[i] & 0xff) | (b[i + 1] << 8))));
            n += len / 2;
            long due = t0 + n * 125_000L, now = System.nanoTime();
            if (due > now) try { Thread.sleep((due - now) / 1_000_000, (int) ((due - now) % 1_000_000)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (p > 500) for (int k = 0; k < 4; k++) if (Math.abs(p - AMP[k] * 32767) < 0.03 * 32767) mark(heard, System.nanoTime() + LATENCY - 20_000_000L, "" + k);
        }
        public long latencyNanos() { return LATENCY; }
        public void close() {}
    }

    static String order(List<Mark> l) { StringBuilder b = new StringBuilder(); synchronized (l) { for (Mark m : l) b.append(m.who); } return b.toString(); }

    static String key(String kind, long f) { return kind.equals("DMR") ? "D" + f + "/1" : kind.equals("FUSION") ? "Y" + f : "A" + f; }

    static void run(String kind) throws Exception {
        heard.clear(); shown.clear(); page.clear();
        int[] start = {0, 300, 600, 900}, len = {1500, 1000, 800, 600};   // all four are over on the air while the second still waits
        ActiveCall[] c = new ActiveCall[4];
        long t0 = System.nanoTime();
        for (int tick = 0; tick < 5000 / 20; tick++) {
            long due = t0 + tick * 20_000_000L, now = System.nanoTime();
            if (due > now) Thread.sleep((due - now) / 1_000_000, (int) ((due - now) % 1_000_000));
            for (int k = 0; k < 4; k++) {
                long f = 451_000_000L + k * 100_000L; int at = tick * 20 - start[k];
                if (at == 0) {
                    if (kind.equals("DMR")) ne.voice.onDmr(f, 1, 1, 100 + k, 9000 + k, true, null);
                    else if (kind.equals("ANALOG")) ne.voice.onAnalogStart(f, 0);
                    else { var y = new p25monitor.ysf.YsfDecoder.Call(); y.dgid = 100 + k; y.mode = "DN"; ne.voice.onYsfCall(f, y); }
                    c[k] = ne.callMap.get(key(kind, f));
                }
                if (at >= 0 && at < len[k]) {
                    float[] a = new float[160];
                    for (int i = 0; i < 160; i++) a[i] = (float) (AMP[k] * Math.sin(2 * Math.PI * 500 * i / 8000.0));
                    c[k].lastVoice = System.currentTimeMillis();
                    ne.speaker.play(c[k], a, 160);
                } else if (at == len[k]) {
                    if (kind.equals("DMR")) ne.voice.onDmrEnd(f, 1); else if (kind.equals("ANALOG")) ne.voice.onAnalogEnd(f); else ne.voice.onYsfEnd(f);
                    check(c[k].ended, kind + " call " + k + " is over on the air");
                }
            }
            CallView v = ne.speakerCall();
            if (v != null && ne.displayState() == 2) mark(page, System.nanoTime(), "" + Math.round((v.mhz - 451.0) * 10));
        }
        System.out.println(kind + ": heard " + order(heard) + ", display " + order(shown) + ", home-network page " + order(page));
        check(order(heard).equals("0123"), kind + ": the four calls are heard one after another");
        for (var l : List.of(shown, page)) {
            String what = kind + (l == shown ? ": display" : ": home-network page");
            check(order(l).equals("0123"), what + " names each call once, in the order heard (" + order(l) + ")");
            long early = 0, late = 0;
            for (Mark h : heard) for (Mark m : l) if (m.who.equals(h.who)) { early = Math.max(early, h.at - m.at); late = Math.max(late, m.at - h.at); break; }
            check(early <= 25_000_000L, what + " never names a call before it is heard (" + early / 1_000_000 + " ms early at most)");
            check(late < 150_000_000L, what + " names it within 150 ms of hearing it (" + late / 1_000_000 + " ms)");
        }
        check(ne.displayState() == 0 && ne.speaker.queued.isEmpty() && ne.speaker.speaker == null, kind + ": display goes dark after the last call, nothing kept");
    }

    static CallEvent ev(String event, boolean background) { CallEvent e = new CallEvent(); e.event = event; e.background = background; return e; }

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("td-qdisplay");
        System.setProperty("trunkdeck.profile", home.resolve("p").toString());   // never the real user profile
        System.setProperty("trunkdeck.recordings", home.resolve("r").toString());
        ne = new NativeEngine(new App(home), new NativeEngine.Listener() {
            public void callStarted(CallEvent e) { if (e.showsAtStart(ne.speakerMode() == NativeEngine.SpeakerMode.QUEUE)) show(e); }
            public void callUpdated(CallEvent e) {} public void messages(int n, String last) {}
            public void callFollowed(CallEvent e) { show(e); }
            void show(CallEvent e) { mark(shown, System.nanoTime(), "" + Math.round((e.frequencyMHz - 451.0) * 10)); }
        });
        ne.sys = new RadioSystem(); ne.sys.kind = RadioSystem.ANALOG;
        ne.audio = new AudioOut(new Card());
        check(ne.audio.open(), "virtual sound card open");
        ne.setSpeakerVolume(100); ne.setSpeakerMuted(false);
        ne.setSpeakerMode(NativeEngine.SpeakerMode.QUEUE, -1);
        ne.speaker.start();
        for (String k : new String[]{"DMR", "FUSION", "ANALOG"}) run(k);

        // one call at a time: a call that does not get the speaker must not take the display either
        ne.setSpeakerMode(NativeEngine.SpeakerMode.PRIORITY, -1);
        shown.clear();
        ne.voice.onDmr(451_000_000L, 1, 1, 100, 1, true, null);
        ActiveCall a = ne.callMap.get("D451000000/1"); float[] blk = new float[160]; Arrays.fill(blk, 0.1f);
        ne.speaker.play(a, blk, 160);
        ne.voice.onDmr(451_100_000L, 1, 1, 101, 2, true, null);
        ActiveCall b = ne.callMap.get("D451100000/1");
        check(!ne.speaker.play(b, blk, 160) && order(shown).equals("0"), "Priority: the call on the speaker keeps the display (" + order(shown) + ")");
        ne.voice.onDmrEnd(451_000_000L, 1);
        check(ne.speaker.play(b, blk, 160) && order(shown).equals("01"), "Priority: the next call is shown as soon as it has the speaker (" + order(shown) + ")");
        ne.voice.onDmrEnd(451_100_000L, 1);

        // Mix: every call is heard, so each is shown once its audio starts
        ne.setSpeakerMode(NativeEngine.SpeakerMode.MIX, -1);
        shown.clear();
        ne.voice.onDmr(451_200_000L, 1, 1, 102, 1, true, null);
        check(order(shown).isEmpty(), "Mix: not shown before it has audio");
        ActiveCall m = ne.callMap.get("D451200000/1"); ne.speaker.play(m, blk, 160); ne.speaker.play(m, blk, 160);
        check(order(shown).equals("2"), "Mix: shown when its audio starts");
        ne.voice.onDmrEnd(451_200_000L, 1);

        check(!ev("Group Call", true).showsAtStart(false) && ev("Group Call", false).showsAtStart(true), "a background call waits, others show at once");
        check(ev("Emergency Group Call", true).showsAtStart(false) && !ev("Emergency Group Call", true).showsAtStart(true), "an emergency call shows at once, but waits its turn in Queue mode");
        check(ev("Emergency Alarm", true).showsAtStart(true), "an emergency alarm always shows");

        ne.speaker.stop(); ne.audio.close();
        System.out.println("QueueDisplayTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
