package p25monitor.nativeengine;

import p25monitor.p25.*;
import java.util.*;
import p25monitor.RadioSystem;

/**
 * The control-channel side: decoders for every listed control channel inside the control tuner's window (the active
 * one plus the alternate for instant fallback), TSBK parsing and grants, hunting main -> alternate when control data
 * stops, and re-centring the control tuner for voice coverage while keeping the active control channel inside.
 */
final class ControlChannel {
    final NativeEngine e;
    ControlChannel(NativeEngine e) { this.e = e; }

    // ------------------------------------------------------------------ decoders
    double anchor(ChannelDecoder d) {
        long now = System.currentTimeMillis();
        for (ChannelDecoder o : e.ccDecoders) if (o != d && o.locked(now) && o.freqHz > 0) return o.frequencyError() * d.freqHz / o.freqHz;
        return Double.NaN;
    }

    void buildDecoders(int expectedNac) {
        List<ChannelDecoder> list = new ArrayList<>();
        double afc = 0;
        for (ChannelDecoder old : e.ccDecoders) if (old.locked(System.currentTimeMillis() + 60000)) afc = old.afcHz;
        List<Long> fs = new ArrayList<>();
        if (e.ccCenter <= 0) fs.addAll(e.ccGroups.get(e.ccGroup));
        else for (long f : e.ccFreqs) if (e.ccTuner.covers(f) || Math.abs(f - e.ccCenter) < e.ccSource.sampleRate() * 0.45 && Math.abs(f - e.ccCenter) >= e.ccTuner.dcGuard) fs.add(f);
        if (fs.isEmpty()) fs.addAll(e.ccGroups.get(e.ccGroup));
        if (e.sys != null && e.sys.dmrTrunk()) {
            if (e.ccCenter > 0) for (long f : e.dmrListed) if (!fs.contains(f) && e.ccTuner.covers(f)) fs.add(f);
            e.ccDecoders.clear();
            for (long f : fs) e.ccDecoders.add(e.dmrDecoder(e.ccTuner, f));
            return;
        }
        if (e.sys != null && e.sys.type2()) {
            e.ccDecoders.clear();
            for (long f : fs) e.ccDecoders.add(e.type2Decoder(e.ccTuner, f));
            return;
        }
        if (e.sys != null && e.sys.edacs()) {
            e.ccDecoders.clear();
            for (long f : fs) e.ccDecoders.add(e.edacsDecoder(e.ccTuner, f));
            return;
        }
        if (e.sys != null && e.sys.nxdnTrunk()) {
            e.ccDecoders.clear();
            for (long f : fs) e.ccDecoders.add(e.nxdnDecoder(e.ccTuner, f));
            return;
        }
        if (e.ccTdma) {
            for (long f : fs) {
                ChannelDecoder d = new ChannelDecoder(e.ccTuner.decoderRate(), e.ccTuner.decoderCenter(f), f, new P2Framer.Listener() {
                    public void mac(int slot, P2Mac m) { if (m.lcch) onLcch(m, f); }
                }, afc);
                d.anchor = () -> anchor(d);
                list.add(d);
            }
            e.ccDecoders.clear();
            e.ccDecoders.addAll(list);
            return;
        }
        for (long f : fs) {
            ChannelDecoder d = new ChannelDecoder(e.ccTuner.decoderRate(), e.ccTuner.decoderCenter(f), f, new P25Framer.Listener() {
                public void tsbk(Tsbk t) { onTsbk(t, f); }
                public void pdu(Pdu p) { onPdu(p, f); }
                public void tsbkError() { e.tsbkBad++; }
                public void ldu(int nac, int duid, byte[][] imbe, P25Framer.LinkControl lc, P25Framer.EncryptionSync ess) { e.voice.onConventional(f, nac, imbe, lc, ess); }
                public void tdulc(int nac, P25Framer.LinkControl lc) { e.voice.onConventionalLc(f, lc); }
                public void terminator(int nac, int duid) { e.voice.onConventionalEnd(f); }
            }, afc, e.modulation(), e.lsmPreferred, expectedNac);
            d.anchor = () -> anchor(d);
            list.add(d);
        }
        e.ccDecoders.clear();
        e.ccDecoders.addAll(list);
    }

