package osertsuite.decoder;


import osertsuite.i18n.I18n;
import osertsuite.core.Bytes;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A vertical chain of stages. Each transform applied to a stage appends its
 * result below as a new stage, so a nested encoding is peeled one layer at a
 * time and every intermediate form stays on screen.
 */
public class DecoderTool implements ToolModule {

    private static final int CONTROL_WIDTH = 172 + Math.round(9.5f * Ui.fontGrowth());   // 191 at 13px, as measured
    private static final int RADIO_ROW = Ui.roomy(21);
    private static final int STAGE_HEIGHT = RADIO_ROW + 5 + 4 * Ui.tall(22) + 15;   // 129, or 140 at 13px

    private final JPanel root = new JPanel(new BorderLayout(0, 6));
    private final JPanel column = new JPanel();
    private final List<Stage> stages = new ArrayList<>();

    private RecipeBook recipes;
    private final RecipeLibrary library = new RecipeLibrary(() -> recipeOfChain(" "), this::runRecipe);

    /** Suppresses the editor and combo listeners while the chain is rebuilt. */
    private boolean updating;

    public DecoderTool() {
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        column.setOpaque(false);

        JPanel holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.add(column, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setBackground(osertsuite.ui.Theme.BG);
        scroll.getVerticalScrollBar().setUnitIncrement(25);

        // 20px under the tab strip, 10px at the sides, on the page colour.
        root.setBackground(osertsuite.ui.Theme.BG);
        root.setBorder(Ui.pad(20, 10, 10, 10));
        root.add(osertsuite.ui.SideDock.build(scroll, List.of(new osertsuite.ui.SideDock.Item(I18n.t("Library"), library,
                osertsuite.ui.Glyphs.book(14, osertsuite.ui.Theme.ICON))), false, true,
                Ui.em(430), null, null), BorderLayout.CENTER);

        setData(new byte[0]);
    }

    @Override public String name() { return "decoder"; }

    @Override public Tab[] tabs() { return new Tab[]{ new Tab("decoder", root) }; }

    @Override public java.io.Serializable saveState() {
        if (stages.isEmpty()) return null;
        String input = stages.get(0).area.getText();
        return (input == null || input.isEmpty()) ? null : input;
    }

    @Override public void restoreState(java.io.Serializable state) {
        // Setting the first stage's text fires its listener, which re-runs the
        // whole decode pipeline and so rebuilds Swing components. Do it on the
        // event thread: restoreToolStates() runs on the project-restore thread
        // while layout may hold the AWT tree lock, and mutating a document off
        // that thread can deadlock the two.
        if (!SwingUtilities.isEventDispatchThread()) {
            try {
                SwingUtilities.invokeAndWait(() -> restoreState(state));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) throw re;
                if (cause instanceof Error err) throw err;
                throw new RuntimeException(cause);
            }
            return;
        }
        if (state instanceof String s && !stages.isEmpty()) stages.get(0).area.setText(s);
    }

    @Override public void init(SuiteContext ctx) {
        recipes = new RecipeBook(ctx.settings());
        library.setBook(recipes);
        ctx.registerSink("decoder", (svc, req, resp, caption) -> {
            byte[] data = req != null ? req.raw() : resp != null ? resp.raw() : new byte[0];
            SwingUtilities.invokeLater(() -> setData(data));
        });
    }

    // ---- the chain ----

    /** Replace everything with a single stage holding these bytes. */
    private void setData(byte[] data) {
        stages.clear();
        Stage first = new Stage(true);
        first.data = data == null ? new byte[0] : data;
        chooseView(first);
        stages.add(first);
        render(first);
        relayout();
    }

