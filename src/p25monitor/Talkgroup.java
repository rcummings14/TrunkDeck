package p25monitor;

/** One talkgroup row. On DMR the row can cover every ID from {@link #decimal} through {@link #rangeEnd}. */
public class Talkgroup {
    public int decimal;
    /** Last ID of an inclusive DMR range, or 0 when this row is one ID. */
    public int rangeEnd;
    public String alphaTag = "";
    public String mode = "";        // D, DE, E, T, A ... (RadioReference mode)
    public String description = "";
    public String tag = "";         // service tag e.g. Law Dispatch
    public String category = "";    // group / agency
    public boolean favorite;
    public boolean muted;           // not followed, not played
    /** Muted from the Display only touch button. Cleared if unmuted anywhere else. */
    public boolean touchMuted;
    /** Live text colour as #RRGGBB, or blank to keep the display theme. Shared with the other sites of this system. */
    public String color = "";
    public boolean record;
    public int priority = 100;
    /** Names of streams (Broadcastify Calls / OpenMHz / Feeds / Icecast) this talkgroup is sent to. */
    public java.util.TreeSet<String> streams = new java.util.TreeSet<>();      // priority: 1 = highest .. 100 = lowest (speaker priority)
    // runtime only
    public long lastHeard;
    public int calls;

    /** A copy (the engine works on copies: the UI may edit the originals at any time). */
    public Talkgroup copy() {
        Talkgroup t = new Talkgroup();
        t.decimal = decimal; t.rangeEnd = rangeEnd; t.alphaTag = alphaTag; t.mode = mode; t.description = description; t.tag = tag; t.category = category;
        t.favorite = favorite; t.muted = muted; t.touchMuted = touchMuted; t.record = record; t.priority = priority;
        t.color = color;
        t.streams = new java.util.TreeSet<>(streams);
        t.lastHeard = lastHeard; t.calls = calls;
        return t;
    }

    public String hex() { return Integer.toHexString(decimal).toUpperCase(); }

    /** RadioReference modes: D, T, A = clear; DE/TE = always encrypted; De/Te = sometimes encrypted. */
    public boolean isEncrypted() { return mode != null && mode.trim().endsWith("E"); }
    public boolean isSometimesEncrypted() { return mode != null && mode.trim().endsWith("e"); }

    public String displayName() {
        if (alphaTag != null && !alphaTag.isBlank()) return alphaTag;
        if (description != null && !description.isBlank()) return description;
        return "TG " + idText();
    }

    /** True when this row covers every ID from {@link #decimal} through {@link #rangeEnd}. */
    public boolean isRange() { return rangeEnd > decimal && rangeEnd <= 0xFFFFFF; }

    /** True when {@code id} is inside this range. A single ID covers nothing but itself, and that match is exact. */
    public boolean covers(int id) { return isRange() && id >= decimal && id <= rangeEnd; }

    /** {@code 100}, or {@code 100-199} for a range. */
    public String idText() { return isRange() ? decimal + "-" + rangeEnd : String.valueOf(decimal); }

    /** True when the text has two numbers joined by a hyphen, dash, or {@code ..}. */
    public static boolean looksLikeRange(String raw) {
        if (raw == null) return false;
        String s = raw.trim().replace(",", "").replace(" ", "").replace('\u2013', '-').replace('\u2014', '-').replace("..", "-");
        int i = s.indexOf('-');
        return i > 0 && i < s.length() - 1;
    }

    /**
     * One ID, or an inclusive span. Accepts {@code 100}, {@code 100-199}, an en dash, an em dash, or {@code 100..199}.
     * Commas and spaces are ignored. A reversed pair is swapped. The end is 0 when the row is one ID.
     *
     * @return {@code {start, end}}
     */
    public static int[] parseSpan(String raw) {
        if (raw == null) throw new IllegalArgumentException("That is not a number.");
        String s = raw.trim().replace(",", "").replace(" ", "").replace('\u2013', '-').replace('\u2014', '-').replace("..", "-");
        if (s.isEmpty()) throw new IllegalArgumentException("That is not a number.");
        String[] parts = s.split("-", -1);
        if (parts.length > 2) throw new IllegalArgumentException("That is not a talkgroup range.");
        int start, end = 0;
        try {
            if (parts.length == 1) start = Integer.parseInt(parts[0]);
            else {
                if (parts[0].isEmpty() || parts[1].isEmpty()) throw new IllegalArgumentException("That is not a talkgroup range.");
                start = Integer.parseInt(parts[0]);
                end = Integer.parseInt(parts[1]);
            }
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("That is not a number.");
        }
        if (start < 1 || start > 0xFFFFFF || (parts.length == 2 && (end < 1 || end > 0xFFFFFF)))
            throw new IllegalArgumentException("Talkgroup IDs run from 1 to 16777215.");
        if (parts.length == 2 && end < start) { int swap = start; start = end; end = swap; }
        if (end == start) end = 0;
        return new int[]{start, end};
    }

    /** The range with the smallest span that contains {@code id}. An equal span keeps the earlier row. */
    public static Talkgroup narrowestRange(Iterable<Talkgroup> rows, int id) {
        Talkgroup best = null;
        int bestSpan = Integer.MAX_VALUE;
        if (rows == null) return null;
        for (Talkgroup t : rows) {
            if (t == null || !t.covers(id)) continue;
            int span = t.rangeEnd - t.decimal;
            if (span < bestSpan) { bestSpan = span; best = t; }
        }
        return best;
    }
}
