package p25monitor.nativeengine;

import p25monitor.*;
import p25monitor.p25.P25Framer;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** "Record voice-channel I/Q" on fixed channels: the level starts it, the seconds before are in the file, and the file decodes. */
public final class FixedRecorderTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { level(); engine(); trunked(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("FixedRecorderTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static float[][] read(Path f) throws Exception {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(f)).order(ByteOrder.LITTLE_ENDIAN);
        int n = b.getInt(40) / 8;
        check(b.getInt(24) == 48_000 && b.getShort(20) == 3 && b.capacity() == 44 + n * 8, "a complete float WAV at 48 kS/s: " + f.getFileName());
        float[][] o = new float[2][n];
        for (int k = 0; k < n; k++) { o[0][k] = b.getFloat(44 + 8 * k); o[1][k] = b.getFloat(48 + 8 * k); }
        return o;
    }
    static double power(float[][] x, double from, double to) {
        double p = 0; int a = (int) (from * 48000), b = (int) (to * 48000);
        for (int k = a; k < b; k++) p += x[0][k] * x[0][k] + x[1][k] * x[1][k];
        return 10 * Math.log10(p / (b - a) + 1e-12);
    }

    /** A bare carrier nothing decodes, in noise. */
    static final class Bench {
        final Path dir = Files.createTempDirectory("fixrec"); final List<Path> made = new ArrayList<>(), saved = new ArrayList<>();
        final ChannelDecoder d = new ChannelDecoder(48_000, 0, 0, new P25Framer.Listener() {}, 0); final Random r = new Random(4);
        int allowed = 5;
        Bench() throws Exception {
            d.recorder = new FixedChannelRecorder(48_000, 0, new FixedChannelRecorder.Files() {
                public Path next() { if (made.size() >= allowed) return null; Path p = dir.resolve(made.size() + ".wav"); made.add(p); return p; }
                public void saved(Path f, double s) { saved.add(f); }
                public void failed(java.io.IOException e) { check(false, "write: " + e); }
            });
        }
        void run(double seconds, double amp) {
            for (int b = 0; b < Math.round(seconds * 20); b++) {
                float[] i = new float[2400], q = new float[2400];
                for (int k = 0; k < 2400; k++) { i[k] = (float) (amp + .003 * r.nextGaussian()); q[k] = (float) (.003 * r.nextGaussian()); }
                d.process(i, q, 2400);
            }
        }
    }

    static void level() throws Exception {
        Bench b = new Bench();
        b.run(20, 0);
        check(b.made.isEmpty(), "noise alone records nothing");
        b.run(.2, .3); b.run(10, 0);
        check(b.made.isEmpty(), "a blip of 0.2 s records nothing");
        b.run(4, .3);
        check(b.made.size() == 1 && b.saved.isEmpty(), "a carrier that does not decode starts a recording");
        b.run(2, 0); b.run(3, .3); b.run(5, 0);
        check(b.made.size() == 1 && b.saved.size() == 1, "a 2 s break does not split it, 3 s of quiet ends it");
        float[][] x = read(b.saved.get(0));
        double s = x[0].length / 48000.0;
        check(s > 13.5 && s < 15.5, String.format(Locale.ROOT, "before, signal, break, signal, after: %.1f s", s));
        check(power(x, .2, 2) < -40 && power(x, 3.2, 6) > -15, String.format(Locale.ROOT, "the quiet before the signal is in it: %.0f dB, then %.0f dB", power(x, .2, 2), power(x, 3.2, 6)));
        b.run(70, .3);
        check(b.made.size() == 2 && b.saved.size() == 2, "a carrier that stays makes one file");
        check(Math.abs(read(b.saved.get(1))[0].length / 48000.0 - 30) < .2, "of 30 s");
        b.run(5, 0); b.run(3, .3);
        b.d.recorder.close();
        check(b.saved.size() == 3 && read(b.saved.get(2))[0].length > 48000 * 4, "closing keeps what was recorded");
        b.run(5, 0); b.run(3, .3);
        check(b.made.size() == 3, "and records no more");
    }

    static NativeEngine ne; static ConventionalTests.Voice v; static ConventionalTests.Voice.Lane lane;
    static List<Path> files(Path rec) throws Exception { if (!Files.isDirectory(rec.resolve("iq"))) return List.of(); try (var s = Files.list(rec.resolve("iq"))) { return s.sorted().toList(); } }
    static long logged(String part) { return ne.recentLog().stream().filter(l -> l.contains(part)).count(); }

    /** The whole engine: ticked while it runs, one call on the second of two channels. */
    static void engine() throws Exception {
        Path rec = Files.createTempDirectory("fixrec-e");
        System.setProperty("trunkdeck.recordings", rec.toString());
        RadioSystem s = ConventionalTests.system("2D5", "155.1800 Fire Dispatch, 155.3500");   // not 96 kHz apart: the test signal has a faint image there
        v = new ConventionalTests.Voice();
        lane = v.add(155.3500, 0x2D5, 101, false);
        lane.on = false;
        ConventionalTests.Heard h = new ConventionalTests.Heard();
        ne = ConventionalTests.engine(s, v, h);
        Thread.sleep(700);
        check(ne.ccDecoders.stream().allMatch(d -> d.recorder == null) && logged("I/Q recording") == 0, "not ticked: nothing is kept or recorded");
        ne.app.settings.setProperty("native.recordIq", "true");
        Thread.sleep(1500);
        check(ne.ccDecoders.size() == 2 && ne.ccDecoders.stream().allMatch(d -> d.recorder != null) && logged("waiting for a signal on 2 channels") == 1, "ticked while running: both channels are watched");
        lane.on = true; Thread.sleep(1200); lane.on = false;
        long end = System.currentTimeMillis() + 10_000;
        while (logged("Saved voice-channel I/Q") == 0 && System.currentTimeMillis() < end) Thread.sleep(50);
        List<Path> f = files(rec);
        check(f.size() == 1 && f.get(0).toString().contains("_CH_155350000Hz_"), "one file, for the channel with the call: " + f);
        check(h.latest(101) != null, "the call is heard meanwhile");
        float[][] x = read(f.get(0));
        int[] ldus = {0};
        ChannelDecoder d = new ChannelDecoder(48_000, 0, 0, new P25Framer.Listener() { public void ldu(int n, int u, byte[][] i, P25Framer.LinkControl lc, P25Framer.EncryptionSync e) { ldus[0]++; } }, 0);
        for (int k = 0; k + 2400 <= x[0].length; k += 2400) d.process(Arrays.copyOfRange(x[0], k, k + 2400), Arrays.copyOfRange(x[1], k, k + 2400), 2400);
        check(ldus[0] >= 8, "the file decodes again: " + ldus[0] + " voice blocks in " + x[0].length / 48000 + " s");
        for (int k = 0; k < 7; k++) { lane.on = true; Thread.sleep(400); lane.on = false; Thread.sleep(1200); }
        check(ne.iqRecorded == 5 && logged("Recording I/Q on") == 5, "five files, then no more: " + ne.iqRecorded);
        ne.app.settings.setProperty("native.recordIq", "false"); Thread.sleep(700);
        check(ne.ccDecoders.stream().allMatch(c -> c.recorder == null), "unticked: nothing is kept");
        ne.app.settings.setProperty("native.recordIq", "true"); Thread.sleep(1500);
        check(logged("Recording I/Q on") == 5, "a call from before it was ticked is not a signal");
        lane.on = true; Thread.sleep(500);
        long before = logged("Saved voice-channel I/Q");
        ne.stop();
        check(logged("Recording I/Q on") == 6 && logged("Saved voice-channel I/Q") == before + 1, "ticked again: five more, and STOP finishes the file");
        lane.on = false;
    }

    /** A trunked system records per call as before: nothing watches its control channel. */
    static void trunked() throws Exception {
        ChannelDecoder d = new ChannelDecoder(48_000, 0, 0, new P25Framer.Listener() {}, 0);
        NativeEngine e = new NativeEngine(ne.app, new NativeEngine.Listener() { public void callStarted(CallEvent c) {} public void callUpdated(CallEvent c) {} public void messages(int n, String l) {} });
        e.running = true; e.ccDecoders.add(d);
        e.recordFixedChannels();
        check(d.recorder == null && e.recentLog().isEmpty(), "trunked: unchanged");
    }
}