    /**
     * DMR trunking with numbered channels: the control tuner's centre with these control channels inside and as many of
     * the numbered channels as fit, since a call is heard only on a channel that is listened to. When the control
     * channels do not all fit, those of the current group. -1 without numbered channels (or when nothing fits).
     */
    long dmrCentre(List<Long> control) {
        Tuner t = e.ccTuner;
        if (t == null || e.dmrListed.isEmpty() || control.isEmpty()) return -1;
        List<Long> all = new ArrayList<>(control);
        all.addAll(e.dmrListed);
        // a wideband receiver keeps them in the middle, as it does with control channels alone; a dongle uses its usual plan
        long c = t.wideband() ? TunerPlanner.planWide(all, Map.of(), List.of(), x -> false, t.halfSpan(), t.dcGuard, 0)
                : TunerPlanner.plan(all, Map.of(), x -> false, t.halfSpan(), t.dcGuard, 0);
        if (c > 0) return c;
        Map<Long, Double> w = new HashMap<>();
        for (long f : e.dmrListed) w.put(f, 1.0);
        c = TunerPlanner.plan(control, w, x -> false, t.halfSpan(), t.dcGuard, 0);
        if (c <= 0 && e.ccGroup < e.ccGroups.size()) c = TunerPlanner.plan(e.ccGroups.get(e.ccGroup), w, x -> false, t.halfSpan(), t.dcGuard, 0);
        return c;
    }

    /** Retunes the control tuner and rebuilds its decoders (control channel, or the conventional channels it covers). */
    void retuneTo(long c, String why) {
        Tuner t = e.ccTuner;
        if (t == null) return;
        if (!t.src.tune(c)) {
            if (e.conventional) e.installParked(t, e.covered(t));
            return;
        }
        var tap = e.retuneTap; if (tap != null) tap.accept(new long[]{t.id, e.calls.callsOn(t), c});
        e.ccCenter = c; t.center = c;
        t.retunes++; t.lastRetuneAt = System.currentTimeMillis();
        e.nxdnDrop(t);
        e.log((e.conventional ? "Tuner T" + t.id : "Control tuner T1") + " -> " + t.window() + " (" + why + ")");
        if (e.sys == null) return;
        if (e.conventional) e.installParked(t, e.covered(t));
        else buildDecoders(NativeEngine.parseNac(e.sys.nac));
    }

    // ------------------------------------------------------------------ messages
    void onTsbk(Tsbk t, long fromHz) {
        synchronized (e) {
            long now = System.currentTimeMillis();
            e.lastTsbkAt = now;
            e.ccFreqHz = fromHz;
            e.nac = t.nac;
            e.msgTotal++;
            e.pendingMsgs++;
            ChannelMap map = e.map;
            if (t.standard()) switch (t.opcode) {
                case Tsbk.IDEN_UP, Tsbk.IDEN_UP_VU, Tsbk.IDEN_UP_TDMA -> map.update(ChannelMap.Band.from(t));
                case Tsbk.NET_STS_BCST -> { e.wacn = t.bits(24, 20); e.sysId = (int) t.bits(44, 12); }
                case Tsbk.RFSS_STS_BCST -> { e.sysId = (int) t.bits(28, 12); e.rfss = t.u8(5); e.site = t.u8(6); }
                case Tsbk.ADJ_STS_BCST -> { long f = map.frequency(t.u16(7)); e.adjacent.put(String.format("%03d-%03d", t.u8(5), t.u8(6)), f > 0 ? NativeEngine.mhz(f) + " MHz" : "channel " + (t.u16(7) >> 12) + "-" + (t.u16(7) & 0xfff)); }
                case Tsbk.GRP_V_CH_GRANT -> grant(t.u16(5), t.u24(7), t.u16(3), t.u8(2), false, false);
                case Tsbk.GRP_V_CH_GRANT_UPDT -> { grant(t.u16(4), -1, t.u16(2), 0, true, false); if (t.u16(8) != t.u16(4)) grant(t.u16(8), -1, t.u16(6), 0, true, false); }
                case Tsbk.GRP_V_CH_GRANT_UPDT_EXP -> grant(t.u16(8), -1, t.u16(4), t.u8(2), true, false);
                case Tsbk.UU_V_CH_GRANT -> unitGrant(t.u24(4), t.u24(7), t.u16(2), false);
                case Tsbk.UU_V_CH_GRANT_UPDT -> unitGrant(t.u24(4), t.u24(7), t.u16(2), true);
                default -> {}
            }
            else if (t.mfid == 0x90 && t.opcode == 0x02) grant(t.u16(5), t.u24(7), t.u16(3), t.u8(2), false, true);   // Motorola patch/supergroup grant
            else if (t.mfid == 0x90 && t.opcode == 0x03) { grant(t.u16(4), -1, t.u16(2), 0, true, true); if (t.u16(8) != t.u16(4)) grant(t.u16(8), -1, t.u16(6), 0, true, true); }
            String text = t.standard() ? t.describe(map) : t.mfid == 0x90 && (t.opcode == 2 || t.opcode == 3)
                    ? (t.opcode == 2 ? "MOTOROLA PATCH GROUP GRANT SG:" + t.u16(5) + " SRC:" + t.u24(7) : "MOTOROLA PATCH GROUP GRANT UPDATE SG:" + t.u16(4)) : t.describe(map);
            e.msgs.add(new NativeEngine.Msg(now, fromHz / 1e6, text));
            while (e.msgs.size() > 3000) e.msgs.pollFirst();
            e.lastMsg = text;
        }
    }

