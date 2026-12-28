package p25monitor.p25;

import p25monitor.dsp.C4fmDemod;

/**
 * Assembles P25 Phase 1 data units from demodulated symbols: removes status symbols (every 36th dibit counted from
 * the start of frame sync), decodes the NID (BCH) with NAC check, then TSDU (up to 3 trellis-coded TSBKs), LDU1/LDU2
 * (9 IMBE voice frames + RS/Hamming protected link control / encryption sync), HDU, TDU, and TDULC
 * (12 sequential Golay(24,12) words over an RS(24,12) link-control word), and PDU: the header block of every packet
 * data unit and the data blocks of alternate multiple block trunking control messages ({@link Pdu}).
 */
public final class P25Framer implements C4fmDemod.Sink {
    public static final int DUID_HDU = 0x0, DUID_TDU = 0x3, DUID_LDU1 = 0x5, DUID_TSDU = 0x7, DUID_LDU2 = 0xA,
            DUID_PDU = 0xC, DUID_TDULC = 0xF;

    public interface Listener {
        default void nid(int nac, int duid, int bitErrors) {}
        default void tsbk(Tsbk t) {}
        /** A PDU whose header checked; an AMBTC also carries its data blocks (their CRC-32 checked). */
        default void pdu(Pdu p) {}
        default void tsbkError() {}
        /** imbe: 9 frames x 18 bytes (raw 144 channel bits, JMBE deinterleaves/decodes). lc: LDU1 link control or null. */
        default void ldu(int nac, int duid, byte[][] imbe, LinkControl lc, EncryptionSync ess) {}
        default void hdu(int nac) {}
        /** TDULC link control, or null when its Reed-Solomon word did not check. {@link #terminator} still follows. */
        default void tdulc(int nac, LinkControl lc) {}
        default void terminator(int nac, int duid) {}
        /** A frame sync whose NID could not be decoded (a lost data unit). */
        default void nidError() {}
    }

    static final int[] IMBE_OFFSETS = {112, 256, 440, 624, 808, 992, 1176, 1360, 1536};
    static final int[] LC_OFFSETS = {400, 584, 768, 952, 1136, 1320};

    final Listener listener;
    public volatile int expectedNac = -1;     // -1 = accept any
    public volatile boolean enforceNac = false;
    /** The symbols come from the CQPSK demodulator (their levels are phases). */
    public boolean psk;
    /** Wrong signs among the 24 sync symbols with which a unit is still taken to be where it was expected (static: about 12). */
    static final int SYNC_SIGNS = 5;
    /** How well a NID must fit the received levels to be taken (1 = exactly, static: 0 +/- 0.13). */
    static final double NID_FIT = 0.5;
    /** Voice units in a row taken on their place alone. */
    static final int MOST_BLIND = 1;
    // The transmission as it goes on. Units follow each other without a gap, each starting on a multiple of 36 symbols, so
    // the next one's place is known even when its sync cannot be found.
    /** The unit before this one (its DUID), while this one is where it was expected; -1 = none. */
    private int runLast = -1;
    /**
     * The NAC of the last NID that could be corrected, and the one known for certain: the channel's own, or heard twice in a
     * row. -1 = none.
     */
    private int heardNac = -1, runNac = -1;
    /** Waiting for the end of the current unit's last 36 symbols. */
    private boolean closing;
    /** This unit's sync was not found by the demodulator: it is being read where it should be. */
    private boolean unseen;
    /** Voice units since the last one whose NID could be read, and: this unit has no readable NID. */
    private int blind;
    private boolean noNid;
    /** Voice frames are repaired from their signal levels before they are passed on. */
    private final SoftVoice softVoice = new SoftVoice();
    /** The voice frames of the last LDU as they were received, before any repair (for judging the signal). */
    public byte[][] received = new byte[0][];
    final byte[] bits = new byte[1800];
    final float[] levels = new float[900];
    int nbits, dibitIndex, need, duid, nac, blocks;
    byte[] pduHeader;
    /** Longest AMBTC accepted (TIA-102.AABC messages use 1 to 3 data blocks); also bounded by the frame buffer. */
    static final int AMBTC_MAX_BLOCKS = 3;
    boolean active;
    // statistics
    public volatile long tsbkOk, tsbkBad, nidOk, nidBad, frames, pduOk, pduBad;
    /** Running FEC statistics (bits checked / bits corrected by the NID BCH, TSBK trellis and LDU Hamming codes): a live
     *  bit-error-rate estimate used to compare demodulators. A failed NID counts as 16 errors in 64 bits. */
    public volatile long fecBits, fecErrors;
    final ReedSolomon rs2412 = new ReedSolomon(24, 12), rs2416 = new ReedSolomon(24, 16);