    /**
     * Recompute every stage from the first editor downwards, adding the stage
     * a transform produces and dropping anything left over below the chain.
     */
    private void rerun() {
        Stage first = stages.get(0);
        first.data = read(first);
        int i = 0;
        while (i < stages.size()) {
            Stage s = stages.get(i);
            s.clearError();
            if (s.opKind == null) break;
            byte[] out;
            try {
                out = s.crypto != null ? s.crypto.run(s.data, s.cryptoValues) : Transforms.apply(s.opKind, s.opName, s.data);
            } catch (Exception ex) {
                out = s.data;                    // malformed input leaves the data alone
                s.showError(describe(ex));
            }
            Stage next;
            if (i + 1 < stages.size()) {
                next = stages.get(i + 1);
                next.data = out;
            } else {
                next = new Stage(false);
                next.data = out;
                chooseView(next);
                stages.add(next);
            }
            render(next);
            i++;
        }
        dropBelow(i);
        relayout();
    }

    // ---- recipes ----

    private void say(String message) { library.say(message); }

    RecipeLibrary library() { return library; }

    /** The operations applied down the chain, as a recipe of this name. */
    Recipe recipeOfChain(String name) {
        List<Recipe.Step> steps = new ArrayList<>();
        for (Stage s : stages) {
            if (s.opKind == null) break;
            steps.add(new Recipe.Step(s.opKind, s.opName, s.crypto != null ? new java.util.LinkedHashMap<>(s.cryptoValues) : Map.of()));
        }
        return new Recipe(name, List.copyOf(steps));
    }

    String recipeProblem() { return library.problem(); }

    /**
     * Run the recipe on the data in the first pane, one pane per step. A step this Decoder does not know, or a key that was
     * asked for and not given, stops the run there and says so; the panes made before stay.
     */
    void runRecipe(Recipe recipe) {
        say("");
        if (recipe.steps().isEmpty()) { say("the recipe has no steps"); return; }
        try { replay(recipe); }
        catch (RuntimeException e) { say("stopped: " + describe(e)); }   // no window to ask for a key in, for one
    }

    private void replay(Recipe recipe) {
        dropBelow(0);
        Stage first = stages.get(0);
        first.opKind = null;
        first.opName = null;
        first.crypto = null;
        rerun();
        for (int i = 0; i < recipe.steps().size(); i++) {
            Recipe.Step step = recipe.steps().get(i);
            Stage at = stages.get(i);
            if (Transforms.CRYPTO.equals(step.kind())) {
                CryptoOp op = CryptoOps.find(step.name());
                if (op == null) { say("this Decoder has no operation \"" + step.name() + "\""); return; }
                Map<String, String> values = new java.util.LinkedHashMap<>(CryptoOps.initial(op));
                for (CryptoOp.Setting known : op.settings()) if (step.values().containsKey(known.id())) values.put(known.id(), step.values().get(known.id()));
                if (Recipe.needsKey(step)) {
                    values = CryptoSettingsDialog.ask(panelOf(at), op, values);
                    if (values == null) { say("stopped: no key was given for " + step.name()); return; }
                }
                applyCrypto(at, op, values);
            } else {
                String name = Transforms.canonical(step.kind(), step.name());
                if (name == null) { say("this Decoder has no " + step.kind() + " \"" + step.name() + "\""); return; }
                apply(at, step.kind(), name);
            }
            at.showOpColour();
        }
    }

    private Component panelOf(Stage s) { return s.panel; }

    // Hooks for tests.
    void smartDecodeFirst() { stages.get(0).smartDecode(); }
    int stageCount() { return stages.size(); }
    String stageText(int i) { return stages.get(i).area.getText(); }

    private void apply(Stage s, String kind, String name) {
        s.opKind = kind;
        s.opName = name;
        s.crypto = null;
        dropBelow(stages.indexOf(s));
        rerun();
    }

    /** Apply a cryptographic operation with the settings the user gave it. */
    private void applyCrypto(Stage s, CryptoOp op, Map<String, String> values) {
        s.opKind = Transforms.CRYPTO;
        s.opName = op.label().strip();
        s.crypto = op;
        s.cryptoValues = values;
        dropBelow(stages.indexOf(s));
        rerun();
    }

    private void dropBelow(int index) {
        while (stages.size() > index + 1) stages.remove(stages.size() - 1);
    }

