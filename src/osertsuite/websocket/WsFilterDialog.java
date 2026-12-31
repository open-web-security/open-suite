package osertsuite.websocket;


import osertsuite.i18n.I18n;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;
import osertsuite.ui.Unbuilt;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;

/**
 * The "WebSockets history filter" window: Settings mode and Script mode above, four
 * boxes in a row, the buttons beneath. Script mode, and Convert to script with it, is
 * not built yet: both are greyed with the roadmap's code.
 */
final class WsFilterDialog extends JDialog {
    /** What the greyed Script mode controls say. */
    static final String SCRIPT_NOT_YET = "Script mode: not yet implemented (" + Unbuilt.PROXY_WS_FILTER_SCRIPT.code() + ")";

    private final WsHistoryFilter f, opened;
    private final Runnable onApply;
    private final JCheckBox inScope, hideOut, hideIn, regex, caseSensitive, negative, notes, highlighted;
    private final JTextField term, port;

    WsFilterDialog(Window owner, WsHistoryFilter filter, Runnable onApply) {
        super(owner, "WebSockets history filter", ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        this.f = filter;
        this.opened = filter.copy();
        this.onApply = onApply;
        inScope = Ui.check(I18n.t("Show only in-scope items"), f.inScopeOnly);
        hideOut = Ui.check(I18n.t("Hide outgoing messages"), f.hideOutgoing);
        hideIn = Ui.check(I18n.t("Hide incoming messages"), f.hideIncoming);
        term = Ui.field(f.searchTerm);
        regex = Ui.check(I18n.t("Regex"), f.searchRegex);
        caseSensitive = Ui.check(I18n.t("Case sensitive"), f.searchCaseSensitive);
        negative = Ui.check(I18n.t("Negative search"), f.searchNegative);
        notes = Ui.check(I18n.t("Show only items with notes"), f.notesOnly);
        highlighted = Ui.check(I18n.t("Show only highlighted items"), f.highlightedOnly);
        port = Ui.field(f.port);
        port.setColumns(6);
        setContentPane(build());
        pack();
        setMinimumSize(getPreferredSize());   // the four boxes are side by side; narrower than they are, the last is cut
        setLocationRelativeTo(owner);
    }

    private JComponent build() {
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setBorder(Ui.pad(12, 12, 6, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(0, 0, 0, 12);
        c.anchor = GridBagConstraints.NORTHWEST;
        c.fill = GridBagConstraints.BOTH;
        c.gridy = 0;
        c.gridx = 0; grid.add(section("Filter by request type", stack(inScope, hideOut, hideIn)), c);
        c.gridx = 1; grid.add(section("Filter by search term", stack(term, row(regex), row(caseSensitive, negative))), c);
        c.gridx = 2; grid.add(section("Filter by annotation", centred(stack(notes, highlighted))), c);
        c.gridx = 3; c.insets = new Insets(0, 0, 0, 0);
        JPanel portRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        portRow.add(Ui.label(I18n.t("Port")));
        portRow.add(port);
        grid.add(section("Filter by listener", centred(portRow)), c);

        JButton showAll = Ui.button(I18n.t("Show all"), I18n.t("Show all items and clear all filters"));
        JButton revert = Ui.button(I18n.t("Revert changes"), I18n.t("Restore the settings in effect when the window opened"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        JButton apply = Ui.button(I18n.t("Apply"));
        JButton applyClose = Ui.primaryButton(I18n.t("Apply & close"), I18n.t("Apply the filter and close"));
        showAll.addActionListener(e -> { WsHistoryFilter c2 = f.copy(); c2.showAll(); load(c2); });
        revert.addActionListener(e -> load(opened));
        cancel.addActionListener(e -> dispose());
        apply.addActionListener(e -> commit());
        applyClose.addActionListener(e -> { commit(); dispose(); });

        JButton convert = Ui.button(I18n.t("Convert to script"), SCRIPT_NOT_YET);
        convert.setIcon(Glyphs.exchange(14, Theme.TEXT));
        convert.setIconTextGap(6);
        convert.setEnabled(false);

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));
        left.add(showAll); left.add(revert);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6));
        JSeparator rule = new JSeparator(SwingConstants.VERTICAL);
        rule.setPreferredSize(new Dimension(1, 22));
        right.add(rule); right.add(Box.createHorizontalStrut(6));
        right.add(convert); right.add(cancel); right.add(apply); right.add(applyClose);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBorder(Ui.pad(0, 6, 6, 6));
        buttons.add(left, BorderLayout.WEST);
        buttons.add(right, BorderLayout.EAST);

        // Settings mode and Script mode at the left, as the HTTP history filter has them; help at the right.
        JPanel modes = Ui.segmented(i -> { }, "Settings mode", "Script mode");
        Component scriptMode = modes.getComponent(modes.getComponentCount() - 1);
        scriptMode.setEnabled(false);
        if (scriptMode instanceof JComponent jc) jc.setToolTipText(SCRIPT_NOT_YET);
        JButton help = Glyphs.button(Glyphs.help(20, Theme.TEXT), I18n.t("About the filter"), () -> JOptionPane.showMessageDialog(this,
                I18n.t("The history lists only the messages that pass every part of the filter set here.\n"
              + "Apply puts it in force; Show all clears it."), getTitle(), JOptionPane.INFORMATION_MESSAGE));
        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(Ui.pad(12, 12, 0, 12));
        top.add(modes, BorderLayout.WEST);
        top.add(help, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout());
        root.add(top, BorderLayout.NORTH);
        root.add(grid, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(applyClose);
        return root;
    }

    private void load(WsHistoryFilter o) {
        inScope.setSelected(o.inScopeOnly); hideOut.setSelected(o.hideOutgoing); hideIn.setSelected(o.hideIncoming);
        term.setText(o.searchTerm); regex.setSelected(o.searchRegex);
        caseSensitive.setSelected(o.searchCaseSensitive); negative.setSelected(o.searchNegative);
        notes.setSelected(o.notesOnly); highlighted.setSelected(o.highlightedOnly);
        port.setText(o.port);
    }

    private void commit() {
        f.inScopeOnly = inScope.isSelected(); f.hideOutgoing = hideOut.isSelected(); f.hideIncoming = hideIn.isSelected();
        f.searchTerm = term.getText(); f.searchRegex = regex.isSelected();
        f.searchCaseSensitive = caseSensitive.isSelected(); f.searchNegative = negative.isSelected();
        f.notesOnly = notes.isSelected(); f.highlightedOnly = highlighted.isSelected();
        f.port = port.getText().trim();
        if (onApply != null) onApply.run();
    }

    private static JComponent section(String title, JComponent body) {
        JPanel p = new JPanel(new BorderLayout());
        TitledBorder tb = new TitledBorder(osertsuite.i18n.I18n.t(title));
        tb.setTitleFont(Ui.PLAIN);
        p.setBorder(tb);
        body.setBorder(Ui.pad(4, 6, 6, 6));
        p.add(body, BorderLayout.CENTER);
        return p;
    }

    private static JComponent stack(JComponent... parts) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        for (JComponent c : parts) { c.setAlignmentX(Component.LEFT_ALIGNMENT); p.add(c); }
        return p;
    }

    /** The annotation and listener boxes hold their controls half way down. */
    private static JComponent centred(JComponent body) {
        JPanel p = new JPanel(new GridBagLayout());
        p.add(body, new GridBagConstraints());
        return p;
    }

    private static JComponent row(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        for (JComponent c : parts) p.add(c);
        return p;
    }
}
