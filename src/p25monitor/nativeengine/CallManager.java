package p25monitor.nativeengine;

import p25monitor.CallEvent;
import p25monitor.ListenMode;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Call lifecycle and the tuner pool. Every eligible grant (Phase 1, or one Phase 2 time slot) is decoded if any tuner's usable window covers its
 * frequency, each with its own channel decoder and voice codec. A grant outside all windows takes a roaming tuner that
 * carries no active call (it is retuned to cover the new call plus as much recent channel usage as possible); a tuner
 * with an active call is never moved. Calls that cannot get a tuner wait (highest priority, then newest, first when a
 * tuner frees up) and are logged as MISSED with the reason if they end before that.
 */
final class CallManager {
    final NativeEngine e;
    CallManager(NativeEngine e) { this.e = e; }

    /** Calls decoded at the same time: Settings "native.maxCalls", else the system's "Max simultaneous calls" (1-32). */
    int maxCalls() {
        String o = e.app.settings.getProperty("native.maxCalls", "");
        int n = e.sys != null ? e.sys.trafficChannels : 12;
        try { if (!o.isBlank()) n = Integer.parseInt(o.trim()); } catch (Exception ignored) {}
        return Math.max(1, Math.min(32, n));
    }
    int hangMs() { try { return Math.max(300, Math.min(15000, Integer.parseInt(e.app.settings.getProperty("native.hangMs", "2500")))); } catch (Exception x) { return 2500; } }
    /** End of a transmission when no terminator is heard (fade, lost TDU): Settings "native.eotMs", 400-5000, default 800. */
    int eotMs() { try { return Math.max(400, Math.min(5000, Integer.parseInt(e.app.settings.getProperty("native.eotMs", "800").trim()))); } catch (Exception x) { return 800; } }

    /** Closes the call's open transmission (if any) and hands it to Broadcastify Calls straight away. */
    void closeTx(ActiveCall c, String why) {
        Transmission tx;
        synchronized (c) {
            tx = c.tx;
            if (tx == null) { if (c.txSkip) { c.txSkip = false; c.txDone = true; } return; }   // a transmission not uploaded has ended
            c.tx = null; c.txDone = true;
        }
        if (!tx.first) tx.startMs = tx.lastAudioMs - Math.round(tx.seconds() * 1000);   // the real start of this PTT
        tx.end(why);
        Streaming st = e.streaming;
        // the uploads wanted when it began (a stream assignment edited mid-transmission applies from the next one), unless the talkgroup itself was corrected
        p25monitor.Talkgroup t = tx.pinned != null && tx.tg == c.tg ? tx.pinned : c.t;
        if (st != null) st.transmissionEnded(t, tx);
        if (c.endAfterTx && !c.ended) endCall(c, "muted / no longer listened to");
    }

    /** Talkgroup reasons a call is not followed; anything else (encryption, no voice ...) is not the user's doing. */
    static boolean blockedBySettings(String why) {
        return why != null && (why.startsWith("muted") || why.startsWith("not in talkgroup list") || why.startsWith("not a favorite"));
    }