    public P25Framer(Listener l) { listener = l; }

    /** Stream gap: drops the frame being assembled. Returns true if it was a voice frame (LDU). */
    public boolean abort() {
        boolean voice = active && (duid == DUID_LDU1 || duid == DUID_LDU2);
        active = false;
        runLast = -1; closing = false;
        return voice;
    }

    @Override public void sync(float quality) {
        // where the last unit ended? (the demodulator's symbols may be one or two off here)
        boolean expected = active && (unseen && duid < 0 && nbits <= 52 || closing && dibitIndex % 36 >= 34);
        if (!expected) runLast = -1;
        closing = false;
        unseen = false;
        start();
    }

    /** The current unit is complete: the next one starts at the next multiple of 36 symbols. */
    private void unitEnd() {
        if (!active) return;
        runLast = duid;
        if (duid != DUID_HDU && duid != DUID_LDU1 && duid != DUID_LDU2 && duid != DUID_TSDU) { active = false; runLast = -1; return; }
        closing = true;
        if (dibitIndex % 36 == 0) expect();
    }

    /** Reads the next unit where it should be; if the demodulator finds its sync, {@link #sync} starts it again. */
    private void expect() {
        start();
        closing = false;
        unseen = true;
        dibitIndex = 0;
        nbits = 0;
    }

    private void start() {
        noNid = false;
        active = true;
        dibitIndex = 24;
        long fs = 0x5575F5FF77FFL;
        for (int i = 0; i < 48; i++) bits[i] = (byte) ((fs >> (47 - i)) & 1);
        nbits = 48;
        need = 112;
        blocks = 0;
        duid = -1;
        pduHeader = null;
    }

    @Override public void symbol(int dibit, float level) {
        if (!active) return;
        int idx = dibitIndex++;
        if (closing) { if (dibitIndex % 36 == 0) expect(); return; }
        if ((idx + 1) % 36 == 0) return; // status symbol
        levels[nbits >> 1] = level;
        bits[nbits++] = (byte) (dibit >> 1);
        bits[nbits++] = (byte) (dibit & 1);
        if (nbits >= need) complete();
        if (nbits >= bits.length - 2) active = false;
    }

