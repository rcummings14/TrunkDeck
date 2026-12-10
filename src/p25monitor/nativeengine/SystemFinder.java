package p25monitor.nativeengine;

import p25monitor.sdr.IqSource;

import java.util.*;
import java.util.concurrent.*;

/**
 * "Find systems near me": steps one receiver across the public-safety bands, finds the carriers that are always on
 * (control channels transmit continuously; voice channels and conventional repeaters come and go), then listens to
 * each with a {@link SignalProbe} to name it and read its identity.
 *
 * <p>Sweep: at each step an averaged FFT gives the spectrum; peaks well above the noise floor are snapped to the band's
 * channel raster (2.5 kHz on VHF, 6.25 kHz from 400 MHz up). The sweep runs several passes, alternate passes shifted
 * by half a step so no channel always falls on the receiver's DC spike; a channel counts as always on when it was seen
 * on every pass that could see it. Identify: the receiver is tuned so the channel sits off-centre, and the probe hears
 * it until it is identified or a few seconds pass.
 */
public final class SystemFinder {
    /** A frequency range to sweep. */
    public record Band(String name, long loHz, long hiHz) {}

    /** The usual trunked-radio bands (North America). */
    public static final List<Band> BANDS = List.of(
            new Band("VHF 150-174 MHz", 150_000_000L, 174_000_000L),
            new Band("UHF 450-470 MHz", 450_000_000L, 470_000_000L),
            new Band("UHF T-band 470-512 MHz", 470_000_000L, 512_000_000L),
            new Band("700 MHz", 769_000_000L, 775_000_000L),
            new Band("800 MHz", 851_000_000L, 869_000_000L),
            new Band("900 MHz", 935_000_000L, 941_000_000L));

    /** Progress and results, called on the finder's thread. */
    public interface Listener {
        default void progress(String what, double fraction) {}
        /** An always-on carrier was found by the sweep (not yet identified). */
        default void carrier(long hz, double snrDb) {}
        /** A carrier has been listened to: what it is. */
        default void found(Found f) {}
    }

    /** One identified (or not) always-on carrier, with its width as the sweep measured it. */
    public record Found(long hz, double snrDb, double widthHz, SignalProbe probe) {
        public SignalProbe.Kind kind() { return probe.kind(); }
        /** What it is: the decoder's answer, or for a signal no decoder knows, what its shape says it probably is. */
        public String describe() {
            if (probe.kind() != SignalProbe.Kind.UNKNOWN) return probe.describe();
            int tv = tvChannel(hz);
            if (tv > 0) return "TV station pilot (channel " + tv + "), not a two-way radio system";
            if (widthHz > 0 && widthHz < NARROW_HZ) return "Steady unmodulated carrier (a beacon, pilot or idle analog transmitter)";
            if (widthHz > WIDE_HZ) return "Wideband signal (data, paging or TV), not a two-way radio channel";
            return snrDb < WEAK_DB ? "Not identified (too weak to decode)" : "Not identified (analog, data or a system TrunkDeck doesn't decode)";
        }
        /** A radio system TrunkDeck can follow, rather than something it only noticed. */
        public boolean system() { return probe.kind() != SignalProbe.Kind.UNKNOWN; }
    }

    /** Sweep statistics for one channel. */
    static final class Seen { int measured, seen; double snrDb = -99, widthHz; }

    static final double NARROW_HZ = 3_000, WIDE_HZ = 30_000, WEAK_DB = 16;

    /**
     * US UHF TV channel (14-36) whose ATSC pilot is at {@code hz} (pilot = channel's lower edge + 309.441 kHz), else 0.
     * T-band (470-512 MHz) is TV in most of the country.
     */
    static int tvChannel(long hz) {
        for (int ch = 14; ch <= 36; ch++) {
            long pilot = 470_000_000L + (ch - 14) * 6_000_000L + 309_441;
            if (Math.abs(hz - pilot) <= 10_000) return ch;
        }
        return 0;
    }