    /**
     * The user edited talkgroups (1.4.4): calls in progress pick up the new settings at once. A call now muted (or no
     * longer in the list / favorites being listened to) leaves the speaker immediately, queued audio included, and is
     * ended when its current transmission closes (so an upload in progress is not cut); one waiting for a tuner is
     * dropped. A call now allowed is followed from now on. Priority and names follow the edit.
     */
    void talkgroupsChanged() {
        synchronized (e) {
            for (ActiveCall c : new ArrayList<>(e.callMap.values())) {
                if (c.ended || c.ev == null || c.unitToUnit) continue;
                c.t = e.tg(c.tg);
                c.priority = c.t != null ? c.t.priority : 100;
                String why = skipReason(c);
                if (blockedBySettings(why)) {
                    if (c.vd != null) {
                        if (!c.endAfterTx) {
                            c.endAfterTx = true;
                            e.speaker.silence(c);
                            e.log("TG " + c.tg + (c.alias().isEmpty() ? "" : " (" + c.alias() + ")") + ": " + why + " - off the speaker now" + (c.tx != null ? ", the call ends with its transmission" : ""));
                        }
                        Transmission tx = c.tx;
                        if (tx == null) endCall(c, why);
                    } else {
                        boolean wasWaiting = c.waiting;
                        c.eligible = false; c.waiting = false;
                        e.speaker.silence(c);
                        if (wasWaiting) endCall(c, why);
                        else if (!why.toUpperCase().equals(c.ev.details)) { c.ev.details = why.toUpperCase(); e.listener.callUpdated(c.ev); }
                    }
                } else {
                    c.endAfterTx = false;
                    if (!c.eligible && why == null) {
                        c.eligible = true;
                        c.txDone = true;   // joined mid-call: its first transmission starts now, not at the grant
                        c.ev.details = "";
                        e.listener.callUpdated(c.ev);
                        e.log("TG " + c.tg + (c.alias().isEmpty() ? "" : " (" + c.alias() + ")") + ": now followed (talkgroup settings changed)");
                        assign(c);
                    } else if (c.ev.details != null && blockedBySettings(c.ev.details.toLowerCase()) && why != null) {
                        c.ev.details = why.toUpperCase(); e.listener.callUpdated(c.ev);
                    }
                }
            }
        }
    }

    /** Every 50 ms: transmissions that went silent without a terminator. */
    void transmissionTick(long now) {
        int eot = eotMs();
        for (ActiveCall c : e.callMap.values()) {
            Transmission tx = c.tx;
            if (tx != null && now - Math.max(c.lastVoice, tx.lastAudioMs) > eot) closeTx(c, "no terminator, " + eot + " ms timeout");
            else if (tx == null && c.txSkip && now - c.lastVoice > eot) closeTx(c, "no terminator");
        }
    }

    boolean recordAll() { return (e.sys != null && e.sys.recordAll) || Boolean.parseBoolean(e.app.settings.getProperty("native.recordAll", "false")); }

    /**
     * An encrypted call whose grant names no radio: how long its voice channel is decoded (no audio) to read the talking
     * radio's ID, and how many such calls at once.
     */
    static final long PEEK_MS = 3000;
    static final int MAX_PEEKS = 2;
    static final String ENC_SKIP = "encrypted (not decrypted, not followed)";
    /** Talkgroups whose link control is encrypted too: their radio IDs can't be read, so they are not peeked. */
    final Set<Integer> lcProtectedTgs = new HashSet<>();

    /** Why a call can't / mustn't be followed, or null if it can. */
    String skipReason(ActiveCall c) {
        ListenMode lm = e.app.listenMode();
        if (c.freq <= 0 && c.type2) return "channel " + c.channel + " not in the band plan";
        if (c.freq <= 0 && c.edacs) return "LCN " + c.channel + " is not in the system's LCN=MHz list";
        if (c.freq <= 0) return "channel " + (c.channel >> 12) + "-" + (c.channel & 0xfff) + " not in band plan yet";
        if (c.unitToUnit) return "unit-to-unit call (not followed)";
        if (c.t != null && c.t.muted) return "muted / locked out";
        if (lm == ListenMode.LISTED && c.t == null) return "not in talkgroup list";
        if (lm == ListenMode.FAVORITES && (c.t == null || !c.t.favorite)) return "not a favorite";
        if (c.encrypted) return ENC_SKIP;
        Long u = e.undecodable.get(c.key());
        if (u != null && System.currentTimeMillis() - u < 30000) return "no Phase " + (c.phase2 ? 2 : 1) + " voice decoded on its channel a moment ago (see Engine diagnostics)";
        return null;
    }

    static String eventName(ActiveCall c) {
        return (c.phase2 ? "Phase 2 " : "") + (c.emergency ? "Emergency " : "") + (c.encrypted ? "Encrypted " : "") + (c.unitToUnit ? "Unit To Unit Call" : c.patch ? "Patch Group Call" : "Group Call");
    }

