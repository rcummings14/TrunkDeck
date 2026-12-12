package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import p25monitor.p25.P25Framer;
import p25monitor.p25.P2Framer;
import java.nio.file.Files;
import java.util.List;

/**
 * Hits and bit error rate per frequency: the diagnostics section, the five-minute log line,
 * and the transmission hooks. No radio.
 */
public final class FrequencyLogTests {
    static int pass, fail;
    static void check(boolean ok, String what) {
        if (ok) pass++;
        else { fail++; System.out.println("  FAIL  " + what); }
    }

    public static void main(String[] a) {
        try { run(); engine(); }
        catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("FrequencyLogTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static ChannelDecoder c4fm(long hz) {
        return new ChannelDecoder(48000, hz, hz, new P25Framer.Listener() {}, 0, ChannelDecoder.Modulation.C4FM, false, -1);
    }

    static String cell(List<String[]> rows, String label) {
        for (String[] r : rows) if (r[0].equals(label)) return r[1];
        return null;
    }

    static boolean labeled(String[][] rows, String label) {
        for (String[] r : rows) if (label.equals(r[0])) return true;
        return false;
    }

    static String shown(String[][] rows, String label) {
        for (String[] r : rows) if (label.equals(r[0])) return r[1];
        return null;
    }

    static int freqLines(NativeEngine ne) {
        int n = 0;
        for (String s : ne.recentLog()) if (s.contains("Frequencies:")) n++;
        return n;
    }

    static int freqHits(NativeEngine ne, long hz) {
        for (long[] row : ne.frequencyHitCounts()) if (row[0] == hz) return (int) row[1];
        return -1;
    }

    static int hitOf(NativeEngine ne, int id) {
        for (NativeEngine.TalkgroupHit h : ne.talkgroupHitCounts()) if (h.id() == id) return h.hits();
        return 0;
    }

    static void run() {
        check(FrequencyLog.valueText(1, Double.NaN, 0).equals("1 hit, bit error rate -"), "one hit, unknown rate: " + FrequencyLog.valueText(1, Double.NaN, 0));
        check(FrequencyLog.valueText(2, 0.02, 0).equals("2 hits, bit error rate 2.0 %"), "two hits: " + FrequencyLog.valueText(2, 0.02, 0));
        String times = FrequencyLog.valueText(2, Double.NaN, 4);
        check(times.equals("2 hits, bit error rate -, no frame sync \u00d7 4"), "no-sync mark: " + times);
        check(times.indexOf('\u00d7') >= 0 && !times.contains(" x "), "the no-sync mark is a multiplication sign");

        FrequencyLog empty = new FrequencyLog();
        check(empty.section().isEmpty() && empty.report(1) == null, "an empty log has no section and no log line");
        empty.seed(null);
        empty.seed(List.of(0L, -1L));
        check(empty.section().isEmpty(), "zero and negative frequencies are not seeded");

        long quiet = 453_737_500L;
        FrequencyLog seeded = new FrequencyLog();
        seeded.seed(List.of(0L, -5L, quiet));
        seeded.seed(List.of(quiet));
        List<String[]> sec = seeded.section();
        check(sec.size() == 2 && "\u2014 Frequencies".equals(sec.get(0)[0]) && "hits and bit error rate this session".equals(sec.get(0)[1]),
                "a seeded channel opens the section: " + sec.get(0)[0]);
        check("0 hits, bit error rate -".equals(cell(sec, "453.73750 MHz")), "an unscanned channel stays at zero: " + cell(sec, "453.73750 MHz"));
        check(seeded.report(1_000) == null && seeded.report(1_000 + FrequencyLog.REPORT_MS) == null, "an all-zero table is not logged, and that does not start the five-minute timer");

        long hz = 460_300_000L;
        ChannelDecoder fresh = c4fm(hz);
        check(Double.isNaN(fresh.ber()), "a new C4FM decoder has no bit error rate yet");
        FrequencyLog nan = new FrequencyLog();
        nan.noteHit(hz, fresh, 1);
        check("1 hit, bit error rate -".equals(cell(nan.section(), "460.30000 MHz")), "NaN stays a dash: " + cell(nan.section(), "460.30000 MHz"));
        ChannelDecoder p2 = new ChannelDecoder(48000, hz, hz, new P2Framer.Listener() {}, 0);
        p2.active.ber = 0.04;
        check(Double.isNaN(p2.ber()), "Phase 2 does not report a Phase 1 bit error rate");
        nan.noteHit(hz, p2, 2);
        check("2 hits, bit error rate -".equals(cell(nan.section(), "460.30000 MHz")), "a Phase 2 hit does not invent a rate: " + cell(nan.section(), "460.30000 MHz"));

        FrequencyLog both = new FrequencyLog();
        ChannelDecoder d = c4fm(hz);
        d.active.ber = 0.010;
        long t = 100_000L;
        both.noteHit(hz, d, t);
        d.active.ber = 0.030;
        both.noteHit(hz, d, t + 400);
        String avg = cell(both.section(), "460.30000 MHz");
        check("2 hits, bit error rate 2.0 %".equals(avg), "two hits inside one second both count: " + avg);

        d.lastFrameAt = 0;
        d.syncResetTotal = 4;
        both.observe(d, t + 400);
        String attached = cell(both.section(), "460.30000 MHz");
        check("2 hits, bit error rate 2.0 %, no frame sync \u00d7 4".equals(attached), "an unlocked decoder adds no-sync and not another rate sample: " + attached);

        d.lastFrameAt = t + 5_000;
        d.active.ber = 0.04;
        both.observe(d, t + 5_000);
        String locked = cell(both.section(), "460.30000 MHz");
        check(locked != null && locked.contains("2 hits") && locked.contains("bit error rate 2.7 %"), "a locked sample after the gate is kept: " + locked);
        d.active.ber = 0.99;
        both.observe(d, t + 5_500);
        check(locked.equals(cell(both.section(), "460.30000 MHz")), "a second sample inside one second is skipped: " + cell(both.section(), "460.30000 MHz"));
        d.active.ber = 0.0;
        both.observe(d, t + 5_000 + FrequencyLog.SAMPLE_MS);
        String later = cell(both.section(), "460.30000 MHz");
        check("2 hits, bit error rate 2.0 %, no frame sync \u00d7 4".equals(later), "the next sample is taken once a second has passed: " + later);

        d.lastFrameAt = 0;
        d.syncResetTotal = 7;
        d.active.ber = 0.99;
        both.observe(d, t + 7_000);
        String unsync = cell(both.section(), "460.30000 MHz");
        check(unsync != null && unsync.contains("no frame sync \u00d7 7") && unsync.contains("2.0 %") && !unsync.contains("99"),
                "unlocked keeps the rate and adds the new resets: " + unsync);

        ChannelDecoder replaced = c4fm(hz);
        replaced.syncResetTotal = 2;
        replaced.lastFrameAt = 0;
        replaced.active.ber = 0.50;
        both.observe(replaced, t + 8_000);
        String kept = cell(both.section(), "460.30000 MHz");
        check(kept != null && kept.contains("no frame sync \u00d7 9") && kept.contains("2.0 %"), "a new decoder keeps the old no-sync count and adds its own: " + kept);
        replaced.syncResetTotal = 1;
        both.observe(replaced, t + 8_100);
        String back = cell(both.section(), "460.30000 MHz");
        check(back != null && back.contains("no frame sync \u00d7 10"), "a reset total that went backwards adds that total: " + back);

        ChannelDecoder other = c4fm(461_000_000L);
        other.syncResetTotal = 9;
        both.observe(other, t + 8_200);
        both.observe(null, t + 8_200);
        check(both.section().size() == 2 && cell(both.section(), "461.00000 MHz") == null, "housekeeping does not invent a row for a frequency that was never seeded or heard");

        FrequencyLog rp = new FrequencyLog();
        rp.seed(List.of(0L, -3L, quiet, 460_300_000L));
        ChannelDecoder quietDec = c4fm(quiet);
        quietDec.syncResetTotal = 4;
        quietDec.lastFrameAt = 0;
        rp.observe(quietDec, 2_000);
        ChannelDecoder heard = c4fm(460_300_000L);
        heard.active.ber = 0.012;
        rp.noteHit(460_300_000L, heard, 3_000);
        rp.noteHit(460_300_000L, heard, 3_000);
        rp.noteHit(460_300_000L, heard, 3_000);
        String line = rp.report(5_000);
        String expect = "Frequencies: 453.73750 MHz 0 hits, bit error rate -, no frame sync \u00d7 4; 460.30000 MHz 3 hits, bit error rate 1.2 %";
        check(expect.equals(line), "first activity is one log line: " + line);
        check(rp.report(5_000 + 1_000) == null && rp.report(5_000 + FrequencyLog.REPORT_MS - 1) == null, "the same text is not repeated inside five minutes");
        check(rp.report(5_000 + FrequencyLog.REPORT_MS) == null, "an unchanged summary advances the timer and stays quiet");
        rp.noteHit(460_300_000L, heard, 4_000);
        check(rp.report(5_000 + FrequencyLog.REPORT_MS) == null, "a change at the moment the timer advanced is still inside the window");
        String changed = rp.report(5_000 + 2 * FrequencyLog.REPORT_MS);
        check(changed != null && changed.contains("460.30000 MHz 4 hits, bit error rate 1.2 %"), "a real change is logged on the next five-minute check: " + changed);
        rp.reset();
        check(rp.section().isEmpty() && rp.report(9_000_000_000L) == null, "reset clears the table and the log timer");
    }

    static void engine() throws Exception {
        var home = Files.createTempDirectory("td-freqlog");
        try {
            NativeEngine ne = new NativeEngine(new App(home, home), new NativeEngine.Listener() {
                public void callStarted(CallEvent ev) {}
                public void callUpdated(CallEvent ev) {}
                public void messages(int count, String last) {}
            });
            check(!labeled(ne.diag.voiceDiagnostics(), "\u2014 Frequencies"), "a fresh engine has no frequency section");
            ne.frequencies.seed(List.of(0L, -5L, 453_737_500L));
            check("0 hits, bit error rate -".equals(shown(ne.diag.voiceDiagnostics(), "453.73750 MHz")),
                    "the diagnostics table lists a seeded channel at zero: " + shown(ne.diag.voiceDiagnostics(), "453.73750 MHz"));
            long t0 = 5_000_000L;
            ne.sampleFrequencyLog(t0);
            check(freqLines(ne) == 0, "seeding does not write a log line");

            long analog = 155_370_000L;
            ne.voice.onAnalogStart(analog, 0);
            check("1 hit, bit error rate -".equals(cell(ne.frequencies.section(), "155.37000 MHz")), "analog squelch open is one hit");
            ne.voice.onAnalogAudio(analog, new float[160]);
            ne.voice.onAnalogAudio(analog, new float[160]);
            check("1 hit, bit error rate -".equals(cell(ne.frequencies.section(), "155.37000 MHz")), "analog audio of the same transmission is not another hit");
            ne.voice.onAnalogEnd(analog);
            ne.voice.onAnalogStart(analog, 0);
            check("2 hits, bit error rate -".equals(cell(ne.frequencies.section(), "155.37000 MHz")), "the next squelch open counts again");

            ActiveCall voice = new ActiveCall();
            voice.freq = 460_300_000L;
            voice.ev = new CallEvent();
            ne.voice.onVoice(voice, null, null, null);
            ne.voice.onVoice(voice, null, null, null);
            check(voice.voiceFrames == 2 && voice.ptts == 1 && "1 hit, bit error rate -".equals(cell(ne.frequencies.section(), "460.30000 MHz")),
                    "the first voice frame counts and the next frame of that transmission does not");
            voice.hang = true;
            ne.voice.onVoice(voice, null, null, null);
            check(!voice.hang && voice.ptts == 2 && "2 hits, bit error rate -".equals(cell(ne.frequencies.section(), "460.30000 MHz")),
                    "voice after hang time is another hit");

            ActiveCall p2call = new ActiveCall();
            p2call.freq = 460_462_500L;
            p2call.phase2 = true;
            p2call.slot = 0;
            p2call.ev = new CallEvent();
            byte[][] burst = new byte[][]{new byte[9]};
            ne.voice.countTransmission(p2call, false);
            check(cell(ne.frequencies.section(), "460.46250 MHz") == null, "a Phase 2 PTT before any voice is not a hit");
            ne.voice.onP2Voice(p2call, burst);
            ne.voice.onP2Voice(p2call, burst);
            check(p2call.p2Frames == 2 && "1 hit, bit error rate -".equals(cell(ne.frequencies.section(), "460.46250 MHz")),
                    "the first Phase 2 burst counts and the next burst does not");
            ne.voice.countTransmission(p2call, false);
            check("1 hit, bit error rate -".equals(cell(ne.frequencies.section(), "460.46250 MHz")), "a PTT while the call is not in hang time does not count");
            p2call.hang = true;
            ne.voice.countTransmission(p2call, false);
            ne.voice.countTransmission(p2call, false);
            check(!p2call.hang && p2call.ptts == 2 && "2 hits, bit error rate -".equals(cell(ne.frequencies.section(), "460.46250 MHz")),
                    "a PTT that ends hang time counts once");

            long parkedHz = 453_187_500L;
            ChannelDecoder parked = c4fm(parkedHz);
            parked.active.ber = 0.012;
            ne.ccDecoders.add(parked);
            ActiveCall conv = new ActiveCall();
            conv.freq = parkedHz;
            conv.ev = new CallEvent();
            ne.voice.countTransmission(conv, true);
            ne.voice.countTransmission(conv, false);
            String parkedRow = cell(ne.frequencies.section(), "453.18750 MHz");
            check("1 hit, bit error rate 1.2 %".equals(parkedRow), "a conventional call with no own decoder uses the parked one: " + parkedRow);

            long ownedHz = 462_100_000L;
            ChannelDecoder wide = c4fm(ownedHz);
            wide.active.ber = 0.05;
            ne.ccDecoders.add(wide);
            ChannelDecoder owned = c4fm(ownedHz);
            owned.active.ber = 0.01;
            ActiveCall own = new ActiveCall();
            own.freq = ownedHz;
            own.vd = owned;
            own.ev = new CallEvent();
            ne.voice.countTransmission(own, true);
            String ownedRow = cell(ne.frequencies.section(), "462.10000 MHz");
            check("1 hit, bit error rate 1.0 %".equals(ownedRow), "the call's own decoder supplies the rate: " + ownedRow);

            check(labeled(ne.diag.voiceDiagnostics(), "\u2014 Frequencies")
                    && "2 hits, bit error rate -".equals(shown(ne.diag.voiceDiagnostics(), "155.37000 MHz")),
                    "the diagnostics table shows the frequency section");
            ne.sampleFrequencyLog(t0);
            check(freqLines(ne) == 1, "the first activity writes one engine log line");
            String logged = "";
            for (String s : ne.recentLog()) if (s.contains("Frequencies:")) logged = s;
            check(logged.contains("155.37000 MHz 2 hits") && logged.contains("453.73750 MHz 0 hits") && logged.contains("453.18750 MHz 1 hit, bit error rate 1.2 %"),
                    "the log line names each frequency: " + logged);
            ne.sampleFrequencyLog(t0 + 1_000);
            ne.sampleFrequencyLog(t0 + FrequencyLog.REPORT_MS);
            check(freqLines(ne) == 1, "an unchanged summary is not written again");

            check(ne.talkgroupHitCounts().isEmpty(), "calls already counted do not invent a talkgroup");
            check(freqHits(ne, 453_737_500L) == 0 && freqHits(ne, 155_370_000L) == 2,
                    "the frequency snapshot keeps the seeded channel at zero and the analog hits");

            ActiveCall tg = new ActiveCall();
            tg.freq = 460_300_000L;
            tg.ev = new CallEvent();
            tg.ev.talkgroup = 101;
            tg.ev.protocol = "APCO-25";
            tg.ev.to = "101";
            ne.voice.countTransmission(tg, true);
            check(hitOf(ne, 101) == 1, "the first voice of a talkgroup counts");
            ne.voice.countTransmission(tg, false);
            check(hitOf(ne, 101) == 1, "another frame without hang time does not count");
            tg.hang = true;
            ne.voice.countTransmission(tg, false);
            check(hitOf(ne, 101) == 2 && !tg.hang, "voice after hang time counts again");

            ActiveCall named = new ActiveCall();
            named.freq = 453_737_500L;
            named.tg = 1;
            named.ev = new CallEvent();
            named.ev.talkgroup = -1;
            named.ev.to = "City FD";
            ne.voice.countTransmission(named, true);
            boolean sawName = false, sawId1 = false;
            for (NativeEngine.TalkgroupHit h : ne.talkgroupHitCounts()) {
                if (h.id() == 1) sawId1 = true;
                if (h.id() < 0 && "City FD".equals(h.label()) && h.hits() == 1) sawName = true;
            }
            check(sawName && !sawId1, "a channel shown by name is one name row, not talkgroup 1");

            ActiveCall mhz = new ActiveCall();
            mhz.freq = 453_737_500L;
            mhz.tg = 1;
            mhz.ev = new CallEvent();
            mhz.ev.talkgroup = -1;
            mhz.ev.to = "453.73750 MHz";
            int beforeMhz = ne.talkgroupHitCounts().size();
            ne.voice.countTransmission(mhz, true);
            boolean mhzId = false;
            for (NativeEngine.TalkgroupHit h : ne.talkgroupHitCounts()) if (h.id() == 1) mhzId = true;
            check(!mhzId && ne.talkgroupHitCounts().size() == beforeMhz, "a frequency fallback label is not a talkgroup");

            ActiveCall dmr = new ActiveCall();
            dmr.freq = 453_187_500L;
            dmr.ev = new CallEvent();
            dmr.ev.talkgroup = 0;
            dmr.ev.to = "";
            dmr.ev.protocol = "DMR";
            ne.voice.countTransmission(dmr, true);
            check(hitOf(ne, 0) == 0, "an unknown DMR talkgroup is not counted");

            ActiveCall shownZero = new ActiveCall();
            shownZero.freq = 462_100_000L;
            shownZero.ev = new CallEvent();
            shownZero.ev.talkgroup = 0;
            shownZero.ev.to = "0";
            shownZero.ev.protocol = "APCO-25";
            ne.voice.countTransmission(shownZero, true);
            check(hitOf(ne, 0) == 1, "a shown P25 talkgroup 0 counts");

            ActiveCall fusion = new ActiveCall();
            fusion.freq = 155_370_000L;
            fusion.ev = new CallEvent();
            fusion.ev.talkgroup = 0;
            fusion.ev.to = "";
            fusion.ev.protocol = "Fusion";
            ne.voice.countTransmission(fusion, true);
            check(hitOf(ne, 0) == 2, "Fusion DG-ID 0 counts");

            ActiveCall unit = new ActiveCall();
            unit.freq = 460_462_500L;
            unit.unitToUnit = true;
            unit.ev = new CallEvent();
            unit.ev.talkgroup = -1;
            unit.ev.to = "Unit call";
            int beforeUnit = ne.talkgroupHitCounts().size();
            ne.voice.countTransmission(unit, true);
            boolean unitName = false;
            for (NativeEngine.TalkgroupHit h : ne.talkgroupHitCounts())
                if (h.id() < 0 && "Unit call".equals(h.label())) unitName = true;
            check(!unitName && ne.talkgroupHitCounts().size() == beforeUnit, "a private call without an id is not a channel name");

            ActiveCall unitId = new ActiveCall();
            unitId.freq = 460_462_500L;
            unitId.unitToUnit = true;
            unitId.ev = new CallEvent();
            unitId.ev.talkgroup = 900;
            unitId.ev.protocol = "APCO-25";
            unitId.ev.to = "900";
            ne.voice.countTransmission(unitId, true);
            check(hitOf(ne, 900) == 1, "a private call with an id counts");

            ne.talkgroupHits.reset();
            ne.frequencies.reset();
            check(ne.talkgroupHitCounts().isEmpty() && ne.frequencyHitCounts().isEmpty(), "reset clears both snapshots");
        } finally {
            try (var w = Files.walk(home)) {
                w.sorted(java.util.Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
            } catch (Exception ignored) {}
        }
    }
}
