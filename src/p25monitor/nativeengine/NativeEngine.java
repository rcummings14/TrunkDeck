package p25monitor.nativeengine;

import p25monitor.*;
import p25monitor.dsp.PolyphaseBank;
import p25monitor.p25.*;
import p25monitor.sdr.*;
import java.io.IOException;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/**
 * The TrunkDeck engine: P25 trunking (Phase 1 control channel, Phase 1 and Phase 2 voice), decoded in this program.
 * <p>All receivers (RTL-SDR dongles, an I/Q recording, simulated dongles) form a tuner pool. The control tuner decodes
 * the active control channel; every voice grant inside ANY tuner's usable window is decoded at the same time,
 * each call with its own channel decoder and IMBE codec (Phase 1), or its own time slot of a shared TDMA channel decoder
 * and AMBE+2 codec (Phase 2, {@link TdmaChannels}). A second dongle roams: it is retuned for a grant outside all
 * windows, but only while it carries no active call (see {@link CallManager}).
 * <p>Every call is recorded / uploaded on its own; the speaker plays one call at a time by priority, a mix, or one held
 * talkgroup ({@link SpeakerRouter}); each stream feed gets its own queued (or mixed) program ({@link Streaming}).
 * Encrypted calls (either phase) are flagged and not decoded.
 */
public final class NativeEngine {
    public enum Mode { RTL, FILE, SIMULATED }
    public enum SpeakerMode { PRIORITY, MIX, HOLD, QUEUE }

    public interface Listener {
        void callStarted(CallEvent e);
        void callUpdated(CallEvent e);
        void messages(int count, String last);
        /** A call that was already listed is now the one on the speaker. */
        default void callFollowed(CallEvent e) {}
    }

    public static final class Msg { public final long time; public final double mhz; public final String text; Msg(long t, double m, String s) { time = t; mhz = m; text = s; } }
    /** One row of the session talkgroup hit list. An id below zero is a channel name, not a talkgroup number. */
    public record TalkgroupHit(int id, String label, int hits) {}
    public interface FrameTap { void frame(int tg, long freq, byte[] imbe); }

    public static final class TunerSettings {
        public String role = "auto"; // auto, control, voice, off
        public int ppm = 0, gainTenths = 402;
        public boolean biasTee;
        public static TunerSettings load(Properties p, String key) {
            TunerSettings t = new TunerSettings();
            t.role = p.getProperty("native.tuner." + key + ".role", "auto");
            t.ppm = Integer.parseInt(p.getProperty("native.tuner." + key + ".ppm", "0"));
            t.gainTenths = Integer.parseInt(p.getProperty("native.tuner." + key + ".gain", "402"));
            t.biasTee = Boolean.parseBoolean(p.getProperty("native.tuner." + key + ".bias", "false"));
            return t;
        }
        public void save(Properties p, String key) {
            p.setProperty("native.tuner." + key + ".role", role);
            p.setProperty("native.tuner." + key + ".ppm", String.valueOf(ppm));
            p.setProperty("native.tuner." + key + ".gain", String.valueOf(gainTenths));
            p.setProperty("native.tuner." + key + ".bias", String.valueOf(biasTee));
        }
    }

    /**
     * Per-Airspy settings ("native.tuner.airspy-SERIAL.*"): role (auto = control + every voice channel in its window),
     * sample rate (R2: 10 or 2.5 MS/s; Mini: 10, 6 or 3 MS/s — whatever that receiver offers), gain ("lin:N", "sens:N"
     * N = 0-21, or "man:LNA,MIX,VGA"), bias-T (off by default), USB packing, and a fixed centre in MHz (blank = automatic).
     */
    public static final class AirspySettings {
        public String role = "auto", gain = "lin:16", center = "";
        public double rate = 10e6;
        public boolean biasTee, packing;
        public static AirspySettings load(Properties p, String key) {
            AirspySettings a = new AirspySettings();
            String k = "native.tuner." + key + ".";
            a.role = p.getProperty(k + "role", "auto");
            try { a.rate = Double.parseDouble(p.getProperty(k + "rate", "10000000")); } catch (Exception e) { a.rate = 10e6; }
            if (!(a.rate >= 1e6 && a.rate <= 20e6)) a.rate = 10e6;
            a.gain = AirspyR2.Gain.parse(p.getProperty(k + "gain", "lin:16")).toString();
            a.biasTee = Boolean.parseBoolean(p.getProperty(k + "bias", "false"));
            a.packing = Boolean.parseBoolean(p.getProperty(k + "packing", "false"));
            a.center = p.getProperty(k + "center", "").trim();
            return a;
        }
        public void save(Properties p, String key) {
            String k = "native.tuner." + key + ".";
            p.setProperty(k + "role", role);
            p.setProperty(k + "rate", String.valueOf((long) rate));
            p.setProperty(k + "gain", gain);
            p.setProperty(k + "bias", String.valueOf(biasTee));
            p.setProperty(k + "packing", String.valueOf(packing));
            p.setProperty(k + "center", center);
        }
        /** Fixed centre in Hz, or 0 for automatic. */
        public long centerHz() { try { double m = Double.parseDouble(center.replace(',', '.')); return m > 24 && m < 1800 ? Math.round(m * 1e6) : 0; } catch (Exception e) { return 0; } }
    }

    /**
     * Per-receiver settings of an SDRplay / HackRF / LimeSDR / USRP (SoapySDR, 1.7.0; only SDRplay is tested with real hardware):
     * "native.tuner.soapy-DRIVER-SERIAL.*" role, sample rate, gain code (see {@link SoapyDriver#gainCodes}), PPM,
     * bias-T (SDRplay only), antenna (blank = sensible default) and a fixed centre in MHz (blank = automatic).
     */
    public static final class SoapySettings {
        public String role = "auto", gain = "default", center = "", antenna = "";
        public double rate;
        public int ppm;
        public boolean biasTee;
        public static SoapySettings load(Properties p, String key, SoapyDriver d) {
            SoapySettings a = new SoapySettings();
            String k = "native.tuner." + key + ".";
            a.role = p.getProperty(k + "role", "auto");
            try { a.rate = Double.parseDouble(p.getProperty(k + "rate", String.valueOf((long) d.defaultRate))); } catch (Exception e) { a.rate = d.defaultRate; }
            boolean ok = false; for (double r : d.rates) if (r == a.rate) ok = true;
            if (!ok) a.rate = d.defaultRate;
            a.gain = p.getProperty(k + "gain", "default");
            if (!d.gainCodes().contains(a.gain) && !a.gain.matches("db:-?[0-9.]+|agc(:[0-9])?")) a.gain = "default";
            try { a.ppm = Math.max(-200, Math.min(200, Integer.parseInt(p.getProperty(k + "ppm", "0").trim()))); } catch (Exception e) { a.ppm = 0; }
            a.biasTee = d.hasBiasTee() && Boolean.parseBoolean(p.getProperty(k + "bias", "false"));
            a.center = p.getProperty(k + "center", "").trim();
            a.antenna = p.getProperty(k + "antenna", "").trim();
            return a;
        }
        public void save(Properties p, String key) {
            String k = "native.tuner." + key + ".";
            p.setProperty(k + "role", role);
            p.setProperty(k + "rate", String.valueOf((long) rate));
            p.setProperty(k + "gain", gain);
            p.setProperty(k + "ppm", String.valueOf(ppm));
            p.setProperty(k + "bias", String.valueOf(biasTee));
            p.setProperty(k + "center", center);
            if (!antenna.isEmpty()) p.setProperty(k + "antenna", antenna); else p.remove(k + "antenna");
        }
        public long centerHz() { try { double m = Double.parseDouble(center.replace(',', '.')); return m > 24 && m < 6000 ? Math.round(m * 1e6) : 0; } catch (Exception e) { return 0; } }
    }

    /** SoapySDR receivers on/off (Engine page): "native.soapy" = true (default) / false. */
    public static boolean soapyEnabled(Properties p) { return !"false".equalsIgnoreCase(p.getProperty("native.soapy", "true").trim()); }

    public static final int IMBE_NOISE = VoiceCallDecoder.IMBE_NOISE, GAIN_FLOOR = TunerAdvice.GAIN_FLOOR;
    public static final double PPM_DEADBAND = TunerAdvice.PPM_DEADBAND;
    public static int suggestedPpm(int current, double measuredPpm) { return TunerAdvice.suggestedPpm(current, measuredPpm); }
    public static int suggestedGain(int g, int[] gains, double clip, double level) { return TunerAdvice.suggestedGain(g, gains, clip, level); }

    // ------------------------------------------------------------------ state (package-private: shared with the helpers)
    final App app;
    final Listener listener;
    final ControlChannel cc = new ControlChannel(this);
    final CallManager calls = new CallManager(this);
    final VoiceCallDecoder voice = new VoiceCallDecoder(this);
    final SpeakerRouter speaker = new SpeakerRouter(this);
    final EngineDiagnostics diag = new EngineDiagnostics(this);
    RadioSystem sys;
    Mode mode;
    volatile boolean running, huntable;
    /** This run is a conventional system: fixed channels, no control channel. */
    volatile boolean conventional;
    /** Channel decoders parked on a frequency (not a followed trunked call). */
    final Set<ChannelDecoder> parkedDecoders = Collections.newSetFromMap(new IdentityHashMap<>());
    /** When there are more channel groups than receivers, this tuner visits {@link #scanGroups} in turn. */
    Tuner scanTuner;
    List<List<Long>> scanGroups = List.of();
    int scanIndex;
    long lastScanAt;
    volatile String state = "STOPPED", problem;
    final ConcurrentLinkedDeque<String> log = new ConcurrentLinkedDeque<>();
    final ConcurrentLinkedDeque<Msg> msgs = new ConcurrentLinkedDeque<>();
    final List<RtlSdr> dongles = new ArrayList<>();
    final List<AirspyR2> airspys = new ArrayList<>();
    final List<SoapySdr> soapys = new ArrayList<>();
    /** Wideband control tuner: centre fixed by the user (0 = planned automatically), and whether the IDEN_UP plan ran. */
    volatile long fixedWideCenter;
    volatile boolean widePlanned;
    /** Threads that decode channels of wideband tuners in parallel (created on demand). */
    java.util.concurrent.ForkJoinPool widePool;
    /** The tuner pool: [0] is the control tuner, the rest roam for voice. */
    final CopyOnWriteArrayList<Tuner> tuners = new CopyOnWriteArrayList<>();
    volatile Tuner ccTuner;
    IqSource ccSource;
    volatile long ccCenter;
    final CopyOnWriteArrayList<ChannelDecoder> ccDecoders = new CopyOnWriteArrayList<>();
    final ChannelMap map = new ChannelMap();
    final Map<String, ActiveCall> callMap = new ConcurrentHashMap<>();
    final Map<String, Long> recentlyEnded = new ConcurrentHashMap<>();
    /** Channel (EDACS LCN) of each recently ended call, by the same key. */
    final Map<String, Integer> recentlyEndedChannel = new ConcurrentHashMap<>();
    AudioOut audio = new AudioOut();
    Streaming streaming;
    ScheduledExecutorService house;
    List<Long> ccFreqs = new ArrayList<>();
    /** DMR trunking: the numbered channels ("345=454.3125") that are not control channels too. Calls are heard on them. */
    List<Long> dmrListed = new ArrayList<>();
    /** Channels a DMR grant named that no receiver can listen to, already pointed out in the log. */
    final java.util.Set<Long> dmrFarWarned = ConcurrentHashMap.newKeySet();
    List<List<Long>> ccGroups = new ArrayList<>();
    int ccGroup;
    long lastTsbkAt, startedAt, lastHuntAt, lastCcPlanAt, huntCount, usageDecayAt;
    /** The control channel is decoded as Phase 2 TDMA (LCCH): set in Systems, or tried by Auto when Phase 1 finds nothing. */
    volatile boolean ccTdma;
    volatile boolean lsmPreferred;
    volatile String ccDemodLogged = "";
    volatile long retunes, follows, phase2Calls;
    /** DMR Capacity Plus rest channel / XPT free repeater, and when it was last named. */
    volatile long dmrRestHz, dmrRestAt;
    /** DMR repeaters an XPT channel grant says carry a call now: frequency -> until (ms). */
    final Map<Long, Long> dmrWanted = new ConcurrentHashMap<>();
    private volatile String lastXptCall = ""; private volatile long lastXptCallAt;
    /** EDACS grants followed to a channel that never carried a signal (not counted as missed calls). */
    volatile long emptyGrants;
    final java.util.concurrent.atomic.AtomicBoolean ambeMissingLogged = new java.util.concurrent.atomic.AtomicBoolean();
    final TdmaChannels tdma = new TdmaChannels(this);
    final Map<String, Long> undecodable = new ConcurrentHashMap<>();
    final Set<Long> voiceOnCcLogged = ConcurrentHashMap.newKeySet();
    volatile String[][] lastDiag;
    volatile int iqRecorded;
    /** Voice channel usage seen in grants (frequency -> decayed count): where tuners are placed. */
    final Map<Long, Double> usage = new ConcurrentHashMap<>();
    /** Hits and bit error rate per frequency for this run (diagnostics table and an occasional log line). */
    final FrequencyLog frequencies = new FrequencyLog();
    /** Session talkgroup hits, counted with the frequency hits and never locked together with that log. */
    final TalkgroupLog talkgroupHits = new TalkgroupLog();
    /** Missed calls by reason, and the most recent ones. */
    final Map<String, Long> missed = new ConcurrentSkipListMap<>();
    final ConcurrentLinkedDeque<String> missedRecent = new ConcurrentLinkedDeque<>();
    volatile int peakConcurrent;
    /** Test hook: every voice frame handed to the speaker {callTg, lastLcTgOnChannel, imbeErrors, muted(0/1)}. */
    public volatile java.util.function.Consumer<int[]> playTap;
    /** Test hook: every decoded voice frame of every call. */
    public volatile FrameTap frameTap;
    /** Test hook: every tuner retune {tuner id, active calls on it at that moment, new centre}. */
    public volatile java.util.function.Consumer<long[]> retuneTap;
    /** Test hook: replaces the sound device. */
    public AudioOut.Sink audioSinkOverride;
    /** Home-network page: speaker audio before this computer's volume and mute. Put back on any new {@link #audio}. */
    volatile AudioOut.PcmTap speakerTap;
    public void setSpeakerTap(AudioOut.PcmTap tap) { speakerTap = tap; audio.setPcmTap(tap); }
    // site info
    public volatile int nac = -1, sysId = -1, rfss = -1, site = -1;
    public volatile long wacn = -1, ccFreqHz;
    public final Map<String, String> adjacent = new ConcurrentSkipListMap<>();
    public volatile long msgTotal, tsbkBad;
    int pendingMsgs;
    String lastMsg;
    final SimpleDateFormat ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
    final SimpleDateFormat fileTs = new SimpleDateFormat("yyyyMMdd_HHmmss");
    Path file; double fileRate; long fileCenter; double fileOffset; boolean fileRealtime = true;
    List<IqSource> customSources;

    public NativeEngine(App app, Listener l) { this.app = app; this.listener = l; }

    public void log(String s) {
        log.add(new SimpleDateFormat("HH:mm:ss").format(new Date()) + "  " + s);
        while (log.size() > 800) log.pollFirst();
    }

    public List<String> recentLog() { return new ArrayList<>(log); }

    /**
     * Saves the control channel being received (the locked one, else the first one tried) for {@code seconds} as a
     * 48 kS/s I/Q .wav in the recordings folder's 'iq' sub-folder, the same format as the voice-channel recordings, so
     * it can be played back here (Engine page, I/Q recording) or sent for troubleshooting. Returns the file, or null
     * (with the reason in the log).
     */
    public Path recordControlIq(int seconds) {
        Tuner t = ccTuner;
        List<ChannelDecoder> cc = new ArrayList<>(ccDecoders);
        if (!isRunning() || t == null || cc.isEmpty()) { log("Control-channel I/Q: no control channel is being received (start a trunked system first)"); return null; }
        long now = System.currentTimeMillis();
        ChannelDecoder d = cc.get(0);
        for (ChannelDecoder c : cc) if (c.locked(now)) { d = c; break; }
        if (d.tapping()) { log("Control-channel I/Q: " + mhz(d.freqHz) + " MHz is already being recorded"); return null; }
        Path f;
        try {
            synchronized (fileTs) { f = App.recordingDir().resolve("iq").resolve(fileTs.format(new Date(now)) + "_TrunkDeck_IQ_CC_" + d.freqHz + "Hz_48000sps.wav"); }
            d.startTap(f, t.decoderRate(), seconds);
        } catch (Exception ex) { log("Control-channel I/Q recording failed: " + ex.getMessage()); return null; }
        log("Recording control-channel I/Q on " + mhz(d.freqHz) + " MHz" + (d.locked(now) ? "" : " (not locked)") + " for " + seconds + " s to " + f.getFileName());
        final ChannelDecoder rec = d;
        Thread stop = new Thread(() -> {
            try { Thread.sleep(seconds * 1000L + 1000); } catch (InterruptedException ignored) {}
            Path p = rec.stopTap();
            if (p != null) log("Saved control-channel I/Q: " + p);
        }, "cc-iq-recording");
        stop.setDaemon(true);
        stop.start();
        return f;
    }