    /**
     * EDACS: shows a call whose grant carried the emergency flag as an emergency. Called only on its first decoded voice:
     * a call that is not followed (not in the list, muted, no tuner) is never shown red from the grant alone. Some sites
     * send emergency-flagged grants from a console ID to many talkgroups at once with nothing transmitted; the flag is
     * still written to the message log with the grant.
     */
    void confirmEmergency(ActiveCall c) {
        synchronized (e) {
            if (!c.emergencyPending || c.emergency || c.ended) return;
            c.emergency = true;
            if (c.ev != null) { c.ev.event = eventName(c); e.listener.callUpdated(c.ev); }
        }
    }

    void newCall(ActiveCall c) {
        String why = skipReason(c);
        CallEvent ev = new CallEvent();
        ev.timestamp = e.ts.format(new Date(c.start));
        ev.protocol = c.type2 ? c.type2Protocol() : c.edacs ? (c.analogVoice ? "EDACS (analog)" : "EDACS ProVoice") : "APCO-25";
        ev.event = eventName(c);
        ev.from = c.src > 0 ? String.valueOf(c.src) : "";
        ev.to = String.valueOf(c.tg);
        ev.talkgroup = c.unitToUnit ? -1 : c.tg;
        ev.radioId = c.src;
        ev.channel = c.type2 ? String.format("%03X", c.channel) : c.edacs ? "LCN " + c.channel : (c.channel >> 12) + "-" + (c.channel & 0xfff);
        ev.frequencyMHz = c.freq / 1e6;
        ev.timeslot = c.phase2 ? "TS" + (e.map.timeslot(c.channel) + 1) : "";
        ev.details = why == null ? "" : why.toUpperCase();
        ev.background = true;          // shown on the display once it is actually heard on the speaker
        c.ev = ev;
        c.eligible = why == null;
        if (c.freq > 0 && !c.unitToUnit) e.usage.merge(c.freq, c.eligible ? 1.0 : 0.25, Double::sum);
        e.listener.callStarted(ev);
        if (c.eligible) assign(c);
        else if (ENC_SKIP.equals(why)) peek(c);
    }

    /**
     * An encrypted call whose grant named no radio (some systems send 0): its voice channel is decoded for a moment, with
     * no audio, to read the talking radio's ID from the link control (Phase 1) or MAC (Phase 2), which are sent in the
     * clear. Only on a tuner already covering the channel (a roaming tuner is never moved or kept busy for it), a few at a
     * time, and only while the call limit leaves room: a call that can be heard always comes first.
     */
    void peek(ActiveCall c) {
        synchronized (e) {
            if (c.vd != null || c.ended || c.src > 0 || c.edacs || c.type2 || c.conventional || c.unitToUnit || c.freq <= 0 || lcProtectedTgs.contains(c.tg)) return;
            int peeking = 0;
            for (ActiveCall o : e.callMap.values()) if (o.peek && o.vd != null && !o.ended) peeking++;
            if (peeking >= MAX_PEEKS || decoding() + peeking >= maxCalls()) return;
            Tuner t = c.phase2 ? e.tdma.tunerFor(c.freq) : null;
            if (t == null) { t = covering(c.freq); if (t != null && t.role == Tuner.Role.ROAMING) t = null; }
            if (t == null) return;
            c.peek = true;
            c.peekSince = System.currentTimeMillis();
            e.voice.start(c, t);
        }
    }

    /** Stops reading an encrypted call's radio ID: its decoder goes, the call stays (followed from the control channel). */
    void stopPeek(ActiveCall c, String why) {
        synchronized (e) {
            if (!c.peek) return;
            c.peek = false;
            c.followed = false;
            ChannelDecoder v = c.vd;
            if (v == null || c.ended) return;
            boolean last = !c.phase2 || e.tdma.detach(c);
            if (last) v.stopTap();
            if (c.tuner != null && !c.phase2) c.tuner.decoders.remove(v);
            c.vd = null;
            c.tuner = null;
            c.ev.details = ENC_SKIP.toUpperCase();
            e.listener.callUpdated(c.ev);
            if (c.src <= 0) e.log("TG " + c.tg + " (encrypted): no radio ID on its voice channel " + NativeEngine.mhz(c.freq) + " MHz (" + why + ")");
        }
    }

