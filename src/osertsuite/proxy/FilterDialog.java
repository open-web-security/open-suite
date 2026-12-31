package osertsuite.proxy;


import osertsuite.i18n.I18n;
import osertsuite.core.Escapes;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;

/**
 * The filter popup for a history or site-map table.
 *
 * <p>This is the thorough half of the search. It gathers every structural filter
 * and the full-text search term into one dialog, so the bar beside the table
 * stays a one-line summary and the quick box beside it stays a fast URL search.
 *
 * <p>The dialog edits the live {@link HistoryFilter} and calls back on apply, so
 * the table re-filters immediately. Revert puts the controls back to the
 * filter as it was when the dialog opened.
 */
public final class FilterDialog extends JDialog {

    private final HistoryFilter f;
    private final HistoryFilter opened;   // the filter as it was on opening, for Revert
    private final Runnable onApply;
    private final boolean siteMap;
    /** Every window that uses this filter has its "Filter by method" box: the history, the site map, Logger and Organizer. */
    private final boolean withMethods = true;

    private final JCheckBox inScope, hasResp, notFound, params;
    private final JCheckBox html, script, xml, json, css, images, otherText, otherBinary;
    private final JCheckBox s2, s3, s4, s5;
    private static final java.util.List<String> METHOD_BOXES = java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", HistoryFilter.OTHER_METHOD);
    /** One box per method, in the order of {@link HistoryFilter#METHODS} then Other. */
    private final java.util.Map<String, JCheckBox> methods = new java.util.LinkedHashMap<>();
    private final JCheckBox extOnlyOn, extHideOn;
    private final JTextField extOnly, extHide;
    private final JCheckBox notes, highlighted, emptyFolders;
    private final JTextField term;
    private final JCheckBox regex, caseSensitive, negative;
    /** The listener's port: the Proxy's own history only, as only it knows which listener an item came in on. */
    private final boolean withListener;
    private final JTextField listenerPort;

    /** Script mode: a filter script decides what is shown, in place of the settings. */
    private final JTextArea scriptArea = new JTextArea(14, 72);
    private final JLabel scriptProblem = new JLabel(" ");
    private final CardLayout modeCards = new CardLayout();
    private final JPanel modes = new JPanel(modeCards);
    private JPanel modeSwitch;
    private JButton convert;
    private boolean scriptMode;

    /**
     * Further groups of tick boxes a table can add beside the usual ones, such
     * as the Organizer's "Filter by tool" and "Filter by status": a group's
     * title, then each box's label and whether it is ticked. Apply writes the
     * boxes back into the same maps.
     */
    private final java.util.Map<String, java.util.Map<String, Boolean>> groups;
    private final java.util.Map<String, java.util.Map<String, Boolean>> groupsOpened = new java.util.LinkedHashMap<>();
    private final java.util.Map<String, java.util.Map<String, JCheckBox>> groupBoxes = new java.util.LinkedHashMap<>();

    /**
     * @param siteMap true for the site map, which offers "hide not-found items"
     *                and "hide empty folders"; false for a history table, which
     *                offers "hide items without responses" instead.
     */
    public FilterDialog(Window owner, String title, HistoryFilter filter, boolean siteMap, Runnable onApply) {
        this(owner, title, filter, siteMap, null, onApply);
    }

    public FilterDialog(Window owner, String title, HistoryFilter filter, boolean siteMap,
                        java.util.Map<String, java.util.Map<String, Boolean>> groups, Runnable onApply) {
        this(owner, title, filter, siteMap, groups, false, onApply);
    }

    /** The Proxy's HTTP history filter, which also offers "Filter by listener". */
    public static FilterDialog forProxyHistory(Window owner, HistoryFilter filter, Runnable onApply) {
        return new FilterDialog(owner, "HTTP history filter", filter, false, null, true, onApply);
    }

