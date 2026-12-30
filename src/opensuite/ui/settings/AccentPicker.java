package opensuite.ui.settings;


import opensuite.i18n.I18n;
import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * The accent colour picker: a row of ready-made colours, a saturation and
 * brightness square with a hue bar for any other, a hex field, and a preview
 * of the logo, a button, a tab, a link and a progress bar in both themes, so
 * the colour is seen where it will be used before the restart.
 */
final class AccentPicker {
    private AccentPicker() {}

    /** Ready-made colours, in the order they are offered. */
    static final Object[][] PRESETS = {
        {"Open Suite blue", 0x26639C}, {"Ocean", 0x1E7BC0}, {"Azure", 0x2F8BD0}, {"Sky", 0x3A9AD9}, {"Royal", 0x2D6CDF},
        {"Cobalt", 0x2457A6}, {"Navy", 0x1F4E79}, {"Cornflower", 0x4A7FD6},
        {"Cyan", 0x0096C7}, {"Teal", 0x008C99}, {"Aqua", 0x00A2B9}, {"Deep teal", 0x00707A},
        {"Emerald", 0x1E8E5A}, {"Jade", 0x00936E}, {"Forest", 0x2E7D4F}, {"Olive", 0x6B8E23},
        {"Indigo", 0x4B4FB8}, {"Violet", 0x6A4BC4}, {"Purple", 0x7B3FA0}, {"Plum", 0x8E3B78},
        {"Magenta", 0xB8327A}, {"Crimson", 0xB3263E}, {"Slate", 0x4A5A6E}, {"Graphite", 0x3C3F44},
    };

    /** Show the picker. Returns the colour chosen, or null when cancelled. */
    static Color show(Component parent, Color current) {
        Color[] out = {null};
        JDialog d = dialog(parent, current, out);
        d.setVisible(true);
        return out[0];
    }

    /** The picker, built and laid out but not shown; Apply puts the colour in {@code out[0]}. */
    static JDialog dialog(Component parent, Color current, Color[] out) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog d = new JDialog(owner, I18n.t("Accent colour"), Dialog.ModalityType.APPLICATION_MODAL);
        Model m = new Model(current);

        // Ready-made colours.
        JPanel presets = new JPanel(new GridLayout(0, 12, Ui.em(6), Ui.em(6)));
        presets.setOpaque(false);
        for (Object[] p : PRESETS) presets.add(new Swatch(m, (String) p[0], new Color((Integer) p[1])));

        // Any other colour.
        SvSquare sv = new SvSquare(m);
        HueBar hue = new HueBar(m);
        JTextField hex = Ui.field(Theme.hex(current), 8);
        JLabel hexNote = new JLabel(" ");
        hexNote.setForeground(Theme.MUTED);
        boolean[] typing = {false};
        hex.getDocument().addDocumentListener(new DocumentListener() {
            void changed() {
                Color c = Theme.parseAccent(hex.getText());
                hexNote.setText(c == null ? I18n.t("Enter a colour as #RRGGBB") : " ");
                if (c == null) return;
                typing[0] = true;
                try { m.set(c); } finally { typing[0] = false; }
            }
            public void insertUpdate(DocumentEvent e) { changed(); }
            public void removeUpdate(DocumentEvent e) { changed(); }
            public void changedUpdate(DocumentEvent e) { changed(); }
        });
        m.listen(() -> {
            if (!typing[0]) SwingUtilities.invokeLater(() -> {
                if (!Theme.hex(m.colour).equalsIgnoreCase(hex.getText().strip())) hex.setText(Theme.hex(m.colour));
            });
        });

        JPanel custom = new JPanel(new BorderLayout(Ui.em(10), 0));
        custom.setOpaque(false);
        custom.add(sv, BorderLayout.CENTER);
        custom.add(hue, BorderLayout.EAST);

        JPanel hexRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        hexRow.setOpaque(false);
        hexRow.add(opensuite.ui.Sections.caption(I18n.t("Hex:")));
        hexRow.add(hex);
        hexRow.add(hexNote);