    static final double SNR_DB = 10;            // a carrier this far above the floor counts
    static final double SETTLE_S = 0.15;        // samples dropped after a retune
    static final int FFTS = 32;                 // spectra averaged per step
    static final double USABLE = 0.8;           // fraction of the sample rate used (filter roll-off at the edges)
    static final long DC_GUARD_HZ = 20_000;     // the receiver's DC spike
    static final double IDENTIFY_MAX_S = 5, IDENTIFY_GIVE_UP_S = 2;
    /** One queued piece. A full RTL block is 131072 samples (about 1 MB of floats) and is a G1 humongous
     *  object on the 768 MB heap; queuing 256 of those is what stopped a full-band search with "Java heap space". */
    static final int SLICE = 32_768;
    /** About 0.7 s at 2.4 MS/s. Anything that does not fit is dropped, which the sweep already did when the queue was full. */
    static final int QUEUE_BLOCKS = 48;

    final IqSource src;
    final Listener out;
    final double rate;
    final int fft;
    final BlockingQueue<float[][]> queue = new ArrayBlockingQueue<>(QUEUE_BLOCKS);
    final Object sampleLock = new Object();
    float[] holdI, holdQ;   // the next slice, filled across callbacks so every queued block is exactly SLICE long
    int hold;
    volatile boolean cancelled;
    long dropped;

    public SystemFinder(IqSource src, Listener out) {
        this.src = src; this.out = out; this.rate = src.sampleRate();
        int n = 256;
        while (rate / n > 600) n <<= 1;         // bins of at most ~600 Hz: a 12.5 kHz channel spans 20 or more
        fft = n;
    }

    public void cancel() { cancelled = true; }
    public boolean cancelled() { return cancelled; }

    /**
     * Sweeps the bands, then identifies every always-on carrier. Starts and stops the source. Returns what was found,
     * in frequency order (empty if cancelled early).
     */
    public List<Found> run(List<Band> bands, int passes) throws Exception {
        src.start(new IqSource.Listener() {
            public void samples(float[] i, float[] q, int n) { takeSamples(i, q, n); }
        });
        try {
            Map<Long, Seen> seen = sweep(bands, passes);
            List<Long> carriers = carriers(seen, passes);
            for (long f : carriers) out.carrier(f, seen.get(f).snrDb);
            List<Found> found = new ArrayList<>();
            for (int k = 0; k < carriers.size() && !cancelled; k++) {
                long f = carriers.get(k);
                out.progress("Listening to " + NativeEngine.mhz(f) + " MHz (" + (k + 1) + " of " + carriers.size() + ")", (k + 0.5) / carriers.size());
                Seen s = seen.get(f);
                SignalProbe p = identify(f, s.snrDb);
                Found x = new Found(f, s.snrDb, s.widthHz, p);
                found.add(x);
                out.found(x);
            }
            return found;
        } finally {
            src.stop();
        }
    }

    // ------------------------------------------------------------------ sweep

    Map<Long, Seen> sweep(List<Band> bands, int passes) throws InterruptedException {
        Map<Long, Seen> seen = new TreeMap<>();
        double step = USABLE * rate - 50_000;
        List<long[]> plan = new ArrayList<>();    // {centre, pass}
        for (int p = 0; p < passes; p++)
            for (Band b : bands)
                for (double c = b.loHz() + USABLE * rate / 2 - (p % 2 == 1 ? step / 2 : 0); c - USABLE * rate / 2 < b.hiHz(); c += step)
                    plan.add(new long[]{Math.round(c), p});
        float[] win = hann(fft);
        for (int k = 0; k < plan.size() && !cancelled; k++) {
            long centre = plan.get(k)[0];
            out.progress("Sweeping " + NativeEngine.mhz(centre) + " MHz (pass " + (plan.get(k)[1] + 1) + " of " + passes + ")", 0.6 * k / plan.size());
            double[] spec = spectrum(centre, win);
            if (spec == null) continue;
            peaks(centre, spec, bands, seen);
        }
        return seen;
    }

