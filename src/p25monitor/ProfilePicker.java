package p25monitor;

import p25monitor.sdr.AirspyR2;
import p25monitor.sdr.RtlSdr;
import p25monitor.sdr.SoapySdr;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Startup picker. One free profile opens on its own. A second window, or a second profile, shows this. */
public final class ProfilePicker {
    private ProfilePicker() {}

    public static final class Choice {
        public final Path dir;
        public final Profiles.Held hold;
        Choice(Path dir, Profiles.Held hold) { this.dir = dir; this.hold = hold; }
    }

    /** The profile to open, already locked, or null when the user cancels. */
    public static Choice choose(Path library) {
        List<Profiles.Entry> entries;
        try { entries = Profiles.list(library); }
        catch (IOException ex) { warn(null, "Could not list profiles.\n" + text(ex)); return null; }
        if (entries.size() == 1 && !entries.get(0).inUse) {
            Profiles.Entry only = entries.get(0);
            try {
                Profiles.Held held = Profiles.tryLock(only.dir);
                if (held != null) return new Choice(only.dir, held);
            } catch (IOException ignored) {}
            try { entries = Profiles.list(library); }
            catch (IOException ex) { warn(null, "Could not list profiles.\n" + text(ex)); return null; }
        }
        return dialog(library, entries);
    }

