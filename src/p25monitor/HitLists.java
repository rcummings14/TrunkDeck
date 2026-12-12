package p25monitor;

import p25monitor.nativeengine.NativeEngine;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Session frequency and talkgroup hit lists beside the active calls.
 * Preferred width follows the icon rail, or the lists keep the compact menu wide.
 * Save logs writes those lists under the profile logs folder, one folder per weekday.
 */
final class HitLists extends JPanel {
    private static final String EMPTY = "\u0000";

    private final MainFrame frame;
    private final Card frequencies = new Card("FREQUENCY HITS");
    private final Card talkgroups = new Card("TALKGROUP HITS");
    private final JCheckBox saveBox = new JCheckBox("Save logs");
    /** Ignores the checkbox listener while it is being turned back off. */
    private boolean adjusting;
    /** Local time monitoring started. Kept after stop so the last counts can still be written. */
    private LocalDateTime sessionAt;
    private boolean wasRunning;
    /** Stamp plus row text of the snapshot already queued. Unchanged counts are not written again. */
    private String lastSaved;
    private long lastToastAt;

    HitLists(MainFrame frame) {
        this.frame = frame;
        setOpaque(false);
        setBorder(new javax.swing.border.EmptyBorder(0, 12, 12, 12));
        setLayout(new BorderLayout(0, 6));
        JPanel cards = new JPanel(new GridLayout(2, 1, 0, 8));
        cards.setOpaque(false);
        cards.add(frequencies);
        cards.add(talkgroups);
        add(cards, BorderLayout.CENTER);
        saveBox.setOpaque(false);
        saveBox.setForeground(Theme.DIM);
        saveBox.setFont(Theme.ui(Font.PLAIN, 11f));
        saveBox.setFocusable(true);
        Path logs = DiagLog.directory();
        String where = logs == null ? "the profile logs folder" : String.valueOf(logs);
        saveBox.setToolTipText("<html>Save the frequency and talkgroup hit lists as CSV files, one folder per weekday, in:<br>"
                + esc(where) + "</html>");
        saveBox.setSelected(Boolean.parseBoolean(frame.app.settings.getProperty("log.hits", "false")));
        saveBox.addActionListener(e -> onSaveToggled());
        add(saveBox, BorderLayout.SOUTH);
        applyWidth();
        if (saveBox.isSelected()) restoreFolders();
    }

    /** 70 matches the icon rail (46 plus the menu's side insets); 214 matches the labeled rail. */
    void applyWidth() {
        int w = frame.compact ? 70 : 214;
        setPreferredSize(new Dimension(w, 304));
        setMinimumSize(new Dimension(60, 120));
        saveBox.setText(frame.compact ? "" : "Save logs");
        saveBox.setMinimumSize(new Dimension(16, 18));
        revalidate();
    }

    /** Called from the window timer. Skips the tables when the text has not changed. */
    void refresh() {
        List<String[]> freq = frequencyRows();
        List<String[]> tg = talkgroupSaveRows();
        List<String[]> shown = new ArrayList<>(tg.size());
        for (String[] row : tg) shown.add(new String[]{row[1], row[2]});
        frequencies.show(freq);
        talkgroups.show(shown);
        queueSave(freq, tg);
    }

    /** Writes the latest counts, then waits. Quit calls this before the engine stops. */
    void flushSave() {
        try {
            refresh();
            HitLog.flush();
        } catch (Exception ex) {
            String why = ex.getMessage();
            frame.toast("Hit log was not saved: " + (why == null || why.isBlank() ? "could not write" : why));
        }
    }

    private List<String[]> frequencyRows() {
        List<long[]> rows = new ArrayList<>(frame.nativeEngine.frequencyHitCounts());
        rows.sort((a, b) -> {
            int c = Long.compare(b[1], a[1]);
            return c != 0 ? c : Long.compare(a[0], b[0]);
        });
        List<String[]> out = new ArrayList<>(rows.size());
        for (long[] row : rows) out.add(new String[]{NativeEngine.mhzText(row[0]) + " MHz", Long.toString(row[1])});
        return out;
    }

