package p25monitor;

/** One call or event reported by the engine (shown in the live call log). */
public class CallEvent {
    public String timestamp = "", protocol = "", event = "", from = "", to = "", channel = "", details = "", eventId = "";
    /** Fusion: the callsign, and the radio's own ID when it sends one ("KD8ABC  ID A1b2C"). "" on other systems. */
    public String caller = "";
    public double frequencyMHz;
    public long durationMs;
    /** Average signal level while voice was heard (dB, as in the active calls list), NaN if never measured. */
    public double levelDb = Double.NaN;
    /** Average corrected bits per voice frame, NaN when no voice frames were decoded. */
    public double bitsPerFrame = Double.NaN;
    public int talkgroup = -1;
    public int radioId = -1;
    public String timeslot = "";
    /** A call that is listed but not the one on the speaker (it may still be decoded and recorded). */
    public boolean background;
    public long receivedAt = System.currentTimeMillis();
    /** Set when the engine ends the call (its length and level are final). */
    public volatile boolean ended;
    /** Already written to the daily call history (Monitor page). */
    public boolean historySaved;

    public boolean isEncrypted() { return event.toLowerCase().contains("encrypt") || details.toUpperCase().contains("ENCRYPT"); }
    public boolean isEmergency() { return event.toUpperCase().contains("EMERGENCY") || details.toUpperCase().contains("EMERGENCY"); }
    public boolean isVoiceCall() {
        String l = event.toLowerCase();
        return l.contains("call") && !l.contains("data") && !l.contains("alert") && !l.contains("no tuner") && !l.contains("timeout");
    }
    /**
     * Show talkgroups is off on a P25, DMR or NXDN conventional system: the call is named by its channel and has no
     * talkgroup. Analog FM is always named by its channel and is checked on its own.
     */
    public boolean namedByChannel() {
        return talkgroup < 0 && ("APCO-25".equals(protocol) || "DMR".equals(protocol) || "NXDN".equals(protocol));
    }
    /**
     * True if this call goes on the big display the moment it starts. A call in the background waits until it is heard
     * on the speaker. An emergency is shown at once, except while calls are queued: there the display names only what is playing.
     */
    public boolean showsAtStart(boolean queue) {
        if (!isVoiceCall()) return isEmergency();
        return !background || (isEmergency() && !queue);
    }
    /** The caller when the radio has no number: a Fusion caller, else {@link #from}. */
    public String callerText() { return caller.isEmpty() ? from : caller; }
    public boolean isNoTuner() { return event.toLowerCase().contains("no tuner"); }
}