    /**
     * A PDU on the control channel. An AMBTC (multi-block trunking message) carries the explicit forms of the grants -
     * separate downlink and uplink channels, or a source address from another system - and is followed like the
     * single-block TSBK. A grant only counts when its downlink channel is in the site's channel plan (IDEN_UP).
     */
    void onPdu(Pdu p, long fromHz) {
        synchronized (e) {
            long now = System.currentTimeMillis();
            e.lastTsbkAt = now;
            e.ccFreqHz = fromHz;
            e.nac = p.nac;
            e.msgTotal++;
            e.pendingMsgs++;
            ChannelMap map = e.map;
            if (p.groupGrant() && map.frequency(p.channelT()) > 0) grant(p.group(), p.source(), p.channelT(), p.serviceOptions(), false, false);
            else if (p.unitGrant() && map.frequency(p.channelT()) > 0) unitGrant(p.target(), p.source(), p.channelT(), p.opcode() == Tsbk.UU_V_CH_GRANT_UPDT);
            // the WACN / system ID seed Phase 2 descrambling: a site that sends them only in this form had none before
            else if (p.netStatus()) { e.wacn = p.wacn(); e.sysId = p.system(); }
            else if (p.rfssStatus()) { e.sysId = p.system(); e.rfss = p.rfss(); e.site = p.site(); }
            else if (p.adjStatus()) { long f = map.frequency(p.adjChannel()); e.adjacent.put(String.format("%03d-%03d", p.rfss(), p.site()), f > 0 ? NativeEngine.mhz(f) + " MHz" : "channel " + (p.adjChannel() >> 12) + "-" + (p.adjChannel() & 0xfff)); }
            String text = p.describe(map);
            e.msgs.add(new NativeEngine.Msg(now, fromHz / 1e6, text));
            while (e.msgs.size() > 3000) e.msgs.pollFirst();
            e.lastMsg = text;
        }
    }

    /**
     * A MAC PDU from a Phase 2 TDMA control channel (LCCH). The abbreviated messages (opcodes 0x40-0x7F) carry the same
     * fields as the single-block TSBK with opcode - 0x40 (the TSBK's octets 2-9 follow the opcode octet), so they are
     * handled as TSBKs. The explicit group grants (0xC0 grant, 0xC3 grant update) have their own layout. Manufacturer
     * messages (Harris regroup / patch and others) are listed on the Engine page only.
     */
    void onLcch(P2Mac m, long fromHz) {
        if (!m.crcOk) { synchronized (e) { e.tsbkBad++; } return; }
        int nac = m.nac();
        for (int k = 0; k < m.opcodes.size(); k++) {
            int op = m.opcodes.get(k), at = m.offsets.get(k), end = m.payloadBits();
            if (op == 0x08) continue;                                     // filler (null avoid zero bias)
            if (op >= 0x40 && op <= 0x7F && at + 72 <= end) {
                byte[] b = new byte[12];
                b[0] = (byte) (0x80 | (op & 0x3F));
                for (int i = 0; i < 8; i++) b[2 + i] = (byte) m.get(at + 8 + 8 * i, 8);
                onTsbk(new Tsbk(b, nac), fromHz);
                continue;
            }
            String text;
            synchronized (e) {
                ChannelMap map = e.map;
                if (op == 0xC0 && at + 88 <= end) {                       // SO, Ch(T), Ch(R), group, source
                    int so = m.get(at + 8, 8), ch = m.get(at + 16, 16), tg = m.get(at + 48, 16), src = m.get(at + 64, 24);
                    if (map.frequency(ch) > 0) grant(tg, src, ch, so, false, false);
                    text = "GROUP VOICE GRANT (EXPLICIT) TG:" + tg + " SRC:" + src + " CH:" + Tsbk.ch(ch, map) + Tsbk.so(so);
                } else if (op == 0xC3 && at + 64 <= end) {                // SO, Ch(T), Ch(R), group
                    int so = m.get(at + 8, 8), ch = m.get(at + 16, 16), tg = m.get(at + 48, 16);
                    if (map.frequency(ch) > 0) grant(tg, -1, ch, so, true, false);
                    text = "GROUP VOICE GRANT UPDATE (EXPLICIT) TG:" + tg + " CH:" + Tsbk.ch(ch, map);
                } else if ((op & 0xC0) == 0x80 && at + 16 <= end) {
                    int mfid = m.get(at + 8, 8);
                    text = (mfid == 0xA4 ? "HARRIS " : mfid == 0x90 ? "MOTOROLA " : String.format("MFID %02X ", mfid)) + String.format("MAC OPCODE %02X", op);
                } else text = op == 0xD6 ? "SNDCP DATA CHANNEL ANNOUNCEMENT (EXPLICIT)" : String.format("MAC OPCODE %02X", op);
                long now = System.currentTimeMillis();
                e.lastTsbkAt = now; e.ccFreqHz = fromHz; if (nac >= 0) e.nac = nac;
                e.msgTotal++; e.pendingMsgs++;
                e.msgs.add(new NativeEngine.Msg(now, fromHz / 1e6, text));
                while (e.msgs.size() > 3000) e.msgs.pollFirst();
                e.lastMsg = text;
            }
        }
    }

