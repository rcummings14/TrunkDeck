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
 * Priority and Hold (reported after an overnight run): the call ended between take() and the sound card. A block that
 * was not a whole 20 ms frame stayed unqueued, kept the ended call "audible", and the light stayed on until a restart.
 * 4. an ended call does not become the speaker again
 * 5. a block that arrives after release() is flushed and the speaker let go (display dark once it has played)
 * 6. an ended call's unfinished frame alone does not light the display
 * Safety net: the light also needs call audio at the sound card within the last second.
 * 7. each known stuck state, and bookkeeping left wrong in a way no fix covers, goes dark once the audio has stopped;
 *    live audio keeps it lit, hang time still shows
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

        for (NativeEngine.SpeakerMode m : new NativeEngine.SpeakerMode[]{NativeEngine.SpeakerMode.PRIORITY, NativeEngine.SpeakerMode.HOLD}) {
            ActiveCall c = call(300 + m.ordinal());
            ne.setSpeakerMode(m, c.tg);
            AudioOut ao = new AudioOut(new AudioOut.Sink() { public void open(int r) {} public void write(byte[] b, int o, int l) {} public void close() {} });
            ao.run = true;   // no playback thread: what is queued stays queued, so the checks see exactly what the light sees
            ne.audio = ao;
            ne.speaker.speaker = null; ne.speaker.last = null;

            System.out.println("4. " + m + ": an ended call does not take the speaker");
            ActiveCall gone = call(c.tg); gone.ended = true;
            check(!ne.speaker.take(gone) && ne.speaker.speaker == null, m + ": take() refuses an ended call");

            System.out.println("5. " + m + ": a block arriving after the call ended");
            check(ne.speaker.take(c), m + ": the live call takes the speaker");
            c.ended = true; ne.speaker.release(c);           // housekeeping ends it here, before the decoder's block arrives
            ne.speaker.toSpeaker(c, tone, 100);               // 12.5 ms: not a whole frame
            check(ne.speaker.speaker == null, m + ": the speaker is let go");
            check(ao.partialLen == 0 && ao.q.size() == 1, m + ": the unfinished frame is queued to play out");
            synchronized (ao.q) { ao.q.clear(); ao.qIds.clear(); }   // played
            check(ne.speaker.displayState() == 0, m + ": display dark once it has played");

            System.out.println("6. " + m + ": a leftover unfinished frame of an ended call");
            ActiveCall d = call(c.tg);
            check(ne.speaker.take(d), m + ": next call takes the speaker");
            ao.play(d.id, tone, 100);
            check(ne.speaker.displayState() == 2, m + ": lit while the live call has audio");
            d.ended = true;   // ended without a flush (the old race)
            check(ne.speaker.displayState() == 0, m + ": its unfinished frame does not keep the light on");
            check(ao.audible(d.id), m + ": (the frame is still there, only the light ignores it)");
        }

        System.out.println("7. safety net: no call audio for " + AudioOut.LIGHT_IDLE_NANOS / 1_000_000 + " ms and the light goes dark");
        {
            AudioOut ao = new AudioOut(new AudioOut.Sink() { public void open(int r) {} public void write(byte[] b, int o, int l) {} public void close() {} });
            ao.run = true;
            ne.audio = ao;
            Runnable quiet = () -> ao.lastActiveNanos = System.nanoTime() - AudioOut.LIGHT_IDLE_NANOS - 1;   // last audio over a second ago

            ne.setSpeakerMode(NativeEngine.SpeakerMode.PRIORITY, -1);
            ne.speaker.speaker = null; ne.speaker.last = null;
            check(ne.speaker.displayState() == 0, "no audio ever: dark");
            ActiveCall c = call(700);
            check(ne.speaker.take(c), "PRIORITY: live call takes the speaker");
            ao.play(c.id, tone, 100);
            check(ne.speaker.displayState() == 2, "PRIORITY: lit while its audio arrives");
            quiet.run();   // a live call whose unfinished frame never completes (bookkeeping says it is still playing)
            check(ao.audible(c.id) && ne.speaker.displayState() == 0, "PRIORITY: unfinished frame of a live call, speaker quiet: dark");
            ao.audibleUntil.put(c.id, System.nanoTime() + 600_000_000_000L);   // a device that claims ten minutes of buffer
            check(ne.speaker.displayState() == 0, "PRIORITY: device reporting a huge buffer, speaker quiet: dark");
            c.hang = true;
            check(ne.speaker.displayState() == 1, "PRIORITY: hang time still shows");
            c.hang = false;
            ao.play(c.id, tone, 160);
            check(ne.speaker.displayState() == 2, "PRIORITY: audio again: lit again at once");
            synchronized (ao.q) { ao.q.clear(); ao.qIds.clear(); ao.partialLen = 0; }
            ao.audibleUntil.clear();

            ne.setSpeakerMode(NativeEngine.SpeakerMode.MIX, -1);
            ActiveCall m = call(701);
            ne.speaker.mix.push(m.id, m.tg, tone, 160);   // an item nothing ends (the Dec 13 bug)
            ao.play(-1, tone, 160);
            check(!ne.speaker.mix.idle() && ne.speaker.displayState() == 2, "MIX: lit while audio flows");
            quiet.run();
            check(!ne.speaker.mix.idle() && ne.speaker.displayState() == 0, "MIX: mixer never idle, speaker quiet: dark");
            ne.speaker.mix.discard(m.id);
            synchronized (ao.q) { ao.q.clear(); ao.qIds.clear(); ao.partialLen = 0; }

            ne.setSpeakerMode(NativeEngine.SpeakerMode.QUEUE, -1);
            ActiveCall q = call(702);
            ne.speaker.queue.push(q.id, q.tg, tone, 160);   // samples that never play (the Dec 13 bug)
            ao.play(-1, tone, 160);
            check(ne.speaker.displayState() == 0, "QUEUE: audio that only waits does not light the display (no call is heard yet)");
            ne.speaker.speaker = q;   // its turn: it is the call being heard
            check(ne.speaker.queue.queuedSamples() > 0 && ne.speaker.displayState() == 2, "QUEUE: lit while audio flows");
            quiet.run();
            check(ne.speaker.queue.queuedSamples() > 0 && ne.speaker.displayState() == 0, "QUEUE: samples stuck in the queue, speaker quiet: dark");
            ne.speaker.queue.discard(q.id);
            ne.setSpeakerMode(NativeEngine.SpeakerMode.PRIORITY, -1);
        }

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
