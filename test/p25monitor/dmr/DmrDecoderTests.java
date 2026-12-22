package p25monitor.dmr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * The DMR decoder on signals built by the test transmitter (DmrSignal): two group calls on the two timeslots of a
 * repeater (voice LC headers, voice superframes with embedded LC, a talker alias, terminators), sent as plain 4FSK and
 * as root raised cosine shaped 4FSK (the way a real radio transmits), with a carrier offset and with noise. Also the
 * colour code filter, a Tier III grant, and AMBE+2 frame correction / concealment.
 */
public final class DmrDecoderTests {
    static int pass, fail;

    static void check(String what, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
    }

    public static void main(String[] a) {
        repeater("plain 4FSK", false, 0, 0);
        repeater("RRC shaped 4FSK", true, 0, 0);
        repeater("RRC shaped, carrier +400 Hz", true, 400, 0);
        repeater("RRC shaped, noise", true, 0, 0.10);
        repeater("RRC shaped, heavy noise (about 5 dB SNR)", true, 150, 0.40);
        radioSide("radio side (MS sync, no carrier between bursts)", 0.10);
        radioSide("radio side, heavy noise", 0.35);
        xptFreeRepeater();
        noiseNotSynced();
        hangTime();
        colourCodeFilter();
        grantTier3();
        ambe();
        voiceWithoutLc();
        System.out.println("DmrDecoderTests: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    /**
     * A CACH as a repeater sends it: the TACT names the next timeslot and its LCSS steps through the four fragments of a
     * short LC (first, continuation, continuation, last). The decoder refuses LCSS 0 (single fragment) in a CACH, which a
     * repeater never sends there. The 17 short LC payload bits are left at 0.
     */
    static boolean[] cach(int nextSlot, int burstIndex) {
        int[] lcss = {1, 3, 3, 2};
        int info = ((nextSlot == 2 ? 1 : 0) << 2) | lcss[burstIndex % 4];
        int word = DmrFec.hamming74Encode(info);
        boolean[] b = new boolean[24];
        for (int i = 0; i < 7; i++) b[DmrCach.TACT_POS[i]] = ((word >> (6 - i)) & 1) == 1;
        return b;
    }

    /** Both slots of a repeater, interleaved with CACH, padded with idle bursts; random dibits before. */
    public static int[] repeaterDibits(int tg1, int src1, String alias1, int tg2, int src2) {
        int sf = 9;
        List<boolean[]> s1 = DmrSignal.call(tg1, src1, sf, alias1), s2 = DmrSignal.call(tg2, src2, sf, null);
        List<Integer> dib = new ArrayList<>();
        Random r = new Random(5);
        for (int k = 0; k < 300; k++) dib.add(r.nextInt(4));
        int units = Math.max(s1.size(), s2.size()) * 2 + 6;
        int p1 = 0, p2 = 0;
        for (int u = 0; u < units; u++) {
            int slot = u % 2 == 0 ? 1 : 2;
            boolean[] burst;
            if (slot == 1) burst = p1 < s1.size() ? s1.get(p1++) : DmrSignal.idle();
            else burst = p2 < s2.size() ? s2.get(p2++) : DmrSignal.idle();
            for (int d : DmrSignal.dibitsOf(cach(slot, u))) dib.add(d);
            for (int d : DmrSignal.dibitsOf(burst)) dib.add(d);
        }
        for (int k = 0; k < 300; k++) dib.add(r.nextInt(4));
        return dib.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * 4FSK at 48 kHz, 10 samples per symbol, +/-1944 Hz outer deviation. {@code rrc}: the symbol levels go through a
     * root raised cosine filter (alpha 0.2) before the FM modulator, as in a real DMR transmitter.
     */
    public static float[][] modulate(int[] dibits, boolean rrc, double offsetHz, double noise) {
        int sps = DmrSignal.SPS, n = dibits.length * sps;
        double[] level = new double[n];
        if (rrc) {
            double[] h = rrcTaps(sps, 0.2, 8);
            double[] impulses = new double[n + h.length];
            for (int k = 0; k < dibits.length; k++) impulses[k * sps] = DmrBits.levelOf(dibits[k]);
            // gain: a long run of one symbol reaches its full level
            double g = 0;
            for (int k = 0; k < h.length; k += sps) g += h[k];
            int delay = h.length / 2;
            for (int t = 0; t < n; t++) {
                double acc = 0;
                for (int k = 0; k < h.length; k++) { int s = t + delay - k; if (s >= 0 && s < impulses.length) acc += impulses[s] * h[k]; }
                level[t] = acc / g;
            }
        } else {
            for (int k = 0; k < dibits.length; k++) Arrays.fill(level, k * sps, (k + 1) * sps, DmrBits.levelOf(dibits[k]));
        }
        float[] i = new float[n], q = new float[n];
        Random r = new Random(11);
        double phase = 0;
        for (int t = 0; t < n; t++) {
            double hz = level[t] * DmrSignal.DEV + offsetHz;
            phase += 2 * Math.PI * hz / DmrSignal.FS;
            i[t] = (float) (Math.cos(phase) + r.nextGaussian() * noise);
            q[t] = (float) (Math.sin(phase) + r.nextGaussian() * noise);
        }
        return new float[][]{i, q};
    }

    static double[] rrcTaps(int sps, double alpha, int spanSymbols) {
        int len = sps * spanSymbols + 1;
        double[] h = new double[len];
        for (int k = 0; k < len; k++) {
            double t = (k - len / 2) / (double) sps;
            double v;
            if (Math.abs(t) < 1e-9) v = 1 - alpha + 4 * alpha / Math.PI;
            else if (Math.abs(Math.abs(t) - 1 / (4 * alpha)) < 1e-9)
                v = alpha / Math.sqrt(2) * ((1 + 2 / Math.PI) * Math.sin(Math.PI / (4 * alpha)) + (1 - 2 / Math.PI) * Math.cos(Math.PI / (4 * alpha)));
            else v = (Math.sin(Math.PI * t * (1 - alpha)) + 4 * alpha * t * Math.cos(Math.PI * t * (1 + alpha))) / (Math.PI * t * (1 - Math.pow(4 * alpha * t, 2)));
            h[k] = v;
        }
        return h;
    }

    static void feed(DmrDecoder rx, float[][] iq) {
        // odd block sizes on purpose: the decoder must carry samples between blocks
        int pos = 0, block = 4095;
        while (pos < iq[0].length) {
            int len = Math.min(block, iq[0].length - pos);
            rx.baseband(Arrays.copyOfRange(iq[0], pos, pos + len), Arrays.copyOfRange(iq[1], pos, pos + len), len);
            pos += len;
            block = block == 4095 ? 1023 : 4095;
        }
    }

    static void repeater(String name, boolean rrc, double offsetHz, double noise) {
        System.out.println("stream: " + name);
        float[][] iq = modulate(repeaterDibits(DmrSignal.TG1, DmrSignal.SRC1, "TESTALIAS", DmrSignal.TG2, DmrSignal.SRC2), rrc, offsetHz, noise);
        int want = 9 * 6 * 3;

        DmrSignal.Rec rec = new DmrSignal.Rec();
        DmrDecoder rx = new DmrDecoder(1L, DmrSignal.CC, 0, null, 0, null, rec, 48000);
        feed(rx, iq);
        System.out.println("       slot1 frames " + rec.frames[1] + "/" + want + ", slot2 frames " + rec.frames[2] + "/" + want
                + ", wrong-slot " + rec.wrongSlot + ", bad frames " + rec.badFrames + ", ends " + rec.ends + ", alias " + rec.alias + " " + rec.aliasText);
        System.out.println("       " + rx.status());
        check(name + ": audio on both slots", rec.frames[1] >= want * 0.85 && rec.frames[2] >= want * 0.85);
        check(name + ": slots not mixed up", rec.wrongSlot == 0);
        check(name + ": no bad frames handed on", rec.badFrames == 0);
        check(name + ": both calls ended", rec.ends >= 2);
        check(name + ": talker alias assembled once", rec.alias == 1 && "1234:TESTALIAS".equals(rec.aliasText));
        check(name + ": synchronised", rx.synced() || rec.frames[1] > 0);
    }

    /**
     * A handheld's own transmission (simplex or a repeater input): MS syncs, no CACH, one 30 ms burst every 60 ms and no
     * carrier in between (only noise). The old decoder needed a special fix for this; the decoder must lock on it.
     */
    static void radioSide(String name, double noise) {
        System.out.println("stream: " + name);
        int sf = 9, tg = DmrSignal.TG1, src = DmrSignal.SRC1;
        List<boolean[]> bursts = new ArrayList<>();
        boolean[] lc = DmrSignal.lc72(0, tg, src);
        boolean[] hdr = DmrBurst.build(DmrSync.Kind.MS_DATA, DmrSignal.CC, DmrBurst.VOICE_LC, DmrBurst.linkControl(0, 0, tg, src, false));
        bursts.add(hdr); bursts.add(hdr); bursts.add(hdr);
        boolean[][] frag = DmrEmbedded.fragments(lc);
        int[] lcss = {DmrEmbedded.LCSS_FIRST, DmrEmbedded.LCSS_CONT, DmrEmbedded.LCSS_CONT, DmrEmbedded.LCSS_LAST};
        byte[] f = DmrAmbe.SILENCE;
        for (int s = 0; s < sf; s++) {
            bursts.add(DmrVoice.burst(f, f, f, true, DmrSync.Kind.MS_VOICE, 0, null));
            for (int k = 0; k < 4; k++) bursts.add(DmrVoice.burst(f, f, f, false, DmrSync.Kind.NONE, DmrEmbedded.emb(DmrSignal.CC, 0, lcss[k]), frag[k]));
            bursts.add(DmrVoice.burst(f, f, f, false, DmrSync.Kind.NONE, DmrEmbedded.emb(DmrSignal.CC, 0, 0), null));
        }
        boolean[] term = DmrBurst.build(DmrSync.Kind.MS_DATA, DmrSignal.CC, DmrBurst.TERMINATOR, DmrBurst.terminator(0, 0, tg, src, false));
        bursts.add(term); bursts.add(term);
        // 60 ms per burst at 4800 symbols/s = 288 symbols: 132 of burst, 156 of no carrier
        int gap = 288 * DmrSignal.SPS - 132 * DmrSignal.SPS;
        Random r = new Random(17);
        List<float[]> partsI = new ArrayList<>(), partsQ = new ArrayList<>();
        partsI.add(noiseOnly(r, 20000, noise)); partsQ.add(noiseOnly(r, 20000, noise));
        for (boolean[] b : bursts) {
            float[][] iq = modulate(DmrSignal.dibitsOf(b), true, 120, noise);
            partsI.add(iq[0]); partsQ.add(iq[1]);
            partsI.add(noiseOnly(r, gap, noise)); partsQ.add(noiseOnly(r, gap, noise));
        }
        partsI.add(noiseOnly(r, 20000, noise)); partsQ.add(noiseOnly(r, 20000, noise));
        float[][] all = {concat(partsI), concat(partsQ)};
        DmrSignal.Rec rec = new DmrSignal.Rec();
        DmrDecoder rx = new DmrDecoder(1L, DmrSignal.CC, 0, null, 0, null, rec, 48000);
        feed(rx, all);
        int want = sf * 6 * 3, got = rec.frames[0] + rec.frames[1] + rec.frames[2];
        int maxSlot = Math.max(rec.frames[0], Math.max(rec.frames[1], rec.frames[2]));
        System.out.println("       frames " + got + "/" + want + " (slots " + Arrays.toString(rec.frames) + "), bad " + rec.badFrames + ", ends " + rec.ends);
        System.out.println("       " + rx.status());
        check(name + ": voice decoded (" + got + " of " + want + ")", got >= want * 0.85);
        check(name + ": one talker stays on one slot", maxSlot == got);
        check(name + ": no bad frames handed on", rec.badFrames == 0);
        check(name + ": call ended", rec.ends >= 1);
    }

    /** {@code n} samples of receiver noise with no carrier. */
    static float[] noiseOnly(Random r, int n, double noise) {
        float[] v = new float[n];
        double sd = Math.max(noise, 0.05);
        for (int k = 0; k < n; k++) v[k] = (float) (r.nextGaussian() * sd);
        return v;
    }

    static float[] concat(List<float[]> parts) {
        int n = 0;
        for (float[] p : parts) n += p.length;
        float[] out = new float[n];
        int at = 0;
        for (float[] p : parts) { System.arraycopy(p, 0, out, at, p.length); at += p.length; }
        return out;
    }

    /** A repeater's hang time: the terminator repeated ~50 times after a call. One call, one end (found on 146.700 recordings). */
    static void hangTime() {
        System.out.println("stream: hang time (repeated terminators)");
        List<boolean[]> s1 = new ArrayList<>(DmrSignal.call(3123, 3123446, 4, null));
        for (int k = 0; k < 50; k++) s1.add(DmrSignal.term(3123, 3123446));
        List<Integer> dib = new ArrayList<>();
        Random r = new Random(9);
        for (int k = 0; k < 300; k++) dib.add(r.nextInt(4));
        int units = s1.size() * 2 + 6;
        for (int u = 0, p = 0; u < units; u++) {
            int slot = u % 2 == 0 ? 1 : 2;
            boolean[] burst = slot == 1 && p < s1.size() ? s1.get(p++) : DmrSignal.idle();
            for (int d : DmrSignal.dibitsOf(cach(slot, u))) dib.add(d);
            for (int d : DmrSignal.dibitsOf(burst)) dib.add(d);
        }
        int[] starts = new int[1], stops = new int[1];
        DmrSignal.Rec rec = new DmrSignal.Rec() {
            @Override public void group(long h, int s, int c, int tg, int src, byte[][] ambe) { if (ambe.length == 0) starts[0]++; }
            @Override public void end(long h, int s) { stops[0]++; }
        };
        DmrDecoder rx = new DmrDecoder(0, DmrSignal.CC, 0, null, 0, null, rec, 48000);
        feed(rx, modulate(dib.stream().mapToInt(Integer::intValue).toArray(), true, 0, 0.05));
        check("one call through the hang time: " + starts[0] + " start(s), " + stops[0] + " end(s)", starts[0] == 1 && stops[0] == 1);
    }

    /** No DMR on the channel: noise, then an analog FM carrier. With the colour code set to any, it must not look synced. */
    static void noiseNotSynced() {
        System.out.println("stream: no DMR (colour code any)");
        Random r = new Random(11);
        DmrDecoder rx = new DmrDecoder(0, -1, 0, null, 0, null, new DmrSignal.Rec(), 48000);
        int n = 48000 * 10, synced = 0, blocks = 0;
        float[] ni = noiseOnly(r, n, 0.05), nq = noiseOnly(r, n, 0.05);
        float[] ci = new float[n], cq = new float[n];
        double ph = 0;
        for (int k = 0; k < n; k++) { ph += 2 * Math.PI * 2500 * Math.sin(2 * Math.PI * 1000 * k / 48000.0) / 48000; ci[k] = (float) (0.3 * Math.cos(ph)) + ni[k] * 0.1f; cq[k] = (float) (0.3 * Math.sin(ph)) + nq[k] * 0.1f; }
        for (float[][] part : new float[][][]{{ni, nq}, {ci, cq}})
            for (int s = 0; s < n; s += 4800) {
                rx.baseband(java.util.Arrays.copyOfRange(part[0], s, s + 4800), java.util.Arrays.copyOfRange(part[1], s, s + 4800), 4800);
                blocks++;
                if (rx.synced()) synced++;
            }
        check("noise and an analog carrier never look like DMR (synced " + synced + " of " + blocks + " blocks)", synced == 0);
    }

    /** Hytera XPT: the CACH short LC names the free repeater; repeater N is the Nth listed frequency. */
    static void xptFreeRepeater() {
        System.out.println("stream: XPT free repeater");
        boolean[] tx = XptSignal.bptc68(XptSignal.shortLc(2));
        io.github.dsheirer.module.decode.dmr.message.data.lc.shorty.SLCAssembler asm = new io.github.dsheirer.module.decode.dmr.message.data.lc.shorty.SLCAssembler();
        io.github.dsheirer.module.decode.dmr.message.type.LCSS[] order = {io.github.dsheirer.module.decode.dmr.message.type.LCSS.FIRST_FRAGMENT,
                io.github.dsheirer.module.decode.dmr.message.type.LCSS.CONTINUATION_FRAGMENT, io.github.dsheirer.module.decode.dmr.message.type.LCSS.CONTINUATION_FRAGMENT,
                io.github.dsheirer.module.decode.dmr.message.type.LCSS.LAST_FRAGMENT};
        Object slc = null;
        for (int k = 0; k < 4; k++) {
            io.github.dsheirer.bits.BinaryMessage frag = new io.github.dsheirer.bits.BinaryMessage(17);
            for (int j = 0; j < 17; j++) if (tx[17 * k + j]) frag.set(j);
            Object got = asm.process(order[k], frag, 0L);
            if (got != null) slc = got;
        }
        check("the test XPT short LC decodes as the free repeater (" + slc + ")",
                slc instanceof io.github.dsheirer.module.decode.dmr.message.data.lc.shorty.HyteraXPTChannel x && x.isValid() && x.getFreeRepeater() == 2);

        long f1 = 451_700_000L, f2 = 452_700_000L;
        List<String> rests = new ArrayList<>();
        DmrSignal.Rec rec = new DmrSignal.Rec() {
            @Override public void rest(int r, int s, long h, boolean m) { rests.add(r + "/" + s + "/" + h + "/" + m); }
        };
        DmrDecoder rx = new DmrDecoder(f1, DmrSignal.CC, 0, new DmrTrunk(DmrTrunk.Flavor.XPT), f1, List.of(f1, f2), rec, 48000);
        feed(rx, modulate(XptSignal.idleDibits(2, 80), true, 0, 0.1));
        check("XPT decoder reports repeater 2 (452.7 MHz) as free: " + (rests.isEmpty() ? "nothing" : rests.get(0) + " x" + rests.size()),
                !rests.isEmpty() && rests.get(0).equals("2/0/" + f2 + "/true"));
        rests.clear();
        DmrDecoder cap = new DmrDecoder(f1, DmrSignal.CC, 0, new DmrTrunk(DmrTrunk.Flavor.CAPACITY_PLUS), f1, List.of(f1, f2), rec, 48000);
        feed(cap, modulate(XptSignal.idleDibits(2, 80), true, 0, 0.1));
        check("a Capacity Plus decoder ignores XPT free repeater messages", rests.isEmpty());
    }

    /** A decoder set to another colour code hears nothing. */
    static void colourCodeFilter() {
        System.out.println("stream: wrong colour code");
        float[][] iq = modulate(repeaterDibits(DmrSignal.TG1, DmrSignal.SRC1, null, DmrSignal.TG2, DmrSignal.SRC2), true, 0, 0);
        DmrSignal.Rec rec = new DmrSignal.Rec();
        DmrDecoder rx = new DmrDecoder(1L, (DmrSignal.CC + 1) % 16, 0, null, 0, null, rec, 48000);
        feed(rx, iq);
        check("colour code " + ((DmrSignal.CC + 1) % 16) + " ignores a colour code " + DmrSignal.CC + " repeater", rec.frames[1] == 0 && rec.frames[2] == 0);
    }

    /** A Tier III control channel that keeps granting a call: {@code tg} on channel {@code lpcn}, timeslot 2. */
    public static int[] tier3Control(int lpcn, int tg, int src, int units) {
        // TS 102 361-4 TV_GRANT: LPCN(12) LCN/timeslot(1) reserved emergency offset, target(24), source(24)
        boolean[] data = new boolean[64];
        DmrBits.write(data, 0, lpcn, 12);
        data[12] = true;                         // timeslot 2
        DmrBits.write(data, 16, tg, 24);
        DmrBits.write(data, 40, src, 24);
        boolean[] csbk = DmrBurst.build(DmrSync.Kind.BS_DATA, DmrSignal.CC, DmrBurst.CSBK, DmrBurst.csbk(DmrCsbk.TV_GRANT, 0, data));
        List<Integer> dib = new ArrayList<>();
        Random r = new Random(3);
        for (int k = 0; k < 300; k++) dib.add(r.nextInt(4));
        for (int u = 0; u < units; u++) {
            int slot = u % 2 == 0 ? 1 : 2;
            for (int d : DmrSignal.dibitsOf(cach(slot, u))) dib.add(d);
            for (int d : DmrSignal.dibitsOf(slot == 1 ? csbk : DmrSignal.idle())) dib.add(d);
        }
        for (int k = 0; k < 300; k++) dib.add(r.nextInt(4));
        return dib.stream().mapToInt(Integer::intValue).toArray();
    }

    /** A Tier III talkgroup voice channel grant CSBK on a control channel becomes a grant with base + LPCN x 12.5 kHz. */
    static void grantTier3() {
        System.out.println("stream: Tier III grant");
        int lpcn = 7, tg = 4321, src = 99;
        float[][] iq = modulate(tier3Control(lpcn, tg, src, 40), true, 0, 0);
        List<DmrTrunk.Grant> grants = new ArrayList<>();
        List<String> control = new ArrayList<>();
        DmrDecoder.Listener l = new DmrDecoder.Listener() {
            public void group(long hz, int slot, int cc, int t, int s, byte[][] ambe) {}
            public void unit(long hz, int slot, int cc, int t, int s) {}
            public void encrypted(long hz, int slot, int cc) {}
            public void end(long hz, int slot) {}
            public void grant(DmrTrunk.Grant g) { grants.add(g); }
            public void rest(int r, int s, long h, boolean m) {}
            public void alias(int s, String text) {}
            public void control(String text) { control.add(text); }
        };
        long base = 450_000_000L;
        DmrDecoder rx = new DmrDecoder(base, -1, 0, new DmrTrunk(DmrTrunk.Flavor.TIER3), base, List.of(base), l, 48000);
        feed(rx, iq);
        System.out.println("       grants " + grants.size() + (control.isEmpty() ? "" : ", first control block: " + control.get(0)));
        DmrTrunk.Grant g = grants.isEmpty() ? null : grants.get(0);
        check("Tier III grant decoded", g != null);
        check("grant TG " + tg + " from " + src + " on LPCN " + lpcn + " timeslot 2 at base + 7 x 12.5 kHz",
                g != null && g.talkgroup == tg && g.source == src && g.lcn == lpcn && g.slot == 2 && g.hz == base + lpcn * 12_500L && g.group);
        // with the site's channel list from the Systems page (7=451.3375): the listed frequency, not the guess
        grants.clear();
        DmrTrunk listed = new DmrTrunk(DmrTrunk.Flavor.TIER3);
        listed.table = n -> n == lpcn ? 451_337_500L : 0;
        rx = new DmrDecoder(base, -1, 0, listed, base, List.of(base), l, 48000);
        feed(rx, iq);
        g = grants.isEmpty() ? null : grants.get(0);
        check("with 7=451.3375 listed, the grant goes to 451.3375 MHz (" + (g == null ? "none" : g.hz) + ")", g != null && g.hz == 451_337_500L && listed.guessed == 0);
        DmrTrunk none = new DmrTrunk(DmrTrunk.Flavor.TIER3);
        none.tier3Hz(lpcn, base);
        check("an unlisted LPCN is counted as a guess (for the log hint)", none.guessed == 1);
        // the channel plan of the listed channels (Texas Bigfoot, Livingston: 321=454.0125, 345=454.3125; grants name 369)
        DmrTrunk planned = new DmrTrunk(DmrTrunk.Flavor.TIER3);
        planned.listed = java.util.Map.of(321, 454_012_500L, 345, 454_312_500L);
        long p369 = planned.tier3Hz(369, 454_312_500L);
        check("an unlisted LPCN follows the listed channels' plan: 369 -> 454.6125 MHz (" + p369 + ")", p369 == 454_612_500L && planned.planned == 1 && planned.guessed == 0
                && planned.planBase == 450_000_000L && planned.planStep == 12_500L);
        check("a listed channel still wins over the plan", planned.tier3Hz(321, 0) == 454_012_500L);
        check("one listed channel is not a plan (a guess)", DmrTrunk.planOf(java.util.Map.of(345, 454_312_500L)) == null);
        long[] p625 = DmrTrunk.planOf(java.util.Map.of(10, 451_062_500L, 20, 451_125_000L, 30, 451_187_500L));
        check("a 6.25 kHz plan is found too", p625 != null && p625[1] == 6_250L && p625[0] == 451_000_000L);
        long[] most = DmrTrunk.planOf(java.util.Map.of(1, 450_012_500L, 2, 450_025_000L, 3, 450_037_500L, 9, 460_000_000L));
        check("the plan most channels fit wins (one stray entry is ignored)", most != null && most[0] == 450_000_000L && most[1] == 12_500L);
    }

    /** AMBE+2 frame correction (Golay on C0) and concealment of frames that cannot be corrected. */
    static void ambe() {
        System.out.println("AMBE+2 frames");
        DmrAmbe.Voice v = DmrAmbe.decode(DmrAmbe.SILENCE);
        check("a real AMBE+2 frame decodes with 0 errors", v.ok() && v.errors == 0);
        check("encode(decode(x)) returns the same frame", Arrays.equals(DmrAmbe.encode(v.c0, v.c1, v.c2, v.c3), DmrAmbe.SILENCE));
        int[] W = field("W"), X = field("X"), Y = field("Y"), Z = field("Z");
        int[] pos = new int[24];   // frame bit index of each C0 bit
        for (int i = 0; i < 36; i++) {
            if (W[i] == 0) pos[X[i]] = 2 * i;
            if (Y[i] == 0) pos[Z[i]] = 2 * i + 1;
        }
        int[] got = new int[5];
        Random r = new Random(3);
        for (int errs = 1; errs <= 5; errs++) {
            for (int t = 0; t < 300; t++) {
                byte[] f = DmrAmbe.SILENCE.clone();
                List<Integer> bits = new ArrayList<>();
                for (int i = 0; i < 24; i++) bits.add(i);
                java.util.Collections.shuffle(bits, r);
                for (int k = 0; k < errs; k++) { int p = pos[bits.get(k)]; f[p >> 3] ^= (byte) (0x80 >> (p & 7)); }
                if (DmrAmbe.decode(f).ok()) got[errs - 1]++;
            }
        }
        check("1-3 wrong bits in C0 are corrected", got[0] == 300 && got[1] == 300 && got[2] == 300);
        check("4 wrong bits in C0 are rejected", got[3] == 0);
        DmrAmbe.Concealer c = new DmrAmbe.Concealer();
        byte[] good = c.process(DmrAmbe.SILENCE);
        byte[] junk = DmrAmbe.SILENCE.clone();
        for (int k = 0; k < 4; k++) { int p = pos[k * 5]; junk[p >> 3] ^= (byte) (0x80 >> (p & 7)); }
        byte[] first = c.process(junk), second = c.process(junk);
        check("first bad frame repeats the last good one", Arrays.equals(first, good));
        check("second bad frame is silence", Arrays.equals(second, DmrAmbe.SILENCE));
    }

    static int[] field(String name) {
        try {
            var f = DmrAmbe.class.getDeclaredField(name);
            f.setAccessible(true);
            return (int[]) f.get(null);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    /**
     * Repeater slot 1 with voice and a valid EMB, but the embedded bits are not a voice-channel LC. A clear call plays
     * with no talkgroup. The same stream with the EMB privacy bit set is reported encrypted and stays silent.
     */
    static void voiceWithoutLc() {
        int sf = 6, want = sf * 6 * 3;
        System.out.println("stream: voice without link control");
        UnknownLc clear = new UnknownLc();
        DmrDecoder rx = new DmrDecoder(1L, DmrSignal.CC, 0, null, 0, null, clear, 48000);
        feed(rx, modulate(unknownVoice(sf, 0), true, 0, 0));
        System.out.println("       tg 0 frames " + clear.tg0 + "/" + want + ", known " + clear.known + ", ends " + clear.ends);
        System.out.println("       " + rx.status());
        check("voice without LC: audio with no talkgroup (" + clear.tg0 + " of " + want + ")", clear.tg0 >= want * 0.70);
        check("voice without LC: terminator is not counted as known voice", clear.known == 0);
        check("voice without LC: call ended", clear.ends >= 1);

        System.out.println("stream: encrypted voice without link control");
        UnknownLc priv = new UnknownLc();
        rx = new DmrDecoder(1L, DmrSignal.CC, 0, null, 0, null, priv, 48000);
        feed(rx, modulate(unknownVoice(sf, 1), true, 0, 0));
        System.out.println("       encrypted " + priv.encrypted + ", voice frames " + (priv.tg0 + priv.known));
        check("encrypted EMB: reported encrypted", priv.encrypted > 0);
        check("encrypted EMB: no voice frames", priv.tg0 + priv.known == 0);
    }

    /** Slot 1 voice, idle on slot 2, no voice header, then a real terminator. {@code pi} is the EMB privacy bit. */
    static int[] unknownVoice(int superframes, int pi) {
        List<Integer> dib = new ArrayList<>();
        Random r = new Random(5);
        for (int k = 0; k < 300; k++) dib.add(r.nextInt(4));
        byte[] frame = DmrAmbe.SILENCE;
        boolean[] zeros = new boolean[32];
        int[] lcss = {DmrEmbedded.LCSS_FIRST, DmrEmbedded.LCSS_CONT, DmrEmbedded.LCSS_CONT, DmrEmbedded.LCSS_LAST};
        List<boolean[]> slot1 = new ArrayList<>();
        for (int s = 0; s < superframes; s++) {
            slot1.add(DmrVoice.burst(frame, frame, frame, true, DmrSync.Kind.BS_VOICE, 0, null));
            for (int k = 0; k < 4; k++)
                slot1.add(DmrVoice.burst(frame, frame, frame, false, DmrSync.Kind.NONE, DmrEmbedded.emb(DmrSignal.CC, pi, lcss[k]), zeros));
            slot1.add(DmrVoice.burst(frame, frame, frame, false, DmrSync.Kind.NONE, DmrEmbedded.emb(DmrSignal.CC, pi, 0), null));
        }
        slot1.add(DmrSignal.term(DmrSignal.TG1, DmrSignal.SRC1));
        slot1.add(DmrSignal.term(DmrSignal.TG1, DmrSignal.SRC1));
        int p1 = 0;
        for (int u = 0; u < slot1.size() * 2; u++) {
            int slot = u % 2 == 0 ? 1 : 2;
            boolean[] burst = slot == 1 && p1 < slot1.size() ? slot1.get(p1++) : DmrSignal.idle();
            for (int d : DmrSignal.dibitsOf(cach(slot, u))) dib.add(d);
            for (int d : DmrSignal.dibitsOf(burst)) dib.add(d);
        }
        return dib.stream().mapToInt(Integer::intValue).toArray();
    }

    static final class UnknownLc implements DmrDecoder.Listener {
        int tg0, known, encrypted, ends;
        public void group(long hz, int slot, int cc, int tg, int src, byte[][] ambe) {
            if (ambe == null || ambe.length == 0) return;
            if (tg == 0) tg0 += ambe.length;
            else known += ambe.length;
        }
        public void unit(long hz, int slot, int cc, int t, int s) {}
        public void encrypted(long hz, int slot, int cc) { encrypted++; }
        public void end(long hz, int slot) { ends++; }
        public void grant(DmrTrunk.Grant g) {}
        public void rest(int r, int s, long h, boolean m) {}
        public void alias(int src, String text) {}
    }
}