    /** Id, name, hits. A channel name (id below 0) leaves Id blank. Same order as the list. */
    private List<String[]> talkgroupSaveRows() {
        List<NativeEngine.TalkgroupHit> hits = frame.nativeEngine.talkgroupHitCounts();
        List<String[]> out = new ArrayList<>(hits.size());
        RadioSystem system = frame.app.current;
        for (NativeEngine.TalkgroupHit h : hits) {
            String label;
            String id;
            if (h.id() >= 0) {
                id = Integer.toString(h.id());
                Talkgroup tg = system == null ? null : system.find(h.id());
                label = tg == null ? "TG " + h.id() : tg.displayName();
            } else {
                id = "";
                label = h.label() == null ? "" : h.label();
            }
            out.add(new String[]{id, label, Integer.toString(h.hits())});
        }
        out.sort((a, b) -> {
            int c = Integer.compare(Integer.parseInt(b[2]), Integer.parseInt(a[2]));
            if (c != 0) return c;
            return String.CASE_INSENSITIVE_ORDER.compare(a[1], b[1]);
        });
        return out;
    }

    /** The frequency column is the MHz number. The list still shows the MHz suffix. */
    private static List<String[]> frequencySaveRows(List<String[]> shown) {
        List<String[]> out = new ArrayList<>(shown.size());
        for (String[] row : shown) {
            String mhz = row[0];
            if (mhz.endsWith(" MHz")) mhz = mhz.substring(0, mhz.length() - 4);
            out.add(new String[]{mhz, row[1]});
        }
        return out;
    }

    private void onSaveToggled() {
        if (adjusting) return;
        boolean on = saveBox.isSelected();
        frame.app.settings.setProperty("log.hits", String.valueOf(on));
        frame.app.saveSettings();
        if (!on) return;
        Path logs = DiagLog.directory();
        if (logs == null) {
            turnSaveOff();
            frame.toast("Hit logs need the profile logs folder.");
            return;
        }
        try {
            HitLog.ensureDays(logs);
            frame.toast("Hit logs are saved by weekday in " + logs);
        } catch (IOException ex) {
            turnSaveOff();
            String why = ex.getMessage();
            frame.toast("Hit logs were not turned on: " + (why == null || why.isBlank() ? "could not create the folders" : why));
        }
    }

    private void turnSaveOff() {
        adjusting = true;
        try { saveBox.setSelected(false); }
        finally { adjusting = false; }
        frame.app.settings.setProperty("log.hits", "false");
        frame.app.saveSettings();
    }

    /** Folders for a preference that was already on. A failure leaves the preference checked. */
    private void restoreFolders() {
        Path logs = DiagLog.directory();
        if (logs == null) {
            frame.toast("Hit logs need the profile logs folder.");
            return;
        }
        try { HitLog.ensureDays(logs); }
        catch (IOException ex) {
            String why = ex.getMessage();
            frame.toast("Hit log folders were not created: " + (why == null || why.isBlank() ? "could not create them" : why));
        }
    }

    private void queueSave(List<String[]> freqShown, List<String[]> tgSave) {
        boolean running = frame.nativeEngine.isRunning();
        if (running && (!wasRunning || sessionAt == null)) sessionAt = LocalDateTime.now();
        wasRunning = running;
        if (!saveBox.isSelected() || sessionAt == null) return;
        List<String[]> freq = frequencySaveRows(freqShown);
        if (freq.isEmpty() && tgSave.isEmpty()) return;
        String key = HitLog.stamp(sessionAt) + "\n" + text(freq) + "\n" + text(tgSave);
        if (key.equals(lastSaved)) return;
        Path logs = DiagLog.directory();
        if (logs == null) return;
        lastSaved = key;
        HitLog.save(logs, sessionAt, freq, tgSave, msg -> SwingUtilities.invokeLater(() -> {
            if (key.equals(lastSaved)) lastSaved = null;
            long now = System.currentTimeMillis();
            if (now - lastToastAt < 30_000) return;
            lastToastAt = now;
            String why = msg == null || msg.isBlank() ? "could not write" : msg;
            frame.toast("Hit log was not saved: " + why);
        }));
    }