    void complete() {
        if (duid < 0) { // NID
            long w = 0;
            for (int i = 48; i < 112; i++) w = (w << 1) | bits[i];
            int r = Fec.nidDecode(w, expectedNac, 9);
            int signs = 0;
            for (int k = 0; k < 24; k++) if ((levels[k] > 0) != ((0x5575F5FF77FFL >> (46 - 2 * k) & 3) == 1)) signs++;
            boolean seen = !unseen || signs <= SYNC_SIGNS;
            // without a sync, only the NAC heard so far is believed
            if (unseen && r >= 0 && r >> 12 != heardNac) r = -1;
            boolean corrected = r >= 0;
            if (r < 0) r = likelyNid(w, seen);
            if (r < 0 && voiceRun() && blind < MOST_BLIND) {
                // a fade over the sync and NID only: voice goes on as it was
                blind++;
                noNid = true;
                nidBad++; fecBits += 64; fecErrors += 16;
                duid = runLast == DUID_LDU1 ? DUID_LDU2 : DUID_LDU1;
                need = 1680;
                return;
            }
            if (r < 0 && unseen) { active = false; runLast = -1; return; }
            if (r < 0) { nidBad++; fecBits += 64; fecErrors += 16; active = false; listener.nidError(); return; }
            int data = r >>> 8;
            nac = data >> 4; duid = data & 0xf;
            if (corrected) {
                if (nac == heardNac || nac == expectedNac) runNac = nac;
                heardNac = nac;
            }
            blind = 0;
            if (enforceNac && expectedNac >= 0 && nac != expectedNac) { nidBad++; active = false; return; }
            nidOk++; frames++;
            fecBits += 64; fecErrors += r & 0xff;
            listener.nid(nac, duid, r & 0xff);
            switch (duid) {
                case DUID_TSDU -> need = 112 + 196;
                case DUID_LDU1, DUID_LDU2 -> need = 1680;
                case DUID_HDU -> need = 112 + 648;
                case DUID_TDU -> { listener.terminator(nac, duid); active = false; }
                case DUID_TDULC -> need = 112 + 288; // 12 Golay(24,12) words, status symbols already removed
                case DUID_PDU -> need = 112 + 196;   // header block first; AMBTC data blocks are added once it checks
                default -> active = false;
            }
            return;
        }
        switch (duid) {
            case DUID_TSDU -> {
                int[] err = new int[1];
                byte[] b = Fec.trellisDecode(bits, 112 + blocks * 196, err);
                fecBits += 196; fecErrors += Math.min(err[0], 98);
                if (b == null || !Fec.crc16Ok(b)) b = Fec.trellisDecodeSoft(levels, (112 + blocks * 196) / 2);
                blocks++;
                if (b == null || !Fec.crc16Ok(b)) {
                    tsbkBad++;
                    listener.tsbkError();
                    if (blocks < 3) need += 196; else unitEnd();
                    return;
                }
                tsbkOk++;
                Tsbk t = new Tsbk(b, nac);
                listener.tsbk(t);
                if (t.lastBlock || blocks >= 3) unitEnd(); else need += 196;
            }
            case DUID_LDU1, DUID_LDU2 -> { ldu(); unitEnd(); }
            case DUID_HDU -> { listener.hdu(nac); unitEnd(); }
            case DUID_TDULC -> { tdulc(); active = false; }
            case DUID_PDU -> pdu();
            default -> active = false;
        }
    }

    /** The last unit was part of a voice transmission, so another voice unit or its end follows. */
    private boolean voiceRun() { return runLast == DUID_HDU || runLast == DUID_LDU1 || runLast == DUID_LDU2; }

    private static final int[] AFTER_VOICE = {DUID_LDU1, DUID_LDU2, DUID_TDU, DUID_TDULC}, AFTER_TSDU = {DUID_TSDU, DUID_PDU},
            ANY_UNIT = {DUID_HDU, DUID_TDU, DUID_LDU1, DUID_TSDU, DUID_LDU2, DUID_PDU, DUID_TDULC};

    /**
     * The NID from how sure its bits are, for one that cannot be corrected: the NAC is known from before, and only a few kinds
     * of unit can follow the last one. As {@link Fec#nidDecode}.
     */
    private int likelyNid(long received, boolean seen) {
        int known = runNac >= 0 ? runNac : expectedNac;
        if (known < 1 || known > 4094) return -1;                                            // (a steady tone reads as 0 or 4095)
        double[] sure = new double[64];
        double all = 0;
        for (int s = 0; s < 32; s++) if (psk) SoftVoice.psk(levels[24 + s], sure, 2 * s); else SoftVoice.c4fm(levels[24 + s], sure, 2 * s);
        for (double v : sure) all += Math.abs(v);
        int best = -1;
        double fit = 0;
        for (int d : voiceRun() ? AFTER_VOICE : runLast == DUID_TSDU ? AFTER_TSDU : ANY_UNIT) {
            long w = Fec.nidEncode(known << 4 | d);
            double s = 0;
            for (int k = 0; k < 64; k++) s += (w >> (63 - k) & 1) != 0 ? sure[k] : -sure[k];
            s /= Math.max(all, 1e-9);
            if (s > fit) { fit = s; best = (known << 4 | d) << 8 | Long.bitCount(received ^ w); }
        }
        return fit >= (seen ? NID_FIT : NID_FIT + 0.1) ? best : -1;
    }