    private void relayout() {
        column.removeAll();
        for (Stage s : stages) column.add(s.panel);
        column.revalidate();
        column.repaint();
    }

    // ---- stage data and display ----

    private void render(Stage s) {
        boolean was = updating;
        updating = true;
        s.area.setText(s.hexView ? Transforms.spacedHex(s.data) : Bytes.str(s.data));
        s.area.setCaretPosition(0);
        updating = was;
    }

    private byte[] read(Stage s) {
        return s.hexView ? Transforms.looseHex(s.area.getText()) : Bytes.bytes(s.area.getText());
    }

    /** Binary data is unreadable as text, so such a stage opens in hex. */
    private void chooseView(Stage s) {
        boolean binary = false;
        for (byte b : s.data) {
            int v = b & 0xff;
            if (v > 127 || v == 127 || (v < 32 && v != 9 && v != 10 && v != 13)) {
                binary = true;
                break;
            }
        }
        s.hexView = binary;
        boolean was = updating;
        updating = true;
        s.hex.setSelected(binary);
        s.text.setSelected(!binary);
        updating = was;
    }

    private void select(JComboBox<String> combo, String item) {
        boolean was = updating;
        updating = true;
        combo.setSelectedItem(item);
        updating = was;
    }

    private void reset(JComboBox<String> combo) {
        select(combo, combo.getItemAt(0));
    }

    private static String describe(Exception ex) {
        String m = ex.getMessage();
        if (m == null || m.isEmpty()) m = ex.getClass().getSimpleName();
        if (Character.isUpperCase(m.charAt(0))) m = Character.toLowerCase(m.charAt(0)) + m.substring(1);
        return m;
    }

    /** The colour each transform is drawn in, in the dropdowns and on the stage it produced. */
    static Color opColour(String name) {
        if (name == null) return null;
        return switch (name.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "url" -> new Color(0xE0, 0x3C, 0x3C);
            case "html" -> new Color(0xE8, 0x82, 0x0C);
            case "base64" -> new Color(0xD4, 0xC2, 0x00);
            case "ascii hex" -> new Color(0x2E, 0xA0, 0x4A);
            case "hex" -> osertsuite.ui.Theme.CONTROL;
            case "octal" -> new Color(0x1F, 0x9E, 0xA8);
            case "binary" -> new Color(0xC0, 0x3C, 0xC0);
            case "gzip", "deflate", "brotli" -> new Color(0xE0, 0x7A, 0x7A);
            default -> null;
        };
    }

    /** How strongly a transform's colour shows on the pane it was applied to, out of 255. */
    private static final int TINT_STRENGTH = 60;

    /**
     * The background of a pane the named transform was applied to: the transform's colour laid
     * lightly over the pane's own ground, or the ground itself when the transform has no colour.
     * Always one solid colour. A see-through background on a text area is painted over what is
     * already on screen, so the text smeared and the tint grew stronger each time the pane scrolled.
     */
    static Color paneColour(String opName, Color ground) {
        Color c = opColour(opName);
        if (c == null) return ground;
        return new Color(mix(c.getRed(), ground.getRed()), mix(c.getGreen(), ground.getGreen()),
                mix(c.getBlue(), ground.getBlue()));
    }

    private static int mix(int over, int under) {
        return Math.round((over * TINT_STRENGTH + under * (255 - TINT_STRENGTH)) / 255f);
    }