    /**
     * Group Voice Channel Update link control heard on a trunked voice channel: the site's other active group calls.
     * They are handled as grant updates (keeps those calls alive, and picks up a call whose grant the control channel
     * missed), but only for channels the site's channel plan knows.
     */
    void voiceChannelUpdate(P25Framer.LinkControl lc) {
        if (lc == null || !lc.isGroupUpdate() || e.conventional || e.sys == null || e.sys.dmr() || e.sys.nxdn() || e.sys.type2() || e.sys.edacs()) return;
        synchronized (e) {
            for (int pair = 0; pair < 2; pair++) {
                int ch = lc.updateChannel(pair), tg = lc.updateGroup(pair);
                if (ch == 0 || tg == 0 || e.map.frequency(ch) <= 0) continue;
                if (pair == 1 && ch == lc.updateChannel(0) && tg == lc.updateGroup(0)) continue;
                grant(tg, -1, ch, 0, true, false);
            }
        }
    }

    /**
     * TD_TEST_GRANT_NO_SRC=1, for tests: grants carry no radio ID (as on systems that send 0), so it must come from the
     * voice channel.
     */
    static final boolean GRANTS_WITHOUT_SRC = System.getenv("TD_TEST_GRANT_NO_SRC") != null;

    void grant(int tg, int src, int channel, int so, boolean update, boolean patch) {
        if (GRANTS_WITHOUT_SRC && src > 0) src = 0;
        long now = System.currentTimeMillis();
        String key = "G" + tg;
        ActiveCall c = e.callMap.get(key);
        if (c != null && c.channel != channel && !update) { e.calls.endCall(c, "new grant on another channel"); c = null; }
        if (c == null) {
            Long ended = e.recentlyEnded.get(key);
            if (update && ended != null && now - ended < 2500) return;   // stale update after the call ended
            c = new ActiveCall();
            c.tg = tg; c.src = src; c.channel = channel; c.start = now; c.lastSeen = now; c.patch = patch;
            c.freq = e.map.frequency(channel);
            c.encrypted = Tsbk.encrypted(so); c.emergency = Tsbk.emergency(so);
            c.phase2 = e.map.isTdma(channel);
            c.t = e.tg(tg);
            if (c.t != null) c.priority = c.t.priority;
            e.callMap.put(key, c);
            e.calls.newCall(c);
        } else {
            c.lastSeen = now;
            if (src > 0 && c.src <= 0) { c.src = src; c.ev.talker(src); e.listener.callUpdated(c.ev); }
            if (!update) { c.encrypted |= Tsbk.encrypted(so); c.emergency |= Tsbk.emergency(so); }
        }
    }

    /**
     * A Motorola Type II grant or grant update. The voice mode comes from the grant (analog FM or P25). An update does
     * not say, so the talkgroup's last known mode is used, else the mode most grants on this system have had. When none
     * of those say, the call is left undecided and both P25 and analog FM are tried until one is heard.
     */
    void type2Grant(int tg, int status, int src, int channel, long hz, Boolean digital, boolean update) {
        synchronized (e) {
            long now = System.currentTimeMillis();
            if (hz <= 0) return;
            if (digital != null) { e.type2Digital.put(tg, digital); e.type2Grants += digital ? 1 : -1; }
            Boolean known = e.type2Digital.get(tg);
            boolean decided = digital != null || known != null || e.type2Grants != 0;
            boolean dig = digital != null ? digital : known != null ? known : e.type2Grants > 0;
            String key = "G" + tg;
            ActiveCall c = e.callMap.get(key);
            if (c != null && c.freq != hz && !update) { e.calls.endCall(c, "new grant on another channel"); c = null; }
            if (c == null) {
                Long ended = e.recentlyEnded.get(key);
                if (update && ended != null && now - ended < 2500) return;
                c = new ActiveCall();
                c.type2 = true; c.type2VoiceKnown = decided; c.analogVoice = decided && !dig;
                c.tg = tg; c.src = src; c.channel = channel; c.start = now; c.lastSeen = now;
                c.freq = hz;
                c.encrypted = p25monitor.motorola.Type2Site.encrypted(status);
                c.emergency = p25monitor.motorola.Type2Site.emergency(status);
                c.patch = p25monitor.motorola.Type2Site.patch(status);
                c.t = e.tg(tg);
                if (c.t != null) c.priority = c.t.priority;
                e.callMap.put(key, c);
                e.calls.newCall(c);
            } else {
                c.lastSeen = now;
                // analog calls name the radio in the grant only, so a reply on the same channel is read here
                boolean reply = !update && c.analogVoice && c.src != src;
                if (src > 0 && (c.src <= 0 || reply)) { c.src = src; c.ev.talker(src); e.listener.callUpdated(c.ev); e.logTalker(c); }
                if (!update) { c.encrypted |= p25monitor.motorola.Type2Site.encrypted(status); c.emergency |= p25monitor.motorola.Type2Site.emergency(status); }
            }
        }
    }