    int callsOn(Tuner t) { int n = 0; for (ActiveCall c : e.callMap.values()) if (c.tuner == t && !c.ended) n++; return n; }
    /** Calls being decoded to be heard (not the encrypted ones only read for their radio ID). */
    int decoding() { int n = 0; for (ActiveCall c : e.callMap.values()) if (c.vd != null && !c.ended && !c.peek) n++; return n; }

    /** {@link #decoding} and the NXDN calls with voice now: those have no decoder of their own, they share their channel's. */
    int hearing(long now) {
        int n = decoding();
        for (ActiveCall c : e.callMap.values()) if (c.vd == null && !c.ended && c.voiceFrames > 0 && now - c.lastVoice < 1500 && c.ev != null && "NXDN".equals(c.ev.protocol)) n++;
        return n;
    }

    /** The tuner covering f with the channel furthest from its edges, or null. */
    Tuner covering(long f) {
        Tuner best = null; double bestMargin = -1;
        for (Tuner t : e.tuners) if (t.covers(f)) {
            double m = t.halfSpan() - Math.abs(f - t.center);
            if (m > bestMargin) { bestMargin = m; best = t; }
        }
        return best;
    }

    boolean coveredElsewhere(Tuner self, long f) { for (Tuner t : e.tuners) if (t != self && t.covers(f)) return true; return false; }

    /** A roaming tuner with no active call (the one retuned longest ago), or null. */
    Tuner freeRoamer() {
        Tuner best = null;
        for (Tuner t : e.tuners) if (t.role == Tuner.Role.ROAMING && callsOn(t) == 0 && (best == null || t.lastRetuneAt < best.lastRetuneAt)) best = t;
        return best;
    }

    /** Gives the call a tuner and a decoder if possible; otherwise it waits. */
    boolean assign(ActiveCall c) {
        synchronized (e) {
            if (c.vd != null || c.ended) return true;
            if (decoding() >= maxCalls()) { markWaiting(c, "CALL LIMIT (" + maxCalls() + " CALLS) REACHED"); return false; }
            Tuner t = c.phase2 ? e.tdma.tunerFor(c.freq) : null;   // the other time slot's call already has this channel
            if (t == null) t = covering(c.freq);
            if (t == null) {
                Tuner r = freeRoamer();
                if (r != null) {
                    long cen = planRoamer(r, c);
                    if (cen > 0 && retuneRoamer(r, cen, "TG " + c.tg + " on " + NativeEngine.mhz(c.freq))) t = r;
                }
            }
            if (t == null) {
                markWaiting(c, e.tuners.size() == 1 ? "OUTSIDE THE DONGLE'S WINDOW - A 2ND DONGLE WOULD COVER IT"
                        : "WAITING FOR A FREE TUNER (" + NativeEngine.mhz(c.freq) + " IS OUTSIDE ALL WINDOWS)");
                return false;
            }
            e.voice.start(c, t);
            return true;
        }
    }

    void markWaiting(ActiveCall c, String why) {
        if (!c.waiting) { c.waiting = true; c.waitingSince = System.currentTimeMillis(); }
        if (!why.equals(c.ev.details)) { c.ev.details = why; e.listener.callUpdated(c.ev); }
    }

    /** Centre for a free roaming tuner: c inside, plus the most usage (and other waiting calls) not covered elsewhere. */
    long planRoamer(Tuner r, ActiveCall c) {
        Map<Long, Double> w = new HashMap<>(e.usage);
        long now = System.currentTimeMillis();
        for (ActiveCall o : e.callMap.values()) if (o != c && o.waiting && o.eligible && !o.ended && now - o.lastSeen < 2500)
            w.merge(o.freq, 5.0 + Math.max(0, 100 - o.priority) / 10.0, Double::sum);
        return TunerPlanner.plan(List.of(c.freq), w, f -> coveredElsewhere(r, f), r.halfSpan(), r.dcGuard, r.center);
    }

