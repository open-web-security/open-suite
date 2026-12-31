package osertsuite.proxy;


import osertsuite.i18n.I18n;
import osertsuite.ui.Glyphs;
import osertsuite.ui.LineGutter;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;
import osertsuite.ui.Unbuilt;

import javax.swing.*;
import java.awt.*;

/**
 * The window that adds or edits a match and replace rule. For an HTTP rule it holds the rule's fields above a tester: a sample
 * message that can be typed over, Test, and what the rule makes of the sample, worked out by the proxy's own code. A WebSocket
 * rule has its fields only.
 */
final class RuleWindow {
    final boolean ws;
    private final String[] types;
    final JComboBox<String> type;
    final JTextField match, replace, comment;
    final JCheckBox regex;
    /** The tester, for an HTTP rule; null for a WebSocket rule. */
    final JTextArea original, modified;
    final JLabel originalTitle, modifiedTitle;
    final JButton test, reset;
    final JPanel panel;
    private final String name;
    private final boolean enabled;
    /** The kind of message the sample is now, so a change of Type to the other kind brings a sample of that kind. */
    private boolean sampleIsResponse;

    RuleWindow(MatchReplaceRule from, boolean ws) {
        this.ws = ws;
        this.name = from == null ? "" : from.name;
        this.enabled = from == null || from.enabled;
        types = ws ? MatchReplaceRule.WS_TYPES : MatchReplaceRule.TYPES;
        String[] shown = new String[types.length];
        for (int i = 0; i < types.length; i++) shown[i] = I18n.t(MatchReplaceRule.shown(types[i]));
        type = Ui.combo(shown);
        if (from != null) for (int i = 0; i < types.length; i++) if (types[i].equals(from.type)) type.setSelectedIndex(i);
        match = Ui.field(from == null ? "" : from.match);
        replace = Ui.field(from == null ? "" : from.replace);
        comment = Ui.field(from == null ? "" : from.comment);
        regex = Ui.check(I18n.t("Regex match"), from == null || !from.literal);

        if (ws) {
            for (JTextField f : new JTextField[] { match, replace, comment }) f.setColumns(30);
            match.setToolTipText(I18n.t("Text to match in a message"));
            replace.setToolTipText(I18n.t("Replacement text"));
            original = modified = null;
            originalTitle = modifiedTitle = null;
            test = reset = null;
            panel = Ui.form(I18n.t("Direction:"), type, I18n.t("Match:"), match, I18n.t("Replace:"), replace, I18n.t("Comment:"), comment, "", regex);
            return;
        }

        hint(match, I18n.t("Text or regex to find; leave empty to add a header"));
        hint(replace, I18n.t("Text to put in its place; leave empty to remove a matched header"));

        // Settings mode and Script mode, as the history filter has them; rules written as scripts are not built yet.
        JPanel modes = Ui.segmented(i -> { }, "Settings mode", "Script mode");
        Component scriptMode = modes.getComponent(modes.getComponentCount() - 1);
        scriptMode.setEnabled(false);
        if (scriptMode instanceof JComponent jc) jc.setToolTipText(I18n.t("Script mode: not yet implemented ({0})", Unbuilt.PROXY_MR_SCRIPT.code()));
        JButton help = Glyphs.button(Glyphs.help(20, Theme.TEXT), I18n.t("About match and replace rules"), () -> JOptionPane.showMessageDialog(panelOf(type),
                I18n.t("A rule changes each request or response that passes through the proxy and matches it.\n"
              + "Choose what part it works on, what to find and what to put in its place, then try it on the sample below with Test."),
                I18n.t("Match and replace rule"), JOptionPane.INFORMATION_MESSAGE));
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(modes, BorderLayout.WEST);
        top.add(help, BorderLayout.EAST);

        // The fields in two columns, each name above its input.
        JPanel fields = new JPanel(new GridLayout(2, 2, 12, 8));
        fields.setOpaque(false);
        fields.add(labelled(I18n.t("Type"), type));
        fields.add(labelled(I18n.t("Comment"), comment));
        fields.add(labelled(I18n.t("Match"), match));
        fields.add(labelled(I18n.t("Replace"), replace));
        JPanel regexRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        regexRow.setOpaque(false);
        regexRow.add(regex);
        JPanel head = Ui.vbox(top, Box.createVerticalStrut(14), fields, Box.createVerticalStrut(8), regexRow);
        head.setBorder(Ui.pad(0, 0, 12, 0));

        // The tester: the sample on the left with its reset mark and Test, the rule's work on the right.
        original = sampleArea(true);
        modified = sampleArea(false);
        originalTitle = Ui.bold(I18n.t("Original request"));
        modifiedTitle = Ui.bold(I18n.t("Auto-modified request"));
        reset = Glyphs.button(Glyphs.reset(16, Theme.TEXT), I18n.t("Put the sample back"), this::resetSample);
        test = Ui.button(I18n.t("Test"), I18n.t("Run the rule on the sample and show what it makes of it"));
        test.addActionListener(e -> testInBackground());
        JPanel leftHead = new JPanel(new BorderLayout(8, 0));
        leftHead.setOpaque(false);
        leftHead.add(originalTitle, BorderLayout.WEST);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(reset);
        buttons.add(test);
        leftHead.add(buttons, BorderLayout.EAST);
        JPanel rightHead = new JPanel(new BorderLayout());
        rightHead.setOpaque(false);
        rightHead.add(modifiedTitle, BorderLayout.WEST);
        JPanel tester = new JPanel(new GridLayout(1, 2, 0, 0));
        tester.setOpaque(false);
        tester.add(side(leftHead, original, true));
        tester.add(side(rightHead, modified, false));
        // The two headings are one row: the right one is as tall as the left one with its buttons.
        rightHead.setPreferredSize(new Dimension(10, leftHead.getPreferredSize().height));
        tester.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER));

        panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        panel.add(head, BorderLayout.NORTH);
        panel.add(tester, BorderLayout.CENTER);
        panel.setPreferredSize(new Dimension(Ui.column(860, Ui.PLAIN, "Original request"), Ui.tall(500)));

        resetSample();
        followType();
        type.addActionListener(e -> followType());
    }

    /** The headings name the rule's kind of message, and a change to the other kind brings a sample of that kind. */
    private void followType() {
        boolean response = !typed().appliesToRequest();
        originalTitle.setText(response ? I18n.t("Original response") : I18n.t("Original request"));
        modifiedTitle.setText(response ? I18n.t("Auto-modified response") : I18n.t("Auto-modified request"));
        if (response != sampleIsResponse) resetSample();
    }

    private static Component panelOf(Component c) { return SwingUtilities.getWindowAncestor(c) != null ? SwingUtilities.getWindowAncestor(c) : c; }

    private static void hint(JTextField f, String text) {
        f.putClientProperty("JTextField.placeholderText", text);
        f.putClientProperty(Ui.ITALIC_PLACEHOLDER, Boolean.TRUE);
        f.setToolTipText(text);
    }

    private static JComponent labelled(String label, JComponent input) {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        p.add(Ui.label(label), BorderLayout.NORTH);
        p.add(input, BorderLayout.CENTER);
        return p;
    }

    private static JTextArea sampleArea(boolean editable) {
        JTextArea a = new JTextArea();
        a.setFont(Ui.MONO);
        a.setEditable(editable);
        a.setLineWrap(false);
        a.setBackground(Theme.CONTENT);
        a.setForeground(Theme.CODE_TEXT);
        a.setCaretColor(Theme.TEXT);
        a.setMargin(new Insets(2, 5, 2, 4));
        return a;
    }

    private static JComponent side(JComponent head, JTextArea area, boolean left) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        head.setBorder(Ui.pad(8, 14, 8, left ? 14 : 14));
        p.add(head, BorderLayout.NORTH);
        JScrollPane scroll = Ui.scroll(area);
        scroll.setBorder(BorderFactory.createMatteBorder(1, 0, 0, left ? 1 : 0, Theme.BORDER));
        scroll.setRowHeaderView(new LineGutter(area));
        p.add(scroll, BorderLayout.CENTER);
        if (left) p.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Theme.BORDER));
        return p;
    }

    /** The rule as the fields hold it. */
    MatchReplaceRule typed() {
        MatchReplaceRule r = new MatchReplaceRule(enabled, types[type.getSelectedIndex()], match.getText(), replace.getText(), comment.getText());
        r.name = name;
        r.literal = !regex.isSelected();
        return r;
    }

    /** The sample for the rule's kind of message, in place of whatever was typed over it. */
    void resetSample() {
        if (original == null) return;
        MatchReplaceRule r = typed();
        sampleIsResponse = !r.appliesToRequest();
        original.setText(RuleTrial.sampleFor(r.type));
        original.setCaretPosition(0);
        modified.setText("");
    }

    /** Run the rule on the sample now and show the result; the tests call this, the button runs it off the event thread. */
    void testNow() {
        if (original == null) return;
        modified.setText(RuleTrial.run(typed(), original.getText()).output());
        modified.setCaretPosition(0);
    }

    private void testInBackground() {
        MatchReplaceRule r = typed();
        String sample = original.getText();
        test.setEnabled(false);
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() { return RuleTrial.run(r, sample).output(); }
            @Override protected void done() {
                test.setEnabled(true);
                try { modified.setText(get()); modified.setCaretPosition(0); }
                catch (Exception e) { modified.setText(""); }
            }
        }.execute();
    }

    /**
     * Open the window and wait for it.
     *
     * @return the rule, or null when the window was cancelled, or for a WebSocket rule with nothing to match
     */
    static MatchReplaceRule ask(Component parent, MatchReplaceRule from, boolean ws) {
        RuleWindow w = new RuleWindow(from, ws);
        String title = from == null
                ? (ws ? I18n.t("Add WebSocket match/replace rule") : I18n.t("Add match/replace rule"))
                : (ws ? I18n.t("Edit WebSocket match/replace rule") : I18n.t("Edit match/replace rule"));
        if (ws) {
            if (JOptionPane.showConfirmDialog(parent, w.panel, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                    != JOptionPane.OK_OPTION || w.match.getText().isBlank()) return null;
            return w.typed();
        }
        // Cancel comes first and OK after it here. Option windows lay their buttons out last to first, so the choices are given in
        // that order.
        String[] choices = { I18n.t("OK"), I18n.t("Cancel") };
        JOptionPane pane = new JOptionPane(w.panel, JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION, null, choices, choices[0]);
        JDialog dialog = pane.createDialog(parent, title);
        dialog.setResizable(true);
        dialog.setVisible(true);
        dialog.dispose();
        return I18n.t("OK").equals(pane.getValue()) ? w.typed() : null;
    }
}