    /**
     * An EDACS group call or its update. The control channel repeats the assignment while the call is up, which keeps
     * {@code lastSeen} fresh; the call ends on the voice channel's dotting, or when the updates stop.
     */
    void edacsGrant(int group, int src, int lcn, long hz, boolean digital, boolean emergency, boolean update) {
        synchronized (e) {
            long now = System.currentTimeMillis();
            String key = "G" + group;
            ActiveCall c = e.callMap.get(key);
            if (c != null && (c.channel != lcn || c.analogVoice == digital) && !update) { e.calls.endCall(c, "new grant on another channel"); c = null; }
            if (c == null) {
                Long ended = e.recentlyEnded.get(key);
                if (ended != null && now - ended < (update ? 2500 : 600)) return;   // updates and repeats of a call that just ended (dotting)
                c = new ActiveCall();
                c.edacs = true; c.analogVoice = !digital;
                c.tg = group; c.src = src; c.channel = lcn; c.start = now; c.lastSeen = now;
                c.freq = hz;
                c.emergencyPending = emergency;   // shown once voice is heard (CallManager.confirmEmergency)
                Integer endedLcn = e.recentlyEndedChannel.get(key);
                c.leftover = ended != null && now - ended < LEFTOVER_MS && endedLcn != null && endedLcn == lcn;
                c.t = e.tg(group);
                if (c.t != null) c.priority = c.t.priority;
                e.callMap.put(key, c);
                e.calls.newCall(c);
            } else {
                c.lastSeen = now;
                if (src > 0 && c.src != src) { c.src = src; c.ev.talker(src); e.listener.callUpdated(c.ev); }
                if (emergency && !c.emergencyPending) { c.emergencyPending = true; if (c.voiceFrames > 0) e.calls.confirmEmergency(c); }
            }
        }
    }

    /** EDACS: a grant this soon after the same talkgroup's call ended on the same LCN may be the site repeating it. */
    static final long LEFTOVER_MS = 5000;

    void unitGrant(int target, int src, int channel, boolean update) {
        long now = System.currentTimeMillis();
        String key = "U" + target;
        ActiveCall c = e.callMap.get(key);
        if (c == null) {
            Long ended = e.recentlyEnded.get(key);
            if (update && ended != null && now - ended < 2500) return;
            c = new ActiveCall();
            c.unitToUnit = true; c.tg = target; c.src = src; c.channel = channel; c.start = now; c.lastSeen = now;
            c.freq = e.map.frequency(channel); c.phase2 = e.map.isTdma(channel);
            e.callMap.put(key, c);
            e.calls.newCall(c);
        } else c.lastSeen = now;
    }

    // ------------------------------------------------------------------ hunting and placement
    /** Systems > Demodulator is Auto on a P25 trunked system: a TDMA control channel is tried when Phase 1 finds nothing. */
    boolean autoTdma() {
        RadioSystem s = e.sys;
        return e.modulation() == ChannelDecoder.Modulation.AUTO && (s == null || !"tdma".equalsIgnoreCase(s.nativeModulation)
                && !(s.dmrTrunk() || s.type2() || s.edacs() || s.nxdnTrunk() || s.fixedChannels()));
    }

    void tryTdma() {
        e.ccTdma = true;
        e.log("No Phase 1 control data for 6 s: trying the control channel as Phase 2 TDMA");
        buildDecoders(NativeEngine.parseNac(e.sys == null ? "" : e.sys.nac));
    }

    /** Playing an I/Q file (no hunting): Auto switches to a TDMA control channel once, if Phase 1 found nothing. */
    void fileTdma(long now) {
        synchronized (e) { e.lastHuntAt = now; if (!e.ccTdma && autoTdma()) tryTdma(); }
    }

