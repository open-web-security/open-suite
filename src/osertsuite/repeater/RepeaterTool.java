package osertsuite.repeater;


import osertsuite.i18n.I18n;
import osertsuite.core.*;
import osertsuite.ui.*;
import osertsuite.proxy.WebSocketConnection;

import javax.swing.*;
import java.awt.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Manual request editing and reissue, one numbered tab per request. */
public class RepeaterTool implements ToolModule {

    private SuiteContext ctx;
    private static final String TITLE = "osertsuite.repeater.title";
    private final JTabbedPane tabs = Untrusted.plain(new JTabbedPane() {
        /** A tab keeps its title as it leaves the strip: what is told of a tab being closed is told once it has gone. */
        @Override public void removeTabAt(int i) {
            if (getComponentAt(i) instanceof JComponent c) c.putClientProperty(TITLE, getTitleAt(i));
            super.removeTabAt(i);
        }
    });
    private final AtomicInteger counter = new AtomicInteger(0);

    public RepeaterTool() {}

    /** Each exchange as its request, a blank line, its response, and a line of equals signs between exchanges. */
    static void writeHistory(java.util.List<byte[][]> exchanges, java.io.OutputStream out) throws java.io.IOException {
        byte[] gap = "\n\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] rule = "======================================================\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        for (int i = 0; i < exchanges.size(); i++) {
            if (i > 0) { out.write(gap); out.write(rule); }
            out.write(exchanges.get(i)[0]);
            if (exchanges.get(i)[1] != null) { out.write(gap); out.write(exchanges.get(i)[1]); }
        }
    }

    @Override public String name() { return "repeater"; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        ctx.registerSink("repeater", new SuiteContext.MessageSink() {
            @Override public void receive(HttpService service, HttpMessage request, HttpMessage response, String caption) {
                SwingUtilities.invokeLater(() -> receiveRequest(service, request, caption));
            }
            @Override public void receive(HttpService service, HttpMessage request, HttpMessage response, String caption, HttpMode mode) {
                SwingUtilities.invokeLater(() -> receiveRequest(service, request, caption, mode));
            }
            @Override public void receiveFrame(WebSocketMessage frame, WebSocketConnection conn) {
                SwingUtilities.invokeLater(() -> sendFrameToTab(frame, conn));
            }
        });
        ctx.setRepeaterControl(new Control());
        SettingsDialog.register("Repeater", () -> new RepeaterSettingsPanel(ctx.settings()));
        osertsuite.ui.TabStrip.tabMenu(tabs, this::tabMenu, c -> renameTab(tabs.indexOfComponent(c)));
        // Remember a closed tab's request so it can be reopened.
        tabs.addContainerListener(new java.awt.event.ContainerAdapter() {
            @Override public void componentRemoved(java.awt.event.ContainerEvent e) {
                // A tab being moved or folded away is not one the user closed.
                if (restoring || movingTab || groupChanging) return;
                Component child = e.getChild();
                if (!(child instanceof RepeaterTab) && !(child instanceof WebSocketTab)) return;
                TabGroup g = groupOf.remove(child);
                if (g != null) {
                    g.members.remove(child);
                    forgetHidden(g, child);
                    updateGroupHeader(g);
                    if (g.members.isEmpty()) removeGroup(g);
                }
                rememberClosed(child);
            }
        });
        // A group's block is not a page: choosing it by keyboard opens its first tab.
        tabs.addChangeListener(e -> {
            TabGroup g = headerGroup.get(tabs.getSelectedComponent());
            if (g == null || g.collapsed || selectingHeader) return;
            selectingHeader = true;
            try { selectFirstMember(g); } finally { selectingHeader = false; }
        });
    }

    /** A closed tab, kept so it can be reopened: an HTTP request with its tab's settings, or a WebSocket URL. */
    private record Closed(String title, HttpService svc, byte[] request, TabSettings settings, String webSocketUrl) {}

    /**
     * What is set for one request tab: its HTTP version, and the Repeater settings it has of its own by their keys. A tab that
     * has never had a version chosen starts on the one its server speaks.
     */
    private record TabSettings(HttpMode mode, java.util.Map<String, String> overrides) {}
    private final java.util.ArrayDeque<Closed> closed = new java.util.ArrayDeque<>();
    private boolean restoring;

    /** A named set of tabs, shown as one coloured block in the strip. */
    static final class TabGroup {
        String name;
        Color color;
        boolean collapsed;
        final java.util.List<Component> members = new java.util.ArrayList<>();
        /** Members taken out of the strip while the group is folded away. */
        final java.util.List<Hidden> hidden = new java.util.ArrayList<>();
        JPanel headerBody;
        GroupHeader header;
        JLabel note;
        /** What Send does in this group's tabs, chosen under the Send arrow. */
        SendMode mode = SendMode.CURRENT;
        TabGroup(String name, Color color) { this.name = name; this.color = color; }
    }

    /** The mark on the Send arrow: a small chevron pointing down, in the colour of text on the accent. */
    static final class SendArrowMark implements Icon {
        @Override public int getIconWidth() { return 10; }
        @Override public int getIconHeight() { return 6; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.setColor(c.isEnabled() ? Theme.ON_ACCENT : Theme.DISABLED_TEXT);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            java.awt.geom.Path2D.Float p = new java.awt.geom.Path2D.Float();
            p.moveTo(x + 1, y + 1);
            p.lineTo(x + 5, y + 5);
            p.lineTo(x + 9, y + 1);
            g2.draw(p);
            g2.dispose();
        }
    }

    /** The choices under the Send arrow of a grouped tab. */
    enum SendMode {
        CURRENT(I18n.t("Send (current tab)")),
        SEQUENCE_SINGLE(I18n.t("Send group in sequence (single connection)")),
        SEQUENCE_SEPARATE(I18n.t("Send group in sequence (separate connections)")),
        PARALLEL(I18n.t("Send group in parallel"));
        final String title;
        SendMode(String title) { this.title = title; }
    }

    /** A member's title and header, kept while its group is folded away. */
    private static final class Hidden {
        final String title;
        final Component tab;
        final Component tabComponent;
        final String tooltip;
        Hidden(String title, Component tab, Component tabComponent, String tooltip) {
            this.title = title; this.tab = tab; this.tabComponent = tabComponent; this.tooltip = tooltip;
        }
    }

    /** Colours new groups take, in turn. */
    /** The colours a group may take: seven soft, a grey, seven strong. */
    private static final Color[] GROUP_COLORS = {
            new Color(0xDD, 0xDD, 0xFB), new Color(0xFB, 0xD9, 0xD9), new Color(0xFB, 0xE2, 0xCC), new Color(0xD2, 0xEE, 0xD2),
            new Color(0xDB, 0xE7, 0xFB), new Color(0xCD, 0xF1, 0xF6), new Color(0xF8, 0xD8, 0xF2), new Color(0xB9, 0xB9, 0xB9),
            new Color(0x8E, 0x8E, 0xEE), new Color(0xE6, 0x62, 0x78), new Color(0xE6, 0x9E, 0x48), new Color(0x5D, 0xB6, 0x5D),
            new Color(0x6A, 0x8D, 0xCE), new Color(0x5D, 0xC4, 0xD4), new Color(0xD6, 0x68, 0x98)};

    private final java.util.List<TabGroup> tabGroups = new java.util.ArrayList<>();
    private final java.util.Map<Component, TabGroup> groupOf = new java.util.HashMap<>();
    private final java.util.Map<Component, TabGroup> headerGroup = new java.util.HashMap<>();
    /** A tab is being reordered, not closed. */
    private boolean movingTab;
    /** A group is folding or unfolding, not closing its tabs. */
    private boolean groupChanging;
    private boolean selectingHeader;

    /** Rename a tab in the tab itself. */
    private void renameTab(int i) { osertsuite.ui.TabStrip.editTitle(tabs, i); }

    private void reopenClosed() {
        Closed c = closed.poll();
        if (c == null) return;
        if (c.webSocketUrl() != null) addTab(c.title(), webSocketTab(c.webSocketUrl()));
        else newTab(c.svc(), new HttpMessage(c.request()), c.title()).use(c.settings());
    }

    /** The menu of the "+" tab: what can be opened, and what can be done to the strip. */
    private JPopupMenu plusMenu() {
        JPopupMenu m = new JPopupMenu();
        // The marks: a plain plus, a bin, a curved arrow; a rule above and below Close all tabs.
        add(m, "New HTTP tab", Glyphs.plus(15, Theme.ICON), this::newBlankTab);
        add(m, "New WebSocket tab", Glyphs.websocket(15, Theme.ICON), this::newWebSocketTab);
        add(m, "New tab group", Glyphs.tabGroup(15, Theme.ICON), () -> newGroupDialog(null));
        m.addSeparator();
        add(m, "Close all tabs", Glyphs.trash(15, Theme.ICON), this::closeAllTabs);
        m.addSeparator();
        JMenuItem reopen = add(m, "Reopen closed tab", Glyphs.restore(15, Theme.ICON), this::reopenClosed);
        reopen.setEnabled(!closed.isEmpty());
        return m;
    }

    /** Close every request tab, leaving one blank one, as the "+" menu's item does. */
    void closeAllTabs() {
        groupChanging = true;
        try {
            java.util.Set<Component> remembered = new java.util.HashSet<>();
            // A folded-away tab is not in the strip, but it is still one to close.
            for (TabGroup g : tabGroups) {
                for (Component m : g.members) {
                    if ((m instanceof RepeaterTab || m instanceof WebSocketTab) && remembered.add(m)) {
                        if (tabs.indexOfComponent(m) < 0 && m instanceof WebSocketTab ws) ws.disconnect();
                        rememberClosed(m);
                    }
                }
            }
            for (int i = tabs.getTabCount() - 1; i >= 0; i--) {
                if ("+".equals(tabs.getTitleAt(i)) && !TabStrip.isGroupHeader(tabs, i)) continue;
                Component c = tabs.getComponentAt(i);
                if ((c instanceof RepeaterTab || c instanceof WebSocketTab) && remembered.add(c)) {
                    rememberClosed(c);
                }
                tabs.remove(i);
            }
            tabGroups.clear();
            groupOf.clear();
            headerGroup.clear();
        } finally {
            groupChanging = false;
        }
        newBlankTab();
    }

    // ---------------- tab groups ----------------

