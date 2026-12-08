package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import p25monitor.RadioSystem;
import p25monitor.motorola.*;
import p25monitor.rr.RrImport;
import java.nio.file.Files;
import java.util.*;

/** Motorola Type II in the engine: grants become calls (analog or P25), updates, saved settings, RadioReference type. */
public final class Type2EngineTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("Type2EngineTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void run() throws Exception {
        var home = Files.createTempDirectory("td-type2");
        System.setProperty("trunkdeck.profile", home.resolve("p").toString());
        List<CallEvent> started = new ArrayList<>();
        NativeEngine ne = new NativeEngine(new App(home), new NativeEngine.Listener() {
            public void callStarted(CallEvent ev) { started.add(ev); }
            public void callUpdated(CallEvent ev) {}
            public void messages(int count, String last) {}
        });
        RadioSystem s = new RadioSystem();
        s.kind = RadioSystem.TYPE2;
        s.controlChannelsMHz = new ArrayList<>(List.of(851.0125));
        ne.sys = s;
        check(s.type2() && !s.fixedChannels() && !s.dmr() && !s.nxdn() && s.kindLabel().startsWith("Motorola Type II"), "Type II is a trunked system: " + s.kindLabel());

        // the control channel words, through the site parser, into the engine
        Type2Site site = new Type2Site(s.type2BandPlan(), 851_012_500L, new Type2Site.Listener() {
            public void grant(int tg, int st, int src, int ch, long hz, Boolean dig, boolean upd) { ne.cc.type2Grant(tg, st, src, ch, hz, dig, upd); }
            public void message(String text) {}
        });
        site.osw(new Type2Frame.Osw(4002, false, Type2Site.OP_ANALOG));
        site.osw(new Type2Frame.Osw(2432, true, 0x11));
        ActiveCall c = ne.callMap.get("G2432");
        check(c != null && c.type2 && c.analogVoice && c.src == 4002 && c.freq == 851_437_500L && c.ev.protocol.contains("analog") && c.ev.channel.equals("011"),
                "analog grant starts TG 2432 from radio 4002 on 851.4375: " + (c == null ? null : c.ev.protocol + " ch " + c.ev.channel));
        check(c != null && c.type2VoiceKnown, "an explicit analog grant names the mode");
        site.osw(new Type2Frame.Osw(4001, false, Type2Site.OP_DIGITAL));
        site.osw(new Type2Frame.Osw(2416 | 8, true, 0x10));
        ActiveCall d = ne.callMap.get("G2416");
        check(d != null && !d.analogVoice && d.encrypted && d.ev.protocol.contains("P25"), "digital grant with the encrypted status bit: P25 call, marked encrypted");
        check(d != null && d.type2VoiceKnown, "an explicit digital grant names the mode");
        long seen = c.lastSeen;
        Thread.sleep(5);
        site.osw(new Type2Frame.Osw(2432, true, 0x11));
        check(ne.callMap.get("G2432") == c && c.lastSeen > seen, "a grant update keeps the running call alive");

        // an update for a call whose grant was missed: the talkgroup's last mode, else the system's usual mode
        ne.calls.endCall(c, "test");
        ne.recentlyEnded.clear();
        site.osw(new Type2Frame.Osw(2432, true, 0x12));
        ActiveCall late = ne.callMap.get("G2432");
        check(late != null && late != c && late.analogVoice && late.freq == 851_462_500L, "late entry on TG 2432 remembers it is analog");
        site.osw(new Type2Frame.Osw(4003, false, Type2Site.OP_DIGITAL));
        site.osw(new Type2Frame.Osw(3008, true, 0x13));
        site.osw(new Type2Frame.Osw(3040, true, 0x14));
        ActiveCall unknown = ne.callMap.get("G3040");
        check(unknown != null && !unknown.analogVoice, "late entry on an unheard talkgroup follows the system's usual mode (2 digital grants vs 1 analog)");
        check(unknown != null && unknown.type2VoiceKnown, "a mode-less grant follows the system tally as a known mode");

        // analog audio lands on the call
        ne.voice.onType2Audio(late, new float[160]);
        ne.voice.onType2Audio(late, new float[160]);
        check(late.voiceFrames == 2 && late.pcmLen == 320, "analog voice audio is recorded on the call (" + late.pcmLen + " samples)");
        check(late.imbeFrames == 0, "Type II analog audio is not counted as IMBE frames");

        // saved settings
        s.type2Plan = "obt"; s.obtBaseMHz = 136.0; s.obtSpacingKHz = 12.5; s.obtOffset = 380;
        var dir = home.resolve("sys");
        s.save(dir);
        RadioSystem back = RadioSystem.load(dir);
        check(back.type2() && back.type2BandPlan().frequency(381) == 136_012_500L, "kind and VHF/UHF band plan survive save and load: " + back.type2BandPlan());
        check(p25monitor.SystemsPage.parseObt("136.0000, 12.5, 380") != null && p25monitor.SystemsPage.parseObt("136") == null, "band plan text: base, spacing, offset");

        // several rows: typed with ; or pasted from Unitrunker's custom band plan table
        double[][] typed = p25monitor.SystemsPage.parseObt("154.32000, 15.0, 632; 141.01500, 15.0, 380; 151.73000, 15.0, 579");
        check(typed != null && typed.length == 3 && typed[0][2] == 380 && typed[1][2] == 579 && typed[2][2] == 632 && typed[1][0] == 151.73, "rows typed with ; are read and sorted by offset");
        double[][] pasted = p25monitor.SystemsPage.parseObt("Custom Band Plan\nBase\tSpacing\tOffset\n141.01500\t15.0\t380\n151.73000\t15.0\t579\n154.32000\t15.0\t632");
        check(pasted != null && pasted.length == 3 && pasted[2][0] == 154.32 && pasted[2][1] == 15.0, "Unitrunker's table pasted as it is (header words skipped)");
        check(p25monitor.SystemsPage.parseObt("141.015, 15, 380, 151.73") == null && p25monitor.SystemsPage.parseObt("141.015, 15, 380; 151.73, 15, 380") == null
                && p25monitor.SystemsPage.parseObt("141.015, 15, 380.5") == null && p25monitor.SystemsPage.parseObt("") == null,
                "incomplete rows, the same offset twice, a fractional offset and empty text are refused");
        s.obtBaseMHz = typed[0][0]; s.obtSpacingKHz = typed[0][1]; s.obtOffset = (int) typed[0][2];
        s.obtMore = new java.util.ArrayList<>(java.util.List.of(typed[1], typed[2]));
        s.save(dir);
        RadioSystem three = RadioSystem.load(dir);
        check(three.obtMore.size() == 2 && three.type2BandPlan().rowCount() == 3 && three.type2BandPlan().frequency(600) == 152_045_000L && three.type2BandPlan().frequency(640) == 154_440_000L,
                "all three rows survive save and load: " + three.type2BandPlan());
        check(three.obtText().equals("141.0150, 15.0, 380; 151.7300, 15.0, 579; 154.3200, 15.0, 632") && p25monitor.SystemsPage.parseObt(three.obtText()).length == 3, "shown on the Systems page as rows with ;: " + three.obtText());
        s.obtMore = new java.util.ArrayList<>();
        s.save(dir);
        check(p25monitor.SystemsPage.needsObtPlan("auto", java.util.List.of(152.045)) && p25monitor.SystemsPage.needsObtPlan("auto", java.util.List.of(453.1))
                && !p25monitor.SystemsPage.needsObtPlan("auto", java.util.List.of(851.0125)) && !p25monitor.SystemsPage.needsObtPlan("auto", java.util.List.of(935.5))
                && !p25monitor.SystemsPage.needsObtPlan("obt", java.util.List.of(152.045)) && !p25monitor.SystemsPage.needsObtPlan("800reband", java.util.List.of(152.045)),
                "Auto with a VHF/UHF control channel asks for the band plan; 800/900 MHz and a chosen plan don't");
        check(RadioSystem.load(dir).obtMore.isEmpty() && RadioSystem.load(dir).type2BandPlan().rowCount() == 1, "back to one row: the extra rows are gone");

        // RadioReference
        check(RrImport.family("Motorola Type II SmartZone", "") == RrImport.Family.TYPE2 && RrImport.family("Motorola Type II Smartnet", "") == RrImport.Family.TYPE2
                && RrImport.family("Motorola Type IIi Hybrid", "") == RrImport.Family.TYPE2 && RrImport.family("Project 25 Phase I", "") == RrImport.Family.P25,
                "RadioReference SmartNet / SmartZone / Type IIi import as Motorola Type II; P25 stays P25");

        // a grant that leaves the mode out, and nothing is remembered yet: try P25 and hold analog until one is heard
        ne.type2Digital.clear();
        ne.type2Grants = 0;
        ne.recentlyEnded.clear();
        ne.cc.type2Grant(8560, 3, -1, 0x197, 141_420_000L, null, true);
        ActiveCall u = ne.callMap.get("G8560");
        check(u != null && u.type2 && u.patch && !u.type2VoiceKnown && !u.analogVoice && "Motorola Type II".equals(u.ev.protocol)
                && ne.type2Grants == 0 && !ne.type2Digital.containsKey(8560),
                "a mode-less grant is undecided, not analog: " + (u == null ? null : u.ev.protocol));
        String undecided = "";
        for (String[] row : ne.diag.callRows(u, null, "VOICE")) if ("Channel".equals(row[0])) undecided = row[1];
        check(undecided.contains("Type II") && !undecided.contains("analog FM") && !undecided.contains("Phase 1"), "an undecided call is labeled Type II: " + undecided);

        ne.voice.onVoice(u, new byte[1][], null, null);
        check(u.type2VoiceKnown && !u.analogVoice && Boolean.TRUE.equals(ne.type2Digital.get(8560)) && u.ev.protocol.contains("P25") && ne.type2Grants == 0,
                "the first P25 frame names the talkgroup digital without changing the system tally");
        int frames = u.voiceFrames;
        ne.voice.onType2Audio(u, new float[160]);
        check(u.voiceFrames == frames && !u.analogVoice && u.ev.protocol.contains("P25"), "analog audio after P25 is dropped and does not flip the call back");

        ne.calls.endCall(u, "test");
        ne.recentlyEnded.clear();
        ne.cc.type2Grant(8560, 3, -1, 0x197, 141_420_000L, null, true);
        ActiveCall again = ne.callMap.get("G8560");
        check(again != null && again != u && again.type2VoiceKnown && !again.analogVoice && again.ev.protocol.contains("P25"), "the next grant for that talkgroup starts as P25");

        ne.cc.type2Grant(1008, 0, -1, 0x198, 141_435_000L, null, false);
        ActiveCall a2 = ne.callMap.get("G1008");
        check(a2 != null && a2.type2 && !a2.type2VoiceKnown && !a2.analogVoice && "Motorola Type II".equals(a2.ev.protocol), "another mode-less talkgroup starts undecided");
        ne.voice.onType2Audio(a2, new float[160]);
        check(a2.type2VoiceKnown && a2.analogVoice && Boolean.FALSE.equals(ne.type2Digital.get(1008)) && a2.ev.protocol.contains("analog")
                && a2.voiceFrames == 1 && a2.imbeFrames == 0 && ne.type2Grants == 0,
                "released analog audio names the talkgroup analog and is not scored as IMBE");
        String line = ne.diag.callLine(a2, System.currentTimeMillis());
        check(line.contains("s analog") && !line.contains("bits/frame"), "analog Type II is logged in seconds: " + line);
        boolean analogRow = false, bits = false;
        for (String[] row : ne.diag.callRows(a2, null, "VOICE")) {
            if ("Analog audio".equals(row[0]) && row[1].contains("s")) analogRow = true;
            if (row[0].contains("bits/frame") || row[1].contains("bits/frame")) bits = true;
        }
        check(analogRow && !bits, "diagnostics show analog seconds and no IMBE bits/frame line");

        ne.voice.onVoice(a2, new byte[1][], null, null);
        check(!a2.analogVoice && a2.ev.protocol.contains("P25") && Boolean.TRUE.equals(ne.type2Digital.get(1008)) && ne.type2Grants == 0,
                "a later P25 frame flips that talkgroup back to digital");
        a2.ldus = 1;
        a2.type2P25At = System.currentTimeMillis();
        check(ne.voice.type2DigitalAge(a2) == 0L, "a fresh P25 frame reports digital now");
        a2.type2P25At = System.currentTimeMillis() - VoiceCallDecoder.TYPE2_P25_HOLD_MS;
        check(ne.voice.type2DigitalAge(a2) == Long.MAX_VALUE, "a P25 frame older than the hold does not block analog");
        a2.ldus = 0;
        check(ne.voice.type2DigitalAge(a2) == Long.MAX_VALUE, "no P25 frame does not block analog");

        int[] samples = {0}, starts = {0}, ends = {0};
        long[] age = {Long.MAX_VALUE};
        p25monitor.analog.AmsGate gate = new p25monitor.analog.AmsGate(() -> age[0], new p25monitor.analog.FmReceiver.Listener() {
            public void start(double toneHz) { starts[0]++; }
            public void audio(float[] pcm) { samples[0] += pcm.length; }
            public void end() { ends[0]++; }
        });
        gate.start(0);
        float[] block = new float[160];
        for (int i = 0; i < 19; i++) gate.audio(block);
        check(samples[0] == 0 && !gate.active() && starts[0] == 0, "19 analog blocks stay held");
        gate.audio(block);
        check(samples[0] == 20 * 160 && gate.active() && starts[0] == 1, "the 20th block releases the held analog");
        age[0] = 0L;
        gate.audio(block);
        check(!gate.active() && ends[0] == 1 && samples[0] == 20 * 160, "digital now ends the analog call and drops the new block");
    }
}