    // ------------------------------------------------------------------ heard but unreadable
    /** How long a control channel that is heard may stay unreadable before its receiver is restarted, and the least time between two such restarts. */
    static final long RESTART_AFTER_MS = 30_000, RESTART_GAP_MS = 600_000;
    private long heardAt, stuckSince, restartedAt, stuckLoggedAt;
    private int tries;
    /** This session: decoder rebuilds and receiver restarts for a control channel that was heard but gave no messages. */
    volatile int rebuilds, restarts;

    void resetRecovery() { heardAt = stuckSince = restartedAt = stuckLoggedAt = 0; tries = rebuilds = restarts = 0; }

    /** A P25 trunked system, whose control channel sends messages all the time. */
    boolean p25Trunked() {
        RadioSystem s = e.sys;
        return !e.conventional && (s == null || !(s.dmrTrunk() || s.type2() || s.edacs() || s.nxdnTrunk() || s.fixedChannels()));
    }

    /**
     * Frames still arrive on the control channel but no message in them can be read, and there is no other control
     * channel to try: this used to last until STOP and START. Its decoder is built anew after 6 s and then every 30 s;
     * after 30 s the receiver is restarted too, when no call is on it. A weak site can be heard and unreadable for
     * hours, so the receiver is left alone for 10 minutes after that.
     *
     * @return true when this pass is dealt with, false to go on with the usual search
     */
    private boolean recover(long now) {
        if (!p25Trunked() || e.ccTuner == null || e.ccGroups.size() > 1) return false;
        for (long f : e.ccFreqs) { boolean has = false; for (ChannelDecoder d : e.ccDecoders) if (d.freqHz == f) has = true; if (!has) return false; }
        boolean heard = false;
        for (ChannelDecoder d : e.ccDecoders) if (d.p2 == null && now - d.lastFrameAt < 2500) heard = true;
        if (heard) heardAt = now;
        if (heardAt == 0 || now - heardAt > 15_000) return false;   // nothing on the air: the usual search
        long silent = now - Math.max(e.lastTsbkAt, e.startedAt);
        if (silent >= RESTART_AFTER_MS && (restartedAt == 0 || now - restartedAt >= RESTART_GAP_MS) && e.calls.callsOn(e.ccTuner) == 0
                && e.ccTuner.src instanceof p25monitor.sdr.IqSource.UsbRestartable usb) {
            restartedAt = now;
            restarts++;
            stuck(now, "still unreadable after " + silent / 1000 + " s: restarting its receiver", true);
            usb.requestUsbRestart("control channel heard but unreadable for " + silent / 1000 + " s");
            rebuild();
            return true;
        }
        if (!heard) return false;
        if (tries++ == 0) stuckSince = now;
        if (tries % 5 != 1) return !autoTdma();   // Auto goes on trying Phase 1 and TDMA in turn
        rebuilds++;
        stuck(now, "is heard but no message can be read: starting its decoder again", tries == 1 && now - stuckLoggedAt >= 60_000);
        rebuild();
        return true;
    }

    private void rebuild() {
        e.ccTdma = false;
        buildDecoders(NativeEngine.parseNac(e.sys == null ? "" : e.sys.nac));
    }

    private void stuck(long now, String what, boolean show) {
        if (!show) return;
        stuckLoggedAt = now;
        String msg = "Control channel " + (e.ccFreqHz > 0 ? NativeEngine.mhz(e.ccFreqHz) + " MHz " : "") + what;
        e.log(msg);
        p25monitor.DiagLog.event("cc", msg);
    }

    /** Messages are read again after {@link #recover} had to act. */
    void noteRecovered() {
        synchronized (e) {
            if (tries == 0 || e.lastTsbkAt <= stuckSince) return;
            tries = 0;
            if (stuckLoggedAt < stuckSince) return;   // its start was not logged either
            String msg = "Control channel " + NativeEngine.mhz(e.ccFreqHz) + " MHz can be read again";
            e.log(msg);
            p25monitor.DiagLog.event("cc", msg);
        }
    }

    /** Since when the search has waited for NXDN calls on the control tuner to end, 0 when it is not waiting. */
    private long nxdnHeldAt;
    /** Whose turn it is in the search over the listed NXDN channels. */
    private long nxdnTurn;