    /** The index just before "+", or the end when the strip is not wrapped yet. */
    private int beforePlusIndex() {
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if ("+".equals(tabs.getTitleAt(i))) return i;
        }
        return tabs.getTabCount();
    }

    private int firstIndex(java.util.List<Component> members) {
        int first = -1;
        for (Component m : members) {
            int i = tabs.indexOfComponent(m);
            if (i >= 0 && (first < 0 || i < first)) first = i;
        }
        return first;
    }

    private int lastMemberIndex(TabGroup g) {
        int last = -1;
        for (Component m : g.members) {
            int i = tabs.indexOfComponent(m);
            if (i > last) last = i;
        }
        return last;
    }

    /** Open the "Create new group" window; {@code seed} is ticked beforehand. */
    private void newGroupDialog(Component seed) { groupDialog(null, seed); }

    /** Open the same window for an existing group. */
    private void editGroupDialog(TabGroup g) { groupDialog(g, null); }

    /**
     * "Create new group": a name, a tick list of the tabs to add, and a row of
     * colours. The same window edits an existing group.
     */
    private void groupDialog(TabGroup editing, Component seed) {
        JTextField name = Ui.field(editing != null ? editing.name : "Group " + (tabGroups.size() + 1));
        java.util.LinkedHashMap<JCheckBox, Component> choices = new java.util.LinkedHashMap<>();
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        for (Object[] row : logicalTabs()) {
            Component tab = (Component) row[0];
            String title = (String) row[1];
            JCheckBox box = Ui.check(title,
                    editing != null ? groupOf.get(tab) == editing : tab == seed);
            box.setOpaque(false);
            box.setFont(Ui.PLAIN);
            choices.put(box, tab);
            list.add(box);
        }
        JScrollPane scroll = new JScrollPane(list);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setPreferredSize(new Dimension(390, Math.min(190, Math.max(72, choices.size() * 24 + 8))));

        JPanel colors = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
        colors.setOpaque(false);
        ButtonGroup colorChoice = new ButtonGroup();
        int pick = editing != null ? nearestColor(editing.color) : tabGroups.size() % GROUP_COLORS.length;
        JToggleButton[] swatches = new JToggleButton[GROUP_COLORS.length];
        for (int k = 0; k < GROUP_COLORS.length; k++) {
            JToggleButton b = new JToggleButton();
            b.setIcon(swatch(GROUP_COLORS[k], false));
            b.setSelectedIcon(swatch(GROUP_COLORS[k], true));
            b.setSelected(k == pick);
            b.setToolTipText(I18n.t("Colour {0}", k + 1));
            b.setContentAreaFilled(false);
            b.setBorderPainted(false);
            b.setFocusPainted(false);
            b.setPreferredSize(new Dimension(26, 26));
            colorChoice.add(b);
            colors.add(b);
            swatches[k] = b;
        }

        // The window: the name, the tick list with Select all at its right,
        // the row of colours, then Cancel and the one coloured button.
        JLabel all = new JLabel(I18n.t("<html><u>Select all</u></html>"));
        all.setFont(Ui.PLAIN);
        all.setForeground(Ui.ACCENT);
        all.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        all.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { for (JCheckBox box : choices.keySet()) box.setSelected(true); }
        });
        JPanel listHead = new JPanel(new BorderLayout());
        listHead.setOpaque(false);
        listHead.add(Ui.label(I18n.t("Add tabs to group:")), BorderLayout.WEST);
        listHead.add(all, BorderLayout.EAST);
        JPanel nameHead = new JPanel(new BorderLayout());
        nameHead.setOpaque(false);
        nameHead.add(Ui.label(I18n.t("Group name:")), BorderLayout.WEST);
        JPanel form = Ui.vbox(
                nameHead,
                Box.createVerticalStrut(6),
                name,
                Box.createVerticalStrut(12),
                listHead,
                Box.createVerticalStrut(4),
                new JSeparator(),
                scroll,
                new JSeparator(),
                Box.createVerticalStrut(6),
                colors);
        String title = editing == null ? "Create new group" : "Edit group";
        JButton cancel = Ui.button(I18n.t("Cancel")), create = Ui.primaryButton(editing == null ? "Create" : "Save", null);
        Object[] options = { cancel, create };
        for (int k = 0; k < options.length; k++) {
            int value = k;
            ((JButton) options[k]).addActionListener(e -> {
                JOptionPane pane = (JOptionPane) SwingUtilities.getAncestorOfClass(JOptionPane.class, (Component) e.getSource());
                if (pane != null) pane.setValue(options[value]);
            });
        }
        int chosen = JOptionPane.showOptionDialog(ctx == null ? null : ctx.frame(), form, title,
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, create);
        if (chosen != 1) return;
        String groupName = name.getText().trim();
        if (groupName.isEmpty()) {
            JOptionPane.showMessageDialog(ctx == null ? null : ctx.frame(),
                    I18n.t("A tab group needs a name."), title, JOptionPane.WARNING_MESSAGE);
            return;
        }
        for (TabGroup other : tabGroups) {
            if (other != editing && other.name.equalsIgnoreCase(groupName)) {
                JOptionPane.showMessageDialog(ctx == null ? null : ctx.frame(),
                        "There is already a tab group called \"" + other.name + "\".", title, JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        int colorIndex = 0;
        for (int k = 0; k < swatches.length; k++) if (swatches[k].isSelected()) colorIndex = k;
        java.util.List<Component> members = new java.util.ArrayList<>();
        for (java.util.Map.Entry<JCheckBox, Component> e : choices.entrySet()) {
            if (e.getKey().isSelected()) members.add(e.getValue());
        }
        if (members.isEmpty()) {
            JOptionPane.showMessageDialog(ctx == null ? null : ctx.frame(),
                    I18n.t("Tick at least one tab to put in the group."), title, JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (editing == null) createGroup(groupName, GROUP_COLORS[colorIndex], members);
        else applyGroup(editing, groupName, GROUP_COLORS[colorIndex], members);
    }

    /** Create a group and put its block in the strip where the first tab was. */
    TabGroup createGroup(String name, Color color, java.util.List<Component> members) {
        TabGroup g = new TabGroup(name, color);
        tabGroups.add(g);
        ensureHeader(g, firstIndex(members));
        for (Component m : members) joinGroup(g, m);
        updateGroupHeader(g);
        return g;
    }

    /** Apply the "Edit group" window: rename, recolour and change the members. */
    private void applyGroup(TabGroup g, String name, Color color, java.util.List<Component> chosen) {
        g.name = name;
        g.color = color;
        for (Component m : new java.util.ArrayList<>(g.members)) {
            if (!chosen.contains(m)) detach(g, m);
        }
        for (Component m : chosen) {
            if (groupOf.get(m) != g) joinGroup(g, m);
        }
        if (g.headerBody == null) ensureHeader(g, -1);
        updateGroupHeader(g);
        int i = tabs.indexOfComponent(g.headerBody);
        if (i >= 0) tabs.setTitleAt(i, g.name);
    }

    /** Put a tab in a group, keeping the group's tabs together after its block. */
    void joinGroup(TabGroup g, Component tab) {
        if (g == null || tab == null || groupOf.get(tab) == g) return;
        TabGroup old = groupOf.get(tab);
        if (old != null) {
            detach(old, tab);
            if (old.members.isEmpty()) removeGroup(old);
        }
        if (g.collapsed) {
            int i = tabs.indexOfComponent(tab);
            if (i >= 0) {
                Hidden h = new Hidden(tabs.getTitleAt(i), tab, tabs.getTabComponentAt(i), tabs.getToolTipTextAt(i));
                movingTab = true;
                try {
                    hideInGroup(tab);
                    tabs.remove(i);
                } finally { movingTab = false; }
                g.hidden.add(h);
            }
            g.members.add(tab);
            groupOf.put(tab, g);
            updateGroupHeader(g);
            return;
        }
        if (g.headerBody == null) ensureHeader(g, tabs.indexOfComponent(tab));
        int last = lastMemberIndex(g);
        int target = last >= 0 ? last + 1 : tabs.indexOfComponent(g.headerBody) + 1;
        moveTab(tab, target);
        g.members.add(tab);
        groupOf.put(tab, g);
        updateGroupHeader(g);
    }

    /** Take a tab out of its group and leave the group in place. */
    private void leaveGroup(Component tab) {
        TabGroup g = groupOf.get(tab);
        if (g == null) return;
        detach(g, tab);
        if (g.members.isEmpty()) removeGroup(g);
    }

    private void detach(TabGroup g, Component tab) {
        groupOf.remove(tab);
        g.members.remove(tab);
        Hidden hidden = takeHidden(g, tab);
        if (hidden != null) {
            // A folded-away tab that leaves its group comes back into the strip.
            int at = tabs.indexOfComponent(g.headerBody) + 1;
            movingTab = true;
            try {
                tabs.insertTab(hidden.title, null, hidden.tab, hidden.tooltip, at);
                tabs.setTabComponentAt(at, hidden.tabComponent);
                showInGroup(hidden.tab);
            } finally { movingTab = false; }
        }
        if (g.collapsed) moveTab(tab, beforePlusIndex());
        else if (!g.members.isEmpty()) {
            int last = lastMemberIndex(g);
            if (last >= 0) moveTab(tab, last + 1);
        }
        updateGroupHeader(g);
    }

    /** Remove every tab's membership and the group's block, leaving the tabs. */
    private void ungroup(TabGroup g) {
        int at = g.headerBody == null ? -1 : tabs.indexOfComponent(g.headerBody);
        if (g.collapsed) {
            int insert = at < 0 ? beforePlusIndex() : at + 1;
            groupChanging = true;
            try {
                for (Hidden h : g.hidden) {
                    tabs.insertTab(h.title, null, h.tab, h.tooltip, insert);
                    tabs.setTabComponentAt(insert, h.tabComponent);
                    showInGroup(h.tab);
                    insert++;
                }
            } finally { groupChanging = false; }
            g.hidden.clear();
            g.collapsed = false;
        }
        for (Component m : g.members) groupOf.remove(m);
        g.members.clear();
        removeGroup(g);
    }

    /** Close every tab of a group, and the group itself. */
    private void closeGroup(TabGroup g) {
        groupChanging = true;
        try {
            for (Component m : g.members) {
                int i = tabs.indexOfComponent(m);
                if (i >= 0) {
                    if (m instanceof RepeaterTab || m instanceof WebSocketTab) rememberClosed(m);
                    tabs.remove(i);
                } else if (m instanceof RepeaterTab || m instanceof WebSocketTab) {
                    // Folded away, so it is not in the strip, but it is still a tab to close.
                    if (m instanceof WebSocketTab ws) ws.disconnect();
                    rememberClosed(m);
                }
            }
            removeGroup(g);
        } finally { groupChanging = false; }
        if (TabStrip.count(tabs) == 0) newBlankTab();
    }

    private void rememberClosed(Component tab) {
        String title = titleOf(groupOf.get(tab), tab);
        if (tab instanceof RepeaterTab http) closed.push(new Closed(title, http.service(), http.reqEditor.bytes(), http.settings(), null));
        else if (tab instanceof WebSocketTab ws) closed.push(new Closed(title, null, null, null, ws.url()));
        else return;
        while (closed.size() > 20) closed.removeLast();
    }

    /** Remove a group's block and forget it; its tabs are left ungrouped. */
    private void removeGroup(TabGroup g) {
        for (Component m : g.members) groupOf.remove(m);
        g.members.clear();
        g.hidden.clear();
        int i = g.headerBody == null ? -1 : tabs.indexOfComponent(g.headerBody);
        if (i >= 0) tabs.remove(i);
        headerGroup.remove(g.headerBody);
        tabGroups.remove(g);
        applyGroupColors(g);   // anything left standalone goes back to a plain pill
    }

    /** Add a group's block, unless it is already there. */
    private void ensureHeader(TabGroup g, int at) {
        if (g.headerBody != null) { updateGroupHeader(g); return; }
        GroupHeader head = new GroupHeader(g);
        head.putClientProperty(TabStrip.GROUP_HEADER, Boolean.TRUE);
        JPanel body = new JPanel(new BorderLayout());
        body.setBackground(Theme.BG);
        JLabel note = Ui.label("");
        note.setHorizontalAlignment(SwingConstants.CENTER);
        body.add(note, BorderLayout.CENTER);
        g.headerBody = body;
        g.header = head;
        g.note = note;
        headerGroup.put(body, g);
        if (at < 0 || at > tabs.getTabCount()) at = beforePlusIndex();
        tabs.insertTab(g.name, null, body, "Tab group: " + g.name, at);
        tabs.setTabComponentAt(at, head);
        updateGroupHeader(g);
    }

    /** Repaint every member of a group, and the standalone look of anything no longer in it. */
    private void applyGroupColors(TabGroup g) {
        for (int i = 0; i < tabs.getTabCount(); i++) {
            Component c = tabs.getComponentAt(i);
            if (TabStrip.isGroupHeader(tabs, i)) continue;
            TabGroup owner = groupOf.get(c);
            TabStrip.setGroupColor(tabs.getTabComponentAt(i), owner == null ? null : owner.color);
        }
        tabs.repaint();
        refreshSendArrows();   // a grouped tab's Send has the arrow, a standalone one has not
    }

    private void updateGroupHeader(TabGroup g) {
        applyGroupColors(g);
        int i = g.headerBody == null ? -1 : tabs.indexOfComponent(g.headerBody);
        if (i >= 0) {
            tabs.setTitleAt(i, g.name);
            tabs.setToolTipTextAt(i, "Tab group: " + g.name
                    + " (" + g.members.size() + (g.members.size() == 1 ? " tab)" : " tabs)"));
        }
        if (g.header != null) {
            g.header.setToolTipText(I18n.t("Tab group: {0}", g.name));
            g.header.invalidate();
            g.header.revalidate();
            g.header.repaint();
        }
        if (g.note != null) {
            g.note.setText(g.collapsed
                    ? "Group \"" + g.name + "\" is folded away. Click its block in the tab strip to unfold it."
                    : "Group \"" + g.name + "\"");
        }
    }

    /** Fold a group's tabs away, or bring them back. */
    void setGroupCollapsed(TabGroup g, boolean collapsed) {
        if (g == null || g.collapsed == collapsed) return;
        Component selected = tabs.getSelectedComponent();
        boolean selectedInside = g.members.contains(selected);
        groupChanging = true;
        try {
            if (collapsed) {
                g.hidden.clear();
                for (Component m : g.members) {
                    int i = tabs.indexOfComponent(m);
                    if (i < 0) continue;
                    g.hidden.add(new Hidden(tabs.getTitleAt(i), m, tabs.getTabComponentAt(i), tabs.getToolTipTextAt(i)));
                    hideInGroup(m);
                    tabs.remove(i);
                }
                g.collapsed = true;
            } else {
                int at = tabs.indexOfComponent(g.headerBody) + 1;
                for (Hidden h : g.hidden) {
                    tabs.insertTab(h.title, null, h.tab, h.tooltip, at);
                    tabs.setTabComponentAt(at, h.tabComponent);
                    showInGroup(h.tab);
                    at++;
                }
                g.hidden.clear();
                g.collapsed = false;
            }
        } finally { groupChanging = false; }
        updateGroupHeader(g);
        if (collapsed) {
            if (selectedInside) selectNearestVisible(g);
        } else if (selectedInside || tabs.getSelectedComponent() == g.headerBody) {
            selectFirstMember(g);
        }
        tabs.revalidate();
        tabs.repaint();
    }

    private void selectFirstMember(TabGroup g) {
        for (Component m : g.members) {
            if (tabs.indexOfComponent(m) >= 0) { tabs.setSelectedComponent(m); return; }
        }
    }

    /** With a group folded away, choose the closest tab still shown. */
    private void selectNearestVisible(TabGroup g) {
        int h = g.headerBody == null ? -1 : tabs.indexOfComponent(g.headerBody);
        for (int i = h + 1; i >= 0 && i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof RepeaterTab) { tabs.setSelectedComponent(tabs.getComponentAt(i)); return; }
        }
        for (int i = h - 1; i >= 0; i--) {
            if (tabs.getComponentAt(i) instanceof RepeaterTab) { tabs.setSelectedComponent(tabs.getComponentAt(i)); return; }
        }
        if (h >= 0) tabs.setSelectedComponent(g.headerBody);
    }

    /** Move a tab within the strip without its counting as closed. */
    private void moveTab(Component tab, int target) {
        int from = tabs.indexOfComponent(tab);
        if (from < 0) return;
        if (target > from) target--;
        if (target < 0) target = 0;
        if (target > tabs.getTabCount()) target = tabs.getTabCount();
        if (target == from) return;
        String title = tabs.getTitleAt(from);
        String tip = tabs.getToolTipTextAt(from);
        Component head = tabs.getTabComponentAt(from);
        boolean selected = tabs.getSelectedComponent() == tab;
        movingTab = true;
        try {
            hideInGroup(tab);
            tabs.remove(from);
            tabs.insertTab(title, null, tab, tip, target);
            tabs.setTabComponentAt(target, head);
            showInGroup(tab);
        } finally { movingTab = false; }
        if (selected) tabs.setSelectedComponent(tab);
        tabs.revalidate();
    }

    /** A WebSocket tab being folded away or reordered must not lose its socket. */
    private static void hideInGroup(Component c) {
        if (c instanceof WebSocketTab ws) ws.setHiddenByGroup(true);
    }

    private static void showInGroup(Component c) {
        if (c instanceof WebSocketTab ws) { ws.setHiddenByGroup(false); ws.refreshAfterMove(); }
    }

    private Hidden takeHidden(TabGroup g, Component tab) {
        for (java.util.Iterator<Hidden> it = g.hidden.iterator(); it.hasNext();) {
            Hidden h = it.next();
            if (h.tab == tab) { it.remove(); return h; }
        }
        return null;
    }

    /** Forget a folded-away member that was closed for good. */
    private void forgetHidden(TabGroup g, Component tab) {
        for (java.util.Iterator<Hidden> it = g.hidden.iterator(); it.hasNext();) {
            if (it.next().tab == tab) it.remove();
        }
    }

    /** Every tab in the order it should be saved, whether folded away or not. */
    private java.util.List<Object[]> logicalTabs() {
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        java.util.Set<Component> seen = new java.util.HashSet<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            Component c = tabs.getComponentAt(i);
            TabGroup g = headerGroup.get(c);
            if (g != null) {
                for (Component m : g.members) {
                    if (seen.add(m)) out.add(new Object[]{m, titleOf(g, m), g});
                }
            } else if (!"+".equals(tabs.getTitleAt(i)) && !groupOf.containsKey(c)) {
                if (seen.add(c)) out.add(new Object[]{c, tabs.getTitleAt(i), null});
            }
        }
        for (TabGroup g : tabGroups) {
            for (Component m : g.members) {
                if (seen.add(m)) out.add(new Object[]{m, titleOf(g, m), g});
            }
        }
        return out;
    }

    private String titleOf(TabGroup g, Component tab) {
        int i = tabs.indexOfComponent(tab);
        if (i >= 0) return tabs.getTitleAt(i);
        if (g != null) for (Hidden h : g.hidden) if (h.tab == tab) return h.title;
        return tab instanceof JComponent c && c.getClientProperty(TITLE) instanceof String last ? last : "";
    }

    /** Look at a group from a test or another part of the tool. */
    TabGroup groupOfTab(Component tab) { return groupOf.get(tab); }
    java.util.List<TabGroup> groups() { return java.util.Collections.unmodifiableList(tabGroups); }

    private static int nearestColor(Color c) {
        for (int i = 0; i < GROUP_COLORS.length; i++) if (GROUP_COLORS[i].equals(c)) return i;
        return 0;
    }

    private static Color contrast(Color c) { return TabStrip.contrastOn(c); }

    /**
     * The block a tab group shows in the strip: its colour, its name, how many
     * tabs it holds, and a chevron that folds it away.
     */
    private final class GroupHeader extends JPanel {
        private final TabGroup group;

        GroupHeader(TabGroup group) {
            this.group = group;
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText("Tab group: " + group.name);
            addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(java.awt.event.MouseEvent e) {
                    if (e.isPopupTrigger()) { showMenu(e); return; }
                    if (!SwingUtilities.isLeftMouseButton(e)) return;
                    if (chevronArea().contains(e.getPoint()) || group.collapsed) {
                        setGroupCollapsed(group, !group.collapsed);
                        return;
                    }
                    // Choosing the block brings the group's first tab to the front.
                    int i = tabs.indexOfComponent(group.headerBody);
                    if (i >= 0) tabs.setSelectedIndex(i);
                }

                @Override public void mouseReleased(java.awt.event.MouseEvent e) {
                    if (e.isPopupTrigger()) showMenu(e);
                }

                private void showMenu(java.awt.event.MouseEvent e) {
                    groupMenu(group).show(e.getComponent(), e.getX(), e.getY());
                }
            });
        }

        /** The right-hand part of the block where the chevron is drawn. */
        private Rectangle chevronArea() {
            return new Rectangle(Math.max(0, getWidth() - 26), 0, 26, getHeight());
        }

        @Override public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(groupFont());
            String count = String.valueOf(group.members.size());
            FontMetrics bm = getFontMetrics(groupFont().deriveFont(Font.BOLD));
            int w = 8 + 14 + 9 + fm.stringWidth(group.name) + 10 + Math.max(30, bm.stringWidth(count) + 18) + 10 + 12 + 10;
            // As tall as the tabs beside it, so the block and its tabs line up as one bar.
            return new Dimension(Math.max(52, w), osertsuite.ui.theme.PillTabbedPaneUI.HEIGHT);
        }

        @Override public Dimension getMinimumSize() { return getPreferredSize(); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            boolean open = !group.collapsed && !group.members.isEmpty();
            // One bar with its tabs: the group's colour inside a hairline of a
            // deeper shade. An open group's tabs continue the bar, so this part runs on past its right edge.
            java.awt.geom.RoundRectangle2D.Float bar = new java.awt.geom.RoundRectangle2D.Float(0, 0, open ? w + 20 : w, h, 8, 8);
            g.clipRect(0, 0, w, h);
            g.setColor(group.color);
            g.fill(bar);
            Color line = TabStrip.groupLine(group.color);
            g.setColor(line);
            g.setStroke(new BasicStroke(1f));
            g.draw(new java.awt.geom.RoundRectangle2D.Float(0.5f, 0.5f, bar.width - 1, h - 1, 8, 8));

            // A filled folder, the name, and the count in bold on a badge of the deeper shade.
            Color ink = contrast(group.color);
            g.setColor(line);
            java.awt.geom.Path2D folder = new java.awt.geom.Path2D.Double();
            int fx = 8, fy = h / 2 - 6;
            folder.moveTo(fx, fy + 12); folder.lineTo(fx, fy); folder.lineTo(fx + 5, fy); folder.lineTo(fx + 7, fy + 2.5);
            folder.lineTo(fx + 14, fy + 2.5); folder.lineTo(fx + 14, fy + 12); folder.closePath();
            g.fill(folder);
            g.setColor(ink);
            g.setFont(groupFont());
            FontMetrics fm = g.getFontMetrics();
            int y = (h - fm.getHeight()) / 2 + fm.getAscent();
            int nameAt = fx + 14 + 9;
            g.drawString(group.name, nameAt, y);
            int nameEnd = nameAt + fm.stringWidth(group.name);
            String count = String.valueOf(group.members.size());
            Font bold = groupFont().deriveFont(Font.BOLD);
            FontMetrics bm = g.getFontMetrics(bold);
            int bw = Math.max(30, bm.stringWidth(count) + 18), bh = 18, bx = nameEnd + 10, by = (h - bh) / 2;
            g.setColor(line);
            g.fillRoundRect(bx, by, bw, bh, bh, bh);
            g.setColor(ink);
            g.setFont(bold);
            g.drawString(count, bx + (bw - bm.stringWidth(count)) / 2, y);

            // The chevron points left while the group is open (it folds the tabs away) and right when folded.
            int cx = w - 17, cy = h / 2;
            java.awt.geom.Path2D p = new java.awt.geom.Path2D.Double();
            if (group.collapsed) {
                p.moveTo(cx - 2, cy - 4);
                p.lineTo(cx + 2, cy);
                p.lineTo(cx - 2, cy + 4);
            } else {
                p.moveTo(cx + 2, cy - 4);
                p.lineTo(cx - 2, cy);
                p.lineTo(cx + 2, cy + 4);
            }
            g.setColor(contrast(group.color));
            g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(p);
            g.dispose();
        }
    }

    private static Font groupFont() { return Ui.PLAIN; }

    private static Icon swatch(Color c, boolean selected) {
        return new Icon() {
            @Override public int getIconWidth() { return 20; }
            @Override public int getIconHeight() { return 20; }
            @Override public void paintIcon(Component comp, Graphics g0, int x, int y) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(c);
                g.fillRoundRect(x + 1, y + 1, 18, 18, 6, 6);
                if (selected) {
                    g.setColor(contrast(c));
                    g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.drawLine(x + 6, y + 11, x + 9, y + 14);
                    g.drawLine(x + 9, y + 14, x + 15, y + 6);
                }
                g.dispose();
            }
        };
    }

    /** Every request tab in the strip, in order (the "+" tab is not one); those of a folded group are not in it. */
    private java.util.List<RepeaterTab> requestTabs() {
        java.util.List<RepeaterTab> out = new java.util.ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            if (tabs.getComponentAt(i) instanceof RepeaterTab t) out.add(t);
        }
        return out;
    }

    /** Every request or WebSocket tab, in strip order (the "+" tab is not one). */
    private java.util.List<Component> visibleTabs() {
        java.util.List<Component> out = new java.util.ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            Component c = tabs.getComponentAt(i);
            if (c instanceof RepeaterTab || c instanceof WebSocketTab) out.add(c);
        }
        return out;
    }

    private void closeTabs(java.util.function.Predicate<Component> which) {
        for (Component t : visibleTabs()) {
            if (which.test(t) && osertsuite.ui.TabStrip.count(tabs) > 1) tabs.remove(t);
        }
    }

    /**
     * Send every tab's request one after another, each on its own connection,
     * waiting for a response before the next is sent. This is what a multi-step
     * process (log in, then act) needs.
     */
    private void sendAllInSequence() {
        sendInSequence(requestTabs(), Boolean.FALSE);
    }

    /**
     * Send tabs one after another, each waiting for the answer before the next. {@code oneConnection}
     * true keeps the connection open for the next request; false gives each request a connection of its own.
     */
    private void sendInSequence(java.util.List<RepeaterTab> all, Boolean oneConnection) {
        if (groupSending) return;   // a group is already on its way; Send twice does not send it twice
        groupSending = true;
        Thread t = new Thread(() -> {
            try {
                for (RepeaterTab tab : all) {
                    try {
                        SwingUtilities.invokeAndWait(() -> tab.sendNow(oneConnection, false));
                        Thread w = tab.worker;
                        if (w != null) w.join();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    } catch (Exception e) {
                        Debug.log("repeater sequence: " + e);
                    }
                }
            } finally {
                groupSending = false;
            }
        }, "repeater-sequence");
        t.setDaemon(true);
        t.start();
    }

    private GroupSend groupSend;

    /** A group is being sent one tab after another; a second Send while it runs is refused. */
    private volatile boolean groupSending;

    private GroupSend groupSend() {
        if (groupSend == null) groupSend = new GroupSend(osertsuite.race.Sender.http());
        return groupSend;
    }

    /** The request tabs of a group, in order; folded-away ones count. */
    private java.util.List<RepeaterTab> requestMembers(TabGroup g) {
        java.util.List<RepeaterTab> out = new java.util.ArrayList<>();
        for (Component m : g.members) if (m instanceof RepeaterTab t) out.add(t);
        return out;
    }

    /** Send pressed in a grouped tab whose group is set to send as a group. */
    void sendGroup(TabGroup g) {
        java.util.List<RepeaterTab> members = requestMembers(g);
        switch (g.mode) {
            case SEQUENCE_SINGLE -> sendInSequence(members, Boolean.TRUE);
            case SEQUENCE_SEPARATE -> sendInSequence(members, Boolean.FALSE);
            case PARALLEL -> groupSend().send(members);
            default -> { }
        }
    }

    /** The parallel label names how the requests are held, which depends on the protocol of the tab. */
    static String parallelTitle(HttpMode mode) {
        String how = switch (mode) {
            case HTTP_1 -> "last-byte sync";
            case HTTP_2, HTTP_2_IGNORE_ALPN -> "single-packet attack";
            // Auto may negotiate either protocol, so it cannot promise one packet before the connection is made.
            case AUTO -> "start together";
        };
        return SendMode.PARALLEL.title + " (" + how + ")";
    }

    /** After a tab joins or leaves a group: show or hide each tab's Send arrow. */
    private void refreshSendArrows() {
        for (Component c : allRequestComponents()) if (c instanceof RepeaterTab t) t.refreshSendArrow();
    }

    /** Every request tab, shown or folded away in a group. */
    private java.util.List<Component> allRequestComponents() {
        java.util.List<Component> out = new java.util.ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) out.add(tabs.getComponentAt(i));
        for (TabGroup g : tabGroups) for (Hidden h : g.hidden) out.add(h.tab);
        return out;
    }

    /** Send every tab's request at the same moment, each on its own connection, whatever Send does in the group a tab is in. */
    private void sendAllInParallel() {
        for (RepeaterTab tab : requestTabs()) tab.sendNow(null, false);
    }

    /** The right-click menu of one tab's header. */
    JPopupMenu tabMenu(Component c) {
        TabGroup header = headerGroup.get(c);
        if (header != null) return groupMenu(header);
        JPopupMenu m = new JPopupMenu();
        boolean http = c instanceof RepeaterTab;
        boolean webSocket = c instanceof WebSocketTab;
        if (!http && !webSocket) { addGroupMenu(m, c); return m; }

        int index = tabs.indexOfComponent(c);
        add(m, "Rename tab", () -> renameTab(index));
        if (http) {
            RepeaterTab tab = (RepeaterTab) c;
            add(m, "Duplicate tab", () -> newTab(tab.service(), new HttpMessage(tab.reqEditor.bytes()), null).use(tab.settings()));
            m.addSeparator();
            add(m, I18n.t("Send all tabs in sequence (separate connections)"), this::sendAllInSequence);
            add(m, I18n.t("Send all tabs in parallel"), this::sendAllInParallel);
        } else {
            WebSocketTab tab = (WebSocketTab) c;
            add(m, "Duplicate tab", () -> newWebSocketTab(tab.url()));
        }
        m.addSeparator();
        JMenuItem close = add(m, "Close tab", () -> closeTabs(t -> t == c));
        JMenuItem others = add(m, "Close other tabs", () -> closeTabs(t -> t != c));
        JMenuItem left = add(m, "Close tabs to the left",
                () -> closeTabs(t -> tabs.indexOfComponent(t) < tabs.indexOfComponent(c)));
        JMenuItem right = add(m, "Close tabs to the right",
                () -> closeTabs(t -> tabs.indexOfComponent(t) > tabs.indexOfComponent(c)));
        JMenuItem reopen = add(m, "Reopen closed tab", this::reopenClosed);
        java.util.List<Component> shown = visibleTabs();
        boolean many = osertsuite.ui.TabStrip.count(tabs) > 1;
        close.setEnabled(many);
        others.setEnabled(many);
        left.setEnabled(shown.contains(c) && shown.indexOf(c) > 0);
        right.setEnabled(shown.contains(c) && shown.indexOf(c) < shown.size() - 1);
        reopen.setEnabled(!closed.isEmpty());
        addGroupMenu(m, c);
        return m;
    }

    /**
     * "Add tab to group", always offered on a tab, with a new group first.
     * A tab belongs to one group at a time.
     */
    private void addGroupMenu(JPopupMenu m, Component tab) {
        if (m.getComponentCount() > 0) m.addSeparator();
        JMenu join = new JMenu(I18n.t("Add tab to group"));
        join.setFont(Ui.PLAIN);
        JMenuItem fresh = new JMenuItem(I18n.t("New tab group"));
        fresh.setFont(Ui.PLAIN);
        fresh.addActionListener(e -> newGroupDialog(tab));
        join.add(fresh);
        if (!tabGroups.isEmpty()) join.addSeparator();
        for (TabGroup g : tabGroups) {
            JCheckBoxMenuItem mi = new JCheckBoxMenuItem(g.name, groupOf.get(tab) == g);
            mi.setFont(Ui.PLAIN);
            mi.addActionListener(e -> joinGroup(g, tab));
            join.add(mi);
        }
        m.add(join);
        TabGroup mine = groupOf.get(tab);
        if (mine != null) add(m, "Remove from tab group", () -> leaveGroup(tab));
    }

    /** The right-click menu of a group's block. */
    private JPopupMenu groupMenu(TabGroup g) {
        JPopupMenu m = new JPopupMenu();
        add(m, g.collapsed ? "Expand group" : "Collapse group", () -> setGroupCollapsed(g, !g.collapsed));
        add(m, "Edit group", () -> editGroupDialog(g));
        m.addSeparator();
        add(m, "Ungroup tabs", () -> ungroup(g));
        add(m, "Close group", () -> closeGroup(g));
        return m;
    }

    private static JMenuItem add(JPopupMenu m, String text, Runnable action) {
        JMenuItem mi = new JMenuItem(text);
        mi.setFont(Ui.PLAIN);
        mi.addActionListener(e -> action.run());
        m.add(mi);
        return mi;
    }

    private static JMenuItem add(JPopupMenu m, String text, Icon icon, Runnable action) {
        JMenuItem mi = new JMenuItem(I18n.t(text), icon);
        mi.setFont(Ui.PLAIN);
        mi.addActionListener(e -> action.run());
        m.add(mi);
        return mi;
    }

    @Override public Tab[] tabs() {
        tabs.setFont(Ui.PLAIN);
        // Before anything has been sent here the page that says how to begin is in front.
        boolean fresh = tabs.getTabCount() == 0 && ctx != null && !ctx.settings().getBool(INTRO_HIDDEN, false);
        if (tabs.getTabCount() == 0) newBlankTab();
        pages.setOpaque(false);
        pages.add(osertsuite.ui.TabStrip.wrap(tabs, () -> newBlankTab(), this::plusMenu), "tabs");
        pages.add(new osertsuite.ui.ToolIntro("Repeater",
                I18n.t("Change single requests and send them again, to see how your input alters the server's response."),
                osertsuite.ui.ToolIntro.arrows(), 51, 268, this::closeIntro, () -> {
            ctx.settings().setBool(INTRO_HIDDEN, true);
            closeIntro();
        }), "intro");
        introShown = fresh;
        pageCards.show(pages, fresh ? "intro" : "tabs");
        return new Tab[]{ new Tab("repeater", pages) };
    }

    /** Set once "Don't show this again" is chosen on the Repeater's first page. */
    static final String INTRO_HIDDEN = "repeater.introHidden";
    private final CardLayout pageCards = new CardLayout();
    private final JPanel pages = new JPanel(pageCards);
    private boolean introShown;

    /** Put the tabs in front; anything that arrives in the Repeater does this too. */
    private void closeIntro() {
        if (!introShown) return;
        introShown = false;
        pageCards.show(pages, "tabs");
    }

    @Override public java.io.Serializable saveState() {
        java.util.ArrayList<TabState> rows = new java.util.ArrayList<>();
        for (Object[] row : logicalTabs()) {
            TabGroup g = (TabGroup) row[2];
            TabState s = new TabState();
            s.title = (String) row[1];
            s.group = g == null ? null : g.name;
            s.next = counter.get();
            if (row[0] instanceof RepeaterTab rt) {
                s.host = rt.hostField.getText();
                try { s.port = Integer.parseInt(rt.portField.getText().trim()); } catch (Exception e) { s.port = 80; }
                s.secure = rt.sslBox.isSelected();
                s.req = rt.reqEditor.message().raw();
                s.resp = rt.respEditor.message().raw();
                TabSettings own = rt.settings();
                s.mode = own.mode() == null ? null : own.mode().name();
                s.overrides = new java.util.HashMap<>(own.overrides());
            } else if (row[0] instanceof WebSocketTab wt) {
                s.webSocket = true;
                s.wsUrl = wt.url();
                s.wsFrames = wt.history();
            } else {
                continue;
            }
            rows.add(s);
        }
        java.util.ArrayList<GroupState> groups = new java.util.ArrayList<>();
        for (TabGroup g : tabGroups) {
            if (g.members.isEmpty()) continue;
            GroupState gs = new GroupState();
            gs.name = g.name;
            gs.rgb = g.color.getRGB();
            gs.collapsed = g.collapsed;
            groups.add(gs);
        }
        if (rows.isEmpty() && groups.isEmpty()) return null;
        // With no groups the tab list is all there is, so it is saved in the
        // shape earlier builds already read: a group-free project still opens
        // in a build that has no tab groups at all.
        if (groups.isEmpty()) return rows;
        Snapshot snap = new Snapshot();
        snap.tabs = rows;
        snap.groups = groups;
        return snap;
    }

    @Override public void restoreState(java.io.Serializable state) {
        java.util.List<?> rows;
        java.util.List<?> savedGroups = java.util.Collections.emptyList();
        if (state instanceof Snapshot snap) {
            rows = snap.tabs == null ? java.util.Collections.emptyList() : snap.tabs;
            savedGroups = snap.groups == null ? java.util.Collections.emptyList() : snap.groups;
        } else if (state instanceof java.util.List<?> list) {
            // A project saved before tab groups existed.
            rows = list;
        } else {
            return;
        }
        if (rows.isEmpty() && savedGroups.isEmpty()) return;

        restoring = true;
        groupChanging = true;
        try {
            // Keep the "+" tab: it belongs to the strip, not to the project.
            for (int i = tabs.getTabCount() - 1; i >= 0; i--) {
                if ("+".equals(tabs.getTitleAt(i)) && !TabStrip.isGroupHeader(tabs, i)) continue;
                tabs.remove(i);
            }
            // Folded-away tabs are not in the strip; close their sockets too.
            for (TabGroup g : tabGroups) {
                for (Component m : g.members) {
                    if (tabs.indexOfComponent(m) < 0 && m instanceof WebSocketTab ws) ws.disconnect();
                }
            }
            tabGroups.clear();
            groupOf.clear();
            headerGroup.clear();
        } finally {
            restoring = false;
            groupChanging = false;
        }

        int next = 0;
        java.util.List<Component> madeTabs = new java.util.ArrayList<>();
        java.util.List<String> groupNames = new java.util.ArrayList<>();
        for (Object o : rows) {
            if (!(o instanceof TabState s)) continue;
            Component made;
            if (s.webSocket) {
                WebSocketTab wt = webSocketTab(s.wsUrl);
                wt.setHistory(s.wsFrames);
                String title = s.title == null || s.title.isBlank()
                        ? String.valueOf(counter.incrementAndGet()) : s.title;
                addTab(title, wt);
                made = wt;
            } else {
                HttpService svc = new HttpService(s.host == null ? "127.0.0.1" : s.host, s.port, s.secure);
                RepeaterTab rt = newTab(svc, new HttpMessage(s.req == null ? new byte[0] : s.req), s.title);
                if (s.resp != null && s.resp.length > 0) {
                    rt.respEditor.setMessage(svc, new HttpMessage(s.resp), rt.reqEditor.message());
                }
                rt.use(s.settings(ctx.projectTrusted()));
                made = rt;
            }
            madeTabs.add(made);
            groupNames.add(s.group);
            // Continue numbering where the project left off. A project saved
            // before the counter was kept falls back to its numbered titles.
            next = Math.max(next, s.next);
            if (s.title != null) {
                try { next = Math.max(next, Integer.parseInt(s.title.trim())); }
                catch (NumberFormatException renamed) { }
            }
        }

        java.util.Map<String, TabGroup> byName = new java.util.LinkedHashMap<>();
        for (Object o : savedGroups) {
            if (!(o instanceof GroupState gs) || gs.name == null || gs.name.isBlank()) continue;
            TabGroup g = new TabGroup(gs.name, new Color(gs.rgb, true));
            tabGroups.add(g);
            byName.put(gs.name, g);
        }
        for (int i = 0; i < madeTabs.size(); i++) {
            TabGroup g = groupNames.get(i) == null ? null : byName.get(groupNames.get(i));
            if (g != null) joinGroup(g, madeTabs.get(i));
        }
        for (TabGroup g : tabGroups) if (g.headerBody == null) ensureHeader(g, -1);
        for (Object o : savedGroups) {
            if (o instanceof GroupState gs && gs.collapsed) {
                TabGroup g = byName.get(gs.name);
                if (g != null) setGroupCollapsed(g, true);
            }
        }
        counter.accumulateAndGet(next, Math::max);
    }

    /** The state of one project: its request tabs and the groups that hold them. */
    private static final class Snapshot implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        java.util.List<TabState> tabs;
        java.util.List<GroupState> groups;
    }

    private static final class TabState implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        String title; String host; int port; boolean secure; byte[] req; byte[] resp;
        /** A WebSocket tab, with its URL and frame history, kept instead of an HTTP request. */
        boolean webSocket; String wsUrl; java.util.List<WebSocketTab.FrameState> wsFrames;
        /** The tab counter as it stood, so numbering continues when the project is opened again. */
        int next;
        /** The group this tab belonged to, or null when it stood on its own. */
        String group;
        /** What was set for this tab. The version is null when none was chosen, and both are in a project saved before they were kept. */
        String mode; java.util.HashMap<String, String> overrides;

        /** The settings that can be used: any Repeater would not have written itself is left out, and all but the version in a project that is not trusted. */
        TabSettings settings(boolean trusted) {
            HttpMode known = null;
            for (HttpMode m : HttpMode.values()) if (m.name().equals(mode)) known = m;
            java.util.Map<String, String> usable = new java.util.HashMap<>();
            java.util.Map<?, ?> saved = overrides;   // a file may have put anything in it
            if (trusted && saved != null) for (String key : RepeaterSettingsPanel.KEYS)
                if (saved.get(key) instanceof String v && RepeaterSettingsPanel.valid(key, v)) usable.put(key, v);
            return new TabSettings(known, usable);
        }
    }

    /** A tab group as the project keeps it: its name, colour and whether it was folded away. */
    private static final class GroupState implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        String name;
        int rgb;
        boolean collapsed;
    }

    @Override public boolean alwaysTabbed() { return false; }

    /** The Repeater menu: the front tab's settings, then its request's actions. Filled each time it opens. */
    @Override public JMenu[] menus() {
        JMenu menu = new JMenu("repeater");
        menu.addMenuListener(new javax.swing.event.MenuListener() {
            @Override public void menuSelected(javax.swing.event.MenuEvent e) { fillMenu(menu); }
            @Override public void menuDeselected(javax.swing.event.MenuEvent e) { }
            @Override public void menuCanceled(javax.swing.event.MenuEvent e) { }
        });
        fillMenu(menu);
        return new JMenu[]{ menu };
    }

    /** Move a popup's rows into a menu, from the row at {@code from}. */
    private static void move(JPopupMenu from, int first, JMenu into) {
        java.awt.Component[] rows = from.getComponents();
        for (int k = first; k < rows.length; k++) {
            if (rows[k] instanceof JMenuItem mi) { mi.setFont(Ui.PLAIN); into.add(mi); }
            else if (rows[k] instanceof JSeparator) into.addSeparator();
        }
    }

    private void fillMenu(JMenu menu) {
        menu.removeAll();
        if (tabs.getSelectedComponent() instanceof RepeaterTab t) {
            // The first two rows of the tab's own menu are its heading; the last is the HTTP version, which the tab shows as a chip.
            JPopupMenu settings = t.tabSettingsMenu();
            java.awt.Component[] rows = settings.getComponents();
            for (int k = 2; k < rows.length - 1; k++) if (rows[k] instanceof JMenuItem mi) menu.add(mi);
            menu.addSeparator();
            JMenu action = new JMenu(I18n.t("Action"));
            action.setFont(Ui.PLAIN);
            move(t.reqEditor.buildMenu(), 0, action);
            menu.add(action);
            menu.addSeparator();
        }
        JMenuItem seq = new JMenuItem(I18n.t("Send all tabs in sequence (separate connections)"));
        seq.addActionListener(e -> sendAllInSequence());
        JMenuItem par = new JMenuItem(I18n.t("Send all tabs in parallel"));
        par.addActionListener(e -> sendAllInParallel());
        JMenuItem reopen = new JMenuItem(I18n.t("Reopen closed tab"));
        reopen.addActionListener(e -> reopenClosed());
        for (JMenuItem m : new JMenuItem[]{ seq, par, reopen }) { m.setFont(Ui.PLAIN); menu.add(m); }
    }

    /**
     * A request sent here from another tool. It goes into the untouched tab 1 Repeater starts with,
     * when that is still the only tab, rather than opening tab 2 beside an empty tab 1.
     */
    RepeaterTab receiveRequest(HttpService svc, HttpMessage req, String caption) {
        return receiveRequest(svc, req, caption, null);
    }

    RepeaterTab receiveRequest(HttpService svc, HttpMessage req, String caption, HttpMode mode) {
        if (TabStrip.count(tabs) == 1) {
            for (int i = 0; i < tabs.getTabCount(); i++) {
                if (!(tabs.getComponentAt(i) instanceof RepeaterTab blank) || !blank.unused() || groupOf.get(blank) != null) continue;
                String title = caption != null && !caption.isBlank() ? caption : tabs.getTitleAt(i);
                RepeaterTab tab = new RepeaterTab(svc == null ? new HttpService("127.0.0.1", 80, false) : svc,
                        req == null ? new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: " + svc.host() + "\r\n\r\n")) : req);
                movingTab = true;   // the empty tab is replaced, not closed: it is not offered for reopening
                try {
                    tabs.remove(i);
                    closeIntro();
                    tabs.insertTab(title, null, tab, null, i);
                    TabStrip.closable(tabs, i);
                    tab.setMode(mode);
                    tabs.setSelectedComponent(tab);
                } finally { movingTab = false; }
                return tab;
            }
        }
        RepeaterTab tab = newTab(svc, req, caption);
        tab.setMode(mode);
        return tab;
    }

    /** Settings > Repeater: how a reissued request is prepared and followed. */
    /** A tab as the "+" makes it: no request yet and no target, to be filled in or pasted into. */
    private void newBlankTab() {
        newTab(new HttpService("", 80, false), new HttpMessage(new byte[0]), null);
    }

    private RepeaterTab newTab(HttpService svc, HttpMessage req, String caption) {
        if (svc == null) svc = new HttpService("127.0.0.1", 80, false);
        if (req == null) req = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: " + svc.host() + "\r\n\r\n"));
        RepeaterTab tab = new RepeaterTab(svc, req);
        String title = caption != null && !caption.isBlank() ? caption : String.valueOf(counter.incrementAndGet());
        addTab(title, tab);
        return tab;
    }

    /** Add a request or WebSocket tab to the strip with its close mark, and bring it to the front. */
    private void addTab(String title, Component tab) {
        closeIntro();
        // Keep the "+" tab last.
        tabs.insertTab(title, null, tab, null, beforePlusIndex());
        osertsuite.ui.TabStrip.closable(tabs, tabs.indexOfComponent(tab));
        tabs.setSelectedComponent(tab);
    }

    /**
     * "New WebSocket tab": an empty tab, and the
     * "Select WebSocket" window over it at once. New WebSocket there offers
     * the HTTP tab in front's host first.
     */
    void newWebSocketTab() {
        String seed = seedWebSocketUrl();
        WebSocketTab tab = webSocketTab("");
        tab.suggestedUrl = seed == null ? "" : seed;
        addTab(String.valueOf(counter.incrementAndGet()), tab);
        if (!java.awt.GraphicsEnvironment.isHeadless()) SwingUtilities.invokeLater(tab::selectWebSocket);
    }

    /** A WebSocket tab for a known URL, as a duplicate is. */
    void newWebSocketTab(String url) {
        addTab(String.valueOf(counter.incrementAndGet()), webSocketTab(url));
    }

    /** Every WebSocket tab is made here, so its history rows get Repeater's menu. */
    private WebSocketTab webSocketTab(String url) {
        WebSocketTab tab = new WebSocketTab(ctx, url);
        tab.rowMenu = this::webSocketRowMenu;
        return tab;
    }

    /** The right-click menu on a WebSocket tab's history row, in order. */
    private JPopupMenu webSocketRowMenu(WebSocketTab tab) {
        JPopupMenu m = new JPopupMenu();
        boolean row = tab.hasSelection();
        add(m, "New HTTP tab", Glyphs.plus(15, Theme.ICON), this::newBlankTab);
        add(m, "New WebSocket tab", Glyphs.plus(15, Theme.ICON), this::newWebSocketTab);
        add(m, "New tab group", Glyphs.tabGroup(15, Theme.ICON), () -> newGroupDialog(tab));
        m.addSeparator();
        add(m, "Rename tab", Glyphs.pencil(15, Theme.ICON), () -> renameTab(tabs.indexOfComponent(tab)));
        JMenuItem close = add(m, "Close tab", Glyphs.cross(15, Theme.ICON), () -> closeTabs(t -> t == tab));
        m.addSeparator();
        add(m, "Edit and resend", tab::editAndResend).setEnabled(row);
        m.addSeparator();
        JMenuItem toRepeater = add(m, I18n.t("Send to Repeater"), () -> {
            WebSocketMessage msg = tab.selectedMessage();
            if (msg != null) ctx.sendFrame("repeater", msg, tab.attachedConnection());
        });
        toRepeater.setEnabled(row);
        KeyStroke ks = osertsuite.ui.Hotkeys.keyStroke(osertsuite.ui.Hotkeys.bindingOf(ctx.settings(), "Send to Repeater"));
        if (ks != null) toRepeater.setAccelerator(ks);
        java.util.List<String> sinks = ctx.sinkNames();
        for (String t : new String[]{"comparer", "decoder"}) {
            if (!sinks.contains(t)) continue;
            add(m, I18n.t("Send to {0}", Character.toUpperCase(t.charAt(0)) + t.substring(1)), () -> {
                byte[] p = tab.selectedPayload();
                if (p != null) ctx.sendTo(t, tab.serviceForTools(), new HttpMessage(p), null, null);
            }).setEnabled(row);
        }
        m.addSeparator();
        add(m, "Close all tabs", Glyphs.trash(15, Theme.ICON), this::closeAllTabs);
        JMenuItem others = add(m, "Close other tabs", Glyphs.cross(15, Theme.ICON), () -> closeTabs(t -> t != tab));
        java.util.List<Component> shown = visibleTabs();
        JMenuItem left = add(m, "Close tabs to the left",
                () -> closeTabs(t -> tabs.indexOfComponent(t) < tabs.indexOfComponent(tab)));
        JMenuItem right = add(m, "Close tabs to the right",
                () -> closeTabs(t -> tabs.indexOfComponent(t) > tabs.indexOfComponent(tab)));
        boolean many = osertsuite.ui.TabStrip.count(tabs) > 1;
        close.setEnabled(many);
        others.setEnabled(many);
        left.setEnabled(shown.contains(tab) && shown.indexOf(tab) > 0);
        right.setEnabled(shown.contains(tab) && shown.indexOf(tab) < shown.size() - 1);
        m.addSeparator();
        TabGroup mine = groupOf.get(tab);
        JMenu join = new JMenu(I18n.t("Add tab to group"));
        join.setIcon(Glyphs.tabGroup(15, Theme.ICON));
        join.setFont(Ui.PLAIN);
        JMenuItem fresh = new JMenuItem(I18n.t("New tab group"));
        fresh.setFont(Ui.PLAIN);
        fresh.addActionListener(e -> newGroupDialog(tab));
        join.add(fresh);
        JMenu move = new JMenu(I18n.t("Move tab to group"));
        move.setIcon(Glyphs.tabGroup(15, Theme.ICON));
        move.setFont(Ui.PLAIN);
        for (TabGroup g : tabGroups) {
            JMenuItem to = new JMenuItem(g.name);
            to.setFont(Ui.PLAIN);
            to.addActionListener(e -> joinGroup(g, tab));
            if (mine == null) {
                if (join.getItemCount() == 1) join.addSeparator();
                join.add(to);
            } else if (g != mine) {
                move.add(to);
            }
        }
        join.setEnabled(mine == null);
        move.setEnabled(mine != null && move.getItemCount() > 0);
        m.add(join);
        m.add(move);
        add(m, "Remove tab from group", () -> leaveGroup(tab)).setEnabled(mine != null);
        add(m, "Close other tabs in group", () -> closeTabs(t -> t != tab && groupOf.get(t) == mine)).setEnabled(mine != null && mine.members.size() > 1);
        m.addSeparator();
        add(m, "Reopen closed tab", Glyphs.restore(15, Theme.ICON), this::reopenClosed).setEnabled(!closed.isEmpty());
        m.addSeparator();
        JMenuItem copy = add(m, "Copy", Glyphs.copy(15, Theme.ICON), tab::copySelected);
        copy.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_C, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()));
        copy.setEnabled(row);
        add(m, "Save selected text to file", Glyphs.save(15, Theme.ICON), tab::saveSelected).setEnabled(row);
        add(m, "Delete item", Glyphs.trash(15, Theme.ICON), tab::deleteSelected).setEnabled(row);
        m.addSeparator();
        add(m, "Clear history", tab::clearHistory);
        m.addSeparator();
        add(m, "Repeater documentation", () -> osertsuite.ui.AboutDialog.open(osertsuite.ui.Unbuilt.DOCS_URL));
        return m;
    }

    /**
     * A frame sent from the proxy history opens a WebSocket tab for the live
     * connection it rode, attaches to that relay, and loads the frame into the
     * editor for the operator to edit and send again. A frame whose relay has
     * gone away still opens the tab, so the operator can look at it and send it.
     */
    private void sendFrameToTab(WebSocketMessage frame, WebSocketConnection conn) {
        if (frame == null) return;
        WebSocketTab tab = webSocketTab(conn != null ? conn.webSocketUrl() : frameUrl(frame));
        addTab(String.valueOf(counter.incrementAndGet()), tab);
        if (conn != null) tab.attachLive(conn);
        tab.loadFrame(frame);
    }

    /** The ws:// or wss:// URL to open a tab for when no live connection is at hand. */
    private String frameUrl(WebSocketMessage frame) {
        String url = frame.url();
        if (url.startsWith("https://")) return "wss://" + url.substring(8);
        if (url.startsWith("http://")) return "ws://" + url.substring(7);
        String host = frame.host == null ? "" : frame.host;
        return "ws://" + (host.isBlank() ? "" : host);
    }

    private String seedWebSocketUrl() {
        Component front = tabs.getSelectedComponent();
        if (front instanceof WebSocketTab ws) return ws.url();
        if (front instanceof RepeaterTab t) {
            String host = t.hostField.getText().trim();
            if (!host.isEmpty()) {
                String port = t.portField.getText().trim();
                boolean secure = t.sslBox.isSelected();
                boolean defaultPort = (secure && "443".equals(port)) || (!secure && "80".equals(port));
                return (secure ? "wss://" : "ws://") + host + (defaultPort ? "" : ":" + port) + "/";
            }
        }
        return "ws://";
    }

    /** The numbers tabs are known by outside Repeater; one is given to a tab the first time it is asked for. */
    private final java.util.Map<Component, Integer> tabIds = new java.util.WeakHashMap<>();
    private int lastTabId;

    private int idOf(Component tab) { return tabIds.computeIfAbsent(tab, t -> ++lastTabId); }

    /** Repeater's tabs for the rest of the suite: what an agent's calls work on. */
    private final class Control implements RepeaterControl {
        private Component find(int id) {
            for (Object[] row : logicalTabs()) if (idOf((Component) row[0]) == id) return (Component) row[0];
            return null;
        }

        private RepeaterTab request(int id) { return find(id) instanceof RepeaterTab t ? t : null; }

        @Override public java.util.List<TabInfo> tabs() {
            java.util.List<TabInfo> out = new java.util.ArrayList<>();
            for (Object[] row : logicalTabs()) {
                Component c = (Component) row[0];
                String title = (String) row[1], group = row[2] == null ? null : ((TabGroup) row[2]).name;
                boolean front = tabs.getSelectedComponent() == c;
                if (c instanceof RepeaterTab t) {
                    out.add(new TabInfo(idOf(c), title, group, false, front, t.service(), (HttpMode) t.modeCombo.getSelectedItem(),
                            t.reqEditor.message().copy(), t.respEditor.message(), t.statusText(), t.sending(), t.history.size()));
                } else if (c instanceof WebSocketTab w) {
                    out.add(new TabInfo(idOf(c), title, group, true, front, null, null, null, null, w.url(), false, 0));
                }
            }
            return out;
        }

        @Override public int open(HttpService service, HttpMessage request, String title, HttpMode mode) {
            return idOf(receiveRequest(service, request, title, mode));
        }

        @Override public boolean edit(int id, HttpService service, String request, HttpMode mode, String title) {
            RepeaterTab t = request(id);
            if (t == null || t.sending()) return false;
            if (service != null) t.useTarget(service);
            if (request != null) t.reqEditor.replaceMessageText(request);
            t.setMode(mode);
            if (title != null && !title.isBlank()) {
                TabGroup g = groupOf.get(t);
                if (g != null && g.collapsed) setGroupCollapsed(g, false);   // a folded-away tab has no header to rename
                TabStrip.rename(tabs, tabs.indexOfComponent(t), title);
            }
            return true;
        }

        @Override public boolean select(int id) {
            Component c = find(id);
            if (c == null) return false;
            TabGroup g = groupOf.get(c);
            if (g != null && g.collapsed) setGroupCollapsed(g, false);
            closeIntro();
            tabs.setSelectedComponent(c);
            return true;
        }

        @Override public boolean close(int id) {
            Component c = find(id);
            if (c == null || TabStrip.count(tabs) < 2 || !select(id)) return false;
            tabs.remove(c);
            return true;
        }

        @Override public java.util.concurrent.CompletableFuture<Sent> send(int id) {
            RepeaterTab t = request(id);
            return t == null || t.sending() ? null : t.sendAndTell();
        }

        @Override public boolean cancel(int id) {
            RepeaterTab t = request(id);
            if (t == null || !t.sending()) return false;
            t.cancel.doClick(0);
            return true;
        }
    }

    class RepeaterTab extends JPanel {
        private final MessageEditor reqEditor;
        private final MessageEditor respEditor;
        private final JTextField hostField;
        private final JTextField portField;
        private final JCheckBox sslBox;
        private final JComboBox<HttpMode> modeCombo = Ui.combo(HttpMode.values());
        private final JLabel status = Ui.label(I18n.t("ready"));
        private final JLabel lengthLabel = Ui.label("");
        private final JButton go = Ui.primaryButton(I18n.t("Send"), I18n.t("Send the request"));
        /** Joined to Send in a grouped tab: what Send does there. */
        private final JButton sendArrow = Ui.primaryButton("", I18n.t("Group send options"));
        private final JButton cancel = Ui.button(I18n.t("Cancel"));
        private final osertsuite.ui.SplitButton prev = new osertsuite.ui.SplitButton(false, "Previous request and response in this tab");
        private final osertsuite.ui.SplitButton next = new osertsuite.ui.SplitButton(true, "Next request and response in this tab");
        private final JLabel histLabel = Ui.label("");
        private JLabel targetLabel;
        private final JLabel versionChip = new JLabel("HTTP/1");
        /** The hairline before the protocol and the gaps round it; all hidden until the tab has a target. */
        private final JComponent versionBar = new JComponent() {
            @Override public Dimension getPreferredSize() { return new Dimension(1, Ui.tall(23)); }
            @Override protected void paintComponent(Graphics g) { g.setColor(Theme.BORDER); g.fillRect(0, 0, 1, getHeight()); }
        };
        private final Component versionGap = Box.createHorizontalStrut(11), versionGap2 = Box.createHorizontalStrut(10),
                tailGap = Box.createHorizontalStrut(1);
        private boolean overrideSni;
        private volatile Thread worker;
        /** Ends the send now out, if any; set and cleared on the event thread. */
        private HttpClient.Cancel sendCancel;

        /** Show the protocol the tab is set to send with; a response over HTTP/2 corrects it. */
        private void refreshVersion() {
            Object m = modeCombo.getSelectedItem();
            versionChip.setText(m == HttpMode.HTTP_2 || m == HttpMode.HTTP_2_IGNORE_ALPN ? "HTTP/2" : "HTTP/1");
        }

        /** The version was chosen, by a person or with the request, so what the server speaks does not change it. */
        private boolean modeChosen;

        private void setMode(HttpMode mode) {
            if (mode == null) return;
            modeChosen = true;
            modeCombo.setSelectedItem(mode);
        }

        TabSettings settings() { return new TabSettings(modeChosen ? (HttpMode) modeCombo.getSelectedItem() : null, java.util.Map.copyOf(overrides)); }

        void use(TabSettings s) {
            setMode(s.mode());
            overrides.clear();
            overrides.putAll(s.overrides());
        }

        /** Take the target of a URL pasted as a request. */
        private void useTarget(HttpService target) {
            hostField.setText(target.host());
            portField.setText(String.valueOf(target.port()));
            sslBox.setSelected(target.secure());
            refreshTarget();
        }

        /** Every request this tab has sent and the response to each, in order, to one file. */
        private void saveEntireHistory() {
            if (history.isEmpty()) {
                JOptionPane.showMessageDialog(this, I18n.t("This tab has not sent anything yet."), I18n.t("Save entire history"), JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            JFileChooser fc = new osertsuite.ui.FileChooser();
            fc.setDialogTitle("Save entire history");
            if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
            try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(fc.getSelectedFile().toPath())) {
                writeHistory(history.stream().map(h -> new byte[][]{h.request(), h.response() == null ? null : h.response().raw()}).toList(), out);
            } catch (java.io.IOException ex) {
                JOptionPane.showMessageDialog(this, I18n.t("Could not write the file: {0}", ex.getMessage()), I18n.t("Save entire history"), JOptionPane.ERROR_MESSAGE);
            }
        }

        private void refreshTarget() {
            String host = hostField.getText().trim();
            String port = portField.getText().trim();
            boolean tls = sslBox.isSelected();
            boolean defPort = (tls && "443".equals(port)) || (!tls && "80".equals(port));
            boolean known = !host.isEmpty();
            targetLabel.setText(known ? I18n.t("Target: {0}", (tls ? "https://" : "http://") + host + (defPort ? "" : ":" + port))
                    : I18n.t("Target: Not specified"));
            versionChip.setVisible(known);
            versionBar.setVisible(known);
            versionGap.setVisible(known);
            versionGap2.setVisible(known);
            tailGap.setVisible(!known);
        }

        /** "Configure target details": host, SNI override, port, HTTPS. */
        private void configureTarget() {
            // With no target yet, offer the request's own Host header.
            String known = hostField.getText().trim();
            if (known.isEmpty()) {
                String h = new HttpMessage(reqEditor.bytes()).header("Host");
                if (h != null) known = h.trim().replaceFirst(":\\d+$", "");
            }
            osertsuite.ui.TargetDetails.Choice c = osertsuite.ui.TargetDetails.ask(this, known, portField.getText(), sslBox.isSelected(),
                    overrideSni, null);
            if (c == null) return;
            hostField.setText(c.host());
            portField.setText(c.port());
            sslBox.setSelected(c.https());
            overrideSni = c.sni();
            refreshTarget();
        }

        /** This tab's value of a Repeater setting: its own override, else the project's, else the default. */
        private String setting(String key) {
            String mine = overrides.get(key);
            return mine != null ? mine : ctx.settings().get(key, RepeaterSettingsPanel.defaultOf(key));
        }
        private boolean on(String key) { return "true".equals(setting(key)); }

        private JCheckBoxMenuItem toggle(String text, String key) {
            JCheckBoxMenuItem it = new JCheckBoxMenuItem(text, on(key));
            it.addActionListener(e -> overrides.put(key, String.valueOf(it.isSelected())));
            return it;
        }

        /** The per-tab settings menu: the project defaults can be overridden here for this tab only. */
        private JPopupMenu tabSettingsMenu() {
            JPopupMenu m = new JPopupMenu();
            JPanel head = new JPanel(new BorderLayout(10, 0));
            head.setOpaque(false);
            head.setBorder(Ui.pad(4, 10, 4, 10));
            head.add(Ui.bold(I18n.t("Repeater settings for this tab")), BorderLayout.WEST);
            JButton restore = Ui.button(I18n.t("Restore global defaults"));
            restore.addActionListener(e -> { overrides.clear(); m.setVisible(false); });
            head.add(restore, BorderLayout.EAST);
            m.add(head);
            m.addSeparator();
            JMenu follow = new JMenu(I18n.t("Follow redirections"));
            ButtonGroup fg = new ButtonGroup();
            for (int i = 0; i < RepeaterSettingsPanel.FOLLOW_VALUES.length; i++) {
                String value = RepeaterSettingsPanel.FOLLOW_VALUES[i];
                JRadioButtonMenuItem r = new JRadioButtonMenuItem(osertsuite.i18n.I18n.t(RepeaterSettingsPanel.FOLLOW_LABELS[i]),
                        value.equals(setting(RepeaterSettingsPanel.FOLLOW)));
                r.addActionListener(e -> overrides.put(RepeaterSettingsPanel.FOLLOW, value));
                fg.add(r); follow.add(r);
            }
            JMenu timeout = new JMenu(I18n.t("Streaming response timeout"));
            ButtonGroup tg = new ButtonGroup();
            String current = setting(RepeaterSettingsPanel.STREAM_TIMEOUT);
            String[] names = { "30 seconds", "1 minute", "5 minutes", "10 minutes", "Never" };
            String[] seconds = { "30", "60", "300", "600", "0" };
            boolean listed = false;
            for (int i = 0; i < names.length; i++) {
                String value = seconds[i];
                JRadioButtonMenuItem r = new JRadioButtonMenuItem(I18n.t(names[i]), value.equals(current));
                listed |= value.equals(current);
                r.addActionListener(e -> overrides.put(RepeaterSettingsPanel.STREAM_TIMEOUT, value));
                tg.add(r); timeout.add(r);
            }
            JRadioButtonMenuItem custom = new JRadioButtonMenuItem(listed ? "Custom..." : "Custom (" + current + " seconds)...", !listed);
            custom.addActionListener(e -> {
                String typed = JOptionPane.showInputDialog(ctx.frame(), I18n.t("Streaming response timeout in seconds (0 for never)"), current);
                if (typed == null) return;
                try { overrides.put(RepeaterSettingsPanel.STREAM_TIMEOUT, String.valueOf(Math.max(0, Integer.parseInt(typed.trim())))); }
                catch (NumberFormatException ex) { status.setText("Invalid number of seconds: " + typed.trim()); }
            });
            tg.add(custom); timeout.add(custom);
            JMenu version = new JMenu(I18n.t("HTTP version"));
            ButtonGroup vg = new ButtonGroup();
            for (HttpMode mode : HttpMode.values()) {
                JRadioButtonMenuItem r = new JRadioButtonMenuItem(I18n.t(Ui.sentence(String.valueOf(mode))), mode == modeCombo.getSelectedItem());
                r.addActionListener(e -> setMode(mode));
                vg.add(r); version.add(r);
            }
            for (JMenuItem it : new JMenuItem[] {
                    toggle(I18n.t("Update Content-Length"), RepeaterSettingsPanel.UPDATE_LENGTH),
                    toggle(I18n.t("Unpack compressed responses"), RepeaterSettingsPanel.UNPACK),
                    follow,
                    toggle(I18n.t("Process cookies in redirections"), RepeaterSettingsPanel.REDIRECT_COOKIES),
                    toggle(I18n.t("Enforce protocol choice on cross-domain redirections"), RepeaterSettingsPanel.REDIRECT_PROTOCOL),
                    toggle(I18n.t("Normalize HTTP/1 line endings"), RepeaterSettingsPanel.NORMALISE),
                    toggle(I18n.t("Enable HTTP/1 connection reuse"), RepeaterSettingsPanel.H1_REUSE),
                    toggle(I18n.t("Enable HTTP/2 connection reuse"), RepeaterSettingsPanel.H2_REUSE),
                    toggle(I18n.t("Strip Connection header over HTTP/2"), RepeaterSettingsPanel.STRIP_CONNECTION),
                    toggle(I18n.t("Allow HTTP/2 ALPN override"), RepeaterSettingsPanel.ALPN_OVERRIDE),
                    timeout, version }) { it.setFont(Ui.PLAIN); m.add(it); }
            return m;
        }

        /** A dropdown of this tab's history around the current position. */
        private void historyMenu(Component anchor, int dir) {
            JPopupMenu m = new JPopupMenu();
            int from = dir < 0 ? historyPos - 1 : historyPos + 1;
            for (int i = from; i >= 0 && i < history.size(); i += dir) {
                final int idx = i;
                Snapshot sn = history.get(i);
                String first = new String(sn.request(), java.nio.charset.StandardCharsets.ISO_8859_1).split("\\r?\\n", 2)[0];
                JMenuItem mi = new JMenuItem((i + 1) + ". " + Ui.truncate(first, 60));
                mi.setFont(Ui.PLAIN);
                mi.addActionListener(e -> navigate(idx - historyPos));
                m.add(mi);
            }
            if (m.getComponentCount() == 0) { JMenuItem none = new JMenuItem("No " + (dir < 0 ? "earlier" : "later") + " requests"); none.setEnabled(false); m.add(none); }
            m.show(anchor, 0, anchor.getHeight());
        }

        /** Repeater settings this tab has changed for itself, by key. */
        private final java.util.Map<String, String> overrides = new java.util.concurrent.ConcurrentHashMap<>();

        // Per-tab history of sends, with a browser-style position for back/forward.
        private record Snapshot(HttpService svc, byte[] request, HttpMessage response, String status, String size) {}
        private final java.util.List<Snapshot> history = new java.util.ArrayList<>();
        private int historyPos = -1;
        private final ResponseDiff diff = new ResponseDiff();

        RepeaterTab(HttpService svc, HttpMessage req) {
            super(new BorderLayout());
            reqEditor = new MessageEditor(ctx, MessageEditor.REQUEST, true);
            respEditor = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
            // The parts of the editor menu that are Repeater's own.
            for (MessageEditor ed : new MessageEditor[]{reqEditor, respEditor}) {
                ed.setToolDocs("Repeater");
                ed.setHistorySaver(this::saveEntireHistory);
            }
            reqEditor.setTargetSetter(this::useTarget);
            respEditor.setExtraView("Diff", diff, diff::refresh);
            reqEditor.setMessage(svc, req);
            // The hotkey dispatcher carries an action out by finding a menu item of
            // its name on the way up from the component with the focus. Repeater
            // sends from a button, so the tab holds a menu of that one item, which
            // is never shown: "Send Repeater request" (Ctrl+Space by default; Cmd+Enter on a Mac) then
            // works anywhere in the tab, and the editors' own menus stay as they are.
            java.util.function.Supplier<JPopupMenu> forHotkeys = () -> {
                JPopupMenu menu = new JPopupMenu();
                JMenuItem send = new JMenuItem(I18n.t("Send Repeater request"));
                send.addActionListener(e -> send());
                menu.add(send);
                return menu;
            };
            putClientProperty(Hotkeys.MENU, forHotkeys);
            // "Default to HTTP/2 if the server supports it": asked off the event thread, and
            // only applied while the tab is still on the protocol it opened with.
            if (svc != null && svc.secure() && ctx.settings().getBool(NetworkConfig.HTTP2_DEFAULT, true)) {
                Thread ask = new Thread(() -> {
                    HttpMode mode = NetworkConfig.defaultMode(svc);
                    if (mode != HttpMode.HTTP_1) SwingUtilities.invokeLater(() -> {
                        if (!modeChosen && history.isEmpty()) modeCombo.setSelectedItem(mode);
                    });
                }, "repeater-http2-default");
                ask.setDaemon(true);
                ask.start();
            }

            // Layout: Send, gear, Cancel, back / forward with
            // history menus and the AI-free toolbar on the left; the target with
            // its edit pencil, the HTTP version chip and help on the right.
            cancel.setEnabled(false);
            hostField = Ui.field(svc.host());
            portField = Ui.shortField(String.valueOf(svc.port()));
            sslBox = Ui.check("SSL", svc.secure());
            prev.setEnabled(false);
            next.setEnabled(false);
            prev.onAction(() -> navigate(-1));
            next.onAction(() -> navigate(1));
            prev.onMenu(() -> historyMenu(prev, -1));
            next.onMenu(() -> historyMenu(next, 1));
            // The gear sits in its own grey 23px square.
            JButton gear = new JButton(osertsuite.ui.Glyphs.gear(17, Theme.TEXT));
            gear.setToolTipText(I18n.t("Repeater settings for this tab"));
            gear.setFocusable(false);
            gear.setMargin(new Insets(0, 0, 0, 0));
            gear.setBorder(Ui.pad(0, 0, 0, 0));
            gear.setPreferredSize(new Dimension(Ui.tall(23), Ui.tall(23)));
            gear.addActionListener(e -> tabSettingsMenu().show(gear, 0, gear.getHeight()));
            modeCombo.setToolTipText(I18n.t("HTTP/1 is raw and byte-exact; HTTP/2 and auto use the JDK transport"));
            go.setBorder(Ui.pad(0, 0, 0, 0));
            cancel.setBorder(Ui.pad(0, 0, 0, 0));
            go.setPreferredSize(new Dimension(Ui.column(61, go.getFont(), "Send"), Ui.tall(23)));
            sendArrow.setIcon(new SendArrowMark());
            sendArrow.setFocusable(false);
            sendArrow.setBorder(Ui.pad(0, 0, 0, 0));
            sendArrow.setPreferredSize(new Dimension(Ui.roomy(29), Ui.tall(23)));
            sendArrow.putClientProperty(osertsuite.ui.theme.FlatButtonUI.JOINED, "left");
            sendArrow.addActionListener(e -> sendMenu().show(go, 0, go.getHeight()));
            sendArrow.setVisible(false);
            cancel.setPreferredSize(new Dimension(Ui.column(79, cancel.getFont(), "Cancel"), Ui.tall(23)));

            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            left.setOpaque(false);
            left.add(go);
            left.add(sendArrow);
            left.add(Box.createHorizontalStrut(5));
            left.add(gear);
            left.add(Box.createHorizontalStrut(5));
            left.add(cancel);
            left.add(Box.createHorizontalStrut(5));
            left.add(prev);
            left.add(Box.createHorizontalStrut(5));
            left.add(next);
            left.add(Box.createHorizontalStrut(10));
            // Where in the history the tab stands is told by the arrows' own lists, not by a count beside them.

            targetLabel = Ui.bold("");
            refreshTarget();
            JButton help = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(), I18n.t("About Repeater"), () -> JOptionPane.showMessageDialog(this,
                    I18n.t("Edit the request in the left pane and click Send. The response is shown in the right pane.\n"
                  + "Use the arrows to navigate this tab's history and the pencil to edit the target."), I18n.t("Repeater"), JOptionPane.INFORMATION_MESSAGE));
            // The thin pencil and help ring, the same as on a WebSocket tab.
            JButton pencil = osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.headerPencil(Theme.TEXT), I18n.t("Configure target details"), this::configureTarget);
            pencil.setBorder(null);
            help.setIcon(osertsuite.ui.Glyphs.headerHelp(Theme.TEXT));
            help.setBorder(null);
            // The protocol the tab sends with, parted from the target by a hairline;
            // clicking it chooses another.
            versionChip.setFont(Ui.PLAIN);
            versionChip.setForeground(Theme.TEXT);
            versionChip.setToolTipText(I18n.t("HTTP version used by this tab; click to change"));
            versionChip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            versionChip.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(java.awt.event.MouseEvent e) {
                    JPopupMenu m = new JPopupMenu();
                    for (HttpMode mode : HttpMode.values()) {
                        JRadioButtonMenuItem r = new JRadioButtonMenuItem(String.valueOf(mode), mode == modeCombo.getSelectedItem());
                        r.setFont(Ui.PLAIN);
                        r.addActionListener(a -> setMode(mode));
                        m.add(r);
                    }
                    m.show(versionChip, 0, versionChip.getHeight());
                }
            });
            modeCombo.addActionListener(e -> refreshVersion());
            refreshVersion();
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            right.setOpaque(false);
            right.add(targetLabel);
            right.add(Box.createHorizontalStrut(10));
            right.add(pencil);
            right.add(versionGap);
            right.add(versionBar);
            right.add(versionGap2);
            right.add(versionChip);
            right.add(Box.createHorizontalStrut(10));
            right.add(tailGap);
            right.add(help);
            // Keeps the row 23px tall when the protocol and its hairline are hidden.
            right.add(Box.createRigidArea(new Dimension(0, Ui.tall(23))));

            // 42px of page colour over a hairline, the buttons 10px down.
            JPanel north = new JPanel(new BorderLayout());
            north.setBackground(Theme.BG);
            north.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER), Ui.pad(10, 10, 9, 10)));
            north.add(left, BorderLayout.WEST);
            north.add(right, BorderLayout.EAST);
            add(north, BorderLayout.NORTH);

            // Request and response side by side, with the layout switch on the
            // response's heading and the side dock beside both.
            osertsuite.ui.MessagePair pair = new osertsuite.ui.MessagePair(reqEditor, respEditor);
            pair.setBlank(false);
            // Until a response arrives its pane is only a heading; an empty
            // request opens on the raw text, ready to type or paste into.
            respEditor.setHideWhenEmpty(true);
            if (req.raw().length == 0) reqEditor.selectView("Raw");
            respEditor.setCustomActionsVisible(true);
            respEditor.setReflectionsOffered(true);
            // Text selected in the request is looked for in the response as well, each time the selection changes.
            respEditor.setReflectionSelection(reqEditor::selectedText);
            String[] lastSelected = { null };
            reqEditor.addSelectionListener(() -> {
                String now = reqEditor.selectedText();
                if (java.util.Objects.equals(now, lastSelected[0])) return;
                lastSelected[0] = now;
                respEditor.refreshReflections();
            });
            add(pair, BorderLayout.CENTER);

            JPanel south = new JPanel(new BorderLayout());
            // A 26px line under a hairline, across the whole tab.
            south.setBackground(Theme.BG);
            south.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER), Ui.pad(0, 5, 0, 5)));
            south.setPreferredSize(new Dimension(10, 27));
            status.setText(I18n.t("Ready"));
            south.add(status, BorderLayout.CENTER);
            south.add(lengthLabel, BorderLayout.EAST);
            add(south, BorderLayout.SOUTH);

            go.addActionListener(e -> send());
            cancel.addActionListener(e -> {
                if (worker != null) worker.interrupt();
                HttpClient.Cancel c = sendCancel;
                if (c != null) {
                    // Closing the socket frees the blocked read; the tab need not wait for it.
                    sendCancel = null;
                    c.cancel();
                    showFailure(I18n.t("Cancelled"));
                }
                if (groupSend != null) groupSend.cancel();
            });
        }

        private JLabel bold(String s) {
            JLabel l = Ui.bold(s);
            l.setBorder(Ui.pad(3, 2, 3, 2));
            return l;
        }

        /** The target as the tab currently has it; a bad port falls back to the scheme's default. */
        HttpService service() {
            int port;
            try { port = Integer.parseInt(portField.getText().trim()); }
            catch (NumberFormatException e) { port = sslBox.isSelected() ? 443 : 80; }
            return new HttpService(hostField.getText().trim(), port, sslBox.isSelected());
        }

        /** What one send needs, read from the tab as it stands. */
        record Prepared(HttpService svc, HttpMessage req, HttpClient.Options opt) { }

        /** Whether this tab's send is still out: Send is off until an answer, Cancel or the group puts it back. */
        boolean sending() { return !go.isEnabled(); }

        /** Send, or in a group set to send as a group, the group's send. */
        private void send() {
            TabGroup g = groupOfTab(this);
            if (g != null && g.mode != SendMode.CURRENT) { sendGroup(g); return; }
            sendNow(null, true);
        }

        /**
         * Send this tab's request. {@code keepAlive} overrides whether the connection is kept for the next
         * request (null keeps the setting); {@code askForTarget} asks for a target when there is none.
         */
        void sendNow(Boolean keepAlive, boolean askForTarget) {
            if (sending()) return;   // one send per tab: a second Send waits for the answer rather than racing it
            Prepared p = prepare(askForTarget);
            if (p == null) return;
            if (keepAlive != null) p.opt().keepAlive = keepAlive;
            markSending();
            HttpClient.Cancel mine = new HttpClient.Cancel();
            p.opt().cancel = mine;
            sendCancel = mine;
            worker = new Thread(() -> {
                try {
                    long t0 = System.currentTimeMillis();
                    HttpClient.Result r = new HttpClient().send(p.svc(), p.req(), p.opt());
                    long ms = System.currentTimeMillis() - t0;
                    SwingUtilities.invokeLater(() -> {
                        if (mine.cancelled()) return;   // Cancel already put the tab back
                        sendCancel = null;
                        show(p, r, ms);
                    });
                } catch (Exception e) {
                    if (mine.cancelled()) return;
                    // Without this the Go button stays disabled and the tab
                    // reads "waiting" forever; nothing else would report it.
                    Debug.error("repeater request failed", e);
                    SwingUtilities.invokeLater(() -> { sendCancel = null; showFailure(e.getMessage()); });
                }
            }, "repeater-send");
            worker.setDaemon(true);
            worker.start();
        }

        /** True while a send asked for through {@link RepeaterControl} is being prepared: the person's stored logins are not offered. */
        private boolean byAgent;

        /** Told when the send now out has ended, however it ended; set and cleared on the event thread. */
        private java.util.concurrent.CompletableFuture<RepeaterControl.Sent> told;

        /** Send this tab's request as its Send does, and tell what became of it. A tab that cannot be sent says why at once. */
        java.util.concurrent.CompletableFuture<RepeaterControl.Sent> sendAndTell() {
            java.util.concurrent.CompletableFuture<RepeaterControl.Sent> answer = new java.util.concurrent.CompletableFuture<>();
            told = answer;
            byAgent = true;
            try { sendNow(null, false); } finally { byAgent = false; }
            if (!sending()) tell(false, 0, null, 0);
            return answer;
        }

        private void tell(boolean answered, int historyId, HttpMessage response, long ms) {
            java.util.concurrent.CompletableFuture<RepeaterControl.Sent> waiting = told;
            told = null;
            if (waiting != null) waiting.complete(new RepeaterControl.Sent(answered, historyId, status.getText(), response, ms));
        }

        /** Never used: no target, nothing typed and nothing sent, as the tab Repeater starts with. */
        boolean unused() {
            return hostField.getText().trim().isEmpty() && reqEditor.bytes().length == 0 && history.isEmpty();
        }

        /** The arrow shows on a grouped tab only, joined to Send. */
        void refreshSendArrow() {
            boolean grouped = groupOfTab(this) != null;
            if (sendArrow.isVisible() == grouped) return;
            sendArrow.setVisible(grouped);
            go.putClientProperty(osertsuite.ui.theme.FlatButtonUI.JOINED, grouped ? "right" : null);
            go.repaint();
            revalidate();
        }

        /** The Send arrow's menu: a heading row, then the four ways to send, the chosen one ticked. */
        JPopupMenu sendMenu() {
            TabGroup g = groupOfTab(this);
            JPopupMenu m = new JPopupMenu();
            JMenuItem options = new JMenuItem(I18n.t("Group send options"), osertsuite.ui.Glyphs.help(16, Theme.TEXT));
            options.setFont(Ui.PLAIN);
            options.addActionListener(e -> JOptionPane.showMessageDialog(ctx == null ? null : ctx.frame(),
                    I18n.t("<html><body style='width:380px'>A grouped tab's Send can send the whole group.<br><br>"
                    + "<b>In sequence (single connection)</b>: one request after another over one connection.<br>"
                    + "<b>In sequence (separate connections)</b>: one after another, each on a new connection.<br>"
                    + "<b>In parallel</b>: every request arrives at the same moment, to test race conditions. "
                    + "Over HTTP/1 the last byte of each is held back; over HTTP/2 all final frames are released in one write.</body></html>"),
                    I18n.t("Group send options"), JOptionPane.INFORMATION_MESSAGE));
            m.add(options);
            m.addSeparator();
            ButtonGroup choice = new ButtonGroup();
            for (SendMode mode : SendMode.values()) {
                String title = mode == SendMode.PARALLEL ? parallelTitle((HttpMode) modeCombo.getSelectedItem()) : mode.title;
                JRadioButtonMenuItem item = new JRadioButtonMenuItem(title, g != null && g.mode == mode);
                item.setFont(Ui.PLAIN);
                if (mode == SendMode.CURRENT) {
                    KeyStroke ks = osertsuite.ui.Hotkeys.keyStroke(osertsuite.ui.Hotkeys.bindingOf(ctx.settings(), "Send Repeater request"));
                    if (ks != null) item.setAccelerator(ks);
                }
                item.addActionListener(e -> { if (g != null) g.mode = mode; });
                choice.add(item);
                m.add(item);
            }
            return m;
        }

        /**
         * Read the tab on the event thread: where it goes, what is sent and how, as the settings stand now.
         * Null, with the reason in the status, when it cannot be sent. With {@code askForTarget} a tab with
         * no target asks for one; without it the tab says it has none.
         */
        Prepared prepare(boolean askForTarget) {
            if (hostField.getText().trim().isEmpty()) {
                if (!askForTarget) { status.setText(I18n.t("No target")); return null; }
                configureTarget();
                if (hostField.getText().trim().isEmpty()) return null;
            }
            HttpService svc;
            try {
                svc = new HttpService(hostField.getText().trim(),
                        Integer.parseInt(portField.getText().trim()), sslBox.isSelected());
            } catch (NumberFormatException ex) {
                status.setText(I18n.t("Invalid port number"));
                return null;
            }
            HttpMode chosen = (HttpMode) modeCombo.getSelectedItem();
            byte[] typed = reqEditor.bytes();
            if (chosen == HttpMode.HTTP_1 && on(RepeaterSettingsPanel.NORMALISE)) typed = HttpClient.normaliseLineEndings(typed);
            HttpMessage req = new HttpMessage(typed);
            boolean updateLength = on(RepeaterSettingsPanel.UPDATE_LENGTH);
            if (updateLength && req.body().length > 0) req.updateContentLength();
            // The settings are read here, on the event thread, as they stand when Send is pressed.
            String follow = setting(RepeaterSettingsPanel.FOLLOW);
            HttpClient.Options opt = new HttpClient.Options();
            opt.updateContentLength = updateLength;
            opt.unpackGzip = on(RepeaterSettingsPanel.UNPACK);
            opt.followRedirects = !"never".equals(follow);
            if ("onsite".equals(follow)) {
                opt.redirectFilter = (from, to) -> from.host().equalsIgnoreCase(to.host()) && from.port() == to.port();
            } else if ("inscope".equals(follow)) {
                opt.redirectFilter = (from, to) -> ctx.scope().isInScope(to, "/");
            }
            opt.cookiesInRedirects = on(RepeaterSettingsPanel.REDIRECT_COOKIES);
            opt.modeAcrossHosts = on(RepeaterSettingsPanel.REDIRECT_PROTOCOL);
            opt.keepAlive = on(RepeaterSettingsPanel.H1_REUSE);
            opt.h2Reuse = on(RepeaterSettingsPanel.H2_REUSE);
            opt.h2StripConnection = on(RepeaterSettingsPanel.STRIP_CONNECTION);
            int seconds;
            try { seconds = Integer.parseInt(setting(RepeaterSettingsPanel.STREAM_TIMEOUT).trim()); }
            catch (NumberFormatException ex) { seconds = 600; }
            opt.streamTimeoutMs = (int) Math.min(Integer.MAX_VALUE, Math.max(0, seconds) * 1000L);
            opt.session = ctx.sessions();
            opt.sessionTool = "repeater";
            // The person's stored platform logins are theirs, not an agent's to spend (as for an agent's direct send).
            if (byAgent) opt.platformAuth = false;
            opt.mode = chosen == HttpMode.HTTP_2 && on(RepeaterSettingsPanel.ALPN_OVERRIDE) ? HttpMode.HTTP_2_IGNORE_ALPN : chosen;

            return new Prepared(svc, req, opt);
        }

        /** The tab while its request is out. */
        void markSending() {
            status.setText(I18n.t("Waiting"));
            lengthLabel.setText("");
            go.setEnabled(false);
            cancel.setEnabled(true);
        }

        /** Put a finished send in the tab: the response, the status line, the history, the Logger and the site map. */
        void show(Prepared p, HttpClient.Result r, long ms) {
            go.setEnabled(true);
            cancel.setEnabled(false);
            if (!r.ok()) {
                status.setText(r.error);
                tell(false, 0, null, ms);
                return;
            }
            HttpService svc = p.svc();
            HttpMessage req = p.req();
            respEditor.setMessage(svc, r.response, req);
            versionChip.setText(r.response.startLine().startsWith("HTTP/2") ? "HTTP/2" : "HTTP/1");
            int redirs = r.redirectsFollowed;
            String statusText = "Done" + (redirs > 0 ? " (followed " + redirs + " redirect"
                    + (redirs == 1 ? "" : "s") + ")" : "");
            if (!r.note.isEmpty()) statusText += ". " + r.note;
            String size = String.format("%,d bytes | %,d millis", r.response.length(), ms);
            status.setText(statusText);
            lengthLabel.setText(size);
            pushHistory(new Snapshot(svc, req.raw().clone(), r.response, statusText, size));

            LogEntry entry = new LogEntry("repeater", svc, req);
            entry.setResponse(r.response);
            entry.setRemoteIp(r.remoteIp);
            entry.setDurationMillis(ms);
            ctx.store().add(entry);
            ctx.siteMapChanged(entry);
            tell(true, entry.number(), r.response, ms);
        }

        void showFailure(String message) {
            go.setEnabled(true);
            cancel.setEnabled(false);
            status.setText("Failed: " + message);
            tell(false, 0, null, 0);
        }

        /** The status line, for tests and for the results window. */
        String statusText() { return status.getText(); }

        /** A group send is over: a tab that never got an answer is no longer waiting. */
        void stopWaiting() {
            if (go.isEnabled()) return;
            go.setEnabled(true);
            cancel.setEnabled(false);
            status.setText(I18n.t("Not sent"));
            tell(false, 0, null, 0);
        }

        /** Append a send to this tab's history, truncating any forward entries. */
        private void pushHistory(Snapshot s) {
            while (history.size() > historyPos + 1) history.remove(history.size() - 1);
            history.add(s);
            historyPos = history.size() - 1;
            updateNav();
            showDiff();
        }

        private void navigate(int delta) {
            int target = historyPos + delta;
            if (target < 0 || target >= history.size()) return;
            historyPos = target;
            Snapshot s = history.get(historyPos);
            hostField.setText(s.svc().host());
            portField.setText(String.valueOf(s.svc().port()));
            sslBox.setSelected(s.svc().secure());
            refreshTarget();
            reqEditor.setMessage(s.svc(), new HttpMessage(s.request().clone()));
            if (s.response() != null) {
                respEditor.setMessage(s.svc(), s.response(), new HttpMessage(s.request().clone()));
                lengthLabel.setText(s.size());
            } else {
                respEditor.setMessage(s.svc(), new HttpMessage(new byte[0]));
            }
            status.setText(s.status());
            updateNav();
            showDiff();
        }

        /** Hand the Diff view the tab's responses and the one on show. */
        private void showDiff() {
            diff.setResponses(history.stream().map(Snapshot::response).toList(), historyPos);
        }

        private void updateNav() {
            prev.setEnabled(historyPos > 0);
            next.setEnabled(historyPos >= 0 && historyPos < history.size() - 1);
            histLabel.setText(history.isEmpty() ? "" : (historyPos + 1) + "/" + history.size());
        }
    }
}
