package p25monitor.nativeengine;

import p25monitor.App;
import p25monitor.CallEvent;
import p25monitor.RadioSystem;
import p25monitor.dmr.DmrAmbe;
import p25monitor.dmr.DmrTrunk;
import java.nio.file.Files;
import java.util.*;

/** DMR calls in the engine (1.7.6): one slot ending leaves the other, emergency / encryption / private grants on the call. */
public final class DmrEngineTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("DmrEngineTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void run() throws Exception {
        var home = Files.createTempDirectory("td-dmr");
        System.setProperty("trunkdeck.profile", home.resolve("p").toString());
        List<String> updates = new ArrayList<>();
        NativeEngine ne = new NativeEngine(new App(home), new NativeEngine.Listener() {
            public void callStarted(CallEvent ev) {}
            public void callUpdated(CallEvent ev) { updates.add(ev.event); }
            public void messages(int count, String last) {}
        });
        RadioSystem s = new RadioSystem();
        s.kind = RadioSystem.DMR;
        ne.sys = s;
        VoiceCallDecoder v = ne.voice;
        long f = 451_000_000L;

        v.onDmr(f, 1, 1, 100, 11, true, new byte[0][]);
        v.onDmr(f, 2, 1, 200, 22, true, new byte[0][]);
        ActiveCall c1 = ne.callMap.get("D" + f + "/1"), c2 = ne.callMap.get("D" + f + "/2");
        check(c1 != null && c2 != null, "a call on each slot");
        check(c1 != null && c1.lastLcTg == 100, "a known DMR talkgroup counts as confirmed");
        c2.lastVoice = System.currentTimeMillis();
        v.onDmrEnd(f, 1);
        check(c1.ended && !c2.ended && ne.callMap.containsKey("D" + f + "/2"), "end on slot 1 leaves the slot 2 call (it still has voice)");
        c2.lastVoice = System.currentTimeMillis() - 5000;
        v.onDmr(f, 1, 1, 101, 11, true, new byte[0][]);
        v.onDmrEnd(f, 1);
        check(c2.ended, "a call on the other slot with no voice for 1.5 s ends with it");

        v.onDmr(f, 1, 1, 300, 33, true, new byte[0][]);
        v.onDmrEmergency(f, 1);
        ActiveCall e1 = ne.callMap.get("D" + f + "/1");
        check(e1.emergency && e1.ev.event.equals("Emergency Group Call"), "emergency bit shown on the call: " + e1.ev.event);
        v.onDmrEncrypted(f, 1, 1);
        check(e1.encrypted && e1.ev.event.contains("Encrypted"), "PI header marks the running call encrypted: " + e1.ev.event);
        v.onDmrEnd(f, 1);

        v.onDmrGrant(new DmrTrunk.Grant(5005, 44, 2, 2, f, false, true));
        ActiveCall p = ne.callMap.get("D" + f + "/2");
        check(p != null && p.ev.event.equals("Emergency Private Call") && p.tg == 5005 && p.src == 44, "private emergency grant: " + (p == null ? "none" : p.ev.event));

        ne.conventional = true;
        String previous = ne.app.settings.getProperty("listenMode");
        ne.app.settings.setProperty("listenMode", "LISTED");
        try {
            long u = 452_000_000L;
            byte[][] silence = new byte[][] { DmrAmbe.SILENCE };
            v.onDmr(u, 1, 5, 0, -1, true, silence);
            ActiveCall unk = ne.callMap.get("D" + u + "/1");
            check(unk != null && unk.tg == 0 && unk.lastLcTg == -1 && unk.eligible && "".equals(unk.ev.to),
                    "voice before link control starts with an unknown talkgroup");
            unk.imbe = new EngineLibs.VoiceCodec() {
                public float[] decode(byte[] frame) { return new float[160]; }
                public int[] stats(byte[] frame) { return null; }
            };
            v.onDmr(u, 1, 5, 0, -1, true, silence);
            check(unk.imbeFrames > 0, "unknown DMR voice plays when listen mode is not everything (" + unk.imbeFrames + " frames)");
            v.onDmr(u, 1, 5, 702, 55, true, new byte[0][]);
            check(unk.tg == 702 && unk.lastLcTg == 702 && "702".equals(unk.ev.to) && unk.ev.talkgroup == 702 && unk.ev.radioId == 55,
                    "link control fills in the talkgroup on the same call");
            v.onDmr(u, 1, 5, 999, 66, true, new byte[0][]);
            check(unk.lastLcTg == 702 && unk.tg == 702, "a call that already has a talkgroup is not retargeted");

            long nxdn = 453_000_000L;
            v.onNxdnVoice(nxdn, silence);
            ActiveCall nx = ne.callMap.get("N" + nxdn);
            nx.imbe = new EngineLibs.VoiceCodec() {
                public float[] decode(byte[] frame) { return new float[160]; }
                public int[] stats(byte[] frame) { return null; }
            };
            for (int i = 0; i < 6; i++) v.onNxdnVoice(nxdn, silence);
            check(nx.lastLcTg == -1 && nx.imbeFrames == 0, "NXDN without a talkgroup stays quiet when listen mode is not everything");
        } finally {
            if (previous == null) ne.app.settings.remove("listenMode");
            else ne.app.settings.setProperty("listenMode", previous);
        }
    }
}