    /** Decodes one 1/2-rate trellis block at a status-free bit offset (hard decision, then soft), or null. errOut[0] = hard metric. */
    byte[] halfRateBlock(int off, int[] errOut) {
        byte[] b = Fec.trellisDecode(bits, off, errOut);
        fecBits += 196; fecErrors += Math.min(errOut[0], 98);
        return b;
    }

    /**
     * PDU: the header block must pass its CRC-CCITT. A data packet is reported by its header only. An AMBTC's data blocks
     * are collected and checked with the CRC-32; when that check fails the message is still accepted if every block
     * decoded without a single corrected bit (the trellis code then leaves essentially no doubt).
     */
    void pdu() {
        int[] err = new int[1];
        if (pduHeader == null) {
            byte[] h = halfRateBlock(112, err);
            if (h == null || !Fec.crc16Ok(h)) h = Fec.trellisDecodeSoft(levels, 112 / 2);
            if (h == null || !Fec.crc16Ok(h)) { pduBad++; active = false; return; }
            Pdu head = new Pdu(h, null, nac);
            int n = head.blocksToFollow();
            if (!head.ambtc() || n == 0) { pduOk++; listener.pdu(head); active = false; return; }
            if (n > AMBTC_MAX_BLOCKS) { pduBad++; active = false; return; }
            pduHeader = h;
            blocks = n;
            need = 112 + 196 * (1 + n);
            return;
        }
        byte[] hard = new byte[12 * blocks], soft = new byte[12 * blocks];
        boolean clean = true;
        for (int k = 0; k < blocks; k++) {
            int off = 112 + 196 * (1 + k);
            byte[] b = halfRateBlock(off, err);
            byte[] s = b != null && err[0] == 0 ? b : Fec.trellisDecodeSoft(levels, off / 2);
            if (b == null || err[0] != 0) clean = false;
            System.arraycopy(b != null ? b : s, 0, hard, 12 * k, 12);
            System.arraycopy(s, 0, soft, 12 * k, 12);
        }
        active = false;
        byte[] data = Pdu.crc32Ok(hard) || clean ? hard : Pdu.crc32Ok(soft) ? soft : null;
        if (data == null) { pduBad++; return; }
        pduOk++;
        listener.pdu(new Pdu(pduHeader, data, nac));
    }

    void ldu() {
        // taken on its place alone, and static: the transmission has ended
        if (noNid && (psk ? SoftVoice.pskSpread(levels, 56, 784) > SoftVoice.PSK_STATIC : SoftVoice.c4fmSpread(levels, 56, 784) > SoftVoice.C4FM_STATIC)) {
            runLast = -1; active = false;
            return;
        }
        byte[][] frames = new byte[9][], raw = new byte[9][18];
        double[] sure = new double[144];
        for (int f = 0; f < 9; f++) {
            int o = IMBE_OFFSETS[f];
            for (int i = 0; i < 144; i++) if (bits[o + i] != 0) raw[f][i >> 3] |= (byte) (0x80 >> (i & 7));
            for (int i = 0; i < 144; i += 2) if (psk) SoftVoice.psk(levels[(o + i) / 2], sure, i); else SoftVoice.c4fm(levels[(o + i) / 2], sure, i);
            frames[f] = softVoice.repair(raw[f], sure);
        }
        received = raw;
        int[] hex = new int[24];
        int[] e = new int[1];
        int w = 0;
        for (int g = 0; g < 6; g++) for (int j = 0; j < 4; j++) {
            int o = LC_OFFSETS[g] + j * 10, cw = 0;
            for (int i = 0; i < 10; i++) cw = (cw << 1) | bits[o + i];
            hex[w++] = Fec.hamming10Decode(cw, e);
            fecErrors += e[0];
        }
        fecBits += 240;
        LinkControl lc = null;
        EncryptionSync ess = null;
        if (duid == DUID_LDU1) {
            int[] c = hex.clone();
            if (!noNid && rs2412.decode(c) >= 0) lc = new LinkControl(c);
        } else {
            int[] c = hex.clone();
            if (!noNid && rs2416.decode(c) >= 0) ess = new EncryptionSync(c);
        }
        listener.ldu(nac, duid, frames, lc, ess);
    }