    private static String text(List<String[]> rows) {
        StringBuilder out = new StringBuilder();
        for (String[] row : rows) {
            for (int i = 0; i < row.length; i++) {
                if (i > 0) out.append('\t');
                out.append(row[i] == null ? "" : row[i]);
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;");
    }

    private static final class Card extends JPanel {
        final DefaultTableModel model;
        final JTable table;
        final JScrollPane scroll;
        String lastKey = EMPTY;

        Card(String title) {
            setLayout(new BorderLayout(0, 4));
            setBackground(Theme.PANEL);
            setOpaque(true);
            setBorder(new javax.swing.border.CompoundBorder(
                    new javax.swing.border.LineBorder(Theme.LINE, 1, true),
                    new javax.swing.border.EmptyBorder(6, 8, 6, 8)));
            JLabel heading = new JLabel(title);
            heading.setFont(Theme.ui(Font.BOLD, 11f));
            heading.setForeground(Theme.DIM);
            add(heading, BorderLayout.NORTH);

            model = new DefaultTableModel(new Object[]{"name", "count"}, 0) {
                @Override public boolean isCellEditable(int row, int column) { return false; }
            };
            model.addRow(new Object[]{"No hits yet", ""});
            table = new JTable(model) {
                @Override public String getToolTipText(MouseEvent e) {
                    int row = rowAtPoint(e.getPoint());
                    int col = columnAtPoint(e.getPoint());
                    if (row < 0 || col < 0) return null;
                    Object name = getValueAt(row, 0);
                    if (name == null || "No hits yet".equals(name.toString())) return null;
                    if (col == 0) return name.toString();
                    int hits;
                    try { hits = Integer.parseInt(String.valueOf(getValueAt(row, 1))); }
                    catch (NumberFormatException ex) { return null; }
                    return hits == 1 ? "1 hit" : hits + " hits";
                }
            };
            table.setRowHeight(19);
            table.setFont(Theme.mono(Font.PLAIN, 11f));
            table.setBackground(Theme.PANEL);
            table.setForeground(Theme.TEXT);
            table.setTableHeader(null);
            table.setFocusable(false);
            table.setRowSelectionAllowed(false);
            table.setShowGrid(false);
            table.setIntercellSpacing(new Dimension(0, 0));
            table.setFillsViewportHeight(true);
            table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
            table.getColumnModel().getColumn(0).setCellRenderer(new Cell(SwingConstants.LEFT));
            table.getColumnModel().getColumn(1).setCellRenderer(new Cell(SwingConstants.RIGHT));
            table.getColumnModel().getColumn(1).setMaxWidth(48);
            table.getColumnModel().getColumn(1).setPreferredWidth(44);

            scroll = new JScrollPane(table);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            scroll.setBackground(Theme.PANEL);
            scroll.getViewport().setBackground(Theme.PANEL);
            scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            scroll.getVerticalScrollBar().setUnitIncrement(16);
            scroll.setFocusable(false);
            scroll.getViewport().setFocusable(false);
            add(scroll, BorderLayout.CENTER);
        }

        void show(List<String[]> rows) {
            StringBuilder key = new StringBuilder();
            if (rows.isEmpty()) key.append(EMPTY);
            else for (String[] r : rows) key.append(r[0]).append('\t').append(r[1]).append('\n');
            String next = key.toString();
            if (next.equals(lastKey)) return;
            int y = scroll.getVerticalScrollBar().getValue();
            model.setRowCount(0);
            if (rows.isEmpty()) model.addRow(new Object[]{"No hits yet", ""});
            else for (String[] r : rows) model.addRow(r);
            lastKey = next;
            SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(y));
        }
    }

    private static final class Cell extends DefaultTableCellRenderer {
        Cell(int align) { setHorizontalAlignment(align); }

        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                boolean focus, int row, int column) {
            super.getTableCellRendererComponent(table, value, false, false, row, column);
            boolean empty = "No hits yet".equals(String.valueOf(table.getValueAt(row, 0)));
            setForeground(empty ? Theme.DIM : Theme.TEXT);
            setBackground(Theme.PANEL);
            setFont(table.getFont());
            setBorder(new javax.swing.border.EmptyBorder(0, 3, 0, 3));
            return this;
        }
    }
}
