package p25monitor.nativeengine;

import p25monitor.dsp.Channelizer;
import java.io.IOException;
import java.nio.file.Path;

/**
 * "Record voice-channel I/Q" on a system of fixed channels. There is no grant to say when a call starts, and a signal that
 * does not decode is as interesting as one that does, so the channel's level starts a recording. The last seconds are kept in
 * memory all the time, which puts the start of the transmission, and what came before it, into the file.
 * {@link #process} runs on the receiver's thread, {@link #close} on any.
 */
final class FixedChannelRecorder {
    static final int BEFORE_S = 3, AFTER_S = 3, MAX_S = 30;
    /** A signal is this far above the channel's quiet level (dB) and lasts half a second. */
    static final double RISE_DB = 8;
    /** No receiver is quieter than this (dB): what shows above total silence is only the filters. */
    private static final double SILENCE_DB = -80;
    private static final int RATE = Channelizer.OUT_RATE;

    interface Files {
        /** Where the next recording goes, null when enough were made. */
        Path next();
        void saved(Path file, double seconds);
        void failed(IOException why);
    }

    private final Files files;
    private final Channelizer ch;
    private final float[] keep = new float[2 * RATE * BEFORE_S];
    private int at, kept;
    private float[] oi = new float[0], oq = new float[0];
    private double floor = Double.NaN;
    private long seen, lastFrame, sinceFrame = Long.MAX_VALUE / 2, present, absent;
    private boolean waitForQuiet, closed;
    private ChannelDecoder.IqWriter out;

    FixedChannelRecorder(double inRate, double offsetHz, Files files) {
        this.files = files;
        ch = new Channelizer(inRate, offsetHz, 20000);
    }

    synchronized void setOffset(double hz) { ch.setOffset(hz); }

    /** One block of the receiver's samples, the channel's level (dB) in it, and when a frame was last decoded. */
    synchronized void process(float[] i, float[] q, int n, double level, long frameAt) {
        if (closed) return;
        int need = ch.maxOut(n);
        if (oi.length < need) { oi = new float[need]; oq = new float[need]; }
        int m = ch.process(i, q, n, oi, oq);
        if (m <= 0) return;
        if (seen == 0) lastFrame = frameAt;   // what was heard before is no signal now
        seen += m;
        if (frameAt != lastFrame) { lastFrame = frameAt; sinceFrame = 0; } else sinceFrame += m;
        boolean signal = sinceFrame < RATE * 2 / 5;   // voice frames come every 0.18 s; a single one is not enough
        if (!Double.isNaN(level) && seen > RATE / 2) {   // not while the filters fill
            signal |= level > floor + RISE_DB;
            // follows the quiet level down at once and up slowly, so a carrier that never goes away ends as the quiet level
            floor = Double.isNaN(floor) ? level : Math.min(level, floor + 0.2 * m / RATE);
            floor = Math.max(floor, SILENCE_DB);
        }
        if (signal) { present += m; absent = 0; } else { absent += m; present = 0; }
        if (absent >= RATE) waitForQuiet = false;
        if (out == null && !waitForQuiet && present >= RATE / 2) begin();
        if (out == null) { remember(m); return; }
        out.write(oi, oq, m);
        if (out.failed != null) { files.failed(out.failed); end(false); }
        else if (out.samples >= (long) MAX_S * RATE || absent >= (long) AFTER_S * RATE) end(true);
    }

    private void remember(int m) {
        for (int k = 0; k < m; k++) {
            keep[at] = oi[k]; keep[at + 1] = oq[k];
            at = (at + 2) % keep.length;
        }
        kept = Math.min(keep.length / 2, kept + m);
    }

    private void begin() {
        waitForQuiet = true;   // one recording for one signal
        Path f = files.next();
        if (f == null) return;
        try { out = new ChannelDecoder.IqWriter(f); } catch (IOException e) { files.failed(e); return; }
        float[] a = new float[kept], b = new float[kept];
        int from = (at - 2 * kept + keep.length) % keep.length;
        for (int k = 0; k < kept; k++) { a[k] = keep[from]; b[k] = keep[from + 1]; from = (from + 2) % keep.length; }
        out.write(a, b, kept);
        at = kept = 0;
    }

    private void end(boolean ok) {
        ChannelDecoder.IqWriter w = out;
        out = null;
        w.close();
        if (ok) files.saved(w.file, (double) w.samples / RATE);
    }

    /** Ends a recording in progress and records no more. */
    synchronized void close() {
        if (closed) return;
        closed = true;
        if (out != null) end(true);
    }
}