    /** TDULC: 12 sequential Golay(24,12) words. A failed Golay word keeps its raw data bits; the RS word still has to check. */
    void tdulc() {
        int[] hex = new int[24];
        int[] err = new int[1];
        for (int w = 0; w < 12; w++) {
            int cw = 0, o = 112 + w * 24;
            for (int i = 0; i < 24; i++) cw = (cw << 1) | bits[o + i];
            int data = Fec.golay24Decode(cw, err);
            fecBits += 24;
            if (err[0] >= 0) fecErrors += err[0];
            hex[w * 2] = (data >>> 6) & 0x3f;
            hex[w * 2 + 1] = data & 0x3f;
        }
        int[] c = hex.clone();
        LinkControl lc = rs2412.decode(c) >= 0 ? new LinkControl(c) : null;
        listener.tdulc(nac, lc);
        listener.terminator(nac, duid);
    }

    /** Packs hexbits (6 bits each) into bytes, MSB first. */
    static byte[] pack(int[] hex, int count) {
        byte[] b = new byte[(count * 6 + 7) / 8];
        for (int i = 0; i < count * 6; i++) if (((hex[i / 6] >> (5 - i % 6)) & 1) != 0) b[i >> 3] |= (byte) (0x80 >> (i & 7));
        return b;
    }

    /** LDU1 link control word (72 bits). */
    public static final class LinkControl {
        public final byte[] b;
        public final int lcf, mfid;
        public LinkControl(int[] hex) { b = pack(hex, 12); lcf = b[0] & 0xff; mfid = b[1] & 0xff; }
        int u(int i) { return b[i] & 0xff; }
        public int opcode() { return lcf & 0x3f; }
        public boolean isProtected() { return (lcf & 0x80) != 0; }
        public boolean isGroupVoice() { return opcode() == 0 && mfid == 0 || opcode() == 0 && mfid == 0x90; }
        public boolean isUnitToUnit() { return opcode() == 3 && mfid == 0; }
        /**
         * Standard format bit (LCF bit 6, TIA-102.AABF): set, the word has no MFID octet (implicit MFID 0x00) and octets
         * 1-8 are all message fields.
         */
        public boolean implicitMfid() { return (lcf & 0x40) != 0; }
        boolean standardMessage() { return implicitMfid() || mfid == 0x00; }
        /**
         * Group Voice Channel Update (LCO 0x02, implicit MFID): the site's other active group calls, sent on a voice
         * channel: Channel A, Group A, Channel B, Group B. A channel of 0 means the pair is unused.
         */
        public boolean isGroupUpdate() { return (lcf & 0x7f) == 0x42; }
        public int updateChannel(int pair) { return pair == 0 ? (u(1) << 8) | u(2) : (u(5) << 8) | u(6); }
        public int updateGroup(int pair) { return pair == 0 ? (u(3) << 8) | u(4) : (u(7) << 8) | u(8); }
        /** Telephone Interconnect Voice Channel User (LCO 0x06): service options in octet 2, the unit in octets 6-8. */
        public boolean isTelephone() { return opcode() == 0x06 && standardMessage(); }
        /** Call Termination / Cancellation (LCO 0x0F): the unit (LLID) in octets 6-8. */
        public boolean isCallTermination() { return opcode() == 0x0F && standardMessage(); }
        public int serviceOptions() { return u(2); }
        public boolean emergency() { return (u(2) & 0x80) != 0; }
        public boolean encrypted() { return (u(2) & 0x40) != 0; }
        public int talkgroup() { return (u(4) << 8) | u(5); }
        public int target() { return (u(3) << 16) | (u(4) << 8) | u(5); }
        public int source() { return (u(6) << 16) | (u(7) << 8) | u(8); }
        /** Seven ASCII characters in the P25 FDMA User Alias Part A/B link-control messages, or empty otherwise. */
        public String userAliasPart() {
            int op = opcode();
            if (mfid != 0xA4 || (op < 0x32 || op > 0x35) || (lcf & 0xC0) != 0) return "";
            StringBuilder s = new StringBuilder(7);
            for (int i = 2; i <= 8; i++) {
                int ch = u(i);
                if (ch == 0) break;
                if (ch < 0x20 || ch > 0x7e) return "";
                s.append((char) ch);
            }
            return s.toString();
        }
        public String toString() {
            if (isGroupVoice()) return "LC GROUP VOICE TG:" + talkgroup() + " SRC:" + source() + (encrypted() ? " ENCRYPTED" : "") + (emergency() ? " EMERGENCY" : "");
            if (isUnitToUnit()) return "LC UNIT-TO-UNIT TO:" + target() + " SRC:" + source() + (encrypted() ? " ENCRYPTED" : "") + (emergency() ? " EMERGENCY" : "");
            if (isGroupUpdate()) {
                String t = "LC GROUP VOICE UPDATE TG:" + updateGroup(0) + " CH:" + (updateChannel(0) >> 12) + "-" + (updateChannel(0) & 0xfff);
                if (updateChannel(1) != 0 && (updateGroup(1) != updateGroup(0) || updateChannel(1) != updateChannel(0)))
                    t += " | TG:" + updateGroup(1) + " CH:" + (updateChannel(1) >> 12) + "-" + (updateChannel(1) & 0xfff);
                return t;
            }
            if (isTelephone()) return "LC TELEPHONE INTERCONNECT UNIT:" + source() + (encrypted() ? " ENCRYPTED" : "") + (emergency() ? " EMERGENCY" : "");
            if (isCallTermination()) return "LC CALL TERMINATION UNIT:" + source();
            return String.format("LC LCF:%02X MFID:%02X", lcf, mfid);
        }
    }

