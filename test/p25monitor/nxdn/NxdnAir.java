package p25monitor.nxdn;

import java.util.*;

/** Made-up NXDN48 transmissions as 48 kHz I/Q, for engine tests on simulated receivers. */
public final class NxdnAir {
    private NxdnAir() {}

    /** A control channel: every 4th frame assigns {@code tg} to {@code channel} (none if tg is 0), the rest is service information. */
    public static float[][] control(int frames, int tg, int src, int channel, int damageEvery) {
        List<boolean[]> out = new ArrayList<>();
        for (int k = 0; k < frames; k++) {
            boolean asg = tg > 0 && k % 4 == 0;
            boolean[] l3 = asg ? NxdnMessage.call(144, k == 0 ? NxdnMessage.VCALL_ASSGN : NxdnMessage.VCALL_ASSGN_DUP, 0, NxdnMessage.CT_GROUP_CONFERENCE, src, tg)
                    : NxdnMessage.call(144, NxdnMessage.SRV_INFO, 0, 0, 0, 0);
            if (asg) NxdnCoding.write(l3, 62, channel, 10);
            boolean[] cac = new boolean[155];
            NxdnCoding.write(cac, 2, 9, 6);
            System.arraycopy(l3, 0, cac, 8, 144);
            boolean[] f = NxdnFrame.buildControl(cac);
            if (damageEvery > 0 && k % damageEvery == damageEvery - 1) for (int i = 40; i < 300; i += 3) f[i] = !f[i];
            out.add(f);
        }
        return signal(out);
    }

    /** One call: header, {@code superframes} x 320 ms of voice, release. */
    public static float[][] call(int tg, int src, int superframes) {
        byte[][] vf = new byte[4][];
        for (int k = 0; k < 4; k++) vf[k] = p25monitor.dmr.DmrAmbe.SILENCE.clone();
        List<boolean[]> out = new ArrayList<>();
        boolean[] head = NxdnMessage.call(80, NxdnMessage.VCALL, 0, NxdnMessage.CT_GROUP_CONFERENCE, src, tg);
        boolean[] slow = NxdnMessage.call(72, NxdnMessage.VCALL, 0, NxdnMessage.CT_GROUP_CONFERENCE, src, tg);
        boolean[] rel = NxdnMessage.call(80, NxdnMessage.TX_REL, 0, NxdnMessage.CT_GROUP_CONFERENCE, src, tg);
        for (int k = 0; k < 2; k++) out.add(NxdnFrame.buildTraffic(0x31, NxdnFrame.sacch(0, 9, null), head, head, null));
        for (int s = 0; s < superframes; s++) for (int k = 0; k < 4; k++)
            out.add(NxdnFrame.buildTraffic(0x37, NxdnFrame.sacch(3 - k, 9, Arrays.copyOfRange(slow, 18 * k, 18 * k + 18)), null, null, vf));
        for (int k = 0; k < 2; k++) out.add(NxdnFrame.buildTraffic(0x31, NxdnFrame.sacch(0, 9, null), rel, rel, null));
        return signal(out);
    }

    private static float[][] signal(List<boolean[]> frames) {
        List<Integer> ds = new ArrayList<>();
        for (boolean[] f : frames) for (int d : NxdnSignal.burst(f)) ds.add(d);
        return NxdnDecoderTests.modulate(ds.stream().mapToInt(Integer::intValue).toArray(), 2400, true, 0, 0.1, 0);
    }
}