    // ------------------------------------------------------------------ I/Q of fixed channels
    /** Fixed channels recorded at once: each keeps some seconds in memory and costs a second channel filter. */
    static final int MAX_FIXED_RECORDERS = 16;
    private final Map<ChannelDecoder, FixedChannelRecorder> fixedRecorders = new IdentityHashMap<>();
    private boolean fixedRecording;

    /** "Record voice-channel I/Q" where channels are fixed: watches the channels being listened to, until 5 files are saved. */
    synchronized void recordFixedChannels() {
        boolean on = running && conventional && Boolean.parseBoolean(app.settings.getProperty("native.recordIq", "false"));
        List<ChannelDecoder> want = new ArrayList<>();
        if (on) {
            if (!fixedRecording) iqRecorded = 0;   // ticked again: five more
            for (Tuner t : tuners) for (ChannelDecoder d : decodersOn(t)) if (parkedDecoders.contains(d) && !want.contains(d) && !lockedOut(d.freqHz)) want.add(d);
        }
        for (var it = fixedRecorders.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            if (want.contains(en.getKey())) continue;
            en.getKey().recorder = null;
            en.getValue().close();
            it.remove();
        }
        boolean more = on && iqRecorded < 5;
        for (Tuner t : tuners) for (ChannelDecoder d : decodersOn(t)) {
            if (!more || !want.contains(d) || fixedRecorders.containsKey(d) || fixedRecorders.size() >= MAX_FIXED_RECORDERS) continue;
            FixedChannelRecorder r = new FixedChannelRecorder(t.decoderRate(), d.freqHz - d.centerHz, fixedFiles(d.freqHz));
            fixedRecorders.put(d, r);
            d.recorder = r;
        }
        if (on && !fixedRecording) log("I/Q recording: waiting for a signal on " + (want.size() > MAX_FIXED_RECORDERS ? "the first " + MAX_FIXED_RECORDERS + " of " + want.size() + " channels" : want.size() + " channel" + (want.size() == 1 ? "" : "s"))
                + ". The next " + (5 - iqRecorded) + " transmissions are saved, up to " + FixedChannelRecorder.MAX_S + " s each.");
        fixedRecording = on;
    }

    /** Called on receiver threads: takes no engine lock. */
    private FixedChannelRecorder.Files fixedFiles(long hz) {
        return new FixedChannelRecorder.Files() {
            public Path next() {
                synchronized (fileTs) {
                    if (iqRecorded >= 5) return null;
                    iqRecorded++;
                    Path f = App.recordingDir().resolve("iq").resolve(fileTs.format(new Date()) + "_TrunkDeck_IQ_CH_" + hz + "Hz_48000sps.wav");
                    log("Recording I/Q on " + mhz(hz) + " MHz to " + f.getFileName() + " (" + (5 - iqRecorded) + " more)");
                    return f;
                }
            }
            public void saved(Path f, double s) { log(String.format(Locale.ROOT, "Saved voice-channel I/Q (%.0f s): %s", s, f)); }
            public void failed(IOException e) { log("I/Q recording failed: " + e.getMessage()); }
        };
    }
    public List<Msg> recentMessages() { return new ArrayList<>(msgs); }
    public boolean isRunning() { return running; }
    public String state() { return state; }
    public String problem() { return problem; }
    public Mode mode() { return mode; }
    public void setFile(Path p, double rate, long center, double offsetHz, boolean realtime) { file = p; fileRate = rate; fileCenter = center; fileOffset = offsetHz; fileRealtime = realtime; }

    // ------------------------------------------------------------------ start / stop
    /** Runs the engine on caller-supplied sources (simulations / tests): cc = control tuner, voice = a roaming tuner. */
    public synchronized void startCustom(RadioSystem s, IqSource cc, IqSource voice) throws Exception {
        List<IqSource> l = new ArrayList<>(); l.add(cc); if (voice != null) l.add(voice);
        startCustom(s, l);
    }

    /** sources[0] = control tuner, the rest roam for voice. */
    public synchronized void startCustom(RadioSystem s, List<IqSource> sources) throws Exception {
        customSources = sources;
        try { start(s, Mode.SIMULATED); } finally { customSources = null; }
    }

    /** How many times the engine was started (tests: proves a UI action did not restart it). */
    public volatile int starts;