    /** LDU2 encryption sync: message indicator (72), algorithm id (8), key id (16). */
    public static final class EncryptionSync {
        public final byte[] b;
        public EncryptionSync(int[] hex) { b = pack(hex, 16); }
        public int algorithm() { return b[9] & 0xff; }
        public int keyId() { return ((b[10] & 0xff) << 8) | (b[11] & 0xff); }
        /** 0x80 = unencrypted; 0x00 is also seen from some radios when idle. */
        public boolean encrypted() { int a = algorithm(); return a != 0x80 && a != 0x00; }
        public String algorithmName() {
            return switch (algorithm()) {
                case 0x80 -> "CLEAR"; case 0x81 -> "DES-OFB"; case 0x83 -> "3DES"; case 0x84 -> "AES-256"; case 0x85 -> "AES-128";
                case 0xAA -> "ADP/RC4"; case 0x9F -> "DES-XL"; case 0x01, 0x02, 0x03, 0x04, 0x05 -> "TYPE-1/2"; default -> String.format("ALG %02X", algorithm());
            };
        }
    }

    // ---------------------------------------------------------------- test-signal helpers (encoder side)
    /** Builds the dibits of a complete frame from its status-free bit vector (sync+NID+body), inserting status symbols. */
    public static int[] toDibitsWithStatus(byte[] clean, int nClean, int statusDibit) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        int ci = 0, idx = 0;
        while (ci < nClean) {
            if ((idx + 1) % 36 == 0) out.add(statusDibit);
            else { int hi = clean[ci++], lo = ci < nClean ? clean[ci++] : 0; out.add((hi << 1) | lo); }
            idx++;
        }
        while ((idx) % 36 != 0) { out.add((idx + 1) % 36 == 0 ? statusDibit : 0); idx++; } // pad to the next status boundary
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    public static byte[] header(int nac, int duid) {
        byte[] b = new byte[1800];
        long fs = 0x5575F5FF77FFL;
        for (int i = 0; i < 48; i++) b[i] = (byte) ((fs >> (47 - i)) & 1);
        long nid = Fec.nidEncode((nac << 4) | duid);
        for (int i = 0; i < 64; i++) b[48 + i] = (byte) ((nid >>> (63 - i)) & 1);
        return b;
    }

