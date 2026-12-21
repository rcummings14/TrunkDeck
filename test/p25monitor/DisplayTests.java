package p25monitor;

import p25monitor.nativeengine.AudioOut;

/**
 * "Now playing" timing: the display stays lit until the call's last audio frame has actually been heard (sound-card
 * buffer latency included), then shows hang time, then goes idle.
 */
public final class DisplayTests {
    private DisplayTests() {}

    /** A sound card with a 250 ms buffer, paced by the real clock. Remembers when the last non-silent sample is heard. */
    static final class LatencySink implements AudioOut.Sink {
        volatile long playedUntil, lastAudioHeardAt;
        public void open(int rate) { playedUntil = System.nanoTime(); }
        public void write(byte[] b, int off, int len) {
            long now = System.nanoTime();
            long start = Math.max(now, playedUntil);
            long end = start + (len / 2) * 125_000L;
            boolean audio = false; for (int i = off; i < off + len; i++) if (b[i] != 0) { audio = true; break; }
            playedUntil = end;
            if (audio) lastAudioHeardAt = end;
            long wait = end - 250_000_000L - now;   // block while more than 250 ms is buffered
            if (wait > 0) try { Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        public void close() {}
        public long latencyNanos() { return Math.max(0, playedUntil - System.nanoTime()); }
    }

    /** Returns {pass, fail}. */
    public static int[] lit() throws Exception {
        int[] r = new int[2];
        LatencySink sink = new LatencySink();
        AudioOut ao = new AudioOut(sink);
        ao.open();
        long id = 42;
        float[] tone = new float[160];
        for (int k = 0; k < 50; k++) {                       // 1 s of call audio, delivered in 20 ms frames
            for (int i = 0; i < 160; i++) tone[i] = (float) (0.3 * Math.sin(2 * Math.PI * 440 * (k * 160 + i) / 8000.0));
            ao.play(id, tone, 160);
            Thread.sleep(20);
        }
        ao.endOfTransmission();
        long goneAt = 0, lastTrueWithEmptyQueue = 0, deadline = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < deadline) {
            boolean a = ao.audible(id);
            long now = System.nanoTime();
            if (a && ao.queuedMs() == 0) lastTrueWithEmptyQueue = now;
            if (!a) { goneAt = now; break; }
            Thread.sleep(2);
        }
        long heard = sink.lastAudioHeardAt;
        double lateMs = (goneAt - heard) / 1e6;
        System.out.printf("  last audio heard at T, 'audible' ended at T%+.1f ms; lit while queue empty but sound card still playing: %s%n", lateMs, lastTrueWithEmptyQueue > 0);
        check(r, goneAt > 0, "audible() never ended");
        check(r, lateMs >= -5, "display dimmed " + (-lateMs) + " ms before the last audio was heard");
        check(r, lateMs <= 80, "display stayed lit " + lateMs + " ms after the last audio was heard");
        check(r, lastTrueWithEmptyQueue > 0, "lit state did not cover the sound-card buffer latency");

        // the big display follows the audio-side state: 2 = playing, 1 = hang time, 0 = idle
        {
            ScannerDisplay d = new ScannerDisplay();
            CallEvent e = new CallEvent(); e.talkgroup = 2001; e.to = "2001";
            long now = System.currentTimeMillis();
            d.onCall(e, null);
            d.applyLit(0, now + 100);  check(r, d.active, "dimmed before the first audio reached the speaker (just shown)");
            d.applyLit(2, now + 900);  check(r, d.active && !d.hang, "not lit while its audio is playing");
            d.applyLit(2, now + 5000); check(r, d.active, "4 s demo rule dimmed a call that is still playing");
            d.applyLit(1, now + 5100); check(r, !d.active && d.hang, "not in hang time after the audio finished");
            d.applyLit(0, now + 7600); check(r, !d.active && !d.hang, "not idle after hang time");
            // a Fusion caller has no number, and the radio's ID comes after the callsign
            ScannerDisplay y = new ScannerDisplay();
            CallEvent f = new CallEvent(); f.protocol = "Fusion"; f.talkgroup = 0; f.to = "ALL";
            y.onCall(f, null);              check(r, y.radio.equals("-"), "Fusion, caller not known yet: " + y.radio);
            f.from = "KE8EOD-510"; f.caller = "KE8EOD-510";
            y.callUpdated(f);               check(r, y.radio.equals("KE8EOD-510"), "a callsign learned during the call: " + y.radio);
            f.caller = "KE8EOD-510  ID FDC3M";
            y.callUpdated(f);               check(r, y.radio.equals("KE8EOD-510  ID FDC3M"), "the radio's ID learned during the call: " + y.radio);
            CallEvent other = new CallEvent(); other.from = "N8FMD"; other.caller = "N8FMD";
            y.callUpdated(other);           check(r, y.radio.equals("KE8EOD-510  ID FDC3M"), "another call's update changed the display: " + y.radio);
            p25monitor.nativeengine.CallView v = new p25monitor.nativeengine.CallView(); v.caller = "KE8QEL";
            check(r, LanCard.radioOf(v, null).equals("KE8QEL"), "home-network page, Fusion caller");
            v.src = 1001; v.caller = "";    check(r, LanCard.radioOf(v, null).equals("1001"), "home-network page, numbered radio");
            // the voice meter: up at once, down smoothly, the peak line holds, and silence ends the repaints
            ScannerDisplay m = new ScannerDisplay();
            check(r, !m.stepVoice(now), "no supplier, no voice meter");
            float[][] in = {{0.1f, 0.5f}};
            m.voiceLevel = () -> { float[] x = in[0]; in[0] = null; return x; };
            check(r, m.stepVoice(now + 100) && Math.abs(m.voiceDb + 20) < 0.01 && Math.abs(m.voicePeak + 6.02) < 0.01, "voice level " + m.voiceDb + ", peak " + m.voicePeak);
            check(r, !m.stepVoice(now + 133) && Math.abs(m.voiceDb + 20) < 0.01, "nothing new heard: the meter stays, " + m.voiceDb);
            in[0] = new float[]{0, 0}; m.stepVoice(now + 166);
            check(r, m.voiceDb < -21 && m.voiceDb > -22 && Math.abs(m.voicePeak + 6.02) < 0.01, "falls smoothly: " + m.voiceDb + ", peak holds: " + m.voicePeak);
            long vt = now + 166; int steps = 0;
            while (m.stepVoice(vt += 33) && steps < 500) steps++;
            while (steps < 500 && m.voicePeak > ScannerDisplay.VOICE_LOW) { m.stepVoice(vt += 33); steps++; }
            check(r, m.voiceDb == ScannerDisplay.VOICE_LOW && m.voicePeak == ScannerDisplay.VOICE_LOW && !m.stepVoice(vt + 33), "back to empty: " + m.voiceDb + " " + m.voicePeak);
            check(r, voiceAsDecoded(), "the meter's level is before the volume and mute");
            ScannerDisplay demo = new ScannerDisplay();
            demo.onCall(e, null);
            demo.applyLit(-1, now + 3000); check(r, demo.active, "demo mode dimmed early");
            demo.applyLit(-1, now + 4500); check(r, !demo.active, "demo mode did not dim after 4 s");
        }
        return r;
    }

