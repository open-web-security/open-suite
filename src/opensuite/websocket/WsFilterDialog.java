package opensuite.websocket;

import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;

/** The "WebSockets history filter" window: four boxes in a row, the buttons beneath. */
final class WsFilterDialog extends JDialog {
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
        inScope = Ui.check("Show only in-scope items", f.inScopeOnly);
        hideOut = Ui.check("Hide outgoing messages", f.hideOutgoing);
        hideIn = Ui.check("Hide incoming messages", f.hideIncoming);
        term = Ui.field(f.searchTerm);
        regex = Ui.check("Regex", f.searchRegex);
        caseSensitive = Ui.check("Case sensitive", f.searchCaseSensitive);
        negative = Ui.check("Negative search", f.searchNegative);
        notes = Ui.check("Show only items with notes", f.notesOnly);
        highlighted = Ui.check("Show only highlighted items", f.highlightedOnly);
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
        portRow.add(Ui.label("Port"));
        portRow.add(port);
        grid.add(section("Filter by listener", centred(portRow)), c);

        JButton showAll = Ui.button("Show all", "Show all items and clear all filters");
        JButton revert = Ui.button("Revert changes", "Restore the settings in effect when the window opened");
        JButton cancel = Ui.button("Cancel");
        JButton apply = Ui.button("Apply");
        JButton applyClose = Ui.primaryButton("Apply & close", "Apply the filter and close");
        showAll.addActionListener(e -> { WsHistoryFilter c2 = f.copy(); c2.showAll(); load(c2); });
        revert.addActionListener(e -> load(opened));
        cancel.addActionListener(e -> dispose());
        apply.addActionListener(e -> commit());
        applyClose.addActionListener(e -> { commit(); dispose(); });

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));
        left.add(showAll); left.add(revert);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6));
        right.add(cancel); right.add(apply); right.add(applyClose);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setBorder(Ui.pad(0, 6, 6, 6));
        buttons.add(left, BorderLayout.WEST);
        buttons.add(right, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout());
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
        TitledBorder tb = new TitledBorder(title);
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