    /** Dropdown rows tinted by their transform's colour. */
    private static final class OpRenderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> list, Object v, int i, boolean sel, boolean f) {
            super.getListCellRendererComponent(list, v instanceof String s ? osertsuite.i18n.I18n.t(s) : v, i, sel, f);
            Color c = opColour(String.valueOf(v));
            if (c != null && !sel && i >= 0) { setOpaque(true); setBackground(c); setForeground(Color.WHITE); }
            return this;
        }
    }

    /** One link in the chain: the data, how it is shown, and what it feeds. */
    private final class Stage {

        final boolean first;
        byte[] data = new byte[0];
        boolean hexView;
        String opKind;
        String opName;
        /** The cryptographic operation applied here, with its settings; null for the other kinds. */
        CryptoOp crypto;
        Map<String, String> cryptoValues = Map.of();

        final JTextArea area = new JTextArea();
        final JRadioButton text = Ui.radio(I18n.t("Text"), true);
        final JRadioButton hex = Ui.radio(I18n.t("Hex"), false);
        final JComboBox<String> decode = Ui.combo(Transforms.decodeItems());
        final JComboBox<String> encode = Ui.combo(Transforms.encodeItems());
        final JComboBox<String> hash = Ui.combo(Transforms.hashItems());
        final JComboBox<String> cryptoBox = Ui.combo(CryptoOps.items());
        final JButton smart = Ui.button(I18n.t("Smart decode"), I18n.t("Detect and decode each layer (up to {0}), one pane per layer", Transforms.MOST_LAYERS));
        final JLabel error = Ui.label(" ");
        final JPanel panel = new JPanel(new BorderLayout(10, 0));

        Stage(boolean first) {
            this.first = first;
            area.setFont(Ui.PLAIN);
            area.setLineWrap(true);
            area.setEditable(first);
            area.setBackground(osertsuite.ui.Theme.CONTENT);

            ButtonGroup group = new ButtonGroup();
            group.add(text);
            group.add(hex);

            error.setForeground(Ui.ERROR_RED);

            if (first) {
                area.getDocument().addDocumentListener(new DocumentListener() {
                    @Override public void insertUpdate(DocumentEvent e) { edited(); }
                    @Override public void removeUpdate(DocumentEvent e) { edited(); }
                    @Override public void changedUpdate(DocumentEvent e) { edited(); }
                });
            }

            Runnable view = () -> {
                if (updating) return;
                data = read(this);               // read under the old view before switching
                hexView = hex.isSelected();
                render(this);
                if (first) rerun();
            };
            text.addActionListener(e -> view.run());
            hex.addActionListener(e -> view.run());

            decode.setRenderer(new OpRenderer());
            encode.setRenderer(new OpRenderer());
            decode.addActionListener(e -> chosen(decode, Transforms.DECODE, encode, hash));
            encode.addActionListener(e -> chosen(encode, Transforms.ENCODE, decode, hash));
            hash.setRenderer(new OpRenderer());
            hash.addActionListener(e -> chosen(hash, Transforms.HASH, decode, encode));
            cryptoBox.setRenderer(new OpRenderer());
            cryptoBox.addActionListener(e -> chosenCrypto());
            smart.addActionListener(e -> smartDecode());

            JScrollPane sp = Ui.scroll(area);
            sp.setPreferredSize(new Dimension(200, STAGE_HEIGHT));
            panel.setOpaque(false);
            panel.setBorder(Ui.pad(0, 0, 10, 0));
            // The pane keeps its own height; the controls beside it may run a line longer.
            JPanel paneTop = new JPanel(new BorderLayout());
            paneTop.setOpaque(false);
            paneTop.add(sp, BorderLayout.NORTH);
            panel.add(paneTop, BorderLayout.CENTER);
            panel.add(controls(), BorderLayout.EAST);
        }

        private JComponent controls() {
            JPanel p = new JPanel();
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            p.setOpaque(false);
            // Text at the left edge, Hex 50px in, the help mark 123px in; a 21px row.
            JPanel radios = new JPanel(null);
            radios.setOpaque(false);
            for (JRadioButton r : new JRadioButton[] { text, hex }) { r.setBorder(null); r.setOpaque(false); radios.add(r); }
            int g = Ui.fontGrowth();
            text.setBounds(0, 0, 50 + 3 * g, RADIO_ROW);
            hex.setBounds(50 + Math.round(3.5f * g), 0, 60 + 3 * g, RADIO_ROW);
            if (first) {
                JButton help = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(21, osertsuite.ui.Theme.TEXT), I18n.t("About Decoder"), () ->
                        JOptionPane.showMessageDialog(panel, I18n.t("Enter or paste data in the top pane, then select a decode, encode, hash or crypto operation.\n"
                                + "Each result opens in a new pane below, and the source text is highlighted in the pane above."), I18n.t("Decoder"), JOptionPane.INFORMATION_MESSAGE));
                help.setBorder(null);
                help.setBounds(123 + 8 * g, 0, RADIO_ROW, RADIO_ROW);
                radios.add(help);
            }
            radios.setPreferredSize(new Dimension(CONTROL_WIDTH, RADIO_ROW));
            for (JComponent c : new JComponent[] { decode, encode, hash, cryptoBox, smart }) {
                c.setPreferredSize(new Dimension(CONTROL_WIDTH, Ui.tall(22)));
            }
            p.add(fixed(radios));
            p.add(Box.createVerticalStrut(5));
            p.add(fixed(decode));
            p.add(Box.createVerticalStrut(5));
            p.add(fixed(encode));
            p.add(Box.createVerticalStrut(5));
            p.add(fixed(hash));
            p.add(Box.createVerticalStrut(5));
            p.add(fixed(cryptoBox));
            p.add(Box.createVerticalStrut(5));
            p.add(fixed(smart));
            p.add(fixed(error));
            return p;
        }

        /** Pin a control to the column width so long names cannot widen it. */
        private JComponent fixed(JComponent c) {
            int h = c.getPreferredSize().height;
            c.setPreferredSize(new Dimension(CONTROL_WIDTH, h));
            c.setMaximumSize(new Dimension(CONTROL_WIDTH, h));
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            return c;
        }

        private void edited() {
            if (updating) return;
            // the rerun rewrites the documents below, which Swing forbids
            // while a document event is still being delivered
            SwingUtilities.invokeLater(DecoderTool.this::rerun);
        }

        private void chosen(JComboBox<String> combo, String kind, JComboBox<String> a, JComboBox<String> b) {
            if (updating || combo.getSelectedIndex() <= 0) return;
            reset(a);
            reset(b);
            String name = (String) combo.getSelectedItem();
            apply(this, kind, name);
            // The combo returns to its prompt; the colour of the pane below says what was applied.
            reset(combo);
            showOpColour();
        }

        /** A cryptographic operation was picked: ask for its settings, starting from those it has here if it is the one already applied. */
        private void chosenCrypto() {
            if (updating || cryptoBox.getSelectedIndex() <= 0) return;
            CryptoOp op = CryptoOps.find((String) cryptoBox.getSelectedItem());
            reset(cryptoBox);
            if (op == null) return;
            reset(decode);
            reset(encode);
            reset(hash);
            Map<String, String> start = crypto == op ? cryptoValues : CryptoOps.initial(op);
            Map<String, String> chosen = CryptoSettingsDialog.ask(panel, op, start);
            if (chosen == null) return;
            applyCrypto(this, op, chosen);
            showOpColour();
        }

        /** Tint the pane for the transform now applied to it, or clear the tint when it has no colour. */
        private void showOpColour() {
            area.setBackground(paneColour(opName, osertsuite.ui.Theme.CONTENT));
        }

        private void smartDecode() {
            if (updating) return;
            java.util.List<String> layers = Transforms.layers(data);
            if (layers.isEmpty()) {
                showError("no encoding recognised");
                return;
            }
            // One pane per layer: each result opens below, and the next layer is decoded from it.
            Stage at = this;
            for (String guess : layers) {
                select(at.decode, guess);
                reset(at.encode);
                reset(at.hash);
                apply(at, Transforms.DECODE, guess);
                at.showOpColour();
                at = stages.get(stages.indexOf(at) + 1);
            }
        }

        void showError(String message) {
            error.setText(message);
            error.setToolTipText(osertsuite.ui.Untrusted.text(message));
        }

        void clearError() {
            error.setText(" ");
            error.setToolTipText(null);
        }
    }
}