    static boolean voiceAsDecoded() {
        AudioOut a = new AudioOut(new AudioOut.Sink() {
            public void open(int rate) {}
            public void write(byte[] b, int off, int len) { try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
            public void close() {}
        });
        a.open(); a.setVolume(0.1f); a.setMuted(true);
        float[] v = new float[AudioOut.RATE]; java.util.Arrays.fill(v, 0.5f);
        a.play(7, v, v.length);
        float rms = 0, peak = 0;
        for (int i = 0; i < 40 && rms < 0.49f; i++) {
            try { Thread.sleep(20); } catch (InterruptedException e) { break; }
            float[] l = a.takeLevel(); if (l != null) { rms = Math.max(rms, l[0]); peak = Math.max(peak, l[1]); }
        }
        a.close();
        return Math.abs(rms - 0.5f) < 0.01f && Math.abs(peak - 0.5f) < 0.01f;
    }

    /** A Windows playback device that reports a huge buffer must not keep the call light on for minutes. */
    public static int[] bufferCap() {
        int[] r = new int[2];
        long cap = AudioOut.DEVICE_BUFFER_MS * 1_000_000L;
        int asked = AudioOut.RATE * 2 * AudioOut.DEVICE_BUFFER_MS / 1000;
        check(r, asked == 4000, "the device is asked for 250 ms (4000 bytes), got " + asked);
        check(r, AudioOut.cappedLatencyNanos(asked, asked) == 0, "an empty device buffer is not still playing");
        check(r, AudioOut.cappedLatencyNanos(asked, asked + 100) == 0, "more free space than the buffer is not still playing");
        long half = AudioOut.cappedLatencyNanos(asked, asked / 2);
        check(r, half == cap / 2, "a half-full honest buffer is " + (half / 1_000_000L) + " ms, want " + (cap / 2 / 1_000_000L));
        check(r, AudioOut.cappedLatencyNanos(asked, 0) == cap, "a full honest buffer is the 250 ms that was asked for");
        long stuck = AudioOut.cappedLatencyNanos(3_000_000, 0);
        check(r, stuck == cap, "a multi-megabyte Windows report is capped at 250 ms (got " + (stuck / 1_000_000L) + " ms)");
        return r;
    }

    public static void main(String[] a) {
        int[] r = bufferCap();
        System.out.println("DisplayTests buffer cap: " + r[0] + " passed, " + r[1] + " failed");
        System.exit(r[1] == 0 ? 0 : 1);
    }

    static void check(int[] r, boolean ok, String what) { if (ok) r[0]++; else { r[1]++; System.out.println("  FAIL: " + what); } }
}