    /** TSDU frame (1..3 TSBKs; the last-block flag is set on the final one and CRCs are filled in). */
    public static int[] buildTsdu(int nac, byte[]... tsbks) {
        byte[] b = header(nac, DUID_TSDU);
        int n = 112;
        for (int i = 0; i < tsbks.length; i++) {
            byte[] t = tsbks[i].clone();
            if (i == tsbks.length - 1) t[0] |= (byte) 0x80; else t[0] &= 0x7f;
            Fec.crc16Fill(t);
            byte[] enc = Fec.trellisEncode(t);
            System.arraycopy(enc, 0, b, n, 196);
            n += 196;
        }
        return toDibitsWithStatus(b, n, 2);
    }

    /** LDU1/LDU2 frame with the given 9 IMBE frames (18 bytes each) and 12 (LC) or 16 (ESS) data hexbits. */
    public static int[] buildLdu(int nac, int duid, byte[][] imbe, int[] dataHex) {
        byte[] b = header(nac, duid);
        for (int f = 0; f < 9; f++) for (int i = 0; i < 144; i++) b[IMBE_OFFSETS[f] + i] = (byte) ((imbe[f][i >> 3] >> (7 - (i & 7))) & 1);
        int[] cw = (duid == DUID_LDU1 ? new ReedSolomon(24, 12) : new ReedSolomon(24, 16)).encode(dataHex);
        int w = 0;
        for (int g = 0; g < 6; g++) for (int j = 0; j < 4; j++) {
            int h = Fec.hamming10Encode(cw[w++]);
            for (int i = 0; i < 10; i++) b[LC_OFFSETS[g] + j * 10 + i] = (byte) ((h >> (9 - i)) & 1);
        }
        return toDibitsWithStatus(b, 1680, 2);
    }

    /** PDU frame: a 12-octet header (its CRC is filled in) and 12-octet 1/2-rate data blocks (sent as given). */
    public static int[] buildPdu(int nac, byte[] header12, byte[]... blocks12) {
        byte[] b = header(nac, DUID_PDU);
        byte[] h = header12.clone();
        Fec.crc16Fill(h);
        System.arraycopy(Fec.trellisEncode(h), 0, b, 112, 196);
        int n = 112 + 196;
        for (byte[] blk : blocks12) { System.arraycopy(Fec.trellisEncode(blk), 0, b, n, 196); n += 196; }
        return toDibitsWithStatus(b, n, 2);
    }

    public static int[] buildTdu(int nac) {
        byte[] b = header(nac, DUID_TDU);
        return toDibitsWithStatus(b, 112 + 28, 2);
    }

    /** TDULC whose 9-byte link-control word is protected by RS(24,12) and 12 sequential Golay(24,12) words. */
    public static int[] buildTdulc(int nac, byte[] lc9) {
        byte[] b = header(nac, DUID_TDULC);
        int[] cw = new ReedSolomon(24, 12).encode(hexbits(lc9, 12));
        int n = 112;
        for (int i = 0; i < 12; i++) {
            int g = Fec.golay24Encode((cw[i * 2] << 6) | cw[i * 2 + 1]);
            for (int bit = 0; bit < 24; bit++) b[n++] = (byte) ((g >>> (23 - bit)) & 1);
        }
        return toDibitsWithStatus(b, n, 2);
    }

    /** Splits bytes into hexbits (MSB first). */
    public static int[] hexbits(byte[] b, int count) {
        int[] h = new int[count];
        for (int i = 0; i < count * 6; i++) if (((b[i >> 3] >> (7 - (i & 7))) & 1) != 0) h[i / 6] |= 1 << (5 - i % 6);
        return h;
    }
}
