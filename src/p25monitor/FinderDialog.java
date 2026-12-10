package p25monitor;

import p25monitor.nativeengine.NativeEngine;
import p25monitor.nativeengine.SignalProbe;
import p25monitor.nativeengine.SystemFinder;
import p25monitor.rr.*;
import p25monitor.sdr.RtlSdr;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

/**
 * "Find systems near me" (Systems page): one RTL-SDR sweeps the trunked-radio bands for control channels, listens to
 * each to name it, looks it up on RadioReference (the user's saved account, if any) and sets it up on request.
 * Monitoring pauses while the window is open, as PPM calibration does. TrunkDeck's own code.
 */
final class FinderDialog extends JDialog {
    static final int PASSES = 3;
    static final double RATE = 2_400_000;

    final MainFrame f;
    final JComboBox<RtlSdr.Info> dongle = new JComboBox<>();
    final JTextField zip = new JTextField(7);
    final Map<SystemFinder.Band, JCheckBox> bands = new LinkedHashMap<>();
    final JButton start = MainFrame.button("Start search", Theme.Glyph.SEARCH, Theme.GREEN);
    final JButton add = MainFrame.button("Add selected system", Theme.Glyph.PLUS, Theme.GREEN);
    final JCheckBox others = new JCheckBox("Show other signals (TV, paging, unidentified)");
    final JProgressBar bar = new JProgressBar(0, 1000);
    final JLabel status = new JLabel(" ");
    final Model model = new Model();
    final JTable table = new JTable(model);
    final ExecutorService rrExec = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "finder-rr"); t.setDaemon(true); return t; });
    volatile SystemFinder finder;
    Thread worker;
    RrSoap rr;
    String rrNote;
    volatile int ctid;

    /** One result row. */
    static final class Row {
        final SystemFinder.Found found;
        RrMatch.Match match;
        String rr = "";
        boolean added, building;
        Row(SystemFinder.Found x) { found = x; }
    }

    final class Model extends AbstractTableModel {
        final List<Row> all = new ArrayList<>();
        List<Row> shown = new ArrayList<>();
        final String[] cols = {"MHz", "What it is", "RadioReference", ""};
        void refilter() { shown = new ArrayList<>(); for (Row r : all) if (others.isSelected() || r.found.system()) shown.add(r); fireTableDataChanged(); }
        public int getRowCount() { return shown.size(); }
        public int getColumnCount() { return cols.length; }
        public String getColumnName(int c) { return cols[c]; }
        public Object getValueAt(int r, int c) {
            Row x = shown.get(r);
            return switch (c) {
                case 0 -> NativeEngine.mhzText(x.found.hz());
                case 1 -> x.found.describe();
                case 2 -> x.rr;
                default -> x.added ? "Added" : x.building ? "Adding…" : "";
            };
        }
    }

    FinderDialog(MainFrame f) {
        super(f, "Find systems near me", ModalityType.APPLICATION_MODAL);
        this.f = f;
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(Theme.BG);
        root.setBorder(new EmptyBorder(14, 16, 12, 16));

        JPanel top = new JPanel(new BorderLayout(0, 8)); top.setOpaque(false);
        top.add(MainFrame.h1("Find systems near me"), BorderLayout.NORTH);
        top.add(RrWizard.note("TrunkDeck steps one dongle across the public-safety bands, finds the control channels (they never stop "
                + "transmitting), and listens to each to tell what it is: P25, P25 Phase 2, DMR, NXDN, EDACS or Motorola. With your RadioReference "
                + "account it looks each one up and can set it up for you. It takes about 2 minutes; monitoring pauses meanwhile."), BorderLayout.CENTER);

        JPanel opts = new JPanel(new GridBagLayout()); opts.setOpaque(false);
        GridBagConstraints k = new GridBagConstraints();
        k.gridy = 0; k.anchor = GridBagConstraints.WEST; k.insets = new Insets(3, 0, 3, 10);
        opts.add(new JLabel("Dongle"), k); k.gridx = 1; opts.add(dongle, k);
        k.gridx = 2; opts.add(new JLabel("Zip code"), k); k.gridx = 3; opts.add(zip, k);
        k.gridx = 4; k.weightx = 1; opts.add(RrWizard.dim("optional: finds EDACS, DMR and NXDN systems on RadioReference by your county"), k);
        k.gridy = 1; k.gridx = 0; k.weightx = 0; opts.add(new JLabel("Bands"), k);
        JPanel bp = new JPanel(new Layouts.WrapLayout(FlowLayout.LEFT, 6, 0)); bp.setOpaque(false);
        for (SystemFinder.Band b : SystemFinder.BANDS) { JCheckBox c = new JCheckBox(b.name(), true); c.setOpaque(false); bands.put(b, c); bp.add(c); }
        k.gridx = 1; k.gridwidth = 4; k.fill = GridBagConstraints.HORIZONTAL; opts.add(bp, k);
        top.add(opts, BorderLayout.SOUTH);
        root.add(top, BorderLayout.NORTH);

        RrWizard.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getColumnModel().getColumn(0).setPreferredWidth(Layouts.s(90));
        table.getColumnModel().getColumn(1).setPreferredWidth(Layouts.s(380));
        table.getColumnModel().getColumn(2).setPreferredWidth(Layouts.s(330));
        table.getColumnModel().getColumn(3).setPreferredWidth(Layouts.s(70));
        table.getSelectionModel().addListSelectionListener(e -> updateAdd());
        JScrollPane sp = new JScrollPane(table);
        sp.getViewport().setBackground(Theme.BG);
        root.add(sp, BorderLayout.CENTER);

        JPanel foot = new JPanel(new BorderLayout(0, 6)); foot.setOpaque(false);
        bar.setStringPainted(false);
        JPanel prog = new JPanel(new BorderLayout(10, 0)); prog.setOpaque(false);
        prog.add(bar, BorderLayout.CENTER); prog.add(status, BorderLayout.SOUTH);
        status.setForeground(Theme.DIM);
        foot.add(prog, BorderLayout.NORTH);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); buttons.setOpaque(false);
        others.setOpaque(false);
        others.addActionListener(e -> model.refilter());
        JButton close = MainFrame.button("Close", Theme.Glyph.STOP, Theme.DIM);
        close.addActionListener(e -> dispose());
        buttons.add(others); buttons.add(start); buttons.add(add); buttons.add(close);
        foot.add(buttons, BorderLayout.SOUTH);
        root.add(foot, BorderLayout.SOUTH);

        start.addActionListener(e -> { if (worker != null && worker.isAlive()) stopSearch(); else startSearch(); });
        add.addActionListener(e -> addSelected());
        add.setEnabled(false);

        setContentPane(root);
        setSize(Layouts.s(980), Layouts.s(620));
        setMinimumSize(new Dimension(760, 480));
        setLocationRelativeTo(f);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        zip.setText(f.app.settings.getProperty("finder.zip", ""));
        boolean listed = false;
        List<String> heldNotes = new ArrayList<>();
        try {
            Map<String, String> held = f.app == null || f.app.profile == null ? new LinkedHashMap<>()
                    : Profiles.tunersOpenElsewhere(Profiles.libraryOf(f.app.profile), f.app.profile);
            List<RtlSdr.Info> found = RtlSdr.list();
            if (f.app != null && f.app.profile != null)
                Profiles.restoreClaimedRtlSerials(found, Profiles.libraryOf(f.app.profile), f.app.profile);
            for (RtlSdr.Info d : found) {
                String key = d.key();
                String who = key == null || key.isBlank() ? null : held.get(key);
                if (who != null) heldNotes.add(d.label() + " is in use by " + (who.isBlank() ? "another window" : who) + ".");
                else dongle.addItem(d);
            }
            listed = true;
        } catch (Throwable t) { status.setText("Couldn't list RTL-SDR dongles: " + t.getMessage()); }
        dongle.setRenderer(new DefaultListCellRenderer() {
            public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean fo) {
                super.getListCellRendererComponent(l, v, i, s, fo);
                if (v instanceof RtlSdr.Info d) setText(d.label());
                return this;
            }
        });
        if (!listed) {
            start.setEnabled(false);
            status.setForeground(Theme.RED);
        } else if (dongle.getItemCount() == 0) {
            start.setEnabled(false);
            if (heldNotes.isEmpty()) {
                status.setForeground(Theme.RED);
                status.setText("No RTL-SDR dongle found. Plug one in and open this window again.");
            } else {
                status.setForeground(Theme.DIM);
                status.setText(String.join(" ", heldNotes));
            }
        }
    }

    /**
     * Opens the window. A running scan pauses while it is open (the finder needs a dongle) and starts again when it
     * closes.
     */
    static void open(MainFrame f) {
        NativeEngine ne = f.nativeEngine;
        boolean paused = ne.isRunning() && ne.mode() == NativeEngine.Mode.RTL;
        if (paused) { ne.log("Pausing to find systems nearby"); ne.stop(true); }   // feeds stay connected
        FinderDialog d = new FinderDialog(f);
        d.setVisible(true);   // modal: returns when it closes
        d.shutdown();
        if (paused) { f.startMonitoring(); if (!f.running()) ne.stop(); }
    }

    // ------------------------------------------------------------------ search

    void startSearch() {
        RtlSdr.Info d = (RtlSdr.Info) dongle.getSelectedItem();
        if (d == null) return;
        List<SystemFinder.Band> chosen = new ArrayList<>();
        for (var e : bands.entrySet()) if (e.getValue().isSelected()) chosen.add(e.getKey());
        if (chosen.isEmpty()) { status.setForeground(Theme.RED); status.setText("Tick at least one band."); return; }
        String z = zip.getText().trim();
        if (!z.isEmpty() && !z.matches("[0-9]{5}")) { status.setForeground(Theme.RED); status.setText("A zip code is five digits (or leave it empty)."); return; }
        f.app.settings.setProperty("finder.zip", z); f.app.saveSettings();
        model.all.clear(); model.refilter();
        start.setText("Stop"); dongle.setEnabled(false); zip.setEnabled(false);
        for (JCheckBox c : bands.values()) c.setEnabled(false);
        progress("Opening " + d.label() + "…", 0);
        connectRr(z);
        worker = new Thread(() -> search(d, chosen), "system-finder");
        worker.setDaemon(true);
        worker.start();
    }

    void stopSearch() { SystemFinder s = finder; if (s != null) s.cancel(); progress("Stopping…", bar.getValue() / 1000.0); }

    /** The user's saved RadioReference account (only if the password was remembered), and the county for the zip code. */
    void connectRr(String z) {
        rr = null; rrNote = null; ctid = 0;
        RrKeys.Found key = RrKeys.find(f.app.home, f.app.profile);
        RrLogin l = RrLogin.load(f.app.profile);
        if (key == null) { rrNote = "No RadioReference key in this build"; return; }
        if (l.username.isBlank() || l.password.isEmpty()) { rrNote = "Not looked up: sign in once with “Set up from RadioReference” and tick Remember me"; return; }
        try { rr = new RrSoap(key.key(), l.username, l.password, App.NAME + "/" + App.VERSION).cacheIn(f.app.profile.resolve("rr-cache")); }
        catch (RrException e) { rrNote = e.getMessage(); return; }
        if (!z.isEmpty()) rrExec.submit(() -> {
            try { RrModel.ZipInfo zi = rr.getZipcodeInfo(Integer.parseInt(z)); if (zi != null) ctid = zi.ctid(); }
            catch (Exception e) { DiagLog.event("finder", "zip lookup: " + e.getMessage()); }
        });
    }

    void search(RtlSdr.Info d, List<SystemFinder.Band> chosen) {
        RtlSdr r = null;
        String end;
        boolean claimed = false;
        try {
            if (f.app != null && f.app.profile != null)
                Profiles.restoreClaimedRtlSerials(List.of(d), Profiles.libraryOf(f.app.profile), f.app.profile);
            String key = d.key();
            String who = null;
            if (key != null && !key.isBlank() && f.app != null && f.app.profile != null)
                who = Profiles.tunersOpenElsewhere(Profiles.libraryOf(f.app.profile), f.app.profile).get(key);
            if (who != null) {
                end = d.label() + " is in use by " + (who.isBlank() ? "another window" : who) + ".";
            } else {
                if (key != null && !key.isBlank() && f.app != null && f.app.profile != null) {
                    Profiles.setOpenTuners(f.app.profile, List.of(Profiles.rtlClaimLine(key, d.index)));
                    claimed = true;
                }
                NativeEngine.TunerSettings ts = NativeEngine.TunerSettings.load(f.app.settings, d.key());
                r = new RtlSdr(d);
                r.setSampleRate(RATE);
                r.open();
                r.configure(ts.ppm, ts.gainTenths, ts.biasTee);
                SystemFinder s = new SystemFinder(r, new SystemFinder.Listener() {
                    public void progress(String what, double fr) { SwingUtilities.invokeLater(() -> FinderDialog.this.progress(what, fr)); }
                    public void found(SystemFinder.Found x) { SwingUtilities.invokeLater(() -> addRow(x)); }
                });
                finder = s;
                List<SystemFinder.Found> all = s.run(chosen, PASSES);
                long sys = all.stream().filter(SystemFinder.Found::system).count();
                end = s.cancelled() ? "Stopped." : sys == 0 ? "Done: no control channels heard. Try another antenna or location, or tick more bands."
                        : "Done: " + sys + " system" + (sys == 1 ? "" : "s") + " found. Select one and press Add.";
                DiagLog.event("finder", "search done: " + all.size() + " carriers, " + sys + " systems");
            }
        } catch (Throwable t) {
            end = "The search stopped: " + t.getMessage();
            DiagLog.event("finder", "search failed: " + t);
            if (r != null) try { r.stop(); } catch (Throwable ignored) {}
        } finally {
            if (claimed && f.app != null && f.app.profile != null) Profiles.setOpenTuners(f.app.profile, List.of());
        }
        finder = null;
        String msg = end;
        SwingUtilities.invokeLater(() -> {
            bar.setValue(1000);
            status.setForeground(msg.startsWith("The search stopped") || msg.contains(" is in use by ") ? Theme.RED : Theme.DIM);
            status.setText(msg);
            start.setText("Start search"); dongle.setEnabled(true); zip.setEnabled(true);
            for (JCheckBox c : bands.values()) c.setEnabled(true);
        });
    }

    void progress(String what, double fr) {
        if (!isDisplayable()) return;
        bar.setValue((int) Math.round(Math.max(0, Math.min(1, fr)) * 1000));
        status.setForeground(Theme.DIM);
        status.setText(what);
    }

    void addRow(SystemFinder.Found x) {
        Row row = new Row(x);
        if (x.system()) {
            if (already(x.hz()) != null) row.added = true;
            if (rr == null) row.rr = rrNote == null ? "" : rrNote;
            else { row.rr = "Looking up…"; rrExec.submit(() -> lookup(row)); }
        }
        model.all.add(row);
        model.refilter();
        updateAdd();
    }

    void lookup(Row row) {
        SignalProbe p = row.found.probe();
        String text;
        RrMatch.Match m = null;
        try {
            m = RrMatch.find(rr, new RrMatch.Heard(p.kind().name(), row.found.hz() / 1e6, p.sysId, p.wacn, p.rfss, p.site, p.type2SysId), ctid);
            text = m != null ? m.describe() : p.kind() == SignalProbe.Kind.P25 || p.kind() == SignalProbe.Kind.P25_TDMA || p.kind() == SignalProbe.Kind.TYPE2
                    ? "Not on RadioReference" : ctid == 0 ? "Not found: enter your zip code to search your county" : "Not found in your county";
        } catch (Exception e) { text = "Lookup failed: " + e.getMessage(); }
        RrMatch.Match fm = m; String ft = text;
        SwingUtilities.invokeLater(() -> { row.match = fm; row.rr = ft; model.fireTableDataChanged(); updateAdd(); });
    }

    // ------------------------------------------------------------------ add

    Row selected() { int i = table.getSelectedRow(); return i < 0 || i >= model.shown.size() ? null : model.shown.get(table.convertRowIndexToModel(i)); }

    /** P25 and Motorola need only the control channel; EDACS, DMR and NXDN trunking need RadioReference's channel numbers. */
    static boolean addableAlone(SignalProbe.Kind k) { return k == SignalProbe.Kind.P25 || k == SignalProbe.Kind.P25_TDMA || k == SignalProbe.Kind.TYPE2; }

    void updateAdd() {
        Row r = selected();
        boolean ok = r != null && r.found.system() && !r.added && !r.building && (r.match != null || addableAlone(r.found.kind()));
        add.setEnabled(ok);
        add.setToolTipText(r == null || !r.found.system() ? "Select a system in the list" : r.added ? "Already one of your systems"
                : r.match != null ? "Set up " + r.match.describe() + " from RadioReference, with its talkgroups"
                : addableAlone(r.found.kind()) ? "Set up with this control channel; talkgroups are learned as they are heard"
                : "EDACS, DMR and NXDN trunking need the system's channel numbers from RadioReference");
    }

    void addSelected() {
        Row r = selected();
        if (r == null) return;
        r.building = true; model.fireTableDataChanged(); updateAdd();
        rrExec.submit(() -> {
            RadioSystem s;
            String err = null;
            try { s = r.match != null ? RrMatch.build(rr, r.match) : basic(r.found); }
            catch (Exception e) { s = null; err = e.getMessage(); }
            RadioSystem fs = s; String fe = err;
            SwingUtilities.invokeLater(() -> {
                r.building = false;
                if (fs == null) { status.setForeground(Theme.RED); status.setText("Couldn't set it up: " + fe); }
                else if (save(fs)) { r.added = true; status.setForeground(Theme.GREEN); status.setText("✓ " + fs.name + " added to your systems."); }
                model.fireTableDataChanged(); updateAdd();
            });
        });
    }

    /** A system from what was heard alone (no RadioReference match): its control channel and IDs. */
    static RadioSystem basic(SystemFinder.Found x) {
        SignalProbe p = x.probe();
        RadioSystem s = new RadioSystem();
        String mhz = NativeEngine.mhzText(x.hz());
        s.controlChannelsMHz.add(x.hz() / 1e6);
        if (p.kind() == SignalProbe.Kind.TYPE2) {
            s.kind = RadioSystem.TYPE2;
            s.name = "Motorola system " + (p.type2SysId >= 0 ? String.format(Locale.ROOT, "%04X", p.type2SysId) + " " : "") + "(" + mhz + ")";
        } else {
            s.kind = RadioSystem.TRUNKED;
            if (p.sysId >= 0) s.sysId = String.format(Locale.ROOT, "%03X", p.sysId);
            if (p.wacn >= 0) s.wacn = String.format(Locale.ROOT, "%05X", p.wacn);
            s.name = "P25 system " + (s.sysId.isEmpty() ? "" : s.sysId + " ") + (p.site >= 0 ? "site " + p.rfss + "-" + p.site + " " : "") + "(" + mhz + ")";
        }
        return s;
    }

    boolean save(RadioSystem s) {
        s.id = f.app.uniqueId(RadioSystem.safeId(s.name));
        try { f.app.save(s); } catch (Exception ex) { status.setForeground(Theme.RED); status.setText("Could not save the system: " + ex.getMessage()); return false; }
        f.app.systems.add(s);
        f.app.bindTalkgroups();
        f.app.systems.sort(Comparator.comparing(x -> x.name.toLowerCase()));
        if (f.app.current == null) { f.app.current = s; f.app.settings.setProperty("lastSystem", s.id); f.app.saveSettings(); }
        f.reloadSystems();
        f.systemsPage.select(s);
        DiagLog.event("finder", "added " + s.name);
        return true;
    }

    /** One of the user's systems that already uses this control channel, or null. */
    RadioSystem already(long hz) {
        for (RadioSystem s : f.app.systems) for (double d : s.controlChannelsMHz) if (Math.abs(d * 1e6 - hz) < 700) return s;
        return null;
    }

    /** Stops the search and lets go of the dongle before monitoring resumes. */
    void shutdown() {
        SystemFinder s = finder;
        if (s != null) s.cancel();
        Thread w = worker;
        if (w != null) try { w.join(8000); } catch (InterruptedException ignored) {}
        rrExec.shutdownNow();
    }
}