    /**
     * No control data for 6 s: the site uses one control channel at a time (main or alternate). If a listed control
     * channel has no decoder (it is outside the window), retune so it is covered; otherwise cycle through the groups.
     */
    void hunt(long now) {
        synchronized (e) {
            if (e.nxdnTalking(now)) {
                // looked at again in 6 s; after a minute of traffic, at every pass, so the first pause is used
                if (nxdnHeldAt == 0) nxdnHeldAt = now;
                if (now - nxdnHeldAt < 60_000) e.lastHuntAt = now;
                return;
            }
            nxdnHeldAt = 0;
            e.lastHuntAt = now;
            if (recover(now)) return;
            // Auto: a site may send its control channel as Phase 2 TDMA; try that before moving on, then go back to Phase 1
            if (autoTdma()) {
                e.ccTdma = !e.ccTdma;
                if (e.ccTdma) { tryTdma(); return; }
                buildDecoders(NativeEngine.parseNac(e.sys == null ? "" : e.sys.nac));
            }
            List<Long> missing = new ArrayList<>();
            for (long f : e.ccFreqs) { boolean has = false; for (ChannelDecoder d : e.ccDecoders) if (d.freqHz == f) has = true; if (!has) missing.add(f); }
            if (e.sys != null && e.sys.nxdnTrunk() && !e.ccFreqs.isEmpty()) {
                boolean deaf = e.nxdnHandoverFailed(now);
                e.nxdnSearchAgain(now);
                if (missing.isEmpty()) return;
                // Any listed channel may be the control channel, or carry a call: each gets its share of the time. That another
                // receiver listens to it meanwhile does not count: it may have the worse antenna.
                long next = e.ccFreqs.get((int) (nxdnTurn++ % e.ccFreqs.size()));
                for (int k = 0; deaf && k < e.ccFreqs.size() && !missing.contains(next); k++) next = e.ccFreqs.get((int) (nxdnTurn++ % e.ccFreqs.size()));
                if (!missing.contains(next)) return;
                missing = List.of(next);
            }
            if (missing.isEmpty() && e.ccGroups.size() <= 1) return;   // every control channel already has a decoder
            long target;
            String what;
            if (!missing.isEmpty()) {
                long f = missing.get((int) (e.huntCount++ % missing.size()));
                List<Long> g = new ArrayList<>(e.ccFreqs);                  // cover all listed CCs if they fit, else just f
                Collections.sort(g);
                long all = TunerPlanner.plan(g, Map.of(), x -> false, e.ccTuner.halfSpan(), e.ccTuner.dcGuard, 0);
                Map<Long, Double> others = new HashMap<>();                // and as many of the others as fit beside f
                for (long o : e.ccFreqs) if (o != f) others.put(o, 1.0);
                target = all > 0 ? all : TunerPlanner.plan(List.of(f), others, x -> false, e.ccTuner.halfSpan(), e.ccTuner.dcGuard, 0);
                long dmr = dmrCentre(all > 0 ? g : List.of(f));
                if (dmr > 0) target = dmr;
                what = NativeEngine.mhz(f) + " MHz";
            } else { e.ccGroup = (e.ccGroup + 1) % e.ccGroups.size(); target = NativeEngine.centerFor(e.ccGroups.get(e.ccGroup)); what = "the next control-channel group"; }
            if (target <= 0) return;
            for (ActiveCall c : new ArrayList<>(e.callMap.values())) if (c.tuner == e.ccTuner && c.vd != null) e.calls.endCall(c, "control channel lost - retuning");
            retuneTo(target, "no control data for 6 s - trying " + what);
        }
    }

    /**
     * Once locked and voice usage is known, the control tuner is re-centred to cover as much voice traffic as possible,
     * keeping the active control channel inside (and the alternate when it fits) - only while it carries no call, at
     * most every 2 minutes, and only for a clear gain.
     */
    void plan(long now) {
        Tuner t = e.ccTuner;
        if (t == null || e.ccCenter <= 0 || e.mode == NativeEngine.Mode.FILE || !Boolean.parseBoolean(e.app.settings.getProperty("native.ccRecenter", "true"))) return;
        if (e.mode != NativeEngine.Mode.RTL && !e.huntable) return;
        if (t.wideband()) { planWide(now); return; }
        long every = Long.getLong("trunkdeck.ccPlanMs", 120_000L);
        if (now - e.lastTsbkAt > 1500 || e.ccFreqHz <= 0 || now - e.lastCcPlanAt < every || e.calls.callsOn(t) > 0) return;
        e.lastCcPlanAt = now;
        Map<Long, Double> w = new HashMap<>(e.usage);
        double total = 0; for (double x : w.values()) total += x;
        if (w.size() < 3 || total < 5) return;
        java.util.function.LongPredicate other = f -> e.calls.coveredElsewhere(t, f);
        for (long f : e.ccFreqs) if (f != e.ccFreqHz) w.merge(f, Math.max(2.0, total * 0.1), Double::sum);   // keep the alternate CC if it fits
        long c = TunerPlanner.plan(List.of(e.ccFreqHz), w, other, t.halfSpan(), t.dcGuard, e.ccCenter);
        if (c <= 0 || Math.abs(c - e.ccCenter) < 50_000) return;
        double before = TunerPlanner.score(e.ccCenter, w, other, t.halfSpan(), t.dcGuard), after = TunerPlanner.score(c, w, other, t.halfSpan(), t.dcGuard);
        if (after < before + Math.max(1.0, total * 0.1)) return;
        retuneTo(c, String.format(Locale.ROOT, "re-centred for voice coverage (score %.1f -> %.1f), active control channel %s kept inside", before, after, NativeEngine.mhz(e.ccFreqHz)));
    }

