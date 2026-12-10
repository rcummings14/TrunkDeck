package p25monitor;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.*;

/** Colours, fonts and hand-drawn vector icons for the TrunkDeck look. */
public final class Theme {
    private Theme() {}
    /** Window background, cards, fields and lines: they follow the chosen app background (see {@link Background}). */
    public static volatile Color BG = new Color(0x0A0E13);
    public static volatile Color PANEL = new Color(0x111821);
    public static volatile Color PANEL2 = new Color(0x18212D);
    public static volatile Color LINE = new Color(0x243244);
    /** Every other table row. */
    public static volatile Color ALT = new Color(0x141C27);
    public static final Color TEXT = new Color(0xDCE6F0);
    public static final Color DIM = new Color(0x7D8FA3);
    public static final Color CYAN = new Color(0x00E5FF);
    public static final Color AMBER = new Color(0xFFB300);
    public static final Color GREEN = new Color(0x2BFF88);
    public static final Color RED = new Color(0xFF4D5E);
    public static final Color VIOLET = new Color(0xB388FF);
    public static final Color LCD_BG = new Color(0x061015);

    private static String monoFamily;
    private static final java.util.Map<String, Font> FONT_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public static Font mono(int style, float size) {
        if (monoFamily == null) {
            String[] prefs = {"JetBrains Mono", "Cascadia Mono", "Consolas", "DejaVu Sans Mono", "Liberation Mono"};
            java.util.Set<String> have = new java.util.HashSet<>(java.util.Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            monoFamily = Font.MONOSPACED;
            for (String p : prefs) if (have.contains(p)) { monoFamily = p; break; }
        }
        return FONT_CACHE.computeIfAbsent(style + ":" + size, k -> new Font(monoFamily, style, 12).deriveFont(size));
    }

    public static Font ui(int style, float size) { return UIManager.getFont("Label.font").deriveFont(style, size); }

    public static void install() { install(CYAN); }

    // ---------------- app background ----------------

    /** Ready-made app backgrounds (all dark, so the light text stays readable); CUSTOM uses a colour the user picks. */
    public enum Background {
        MIDNIGHT("Midnight blue (standard)", 0x0A0E13), BLACK("Pure black", 0x000000), CHARCOAL("Charcoal grey", 0x111213),
        NAVY("Navy", 0x06102A), FOREST("Forest green", 0x07140D), DARK_RED("Dark red", 0x180808), PLUM("Plum", 0x140A1C),
        CUSTOM("Custom colour\u2026", 0x0A0E13);
        public final String label; public final int rgb;
        Background(String label, int rgb) { this.label = label; this.rgb = rgb; }
        @Override public String toString() { return label; }
        public static Background of(String name) { try { return valueOf(name); } catch (Exception e) { return MIDNIGHT; } }
    }

    /** Thin lines around cards and tables. MATCH uses the background's own line shade. */
    public enum LineMode {
        MATCH("Match background"), WHITE("White"), CUSTOM("Custom colour\u2026");
        public final String label;
        LineMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
        /** No colour is match; #FFFFFF is white; anything else is a custom colour. */
        public static LineMode of(Color c) {
            if (c == null) return MATCH;
            return (c.getRGB() & 0xFFFFFF) == 0xFFFFFF ? WHITE : CUSTOM;
        }
    }

    /** The chosen background now: the preset, and the base colour (for CUSTOM, the user's). */
    public static volatile Background background = Background.MIDNIGHT;
    public static volatile Color backgroundBase = new Color(0x0A0E13);
    /** Chosen outline, or null so the lines follow the background. Bright colours, including white, are kept. */
    public static volatile Color lineOverride;

    /** Keeps a picked colour dark and not too vivid, so text and the display stay readable. */
    public static Color darkEnough(Color c) {
        float[] h = Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
        return Color.getHSBColor(h[0], Math.min(h[1], 0.85f), Math.min(h[2], 0.30f));
    }

    /** BG, PANEL, PANEL2, LINE and ALT for a base colour: the same hue, a little lighter for each layer. */
    static Color[] shades(Background b, Color base) {
        if (b == Background.MIDNIGHT) return new Color[]{new Color(0x0A0E13), new Color(0x111821), new Color(0x18212D), new Color(0x243244), new Color(0x141C27)};
        float[] h = Color.RGBtoHSB(base.getRed(), base.getGreen(), base.getBlue(), null);
        float[] up = {0, 0.054f, 0.101f, 0.192f, 0.078f};
        Color[] out = new Color[5];
        for (int i = 0; i < 5; i++) out[i] = i == 0 ? base : Color.getHSBColor(h[0], h[1], Math.min(1, h[2] + up[i]));
        return out;
    }

    /** Sets the colours only (at startup, before any window exists). */
    public static void setBackground(Background b, Color custom) {
        Color base = b == Background.CUSTOM && custom != null ? darkEnough(custom) : new Color(b.rgb);
        Color[] s = shades(b, base);
        background = b; backgroundBase = base;
        BG = s[0]; PANEL = s[1]; PANEL2 = s[2]; LINE = lineOverride != null ? lineOverride : s[3]; ALT = s[4];
    }

    /** Startup, before any window exists. Null follows the background. */
    public static void setLineColor(Color c) {
        lineOverride = c;
        setBackground(background, backgroundBase);
    }

    /** Changes the outline live. Null puts the background's own lines back. The page colour is left as it is. */
    public static void applyLineColor(Color c) {
        lineOverride = c;
        applyBackground(background, backgroundBase);
    }

    /** Changes the background live: new colours, the look and feel again, then every open window's old shades swapped. */
    public static void applyBackground(Background b, Color custom) {
        Color[] old = {BG, PANEL, PANEL2, LINE, ALT};
        setBackground(b, custom);
        Color[] now = {BG, PANEL, PANEL2, LINE, ALT};
        reinstall();
        java.util.Map<Integer, Color> swap = new java.util.HashMap<>();
        for (int i = 0; i < old.length; i++) if (i != 3) swap.putIfAbsent(old[i].getRGB(), now[i]);
        boolean lineShared = false;
        for (int i = 0; i < old.length; i++) if (i != 3 && old[i].getRGB() == old[3].getRGB()) lineShared = true;
        if (!lineShared) swap.put(old[3].getRGB(), now[3]);
        java.util.Map<Integer, Color> lines = java.util.Map.of(old[3].getRGB(), now[3]);
        for (Window w : Window.getWindows()) { recolor(w, swap, lines); w.repaint(); }
    }

    static void recolor(Component c, java.util.Map<Integer, Color> swap, java.util.Map<Integer, Color> lines) {
        Color bg = c.getBackground();
        if (bg != null && !(bg instanceof javax.swing.plaf.UIResource) && swap.containsKey(bg.getRGB())) c.setBackground(swap.get(bg.getRGB()));
        if (c instanceof JComponent j && j.getBorder() != null) {
            javax.swing.border.Border nb = border(j.getBorder(), swap, lines);
            if (nb != j.getBorder()) j.setBorder(nb);
        }
        if (c instanceof Container k) for (Component ch : k.getComponents()) recolor(ch, swap, lines);
        if (c instanceof JComponent j && j.getComponentPopupMenu() != null) recolor(j.getComponentPopupMenu(), swap, lines);
    }

    /** A line border in an old shade, inside compound borders too, redrawn in the new shade. */
    static javax.swing.border.Border border(javax.swing.border.Border b, java.util.Map<Integer, Color> swap, java.util.Map<Integer, Color> lines) {
        if (b instanceof javax.swing.border.CompoundBorder cb) {
            javax.swing.border.Border o = border(cb.getOutsideBorder(), swap, lines), i = border(cb.getInsideBorder(), swap, lines);
            return o == cb.getOutsideBorder() && i == cb.getInsideBorder() ? b : new javax.swing.border.CompoundBorder(o, i);
        }
        if (b instanceof javax.swing.border.LineBorder lb && lb.getClass() == javax.swing.border.LineBorder.class) {
            Color n = mapped(lb.getLineColor(), swap, lines);
            if (n != null && !n.equals(lb.getLineColor())) return new javax.swing.border.LineBorder(n, lb.getThickness(), lb.getRoundedCorners());
        }
        if (b instanceof javax.swing.border.MatteBorder mb && mb.getMatteColor() != null) {
            Color n = mapped(mb.getMatteColor(), swap, lines);
            if (n != null && !n.equals(mb.getMatteColor())) {
                Insets in = mb.getBorderInsets();
                return new javax.swing.border.MatteBorder(in.top, in.left, in.bottom, in.right, n);
            }
        }
        return b;
    }

    /** Outline colours win over a page shade of the same RGB, so a chosen line colour still updates. */
    static Color mapped(Color c, java.util.Map<Integer, Color> swap, java.util.Map<Integer, Color> lines) {
        if (c == null) return null;
        if (lines != null && lines.containsKey(c.getRGB())) return lines.get(c.getRGB());
        return swap.get(c.getRGB());
    }

    /** Puts the look and feel (with the current accent and background) back on every window. */
    static void reinstall() {
        try {
            Class<?> fl = Class.forName("com.formdev.flatlaf.FlatLaf");
            install(accent);
            fl.getMethod("updateUI").invoke(null);
        } catch (Throwable t) { install(accent); for (Window w : Window.getWindows()) SwingUtilities.updateComponentTreeUI(w); }
    }

    /** The accent the app's controls use now (1.4.5: may follow the display colours). */
    public static volatile Color accent = CYAN;

    /**
     * Tint the whole app (1.4.5, "Tint the whole app"): FlatLaf's accent (check boxes, toggles, sliders, focus rings,
     * default buttons) and the table selection follow the display preset. Layout only; re-applies the look and feel live.
     */
    public static void applyAccent(Color a) {
        if (a == null) a = CYAN;
        if (a.equals(accent)) return;
        try {
            Class<?> fl = Class.forName("com.formdev.flatlaf.FlatLaf");
            fl.getMethod("setGlobalExtraDefaults", java.util.Map.class).invoke(null, a.equals(CYAN) ? null : java.util.Map.of("@accentColor", String.format("#%06X", a.getRGB() & 0xFFFFFF)));
            install(a);
            fl.getMethod("updateUI").invoke(null);
        } catch (Throwable t) { install(a); for (Window w : Window.getWindows()) SwingUtilities.updateComponentTreeUI(w); }
    }

    static void install(Color acc) {
        accent = acc;
        try {
            Class<?> c = Class.forName("com.formdev.flatlaf.FlatDarkLaf");
            UIManager.setLookAndFeel((LookAndFeel) c.getDeclaredConstructor().newInstance());
        } catch (Throwable t) {
            try { UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel"); } catch (Exception ignored) {}
        }
        UIManager.put("Panel.background", BG);
        UIManager.put("Component.accentColor", acc);
        UIManager.put("Component.focusColor", acc.darker());
        UIManager.put("Component.arc", 10);
        UIManager.put("Button.arc", 12);
        UIManager.put("TextComponent.arc", 10);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("Table.background", PANEL);
        UIManager.put("Table.alternateRowColor", ALT);
        UIManager.put("Table.selectionBackground", acc.equals(CYAN) ? new Color(0x0D3B4A) : ScannerDisplay.mix(PANEL, acc, 0.28));
        UIManager.put("Table.selectionForeground", Color.WHITE);
        UIManager.put("Table.gridColor", LINE);
        UIManager.put("Table.rowHeight", 26);
        UIManager.put("TableHeader.background", PANEL2);
        UIManager.put("TableHeader.foreground", DIM);
        UIManager.put("TextField.background", PANEL2);
        UIManager.put("PasswordField.background", PANEL2);
        UIManager.put("TextArea.background", PANEL2);
        UIManager.put("ComboBox.background", PANEL2);
        UIManager.put("List.background", PANEL);
        UIManager.put("ScrollPane.background", PANEL);
        UIManager.put("Viewport.background", PANEL);
        UIManager.put("TitlePane.background", BG);
        UIManager.put("Label.foreground", TEXT);
    }

    // ---------------- icons ----------------
    public enum Glyph { MONITOR, TALKGROUPS, SYSTEMS, STREAMS, RECORDINGS, HELP, PLAY, PAUSE, STOP, STAR, MUTE, REC, IMPORT, EXPORT, PLUS, TRASH, RADIO, APPLY, SEARCH, FOLDER, MINI }

    public static Icon icon(Glyph g, int size, Color c) { return new VectorIcon(g, size, c); }

    static final class VectorIcon implements Icon {
        final Glyph g; final int s; final Color c;
        VectorIcon(Glyph g, int s, Color c) { this.g = g; this.s = s; this.c = c; }
        public int getIconWidth() { return s; }
        public int getIconHeight() { return s; }

        public void paintIcon(Component comp, Graphics gr, int x, int y) {
            Graphics2D g2 = (Graphics2D) gr.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x, y);
            g2.scale(s / 24.0, s / 24.0);
            g2.setColor(comp != null && !comp.isEnabled() ? DIM.darker() : c);
            g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (g) {
                case MINI: // 1.5.0 Display only: a small display (two bars and a line of text)
                    g2.draw(new RoundRectangle2D.Double(2, 6, 20, 12, 3, 3));
                    g2.draw(new Line2D.Double(5, 9.5, 19, 9.5)); g2.draw(new Line2D.Double(5, 12, 13, 12)); g2.draw(new Line2D.Double(5, 14.5, 19, 14.5));
                    break;
                case MONITOR: // waveform / pulse
                    Path2D p = new Path2D.Double();
                    p.moveTo(2, 12); p.lineTo(6, 12); p.lineTo(8.5, 5); p.lineTo(12, 19); p.lineTo(15, 8); p.lineTo(17, 12); p.lineTo(22, 12);
                    g2.draw(p); break;
                case TALKGROUPS: // list with bullets
                    for (int i = 0; i < 3; i++) { g2.fill(new Ellipse2D.Double(3, 4.5 + i * 6.5, 3, 3)); g2.draw(new Line2D.Double(9, 6 + i * 6.5, 21, 6 + i * 6.5)); }
                    break;
                case SYSTEMS: // tower
                    g2.draw(new Line2D.Double(12, 9, 7, 22)); g2.draw(new Line2D.Double(12, 9, 17, 22)); g2.draw(new Line2D.Double(9, 16, 15, 16));
                    g2.fill(new Ellipse2D.Double(10, 5, 4, 4));
                    g2.draw(new Arc2D.Double(6, 1, 12, 12, 30, 120, Arc2D.OPEN)); g2.draw(new Arc2D.Double(2, -3, 20, 20, 35, 110, Arc2D.OPEN));
                    break;
                case STREAMS: // broadcast waves
                    g2.fill(new Ellipse2D.Double(10, 10, 4, 4));
                    g2.draw(new Arc2D.Double(6, 6, 12, 12, -50, 100, Arc2D.OPEN)); g2.draw(new Arc2D.Double(6, 6, 12, 12, 130, 100, Arc2D.OPEN));
                    g2.draw(new Arc2D.Double(2, 2, 20, 20, -50, 100, Arc2D.OPEN)); g2.draw(new Arc2D.Double(2, 2, 20, 20, 130, 100, Arc2D.OPEN));
                    break;
                case RECORDINGS: // cassette-ish reels
                    g2.draw(new RoundRectangle2D.Double(2, 5, 20, 14, 4, 4)); g2.draw(new Ellipse2D.Double(5, 9, 5, 5)); g2.draw(new Ellipse2D.Double(14, 9, 5, 5));
                    g2.draw(new Line2D.Double(7.5, 14, 16.5, 14)); break;
                case HELP:
                    g2.draw(new Ellipse2D.Double(2.5, 2.5, 19, 19));
                    Path2D q = new Path2D.Double(); q.moveTo(9, 9.5); q.curveTo(9, 5.5, 15, 5.5, 15, 9.5); q.curveTo(15, 12, 12, 12, 12, 14.5);
                    g2.draw(q); g2.fill(new Ellipse2D.Double(10.8, 16.5, 2.4, 2.4)); break;
                case PLAY: { Path2D t = new Path2D.Double(); t.moveTo(7, 4); t.lineTo(20, 12); t.lineTo(7, 20); t.closePath(); g2.fill(t); break; }
                case PAUSE:
                    g2.fill(new RoundRectangle2D.Double(6, 4, 4, 16, 1.5, 1.5));
                    g2.fill(new RoundRectangle2D.Double(14, 4, 4, 16, 1.5, 1.5));
                    break;
                case STOP: g2.fill(new RoundRectangle2D.Double(5, 5, 14, 14, 3, 3)); break;
                case STAR: {
                    Path2D st = new Path2D.Double();
                    for (int i = 0; i < 10; i++) {
                        double r = i % 2 == 0 ? 10 : 4.2, a = Math.PI / 2 + i * Math.PI / 5;
                        double px = 12 + r * Math.cos(a), py = 12.5 - r * Math.sin(a);
                        if (i == 0) st.moveTo(px, py); else st.lineTo(px, py);
                    }
                    st.closePath(); g2.fill(st); break;
                }
                case MUTE: {
                    Path2D sp = new Path2D.Double(); sp.moveTo(3, 9); sp.lineTo(7, 9); sp.lineTo(12, 4.5); sp.lineTo(12, 19.5); sp.lineTo(7, 15); sp.lineTo(3, 15); sp.closePath();
                    g2.fill(sp); g2.draw(new Line2D.Double(15, 9, 21, 15)); g2.draw(new Line2D.Double(21, 9, 15, 15)); break;
                }
                case REC: g2.fill(new Ellipse2D.Double(5, 5, 14, 14)); break;
                case IMPORT: g2.draw(new Line2D.Double(12, 3, 12, 15)); g2.draw(new Line2D.Double(7, 10, 12, 15)); g2.draw(new Line2D.Double(17, 10, 12, 15));
                    g2.draw(new Line2D.Double(4, 20, 20, 20)); break;
                case EXPORT: g2.draw(new Line2D.Double(12, 15, 12, 3)); g2.draw(new Line2D.Double(7, 8, 12, 3)); g2.draw(new Line2D.Double(17, 8, 12, 3));
                    g2.draw(new Line2D.Double(4, 20, 20, 20)); break;
                case PLUS: g2.draw(new Line2D.Double(12, 4, 12, 20)); g2.draw(new Line2D.Double(4, 12, 20, 12)); break;
                case TRASH: g2.draw(new Line2D.Double(4, 6, 20, 6)); g2.draw(new RoundRectangle2D.Double(6, 6, 12, 15, 3, 3)); g2.draw(new Line2D.Double(10, 3, 14, 3)); break;
                case RADIO: g2.draw(new RoundRectangle2D.Double(6, 7, 12, 15, 3, 3)); g2.draw(new Line2D.Double(15, 7, 15, 1.5));
                    g2.fill(new RoundRectangle2D.Double(8.5, 9.5, 7, 4, 1, 1)); break;
                case APPLY: g2.draw(new Arc2D.Double(4, 4, 16, 16, 60, 290, Arc2D.OPEN));
                    Path2D ar = new Path2D.Double(); ar.moveTo(15, 2.5); ar.lineTo(19.5, 5.5); ar.lineTo(15, 9); g2.draw(ar); break;
                case SEARCH: g2.draw(new Ellipse2D.Double(3, 3, 13, 13)); g2.draw(new Line2D.Double(14.5, 14.5, 21, 21)); break;
                case FOLDER: { Path2D f = new Path2D.Double(); f.moveTo(2, 6); f.lineTo(9, 6); f.lineTo(11, 8); f.lineTo(22, 8); f.lineTo(22, 19); f.lineTo(2, 19); f.closePath(); g2.draw(f); break; }
            }
            g2.dispose();
        }
    }

    /** App logo: stylised tower + pulse in a rounded square. Also used to make the window/taskbar icon. */
    /** The TrunkDeck logo (1.4.5: scanner console, see {@link Logo}); transparent outside its rounded square. */
    public static Image logo(int size) { return Logo.image(size); }
}
