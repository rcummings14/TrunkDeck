package p25monitor.nativeengine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Talkgroup hit counts for one engine run.
 * A hit is one decoded transmission. The decoder decides which id or channel name counts; this class only stores them.
 * Callers that already hold the engine lock take this lock second, and never while holding {@link FrequencyLog}.
 */
final class TalkgroupLog {
    private final LinkedHashMap<String, NativeEngine.TalkgroupHit> rows = new LinkedHashMap<>();

    synchronized void reset() { rows.clear(); }

    /** {@code id} 0 is a real talkgroup for the callers that pass it. A negative id is not stored here. */
    synchronized void noteId(int id) {
        if (id < 0) return;
        String key = "id:" + id;
        NativeEngine.TalkgroupHit cur = rows.get(key);
        rows.put(key, new NativeEngine.TalkgroupHit(id, cur == null || cur.label() == null ? "" : cur.label(),
                cur == null ? 1 : cur.hits() + 1));
    }

    /** Channel-name row. Blank names are ignored; the decoder also skips frequency labels and private calls. */
    synchronized void noteName(String label) {
        if (label == null || label.isBlank()) return;
        String key = "name:" + label;
        NativeEngine.TalkgroupHit cur = rows.get(key);
        rows.put(key, new NativeEngine.TalkgroupHit(-1, label, cur == null ? 1 : cur.hits() + 1));
    }

    synchronized List<NativeEngine.TalkgroupHit> snapshot() {
        List<NativeEngine.TalkgroupHit> out = new ArrayList<>(rows.size());
        for (NativeEngine.TalkgroupHit h : rows.values())
            out.add(new NativeEngine.TalkgroupHit(h.id(), h.label(), h.hits()));
        return out;
    }
}
