package p25monitor.nativeengine;

import p25monitor.RadioSystem;
import p25monitor.sdr.IqSource;

import java.util.*;

/**
 * The system finder: FFT and channel raster, the always-on rule, and a sweep over a simulated P25 site that has to
 * find its control channel without being told where it is, and name it (P25, its NAC).
 */
public final class SystemFinderTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("SystemFinderTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    /**
     * The built-in test site seen through a receiver that really retunes: its signals sit at fixed frequencies, so
     * tuning moves them in the picture, and tuning far away leaves only noise.
     */
    static final class Retunable implements IqSource {
        final SyntheticSource site;
        final long siteCentre;
        volatile long tuned;
        double ph;
        final Random r = new Random(5);
        Retunable(SyntheticSource s) { site = s; siteCentre = s.centerHz(); tuned = siteCentre; }
        public double sampleRate() { return site.sampleRate(); }
        public long centerHz() { return tuned; }
        @Override public boolean tune(long hz) { tuned = hz; return true; }
        public String name() { return "retunable test site"; }
        public void start(Listener l) {
            site.start(new Listener() {
                public void samples(float[] i, float[] q, int n) {
                    double off = siteCentre - tuned, rate = site.sampleRate();
                    boolean in = Math.abs(off) < 0.9 * rate;   // the site's signals sit up to +-0.45 x rate from its centre
                    float[] oi = new float[n], oq = new float[n];
                    double w = 2 * Math.PI * off / rate;
                    for (int k = 0; k < n; k++) {
                        if (in) {
                            double c = Math.cos(ph), s = Math.sin(ph);
                            oi[k] = (float) (i[k] * c - q[k] * s); oq[k] = (float) (i[k] * s + q[k] * c);
                        }
                        ph += w;
                        oi[k] += (float) (r.nextGaussian() * 0.003); oq[k] += (float) (r.nextGaussian() * 0.003);
                    }
                    ph %= 2 * Math.PI;
                    l.samples(oi, oq, n);
                }
            });
        }
        public void stop() { site.stop(); }
    }

    static void run() throws Exception {
        // FFT: a tone lands in its bin
        int n = 1024; float[] re = new float[n], im = new float[n];
        for (int k = 0; k < n; k++) { re[k] = (float) Math.cos(2 * Math.PI * 100 * k / n); im[k] = (float) Math.sin(2 * Math.PI * 100 * k / n); }
        SystemFinder.fftInPlace(re, im);
        int peak = 0; for (int k = 1; k < n; k++) if (re[k] * re[k] + im[k] * im[k] > re[peak] * re[peak] + im[peak] * im[peak]) peak = k;
        check(peak == 100, "FFT puts a tone in its bin (" + peak + ")");
        // channel raster
        check(SystemFinder.snap(151_408_100L) == 151_407_500L && SystemFinder.snap(851_013_900L) == 851_012_500L,
                "frequencies snap to the band's raster: 151.4075 (2.5 kHz), 851.0125 (6.25 kHz)");
        // what an unknown carrier probably is: TV pilots, narrow carriers, wide signals
        check(SystemFinder.tvChannel(482_312_500L) == 16 && SystemFinder.tvChannel(458_987_500L) == 0, "482.3125 MHz is TV channel 16's pilot; 458.9875 is not TV");
        double[] spec = new double[1024];
        java.util.Arrays.fill(spec, 1);
        spec[500] = 1e5; spec[499] = spec[501] = 3e4;                       // a pilot: a few bins
        for (int k = 600; k < 700; k++) spec[k] = 1e4;                    // a 100-bin wide block
        double bin = 500;
        check(SystemFinder.width(spec, 500, bin) < SystemFinder.NARROW_HZ && SystemFinder.width(spec, 650, bin) > SystemFinder.WIDE_HZ,
                "width: a pilot is narrow (" + SystemFinder.width(spec, 500, bin) + " Hz), a data block wide (" + SystemFinder.width(spec, 650, bin) + " Hz)");
        SignalProbe idle = new SignalProbe(480_000, 458_000_000L, 458_987_500L);
        check(new SystemFinder.Found(458_987_500L, 31, 1_200, idle).describe().startsWith("Steady unmodulated carrier")
                && new SystemFinder.Found(940_400_000L, 14, 50_000, idle).describe().startsWith("Wideband signal")
                && new SystemFinder.Found(482_312_500L, 18, 1_000, idle).describe().startsWith("TV station pilot (channel 16)")
                && new SystemFinder.Found(861_293_750L, 11, 10_000, idle).describe().contains("too weak"),
                "unidentified carriers are labelled by their shape and strength");

        // always on: seen on every pass that could see it
        Map<Long, SystemFinder.Seen> seen = new TreeMap<>();
        SystemFinder.Seen cc = new SystemFinder.Seen(); cc.measured = 3; cc.seen = 3; seen.put(1L, cc);
        SystemFinder.Seen voice = new SystemFinder.Seen(); voice.measured = 3; voice.seen = 1; seen.put(2L, voice);
        SystemFinder.Seen once = new SystemFinder.Seen(); once.measured = 1; once.seen = 1; seen.put(3L, once);
        check(SystemFinder.carriers(seen, 3).equals(List.of(1L)), "always-on carriers: the control channel, not a voice channel or a one-off");

        // a sweep that has to find the simulated site's control channel
        RadioSystem sys = new RadioSystem();
        sys.controlChannelsMHz = new ArrayList<>(List.of(851.0125));
        int nac = 0x2D5;
        Retunable src = new Retunable(new SyntheticSource(sys, nac));
        List<String> progress = new ArrayList<>();
        SystemFinder f = new SystemFinder(src, new SystemFinder.Listener() {
            public void progress(String what, double fraction) { if (progress.isEmpty() || !progress.get(progress.size() - 1).startsWith(what.substring(0, 5))) progress.add(what); }
        });
        long t0 = System.currentTimeMillis();
        List<SystemFinder.Found> found = f.run(List.of(new SystemFinder.Band("test", 850_200_000L, 851_800_000L)), 2);
        System.out.println("       " + (System.currentTimeMillis() - t0) / 1000.0 + " s, found: ");
        for (SystemFinder.Found x : found) System.out.println("         " + NativeEngine.mhz(x.hz()) + " MHz  " + String.format(Locale.ROOT, "%.0f dB, %.1f kHz wide", x.snrDb(), x.widthHz() / 1000) + "  " + x.describe() + "   [" + x.probe().evidence() + "]");
        SystemFinder.Found ccFound = null;
        for (SystemFinder.Found x : found) if (x.hz() == 851_012_500L) ccFound = x;
        check(ccFound != null, "the sweep finds the control channel at 851.0125 MHz");
        check(ccFound != null && ccFound.kind() == SignalProbe.Kind.P25 && ccFound.probe().nac == nac,
                "and names it: " + (ccFound == null ? "-" : ccFound.describe()));
        check(ccFound != null && ccFound.widthHz() > SystemFinder.NARROW_HZ && ccFound.widthHz() < SystemFinder.WIDE_HZ,
                "the control channel measures as a radio channel (" + (ccFound == null ? "-" : Math.round(ccFound.widthHz()) + " Hz") + " wide)");
        check(!progress.isEmpty() && progress.get(0).startsWith("Sweeping"), "progress is reported (" + progress.size() + " steps)");
    }
}
