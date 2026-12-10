package p25monitor.rr;

import p25monitor.RadioSystem;

/** Matching a control channel the system finder heard to its RadioReference system and site (against the mock service). */
public final class RrMatchTests {
    static int pass, fail;
    static void check(boolean ok, String what) { if (ok) pass++; else fail++; System.out.println((ok ? "  ok    " : "  FAIL  ") + what); }

    public static void main(String[] a) {
        try { run(); } catch (Throwable t) { t.printStackTrace(); fail++; }
        System.out.println("RrMatchTests: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static void run() throws Exception {
        try (MockRr m = new MockRr()) {
            RrSoap rr = RrTests.client(m, MockRr.KEY, MockRr.USER, MockRr.PASS);
            // P25 by system ID + WACN, site by the heard frequency
            RrMatch.Match x = RrMatch.find(rr, new RrMatch.Heard("P25", 853.1125, 0x3C7, 0xA1B2CL, 1, 2, -1), 0);
            check(x != null && x.system().sid() == MockRr.DEMO_SID && x.site() != null && x.site().descr().equals("Demo South"),
                    "P25 system ID 3C7 at 853.1125: " + (x == null ? "-" : x.describe() + " (" + x.why() + ")"));
            check(x != null && x.why().contains("WACN"), "the WACN is checked too");
            // a frequency RadioReference doesn't list: the site comes from RFSS / site number
            x = RrMatch.find(rr, new RrMatch.Heard("P25", 860.0, 0x3C7, 0xA1B2CL, 1, 2, -1), 0);
            check(x != null && x.site() != null && x.site().siteNumber() == 2, "unlisted frequency: site from RFSS 1 site 2 (" + (x == null ? "-" : x.describe()) + ")");
            // no system ID to search by (DMR, EDACS...): the county's systems, by frequency
            x = RrMatch.find(rr, new RrMatch.Heard("DMR", 772.0063, -1, -1, -1, -1, -1), 9102);
            check(x != null && x.system().sid() == MockRr.SMALL_SID, "by frequency among the county's systems: " + (x == null ? "-" : x.describe()));
            check(RrMatch.find(rr, new RrMatch.Heard("DMR", 772.0063, -1, -1, -1, -1, -1), 0) == null, "no county and no ID: nothing to search, no guess");
            check(RrMatch.find(rr, new RrMatch.Heard("P25", 100.0, 0x999, -1, -1, -1, -1), 9101) == null, "an unknown system: no match");
            // set it up
            x = RrMatch.find(rr, new RrMatch.Heard("P25", 853.1125, 0x3C7, 0xA1B2CL, 1, 2, -1), 0);
            RadioSystem s = RrMatch.build(rr, x);
            check(s.name.contains("Demo South") && s.controlChannelsMHz.contains(853.1125) && !s.talkgroups.isEmpty(),
                    "creates the system: " + s.name + ", control " + s.controlChannelsMHz + ", " + s.talkgroups.size() + " talkgroups");
        }
    }
}