    public synchronized void start(RadioSystem s, Mode m) throws Exception {
        starts++;
        if (running) stop(true);   // a restart: streams stay connected (1.4.4)
        undecodable.clear(); tdma.clear(); ambeMissingLogged.set(false); voiceOnCcLogged.clear(); retunes = 0; follows = 0; phase2Calls = 0; emptyGrants = 0; recentlyEndedChannel.clear(); dmrRestHz = 0; dmrRestAt = 0; dmrWanted.clear(); lastDiag = null; iqRecorded = 0;
        lsmPreferred = "lsm".equalsIgnoreCase(s.nativeModulation); ccDemodLogged = ""; ccTdma = "tdma".equalsIgnoreCase(s.nativeModulation);
        usage.clear(); missed.clear(); missedRecent.clear(); peakConcurrent = 0; tuners.clear(); huntCount = 0; fixedWideCenter = 0; widePlanned = false;
        frequencies.reset();
        talkgroupHits.reset();
        conventional = s.fixedChannels(); parkedDecoders.clear(); scanTuner = null; scanGroups = List.of(); scanIndex = 0; lastScanAt = 0;
        speaker.holdFrequency(0); lastAnalogHeard = 0; lastAnalogAt = 0;
        nxdnSite = s.nxdnTrunk() ? new p25monitor.nxdn.NxdnSite(s::nxdnChannelHz) : null;
        dmrGuessWarned.clear();
        nxdnVoice.clear(); nxdnLogged.clear(); nxdnWatch.clear(); nxdnDeaf.clear(); nxdnHandover = 0;
        type2Digital.clear(); type2Grants = 0;
        if (s.edacs()) log("EDACS: " + p25monitor.edacs.EdacsSite.Mode.of(s.edacsMode).label + " addressing, " + s.nxdnChannels.size() + " LCN" + (s.nxdnChannels.size() == 1 ? "" : "s") + " listed; voice is analog FM or ProVoice as each grant says." + (s.nxdnChannels.isEmpty() ? " No LCN=MHz entries on the Systems page: grants can't be followed until they are added." : "") + " If something doesn't work, please report it on GitHub Issues (" + p25monitor.sdr.SoapyDriver.ISSUES_URL + ").");
        if (s.type2()) log("Motorola Type II (untested): band plan " + s.type2BandPlan() + "; voice is analog FM or P25 as each grant says, or both are tried when a grant leaves the mode out. If something doesn't work, please report it on GitHub Issues (" + p25monitor.sdr.SoapyDriver.ISSUES_URL + ").");
        if (s.type2() && p25monitor.SystemsPage.needsObtPlan(s.type2Plan, s.controlChannelsMHz))
            log("Motorola Type II: the control channel is not on 800 or 900 MHz and the band plan is Auto, so no grants or talkgroups can be shown. "
                    + "Systems page: set Band plan to VHF/UHF and enter the system's base, spacing and offset (several rows separated with ;).");
        else if (s.type2() && s.type2BandPlan().kind == p25monitor.motorola.Type2BandPlan.Kind.OBT && s.type2BandPlan().rowCount() == 0)
            log("Motorola Type II: the VHF/UHF band plan is empty, so no grants or talkgroups can be shown. Systems page: enter the base, spacing and offset.");
        if (s.analog()) log("Analog FM conventional: noise squelch level " + s.squelch + (s.channels.stream().anyMatch(c -> s.toneFor(Math.round(c.mhz * 1e6)) > 0) ? " and CTCSS tone squelch" : "") + ". If something doesn't work, please report it on GitHub Issues (" + p25monitor.sdr.SoapyDriver.ISSUES_URL + ").");
        if (s.nxdn()) log("NXDN " + (s.nxdnTrunk() ? "Type-C trunked" : "conventional") + " (untested; NXDN48 and NXDN96 are detected automatically). If something doesn't work, please report it on GitHub Issues (" + p25monitor.sdr.SoapyDriver.ISSUES_URL + ").");
        if (s.fusion()) log("Yaesu System Fusion: DN and VW voice (DN tested on a real repeater, VW untested); the caller's callsign is shown on each call. Analog FM users on a mixed-mode repeater are played as analog calls (squelch level " + s.squelch + "). If something doesn't work, please report it on GitHub Issues (" + p25monitor.sdr.SoapyDriver.ISSUES_URL + ").");
        if (s.dmr() || s.nxdn()) io.github.dsheirer.compat.Logger.sink = (who, text) -> log(who + ": " + text);
        if (s.dmr()) log("DMR " + (s.dmrTrunk() ? "trunked (" + s.dmrFlavor + ")" + (s.nxdnChannels.isEmpty() ? ", repeater N is the Nth frequency" : ", " + s.nxdnChannels.size() + " numbered channel" + (s.nxdnChannels.size() == 1 ? "" : "s") + " listed") : "conventional") + " (untested). If something doesn't work, please report it on GitHub Issues (" + p25monitor.sdr.SoapyDriver.ISSUES_URL + ").");
        SpeakerMode sm;
        try { sm = SpeakerMode.valueOf(app.settings.getProperty("native.speaker", "PRIORITY")); } catch (Exception e) { sm = SpeakerMode.PRIORITY; }
        int hold;
        try { hold = Integer.parseInt(app.settings.getProperty("native.holdTg", "-1")); } catch (Exception e) { hold = -1; }
        speaker.setQueueMaxDelay(speakerQueueMaxDelay() * 1000L);
        speaker.setMode(sm, hold);
        speaker.speaker = null; speaker.last = null;
        if (audioSinkOverride != null) audio = new AudioOut(audioSinkOverride);
        audio.setPcmTap(speakerTap);   // a new sound device would otherwise drop the home-network listen
        sys = s; mode = m; problem = null;
        callMap.clear(); recentlyEnded.clear(); adjacent.clear(); msgs.clear();
        nac = -1; sysId = -1; rfss = -1; site = -1; wacn = -1; msgTotal = 0; tsbkBad = 0; ccFreqHz = 0;
        cc.resetRecovery();
        startedAt = System.currentTimeMillis(); lastTsbkAt = 0; lastHuntAt = 0; lastCcPlanAt = startedAt; usageDecayAt = startedAt;
        List<Long> ccs = new ArrayList<>();
        for (double f : s.frequencies()) ccs.add(Math.round(f * 1e6));
        ccFreqs = ccs;
        dmrListed = new ArrayList<>(); dmrFarWarned.clear();
        if (s.dmrTrunk()) for (double f : s.nxdnChannels.values()) { long hz = Math.round(f * 1e6); if (hz > 0 && !ccs.contains(hz) && !dmrListed.contains(hz)) dmrListed.add(hz); }
        if (ccs.isEmpty()) throw new IllegalStateException(conventional ? "Enter at least one channel frequency." : "Enter a control channel frequency.");
        if (conventional) { int n = parseNac(s.nac); if (n >= 0) nac = n; }
        int expectedNac = parseNac(s.nac);
        if (EngineLibs.loadJmbe(EngineLibs.findJmbe(app.profile, app.settings.getProperty("native.jmbe", "")))) log("Voice codec: " + EngineLibs.jmbeStatus());
        else log("Voice codec not available (" + EngineLibs.jmbeStatus() + ") - calls are followed and logged but stay silent. See the Engine page.");
        if (!audio.open()) log(audio.error());
        audio.setVolume(speakerVolume() / 100f); audio.setMuted(speakerMuted());   // the local speaker only (streams and recordings get full audio)
        boolean feedMix = Boolean.parseBoolean(app.settings.getProperty("native.feedMix", "false"));
        long feedDelay;
        try { feedDelay = 1000L * Math.max(5, Math.min(600, Integer.parseInt(app.settings.getProperty("native.feedMaxDelay", "30")))); } catch (Exception e) { feedDelay = 30_000; }
        updateTalkgroups(s.talkgroups);
        Streaming kept = streaming;
        if (kept != null && keptStreams) {   // restart (Apply, another system): feeds stay connected, only changes are applied
            for (String l : kept.reconfigure(app.streams, feedMix ? CallMixer.Mode.MIX : CallMixer.Mode.QUEUE, feedDelay)) log("Streaming: " + l);
        } else {
            if (kept != null) kept.stop();
            streaming = new Streaming(app.streams, this::log, feedMix ? CallMixer.Mode.MIX : CallMixer.Mode.QUEUE, feedDelay);
        }
        keptStreams = false;
        streaming.unitTags(id -> { RadioSystem rs = sys; return rs == null ? "" : rs.radios.alias(id); });
        streaming.rdioUnitTags(id -> { RadioSystem rs = sys; return rs == null ? "" : rs.radios.alias(id); });
        streaming.rdioSystemLabel(() -> { RadioSystem rs = sys; return rs == null ? "" : rs.name; });
        streaming.feedRadioNames(id -> { RadioSystem rs = sys; return rs == null ? "" : rs.radios.alias(id); });
        if (streaming.any()) { streaming.start(); log("Streaming: " + String.join(", ", streaming.status())); }

        switch (m) {
            case RTL -> startRtl(ccs);
            case FILE -> startFile(ccs);
            case SIMULATED -> startSimulated(s, ccs, expectedNac);
        }
        ccSource = ccTuner.src;
        if (!tuners.contains(ccTuner)) tuners.add(0, ccTuner);
        if (conventional) arrangeConventional();
        else cc.buildDecoders(expectedNac);
        if (conventional) frequencies.seed(ccFreqs);
        running = true;
        if (m == Mode.RTL) publishOpenTuners();
        state = conventional ? (scanGroups.size() > 1 ? "SCANNING CHANNELS" : "LISTENING") : "LOOKING FOR CONTROL CHANNEL";
        speaker.start();
        for (Tuner t : tuners) startTuner(t);
        house = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "engine-housekeeping"); t.setDaemon(true); return t; });
        house.scheduleAtFixedRate(this::housekeeping, 250, 250, TimeUnit.MILLISECONDS);
        // end of a transmission without a terminator (fade, lost TDU): checked every 50 ms so uploads start promptly
        house.scheduleAtFixedRate(() -> { try { calls.transmissionTick(System.currentTimeMillis()); } catch (Throwable t) { log("transmission check: " + t); } }, 50, 50, TimeUnit.MILLISECONDS);
        StringBuilder w = new StringBuilder();
        for (Tuner t : tuners) w.append(w.length() > 0 ? "; " : "").append("T").append(t.id).append(t == ccTuner ? (conventional ? " channels " : " control ") : " voice ").append(t.window());
        String how = m == Mode.RTL ? "live radio" : m == Mode.FILE ? "I/Q file" : "simulated";   // Mode.RTL is any live receiver (RTL-SDR, Airspy, SoapySDR)
        log("TrunkDeck engine started (" + how + (conventional ? ", conventional" : "") + "), " + tuners.size() + " tuner(s): " + w);
        p25monitor.DiagLog.event("sdr", "engine started (" + how + (conventional ? ", conventional" : "") + "), " + tuners.size() + " tuner(s)");
    }

    void startFile(List<Long> ccs) throws Exception {
        IqFileSource f = new IqFileSource(file, fileRate, fileCenter);
        f.realtime = fileRealtime;
        ccTuner = new Tuner(1, "I/Q file", f, Tuner.Role.CONTROL);
        ccCenter = f.centerHz(); ccTuner.center = ccCenter;
        List<Long> inWin = new ArrayList<>();
        if (ccCenter > 0) for (long c : ccs) if (Math.abs(c - ccCenter) < f.sampleRate() * 0.45) inWin.add(c);
        if (inWin.isEmpty()) { ccCenter = 0; ccTuner.center = 0; inWin.add(Math.round(fileOffset)); }
        ccGroups = List.of(inWin); ccFreqs = inWin; ccGroup = 0;
        log("I/Q file " + f.name() + ": " + (int) f.sampleRate() + " S/s, " + String.format("%.1f s", f.seconds()) +
                (ccCenter > 0 ? ", centre " + mhz(ccCenter) + " MHz" : ", decoding the channel at offset " + (long) fileOffset + " Hz"));
    }

    void startSimulated(RadioSystem s, List<Long> ccs, int expectedNac) {
        if (customSources != null) {
            IqSource src = customSources.get(0);
            ccTuner = new Tuner(1, src.name(), src, Tuner.Role.CONTROL);
            tuners.add(ccTuner);
            for (int i = 1; i < customSources.size(); i++) tuners.add(new Tuner(i + 1, customSources.get(i).name(), customSources.get(i), Tuner.Role.ROAMING));
            ccGroups = groupChannels(ccs, (long) (src.sampleRate() * 0.8));
            ccGroup = 0;
            ccCenter = src.centerHz(); ccTuner.center = ccCenter;
            boolean fits = false;
            for (long f : ccs) if (ccTuner.covers(f) || Math.abs(f - ccCenter) < src.sampleRate() * 0.45) fits = true;
            if (ccCenter <= 0 || !fits) { long c = cc.dmrCentre(ccs); if (c <= 0) c = centerFor(ccGroups.get(0)); if (src.tune(c)) { ccCenter = c; ccTuner.center = c; } }
            StringBuilder n = new StringBuilder();
            for (IqSource x : customSources) n.append(n.length() > 0 ? " + " : "").append(x.name());
            log("Custom signal sources: " + n);
            return;
        }
        if (conventional) log("The built-in test signal is a sample trunked system, so it does not play these conventional channels. Plug in a receiver to listen to them.");
        SyntheticSource ss = new SyntheticSource(s, expectedNac < 0 ? 0x293 : expectedNac);
        ccTuner = new Tuner(1, "built-in test signal", ss, Tuner.Role.CONTROL);
        ccCenter = ss.centerHz(); ccTuner.center = ccCenter;
        ccGroups = List.of(List.of(ss.ccHz())); ccFreqs = List.of(ss.ccHz()); ccGroup = 0;
        log("Built-in test signal: simulated P25 system around " + mhz(ss.ccHz()) + " MHz (not a real radio signal)");
    }

    void startTuner(Tuner t) throws Exception {
        final boolean isCc = t == ccTuner;
        if (t.wideband()) { startWideTuner(t, isCc); return; }
        t.src.start(new IqSource.Listener() {
            public void samples(float[] i, float[] q, int n) {
                if (isCc) for (ChannelDecoder d : ccDecoders) runDecoder(t, d, i, q, n);
                for (ChannelDecoder d : t.decoders) runDecoder(t, d, i, q, n);
            }
            public void gap() {
                if (isCc) for (ChannelDecoder d : ccDecoders) gapDecoder(t, d);
                for (ChannelDecoder d : t.decoders) gapDecoder(t, d);
            }
            public void reset() { gap(); }
        });
    }

    /**
     * Runs one decoder on a block. An exception is contained to that decoder: logged with its stack, the decoder is
     * re-synced (and replaced if it keeps failing), the other decoders and the tuner carry on.
     */
    void runDecoder(Tuner t, ChannelDecoder d, float[] i, float[] q, int n) {
        if (d.faulted) return;
        try { d.process(i, q, n); } catch (Throwable x) { decoderFailed(t, d, x); }
    }

    void gapDecoder(Tuner t, ChannelDecoder d) {
        if (d.faulted) return;
        try { d.gap(); } catch (Throwable x) { decoderFailed(t, d, x); }
    }

    volatile boolean faultedDecoders;

    void decoderFailed(Tuner t, ChannelDecoder d, Throwable x) {
        Throwable r = p25monitor.sdr.ProcessingGuard.root(x);
        long now = System.currentTimeMillis(), count;
        String what;
        synchronized (t) {
            count = ++t.decoderErrors;
            d.faults = now - d.lastFaultAt > 10_000 ? 1 : d.faults + 1; d.lastFaultAt = now;
            what = "Tuner T" + t.id + " decoder " + mhz(d.freqHz) + " MHz failed: " + p25monitor.sdr.ProcessingGuard.describe(r, 8);
            t.lastDecoderError = new SimpleDateFormat("HH:mm:ss").format(new Date(now)) + " " + what;
        }
        if (d.faults >= 3) { d.faulted = true; faultedDecoders = true; what += " - failed 3 times in 10 s: replacing it"; }
        else {
            what += " - decoder re-synced";
            try { d.gap(); } catch (Throwable y) { d.faulted = true; faultedDecoders = true; what += " (re-sync failed too: replacing it)"; }
        }
        if (count <= 20 || count % 100 == 0) log(what + (count > 1 ? " [decoder error #" + count + "]" : ""));
    }

    /** Housekeeping: decoders that kept failing are replaced (control channel rebuilt; a voice call ended, re-followed from the next grant). */
    void replaceFaultedDecoders() {
        if (!faultedDecoders) return;
        faultedDecoders = false;
        synchronized (this) {
            boolean rebuild = false;
            for (ChannelDecoder d : ccDecoders) if (d.faulted) rebuild = true;
            if (rebuild && sys != null && ccTuner != null) {
                if (conventional) installParked(ccTuner, covered(ccTuner));
                else { log("Control-channel decoders rebuilt after repeated errors"); cc.buildDecoders(parseNac(sys.nac)); }
            }
            for (ActiveCall a : new ArrayList<>(callMap.values())) { ChannelDecoder v = a.vd; if (v != null && v.faulted && !a.ended) calls.endCall(a, "decoder error"); }
            for (Tuner t : tuners) for (ChannelDecoder d : t.decoders) if (d.faulted) {
                boolean used = false; for (ActiveCall a : callMap.values()) if (a.vd == d && !a.ended) used = true;
                if (!used) { t.decoders.remove(d); tdma.channels.values().removeIf(ch -> ch.vd == d); }
            }
        }
    }

    /** Stall watchdog and processing restarts of every tuner (log messages with the failure's stack). */
    void watchTuners() {
        if (!soapys.isEmpty() || !SoapySdr.driverLog.isEmpty()) drainSoapyLog();
        long stall = Long.getLong("trunkdeck.stallMs", 5000);
        for (Tuner t : tuners) {
            try {
                t.src.watchdog(stall);
                p25monitor.sdr.ProcessingGuard g = t.src.guard();
                if (g != null) for (String m; (m = g.events.poll()) != null; ) log("Tuner T" + t.id + ": " + m);
            } catch (Throwable x) { log("Tuner T" + t.id + " watchdog: " + x); }
        }
    }

    /**
     * A carrier with no frames: reset the demodulator. On a trunked control channel, an RTL-SDR that stays that way
     * has its USB read restarted. On a conventional channel (P25 or DMR) a non-digital carrier is normal, so the
     * USB read is left alone; only a real stall (no samples from the device) restarts it, in the tuner watchdog.
     */
    void watchSync(long now) {
        for (Tuner t : tuners) {
            java.util.LinkedHashSet<ChannelDecoder> ds = new java.util.LinkedHashSet<>();
            if (t == ccTuner) ds.addAll(ccDecoders);
            for (ChannelDecoder d : t.decoders) ds.add(d);
            for (ChannelDecoder d : ds) {
                if (d.locked(now)) { d.syncResets = 0; if ("NO SYNC".equals(problem)) problem = null; continue; }
                if (idleAlternate(t, d, now)) continue;
                // NXDN trunking: any listed channel can carry a call, so a signal that has just come up is most likely one
                boolean nxdn = nxdnTrunked() && ccDecoders.contains(d);
                if (nxdn && !d.signalLasts(now, NXDN_NO_FRAMES_MS)) continue;
                if (!d.resyncCarrier(now)) continue;
                if (logSyncReset(d, now)) {
                    String msg = "Tuner T" + t.id + " " + mhz(d.freqHz) + " MHz: signal present, no frame sync - demodulator reset #" + d.syncResetTotal;
                    log(msg);
                    p25monitor.DiagLog.event("sync", msg);
                }
                if (conventional || nxdn && othersDecode(d, now)) continue;   // the receiver works: its USB read is left alone
                if (d.syncResets >= 8) { if (problem == null) problem = "NO SYNC"; }
                else if (t.src instanceof p25monitor.sdr.IqSource.UsbRestartable usb)
                    usb.requestUsbRestart("no frame sync while a signal is present on " + mhz(d.freqHz) + " MHz");
            }
        }
    }

    /**
     * A P25 or NXDN site uses one of its control channels at a time. While one is received, a listed one that is not (often only
     * the weak edge of its neighbour) is no fault: its decoder and the receiver they share are left alone.
     */
    boolean idleAlternate(Tuner t, ChannelDecoder d, long now) {
        if (t != ccTuner || !(cc.p25Trunked() || nxdnTrunked()) || !ccDecoders.contains(d)) return false;
        for (ChannelDecoder o : ccDecoders) if (o != d && o.locked(now) && !(o.signalDb < d.signalDb)) return true;
        return false;
    }

    private static final long NXDN_NO_FRAMES_MS = 5000;
    private boolean nxdnTrunked() { return !conventional && sys != null && sys.nxdnTrunk(); }

    /** Another listed channel on the control receiver is being decoded, or was within the last 10 seconds. */
    private boolean othersDecode(ChannelDecoder d, long now) {
        for (ChannelDecoder o : ccDecoders) if (o != d && (o.locked(now) || now - o.lastFrameAt < 10_000)) return true;
        return false;
    }

    /** Trunked: every reset. Conventional: the first, then at most one line per 10 minutes, so an analog carrier does not fill the log. */
    boolean logSyncReset(ChannelDecoder d, long now) {
        if (!conventional) return true;
        if (d.syncResetTotal <= 1 || now - d.lastSyncResetLogAt >= 600_000L) {
            d.lastSyncResetLogAt = now;
            return true;
        }
        return false;
    }

    /** Shows a tuner failure on the display, and clears it once the stream is delivering again. */
    void noteTunerProblems() {
        boolean bad = false;
        String failed = null, silent = null, silentLog = null;
        boolean usb = false;
        for (Tuner t : tuners) {
            long q = t.src.quietMs();
            if (q >= SILENT_TUNER_MS && silent == null) {
                silent = "USB STREAM STOPPED ON T" + t.id + " - NO SAMPLES FOR " + quietFor(q);
                silentLog = "Tuner T" + t.id + " has sent no samples for " + q / 1000 + " s; TrunkDeck keeps closing and reopening it. If it stays silent, unplug it and plug it back in.";
            }
            String err = t.src.error();
            if (err == null) continue;
            bad = true;
            if (failed == null) { failed = "Tuner T" + t.id + " error: " + err; usb = err.toLowerCase(java.util.Locale.ROOT).contains("could not be restarted"); }
        }
        boolean wasTuner = problem != null && (problem.startsWith("USB STREAM STOPPED") || "TUNER ERROR".equals(problem));
        if (silent != null) {
            // A dongle that sends nothing stays a problem between restart tries, when its error is briefly cleared.
            if (problem == null || "NO SYNC".equals(problem) || wasTuner) {
                if (!wasTuner || !problem.startsWith("USB STREAM STOPPED ON")) { log(silentLog); p25monitor.DiagLog.event("sdr", silentLog); }
                problem = silent;
            }
        } else if (bad) {
            if (problem == null || "NO SYNC".equals(problem)) {
                problem = usb ? "USB STREAM STOPPED" : "TUNER ERROR";
                log(failed);
                p25monitor.DiagLog.event("sdr", failed);
            }
        } else if (wasTuner) problem = null;
    }

    /** A live tuner silent this long is shown as a problem, even while its restarts are still being tried. */
    static final long SILENT_TUNER_MS = 60_000L;

    static String quietFor(long ms) {
        long s = ms / 1000;
        if (s < 120) return s + " S";
        if (s < 7200) return s / 60 + " MIN";
        return String.format(java.util.Locale.ROOT, "%.1f H", s / 3600.0);
    }

    /**
     * Wideband tuner: the filter bank splits each block into 312.5 kHz sub-bands (only those a decoder needs), then
     * every decoder runs on its sub-band - in parallel on a few threads when there are several.
     */
    void startWideTuner(Tuner t, boolean isCc) throws Exception {
        final PolyphaseBank b = t.bank;
        final boolean[] need = new boolean[b.M];
        final int threads = Integer.getInteger("trunkdeck.wideThreads", Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
        t.src.start(new IqSource.Listener() {
            public void samples(float[] i, float[] q, int n) {
                long t0 = System.nanoTime();
                ChannelDecoder[] cc = isCc ? ccDecoders.toArray(new ChannelDecoder[0]) : new ChannelDecoder[0];
                ChannelDecoder[] vd = t.decoders.toArray(new ChannelDecoder[0]);
                java.util.Arrays.fill(need, false);
                long c = t.center;
                for (ChannelDecoder d : cc) need[d.band = b.band(d.centerHz - c)] = true;
                for (ChannelDecoder d : vd) need[d.band = b.band(d.centerHz - c)] = true;
                b.process(i, q, n, need);
                int m = b.outN;
                int all = cc.length + vd.length;
                if (threads > 1 && all >= 3) {
                    ChannelDecoder[] list = new ChannelDecoder[all];
                    System.arraycopy(cc, 0, list, 0, cc.length); System.arraycopy(vd, 0, list, cc.length, vd.length);
                    widePool().submit(() -> java.util.Arrays.stream(list).parallel().forEach(d -> runDecoder(t, d, b.outI[d.band], b.outQ[d.band], m))).join();
                } else {
                    for (ChannelDecoder d : cc) runDecoder(t, d, b.outI[d.band], b.outQ[d.band], m);
                    for (ChannelDecoder d : vd) runDecoder(t, d, b.outI[d.band], b.outQ[d.band], m);
                }
                t.dspNanos += System.nanoTime() - t0; t.dspSamples += n;
            }
            public void gap() {
                if (isCc) for (ChannelDecoder d : ccDecoders) gapDecoder(t, d);
                for (ChannelDecoder d : t.decoders) gapDecoder(t, d);
            }
            /** After a processing failure: filter bank history cleared, every decoder re-synced. */
            public void reset() { b.reset(); gap(); }
        });
    }

    synchronized java.util.concurrent.ForkJoinPool widePool() {
        if (widePool == null) {
            int n = Integer.getInteger("trunkdeck.wideThreads", Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
            widePool = new java.util.concurrent.ForkJoinPool(n, pool -> { var w = java.util.concurrent.ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool); w.setName("wideband-decoder-" + w.getPoolIndex()); w.setDaemon(true); return w; }, null, false);
        }
        return widePool;
    }

    /**
     * Real receivers: every Airspy R2 or Mini and RTL-SDR dongle found, plus (1.7.0, only SDRplay is tested with real hardware) SDRplay,
     * HackRF, LimeSDR and USRP receivers through SoapySDR. The control tuner is the one set to "control", else an
     * Airspy set to "auto" (it covers the control channel and the voice channels around it at once), else a SoapySDR
     * receiver set to "auto" (wideband like the Airspy), else an RTL dongle set to "auto". Every other receiver roams for voice.
     */
    void startRtl(List<Long> ccs) throws Exception {
        List<RtlSdr.Info> found = new ArrayList<>();
        List<AirspyR2.Info> spies = new ArrayList<>();
        List<SoapySdr.Info> soapy = new ArrayList<>();
        String rtlErr = null, usbErr = null, soapyErr = null;
        SoapySdr.enabled = soapyEnabled(app.settings);
        try { found = RtlSdr.list(); } catch (Throwable t) { rtlErr = t.getMessage(); }
        if (app != null && app.profile != null)
            Profiles.restoreClaimedRtlSerials(found, Profiles.libraryOf(app.profile), app.profile);
        try { spies = AirspyR2.list(); } catch (Throwable t) { usbErr = t.getMessage(); }
        log("librtlsdr: " + (rtlErr == null ? RtlSdr.libraryInfo() : rtlErr) + "; " + found.size() + " RTL-SDR dongle(s) found");
        log("libusb (Airspy): " + (usbErr == null ? LibUsb.get().from + " " + LibUsb.get().version() : usbErr) + "; " + spies.size() + " Airspy receiver(s) found");
        for (AirspyR2.Info a : spies) if (!a.note.isBlank()) log("Airspy " + a.label());
        if (SoapySdr.enabled) {
            // After the Airspy list, and one Soapy driver at a time (SoapySdr.list). A parallel search crashes in libusb.
            long t0 = System.currentTimeMillis();
            try { soapy = SoapySdr.list(); } catch (Throwable t) { soapyErr = String.valueOf(t.getMessage()); }
            drainSoapyLog();
            if (soapyErr == null) {
                log("SoapySDR (SDRplay / HackRF / LimeSDR / USRP): " + SoapySdr.libraryInfo() + "; " + soapy.size() + " receiver(s) found in " + (System.currentTimeMillis() - t0) + " ms");
                for (String st : SoapySdr.status()) if (!st.contains("driver ready")) log("SoapySDR " + st);
            } else log("SoapySDR receivers (SDRplay / HackRF / LimeSDR / USRP): not available - " + soapyErr.split("\n")[0]);
        } else log("SoapySDR receivers switched off (Engine page)");
        List<AirspyR2.Info> usable = new ArrayList<>();
        for (AirspyR2.Info a : spies) if (!AirspySettings.load(app.settings, a.key()).role.equals("off")) usable.add(a);
        List<SoapySdr.Info> soapyUsable = new ArrayList<>();
        for (SoapySdr.Info a : soapy) if (!SoapySettings.load(app.settings, a.key(), a.driver).role.equals("off")) soapyUsable.add(a);
        // the widest receiver first: it becomes the control tuner when several are set to "auto"
        soapyUsable.sort(Comparator.comparingDouble((SoapySdr.Info a) -> -SoapySettings.load(app.settings, a.key(), a.driver).rate));
        List<String> heldNotes = new ArrayList<>();
        Map<String, String> held = tunersHeldElsewhere();
        found.removeIf(d -> skipHeld(d.key(), d.label(), held, heldNotes));
        usable.removeIf(a -> skipHeld(a.key(), a.label(), held, heldNotes));
        soapyUsable.removeIf(a -> skipHeld(a.key(), a.tagged(), held, heldNotes));
        if (found.isEmpty() && usable.isEmpty() && soapyUsable.isEmpty()) {
            if (!heldNotes.isEmpty()) {
                problem = "TUNER IN USE";
                throw new IllegalStateException("Those receivers are in use by another TrunkDeck window. " + String.join(" ", heldNotes));
            }
            problem = "NO TUNER FOUND";
            if (found.isEmpty() && rtlErr != null && spies.isEmpty() && soapy.isEmpty()) throw new IllegalStateException(rtlErr);
            throw new IllegalStateException((spies.isEmpty() && soapy.isEmpty() ? "No RTL-SDR dongle, Airspy or other receiver found. Plug it in" : "Every receiver is set to \"off\" (Engine page \u2192 Tuners). Plug in another or change its role")
                    + (System.getProperty("os.name", "").toLowerCase().contains("win") ? " and install the WinUSB driver with Zadig (Setup & Help)." : " and check the udev rules (Setup & Help).")
                    + (soapyErr != null && SoapySdr.enabled ? " SDRplay / HackRF / LimeSDR / USRP: " + soapyErr.split("\n")[0] : ""));
        }
        AirspyR2.Info ca = null; RtlSdr.Info ci = null; SoapySdr.Info cs = null;
        for (AirspyR2.Info a : usable) if (AirspySettings.load(app.settings, a.key()).role.equals("control")) { ca = a; break; }
        if (ca == null) for (SoapySdr.Info a : soapyUsable) if (SoapySettings.load(app.settings, a.key(), a.driver).role.equals("control")) { cs = a; break; }
        if (ca == null && cs == null) for (RtlSdr.Info d : found) if (TunerSettings.load(app.settings, d.key()).role.equals("control")) { ci = d; break; }
        if (ca == null && cs == null && ci == null) for (AirspyR2.Info a : usable) if (AirspySettings.load(app.settings, a.key()).role.equals("auto")) { ca = a; break; }
        if (ca == null && cs == null && ci == null) for (SoapySdr.Info a : soapyUsable) if (SoapySettings.load(app.settings, a.key(), a.driver).role.equals("auto")) { cs = a; break; }
        if (ca == null && cs == null && ci == null) for (RtlSdr.Info d : found) if (TunerSettings.load(app.settings, d.key()).role.equals("auto")) { ci = d; break; }
        if (ca == null && cs == null && ci == null) throw new IllegalStateException(conventional
                ? "No receiver is set to listen (Engine page \u2192 Tuners)."
                : "No receiver is assigned to the control channel (Engine page \u2192 Tuners).");
        int id = 2;
        if (ca != null || cs != null) {
            IqSource src; String label; long fixed;
            if (ca != null) { AirspySettings as = AirspySettings.load(app.settings, ca.key()); src = openAirspy(ca); label = ca.label().trim(); fixed = as.centerHz(); }
            else { SoapySettings ss = SoapySettings.load(app.settings, cs.key(), cs.driver); src = openSoapy(cs); label = cs.tagged(); fixed = ss.centerHz(); }
            ccTuner = new Tuner(1, label, src, Tuner.Role.CONTROL);
            tuners.add(ccTuner);
            ccSource = src;
            if (ccTuner.wideband()) {
                ccGroups = groupChannels(ccs, (long) (2 * ccTuner.halfSpan()));
                ccGroup = 0;
                fixedWideCenter = fixed;
                long c0 = fixedWideCenter > 0 ? fixedWideCenter : TunerPlanner.planWide(ccs, Map.of(), List.of(), x -> false, ccTuner.halfSpan(), ccTuner.dcGuard, 0);
                if (fixedWideCenter <= 0 && cc.dmrCentre(ccs) > 0) c0 = cc.dmrCentre(ccs);
                cc.retuneTo(c0 > 0 ? c0 : centerFor(ccGroups.get(0)), fixedWideCenter > 0 ? "fixed centre from the Engine page" : conventional ? "listening on the saved channels" : "start: covers the control channels; re-centred for the voice band once the site's channel plan is known");
                log((conventional ? "Tuner T1: " : "Control tuner T1: ") + label + " (" + String.format(Locale.ROOT, "%.1f MS/s", src.sampleRate() / 1e6) + ", wideband: "
                        + (conventional ? "every saved channel in " : "control channel + every voice channel in ")
                        + String.format(Locale.ROOT, "%.1f MHz", 2 * ccTuner.halfSpan() / 1e6) + ")");
            } else {   // a SoapySDR receiver at a rate the filter bank cannot split: decoded like an RTL dongle
                ccGroups = groupChannels(ccs, (long) (2 * ccTuner.halfSpan()));
                ccGroup = 0;
                long c0 = TunerPlanner.plan(ccs, Map.of(), x -> false, ccTuner.halfSpan(), ccTuner.dcGuard, 0);
                if (cc.dmrCentre(ccs) > 0) c0 = cc.dmrCentre(ccs);
                cc.retuneTo(c0 > 0 ? c0 : centerFor(ccGroups.get(0)), conventional ? "listening on the saved channels" : "start");
                log((conventional ? "Tuner T1: " : "Control tuner T1: ") + label + " (" + String.format(Locale.ROOT, "%.3f MS/s", src.sampleRate() / 1e6) + ", not a wideband rate: decoded like an RTL dongle)");
            }
        } else {
            ccGroups = groupChannels(ccs, 2_000_000);
            ccGroup = 0;
            RtlSdr d = openDongle(ci);
            ccTuner = new Tuner(1, ci.label().trim(), d, Tuner.Role.CONTROL);
            tuners.add(ccTuner);
            ccSource = d;
            long c0 = TunerPlanner.plan(ccs, Map.of(), x -> false, ccTuner.halfSpan(), ccTuner.dcGuard, 0);  // main + alternate if they fit
            if (cc.dmrCentre(ccs) > 0) c0 = cc.dmrCentre(ccs);
            cc.retuneTo(c0 > 0 ? c0 : centerFor(ccGroups.get(0)), conventional ? "listening on the saved channels" : "start");
            log((conventional ? "Tuner T1: " : "Control tuner T1: ") + ci.label() + " (" + d.tunerName() + ")");
        }
        for (AirspyR2.Info v : usable) {
            if (v == ca) continue;
            String role = AirspySettings.load(app.settings, v.key()).role;
            if (role.equals("control")) continue;
            AirspyR2 r = openAirspy(v);
            tuners.add(new Tuner(id++, v.label().trim(), r, Tuner.Role.ROAMING));
            log("Voice tuner T" + (id - 1) + ": " + v.label() + (conventional ? " (wideband, parked on a conventional channel)" : " (wideband, roams to cover voice grants outside the other windows)"));
        }
        for (SoapySdr.Info v : soapyUsable) {
            if (v == cs) continue;
            String role = SoapySettings.load(app.settings, v.key(), v.driver).role;
            if (role.equals("control")) continue;
            SoapySdr r;
            try { r = openSoapy(v); } catch (RuntimeException e) { log("Voice tuner " + v.tagged() + " not used: " + e.getMessage()); continue; }   // a voice receiver that fails does not stop the engine
            Tuner t = new Tuner(id++, v.tagged(), r, Tuner.Role.ROAMING);
            tuners.add(t);
            log("Voice tuner T" + (id - 1) + ": " + v.tagged() + " (" + (t.wideband() ? "wideband, " : "") + (conventional ? "parked on a conventional channel" : "roams to cover voice grants outside the other windows") + ")");
        }
        for (RtlSdr.Info v : found) {
            if (v == ci) continue;
            String role = TunerSettings.load(app.settings, v.key()).role;
            if (role.equals("off") || role.equals("control")) continue;
            RtlSdr r = openDongle(v);
            tuners.add(new Tuner(id++, v.label().trim(), r, Tuner.Role.ROAMING));
            log("Voice tuner T" + (id - 1) + ": " + v.label() + " (" + r.tunerName() + ")" + (conventional ? " - parked on a conventional channel" : " - roams to cover voice grants outside the other windows"));
        }
        if (tuners.size() == 1 && !conventional) log(ccTuner.wideband() ? (ccTuner.src instanceof AirspyR2 ? "One Airspy" : "One wideband receiver") + ": every voice channel inside its window is decoded (" + ccTuner.window() + ")."
                : "Only one dongle: voice channels are decoded only when they fall inside the control dongle's window (about 2 MHz).");
        for (Tuner t : tuners) if (t.src instanceof SoapySdr s && !s.info().driver.tested()) { log("Note: " + SoapyDriver.UNTESTED_NOTE); break; }
    }

    SoapySdr openSoapy(SoapySdr.Info i) {
        SoapySettings s = SoapySettings.load(app.settings, i.key(), i.driver);
        SoapySdr d = new SoapySdr(i);
        d.open(s.rate, s.gain, s.ppm, s.biasTee, s.antenna);
        soapys.add(d);
        drainSoapyLog();
        log("Opened " + i.tagged() + ": " + d.configReport);
        return d;
    }

    /** SoapySDR and driver messages (warnings / errors) into the engine log. */
    void drainSoapyLog() {
        int n = 0;
        for (String m; (m = SoapySdr.driverLog.poll()) != null; ) if (n++ < 40) log("SoapySDR " + m);
    }

    AirspyR2 openAirspy(AirspyR2.Info i) {
        AirspySettings s = AirspySettings.load(app.settings, i.key());
        AirspyR2 a = new AirspyR2(i);
        a.open();
        airspys.add(a);
        double rate = AirspyR2.chooseRate(s.rate, a.offeredRates());
        if (Math.abs(rate - s.rate) >= 1) log(i.label() + ": " + AirspyR2.rateLabel(s.rate) + " is not one of its rates; using " + AirspyR2.rateLabel(rate));
        try { a.configure(rate, AirspyR2.Gain.parse(s.gain), s.biasTee, s.packing); }
        catch (RuntimeException e) { a.stop(); airspys.remove(a); throw e; }
        log("Opened " + i.label() + ": firmware " + (a.firmware.isBlank() ? "?" : a.firmware) + ", " + AirspyR2.rateLabel(rate)
                + " (" + AirspyR2.coverageText(rate) + "), gain " + a.gain().describe() + (s.biasTee ? ", bias-T ON" : ", bias-T off") + (s.packing ? ", USB packing on" : ""));
        return a;
    }

    RtlSdr openDongle(RtlSdr.Info i) throws Exception {
        TunerSettings t = TunerSettings.load(app.settings, i.key());
        RtlSdr d = new RtlSdr(i);
        d.setSampleRate(2_400_000);
        d.open();
        d.configure(t.ppm, t.gainTenths, t.biasTee);
        dongles.add(d);
        log("Opened " + i.label() + ": PPM " + t.ppm + ", gain " + (t.gainTenths < 0 ? "auto" : t.gainTenths / 10.0 + " dB") + (t.biasTee ? ", bias-T on" : ""));
        return d;
    }

    /** Open RTL dongles. The Engine page uses these when a rescan cannot read the serial of a dongle this process already has open. */
    public synchronized List<RtlSdr.Info> openRtlInfos() {
        List<RtlSdr.Info> out = new ArrayList<>();
        for (RtlSdr d : dongles) out.add(d.info());
        return out;
    }

    /**
     * Writes a gain step to the running dongle with this settings key. No-op when monitoring is stopped or that
     * dongle was not opened. Does not retune, and does not change PPM, role, or bias-T.
     */
    public void applyRtlGain(String key, int gainTenths) {
        if (key == null) return;
        RtlSdr target = null;
        synchronized (this) {
            if (!running || mode != Mode.RTL) return;
            for (RtlSdr d : dongles) if (key.equals(d.info().key())) { target = d; break; }
        }
        if (target == null || !target.applyGain(gainTenths)) return;
        int applied = target.gainSetting();
        log("RTL-SDR " + target.info().label().trim() + " gain " + (applied < 0 ? "auto" : applied / 10.0 + " dB"));
    }

    /**
     * Writes a gain code ("agc:3", "db:40") to the running SoapySDR receiver (SDRplay, HackRF, LimeSDR, USRP) with this
     * settings key. False when monitoring is stopped or that receiver was not opened. Does not retune.
     */
    public boolean applySoapyGain(String key, String code) {
        if (key == null) return false;
        SoapySdr target = null;
        synchronized (this) {
            if (!running) return false;
            for (SoapySdr d : soapys) if (key.equals(d.info().key())) { target = d; break; }
        }
        if (target == null || !target.setGain(code)) return false;
        log(target.info().tagged() + " gain " + target.gainReport);
        drainSoapyLog();
        return true;
    }

    static List<List<Long>> groupChannels(List<Long> ccs, long span) {
        List<Long> s = new ArrayList<>(ccs);
        Collections.sort(s);
        List<List<Long>> g = new ArrayList<>();
        for (long f : s) {
            if (!g.isEmpty() && f - g.get(g.size() - 1).get(0) <= span * 0.8) g.get(g.size() - 1).add(f);
            else { List<Long> n = new ArrayList<>(); n.add(f); g.add(n); }
        }
        if (g.isEmpty()) g.add(new ArrayList<>(List.of(0L)));
        return g;
    }

    /** Centre frequency for a group of channels: midpoint, moved so no channel sits on the dongle's DC spike. */
    static long centerFor(List<Long> g) {
        long lo = g.get(0), hi = g.get(g.size() - 1), c = (lo + hi) / 2;
        boolean clash = true;
        for (int tries = 0; tries < 20 && clash; tries++) {
            clash = false;
            for (long f : g) if (Math.abs(f - c) < 120_000) { clash = true; break; }
            if (clash) c -= 150_000;
        }
        return c;
    }

    // ------------------------------------------------------------------ conventional (fixed channels)
    /** Park each receiver on as many saved channels as fit. One receiver scans whatever is left. */
    void arrangeConventional() {
        List<Tuner> ts = new ArrayList<>(tuners);
        if (ts.isEmpty() || ccFreqs.isEmpty()) return;
        double[] half = new double[ts.size()];
        long[] guard = new long[ts.size()];
        for (int i = 0; i < ts.size(); i++) { half[i] = ts.get(i).halfSpan(); guard[i] = ts.get(i).dcGuard; }
        ConventionalPlan.Result plan = ConventionalPlan.assign(half, guard, ccFreqs);
        for (ConventionalPlan.Park p : plan.parks) tunePark(ts.get(p.tuner), p.centerHz, "channels " + mhzList(p.channels));
        if (plan.scanning()) {
            scanTuner = ts.get(plan.scanTuner);
            scanGroups = plan.scanGroups;
            scanIndex = 0;
            lastScanAt = System.currentTimeMillis();
            List<Long> g = scanGroups.get(0);
            tunePark(scanTuner, ConventionalPlan.center(g, scanTuner.halfSpan(), scanTuner.dcGuard), "scanning " + scanGroups.size() + " groups, starting with " + mhzList(g));
            log("More channels than receivers: T" + scanTuner.id + " checks the rest a group at a time, and stays while a call is on it.");
        } else log("Conventional: listening on " + ccFreqs.size() + " channel" + (ccFreqs.size() == 1 ? "" : "s") + ".");
    }

    void tunePark(Tuner t, long center, String why) {
        if (t == null) return;
        if (t == ccTuner) cc.retuneTo(center, why);
        else retunePark(t, center, why);
    }

    /** Parks a receiver that is not the first one, and listens on the saved channels inside its window. */
    void retunePark(Tuner t, long c, String why) {
        if (t == null || t.src == null) return;
        if (!t.src.tune(c)) { installParked(t, covered(t)); return; }
        var tap = retuneTap; if (tap != null) tap.accept(new long[]{t.id, calls.callsOn(t), c});
        t.center = c; t.retunes++; t.lastRetuneAt = System.currentTimeMillis(); retunes++;
        log("Tuner T" + t.id + " -> " + t.window() + " (" + why + ")");
        installParked(t, covered(t));
    }

    List<Long> covered(Tuner t) {
        List<Long> l = new ArrayList<>();
        if (t == null) return l;
        for (long f : ccFreqs) if (t.covers(f)) l.add(f);
        return l;
    }

    /** Decoders for these conventional channels. Trunked voice-call decoders on the same receiver are left alone. */
    void installParked(Tuner t, List<Long> freqs) {
        if (t == null) return;
        List<Long> want = new ArrayList<>();
        if (freqs != null) for (long f : freqs) if (f > 0 && t.covers(f) && !want.contains(f)) want.add(f);
        if (t == ccTuner) {
            parkedDecoders.removeAll(ccDecoders);
            List<ChannelDecoder> list = new ArrayList<>();
            for (long f : want) { ChannelDecoder d = voiceDecoder(t, f); parkedDecoders.add(d); list.add(d); }
            ccDecoders.clear();
            ccDecoders.addAll(list);
        } else {
            t.decoders.removeIf(parkedDecoders::remove);
            for (long f : want) { ChannelDecoder d = voiceDecoder(t, f); parkedDecoders.add(d); t.decoders.add(d); }
        }
    }

    ChannelDecoder voiceDecoder(Tuner t, long f) {
        if (sys != null && sys.dmr()) return dmrDecoder(t, f);
        if (sys != null && sys.nxdn()) return nxdnDecoder(t, f);
        if (sys != null && sys.fusion()) return ysfDecoder(t, f);
        if (sys != null && sys.analog()) return analogDecoder(t, f);
        int nac = sys == null ? -1 : sys.nacFor(f);
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {
            public void ldu(int n, int duid, byte[][] imbe, P25Framer.LinkControl lc, P25Framer.EncryptionSync ess) { voice.onConventional(f, n, imbe, lc, ess); }
            public void tdulc(int n, P25Framer.LinkControl lc) { voice.onConventionalLc(f, lc); }
            public void terminator(int n, int duid) { voice.onConventionalEnd(f); }
        }, 0, modulation(), lsmPreferred, nac);
        if (nac >= 0) for (ChannelDecoder.Demod p : d.paths) p.framer.enforceNac = true;
        d.near = near(f);
        d.anchor = () -> tunerAnchor(t, d, f);
        return d;
    }

    /** The system's other channels so close to {@code f} that its decoder can hear them. */
    private long[] near(long f) { return ccFreqs.stream().filter(o -> o != f && Math.abs(o - f) < ChannelDecoder.NEAR_HZ).mapToLong(Long::longValue).distinct().toArray(); }

    /** Tier III channel numbers whose guessed frequency was already pointed out in the log. */
    final java.util.Set<Integer> dmrGuessWarned = ConcurrentHashMap.newKeySet();

    /** A channel decoder whose P25 framer is idle and whose samples feed the DMR receiver. */
    ChannelDecoder dmrDecoder(Tuner t, long f) {
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {}, 0);
        int cc = sys == null ? -1 : sys.colorCodeFor(f);
        int slot = sys == null ? 0 : sys.slotFor(f);
        // Repeaters by the number grants use: the "number=MHz" list, else the listed frequencies in order.
        java.util.List<Long> chans = sys == null ? new java.util.ArrayList<>() : sys.dmrTrunk() ? sys.dmrRepeaterHz() : new java.util.ArrayList<>();
        if (sys != null && !sys.dmrTrunk()) for (double mhz : sys.frequencies()) chans.add(Math.round(mhz * 1e6));
        long base = sys == null || sys.frequencies().isEmpty() ? f : Math.round(sys.frequencies().get(0) * 1e6);
        p25monitor.dmr.DmrTrunk trunk = sys != null && sys.dmrTrunk() ? new p25monitor.dmr.DmrTrunk(p25monitor.dmr.DmrTrunk.flavor(sys.dmrFlavor)) : null;
        if (trunk != null) {
            RadioSystem s0 = sys; trunk.table = n -> s0.nxdnChannelHz(n);
            java.util.Map<Integer, Long> listedHz = new java.util.HashMap<>();
            for (java.util.Map.Entry<Integer, Double> e : s0.nxdnChannels.entrySet()) listedHz.put(e.getKey(), Math.round(e.getValue() * 1e6));
            trunk.listed = listedHz;   // the channel plan of unlisted channels is worked out from these
        }
        final long freq = f;
        p25monitor.dmr.DmrDecoder.Listener events = new p25monitor.dmr.DmrDecoder.Listener() {
            public void group(long hz, int sl, int color, int tg, int src, byte[][] ambe) { voice.onDmr(hz, sl, color, tg, src, true, ambe); d.lastFrameAt = System.currentTimeMillis(); }
            public void unit(long hz, int sl, int color, int target, int src) { voice.onDmr(hz, sl, color, target, src, false, new byte[0][]); d.lastFrameAt = System.currentTimeMillis(); }
            public void encrypted(long hz, int sl, int color) { voice.onDmrEncrypted(hz, sl, color); }
            public void end(long hz, int sl) { voice.onDmrEnd(hz, sl); }
            long guessedLogged, plannedLogged;
            public void grant(p25monitor.dmr.DmrTrunk.Grant g) {
                if (trunk != null && trunk.planned > plannedLogged) {
                    plannedLogged = trunk.planned;
                    if (dmrGuessWarned.add(g.lcn)) log("DMR Tier III: channel " + g.lcn + " is not in the channel list; worked out as " + mhz(g.hz) + " MHz from the listed channels ("
                            + mhz(trunk.planBase) + " MHz + channel x " + (trunk.planStep / 1000.0) + " kHz). If its calls stay silent, add it on the Systems page as " + g.lcn + "=<MHz>.");
                }
                if (trunk != null && trunk.guessed > guessedLogged) {
                    guessedLogged = trunk.guessed;
                    if (dmrGuessWarned.add(g.lcn)) log("DMR Tier III (untested): channel " + g.lcn + " is not in the channel list, so its frequency is a guess (" + mhz(g.hz)
                            + " MHz). Add it on the Systems page as " + g.lcn + "=<MHz>, from the site's channel list (RadioReference: LCN / LPCN).");
                }
                voice.onDmrGrant(g); d.lastFrameAt = System.currentTimeMillis();
            }
            public void rest(int repeater, int sl, long hz, boolean moved) {
                long now = System.currentTimeMillis();
                if (moved) log("DMR " + (sl == 0 ? "free repeater (XPT)" : "rest channel") + " (untested) -> repeater " + repeater + (sl == 0 ? "" : " slot " + sl)
                        + (hz > 0 ? " " + mhz(hz) + " MHz" : " (not in the channel list: add it as " + repeater + "=<MHz> on the Systems page, or list every repeater, repeater 1 first)"));
                if (hz > 0) { dmrRestHz = hz; dmrRestAt = now; }
                d.lastFrameAt = now;
            }
            public void xptCall(int repeater, long hz, int tg, int src) {
                long now = System.currentTimeMillis();
                if (hz > 0) dmrWanted.put(hz, now + 3000);
                String sig = tg + "/" + repeater;
                if (!sig.equals(lastXptCall) || now - lastXptCallAt > 10_000) {
                    lastXptCall = sig; lastXptCallAt = now;
                    log("DMR XPT call TG " + tg + (src > 0 ? " from " + src : "") + " on repeater " + repeater
                            + (hz > 0 ? " " + mhz(hz) + " MHz" : " (not in the frequency list: list every repeater, repeater 1 first)"));
                }
                d.lastFrameAt = now;
            }
            public void alias(int src, String text) { log("DMR talker alias " + src + " " + text); }
            public void unitAudio(long hz, int sl, int color, int target, int src, byte[][] ambe) { voice.onDmr(hz, sl, color, target, src, false, ambe); d.lastFrameAt = System.currentTimeMillis(); }
            public void control(String text) { onDmrControl(freq, d, text); }
            public void controlError() { tsbkBad++; }
            public void emergency(long hz, int sl) { voice.onDmrEmergency(hz, sl); }
        };
        d.dmr = new p25monitor.dmr.DmrDecoder(f, cc, slot, trunk, base, chans, events, p25monitor.dsp.Channelizer.OUT_RATE);
        d.anchor = () -> tunerAnchor(t, d, freq);
        return d;
    }

    /** A channel decoder whose P25 framer is idle and whose samples feed an analog FM receiver with tone squelch. */
    ChannelDecoder analogDecoder(Tuner t, long f) {
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {}, 0);
        final long freq = f;
        double tone = sys == null ? 0 : sys.toneFor(f);
        d.analog = new p25monitor.analog.FmReceiver(tone, analogListener(d, freq));
        d.analog.setSquelch(sys == null ? p25monitor.analog.FmReceiver.SQUELCH_DEFAULT : sys.squelch);
        d.anchor = () -> tunerAnchor(t, d, freq);
        return d;
    }

    /** Analog FM transmissions on channel {@code freq} into calls (shared by analog systems and mixed-mode Fusion). */
    p25monitor.analog.FmReceiver.Listener analogListener(ChannelDecoder d, long freq) {
        return new p25monitor.analog.FmReceiver.Listener() {
            public void start(double toneHz) { if (lockedOut(freq)) return; d.lastFrameAt = System.currentTimeMillis(); voice.onAnalogStart(freq, toneHz); }
            public void tone(double toneHz) { voice.onAnalogTone(freq, toneHz); }
            public void audio(float[] pcm) { if (lockedOut(freq)) return; d.lastFrameAt = System.currentTimeMillis(); voice.onAnalogAudio(freq, pcm); }
            public void end() { voice.onAnalogEnd(freq); }
        };
    }

    // ------------------------------------------------------------------ Motorola Type II (untested on air)
    /** Type II: last known voice mode per talkgroup (true = P25). A mode detected on the voice channel is stored here and does not change {@link #type2Grants}. */
    final Map<Integer, Boolean> type2Digital = new ConcurrentHashMap<>();
    /** Type II: digital grants minus analog grants, the guess for a call whose grant was missed. */
    int type2Grants;

    /** A channel decoder whose P25 framer is idle and whose samples feed the Type II control channel receiver. */
    ChannelDecoder type2Decoder(Tuner t, long f) {
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {}, 0);
        final long freq = f;
        p25monitor.motorola.Type2Site site = new p25monitor.motorola.Type2Site(sys.type2BandPlan(), f, new p25monitor.motorola.Type2Site.Listener() {
            public void grant(int tg, int status, int src, int channel, long hz, Boolean digital, boolean update) { cc.type2Grant(tg, status, src, channel, hz, digital, update); }
            public void message(String text) { onDmrControl(freq, d, text); }
        });
        d.type2 = new p25monitor.motorola.Type2Demod(new p25monitor.motorola.Type2Demod.Listener() {
            public void osw(p25monitor.motorola.Type2Frame.Osw w) { site.osw(w); }
            public void bad() { tsbkBad++; }
        });
        d.anchor = () -> tunerAnchor(t, d, freq);
        return d;
    }

    // ------------------------------------------------------------------ EDACS
    /** The EDACS site state of the control channel being decoded (site ID, control channel LCN), for diagnostics. */
    volatile p25monitor.edacs.EdacsSite edacsSite;
    /** EDACS channel filter: 9600 bit/s FSK needs more than P25's 6.25 kHz. */
    static final double EDACS_CUTOFF_HZ = 8500;

    /** A channel decoder whose P25 framer is idle and whose samples feed the EDACS control channel receiver. */
    ChannelDecoder edacsDecoder(Tuner t, long f) {
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {}, 0);
        d.widen(t.decoderRate(), EDACS_CUTOFF_HZ);
        final long freq = f;
        RadioSystem s = sys;
        p25monitor.edacs.EdacsSite site = new p25monitor.edacs.EdacsSite(p25monitor.edacs.EdacsSite.Mode.of(s.edacsMode), s::nxdnChannelHz, new p25monitor.edacs.EdacsSite.Listener() {
            public void grant(int group, int src, int lcn, long hz, boolean digital, boolean emergency, boolean update) { cc.edacsGrant(group, src, lcn, hz, digital, emergency, update); }
            public void message(String text) { onDmrControl(freq, d, text); }
        });
        d.edacs = new p25monitor.edacs.EdacsDemod(new p25monitor.edacs.EdacsDemod.Listener() {
            public void frame(int m1, int m2) { edacsSite = site; site.frame(m1, m2); }
            public void bad() { tsbkBad++; }
        });
        d.anchor = () -> tunerAnchor(t, d, freq);
        return d;
    }

    // ------------------------------------------------------------------ NXDN (untested on air)
    /** Type-C site state (channel access information). Null unless the system is NXDN trunked. */
    p25monitor.nxdn.NxdnSite nxdnSite;
    /** NXDN voice channels opened for assignments, on the control tuner or a roaming one, by downlink Hz. */
    final Map<Long, ChannelDecoder> nxdnVoice = new ConcurrentHashMap<>();
    /** Of these, the ones on listed control channels the control tuner does not cover: they stay while their tuner is free. */
    final java.util.Set<ChannelDecoder> nxdnWatch = ConcurrentHashMap.newKeySet();
    /** The control channel another receiver found last, and when the control tuner was moved to it. */
    private long nxdnHandover, nxdnHandoverAt;
    /** Control channels the control tuner did not hear when it was moved to them, and when: they are left to the other receiver. */
    final Map<Long, Long> nxdnDeaf = new ConcurrentHashMap<>();
    /** Last time each NXDN warning was logged, so a repeating assignment does not flood the log. */
    final Map<String, Long> nxdnLogged = new ConcurrentHashMap<>();

    /** A channel decoder whose P25 framer is idle and whose samples feed the NXDN demodulator (NXDN48 and NXDN96). */
    ChannelDecoder nxdnDecoder(Tuner t, long f) {
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {}, 0);
        final long freq = f;
        d.nxdn = new p25monitor.nxdn.NxdnDecoder(new p25monitor.nxdn.NxdnDecoder.Listener() {
            public void call(p25monitor.nxdn.NxdnMessage m, boolean control) {
                d.lastFrameAt = System.currentTimeMillis();
                if (control) onNxdnAssignment(freq, m); else if (!nxdnElsewhere(freq, d)) voice.onNxdnCall(freq, m);
            }
            public void voice(byte[][] frames) { d.lastFrameAt = System.currentTimeMillis(); if (!nxdnElsewhere(freq, d)) voice.onNxdnVoice(freq, frames); }
            public void release(p25monitor.nxdn.NxdnMessage m) { if (!nxdnElsewhere(freq, d)) voice.onNxdnEnd(freq); }
            public void controlError() { tsbkBad++; }
            public void message(p25monitor.nxdn.NxdnMessage m, String text) {
                if (!m.control) return;
                if (nxdnSite != null) nxdnSite.onMessage(m);
                onDmrControl(freq, d, text);
            }
        });
        d.anchor = () -> tunerAnchor(t, d, freq);
        return d;
    }

    /** A channel decoder whose P25 framer is idle and whose samples feed the Yaesu System Fusion receiver. */
    ChannelDecoder ysfDecoder(Tuner t, long f) {
        ChannelDecoder d = new ChannelDecoder(t.decoderRate(), t.decoderCenter(f), f, new P25Framer.Listener() {}, 0);
        final long freq = f;
        d.ysf = new p25monitor.ysf.YsfDecoder(new p25monitor.ysf.YsfDecoder.Listener() {
            public void call(p25monitor.ysf.YsfDecoder.Call c) { d.lastFrameAt = System.currentTimeMillis(); voice.onYsfCall(freq, c); }
            public void voice(byte[][] frames, boolean imbe) { d.lastFrameAt = System.currentTimeMillis(); voice.onYsfVoice(freq, frames, imbe); }
            public void end() { voice.onYsfEnd(freq); }
            public void message(String text) { log(text + " on " + mhz(freq) + " MHz"); }
        });
        // Mixed-mode (AMS) repeaters also repeat analog FM users, often heard through WIRES-X: play those as analog
        // calls. The gate keeps the FM receiver quiet while the Fusion decoder is in sync.
        final p25monitor.ysf.YsfDecoder y = d.ysf;
        d.analog = new p25monitor.analog.FmReceiver(0, new p25monitor.analog.AmsGate(y::msSinceGoodFrame, analogListener(d, freq)));
        d.analog.setSquelch(sys == null ? p25monitor.analog.FmReceiver.SQUELCH_DEFAULT : sys.squelch);
        d.anchor = () -> tunerAnchor(t, d, freq);
        return d;
    }

    /** A Type-C voice channel assignment: open (or keep) an NXDN decoder on the voice channel and start the call there. */
    void onNxdnAssignment(long cc, p25monitor.nxdn.NxdnMessage m) {
        long now = System.currentTimeMillis();
        long hz = nxdnSite == null ? 0 : nxdnSite.downlink(m);
        if (hz <= 0) {
            nxdnWarn("ch" + m.channel(), now, "NXDN assignment TG " + m.destination() + " on channel " + m.channel() + ": frequency unknown"
                    + (nxdnSite != null && nxdnSite.dfaKnown() ? "" : " (the site uses channel numbers; add \"nxdnChannels=" + m.channel() + "=<MHz>\" to the system file)"));
            return;
        }
        synchronized (this) {
            Long before = nxdnLogged.put("use" + hz + "/" + m.destination(), now);
            if (before == null || now - before > 3000) usage.merge(hz, 1.0, Double::sum);   // the site repeats an assignment all through its call
            // a listed control channel has a decoder already; a second one would play the same voice twice
            for (ChannelDecoder d : ccDecoders) if (d.freqHz == hz) { voice.onNxdnAssigned(hz, m, now); return; }
            ChannelDecoder d = nxdnVoice.get(hz);
            boolean fed = false;   // one that failed was taken off its tuner
            if (d != null) for (Tuner t : tuners) if (t.decoders.contains(d)) fed = true;
            if (!fed) {
                Tuner t = nxdnTuner(hz, m, now);
                if (t == null) return;
                d = nxdnDecoder(t, hz);
                nxdnVoice.put(hz, d);
                t.decoders.add(d);
            }
            d.lastFrameAt = Math.max(d.lastFrameAt, now);
            voice.onNxdnAssigned(hz, m, now);
        }
    }

    /**
     * The receiver for an assigned channel: the control receiver, another one already covering it, or a free roaming
     * one, which is moved there. Null when there is none, or the talkgroup is not listened to and one would have to move.
     */
    private Tuner nxdnTuner(long hz, p25monitor.nxdn.NxdnMessage m, long now) {
        if (ccTuner != null && ccTuner.covers(hz)) return ccTuner;
        Tuner t = calls.covering(hz);
        if (t != null) return t;
        ActiveCall c = new ActiveCall();
        c.freq = hz; c.tg = m.destination(); c.src = m.source(); c.start = now;
        c.t = m.group() ? tg(c.tg) : null;
        if (m.group() && CallManager.blockedBySettings(calls.skipReason(c))) return null;
        Tuner r = null;   // one that is not watching other channels first, then the one longest where it is
        for (Tuner x : tuners) if (nxdnFree(x) && (r == null || (nxdnWatching(x) != nxdnWatching(r) ? nxdnWatching(r) : x.lastRetuneAt < r.lastRetuneAt))) r = x;
        if (r != null) {
            long centre = calls.planRoamer(r, c);
            if (centre > 0 && calls.retuneRoamer(r, centre, "NXDN TG " + c.tg + " on " + mhz(hz)) && r.covers(hz)) return r;
        }
        if (nxdnWarn("far" + hz + "/" + c.tg, now, "NXDN TG " + c.tg + " on " + mhz(hz) + " MHz is outside the control receiver's bandwidth and "
                + (tuners.size() > 1 ? "no other receiver is free" : "there is no second receiver") + " - not followed"))
            calls.countMissed("out of tuner range", c);
        return null;
    }

    /** A roaming tuner with no NXDN call on it, nor the pause between two transmissions of a conversation. */
    private boolean nxdnFree(Tuner x) {
        if (x.role != Tuner.Role.ROAMING || calls.callsOn(x) > 0) return false;
        for (ChannelDecoder d : nxdnVoice.values()) if (d.nxdn.synced() && x.decoders.contains(d)) return false;
        return true;
    }
    private boolean nxdnWatching(Tuner x) { for (ChannelDecoder d : nxdnWatch) if (x.decoders.contains(d)) return true; return false; }

    /** A listed control channel outside the control tuner's window that a roaming tuner listens to meanwhile. */
    boolean nxdnWatched(long f) { ChannelDecoder d = nxdnVoice.get(f); return d != null && nxdnWatch.contains(d); }

    /**
     * NXDN trunking: any listed channel may be the control channel, now or later, and one dongle often cannot cover them
     * all. Roaming tuners without a call listen to the rest. When the control channel turns up on one of those, the control
     * tuner moves to it, which leaves the other free for calls again.
     */
    void nxdnWatchRest(long now) {
        if (sys == null || !sys.nxdnTrunk() || conventional || ccTuner == null || ccFreqs.isEmpty() || mode == Mode.FILE) return;
        synchronized (this) {
            for (ChannelDecoder w : nxdnWatch) {
                boolean twice = false;
                for (ChannelDecoder d : ccDecoders) if (d.freqHz == w.freqHz) twice = true;
                boolean call = false;
                for (ActiveCall c : callMap.values()) if (!c.ended && c.freq == w.freqHz) call = true;
                if (twice && !call) nxdnUnwatch(w);
                else if (!twice && now - w.lastTsbkAt < 1500 && now - w.firstTsbkAt > 500 && calls.callsOn(ccTuner) == 0) {
                    if (now - nxdnDeaf.getOrDefault(w.freqHz, -NXDN_DEAF_MS) < NXDN_DEAF_MS) continue;
                    boolean here = false;
                    for (ChannelDecoder d : ccDecoders) if (d.nxdn != null && d.nxdn.synced()) here = true;
                    if (here) continue;
                    Map<Long, Double> others = new HashMap<>();
                    for (long f : ccFreqs) if (f != w.freqHz) others.put(f, 1.0);
                    long c = TunerPlanner.plan(List.of(w.freqHz), others, x -> false, ccTuner.halfSpan(), ccTuner.dcGuard, 0);
                    if (c <= 0) continue;
                    lastHuntAt = now;
                    nxdnHandover = w.freqHz; nxdnHandoverAt = now;
                    cc.retuneTo(c, "control channel found on " + mhz(w.freqHz) + " MHz by another receiver");
                    return;
                }
            }
            List<Long> rest = new ArrayList<>();
            for (long f : ccFreqs) { boolean has = nxdnVoice.containsKey(f); for (ChannelDecoder d : ccDecoders) if (d.freqHz == f) has = true; if (!has) rest.add(f); }
            for (Tuner t : tuners) {
                if (rest.isEmpty()) return;
                if (!nxdnFree(t) || nxdnWatching(t) || now - t.lastRetuneAt < 5000) continue;
                boolean covers = false;
                for (long f : rest) if (t.center > 0 && t.covers(f)) covers = true;
                if (!covers) {
                    Map<Long, Double> w = new HashMap<>();
                    for (long f : rest) w.put(f, 1.0);
                    long c = TunerPlanner.plan(rest.subList(0, 1), w, x -> false, t.halfSpan(), t.dcGuard, 0);
                    if (c <= 0 || !calls.retuneRoamer(t, c, "the listed channels the control receiver does not cover")) continue;
                }
                for (Long f : new ArrayList<>(rest)) {
                    if (!t.covers(f)) continue;
                    ChannelDecoder d = nxdnDecoder(t, f);
                    nxdnWatch.add(d);
                    nxdnVoice.put(f, d);
                    t.decoders.add(d);
                    rest.remove(f);
                }
            }
        }
    }
    /** How long a control channel the control tuner could not hear is left to the receiver that can. */
    static final long NXDN_DEAF_MS = 600_000;

    /** No control data: was the control tuner just moved to a channel another receiver heard, and has heard nothing there? */
    boolean nxdnHandoverFailed(long now) {
        long f = nxdnHandover;
        nxdnHandover = 0;
        if (f == 0 || now - nxdnHandoverAt > 30_000) return false;
        for (ChannelDecoder d : ccDecoders) if (d.freqHz == f && d.lastTsbkAt > 0) return false;
        nxdnDeaf.put(f, now);
        log("The control tuner does not hear " + mhz(f) + " MHz, where another receiver found the control channel: it is left to that receiver. Check the control tuner's antenna and gain.");
        return true;
    }

    /** No control data: the decoders that hear nothing start again from the listed frequencies. */
    void nxdnSearchAgain(long now) {
        for (ChannelDecoder d : ccDecoders) if (!d.locked(now)) d.searchAgain();
        for (ChannelDecoder d : nxdnWatch) if (!d.locked(now)) d.searchAgain();
    }

    private void nxdnUnwatch(ChannelDecoder d) {
        nxdnWatch.remove(d);
        nxdnVoice.remove(d.freqHz, d);
        for (Tuner t : tuners) t.decoders.remove(d);
    }

    /** A tuner has moved: its NXDN voice-channel decoders are set up for the old centre. */
    void nxdnDrop(Tuner t) {
        for (var en : nxdnVoice.entrySet()) if (t.decoders.remove(en.getValue())) { nxdnVoice.remove(en.getKey(), en.getValue()); nxdnWatch.remove(en.getValue()); }
    }

    /** NXDN trunking: a call that can be heard is on the control tuner, so moving it would cut the call off. */
    boolean nxdnTalking(long now) {
        if (sys == null || !sys.nxdnTrunk()) return false;
        for (var en : callMap.entrySet()) {
            ActiveCall c = en.getValue();
            if (en.getKey().startsWith("N") && c.tuner == ccTuner && !c.ended && !c.encrypted && c.voiceFrames > 0 && now - c.lastVoice < 1200) return true;
        }
        return false;
    }

    /** Another decoder, opened for an assignment on this frequency, is the one its calls come from. */
    private boolean nxdnElsewhere(long f, ChannelDecoder self) {
        ChannelDecoder v = nxdnVoice.get(f);
        return v != null && v != self && v.nxdn.synced();
    }

    /** Logs a repeating warning at most every 30 s; true when it did. */
    boolean nxdnWarn(String key, long now, String text) {
        Long at = nxdnLogged.get(key);
        if (at != null && now - at < 30_000) return false;
        nxdnLogged.put(key, now);
        log(text);
        return true;
    }

    /** Closes NXDN voice-channel decoders 4 s after their last frame or assignment. */
    void nxdnHousekeeping(long now) {
        for (var en : nxdnVoice.entrySet()) {
            ChannelDecoder d = en.getValue();
            boolean fed = false;   // one that failed was taken off its tuner
            for (Tuner t : tuners) if (t.decoders.contains(d)) fed = true;
            if (nxdnWatch.contains(d) ? fed : now - d.lastFrameAt < 4000) continue;
            nxdnWatch.remove(d);
            nxdnVoice.remove(en.getKey());
            for (Tuner t : tuners) t.decoders.remove(d);
            if (ccTuner != null) ccTuner.decoders.remove(d);
            voice.onNxdnEnd(en.getKey());
        }
        nxdnWatchRest(now);
    }

    /** A CRC-good DMR control block counts like a P25 TSBK: the LIVE panel and the lock status follow it. */
    void onDmrControl(long f, ChannelDecoder d, String text) {
        long now = System.currentTimeMillis();
        synchronized (this) {
            lastTsbkAt = now; ccFreqHz = f; msgTotal++; pendingMsgs++;
            msgs.add(new Msg(now, f / 1e6, text)); while (msgs.size() > 3000) msgs.pollFirst();
            lastMsg = text;
        }
        if (now - d.lastTsbkAt > 1500) d.firstTsbkAt = now;
        d.lastTsbkAt = now; d.lastFrameAt = now;
    }

    Tuner tunerFor(long f) {
        ChannelDecoder nx = nxdnVoice.get(f);
        if (nx != null) for (Tuner t : tuners) if (t.decoders.contains(nx)) return t;
        for (ChannelDecoder d : ccDecoders) if (d.freqHz == f) return ccTuner;
        for (Tuner t : tuners) for (ChannelDecoder d : t.decoders) if (d.freqHz == f && parkedDecoders.contains(d)) return t;
        return ccTuner;
    }

    static String mhzList(List<Long> fs) {
        StringJoiner j = new StringJoiner(", ");
        for (long f : fs) j.add(mhz(f));
        return j + " MHz";
    }

    /** Listening, or stepping to the next group when this receiver has more channels than it can hear at once. */
    void conventionalHousekeeping(long now) {
        int dec = 0;
        synchronized (this) {
            for (ActiveCall c : callMap.values()) if (!c.ended && c.conventional && now - c.lastVoice < 1500) dec++;
            if (scanTuner != null && scanGroups.size() > 1 && (mode == Mode.RTL || huntable)
                    && speaker.holdFreq == 0 && !scanBusy(now) && now - lastScanAt >= scanDwellMs()) {
                lastScanAt = now;
                int next = nextScanGroup();
                if (next != scanIndex) {
                    scanIndex = next;
                    List<Long> g = scanGroups.get(scanIndex);
                    for (ActiveCall c : new ArrayList<>(callMap.values())) if (c.tuner == scanTuner && !c.ended) calls.endCall(c, "changing channel");
                    tunePark(scanTuner, ConventionalPlan.center(g, scanTuner.halfSpan(), scanTuner.dcGuard), "next channels (" + mhzList(g) + ")");
                }
            }
        }
        if (mode == Mode.FILE && ccSource != null && !ccSource.running()) {
            if (!"FILE FINISHED".equals(state)) log("End of I/Q file.");
            state = "FILE FINISHED";
            return;
        }
        ActiveCall cur = speaker.speaker;
        if (cur != null) state = (cur.encrypted ? "ENCRYPTED " : "VOICE ") + "TG " + cur.tg + (dec > 1 ? "  +" + (dec - 1) : "");
        else if (dec > 0) state = dec + " CALL" + (dec == 1 ? "" : "S");
        else state = speaker.holdFreq > 0 ? "HOLD " + mhz(speaker.holdFreq) : scanGroups.size() > 1 ? "SCANNING CHANNELS" : "LISTENING";
    }

    /** The next scan group with a channel that is not locked out (the current one if every other group is locked out). */
    int nextScanGroup() {
        int n = scanGroups.size(), i = scanIndex;
        for (int k = 0; k < n; k++) {
            i = (i + 1) % n;
            for (long f : scanGroups.get(i)) if (!lockedOut(f)) return i;
        }
        return scanIndex;
    }

    /** Analog: a carrier whose CTCSS tone is still being checked holds the scan this long at most. */
    static final long TONE_CHECK_MS = 1500;

    /**
     * How long a scanning receiver stays on each group of channels: the system's setting on analog (Systems page,
     * default 1.5 s: the squelch opens in about 60 ms), 5 s on digital conventional systems, which need longer to sync.
     */
    long scanDwellMs() {
        Long o = Long.getLong("trunkdeck.convScanMs");
        if (o != null) return o;
        RadioSystem s = sys;
        return s != null && s.analog() ? Math.round(RadioSystem.clampDwell(s.scanDwell) * 1000) : 5_000L;
    }

    boolean scanBusy(long now) {
        if (scanTuner == null) return false;
        if (calls.callsOn(scanTuner) > 0) return true;
        if (analogDelay(now)) return true;
        for (ChannelDecoder d : decodersOn(scanTuner)) {
            if (now - d.lastFrameAt < 1200 && !lockedOut(d.freqHz)) return true;   // a locked-out channel does not hold the scan
            p25monitor.analog.FmReceiver fm = d.analog;
            long cs = fm == null ? 0 : fm.carrierSince;
            if (cs > 0 && now - cs < TONE_CHECK_MS && !lockedOut(d.freqHz)) return true;   // a carrier, tone not checked yet
        }
        return false;
    }

    /**
     * Analog scan delay (Systems page, per system): after a transmission on the channels now being scanned ends, stay
     * on them for that many seconds so a reply is not missed. Read live, so a change applies without a restart.
     */
    boolean analogDelay(long now) {
        RadioSystem s = sys;
        long hz = lastAnalogHeard;
        if (s == null || !s.analog() || hz <= 0 || s.scanDelay <= 0) return false;
        if (now - lastAnalogAt >= s.scanDelay * 1000L) return false;
        List<List<Long>> g = scanGroups;
        int i = scanIndex;
        return g.isEmpty() || (i >= 0 && i < g.size() && g.get(i).contains(hz));
    }

    /** Parked or voice decoder currently on this frequency, or null. The last match wins. */
    ChannelDecoder decoderFor(long hz) {
        ChannelDecoder found = null;
        for (ChannelDecoder d : ccDecoders) if (d.freqHz == hz) found = d;
        for (Tuner t : tuners) for (ChannelDecoder d : t.decoders) if (d.freqHz == hz) found = d;
        return found;
    }

    List<ChannelDecoder> decodersOn(Tuner t) {
        List<ChannelDecoder> l = new ArrayList<>();
        if (t == null) return l;
        if (t == ccTuner) l.addAll(ccDecoders);
        for (ChannelDecoder d : t.decoders) if (parkedDecoders.contains(d)) l.add(d);
        return l;
    }

    /** The channel the signal meter is showing, and its level. */
    static final class Reading { long hz; double db = Double.NaN; }

    Reading channelReading() {
        List<ChannelDecoder> ds = new ArrayList<>();
        ds.addAll(Arrays.asList(ccDecoders.toArray(new ChannelDecoder[0])));
        for (Tuner t : tuners) for (ChannelDecoder d : t.decoders.toArray(new ChannelDecoder[0])) if (parkedDecoders.contains(d) && !ds.contains(d)) ds.add(d);
        Reading r = new Reading();
        if (ds.isEmpty()) return r;
        long[] hz = new long[ds.size()];
        double[] db = new double[ds.size()];
        boolean[] lk = new boolean[ds.size()];
        long now = System.currentTimeMillis();
        for (int i = 0; i < ds.size(); i++) { hz[i] = ds.get(i).freqHz; db[i] = ds.get(i).signalDb; lk[i] = ds.get(i).locked(now); }
        ActiveCall cur = speaker.speaker;
        int i = SignalMeter.pickIndex(cur != null ? cur.freq : 0, hz, db, lk);
        if (i >= 0) { r.hz = hz[i]; r.db = db[i]; }
        else if (cur != null && cur.freq > 0) r.hz = cur.freq;
        return r;
    }

    /** Frequency (and channel name) for the scanner display while a conventional system is running. */
    public String conventionalCaption() {
        if (sys == null) return "";
        String live = sys.channelCaption(channelReading().hz);
        return live == null || live.isBlank() ? sys.idleCaption() : live;
    }

    // ------------------------------------------------------------------ live settings (1.4.4)
    /**
     * The talkgroup settings the engine works with, replaced as a whole whenever the user edits one, so the decoder
     * threads never see a half-edited list. An exact ID wins. On DMR, a miss uses the narrowest range that contains it.
     */
    static final class TgSnap {
        final Map<Integer, Talkgroup> exact;
        final List<Talkgroup> ranges;
        TgSnap(Map<Integer, Talkgroup> exact, List<Talkgroup> ranges) { this.exact = exact; this.ranges = ranges; }
        static final TgSnap EMPTY = new TgSnap(Map.of(), List.of());
    }
    volatile TgSnap tgSnap = TgSnap.EMPTY;

    /** The engine's copy of this ID: the exact row, else the narrowest DMR range that covers it, else null. */
    Talkgroup tg(int id) {
        TgSnap s = tgSnap;
        Talkgroup hit = s.exact.get(id);
        if (hit != null) return hit;
        RadioSystem rs = sys;
        if (rs == null || !rs.dmr()) return null;
        return Talkgroup.narrowestRange(s.ranges, id);
    }

    /** The talkgroup settings the running engine uses (a copy; tests and diagnostics). */
    public Talkgroup engineTalkgroup(int id) { Talkgroup t = tg(id); return t == null ? null : t.copy(); }

    /**
     * A talkgroup was edited (mute, favorite, record, priority, streams, name, range ...): takes effect at once,
     * without a restart. Call on the thread that owns the list (the UI); the engine keeps its own copies.
     */
    public void updateTalkgroups(Collection<Talkgroup> list) {
        Map<Integer, Talkgroup> m = new HashMap<>();
        List<Talkgroup> ranges = new ArrayList<>();
        for (Talkgroup t : list) {
            Talkgroup c = t.copy();
            if (m.putIfAbsent(c.decimal, c) == null && c.isRange()) ranges.add(c);   // first match, as RadioSystem.exact
        }
        TgSnap snap = new TgSnap(Collections.unmodifiableMap(m), List.copyOf(ranges));
        tgSnap = snap;   // new calls see the edit at once
        // calls in progress: re-checked under the engine lock on the engine's own thread, so the UI never waits for it
        liveExec().execute(() -> { synchronized (this) { if (running && tgSnap == snap) calls.talkgroupsChanged(); } });
    }

    private final ThreadPoolExecutor live = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
            r -> { Thread t = new Thread(r, "tg-live"); t.setDaemon(true); return t; });
    { live.allowCoreThreadTimeOut(true); }
    private ExecutorService liveExec() { return live; }

    /** Tests: waits until the last talkgroup edit has reached the calls in progress. */
    public void awaitLive() throws Exception { liveExec().submit(() -> {}).get(5, TimeUnit.SECONDS); }

    /**
     * Streams page edits while running (1.4.4): only streams whose own settings changed are (re)started; every other
     * feed keeps its connection and listeners. Returns what changed.
     */
    public synchronized List<String> reconfigureStreams() {
        if (!running) return List.of();
        boolean feedMix = Boolean.parseBoolean(app.settings.getProperty("native.feedMix", "false"));
        long feedDelay;
        try { feedDelay = 1000L * Math.max(5, Math.min(600, Integer.parseInt(app.settings.getProperty("native.feedMaxDelay", "30")))); } catch (Exception e) { feedDelay = 30_000; }
        CallMixer.Mode mode = feedMix ? CallMixer.Mode.MIX : CallMixer.Mode.QUEUE;
        List<String> out;
        if (streaming == null) { streaming = new Streaming(app.streams, this::log, mode, feedDelay); out = streaming.any() ? List.of("started") : List.of(); }
        else out = streaming.reconfigure(app.streams, mode, feedDelay);
        streaming.unitTags(id -> { RadioSystem rs = sys; return rs == null ? "" : rs.radios.alias(id); });
        streaming.rdioUnitTags(id -> { RadioSystem rs = sys; return rs == null ? "" : rs.radios.alias(id); });
        streaming.rdioSystemLabel(() -> { RadioSystem rs = sys; return rs == null ? "" : rs.name; });
        streaming.feedRadioNames(id -> { RadioSystem rs = sys; return rs == null ? "" : rs.radios.alias(id); });
        if (streaming.any()) streaming.start();
        for (String l : out) log("Streaming: " + l);
        return out;
    }

    /** Stops monitoring and disconnects every stream (STOP button, exit). */
    public synchronized void stop() { stop(false); }

    /** The streams kept running by the last {@link #stop(boolean) stop(true)} (reused by the next start). */
    boolean keptStreams;

    /**
     * Stops monitoring. keepStreams (restart for Apply / switching systems): feeds stay connected to their servers and
     * send silence until the engine runs again, uploads in progress complete; the next {@link #start} only applies what
     * changed (1.4.4). Otherwise every stream is stopped.
     */
    public synchronized void stop(boolean keepStreams) {
        if (!running && ccSource == null) {
            if (!keepStreams && streaming != null) { streaming.stop(); streaming = null; keptStreams = false; }
            return;
        }
        running = false;
        if (house != null) house.shutdownNow();
        for (ActiveCall a : new ArrayList<>(callMap.values())) calls.endCall(a, "engine stopped");
        for (Tuner t : tuners) t.src.stop();
        recordFixedChannels();   // no longer running: closes the files
        for (RtlSdr d : dongles) d.stop();
        dongles.clear();
        for (AirspyR2 a : airspys) a.stop();
        airspys.clear();
        for (SoapySdr d : soapys) d.stop();
        soapys.clear();
        clearOpenTuners();
        if (widePool != null) { widePool.shutdownNow(); widePool = null; }
        tuners.clear();
        ccTuner = null; ccSource = null; ccDecoders.clear(); parkedDecoders.clear(); scanTuner = null; scanGroups = List.of(); tdma.clear();
        speaker.stop();
        if (streaming != null) {
            if (keepStreams) keptStreams = true;
            else { streaming.stop(); streaming = null; keptStreams = false; }
        }
        audio.close();
        state = "STOPPED";
        log("Engine stopped");
        p25monitor.DiagLog.event("sdr", "engine stopped");
    }

    /** Keys another open window has actually opened. This window's own list is left out. */
    private Map<String, String> tunersHeldElsewhere() {
        try {
            if (app == null || app.profile == null) return new LinkedHashMap<>();
            return Profiles.tunersOpenElsewhere(Profiles.libraryOf(app.profile), app.profile);
        } catch (RuntimeException ex) {
            return new LinkedHashMap<>();
        }
    }

    /** True when another window has this receiver open. The note is logged and kept for the caller. */
    private boolean skipHeld(String key, String label, Map<String, String> held, List<String> notes) {
        if (key == null || key.isBlank() || held == null || !held.containsKey(key)) return false;
        String who = held.get(key);
        String line = (label == null || label.isBlank() ? key : label.trim()) + " is in use by " + (who == null || who.isBlank() ? "another window" : who) + ".";
        notes.add(line);
        log("Not opened: " + line);
        return true;
    }

    /** Remember the receivers this window opened so other windows can hide them. */
    private void publishOpenTuners() {
        if (app == null || app.profile == null) return;
        List<String> keys = new ArrayList<>();
        for (RtlSdr d : dongles) {
            RtlSdr.Info i = d.info();
            if (i == null) continue;
            String line = Profiles.rtlClaimLine(i.key(), i.index);
            if (!line.isEmpty()) keys.add(line);
        }
        for (AirspyR2 a : airspys) {
            AirspyR2.Info i = a.info();
            if (i != null && i.key() != null && !i.key().isBlank()) keys.add(i.key());
        }
        for (SoapySdr s : soapys) {
            SoapySdr.Info i = s.info();
            if (i != null && i.key() != null && !i.key().isBlank()) keys.add(i.key());
        }
        Profiles.setOpenTuners(app.profile, keys);
    }

    private void clearOpenTuners() {
        if (app == null || app.profile == null) return;
        Profiles.setOpenTuners(app.profile, List.of());
    }

    static int parseNac(String s) {
        if (s == null || s.isBlank()) return -1;
        try { return Integer.parseInt(s.trim().replaceFirst("(?i)^0x", ""), 16) & 0xfff; } catch (Exception e) { return -1; }
    }

    static String mhz(long hz) { return String.format(Locale.ROOT, "%.5f", hz / 1e6); }

    ChannelDecoder.Modulation modulation() { return ChannelDecoder.Modulation.parse(sys == null ? null : sys.nativeModulation); }

    boolean preferLsm() {
        long now = System.currentTimeMillis();
        for (ChannelDecoder d : ccDecoders) if (d.locked(now) && d.decided()) return d.lsmActive();
        return lsmPreferred;
    }

    /** Frequency offset of tuner t at f: from a locked decoder on it, else what earlier calls measured (NaN if unknown). */
    /**
     * DMR trunking (untested on air): a DMR call is heard only where a decoder listens, and the control tuner decodes
     * the listed repeaters (control and numbered channels) inside its window. When a repeater outside it is wanted - one an XPT channel grant or a call
     * names, else the XPT free repeater / Capacity Plus rest channel, where the next call starts - a roaming tuner with
     * no call on it moves over it and decodes every listed repeater in its window.
     */
    void dmrWatch(long now) {
        if (sys == null || !sys.dmrTrunk()) return;
        dmrWanted.entrySet().removeIf(en -> en.getValue() <= now);
        List<Long> want = new ArrayList<>(dmrWanted.keySet());
        synchronized (this) {
            for (var en : callMap.entrySet()) {
                ActiveCall c = en.getValue();
                if (en.getKey().startsWith("D") && !c.ended && c.freq > 0 && now - c.lastSeen < 3000 && !want.contains(c.freq)) want.add(c.freq);
            }
        }
        long rest = dmrRestHz;
        if (rest > 0 && now - dmrRestAt < 15_000 && !want.contains(rest)) want.add(rest);
        long target = 0;
        for (long f : want) if (!dmrDecoded(f)) { target = f; break; }
        if (target == 0) return;
        Tuner r = null;
        for (Tuner t : tuners) if (t.role == Tuner.Role.ROAMING && calls.callsOn(t) == 0 && now - t.lastRetuneAt > 1000 && (r == null || t.lastRetuneAt < r.lastRetuneAt)) r = t;
        if (r == null) {
            boolean roaming = false;
            for (Tuner t : tuners) if (t.role == Tuner.Role.ROAMING) roaming = true;
            if (!roaming && dmrFarWarned.add(target)) log("DMR: calls on " + mhz(target) + " MHz can't be heard: no receiver is listening there. The control receiver covers "
                    + (ccTuner == null ? "-" : ccTuner.window()) + (ccTuner != null && ccTuner.covers(target) ? "; add the channel to the list on the Systems page as <number>=" + mhz(target) + "." : "; a second receiver would follow them."));
            return;
        }
        final Tuner roamer = r;
        List<Long> listed = new ArrayList<>();
        for (double mhz : sys.frequencies()) listed.add(Math.round(mhz * 1e6));
        for (long f : dmrListed) if (!listed.contains(f)) listed.add(f);
        Map<Long, Double> weight = new HashMap<>();
        for (long f : listed) weight.put(f, 1.0);
        long centre = TunerPlanner.plan(List.of(target), weight, f -> calls.coveredElsewhere(roamer, f), r.halfSpan(), r.dcGuard, r.center);
        if (centre <= 0 || !calls.retuneRoamer(r, centre, "DMR repeater " + mhz(target) + " MHz")) return;
        List<Long> park = new ArrayList<>();
        for (long f : listed) if (r.covers(f) && !dmrDecodedElsewhere(r, f)) park.add(f);
        if (!park.contains(target) && r.covers(target)) park.add(target);
        installParked(r, park);
    }

    /** A decoder on any tuner listens to {@code f}. */
    boolean dmrDecoded(long f) { return dmrDecodedElsewhere(null, f); }

    boolean dmrDecodedElsewhere(Tuner self, long f) {
        for (ChannelDecoder d : ccDecoders) if (d.freqHz == f && d.dmr != null && self != ccTuner) return true;
        for (Tuner t : tuners) if (t != self) for (ChannelDecoder d : t.decoders) if (d.freqHz == f && d.dmr != null) return true;
        return false;
    }

    double tunerAnchor(Tuner t, ChannelDecoder self, long f) {
        long now = System.currentTimeMillis();
        if (t == ccTuner) for (ChannelDecoder o : ccDecoders) if (o.locked(now) && o.freqHz > 0) return o.frequencyError() * f / o.freqHz;
        for (ChannelDecoder o : t.decoders) if (o != self && o.locked(now) && o.freqHz > 0 && o.syncs() > 3) return o.frequencyError() * f / o.freqHz;
        return Double.isNaN(t.ppmErr) ? Double.NaN : t.ppmErr * f / 1e6;
    }

    /** Fold no-sync resets and bit error rate, then one summary line at most every five minutes. */
    void sampleFrequencyLog(long now) {
        for (ChannelDecoder d : ccDecoders) frequencies.observe(d, now);
        for (Tuner t : tuners) for (ChannelDecoder d : t.decoders) frequencies.observe(d, now);
        for (ActiveCall c : callMap.values()) if (c.vd != null) frequencies.observe(c.vd, now);
        String line = frequencies.report(now);
        if (line == null) return;
        log(line);
        p25monitor.DiagLog.event("freq", line);
    }

    // ------------------------------------------------------------------ housekeeping
    void housekeeping() {
        watchTuners();
        try { replaceFaultedDecoders(); } catch (Throwable t) { log("replacing decoders: " + t); }
        try {
            long now = System.currentTimeMillis();
            int n; String last;
            synchronized (this) { n = pendingMsgs; pendingMsgs = 0; last = lastMsg; }
            if (n > 0) listener.messages(n, last);
            calls.housekeep(now);
            diag.sampleLevels(now);
            tdma.refreshScrambler();
            nxdnHousekeeping(now);
            watchSync(now);
            sampleFrequencyLog(now);
            noteTunerProblems();
            if (conventional) { conventionalHousekeeping(now); recordFixedChannels(); return; }
            try { dmrWatch(now); } catch (Throwable t) { log("DMR repeater watch: " + t); }
            synchronized (this) { cc.plan(now); }
            boolean anyLock = false;
            for (ChannelDecoder d : ccDecoders) if (d.locked(now)) anyLock = true;
            for (ChannelDecoder d : ccDecoders) if (d.locked(now) && (d.decided() || d.p2 != null && now - lastTsbkAt < 3000)) {
                String k = d.p2 != null ? "TDMA" : d.demod().name();
                if (!k.equals(ccDemodLogged)) {
                    ccDemodLogged = k; if (d.p2 == null) lsmPreferred = d.lsmActive();
                    log("Control channel " + mhz(d.freqHz) + ": " + (d.p2 != null ? "H-DQPSK (Phase 2 TDMA control channel, LCCH)" : d.demodSummary()));
                    if (d.lsmActive() && sys != null && "c4fm".equalsIgnoreCase(sys.nativeModulation))
                        log("This site decodes better as LSM/CQPSK (simulcast). Consider Systems > Demodulator: Auto or LSM.");
                }
                break;
            }
            if (mode == Mode.FILE && ccSource != null && !ccSource.running()) { if (!"FILE FINISHED".equals(state)) log("End of I/Q file. Decoded " + msgTotal + " control messages (" + tsbkBad + " failed CRC)."); state = "FILE FINISHED"; return; }
            ActiveCall cur = speaker.speaker;
            int dec = calls.decoding();
            if (cur != null) state = (cur.encrypted ? "ENCRYPTED " : cur.hang ? "HANG " : "VOICE ") + (cur.conventional ? "" : "TG ") + cur.tg + (dec > 1 ? "  +" + (dec - 1) : "");
            else if (dec > 0) state = dec + " CALL" + (dec == 1 ? "" : "S") + " RECORDING";
            else if (now - lastTsbkAt < 3000) state = "CONTROL CHANNEL LOCKED";
            else if (anyLock) state = "SYNC - NO CONTROL DATA";
            else state = "LOOKING FOR CONTROL CHANNEL";
            cc.noteRecovered();
            // no control data for 6 s: the site may have moved to its alternate control channel
            if ((mode == Mode.RTL || huntable) && now - Math.max(lastTsbkAt, Math.max(startedAt, lastHuntAt)) > 6000) cc.hunt(now);
            else if (mode == Mode.FILE && !ccTdma && msgTotal == 0 && now - Math.max(startedAt, lastHuntAt) > 6000) cc.fileTdma(now);
        } catch (Throwable t) { log("housekeeping: " + t); }
    }

    // ------------------------------------------------------------------ public API for the UI
    public void setSpeakerMode(SpeakerMode m, int tg) { setSpeakerMode(m, tg, true); }

    /**
     * @param save false for the Display only / home-network Hold button, which is temporary and must not be
     *             remembered the next time TrunkDeck opens
     */
    public void setSpeakerMode(SpeakerMode m, int tg, boolean save) {
        speaker.setMode(m, tg);
        if (save) {
            app.settings.setProperty("native.speaker", m.name());
            app.settings.setProperty("native.holdTg", String.valueOf(tg));
        }
        log("Speaker: " + (m == SpeakerMode.PRIORITY ? "one call at a time by priority" : m == SpeakerMode.MIX ? "mix all calls"
                : m == SpeakerMode.QUEUE ? "queue - every call, one after another (max delay " + speaker.queueMaxDelay() / 1000 + " s)" : "hold TG " + tg));
    }
    public SpeakerMode speakerMode() { return speaker.mode; }

    /** Speaker queue limit in seconds (5-600, default 30). Saved as "native.speakerQueueMaxDelay". Applied live. */
    public int speakerQueueMaxDelay() {
        try { return (int) Math.max(5, Math.min(600, Long.parseLong(app.settings.getProperty("native.speakerQueueMaxDelay", "30").trim()))); } catch (Exception ex) { return 30; }
    }
    public void setSpeakerQueueMaxDelay(int s) {
        s = Math.max(5, Math.min(600, s));
        app.settings.setProperty("native.speakerQueueMaxDelay", String.valueOf(s));
        speaker.setQueueMaxDelay(s * 1000L);
    }
    /** Speaker QUEUE: {calls waiting, ms behind live, calls skipped by the limit}; null in the other modes. */
    public long[] speakerQueueStatus() { return speaker.queueStatus(); }

    // ------------------------------------------------------------------ speaker volume / mute (local speaker ONLY)
    /**
     * Speaker volume 0-100 % (Monitor page). Applied live, and only to the sound card: AudioOut scales its own copy of
     * each frame on its playback thread, after Broadcastify Calls, Feeds, OpenMHz and the recordings have taken the
     * decoded audio unchanged. Saved as "speaker.volume" (1.3.4 and earlier used the Recordings page "volume" setting).
     */
    public int speakerVolume() {
        String v = app.settings.getProperty("speaker.volume", app.settings.getProperty("volume", "80"));
        try { return Math.max(0, Math.min(100, Integer.parseInt(v.trim()))); } catch (Exception e) { return 80; }
    }
    public void setSpeakerVolume(int pct) {
        pct = Math.max(0, Math.min(100, pct));
        app.settings.setProperty("speaker.volume", String.valueOf(pct));
        audio.setVolume(pct / 100f);
    }
    /** Speaker mute (Monitor page, key M). Saved as "speaker.muted". Streams and recordings are not affected. */
    public boolean speakerMuted() { return Boolean.parseBoolean(app.settings.getProperty("speaker.muted", "false")); }
    public void setSpeakerMuted(boolean m) {
        app.settings.setProperty("speaker.muted", String.valueOf(m));
        audio.setMuted(m);
    }
    public int holdTg() { return speaker.holdTg; }

    // ------------------------------------------------------------------ analog Hold / Scan (Monitor page)
    /** The analog channel most recently heard (Hz): what Hold stays on when nothing is playing right now. */
    volatile long lastAnalogHeard;
    /** When analog audio was last heard (for the scan delay). */
    volatile long lastAnalogAt;
    /** True while an analog FM system is running. */
    public boolean analogRunning() { RadioSystem s = sys; return running && s != null && s.analog(); }
    /** True while an analog FM or P25 conventional system is running: the Monitor page shows Hold / Scan / Up / Down / Lockout only then. */
    public boolean holdRunning() { RadioSystem s = sys; return running && s != null && (s.analog() || s.conventional()); }
    /** The analog channel held (Hz), or 0 while scanning. */
    public long holdFreq() { return speaker.holdFreq; }
    public static String mhzText(long hz) { return mhz(hz); }
    /**
     * Hold: the speaker plays only the analog channel being heard (or the last one heard) and a scanning receiver stays
     * on the group with that channel. Channels the receivers already cover are still recorded. Returns why not, or null.
     */
    public String holdAnalog() {
        if (!holdRunning()) return "Hold works on analog and P25 conventional systems.";
        long f = 0;
        ActiveCall s = speaker.speaker;
        if (s != null && !s.ended && s.conventional && s.freq > 0) f = s.freq;
        if (f <= 0) f = lastAnalogHeard;
        if (f <= 0) return "Nothing heard yet to hold.";
        holdOn(f);
        return null;
    }

    /** The system's analog channels in the order they were typed (each frequency once). */
    List<Long> analogChannels() {
        List<Long> fs = new ArrayList<>();
        RadioSystem s = sys;
        if (s != null) for (RadioSystem.Channel c : s.channels) { long hz = Math.round(c.mhz * 1e6); if (hz > 0 && !fs.contains(hz)) fs.add(hz); }
        return fs;
    }

    /**
     * Down / Up (dir -1 / +1): hold the previous / next channel in the system's list, wrapping around. While scanning it
     * starts from the channel being heard (or the last one heard), else from the first / last channel.
     */
    public String stepAnalog(int dir) {
        if (!holdRunning()) return "Up / Down work on analog and P25 conventional systems.";
        List<Long> fs = analogChannels();
        if (fs.isEmpty()) return "This system has no channels.";
        List<Long> all = fs;
        fs = new ArrayList<>(fs);
        fs.removeIf(this::lockedOut);
        if (fs.isEmpty()) return "Every channel is locked out.";
        long cur = speaker.holdFreq;
        if (cur <= 0) { ActiveCall s = speaker.speaker; cur = s != null && !s.ended && s.conventional ? s.freq : lastAnalogHeard; }
        int n;
        int i = fs.indexOf(cur);
        if (i >= 0) n = Math.floorMod(i + (dir > 0 ? 1 : -1), fs.size());
        else {   // from a locked-out channel: the next one in the list that is not locked out
            int at = all.indexOf(cur);
            n = dir > 0 ? 0 : fs.size() - 1;
            if (at >= 0) for (int k = 1; k <= all.size(); k++) {
                long c = all.get(Math.floorMod(at + (dir > 0 ? k : -k), all.size()));
                if (fs.contains(c)) { n = fs.indexOf(c); break; }
            }
        }
        holdOn(fs.get(n));
        return null;
    }

    /** Whether this analog channel is locked out (Monitor page, Lockout). */
    boolean lockedOut(long hz) { RadioSystem s = sys; return s != null && s.lockout.contains(hz); }

    /** The running system (the one Lockout saves to). */
    public RadioSystem system() { return sys; }

    /** What Lockout would lock out: the channel playing, else the one held, else the last one heard (0 = nothing yet). */
    public long lockoutTarget() {
        if (!holdRunning()) return 0;
        ActiveCall s = speaker.speaker;
        if (s != null && !s.ended && s.conventional && s.freq > 0) return s.freq;
        if (speaker.holdFreq > 0) return speaker.holdFreq;
        return lastAnalogHeard;
    }

    /**
     * Lockout: this analog channel is skipped from now on - not played, recorded or logged, and scanning does not wait
     * on it - until it is unlocked. The caller saves the system so it stays locked out after a restart.
     */
    public void lockout(long hz) {
        RadioSystem s = sys;
        if (s == null || hz <= 0) return;
        s.lockout.add(hz);
        if (speaker.holdFreq == hz) scanAnalog();
        synchronized (this) {
            ActiveCall c = callMap.get("A" + hz);
            if (c != null && !c.ended) calls.endCall(c, "locked out");
        }
        synchronized (this) {
            ActiveCall c = callMap.get("C" + hz);
            if (c != null && !c.ended) calls.endCall(c, "locked out");
        }
        if (lastAnalogHeard == hz) { lastAnalogHeard = 0; lastAnalogAt = 0; }
        String name = channelName(hz);
        log("Lockout: " + (name.isEmpty() ? "" : name + " ") + mhz(hz) + " MHz - skipped until it is unlocked (Monitor page, Locked out)");
    }

    /** Unlock: the channel is scanned and played again. The caller saves the system. */
    public void unlock(long hz) {
        RadioSystem s = sys;
        if (s == null || !s.lockout.remove(hz)) return;
        String name = channelName(hz);
        log("Unlocked: " + (name.isEmpty() ? "" : name + " ") + mhz(hz) + " MHz");
    }

    /** The locked-out channels of the running analog system, in the system's order. */
    public List<Long> lockedOutChannels() {
        List<Long> l = new ArrayList<>();
        if (!holdRunning()) return l;
        for (long f : analogChannels()) if (lockedOut(f)) l.add(f);
        return l;
    }

    /** The channel's name from the system (or ""), for the Monitor page's hold label. */
    public String channelName(long hz) {
        RadioSystem s = sys;
        RadioSystem.Channel c = s == null ? null : s.channelAt(hz);
        return c == null || c.name == null ? "" : c.name.trim();
    }

    /** Hold this channel: speaker only on it, and a scanning receiver tuned to (and kept on) the group with it. */
    void holdOn(long f) {
        speaker.holdFrequency(f);
        synchronized (this) {
            int g = -1;
            for (int i = 0; i < scanGroups.size(); i++) if (scanGroups.get(i).contains(f)) g = i;
            if (scanTuner != null && g >= 0 && g != scanIndex) {
                scanIndex = g; lastScanAt = System.currentTimeMillis();
                for (ActiveCall c : new ArrayList<>(callMap.values())) if (c.tuner == scanTuner && !c.ended) calls.endCall(c, "changing channel");
                tunePark(scanTuner, ConventionalPlan.center(scanGroups.get(g), scanTuner.halfSpan(), scanTuner.dcGuard), "hold " + mhz(f) + " MHz");
            }
        }
        log("Hold: " + mhz(f) + " MHz - the speaker plays only this channel until Scan");
    }
    /** Scan: every channel again; a scanning receiver moves on after its usual wait. */
    public void scanAnalog() {
        if (speaker.holdFreq == 0) return;
        speaker.holdFrequency(0);
        lastScanAt = System.currentTimeMillis();
        log("Scan: back to all channels");
    }

    /** All current calls for the Monitor view: the one on the speaker first. */
    /** The call being heard from the speaker, also when it is already over on the air (Queue mode); null = none. */
    public CallView speakerCall() { return diag.speakerCall(); }
    /** The voice meter: {@link AudioOut#takeLevel}. */
    public float[] takeVoiceLevel() { return audio.takeLevel(); }
    public List<CallView> activeCalls() { return diag.activeCalls(); }

    /**
     * Display state from the audio side: 2 = audio of the call on the speaker is being heard (queued, jitter buffer or
     * still in the sound card's buffer), 1 = that call is in hang time, 0 = idle. Lit until its last frame has played.
     */
    public int displayState() { return speaker.displayState(); }

    /**
     * Control-channel signal level in dB of the control tuner's full scale, or NaN when that tuner is not reporting one.
     * Only the control-channel decoders on the control tuner are read (not a voice or roaming receiver). The number is
     * the channel power those decoders already measure from the samples; RTL-SDR, Airspy and SoapySDR all feed that path.
     */
    public double controlSignalDb() {
        if (conventional) return !running ? Double.NaN : channelReading().db;
        if (!running || ccTuner == null) return Double.NaN;
        ChannelDecoder[] ds = ccDecoders.toArray(new ChannelDecoder[0]);   // one snapshot; a rebuild must not leave a 0 dB hole
        if (ds.length == 0) return Double.NaN;
        long[] hz = new long[ds.length];
        double[] db = new double[ds.length];
        boolean[] lk = new boolean[ds.length];
        long now = System.currentTimeMillis();
        for (int i = 0; i < ds.length; i++) {
            hz[i] = ds[i].freqHz;
            db[i] = ds[i].signalDb;
            lk[i] = ds[i].locked(now);
        }
        return SignalMeter.pick(ccFreqHz, hz, db, lk);
    }

    /**
     * Colour of the control-channel meter: its level, the control receiver's clipping and the control channel's
     * frequency offset (see {@link SignalMeter#status}).
     */
    /** Control-channel bit-error rate below which clipping or an offset is not hurting the decode. */
    static final double CLEAN_BER = 0.02;

    public SignalMeter.Status controlSignalStatus() {
        double db = controlSignalDb();
        if (!SignalMeter.available(db)) return new SignalMeter.Status(SignalMeter.Health.NONE, "");
        Tuner t = ccTuner != null ? ccTuner : tuners.isEmpty() ? null : tuners.get(0);
        double clip = t == null ? 0 : t.src instanceof RtlSdr d ? d.clipFraction : t.src instanceof p25monitor.sdr.SoapySdr s ? s.clipFraction : 0;
        double off = Double.NaN;
        boolean clean = false;
        long now = System.currentTimeMillis();
        for (ChannelDecoder d : ccDecoders) if (d.locked(now) && d.syncs() > 3) {
            off = d.frequencyError();
            double ber = d.ber();
            // locked with few bit errors (P25 Phase 1 also needs control messages coming through); other kinds: locked is decoding
            clean = Double.isNaN(ber) || ber < CLEAN_BER && (conventional || now - lastTsbkAt < 3000);
            break;
        }
        return SignalMeter.status(db, clip, off, clean);
    }

    /** Talkgroup text for the status line. Analog FM, and P25 conventional with Show talkgroups off, use the channel name. */
    String followLabel(ActiveCall c) {
        if (c.ev != null && "Analog FM".equals(c.ev.protocol)) {
            String name = c.ev.to == null ? "" : c.ev.to.trim();
            return name.isEmpty() ? "" : name;
        }
        if (c.ev != null && c.ev.namedByChannel()) {
            String name = c.ev.to == null ? "" : c.ev.to.trim();
            return name.isEmpty() ? "" : name;
        }
        return (c.conventional ? "" : "TG ") + c.tg;
    }

    /** One line for the UI: what is being heard right now, plus how many other calls are recording. */
    public String nowFollowing() {
        ActiveCall c = speaker.speaker;
        int dec = calls.decoding(), others = dec - (c != null && c.vd != null ? 1 : 0);
        String more = others > 0 ? "   (+" + others + " more call" + (others == 1 ? "" : "s") + " decoding)" : "";
        if (c == null) return dec > 0 ? dec + " call" + (dec == 1 ? "" : "s") + " decoding" : "";
        String alias = c.alias().isEmpty() ? "" : " " + c.alias();
        String who = followLabel(c);
        long[] q = speaker.queueStatus();
        if (q != null) {   // QUEUE: the call being played may be behind live
            boolean late = q[1] >= 1500;
            return (late ? String.format(java.util.Locale.ROOT, "QUEUED +%d s  ", Math.round(q[1] / 1000.0)) : "NOW HEARING  ") + who + alias + "   " + mhz(c.freq) + " MHz"
                    + (c.src > 0 ? "   RADIO " + radioLabel(c.src) : "") + (q[0] > 0 ? "   (" + q[0] + " waiting)" : "");
        }
        return (c.hang ? "HANG  " : c.encrypted ? "ENCRYPTED  " : "NOW HEARING  ") + who + alias + "   " + mhz(c.freq) + " MHz" + (c.src > 0 ? "   RADIO " + radioLabel(c.src) : "") + more;
    }

    /** "EXAMPLE UNIT 7 (123456)" from the system's radio names, else the ID. */
    public String radioLabel(int src) { RadioSystem s = sys; return s == null || src <= 0 ? String.valueOf(src) : s.radioLabel(src); }

    /** Logs who is talking when a call's source radio is learned or changes (one line per transmission). */
    void logTalker(ActiveCall c) {
        if (c.src <= 0 || c.src == c.loggedSrc) return;
        c.loggedSrc = c.src;
        log(followLabel(c) + (c.alias().isEmpty() ? "" : " (" + c.alias() + ")") + ": radio " + radioLabel(c.src));
    }

    public String[][] voiceDiagnostics() { return diag.voiceDiagnostics(); }
    /** Session frequency hits (Hz, count). Does not take the engine lock. */
    public List<long[]> frequencyHitCounts() { return frequencies.hits(); }
    /** Session talkgroup hits. Does not take the engine lock. */
    public List<TalkgroupHit> talkgroupHitCounts() { return talkgroupHits.snapshot(); }
    public synchronized List<String[]> tunerRows() { return diag.tunerRows(); }
    public synchronized Map<String, int[]> suggestions() { return diag.suggestions(); }
    public synchronized List<String> dongleRows() { return diag.dongleRows(); }
    public synchronized String gainAdvice() { return diag.gainAdvice(); }
    public synchronized String ppmAdvice() { return diag.ppmAdvice(); }
    public int peakConcurrent() { return peakConcurrent; }
    public Map<String, Long> missedCounts() { return new TreeMap<>(missed); }
    public long retunes() { return retunes; }
    /** Let a simulated or file source hunt for the control channel like a real dongle (tests). */
    public void setHuntable(boolean on) { huntable = on; }
    /** Test hook: (feed name, talkgroups in each 100 ms feed block). Set after start(). */
    public void setFeedTap(java.util.function.BiConsumer<String, int[]> tap) { Streaming s = streaming; if (s != null) s.feedTap = tap; }
    /** Per tuner: {id, centre Hz, half span Hz, active calls, retunes}. */
    public synchronized List<long[]> tunerWindows() {
        List<long[]> r = new ArrayList<>();
        for (Tuner t : tuners) r.add(new long[]{t.id, t.center, (long) t.halfSpan(), calls.callsOn(t), t.retunes});
        return r;
    }

    public String hangReport() { return diag.hangReport(); }

    public String siteSummary() {
        if (conventional) {
            StringBuilder s = new StringBuilder("conventional");
            if (nac >= 0) s.append(String.format("   NAC %03X", nac));
            long hz = channelReading().hz;
            if (hz > 0) s.append("   ").append(mhz(hz)).append(" MHz");
            s.append("   ").append(ccFreqs.size()).append(" channel").append(ccFreqs.size() == 1 ? "" : "s");
            return s.toString();
        }
        StringBuilder s = new StringBuilder();
        if (nac >= 0) s.append(String.format("NAC %03X", nac));
        if (wacn >= 0) s.append(String.format("   WACN %05X", wacn));
        if (sysId >= 0) s.append(String.format("   SYSTEM %03X", sysId));
        if (rfss >= 0) s.append("   RFSS ").append(rfss).append("   SITE ").append(site);
        if (ccFreqHz > 0) s.append("   CC ").append(mhz(ccFreqHz));
        return s.length() == 0 ? "waiting for control channel data" : s.toString();
    }

    public List<String> bandPlan() {
        List<String> out = new ArrayList<>();
        RadioSystem s = sys;
        if (s != null && (s.nxdn() || s.dmr() || s.analog() || s.type2() || s.edacs() || s.fusion())) return out;   // P25 channel identifiers: left over from an earlier P25 system
        List<ChannelMap.Band> b = new ArrayList<>(map.bands());
        b.sort(Comparator.comparingInt(x -> x.id));
        for (ChannelMap.Band x : b) out.add(String.format(Locale.ROOT, "Band %2d: base %s MHz, spacing %.2f kHz, %s", x.id, mhz(x.baseHz), x.spacingHz / 1000.0,
                x.slots > 1 ? "TDMA (Phase 2) " + x.slots + " slots" : "FDMA (Phase 1)"));
        return out;
    }

    /** Health counters for the Simple view's status lights (read-only, 1.4.5). */
    public EngineHealth health() { return EngineHealth.of(this); }
    public List<String> streamStatus() { return streaming == null ? List.of() : streaming.status(); }

    /** Feed calibration: sends the test tone on the feed with this name; returns false if no such feed is running. */
    public boolean feedTestTone(String name) { Streaming s = streaming; return s != null && s.testTone(name) > 0; }

    /** Send test tag (1.5.1): a test now-playing title on the running feed with this name; null if no such feed is running. */
    public java.util.concurrent.CompletableFuture<String> feedTestTag(String name, String text) { Streaming s = streaming; return s == null ? null : s.testTag(name, text); }

    /** Recent Broadcastify Calls uploads of the stream with this name (newest first), or empty. */
    public List<String> streamRecent(String name) {
        Streaming s = streaming;
        if (s != null) for (BroadcastifyCalls c : s.broadcastifyCalls()) if (c.cfg.name.equals(name)) return c.recent();
        return List.of();
    }

    /** The running Broadcastify Calls uploaders (tests). */
    public List<BroadcastifyCalls> broadcastifyCalls() { Streaming s = streaming; return s == null ? List.of() : s.broadcastifyCalls(); }
}