    private FilterDialog(Window owner, String title, HistoryFilter filter, boolean siteMap,
                        java.util.Map<String, java.util.Map<String, Boolean>> groups, boolean withListener, Runnable onApply) {
        super(owner, title, ModalityType.APPLICATION_MODAL);
        this.withListener = withListener;
        this.groups = groups == null ? new java.util.LinkedHashMap<>() : groups;
        for (var g : this.groups.entrySet()) {
            groupsOpened.put(g.getKey(), new java.util.LinkedHashMap<>(g.getValue()));
            java.util.Map<String, JCheckBox> boxes = new java.util.LinkedHashMap<>();
            for (var b : g.getValue().entrySet()) boxes.put(b.getKey(), Ui.check(b.getKey(), b.getValue()));
            groupBoxes.put(g.getKey(), boxes);
        }
        // Dispose on the window-manager close too, not only the buttons.
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        this.f = filter;
        this.opened = filter.copy();
        this.onApply = onApply;
        this.siteMap = siteMap;

        inScope = Ui.check(I18n.t("Show only in-scope items"), f.inScopeOnly);
        // The same test under the name each place gives it: the site map speaks of requested items.
        hasResp = Ui.check(siteMap ? I18n.t("Show only requested items") : I18n.t("Hide items without responses"), f.hideWithoutResponses);
        notFound = Ui.check(I18n.t("Hide not-found items"), f.hideNotFound);
        params  = Ui.check(I18n.t("Show only parameterised requests"), f.parameterisedOnly);

        for (String m : METHOD_BOXES) methods.put(m, Ui.check(I18n.t(m), f.methodShown(m)));

        html = Ui.check("HTML", f.showHtml);
        script = Ui.check(I18n.t("Script"), f.showScript);
        xml = Ui.check("XML", f.showXml);
        json = Ui.check("JSON", f.showJson);
        css = Ui.check("CSS", f.showCss);
        images = Ui.check(I18n.t("Images"), f.showImages);
        otherText = Ui.check(I18n.t("Other text"), f.showOtherText);
        otherBinary = Ui.check(I18n.t("Other binary"), f.showOtherBinary);

        s2 = Ui.check(I18n.t("2xx  [success]"), f.show2xx);
        s3 = Ui.check(I18n.t("3xx  [redirection]"), f.show3xx);
        s4 = Ui.check(I18n.t("4xx  [request error]"), f.show4xx);
        s5 = Ui.check(I18n.t("5xx  [server error]"), f.show5xx);

        extOnlyOn = Ui.check(I18n.t("Show only:"), f.extShowOnlyOn);
        extHideOn = Ui.check(I18n.t("Hide:"), f.extHideOn);
        extOnly = Ui.field(f.extShowOnly);
        extHide = Ui.field(f.extHide);
        // One or the other: ticking either greys the other until it is unticked.
        extOnlyOn.addItemListener(e -> oneExtensionRule());
        extHideOn.addItemListener(e -> oneExtensionRule());
        oneExtensionRule();
        listenerPort = Ui.field(f.listenerPort == null ? "" : f.listenerPort, 6);

        notes = Ui.check(I18n.t("Show only items with notes"), f.notesOnly);
        highlighted = Ui.check(I18n.t("Show only highlighted items"), f.highlightedOnly);
        emptyFolders = Ui.check(I18n.t("Hide empty folders"), f.hideEmptyFolders);

        term = Ui.field(f.searchTerm);
        regex = Ui.check(I18n.t("Regex"), f.searchRegex);
        caseSensitive = Ui.check(I18n.t("Case sensitive"), f.searchCaseSensitive);
        negative = Ui.check(I18n.t("Negative search"), f.searchNegative);

        scriptMode = f.scriptMode;
        scriptArea.setText(f.script);
        scriptArea.setFont(Ui.MONO);
        scriptArea.setTabSize(4);
        setContentPane(build());
        pack();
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

        c.gridx = 0; grid.add(section("Filter by request type",
                siteMap ? stack(inScope, hasResp, params, notFound) : stack(inScope, hasResp, params)), c);
        int next = 1;
        if (withMethods) {
            c.gridx = next++;
            grid.add(section("Filter by method", two(methods.get("GET"), methods.get("DELETE"), methods.get("POST"), methods.get("HEAD"),
                    methods.get("PUT"), methods.get("OPTIONS"), methods.get("PATCH"), methods.get(HistoryFilter.OTHER_METHOD))), c);
        }
        c.gridx = next++; grid.add(section("Filter by MIME type",
                two(html, otherText, script, images, xml, json, css, otherBinary)), c);
        int status = next;
        c.gridx = next++; grid.add(section("Filter by status code", stack(s2, s3, s4, s5)), c);
        if (siteMap) { c.gridx = next; grid.add(section("Folders", stack(emptyFolders)), c); }
        // A table's own groups take the column at the right: the first above, the second below.
        java.util.List<String> extra = new java.util.ArrayList<>(groupBoxes.keySet());
        if (!extra.isEmpty()) {
            c.gridx = next;
            grid.add(section(extra.get(0), two(groupBoxes.get(extra.get(0)).values().toArray(new JComponent[0]))), c);
        }

        c.gridy = 1; c.insets = new Insets(10, 0, 0, 12);
        c.gridx = 0; grid.add(section("Filter by search term",
                stack(term, row(regex), row(caseSensitive, negative))), c);
        c.gridx = 1; c.gridwidth = withMethods ? 2 : 1;
        grid.add(section("Filter by file extension", Ui.form(extOnlyOn, extOnly, extHideOn, extHide)), c);
        c.gridx = status; c.gridwidth = siteMap ? 2 : 1;
        JComponent annotation = section("Filter by annotation", stack(notes, highlighted));
        if (withListener) {
            JPanel pair = new JPanel(new BorderLayout(12, 0));
            pair.add(annotation, BorderLayout.CENTER);
            JPanel port = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            port.add(new JLabel(I18n.t("Port")));
            port.add(listenerPort);
            JPanel middle = new JPanel(new GridBagLayout());   // the field stands in the middle of its box's height
            middle.add(port);
            pair.add(section("Filter by listener", middle), BorderLayout.EAST);
            annotation = pair;
        }
        grid.add(annotation, c);
        c.gridwidth = 1;
        if (extra.size() > 1) {
            c.gridx = next;
            grid.add(section(extra.get(1), two(groupBoxes.get(extra.get(1)).values().toArray(new JComponent[0]))), c);
        }

        modes.add(grid, "settings");
        modes.add(scriptPanel(), "script");

        JButton showAll = Ui.button(I18n.t("Show all"), I18n.t("Show all items and clear all filters"));
        JButton hideAll = Ui.button(I18n.t("Hide all"), I18n.t("Hide all content types"));
        JButton revert = Ui.button(I18n.t("Revert changes"), I18n.t("Restore the settings in effect when the dialog opened"));
        JButton apply = Ui.button(I18n.t("Apply"));
        JButton applyClose = Ui.primaryButton(I18n.t("Apply & close"), I18n.t("Apply the filter and close"));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        convert = Ui.button(I18n.t("Convert to script"), I18n.t("Write these settings as a filter script and switch to Script mode"));
        convert.setIcon(osertsuite.ui.Glyphs.exchange(14, osertsuite.ui.Theme.TEXT));
        convert.setIconTextGap(6);
        convert.addActionListener(e -> {
            HistoryFilter now = f.copy();
            commitSettingsInto(now);
            scriptArea.setText(now.toScript());
            scriptArea.setCaretPosition(0);
            setMode(true);
        });
        showAll.addActionListener(e -> {
            if (scriptMode) { scriptArea.setText(HistoryFilter.DEFAULT_SCRIPT); scriptProblem.setText(" "); }
            else { load(cleared()); setGroups(null, true); }
        });
        hideAll.addActionListener(e -> setAllMime(false));
        revert.addActionListener(e -> {
            load(opened); setGroups(groupsOpened, false);
            scriptArea.setText(opened.script); scriptProblem.setText(" ");
            setMode(opened.scriptMode);
        });
        apply.addActionListener(e -> commit());
        applyClose.addActionListener(e -> { if (commit()) dispose(); });
        cancel.addActionListener(e -> dispose());
        // Escape is Cancel: the window closes and nothing typed in it is applied.
        getRootPane().registerKeyboardAction(e -> cancel.doClick(0), KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6));
        buttons.add(showAll); buttons.add(hideAll); buttons.add(revert);
        JSeparator rule = new JSeparator(SwingConstants.VERTICAL);
        rule.setPreferredSize(new Dimension(1, 22));
        buttons.add(Box.createHorizontalStrut(6)); buttons.add(rule); buttons.add(Box.createHorizontalStrut(6));
        buttons.add(convert);
        buttons.add(cancel); buttons.add(apply); buttons.add(applyClose);
        this.hideAll = hideAll;

