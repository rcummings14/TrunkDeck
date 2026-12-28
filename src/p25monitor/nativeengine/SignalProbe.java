package p25monitor.nativeengine;

import p25monitor.p25.*;

import java.util.*;
import java.util.regex.*;

/**
 * Finds out what a signal is: every TrunkDeck decoder listens to one channel at once, and the one that decodes it best
 * names it, with whatever identity it carries (P25 NAC / WACN / system / RFSS / site, DMR colour code, EDACS site,
 * Type II system ID, Fusion repeater callsign). Used by the system finder on each always-on carrier it found.
 *
 * <p>Three channel decoders share the samples: a standard one (P25 C4FM and LSM, DMR, NXDN, Fusion, Type II), a
 * widened one for EDACS's 9600 bit/s FSK, and a Phase 2 TDMA one for H-DQPSK control channels.
 */
public final class SignalProbe {
    /** What a channel turned out to be. */
    public enum Kind {
        P25("P25 Phase 1 control channel"), P25_TDMA("P25 Phase 2 TDMA control channel"), P25_VOICE("P25 (voice / conventional)"),
        DMR("DMR"), NXDN("NXDN"), EDACS("EDACS"), TYPE2("Motorola Type II (SmartNet / SmartZone)"), FUSION("Yaesu System Fusion"),
        UNKNOWN("Not identified");
        public final String label;
        Kind(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public final long freqHz;
    ChannelDecoder std, wide, tdma;
    double peakDb = Double.NaN;

    // evidence, counted by the decoders' listeners (all on the sample thread)
    long p25Tsbk, p25Nid, p25Ldu, tdmaMac, dmrMsgs, nxdnMsgs, edacsFrames, type2Osw, ysfFrames;
    public int nac = -1, sysId = -1, rfss = -1, site = -1, colorCode = -1, ran = -1, edacsSite = -1, type2SysId = -1;
    public long wacn = -1;
    public String dmrFlavor = "", edacsMode = "", callsign = "", nxdnMode = "";
    /** EDACS: one site decoder per addressing mode; the one that makes sense of the most messages names the mode. */
    final Map<p25monitor.edacs.EdacsSite.Mode, int[]> edacsScore = new EnumMap<>(p25monitor.edacs.EdacsSite.Mode.class);
    final Map<p25monitor.edacs.EdacsSite.Mode, p25monitor.edacs.EdacsSite> edacsSites = new EnumMap<>(p25monitor.edacs.EdacsSite.Mode.class);
    final Map<p25monitor.edacs.EdacsSite.Mode, Integer> edacsSiteIds = new EnumMap<>(p25monitor.edacs.EdacsSite.Mode.class);

    static final Pattern DMR_CC = Pattern.compile("\\bCC:?\\s*(\\d{1,2})\\b");
    static final Pattern EDACS_SITE = Pattern.compile("Site ID \\[[0-9A-F]{2}\\]\\[(\\d{3})\\]");
    static final Pattern TYPE2_SYS = Pattern.compile("SYSID ([0-9A-F]{4})");

    /**
     * @param rate    sample rate of the wideband source
     * @param centerHz its centre frequency
     * @param freqHz  the channel to identify
     */
    public SignalProbe(double rate, long centerHz, long freqHz) {
        this.freqHz = freqHz;
        std = new ChannelDecoder(rate, centerHz, freqHz, new P25Framer.Listener() {
            public void nid(int n, int duid, int bitErrors) { p25Nid++; if (nac < 0) nac = n; }
            public void tsbk(Tsbk t) { p25Tsbk++; nac = t.nac >= 0 ? t.nac : nac; status(t); }
            // some sites send their WACN / system only in multi-block form (a real Phase 2 site, November 23)
            public void pdu(Pdu p) {
                p25Tsbk++;
                if (p.netStatus()) { wacn = p.wacn(); sysId = p.system(); }
                else if (p.rfssStatus()) { sysId = p.system(); rfss = p.rfss(); site = p.site(); }
            }
            public void ldu(int n, int duid, byte[][] imbe, P25Framer.LinkControl lc, P25Framer.EncryptionSync ess) { p25Ldu++; if (nac < 0) nac = n; }
        }, 0);
        std.anyMode = true;
        std.dmr = new p25monitor.dmr.DmrDecoder(freqHz, -1, 0, null, freqHz, List.of(freqHz), new p25monitor.dmr.DmrDecoder.Listener() {
            public void group(long hz, int slot, int cc, int tg, int src, byte[][] ambe) { dmrMsgs++; if (cc >= 0) colorCode = cc; }
            public void unit(long hz, int slot, int cc, int target, int src) { dmrMsgs++; if (cc >= 0) colorCode = cc; }
            public void encrypted(long hz, int slot, int cc) { dmrMsgs++; if (cc >= 0) colorCode = cc; }
            public void end(long hz, int slot) {}
            public void grant(p25monitor.dmr.DmrTrunk.Grant g) { dmrMsgs++; }
            public void rest(int repeater, int slot, long hz, boolean moved) { dmrMsgs++; }
            public void alias(int src, String text) {}
            public void control(String text) { dmrMsgs++; dmrText(text); }
        }, p25monitor.dsp.Channelizer.OUT_RATE);
        std.nxdn = new p25monitor.nxdn.NxdnDecoder(new p25monitor.nxdn.NxdnDecoder.Listener() {
            public void call(p25monitor.nxdn.NxdnMessage m, boolean control) { nxdnMsgs++; }
            public void voice(byte[][] frames) { nxdnMsgs++; }
            public void release(p25monitor.nxdn.NxdnMessage m) { nxdnMsgs++; }
            public void message(p25monitor.nxdn.NxdnMessage m, String text) { nxdnMsgs++; }
        });
        std.ysf = new p25monitor.ysf.YsfDecoder(new p25monitor.ysf.YsfDecoder.Listener() {
            public void call(p25monitor.ysf.YsfDecoder.Call c) { ysfFrames++; if (c != null && !c.downlink.isBlank()) callsign = c.downlink.trim(); else if (c != null && callsign.isEmpty() && !c.source.isBlank()) callsign = c.source.trim(); }
            public void voice(byte[][] frames, boolean imbe) { ysfFrames++; }
            public void end() {}
        });
        p25monitor.motorola.Type2Site t2 = new p25monitor.motorola.Type2Site(p25monitor.motorola.Type2BandPlan.of(p25monitor.motorola.Type2BandPlan.Kind.AUTO), freqHz,
                new p25monitor.motorola.Type2Site.Listener() {
                    public void grant(int tg, int status, int src, int channel, long hz, Boolean digital, boolean update) {}
                    public void message(String text) { Matcher m = TYPE2_SYS.matcher(text); if (m.find()) type2SysId = Integer.parseInt(m.group(1), 16); }
                });
        std.type2 = new p25monitor.motorola.Type2Demod(new p25monitor.motorola.Type2Demod.Listener() {
            public void osw(p25monitor.motorola.Type2Frame.Osw w) { type2Osw++; t2.osw(w); }
        });

        wide = new ChannelDecoder(rate, centerHz, freqHz, new P25Framer.Listener() {}, 0);
        wide.widen(rate, NativeEngine.EDACS_CUTOFF_HZ);
        for (p25monitor.edacs.EdacsSite.Mode mode : p25monitor.edacs.EdacsSite.Mode.values()) {
            int[] score = new int[2];   // messages understood, messages not understood
            edacsScore.put(mode, score);
            edacsSites.put(mode, new p25monitor.edacs.EdacsSite(mode, lcn -> 0, new p25monitor.edacs.EdacsSite.Listener() {
                public void grant(int group, int src, int lcn, long hz, boolean digital, boolean emergency, boolean update) { score[0]++; }
                public void message(String text) {
                    if (text.startsWith("Unknown") || text.startsWith("Reserved")) score[1]++; else score[0]++;
                    Matcher m = EDACS_SITE.matcher(text);
                    if (m.find() && !text.startsWith("Adjacent")) edacsSiteIds.put(mode, Integer.parseInt(m.group(1)));
                }
            }));
        }
        wide.edacs = new p25monitor.edacs.EdacsDemod(new p25monitor.edacs.EdacsDemod.Listener() {
            public void frame(int m1, int m2) { edacsFrames++; for (var s : edacsSites.values()) s.frame(m1, m2); }
        });

        tdma = new ChannelDecoder(rate, centerHz, freqHz, new P2Framer.Listener() {
            public void mac(int slot, P2Mac m) {
                if (!m.lcch || !m.crcOk) return;
                tdmaMac++;
                if (m.nac() >= 0) nac = m.nac();
                for (int k = 0; k < m.opcodes.size(); k++) {   // LCCH messages carry TSBK-style broadcasts (see ControlChannel.onLcch)
                    int op = m.opcodes.get(k), at = m.offsets.get(k);
                    if (op < 0x40 || op > 0x7F || at + 72 > m.payloadBits()) continue;
                    byte[] b = new byte[12];
                    b[0] = (byte) (0x80 | (op & 0x3F));
                    for (int i = 0; i < 8; i++) b[2 + i] = (byte) m.get(at + 8 + 8 * i, 8);
                    status(new Tsbk(b, nac));
                }
            }
        }, 0);
    }

    /** P25 network and RFSS status broadcasts: the system's identity. */
    void status(Tsbk t) {
        if (!t.standard()) return;
        if (t.opcode == Tsbk.NET_STS_BCST) { wacn = t.bits(24, 20); sysId = (int) t.bits(44, 12); }
        else if (t.opcode == Tsbk.RFSS_STS_BCST) { sysId = (int) t.bits(28, 12); rfss = t.u8(5); site = t.u8(6); }
    }

    void dmrText(String text) {
        Matcher m = DMR_CC.matcher(text);
        if (m.find()) colorCode = Integer.parseInt(m.group(1));
        String u = text.toUpperCase(Locale.ROOT);
        if (u.contains("CAP+") || u.contains("CAPACITY PLUS")) dmrFlavor = "Capacity Plus";
        else if (u.contains("CON+") || u.contains("CONNECT PLUS")) dmrFlavor = "Connect Plus";
        else if (u.contains("XPT")) dmrFlavor = "XPT";
        else if (dmrFlavor.isEmpty() && (u.contains("ALOHA") || u.contains("TIER III") || u.contains("TIER 3"))) dmrFlavor = "Tier III";
    }

    /**
     * Drops the decoders once the carrier has been named. The kind, the identity fields and {@link #describe()} stay,
     * so a search can keep every carrier without keeping three channel decoders for each one.
     */
    public void release() {
        if (std != null) peakDb = std.peakDb;
        std = null;
        wide = null;
        tdma = null;
        edacsSites.clear();
    }

    /** Feeds wideband samples to every decoder. Does nothing after {@link #release()}. */
    public void process(float[] i, float[] q, int n) {
        if (std == null) return;
        std.process(i, q, n);
        wide.process(i, q, n);
        tdma.process(i, q, n);
    }

    /** Signal level on the channel (dB, same scale as the engine's channel levels). */
    public double levelDb() { return std != null ? std.peakDb : peakDb; }

    /** The decoder with the strongest evidence, or UNKNOWN. Thresholds are a few good messages, not one lucky one. */
    public Kind kind() {
        Map<Kind, Double> s = scores();
        Kind best = Kind.UNKNOWN; double top = 0;
        for (var e : s.entrySet()) if (e.getValue() > top) { top = e.getValue(); best = e.getKey(); }
        return top >= 1 ? best : Kind.UNKNOWN;
    }

    /** Evidence per kind, scaled so 1 = enough to name it (a control channel sends many messages a second). */
    Map<Kind, Double> scores() {
        Map<Kind, Double> s = new EnumMap<>(Kind.class);
        s.put(Kind.P25, p25Tsbk / 5.0);
        s.put(Kind.P25_TDMA, tdmaMac / 5.0);
        s.put(Kind.P25_VOICE, p25Tsbk == 0 ? (p25Ldu + p25Nid / 4.0) / 4.0 : 0);
        s.put(Kind.DMR, dmrMsgs / 5.0);
        s.put(Kind.NXDN, nxdnMsgs / 5.0);
        int[] e = bestEdacs();
        s.put(Kind.EDACS, e == null ? 0 : Math.min(edacsFrames, e[0]) / 10.0);
        s.put(Kind.TYPE2, type2Osw / 10.0);
        s.put(Kind.FUSION, ysfFrames / 3.0);
        return s;
    }

    /**
     * The EDACS addressing mode that makes sense of the site, and its counts. Several modes can parse almost every
     * message (the standard format accepts nearly anything), so among those with under 5% unknown messages the one
     * that finds the site's own ID wins; then the one that understood the most. Checked on a real EA + ESK site: the
     * standard parse understood everything but never named the site, EA + ESK named it 243 as DSD-FME does.
     */
    int[] bestEdacs() {
        int[] best = null; p25monitor.edacs.EdacsSite.Mode bm = null;
        for (var e : edacsScore.entrySet()) {
            int[] v = e.getValue();
            if (v[0] == 0 || v[1] * 20 > v[0] + v[1]) continue;
            boolean named = edacsSiteIds.containsKey(e.getKey()), bestNamed = bm != null && edacsSiteIds.containsKey(bm);
            if (best == null || named && !bestNamed || named == bestNamed && v[0] > best[0]) { best = v; bm = e.getKey(); }
        }
        if (bm != null) { edacsMode = bm.key; edacsSite = edacsSiteIds.getOrDefault(bm, -1); }
        return best;
    }

    /** True once the kind is known along with its main identity, so the finder can move on early. */
    public boolean identified() {
        return switch (kind()) {
            case P25, P25_TDMA -> nac >= 0 && sysId >= 0 && wacn >= 0;
            case DMR -> colorCode >= 0 && dmrMsgs >= 20;
            case EDACS -> edacsSite >= 0;
            case TYPE2 -> type2SysId >= 0;
            case FUSION -> !callsign.isEmpty();
            case NXDN -> nxdnMsgs >= 20;
            default -> false;
        };
    }

    /** One line for logs and the finder's results: kind and identity. */
    public String describe() {
        Kind k = kind();
        StringBuilder b = new StringBuilder(k.label);
        switch (k) {
            case P25, P25_TDMA, P25_VOICE -> {
                if (nac >= 0) b.append(String.format(Locale.ROOT, ", NAC %03X", nac));
                if (wacn >= 0) b.append(String.format(Locale.ROOT, ", WACN %05X", wacn));
                if (sysId >= 0) b.append(String.format(Locale.ROOT, ", system %03X", sysId));
                if (rfss >= 0) b.append(", RFSS ").append(rfss).append(" site ").append(site);
            }
            case DMR -> { if (!dmrFlavor.isEmpty()) b.append(" ").append(dmrFlavor); if (colorCode >= 0) b.append(", colour code ").append(colorCode); }
            case EDACS -> { if (!edacsMode.isEmpty()) b.append(" (").append(p25monitor.edacs.EdacsSite.Mode.of(edacsMode).label).append(")"); if (edacsSite >= 0) b.append(", site ").append(edacsSite); }
            case TYPE2 -> { if (type2SysId >= 0) b.append(String.format(Locale.ROOT, ", system ID %04X", type2SysId)); }
            case FUSION -> { if (!callsign.isEmpty()) b.append(", ").append(callsign); }
            default -> {}
        }
        return b.toString();
    }

    /** All good frames and messages from every decoder: 0 means nothing here is digital radio TrunkDeck knows. */
    public long evidenceTotal() { return p25Tsbk + p25Nid + p25Ldu + tdmaMac + dmrMsgs + nxdnMsgs + edacsFrames + type2Osw + ysfFrames; }

    /** Evidence counts, for diagnostics and tests. */
    public String evidence() {
        return String.format(Locale.ROOT, "P25 TSBK %d NID %d LDU %d | TDMA MAC %d | DMR %d | NXDN %d | EDACS frames %d | Type II OSW %d | Fusion %d",
                p25Tsbk, p25Nid, p25Ldu, tdmaMac, dmrMsgs, nxdnMsgs, edacsFrames, type2Osw, ysfFrames);
    }
}