    // ------------------------------------------------------------------ wideband (Airspy) control tuner
    /**
     * A wideband control tuner decodes the control channel and every voice channel in its ~9 MHz window and does not
     * roam. Its centre is planned: first to cover the control channels, then - as soon as the IDEN_UP messages give the
     * site's voice band - to cover that band, and later the voice channels the grants actually use (calls in progress
     * stay inside). Re-centring is live: decoders keep running and just move to their new sub-band.
     */
    void planWide(long now) {
        Tuner t = e.ccTuner;
        if (e.fixedWideCenter > 0 || now - e.lastTsbkAt > 1500 || e.ccFreqHz <= 0) return;
        List<long[]> bands = new ArrayList<>();
        for (ChannelMap.Band b : e.map.bands()) bands.add(new long[]{b.baseHz, b.spacingHz});
        boolean first = !e.widePlanned && !bands.isEmpty();
        long every = Long.getLong("trunkdeck.widePlanMs", 20_000L);
        if (!first && now - e.lastCcPlanAt < every) return;
        Map<Long, Double> w = new HashMap<>(e.usage);
        double total = 0; for (double x : w.values()) total += x;
        if (!first && w.isEmpty()) return;
        e.lastCcPlanAt = now;
        if (!bands.isEmpty()) e.widePlanned = true;
        double half = t.halfSpan();
        List<Long> must = new ArrayList<>(e.ccFreqs);
        if (must.isEmpty() || Collections.max(must) - Collections.min(must) > 2 * half - 200_000) must = new ArrayList<>(List.of(e.ccFreqHz));
        List<Long> withCalls = new ArrayList<>(must);
        int onT = 0;
        for (ActiveCall c : e.callMap.values()) if (c.tuner == t && c.vd != null && !c.ended && c.freq > 0) { withCalls.add(c.freq); onT++; }
        java.util.function.LongPredicate other = f -> e.calls.coveredElsewhere(t, f);
        long c = TunerPlanner.planWide(withCalls, w, bands, other, half, t.dcGuard, e.ccCenter);
        if (c <= 0) {                       // the calls in progress cannot all stay inside: wait until they end
            if (onT > 0) return;
            c = TunerPlanner.planWide(must, w, bands, other, half, t.dcGuard, e.ccCenter);
        }
        if (c <= 0 || Math.abs(c - e.ccCenter) < 50_000) return;
        double before = TunerPlanner.score(e.ccCenter, w, other, half, t.dcGuard), after = TunerPlanner.score(c, w, other, half, t.dcGuard);
        if (!first && after < before + Math.max(0.5, total * 0.05)) return;
        if (first && after < before) return;
        String why = first && total < 1 ? "voice band from the site's channel plan (IDEN_UP)"
                : String.format(Locale.ROOT, "voice coverage %.1f -> %.1f of %.1f (grants seen)", before, after, total);
        recenterWide(c, why);
    }

    /** Moves the wideband control tuner without restarting its decoders. */
    void recenterWide(long c, String why) {
        Tuner t = e.ccTuner;
        if (!t.src.tune(c)) return;
        var tap = e.retuneTap; if (tap != null) tap.accept(new long[]{t.id, e.calls.callsOn(t), c});
        e.ccCenter = c; t.center = c;
        t.retunes++; t.lastRetuneAt = System.currentTimeMillis();
        for (ChannelDecoder d : e.ccDecoders) d.recenter(t.decoderCenter(d.freqHz));
        for (ChannelDecoder d : t.decoders) d.recenter(t.decoderCenter(d.freqHz));
        e.log("Control tuner T1 (wideband) -> " + t.window() + " (" + why + ")");
        boolean rebuild = false;
        for (long f : e.ccFreqs) {
            boolean has = false; for (ChannelDecoder d : e.ccDecoders) if (d.freqHz == f) has = true;
            if (has != t.covers(f)) rebuild = true;
        }
        if (rebuild && e.sys != null) buildDecoders(NativeEngine.parseNac(e.sys.nac));
        for (ActiveCall a : new ArrayList<>(e.callMap.values())) if (a.tuner == t && a.vd != null && !t.covers(a.freq)) e.calls.endCall(a, "outside the re-centred window");
    }
}