    /** Average power spectrum (linear, fft bins, DC in the middle) at {@code centre}, or null if no samples came. */
    double[] spectrum(long centre, float[] win) throws InterruptedException {
        tune(centre);
        double[] acc = new double[fft];
        float[] re = new float[fft], im = new float[fft];
        int have = 0, got = 0;
        float[][] b = null; int at = 0;
        long deadline = System.currentTimeMillis() + 3000;
        while (got < FFTS) {
            if (b == null || at >= b[0].length) {
                b = queue.poll(200, TimeUnit.MILLISECONDS); at = 0;
                if (b == null) { if (System.currentTimeMillis() > deadline || cancelled) return null; continue; }
            }
            int take = Math.min(fft - have, b[0].length - at);
            for (int j = 0; j < take; j++) { re[have + j] = b[0][at + j] * win[have + j]; im[have + j] = b[1][at + j] * win[have + j]; }
            have += take; at += take;
            if (have == fft) {
                fftInPlace(re, im);
                for (int j = 0; j < fft; j++) acc[(j + fft / 2) % fft] += re[j] * re[j] + im[j] * im[j];
                have = 0; got++;
            }
        }
        return acc;
    }

    /** Finds carriers in one spectrum and adds them to {@code seen} (also counting every channel this step could see). */
    void peaks(long centre, double[] spec, List<Band> bands, Map<Long, Seen> seen) {
        double binHz = rate / fft;
        int half = (int) Math.round(3000 / binHz);           // channel power: +-3 kHz around each bin
        double[] ch = new double[fft];
        for (int j = half; j < fft - half; j++) { double s = 0; for (int d = -half; d <= half; d++) s += spec[j + d]; ch[j] = s; }
        int lo = (int) Math.ceil(fft / 2.0 - USABLE * fft / 2), hi = (int) Math.floor(fft / 2.0 + USABLE * fft / 2);
        int dc = (int) Math.ceil(DC_GUARD_HZ / binHz);
        double[] usable = new double[hi - lo];
        for (int j = lo; j < hi; j++) usable[j - lo] = ch[j];
        Arrays.sort(usable);
        double floor = usable[usable.length / 2];
        if (floor <= 0) return;
        // every channel on the raster that this step saw clearly (outside the DC guard) was "measured"
        long fLo = centre + Math.round((lo - fft / 2.0) * binHz), fHi = centre + Math.round((hi - fft / 2.0) * binHz);
        for (Map.Entry<Long, Seen> e : seen.entrySet()) {
            long f = e.getKey();
            if (f > fLo && f < fHi && Math.abs(f - centre) > DC_GUARD_HZ) e.getValue().measured++;
        }
        int sep = (int) Math.round(9000 / binHz);
        for (int j = lo + half; j < hi - half; j++) {
            if (Math.abs(j - fft / 2) <= dc) continue;
            double snr = 10 * Math.log10(ch[j] / floor);
            if (snr < SNR_DB) continue;
            boolean max = true;
            for (int d = -sep; d <= sep && max; d++) if (d != 0 && j + d >= 0 && j + d < fft && ch[j + d] > ch[j]) max = false;
            if (!max) continue;
            long f = snap(centre + Math.round((j - fft / 2.0) * binHz));
            if (!inBands(f, bands)) continue;
            Seen s = seen.get(f);
            if (s == null) { s = new Seen(); s.measured = 1; seen.put(f, s); }
            s.seen++;
            if (snr > s.snrDb) { s.snrDb = snr; s.widthHz = width(spec, j, binHz); }
        }
    }

    /**
     * Width of the signal around bin {@code j}: between the points where the spectrum falls 15 dB below its peak
     * (searched up to 60 kHz each side). A radio channel is about 6-20 kHz; a pilot or idle carrier under 3 kHz.
     */
    static double width(double[] spec, int j, double binHz) {
        int reach = (int) Math.round(60_000 / binHz), near = (int) Math.round(4_000 / binHz);
        int pk = j;
        for (int d = -near; d <= near; d++) if (j + d >= 0 && j + d < spec.length && spec[j + d] > spec[pk]) pk = j + d;
        double edge = spec[pk] / 31.6;
        int lo = pk, hi = pk;
        while (lo > 0 && pk - lo < reach && spec[lo - 1] > edge) lo--;
        while (hi < spec.length - 1 && hi - pk < reach && spec[hi + 1] > edge) hi++;
        return (hi - lo + 1) * binHz;
    }

