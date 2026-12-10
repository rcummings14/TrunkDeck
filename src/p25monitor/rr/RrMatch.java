package p25monitor.rr;

import p25monitor.RadioSystem;
import p25monitor.rr.RrModel.*;

import java.util.*;

/**
 * Finds the RadioReference system and site of a control channel the system finder heard, so it can be set up in one
 * step. P25 and Motorola Type II systems are looked up by the system ID they broadcast (checked against the WACN and
 * the site's frequencies); any kind, EDACS / DMR / NXDN included, by its frequency among the systems of the user's
 * county.
 */
public final class RrMatch {
    private RrMatch() {}

    /** What the finder heard on one control channel. Unknown numbers are -1. */
    public record Heard(String kind, double mhz, int sysId, long wacn, int rfss, int site, int type2SysId) {
        boolean p25() { return kind.startsWith("P25"); }
    }

    /** A RadioReference system and the site whose control channel was heard, with why it matched. */
    public record Match(TrsDetails system, Site site, List<Site> allSites, String why, int score) {
        public String describe() { return system.name() + (site == null ? "" : " - " + (site.descr().isBlank() ? "site " + site.label() : site.descr() + " (" + site.label() + ")")); }
    }

    /** Frequencies closer than this are the same channel (RadioReference lists 4 decimals). */
    static final double SAME_MHZ = 0.0007;

    /**
     * The best match, or null. {@code ctid}: the user's county (0 = unknown), searched when the system ID finds
     * nothing or the kind has no ID to search by.
     */
    public static Match find(RrSoap rr, Heard h, int ctid) throws RrException {
        Map<Integer, Match> tried = new HashMap<>();
        String id = h.p25() && h.sysId() >= 0 ? String.format(Locale.ROOT, "%03X", h.sysId())
                : h.kind().equals("TYPE2") && h.type2SysId() >= 0 ? String.format(Locale.ROOT, "%04X", h.type2SysId()) : null;
        Match best = null;
        if (id != null) for (TrsRef r : rr.getTrsBySysid(id)) best = better(best, consider(rr, r.sid(), h, tried));
        if ((best == null || best.site() == null) && ctid > 0)
            for (TrsRef r : rr.getCountyInfo(ctid).systems()) best = better(best, consider(rr, r.sid(), h, tried));
        return best != null && best.score() >= 3 ? best : null;
    }

    static Match better(Match a, Match b) { return b == null ? a : a == null || b.score() > a.score() ? b : a; }

    /** Scores one system against what was heard: same system ID (+WACN), the heard frequency at one of its sites. */
    static Match consider(RrSoap rr, int sid, Heard h, Map<Integer, Match> tried) throws RrException {
        if (tried.containsKey(sid)) return null;
        tried.put(sid, null);
        TrsDetails d = rr.getTrsDetails(sid);
        List<Site> sites = rr.getTrsSites(sid);
        int score = 0;
        List<String> why = new ArrayList<>();
        int want = h.p25() ? h.sysId() : h.kind().equals("TYPE2") ? h.type2SysId() : -1;
        if (want >= 0) for (Sysid s : d.sysids()) {
            if (hex(s.sysid()) != want) continue;
            boolean wacnOk = h.p25() && h.wacn() >= 0 && hex(s.wacn()) == h.wacn();
            score += wacnOk ? 4 : 2;
            why.add(wacnOk ? "system ID and WACN" : "system ID");
            break;
        }
        Site at = null;
        for (Site s : sites) for (SiteFreq f : s.freqs()) if (Math.abs(f.mhz() - h.mhz()) < SAME_MHZ && (at == null || f.control())) at = s;
        if (at != null) { score += 3; why.add("frequency " + String.format(Locale.ROOT, "%.4f", h.mhz()) + " at this site"); }
        else if (h.p25() && h.rfss() >= 0) for (Site s : sites) if (s.rfss() == h.rfss() && s.siteNumber() == h.site()) { at = s; score += 2; why.add("RFSS / site number"); }
        if (score == 0) return null;
        Match m = new Match(d, at, sites, String.join(", ", why), score);
        tried.put(sid, m);
        return m;
    }

    /** RadioReference hex fields ("3c7", "BEE00"), -1 if blank or not hex. */
    static long hex(String s) {
        try { return s == null || s.isBlank() ? -1 : Long.parseLong(s.trim(), 16); } catch (NumberFormatException e) { return -1; }
    }

    /**
     * A new TrunkDeck system for the match: the heard site (or all sites when the site is unknown) and the talkgroups
     * the import would tick by default, as Set up from RadioReference makes it.
     */
    public static RadioSystem build(RrSoap rr, Match m) throws RrException {
        int sid = m.system().sid();
        RrImport.Fetched f = new RrImport.Fetched(m.system(), m.allSites(), rr.getTrsTalkgroupCats(sid), rr.getTrsTalkgroups(sid));
        List<Site> sites = m.site() == null ? m.allSites() : List.of(m.site());
        return RrImport.build(f, sites, RrImport.defaultSelection(f.talkgroups()), null);
    }
}