    boolean retuneRoamer(Tuner r, long center, String why) {
        int active = callsOn(r);
        var tap = e.retuneTap; if (tap != null) tap.accept(new long[]{r.id, active, center});
        if (active > 0) { e.log("Refusing to retune T" + r.id + ": " + active + " active call(s) on it"); return false; }
        if (!r.src.tune(center)) return false;
        r.center = center; r.retunes++; r.lastRetuneAt = System.currentTimeMillis();
        e.nxdnDrop(r);
        e.retunes++;
        int ch = 0; for (long f : e.usage.keySet()) if (r.covers(f)) ch++;
        e.log("Voice tuner T" + r.id + " -> " + r.window() + " for " + why + " (covers " + ch + " of " + e.usage.size() + " channels seen so far)");
        return true;
    }

    /** Waiting calls: start those now inside a window; give free roaming tuners to the best waiting call. */
    void serviceWaiting(long now) {
        synchronized (e) {
            List<ActiveCall> waiting = new ArrayList<>();
            for (ActiveCall c : e.callMap.values()) if (c.waiting && c.eligible && !c.ended && c.vd == null && skipReason(c) == null) waiting.add(c);
            if (waiting.isEmpty()) return;
            for (ActiveCall c : waiting) if (covering(c.freq) != null) assign(c);
            while (true) {
                if (freeRoamer() == null || decoding() >= maxCalls()) break;
                ActiveCall best = null;
                for (ActiveCall c : waiting) if (c.vd == null && !c.ended && now - c.lastSeen < 2500
                        && (best == null || c.priority < best.priority || (c.priority == best.priority && c.lastSeen > best.lastSeen))) best = c;
                if (best == null || !assign(best)) break;
                for (ActiveCall c : waiting) if (c.vd == null && !c.ended && covering(c.freq) != null) assign(c);
            }
        }
    }