    private static Choice dialog(Path library, List<Profiles.Entry> entries) {
        JDialog dialog = new JDialog((Frame) null, "Open a profile", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        root.setBackground(Theme.BG);
        JLabel explain = new JLabel("<html><div style='width:460px'>Each window opens one profile. Pick the one you want, or create one and choose its dongles. "
                + "A profile keeps that window's systems, settings, and dongles. "
                + "A profile already open in another window cannot be opened again. "
                + "Each window still needs its own dongle.</div></html>");
        explain.setForeground(Theme.TEXT);
        root.add(explain, BorderLayout.NORTH);

        DefaultListModel<Profiles.Entry> model = new DefaultListModel<>();
        JList<Profiles.Entry> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            public Component getListCellRendererComponent(JList<?> src, Object value, int index, boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(src, value, index, selected, focus);
                if (value instanceof Profiles.Entry) {
                    Profiles.Entry e = (Profiles.Entry) value;
                    String detail = e.inUse ? "already open in another window" : MonitorPage.esc(e.tuners);
                    label.setText("<html><b>" + MonitorPage.esc(e.name) + "</b><br>" + detail + "</html>");
                }
                return label;
            }
        });
        JScrollPane scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(500, 220));
        root.add(scroll, BorderLayout.CENTER);

        JButton open = new JButton("Open");
        JButton make = new JButton("New profile");
        JButton delete = new JButton("Delete");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(open); buttons.add(make); buttons.add(delete); buttons.add(cancel);
        root.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(root);
        dialog.getRootPane().setDefaultButton(open);
        dialog.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancel");
        dialog.getRootPane().getActionMap().put("cancel", new AbstractAction() {
            public void actionPerformed(ActionEvent e) { dialog.dispose(); }
        });

        Choice[] chosen = new Choice[1];
        Runnable applySelection = () -> {
            Profiles.Entry sel = list.getSelectedValue();
            open.setEnabled(sel != null && !sel.inUse);
            boolean copy = savedCopy(library, sel);
            delete.setEnabled(sel != null && copy && !sel.inUse);
            if (sel == null) delete.setToolTipText(null);
            else if (sel.inUse) delete.setToolTipText("That profile is already open in another TrunkDeck window.");
            else if (!copy) delete.setToolTipText("The usual profile stays. Delete a saved copy instead.");
            else delete.setToolTipText("Remove this saved copy. Recordings are kept.");
        };
        Runnable fill = () -> {
            model.clear();
            for (Profiles.Entry entry : entries) model.addElement(entry);
            int firstFree = -1;
            for (int i = 0; i < model.size(); i++) if (!model.get(i).inUse) { firstFree = i; break; }
            if (model.size() > 0) list.setSelectedIndex(firstFree >= 0 ? firstFree : 0);
            applySelection.run();
        };
        // entries is reassigned only through a holder so Fill can reload
        List<?>[] current = new List<?>[] { entries };
        Runnable reload = () -> {
            try { current[0] = Profiles.list(library); }
            catch (IOException ex) { warn(dialog, "Could not list profiles.\n" + text(ex)); return; }
            model.clear();
            @SuppressWarnings("unchecked") List<Profiles.Entry> fresh = (List<Profiles.Entry>) current[0];
            for (Profiles.Entry e : fresh) model.addElement(e);
            int firstFree = -1;
            for (int i = 0; i < model.size(); i++) if (!model.get(i).inUse) { firstFree = i; break; }
            if (model.size() > 0) list.setSelectedIndex(firstFree >= 0 ? firstFree : 0);
            applySelection.run();
        };
        fill.run();
        list.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            applySelection.run();
        });
        Runnable openSelected = () -> {
            Profiles.Entry sel = list.getSelectedValue();
            if (sel == null || sel.inUse) return;
            try {
                Profiles.Held held = Profiles.tryLock(sel.dir);
                if (held == null) {
                    warn(dialog, "That profile just opened in another window.");
                    reload.run();
                    return;
                }
                chosen[0] = new Choice(sel.dir, held);
                dialog.dispose();
            } catch (IOException ex) { warn(dialog, "Could not open that profile.\n" + text(ex)); }
        };
        open.addActionListener(e -> openSelected.run());
        delete.addActionListener(e -> {
            Profiles.Entry sel = list.getSelectedValue();
            if (sel == null || sel.inUse || !savedCopy(library, sel)) return;
            if (!confirmDelete(dialog, sel.name)) return;
            try { Profiles.delete(library, sel.dir); }
            catch (IOException ex) { warn(dialog, text(ex).isBlank() ? "Could not delete that profile." : text(ex)); }
            reload.run();
        });
        list.addMouseListener(new MouseAdapter() {
            public void mouseClicked(MouseEvent e) { if (e.getClickCount() == 2) openSelected.run(); }
        });
        make.addActionListener(e -> {
            String name = askName(dialog, library, "New profile", "Name for the new profile.", "");
            if (name == null) return;
            Map<String, String> roles = askDongles(dialog, library, null);
            if (roles == null) return;
            try {
                Path dir = Profiles.create(library, name);
                if (!roles.isEmpty()) Profiles.setTunerRoles(dir, roles);
                Profiles.Held held = Profiles.tryLock(dir);
                if (held == null) {
                    warn(dialog, "That profile just opened in another window.");
                    reload.run();
                    return;
                }
                chosen[0] = new Choice(dir, held);
                dialog.dispose();
            } catch (IOException ex) {
                warn(dialog, text(ex));
                reload.run();
            } catch (RuntimeException ex) {
                warn(dialog, ex.getMessage() == null ? "Could not create that profile." : ex.getMessage());
                reload.run();
            }
        });
        cancel.addActionListener(e -> dialog.dispose());
        dialog.pack();
        dialog.setLocationRelativeTo(null);
        SwingUtilities.invokeLater(() -> list.requestFocusInWindow());
        dialog.setVisible(true);
        return chosen[0];
    }

    /**
     * Dongles for a new profile, or for a copy when {@code existing} is that profile.
     * Null when the user cancels. Empty when none were found and the user continues;
     * the caller then leaves roles as they already are.
     */
    public static Map<String, String> askDongles(Component parent, Path library, Path existing) {
        List<Found> found = findDongles(parent, library, existing);
        if (found.isEmpty()) {
            int go = JOptionPane.showConfirmDialog(parent,
                    "No dongles were found. The profile will be saved, and you can set dongles on the Engine page after one is plugged in.",
                    "Dongles for this profile", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            return go == JOptionPane.OK_OPTION ? Map.of() : null;
        }
        Map<String, String> openElsewhere = Profiles.tunersOpenElsewhere(library, existing);
        List<Found> shown = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (Found dongle : found) {
            String who = dongle.key == null || dongle.key.isBlank() ? null : openElsewhere.get(dongle.key);
            if (who != null) notes.add(dongle.label + " is in use by " + (who.isBlank() ? "another window" : who) + ".");
            else shown.add(dongle);
        }
        if (shown.isEmpty()) {
            StringBuilder msg = new StringBuilder();
            for (int i = 0; i < notes.size(); i++) {
                if (i > 0) msg.append('\n');
                msg.append(notes.get(i));
            }
            msg.append("\n\nThe profile will be saved without those dongles. You can set them on the Engine page after the other window is stopped.");
            int go = JOptionPane.showConfirmDialog(parent, msg.toString(),
                    "Dongles for this profile", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            return go == JOptionPane.OK_OPTION ? Map.of() : null;
        }
        Map<String, String> inUse;
        try { inUse = Profiles.tunersInUse(library); }
        catch (IOException ex) { inUse = Map.of(); }
        Window owner = parent instanceof Window ? (Window) parent : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Dongles for this profile", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
        root.setBackground(Theme.BG);
        JLabel explain = new JLabel("<html><div style='width:460px'>Check the dongles this profile should use. "
                + "A dongle already open in another window stays with that window until that window is stopped. "
                + "Each window needs its own dongle. You can change these later on the Engine page.</div></html>");
        explain.setForeground(Theme.TEXT);
        root.add(explain, BorderLayout.NORTH);
        JPanel boxes = new JPanel();
        boxes.setLayout(new BoxLayout(boxes, BoxLayout.Y_AXIS));
        boxes.setOpaque(false);
        List<JCheckBox> checks = new ArrayList<>();
        for (Found dongle : shown) {
            String saved = "";
            if (existing != null) {
                try { saved = Profiles.savedRole(existing, dongle.key); }
                catch (IOException ignored) {}
            }
            boolean wasOn = existing != null && !saved.isBlank() && !saved.equalsIgnoreCase("off");
            String usedBy = dongle.key == null ? null : inUse.get(dongle.key);
            String extra = usedBy == null ? "" : " &mdash; in use by " + MonitorPage.esc(usedBy);
            JCheckBox box = new JCheckBox("<html>" + MonitorPage.esc(dongle.label) + extra + "</html>");
            box.setSelected(existing == null ? usedBy == null : wasOn);
            box.setOpaque(false);
            box.setForeground(Theme.TEXT);
            box.putClientProperty("key", dongle.key);
            box.putClientProperty("keep", wasOn ? saved : "auto");
            box.setAlignmentX(Component.LEFT_ALIGNMENT);
            checks.add(box);
            boxes.add(box);
        }
        JScrollPane scroll = new JScrollPane(boxes);
        scroll.setPreferredSize(new Dimension(500, 220));
        scroll.getViewport().setBackground(Theme.BG);
        root.add(scroll, BorderLayout.CENTER);
        JButton save = new JButton("Save profile");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(save);
        buttons.add(cancel);
        if (notes.isEmpty()) root.add(buttons, BorderLayout.SOUTH);
        else {
            JLabel note = new JLabel("<html><div style='width:460px'>" + MonitorPage.esc(String.join(" ", notes)) + "</div></html>");
            note.setForeground(Theme.DIM);
            JPanel south = new JPanel(new BorderLayout(0, 8));
            south.setOpaque(false);
            south.add(note, BorderLayout.NORTH);
            south.add(buttons, BorderLayout.SOUTH);
            root.add(south, BorderLayout.SOUTH);
        }
        dialog.setContentPane(root);
        dialog.getRootPane().setDefaultButton(save);
        Map<String, String>[] chosen = new Map[1];
        save.addActionListener(e -> {
            Map<String, String> roles = new LinkedHashMap<>();
            for (JCheckBox box : checks) {
                String key = (String) box.getClientProperty("key");
                String keep = (String) box.getClientProperty("keep");
                roles.put(key, box.isSelected() ? keep : "off");
            }
            chosen[0] = roles;
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return chosen[0];
    }

    private static List<Found> findDongles(Component parent, Path library, Path existing) {
        Window owner = parent instanceof Window ? (Window) parent : SwingUtilities.getWindowAncestor(parent);
        JDialog wait = new JDialog(owner, "Dongles", Dialog.ModalityType.APPLICATION_MODAL);
        JLabel label = new JLabel("Looking for dongles...");
        label.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        wait.setContentPane(label);
        wait.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        wait.pack();
        wait.setLocationRelativeTo(parent);
        SwingWorker<List<Found>, Void> worker = new SwingWorker<>() {
            protected List<Found> doInBackground() { return scanDongles(library, existing); }
            protected void done() { wait.dispose(); }
        };
        worker.execute();
        wait.setVisible(true);
        try { return worker.get(); }
        catch (Exception ex) { return List.of(); }
    }

    private static List<Found> scanDongles(Path library, Path existing) {
        LinkedHashMap<String, String> seen = new LinkedHashMap<>();
        try {
            List<RtlSdr.Info> rtl = RtlSdr.list();
            Profiles.restoreClaimedRtlSerials(rtl, library, existing);
            for (RtlSdr.Info d : rtl) seen.putIfAbsent(d.key(), d.label());
        } catch (Throwable ignored) {}
        try { for (AirspyR2.Info d : AirspyR2.list()) seen.putIfAbsent(d.key(), d.label()); }
        catch (Throwable ignored) {}
        try { for (SoapySdr.Info d : SoapySdr.list(3000)) seen.putIfAbsent(d.key(), d.label()); }
        catch (Throwable ignored) {}
        List<Found> out = new ArrayList<>();
        for (Map.Entry<String, String> e : seen.entrySet()) out.add(new Found(e.getKey(), e.getValue()));
        return out;
    }

    private static final class Found {
        final String key;
        final String label;
        Found(String key, String label) { this.key = key; this.label = label; }
    }

    /** Confirm before a saved copy is removed. Cancel is the default. */
    static boolean confirmDelete(Component parent, String name) {
        Object[] options = {"Delete", "Cancel"};
        int go = JOptionPane.showOptionDialog(parent,
                "Delete " + name + "?\n\nIts systems and settings are removed. Recordings are kept.",
                "Delete profile", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        return go == 0;
    }

    /** A saved copy is a direct child of library/profiles. The usual profile is not. */
    private static boolean savedCopy(Path library, Profiles.Entry sel) {
        if (sel == null || sel.dir == null || library == null) return false;
        Path parent = sel.dir.toAbsolutePath().normalize().getParent();
        return parent != null && parent.equals(library.toAbsolutePath().normalize().resolve(Profiles.DIR));
    }

    private static String askName(Component parent, Path library, String title, String message, String initial) {
        String prompt = message;
        String seed = initial == null ? "" : initial;
        while (true) {
            Object value = JOptionPane.showInputDialog(parent, prompt, title, JOptionPane.PLAIN_MESSAGE, null, null, seed);
            if (value == null) return null;
            String typed = String.valueOf(value);
            try { return Profiles.checkName(library, null, typed); }
            catch (IllegalArgumentException ex) {
                prompt = ex.getMessage() == null ? message : ex.getMessage();
                seed = typed;
            } catch (IOException ex) {
                warn(parent, "Could not check that name.\n" + text(ex));
                return null;
            }
        }
    }

    private static void warn(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, message == null || message.isBlank() ? "Could not open that profile." : message, App.NAME, JOptionPane.WARNING_MESSAGE);
    }

    private static String text(Exception ex) { return ex.getMessage() == null ? "" : ex.getMessage(); }
}