        Preview preview = new Preview(m);
        JLabel contrast = new JLabel(" ");
        Runnable check = () -> {
            double onWhite = ratio(m.colour, Color.WHITE);
            contrast.setForeground(onWhite < 3 ? new Color(0xB2, 0x4A, 0x00) : Theme.MUTED);
            contrast.setText(onWhite < 3
                    ? I18n.t("This colour is light: links and the chosen tab will be hard to read on the light theme.")
                    : I18n.t("Contrast against white: {0} to 1{1}", String.format("%.1f", onWhite), onWhite >= 4.5 ? I18n.t(", good for text.") : I18n.t(", fine for buttons and lines.")));
        };
        m.listen(check);
        check.run();

        JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.add(section("Colours"));
        left.add(presets);
        left.add(Box.createVerticalStrut(Ui.em(14)));
        left.add(section("Custom"));
        left.add(custom);
        left.add(Box.createVerticalStrut(Ui.em(8)));
        left.add(hexRow);
        for (Component c : left.getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel right = new JPanel(new BorderLayout(0, Ui.em(6)));
        right.setOpaque(false);
        right.add(section("Preview"), BorderLayout.NORTH);
        right.add(preview, BorderLayout.CENTER);

        JPanel body = new JPanel(new BorderLayout(Ui.em(18), 0));
        body.setBorder(Ui.pad(14, 18, 6, 18));
        body.add(left, BorderLayout.CENTER);
        body.add(right, BorderLayout.EAST);
        JPanel note = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        note.setBorder(Ui.pad(4, 18, 0, 18));
        note.add(contrast);

        JButton reset = Ui.button(I18n.t("Default"), I18n.t("the project's own colour, {0}", Theme.hex(Theme.DEFAULT_ACCENT)));
        JButton ok = Ui.primaryButton(I18n.t("Apply"), I18n.t("use this colour; the application restarts"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        reset.addActionListener(e -> m.set(Theme.DEFAULT_ACCENT));
        ok.addActionListener(e -> { out[0] = m.colour; d.dispose(); });
        cancel.addActionListener(e -> d.dispose());
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(Ui.pad(10, 18, 12, 18));
        bar.add(reset, BorderLayout.WEST);
        JPanel okc = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        okc.add(ok);
        okc.add(cancel);
        bar.add(okc, BorderLayout.EAST);

        JPanel south = new JPanel(new BorderLayout());
        south.add(note, BorderLayout.NORTH);
        south.add(bar, BorderLayout.SOUTH);
        JPanel root = new JPanel(new BorderLayout());
        root.add(body, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        d.setContentPane(root);
        d.getRootPane().setDefaultButton(ok);
        d.getRootPane().registerKeyboardAction(e -> d.dispose(),
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        d.pack();
        d.setResizable(false);
        d.setLocationRelativeTo(parent);
        return d;
    }

    private static JLabel section(String text) {
        JLabel l = new JLabel(opensuite.i18n.I18n.t(text));
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setBorder(Ui.pad(0, 0, 6, 0));
        return l;
    }

    /** WCAG contrast ratio between two colours, 1 to 21. */
    static double ratio(Color a, Color b) {
        double la = Theme.luminance(a), lb = Theme.luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** The colour being chosen, held as hue, saturation and brightness so the square keeps its hue at black. */
    static final class Model {
        Color colour;
        float h, s, v;
        private final List<Runnable> listeners = new ArrayList<>();

        Model(Color c) { set(c); }

        void listen(Runnable r) { listeners.add(r); }

        void set(Color c) {
            float[] hsv = Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
            if (hsv[1] > 0 && hsv[2] > 0) h = hsv[0];   // grey or black has no hue of its own: keep the last
            if (hsv[2] > 0) s = hsv[1];
            v = hsv[2];
            colour = new Color(c.getRGB() & 0xFFFFFF);
            fire();
        }

        void setHsv(float h, float s, float v) {
            this.h = h; this.s = clamp(s); this.v = clamp(v);
            colour = new Color(Color.HSBtoRGB(this.h, this.s, this.v) & 0xFFFFFF);
            fire();
        }

        private void fire() { for (Runnable r : listeners) r.run(); }

        private static float clamp(float f) { return Math.max(0f, Math.min(1f, f)); }
    }

    /** One ready-made colour: a disc, ringed when it is the colour chosen. */
    private static final class Swatch extends JComponent {
        private final Model m;
        private final Color c;
        private boolean hover;

        Swatch(Model m, String name, Color c) {
            this.m = m;
            this.c = c;
            setName(name);
            setToolTipText(I18n.t(name) + "  " + Theme.hex(c));
            setPreferredSize(new Dimension(Ui.em(24), Ui.em(24)));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            m.listen(this::repaint);
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { m.set(c); }
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        // A plain JComponent has no accessible context of its own (it returns null), so a screen
        // reader is given one that names the colour.
        @Override public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {
                @Override public javax.accessibility.AccessibleRole getAccessibleRole() { return javax.accessibility.AccessibleRole.RADIO_BUTTON; }
                @Override public String getAccessibleName() { return getName(); }
            };
            return accessibleContext;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int d = Math.min(getWidth(), getHeight()) - 2, x = (getWidth() - d) / 2, y = (getHeight() - d) / 2;
            boolean on = (m.colour.getRGB() & 0xFFFFFF) == (c.getRGB() & 0xFFFFFF);
            int inset = on || hover ? Math.max(3, d / 7) : 0;
            if (on || hover) {
                g2.setColor(on ? c : Theme.BORDER);
                g2.setStroke(new BasicStroke(2f));
                g2.drawOval(x + 1, y + 1, d - 2, d - 2);
            }
            g2.setColor(c);
            g2.fillOval(x + inset, y + inset, d - 2 * inset, d - 2 * inset);
            if (on) {
                // A tick, in the colour that reads on this one.
                g2.setColor(Theme.luminance(c) > 0.5 ? new Color(0x1C, 0x1C, 0x1C) : Color.WHITE);
                g2.setStroke(new BasicStroke(Math.max(1.6f, d / 12f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                float cx = x + d / 2f, cy = y + d / 2f, u = d / 6f;
                java.awt.geom.Path2D t = new java.awt.geom.Path2D.Float();
                t.moveTo(cx - u, cy);
                t.lineTo(cx - u / 4, cy + u * 0.8f);
                t.lineTo(cx + u * 1.1f, cy - u * 0.8f);
                g2.draw(t);
            }
            g2.dispose();
        }
    }

    /** Saturation across, brightness down, for the hue on the bar. */
    private static final class SvSquare extends JComponent {
        private final Model m;
        private java.awt.image.BufferedImage cache;
        private float cachedHue = -1;

        SvSquare(Model m) {
            this.m = m;
            setPreferredSize(new Dimension(Ui.em(260), Ui.em(150)));
            setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
            m.listen(this::repaint);
            MouseAdapter drag = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { pick(e); }
                @Override public void mouseDragged(MouseEvent e) { pick(e); }
            };
            addMouseListener(drag);
            addMouseMotionListener(drag);
        }

        private void pick(MouseEvent e) {
            m.setHsv(m.h, e.getX() / (float) (getWidth() - 1), 1f - e.getY() / (float) (getHeight() - 1));
        }

        @Override protected void paintComponent(Graphics g) {
            int w = getWidth(), h = getHeight();
            if (cache == null || cache.getWidth() != w || cache.getHeight() != h || cachedHue != m.h) {
                cache = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
                for (int x = 0; x < w; x++)
                    for (int y = 0; y < h; y++)
                        cache.setRGB(x, y, Color.HSBtoRGB(m.h, x / (float) (w - 1), 1f - y / (float) (h - 1)));
                cachedHue = m.h;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.drawImage(cache, 0, 0, null);
            g2.setColor(Theme.BORDER);
            g2.drawRect(0, 0, w - 1, h - 1);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int px = Math.round(m.s * (w - 1)), py = Math.round((1 - m.v) * (h - 1)), r = Ui.em(6);
            g2.setStroke(new BasicStroke(2f));
            g2.setColor(Color.WHITE);
            g2.drawOval(px - r, py - r, 2 * r, 2 * r);
            g2.setStroke(new BasicStroke(1f));
            g2.setColor(new Color(0, 0, 0, 120));
            g2.drawOval(px - r - 1, py - r - 1, 2 * r + 2, 2 * r + 2);
            g2.dispose();
        }
    }

    /** The hue, top to bottom. */
    private static final class HueBar extends JComponent {
        private final Model m;

        HueBar(Model m) {
            this.m = m;
            setPreferredSize(new Dimension(Ui.em(18), Ui.em(150)));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            m.listen(this::repaint);
            MouseAdapter drag = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { pick(e); }
                @Override public void mouseDragged(MouseEvent e) { pick(e); }
            };
            addMouseListener(drag);
            addMouseMotionListener(drag);
        }

        private void pick(MouseEvent e) {
            float hue = Math.max(0f, Math.min(0.999f, e.getY() / (float) (getHeight() - 1)));
            // A grey picked from the square has no saturation to show a hue in: lift it so the bar is felt.
            m.setHsv(hue, m.s < 0.05f ? 0.75f : m.s, m.v < 0.05f ? 0.75f : m.v);
        }

        @Override protected void paintComponent(Graphics g) {
            int w = getWidth(), h = getHeight();
            Graphics2D g2 = (Graphics2D) g.create();
            for (int y = 0; y < h; y++) {
                g2.setColor(new Color(Color.HSBtoRGB(y / (float) (h - 1), 1f, 1f)));
                g2.drawLine(0, y, w - 1, y);
            }
            g2.setColor(Theme.BORDER);
            g2.drawRect(0, 0, w - 1, h - 1);
            int py = Math.round(m.h * (h - 1));
            g2.setColor(Color.WHITE);
            g2.setStroke(new BasicStroke(2f));
            g2.drawRect(1, py - 3, w - 3, 6);
            g2.setColor(new Color(0, 0, 0, 120));
            g2.setStroke(new BasicStroke(1f));
            g2.drawRect(0, py - 4, w - 1, 8);
            g2.dispose();
        }
    }

    /** The colour where it is used: the logo, a button, a tab, a link, a choice and a progress bar, light and dark. */
    private static final class Preview extends JComponent {
        private final Model m;

        Preview(Model m) {
            this.m = m;
            setPreferredSize(new Dimension(Ui.em(250), Ui.em(300)));
            m.listen(this::repaint);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int half = getHeight() / 2;
            panel(g2, 0, getWidth(), half - 3, false);
            panel(g2, half + 3, getWidth(), getHeight() - half - 3, true);
            g2.dispose();
        }

        private void panel(Graphics2D g, int top, int w, int h, boolean dark) {
            Color c = m.colour;
            Color bg = dark ? new Color(0x2B, 0x2D, 0x30) : new Color(0xFA, 0xFA, 0xFA);
            Color text = dark ? new Color(0xDD, 0xDD, 0xDD) : new Color(0x2B, 0x2B, 0x2B);
            Color line = dark ? new Color(0x45, 0x48, 0x4C) : new Color(0xDF, 0xDF, 0xDF);
            Color on = Theme.luminance(c) > 0.5 ? new Color(0x1C, 0x1C, 0x1C) : Color.WHITE;
            Color link = dark ? Theme.shade(c, 1.45f) : Theme.shade(c, 0.8f);
            g.setColor(bg);
            g.fillRoundRect(0, top, w, h, 8, 8);
            g.setColor(line);
            g.drawRoundRect(0, top, w - 1, h - 1, 8, 8);
            Font base = getFont() == null ? UIManager.getFont("Label.font") : getFont();
            int pad = Ui.em(12), y = top + pad;

            // The logo and the name.
            int logo = Ui.em(26);
            cloud(g, pad, y, logo, dark ? new Color(0x8A, 0x8A, 0x8E) : new Color(0x41, 0x41, 0x43), c);
            g.setFont(base.deriveFont(Font.BOLD, base.getSize2D() * 1.6f));
            FontMetrics fm = g.getFontMetrics();
            int tx = pad + logo + Ui.em(8), ty = y + (logo + fm.getAscent() - fm.getDescent()) / 2;
            g.setColor(dark ? text : new Color(0x41, 0x41, 0x43));
            g.drawString("Open ", tx, ty);
            g.setColor(c);
            g.drawString("Suite", tx + fm.stringWidth("Open "), ty);
            y += logo + Ui.em(10);

            // Tabs, the chosen one underlined.
            g.setFont(base);
            fm = g.getFontMetrics();
            int x = pad;
            String[] tabs = {I18n.t("Proxy"), I18n.t("Target"), I18n.t("Repeater")};
            for (int i = 0; i < tabs.length; i++) {
                int tw = fm.stringWidth(tabs[i]);
                g.setColor(i == 0 ? text : (dark ? new Color(0xA0, 0xA0, 0xA0) : new Color(0x6B, 0x6B, 0x6B)));
                g.drawString(tabs[i], x, y + fm.getAscent());
                if (i == 0) {
                    g.setColor(dark ? Theme.shade(c, 1.25f) : c);
                    g.fillRect(x - 2, y + fm.getHeight() + 2, tw + 4, 3);
                }
                x += tw + Ui.em(16);
            }
            y += fm.getHeight() + Ui.em(12);

            // A primary button and a link.
            String label = I18n.t("Scan");
            int bw = fm.stringWidth(label) + Ui.em(28), bh = fm.getHeight() + Ui.em(8);
            g.setColor(c);
            g.fillRoundRect(pad, y, bw, bh, 6, 6);
            g.setColor(on);
            g.setFont(base.deriveFont(Font.BOLD));
            FontMetrics bf = g.getFontMetrics();
            g.drawString(label, pad + (bw - bf.stringWidth(label)) / 2, y + (bh + bf.getAscent() - bf.getDescent()) / 2);
            g.setFont(base);
            int lx = pad + bw + Ui.em(14), ly = y + (bh + fm.getAscent() - fm.getDescent()) / 2;
            g.setColor(link);
            g.drawString(I18n.t("Open the report"), lx, ly);
            g.drawLine(lx, ly + 2, lx + fm.stringWidth(I18n.t("Open the report")), ly + 2);
            y += bh + Ui.em(10);

            // A chosen option and a progress bar.
            int r = Ui.em(12);
            g.setColor(c);
            g.setStroke(new BasicStroke(1.5f));
            g.drawOval(pad, y, r, r);
            int dot = Math.max(4, r / 2);
            g.fillOval(pad + (r - dot) / 2, y + (r - dot) / 2, dot, dot);
            g.setColor(text);
            g.drawString(I18n.t("Crawl and audit"), pad + r + Ui.em(6), y + (r + fm.getAscent() - fm.getDescent()) / 2);
            int barX = pad + r + Ui.em(6) + fm.stringWidth(I18n.t("Crawl and audit")) + Ui.em(14), barW = w - barX - pad;
            if (barW > 20) {
                int bhh = Ui.em(6), by = y + (r - bhh) / 2;
                g.setColor(line);
                g.fillRoundRect(barX, by, barW, bhh, bhh, bhh);
                g.setColor(c);
                g.fillRoundRect(barX, by, barW * 3 / 5, bhh, bhh, bhh);
            }
        }

        /** The Open Suite cloud, the left part grey and the right part the colour. */
        private static void cloud(Graphics2D g, int x, int y, int size, Color left, Color right) {
            float k = size / 400f;
            Area a = new Area();
            float[][] circles = {{92, 248, 62}, {142, 190, 58}, {211, 180, 95}, {300, 241, 69}};
            for (float[] c : circles) a.add(new Area(new Ellipse2D.Float((c[0] - c[2]) * k, (c[1] + 2.5f - c[2]) * k, 2 * c[2] * k, 2 * c[2] * k)));
            a.add(new Area(new Rectangle2D.Float(92 * k, 202.5f * k, 208 * k, 110 * k)));
            a.transform(java.awt.geom.AffineTransform.getTranslateInstance(x, y));
            Area l = new Area(a), r = new Area(a);
            l.intersect(new Area(new Rectangle2D.Float(x, y, 140 * k, size)));
            r.intersect(new Area(new Rectangle2D.Float(x + 152 * k, y, 248 * k, size)));
            g.setColor(left);
            g.fill(l);
            g.setColor(right);
            g.fill(r);
        }
    }
}