    /** Ends a call: frees its decoder (and so its tuner), finishes its recording/upload, logs a MISSED call if it never got a tuner. */
    void endCall(ActiveCall c, String why) {
        synchronized (e) {
            if (c.ev == null || c.ended) return;
            c.ended = true;
            e.voice.notePendingTalkgroup(c);   // a P25 conventional transmission that never sent its talkgroup
            long now = System.currentTimeMillis();
            e.callMap.values().remove(c);
            e.recentlyEnded.put(c.key(), now);
            if (c.edacs) e.recentlyEndedChannel.put(c.key(), c.channel);
            long end = Math.max(c.lastSeen, c.lastVoice);
            c.ev.durationMs = Math.max(Math.max(0, Math.min(now, end) - c.start), c.voiceMs);   // voiceMs, not frames x 180 ms: analog/DMR/NXDN frames are shorter
            if (c.levelN == 0 && c.voiceFrames > 0) e.diag.sampleLevel(c);   // a call shorter than one sample
            c.ev.levelDb = c.levelN > 0 ? c.levelSum / c.levelN : Double.NaN;
            c.ev.bitsPerFrame = c.imbeFrames > 0 ? (double) c.imbeErrSum / c.imbeFrames : Double.NaN;
            ChannelDecoder v = c.vd;
            boolean stopping = why.equals("engine stopped");
            if (v != null) {
                if (c.tuner != null && c.tuner != e.ccTuner && c.voiceFrames > 3) e.voice.learnPpm(c.tuner, v);
                if (c.type2 && c.analogVoice && c.ldus == 0 && c.voiceFrames > 0)
                    e.log(String.format(Locale.ROOT, "TG %d call (T%d %s): %.1f s of analog audio, level %s, offset %+.0f Hz",
                            c.tg, c.tuner == null ? 0 : c.tuner.id, NativeEngine.mhz(c.freq), c.voiceMs / 1000.0,
                            Double.isNaN(v.syncPower) ? "-" : String.format(Locale.ROOT, "%.1f dB", v.syncPower), v.frequencyError()));
                else if (c.imbeFrames > 0 && c.edacs)
                    e.log(String.format(Locale.ROOT, "TG %d call (T%d %s): %s, level %s, offset %+.0f Hz",
                            c.tg, c.tuner == null ? 0 : c.tuner.id, NativeEngine.mhz(c.freq),
                            c.analogVoice ? String.format(Locale.ROOT, "%.1f s of analog audio", c.voiceMs / 1000.0)
                                    : String.format(Locale.ROOT, "%d ProVoice frames, %.2f corrected bits/frame, %.0f%% muted", c.imbeFrames, (double) c.imbeErrSum / c.imbeFrames, 100.0 * c.imbeBad / c.imbeFrames),
                            Double.isNaN(v.signalDb) ? "-" : String.format(Locale.ROOT, "%.1f dB", v.peakDb), v.frequencyError()));
                else if (c.imbeFrames > 0)
                    e.log(String.format(Locale.ROOT, "TG %d call (T%d %s%s): %d voice frames, %.2f corrected bits/frame, %.0f%% muted, %.0f%% repeated; %s; level %s; offset %+.0f Hz; %s; %s errors %s",
                            c.tg, c.tuner == null ? 0 : c.tuner.id, NativeEngine.mhz(c.freq), c.phase2 ? " slot " + (c.slot + 1) : "", c.imbeFrames, (double) c.imbeErrSum / c.imbeFrames, 100.0 * c.imbeBad / c.imbeFrames, 100.0 * c.imbeRepeat / c.imbeFrames,
                            v.demodSummary(), Double.isNaN(v.syncPower) ? "-" : String.format(Locale.ROOT, "%.1f dB", v.syncPower), v.frequencyError(), TunerAdvice.streamSummary(v), c.phase2 ? "AMBE+2" : "IMBE", TunerAdvice.histSummary(c)));
                if (ChannelDecoder.TRACE) e.log("TG " + c.tg + " trace: " + v.traceText());
                if (c.voiceFrames == 0 && c.edacs && !stopping) edacsNoVoice(c, v, now);
                else if (c.voiceFrames == 0 && !c.encrypted && !c.conventional && !stopping) {
                    boolean sync = v.syncs() > c.syncBase;
                    String ph = c.phase2 ? "PHASE 2" : "PHASE 1";
                    c.ev.details = (sync ? ph + " SYNC BUT NO VOICE FRAMES ON " : "NO " + ph + " SIGNAL ON ") + NativeEngine.mhz(c.freq) + (sync || c.tuner == null ? "" : " - CHECK PPM/GAIN OF T" + c.tuner.id);
                    e.undecodable.put(c.key(), now);
                    countMissed(c.phase2 ? "no Phase 2 voice decoded" : "no Phase 1 voice decoded", c);
                    e.log("TG " + c.tg + ": " + c.ev.details.toLowerCase() + " (offset " + String.format(Locale.ROOT, "%+.0f Hz", v.frequencyError()) + ", level " + String.format(Locale.ROOT, "%.1f dB", v.power) + ")");
                }
                if (c == e.speaker.speaker || c == e.speaker.last) { String[][] d = e.diag.callRows(c, v, why); if (d != null) e.lastDiag = d; }
                boolean last = !c.phase2 || e.tdma.detach(c);    // a TDMA channel stays while the other slot has a call
                if (last) { Path p = v.stopTap(); if (p != null) e.log("Saved voice-channel I/Q: " + p); }
                if (c.tuner != null && !c.phase2) c.tuner.decoders.remove(v);
                c.vd = null;
            } else if (c.eligible && c.waiting && !stopping) {
                String reason = c.ev.details != null && c.ev.details.startsWith("CALL LIMIT") ? "call limit reached" : "out of tuner range";
                countMissed(reason, c);
                c.ev.details = "MISSED - " + reason.toUpperCase() + " (" + NativeEngine.mhz(c.freq) + " MHZ)";
                e.log("MISSED TG " + c.tg + (c.alias().isEmpty() ? "" : " (" + c.alias() + ")") + " on " + NativeEngine.mhz(c.freq) + " MHz: " + reason + " (waited " + (now - c.waitingSince) / 1000 + " s)");
            }
            if (c.assignedAt > 0 && c.voiceFrames == 0 && !c.encrypted && !stopping) nxdnNoVoice(c);
            c.waiting = false;
            e.speaker.release(c);
            closeTx(c, "call ended: " + why);
            if (e.streaming != null) e.streaming.callEnded(c.id);
            finishAudio(c);
            c.ev.ended = true;
            e.listener.callUpdated(c.ev);
            if (e.running && !stopping) serviceWaiting(now);
        }
    }