    /** Channel raster: 2.5 kHz below 400 MHz (VHF), 6.25 kHz from 400 MHz up. */
    static long snap(long hz) {
        long r = hz < 400_000_000L ? 2_500 : 6_250;
        return Math.round((double) hz / r) * r;
    }

    static boolean inBands(long hz, List<Band> bands) {
        for (Band b : bands) if (hz >= b.loHz() && hz <= b.hiHz()) return true;
        return false;
    }

    /** Always-on carriers: seen on every pass that measured them (at least two when the sweep ran two or more). */
    static List<Long> carriers(Map<Long, Seen> seen, int passes) {
        List<Long> l = new ArrayList<>();
        int need = Math.min(2, passes);
        for (var e : seen.entrySet()) {
            Seen s = e.getValue();
            if (s.measured >= need && s.seen >= s.measured) l.add(e.getKey());
        }
        return l;
    }

    // ------------------------------------------------------------------ identify

    /** Listens to {@code f}; a weak carrier gets the full time before an empty result gives up. */
    SignalProbe identify(long f, double snrDb) throws InterruptedException {
        long centre = f - Math.round(0.15 * rate);           // the channel sits off the DC spike
        tune(centre);
        SignalProbe p = new SignalProbe(rate, centre, f);
        try {
            long need = Math.round(IDENTIFY_MAX_S * rate), giveUp = Math.round((snrDb < WEAK_DB ? IDENTIFY_MAX_S : IDENTIFY_GIVE_UP_S) * rate), fed = 0;
            long deadline = System.currentTimeMillis() + Math.round(IDENTIFY_MAX_S * 1000) + 3000;
            while (fed < need && !cancelled) {
                float[][] b = queue.poll(200, TimeUnit.MILLISECONDS);
                if (b == null) { if (System.currentTimeMillis() > deadline) break; continue; }
                p.process(b[0], b[1], b[0].length);
                fed += b[0].length;
                if (p.identified() && fed > rate / 2) break;
                if (fed > giveUp && p.kind() == SignalProbe.Kind.UNKNOWN && p.evidenceTotal() == 0) break;
            }
        } finally {
            p.release();   // the result list only needs the name and the identity, not three decoders per carrier
        }
        return p;
    }

    /**
     * Copies the dongle's blocks into fixed-size slices. The decoders size their symbol buffer from the first block
     * they see and then require every later block to be that same length, so a short tail would crash the search.
     */
    void takeSamples(float[] i, float[] q, int n) {
        synchronized (sampleLock) {
            int off = 0;
            while (off < n) {
                if (holdI == null) { holdI = new float[SLICE]; holdQ = new float[SLICE]; hold = 0; }
                int m = Math.min(SLICE - hold, n - off);
                System.arraycopy(i, off, holdI, hold, m);
                System.arraycopy(q, off, holdQ, hold, m);
                hold += m;
                off += m;
                if (hold < SLICE) return;
                if (queue.remainingCapacity() == 0 || !queue.offer(new float[][]{holdI, holdQ})) {
                    dropped++;
                    hold = 0;
                    continue;
                }
                holdI = null;
                holdQ = null;
                hold = 0;
            }
        }
    }

    /** Retunes and drops what was already queued plus the settling time after the retune. */
    void tune(long hz) throws InterruptedException {
        src.tune(hz);
        synchronized (sampleLock) { queue.clear(); hold = 0; }   // the partial slice is still the old frequency
        long drop = Math.round(SETTLE_S * rate);
        while (drop > 0 && !cancelled) {
            float[][] b = queue.poll(500, TimeUnit.MILLISECONDS);
            if (b == null) return;
            drop -= b[0].length;
        }
    }

    // ------------------------------------------------------------------ DSP helpers

    static float[] hann(int n) {
        float[] w = new float[n];
        for (int i = 0; i < n; i++) w[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)));
        return w;
    }

    /** In-place radix-2 complex FFT (n a power of two). */
    static void fftInPlace(float[] re, float[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            float wr = (float) Math.cos(ang), wi = (float) Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                float cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = a + len / 2;
                    float xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                    float t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
                }
            }
        }
    }
}
