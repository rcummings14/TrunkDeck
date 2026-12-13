package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import java.nio.file.*;

/**
 * 1.7.6: the call light stayed on in the Mix and Queue speaker modes. Audio that reached the speaker after its call
 * had ended (the decoder sends it after the engine lock, the 250 ms housekeeping can end the call in between) made a
 * mixer item nothing ended: Mix never went idle, Queue kept samples waiting, and the display stayed lit.
 * 1. a block for an ended call does not reach the mix or the queue (display goes dark)
 * 2. CallMixer ends an item that has had no audio for STALE_MS, in both modes, and plays out what it held
 * 3. a live call that keeps sending audio is not ended by that rule
 */
public final class StuckLightTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok   " : "  FAIL ") + what); }

    static ActiveCall call(int tg) {
        ActiveCall c = new ActiveCall(); c.tg = tg; c.freq = 851_000_000L + tg; c.start = System.currentTimeMillis();
        c.ev = new CallEvent(); c.ev.talkgroup = tg; return c;
    }

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("td-stuck"), profile = Files.createTempDirectory("td-stuck-profile");
        System.setProperty("trunkdeck.profile", profile.toString());   // never the real user profile
        App app = new App(home); app.load();
        NativeEngine ne = new NativeEngine(app, new NativeEngine.Listener() {
            public void callStarted(CallEvent e) {} public void callUpdated(CallEvent e) {} public void messages(int count, String last) {}
        });
        float[] tone = new float[160]; for (int i = 0; i < 160; i++) tone[i] = 0.3f * (float) Math.sin(i * 0.4);

        System.out.println("1. audio after the call ended");
        for (NativeEngine.SpeakerMode m : new NativeEngine.SpeakerMode[]{NativeEngine.SpeakerMode.MIX, NativeEngine.SpeakerMode.QUEUE}) {
            ne.setSpeakerMode(m, -1);
            ActiveCall c = call(100 + m.ordinal());
            check(ne.speaker.play(c, tone, 160), m + ": a live call's block is taken");
            c.ended = true; ne.speaker.release(c);
            check(!ne.speaker.play(c, tone, 160), m + ": a block after the call ended is refused");
            CallMixer x = m == NativeEngine.SpeakerMode.MIX ? ne.speaker.mix : ne.speaker.queue;
            for (int i = 0; i < 20; i++) x.pull(160);   // play out what the live block left
            check(x.idle(), m + ": nothing left in the " + (m == NativeEngine.SpeakerMode.MIX ? "mix" : "queue") + " (display can go dark)");
        }

        System.out.println("2. an orphaned item is ended after " + CallMixer.STALE_MS / 1000 + " s without audio");
        for (CallMixer.Mode mode : CallMixer.Mode.values()) {
            long[] now = {1_000_000};
            CallMixer x = new CallMixer(mode, 30_000, 1600, () -> now[0]);
            x.push(7, 7, tone, 160);   // 20 ms: below the pre-buffer, so it is never played while the call is live
            now[0] += 1000;
            check(x.pull(160) == null && !x.idle() && x.queuedSamples() == 160, mode + ": short orphan waits for its pre-buffer (the stuck state)");
            now[0] += CallMixer.STALE_MS;
            float[] out = x.pull(160);
            check(out != null, mode + ": after " + CallMixer.STALE_MS / 1000 + " s it is treated as over and its audio played out");
            x.pull(160);
            check(x.idle() && x.queuedSamples() == 0, mode + ": then removed (idle, nothing waiting)");
        }

        System.out.println("3. a live call is not ended by that rule");
        for (CallMixer.Mode mode : CallMixer.Mode.values()) {
            long[] now = {1_000_000};
            CallMixer x = new CallMixer(mode, 30_000, 1600, () -> now[0]);
            int played = 0;
            for (int i = 0; i < 2000; i++) {   // 40 s of continuous audio at 20 ms per block
                x.push(9, 9, tone, 160);
                if (x.pull(160) != null) played++;
                now[0] += 20;
            }
            check(!x.items.get(9L).ended, mode + ": still open after 40 s of audio");
            check(played > 1980, mode + ": played throughout (" + played + " of 2000 blocks)");
        }

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