    /** A repeated NXDN assignment comes every second or two; some are lost on a weak control channel. */
    static final long NXDN_ASSIGNED_MS = 3000;

    /** The control channel assigned an NXDN call and no voice was decoded: a missed call, unless the user does not listen to it. */
    private void nxdnNoVoice(ActiveCall c) {
        if (blockedBySettings(skipReason(c))) return;
        ChannelDecoder v = e.nxdnVoice.get(c.freq);
        for (ChannelDecoder d : e.ccDecoders) if (d.freqHz == c.freq) v = d;
        String f = NativeEngine.mhz(c.freq);
        double idle = v == null ? Double.NaN : idleLevel(c.tuner, v);
        c.ev.details = "NO NXDN VOICE DECODED ON " + f;
        countMissed("no NXDN voice decoded", c);
        e.log("TG " + c.tg + ": no NXDN voice decoded on " + f + " MHz" + (v == null || Double.isNaN(v.signalDb) ? "" : String.format(Locale.ROOT, " (level %.1f dB%s)", v.signalDb,
                Double.isNaN(idle) ? "" : String.format(Locale.ROOT, ", quietest listed channel %.1f dB", idle))));
    }

    /** Carrier margin over the idle channels' level: below it, nothing was transmitted on the voice channel. */
    static final double CARRIER_DB = 6;

    /**
     * An EDACS call with no voice. If its channel never rose above the level of the idle channels on the same tuner,
     * nothing was transmitted (a grant without a carrier, or the site repeating a grant after the call): logged, not
     * counted as a missed call. With a signal but no voice it is a missed call (offset, gain).
     */
    void edacsNoVoice(ActiveCall c, ChannelDecoder v, long now) {
        double floor = idleLevel(c.tuner, v);
        boolean carrier = Double.isNaN(floor) || v.peakDb > floor + CARRIER_DB;
        String f = NativeEngine.mhz(c.freq);
        if (!carrier) {
            e.emptyGrants++;
            c.ev.details = "NOTHING TRANSMITTED ON " + f + (c.leftover ? " (REPEAT OF THE CALL THAT JUST ENDED)" : "");
            e.log(String.format(Locale.ROOT, "TG %d: nothing transmitted on %s (%s; level %.1f dB, idle channels %.1f dB)", c.tg, f,
                    c.leftover ? "repeat of the call that just ended" : "grant without a carrier", v.peakDb, floor));
            return;
        }
        String mode = c.analogVoice ? "ANALOG AUDIO" : "PROVOICE VOICE";
        c.ev.details = "SIGNAL BUT NO " + mode + " ON " + f + (c.tuner == null ? "" : " - CHECK PPM/GAIN OF T" + c.tuner.id);
        e.undecodable.put(c.key(), now);
        countMissed(c.analogVoice ? "no EDACS analog audio" : "no EDACS ProVoice decoded", c);
        e.log(String.format(Locale.ROOT, "TG %d: %s (offset %+.0f Hz, level %.1f dB%s)", c.tg, c.ev.details.toLowerCase(Locale.ROOT), v.frequencyError(), v.peakDb,
                Double.isNaN(floor) ? "" : String.format(Locale.ROOT, ", idle channels %.1f dB", floor)));
    }

    /** Lowest level of the other channel decoders on the tuner (idle channels: the noise level), NaN if none. */
    double idleLevel(Tuner t, ChannelDecoder self) {
        if (t == null) return Double.NaN;
        double low = Double.NaN;
        java.util.List<ChannelDecoder> ds = new ArrayList<>(t.decoders);
        if (t == e.ccTuner) ds.addAll(e.ccDecoders);
        for (ChannelDecoder d : ds) {
            if (d == self || Double.isNaN(d.signalDb) || d.samples < 48_000L) continue;
            if (Double.isNaN(low) || d.signalDb < low) low = d.signalDb;
        }
        return low;
    }