        // Settings mode / Script mode at the left, help and the script library at the right.
        modeSwitch = Ui.segmented(i -> setMode(i == 1), "Settings mode", "Script mode");
        JButton help = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(20, osertsuite.ui.Theme.TEXT), I18n.t("About the filter"), () -> JOptionPane.showMessageDialog(this,
                "Settings mode filters by the boxes ticked. Script mode filters by a script: Java that is the body of\n"
                + osertsuite.script.ScriptKind.FILTER.signature + "\nand returns true for each item to show.\n"
                + "Convert to script writes the current settings as a script to start from.", getTitle(), JOptionPane.INFORMATION_MESSAGE));
        JButton gear = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.gear(20, osertsuite.ui.Theme.TEXT), I18n.t("Filter scripts in the library"), null);
        gear.addActionListener(e -> libraryMenu().show(gear, 0, gear.getHeight()));
        JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        tools.setOpaque(false);
        tools.add(help); tools.add(gear);
        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(Ui.pad(12, 12, 0, 12));
        top.add(modeSwitch, BorderLayout.WEST);
        top.add(tools, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout());
        root.add(top, BorderLayout.NORTH);
        root.add(modes, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        setMode(scriptMode);
        getRootPane().setDefaultButton(applyClose);
        return root;
    }

    private JButton hideAll;

    /** The script editor: the signature it is the body of above, any compile error below. */
    private JComponent scriptPanel() {
        JLabel sig = new JLabel(osertsuite.script.ScriptKind.FILTER.signature + " {");
        sig.setFont(Ui.MONO);
        sig.setForeground(osertsuite.ui.Theme.MUTED);
        JLabel end = new JLabel("}");
        end.setFont(Ui.MONO);
        end.setForeground(osertsuite.ui.Theme.MUTED);
        scriptProblem.setForeground(osertsuite.ui.Theme.ACCENT);
        JPanel south = new JPanel(new BorderLayout());
        south.add(end, BorderLayout.NORTH);
        south.add(scriptProblem, BorderLayout.SOUTH);
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBorder(Ui.pad(12, 12, 6, 12));
        p.add(sig, BorderLayout.NORTH);
        p.add(new JScrollPane(scriptArea), BorderLayout.CENTER);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    /** Show Settings mode or Script mode, and the buttons that belong to it. */
    private void setMode(boolean script) {
        scriptMode = script;
        modeCards.show(modes, script ? "script" : "settings");
        int i = 0;
        for (Component c : modeSwitch.getComponents()) {
            if (c instanceof JToggleButton t) { t.setSelected((i == 1) == script); t.repaint(); i++; }
        }
        if (convert != null) convert.setVisible(!script);
        if (hideAll != null) hideAll.setVisible(!script);
    }

    /** The filter scripts saved in the library, to load into the editor. */
    private JPopupMenu libraryMenu() {
        JPopupMenu m = new JPopupMenu();
        java.util.Map<String, String> saved = new osertsuite.script.ScriptLibrary(
                osertsuite.script.ScriptKind.FILTER.dir(osertsuite.script.ScriptKind.root())).scripts();
        if (saved.isEmpty()) {
            JMenuItem none = new JMenuItem(I18n.t("No filter scripts in the library"));
            none.setEnabled(false);
            m.add(none);
        }
        for (var e : saved.entrySet()) {
            JMenuItem item = new JMenuItem("Load \"" + e.getKey() + "\"");
            item.setFont(Ui.PLAIN);
            item.addActionListener(x -> { scriptArea.setText(e.getValue()); scriptArea.setCaretPosition(0); setMode(true); });
            m.add(item);
        }
        return m;
    }

    private HistoryFilter cleared() {
        HistoryFilter c = f.copy();
        c.showAll();
        return c;
    }

    /** Set a table's own boxes: from saved values, or all to one value. */
    private void setGroups(java.util.Map<String, java.util.Map<String, Boolean>> from, boolean all) {
        for (var g : groupBoxes.entrySet())
            for (var b : g.getValue().entrySet())
                b.getValue().setSelected(from == null ? all : from.get(g.getKey()).getOrDefault(b.getKey(), true));
    }

    private void setAllMime(boolean on) {
        for (JCheckBox b : new JCheckBox[]{html, script, xml, json, css, images, otherText, otherBinary})
            b.setSelected(on);
    }

    /** Put a filter's values into the controls. */
    private void load(HistoryFilter o) {
        inScope.setSelected(o.inScopeOnly); hasResp.setSelected(o.hideWithoutResponses);
        methods.forEach((m, box) -> box.setSelected(o.methodShown(m)));
        notFound.setSelected(o.hideNotFound); params.setSelected(o.parameterisedOnly);
        html.setSelected(o.showHtml); script.setSelected(o.showScript);
        xml.setSelected(o.showXml); json.setSelected(o.showJson);
        css.setSelected(o.showCss); images.setSelected(o.showImages);
        otherText.setSelected(o.showOtherText); otherBinary.setSelected(o.showOtherBinary);
        s2.setSelected(o.show2xx); s3.setSelected(o.show3xx); s4.setSelected(o.show4xx); s5.setSelected(o.show5xx);
        extOnlyOn.setSelected(o.extShowOnlyOn); extHideOn.setSelected(o.extHideOn);
        extOnly.setText(o.extShowOnly); extHide.setText(o.extHide);
        notes.setSelected(o.notesOnly); highlighted.setSelected(o.highlightedOnly);
        listenerPort.setText(o.listenerPort == null ? "" : o.listenerPort);
        emptyFolders.setSelected(o.hideEmptyFolders);
        term.setText(o.searchTerm); regex.setSelected(o.searchRegex);
        caseSensitive.setSelected(o.searchCaseSensitive); negative.setSelected(o.searchNegative);
    }

    /** Apply the window to the filter; false when the script does not compile, which is shown instead. */
    private boolean commit() {
        if (scriptMode) {
            osertsuite.script.ScriptCompiler compiler = osertsuite.script.ScriptCompiler.shared();
            if (!compiler.available()) { scriptProblem.setText(I18n.t("Scripts need a Java compiler, and this runtime has none.")); return false; }
            osertsuite.script.Compiled<osertsuite.script.FilterFn> c = compiler.compileFilter(scriptArea.getText());
            if (!c.ok()) { scriptProblem.setText("<html>" + escape(String.join("<br>", c.errors())) + "</html>"); return false; }
            scriptProblem.setText(" ");
            f.script = scriptArea.getText();
            f.scriptFn = c.fn();
        }
        f.scriptMode = scriptMode;
        commitSettingsInto(f);
        for (var g : groupBoxes.entrySet())
            for (var b : g.getValue().entrySet()) groups.get(g.getKey()).put(b.getKey(), b.getValue().isSelected());
        if (onApply != null) onApply.run();
        return true;
    }

    private static String escape(String s) {
        return Escapes.html(s).replace("&lt;br&gt;", "<br>");
    }

    /** Copy the settings' boxes and fields into {@code f}. */
    private void commitSettingsInto(HistoryFilter f) {
        f.inScopeOnly = inScope.isSelected();
        f.hideWithoutResponses = hasResp.isSelected();
        methods.forEach((m, box) -> f.setMethodShown(m, box.isSelected()));
        f.hideNotFound = notFound.isSelected();
        f.parameterisedOnly = params.isSelected();
        f.showHtml = html.isSelected(); f.showScript = script.isSelected();
        f.showXml = xml.isSelected(); f.showJson = json.isSelected();
        f.showCss = css.isSelected(); f.showImages = images.isSelected();
        f.showOtherText = otherText.isSelected(); f.showOtherBinary = otherBinary.isSelected();
        f.show2xx = s2.isSelected(); f.show3xx = s3.isSelected();
        f.show4xx = s4.isSelected(); f.show5xx = s5.isSelected();
        f.extShowOnlyOn = extOnlyOn.isSelected();
        f.extHideOn = extHideOn.isSelected();
        f.extShowOnly = extOnly.getText().trim();
        f.extHide = extHide.getText().trim();
        f.notesOnly = notes.isSelected();
        f.highlightedOnly = highlighted.isSelected();
        if (withListener) f.listenerPort = listenerPort.getText().trim();
        f.hideEmptyFolders = emptyFolders.isSelected();
        f.searchTerm = term.getText();
        f.searchRegex = regex.isSelected();
        f.searchCaseSensitive = caseSensitive.isSelected();
        f.searchNegative = negative.isSelected();
    }

    /**
     * "Show only" and "Hide" for extensions are one rule or the other: the one not ticked is greyed while the other is. A filter
     * saved with both ticked keeps both open, so neither can be stuck.
     */
    private void oneExtensionRule() {
        boolean only = extOnlyOn.isSelected(), hide = extHideOn.isSelected();
        extOnlyOn.setEnabled(!hide || only);
        extHideOn.setEnabled(!only || hide);
    }

    // ---- small layout helpers ----------------------------------------------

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

    private static JComponent two(JComponent... parts) {
        JPanel p = new JPanel(new GridLayout(0, 2, 10, 0));
        for (JComponent c : parts) p.add(c);
        return p;
    }

    private static JComponent row(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        for (JComponent c : parts) p.add(c);
        return p;
    }
}