    void countMissed(String reason, ActiveCall c) {
        e.missed.merge(reason, 1L, Long::sum);
        e.missedRecent.add(new java.text.SimpleDateFormat("HH:mm:ss").format(new Date()) + "  TG " + c.tg + "  " + NativeEngine.mhz(c.freq) + " MHz  " + reason);
        while (e.missedRecent.size() > 10) e.missedRecent.pollFirst();
    }

    /** Every call is recorded and uploaded on its own, from its own audio. */
    void finishAudio(ActiveCall c) {
        float[] pcm; int n; List<long[]> src;
        synchronized (c) { pcm = c.pcm; n = c.pcmLen; src = new ArrayList<>(c.sources); }   // consistent with a decoder still appending (emit)
        if (n == 0) return;
        if (e.streaming != null) {
            if (src.isEmpty() && c.src > 0) src.add(new long[]{0, c.src});
            e.streaming.callFinished(c.t, new OpenMhzUploader.Call(c.tg, c.freq, c.start, pcm, n, src, c.emergency, (int) Math.min(Integer.MAX_VALUE, c.imbeErrSum), List.of()), Math.max(0, c.src));
        }
        if (p25monitor.CallMemory.enabled())   // the last calls, for playing back without a recording (Recordings page)
            p25monitor.CallMemory.add(e.fileTs.format(new Date(c.start)), c.tg, c.src, c.start, EngineLibs.pcm16(pcm, n), c.freq);
        if ((c.t != null && c.t.record) || recordAll()) {
            String stamp = e.fileTs.format(new Date(c.start));
            CompletableFuture.runAsync(() -> {
                try { Path p = Recorder.write(pcm, n, stamp, c.tg, c.src); e.log("Recorded " + p.getFileName()); }
                catch (Exception x) { e.log("Recording failed: " + x.getMessage()); }
            });
        }
    }

    /** Timeouts, hang time, waiting calls. Called every 250 ms. */
    void housekeep(long now) {
        synchronized (e) {
            int hang = hangMs();
            boolean anyWaiting = false;
            for (ActiveCall c : e.callMap.values()) if (c.waiting && !c.ended) anyWaiting = true;
            for (ActiveCall c : new ArrayList<>(e.callMap.values())) {
                // an NXDN call nothing is heard of yet stays while the control channel repeats its assignment
                if (c.conventional) { if (now - c.lastVoice > 1200 && !(c.voiceFrames == 0 && now - c.assignedAt < NXDN_ASSIGNED_MS)) endCall(c, "timeout"); continue; }
                if (c.peek && c.vd != null && now - c.peekSince > PEEK_MS) { stopPeek(c, "none sent within 3 s"); continue; }
                if (c.vd != null) {
                    long silent = now - c.lastVoice;
                    if (c.voiceFrames == 0) { if (now - c.followStart > 3500) endCall(c, "no voice decoded"); continue; }
                    // a roaming tuner that others are waiting for is freed at the end of the hang time even if grant updates continue
                    boolean freeUp = anyWaiting && c.tuner != null && c.tuner.role == Tuner.Role.ROAMING;
                    if (silent > hang && (now - c.lastSeen > 1500 || freeUp)) endCall(c, "call over");
                    else if (silent > 20000) endCall(c, "silent for 20 s");
                    else if (silent > 600 && !c.hang) { c.hang = true; c.hangSince = now - silent; if (e.speaker.speaker == c) e.audio.endOfTransmission(); }
                } else if (now - c.lastSeen > 6000) endCall(c, "grant timeout");
                else if (c.waiting && now - c.lastSeen > 2500) endCall(c, "grant ended");
            }
            serviceWaiting(now);
            e.recentlyEnded.values().removeIf(t -> now - t > 10000);
            e.recentlyEndedChannel.keySet().retainAll(e.recentlyEnded.keySet());
            if (now - e.usageDecayAt > 60_000) {   // usage half-life about 10 minutes
                e.usageDecayAt = now;
                e.usage.replaceAll((f, w) -> w * 0.933);
                e.usage.values().removeIf(w -> w < 0.05);
            }
        }
    }
}
