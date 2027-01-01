package osertsuite.collaborator;


import osertsuite.i18n.I18n;
import osertsuite.ui.SystemClipboard;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.oast.Collaborator;
import osertsuite.oast.Interaction;
import osertsuite.ui.OptionsPage;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * The collaborator tab: a view of the out-of-band interactions (DNS lookups,
 * HTTP requests, mail) that a payload sets off.
 *
 * <p>It drives one {@link Collaborator} session. The top bar mints a payload to
 * copy into a manual test and shows the registration status; the table lists
 * every DNS, HTTP or SMTP callback a target made to a payload, and the lower
 * pane shows the raw request of the selected one. The active scanner shares the
 * same session, so a callback its blind checks triggered appears here too.
 *
 * <p>Plain table and buttons, matching the rest of the suite.
 */
public class CollaboratorTool implements ToolModule {

    private SuiteContext ctx;
    private Collaborator collab;
    private InteractionTableModel model;
    private JTable table;
    /** The interactions that have been selected at least once; the rest are shown in bold. */
    private final java.util.Set<Interaction> viewed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private JLabel statusLabel;
    private JTextField payloadField;
    /** Copy to clipboard, and the line beside the controls that says what the last click of it did. */
    JButton copyButton;
    JLabel copyNote;
    private javax.swing.Timer copyNoteTimer;
    /** How long the line stays after a copy. */
    static final int NOTE_MILLIS = 5000;
    private JTabbedPane detailTabs;
    private javax.swing.table.TableRowSorter<InteractionTableModel> sorter;

    @Override public String name() { return "collaborator"; }

    /**
     * The unique label of a payload hostname, without the server location. The
     * nonce is the first label; the rest names the Collaborator server.
     */
    static String uniquePrefix(String host) {
        if (host == null) return "";
        int dot = host.indexOf('.');
        return dot < 0 ? host : host.substring(0, dot);
    }

    @Override public boolean alwaysTabbed() { return false; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        this.collab = ctx.collaborator();
        collab.addListener(new Collaborator.Listener() {
            @Override public void interactionsAdded(List<Interaction> added) {
                SwingUtilities.invokeLater(() -> { addInteractions(added); refreshStatus(); });
            }
            @Override public void statusChanged(String status) {
                SwingUtilities.invokeLater(CollaboratorTool.this::refreshStatus);
            }
        });
    }

    @Override public Tab[] tabs() {
        return new Tab[]{
            new Tab("1", withIntroduction(buildMain()))
        };
    }

    /** The setting that keeps the introduction away once the user has said so. */
    static final String INTRO_HIDDEN = "collaborator.introHidden";

    /**
     * On a first visit the tab opens with an introduction to what Collaborator is for; Get started goes on to the tab itself,
     * and "Don't show this again" keeps the introduction away for good.
     */
    JComponent withIntroduction(JComponent main) {
        CardLayout cards = new CardLayout();
        JPanel holder = new JPanel(cards);
        JButton more = Ui.button(I18n.t("Learn more"), I18n.t("Open the project documentation"));
        more.addActionListener(e -> osertsuite.ui.EmptyState.openDocs());
        JButton start = Ui.primaryButton(I18n.t("Get started"), I18n.t("Go on to the Collaborator tab"));
        start.addActionListener(e -> cards.show(holder, "main"));
        JLabel never = new JLabel(I18n.t("Don't show this again"));
        never.setFont(Ui.PLAIN);
        never.setForeground(osertsuite.ui.Theme.ACCENT);
        never.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        never.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (ctx != null) ctx.settings().setBool(INTRO_HIDDEN, true);
                cards.show(holder, "main");
            }
        });
        JPanel intro = osertsuite.ui.EmptyState.of(osertsuite.ui.EmptyState.art(0.85), 33, I18n.t("Collaborator"),
                I18n.t("Collaborator gives you addresses on a server of its own. A payload that makes the target contact one of them, "
                + "by DNS, HTTP or SMTP, shows a flaw that leaves no trace in the response itself, such as a blind injection."),
                300, osertsuite.ui.Theme.BG, more, start);
        holder.add(osertsuite.ui.EmptyState.withFooter(intro, never, 30), "intro");
        holder.add(main, "main");
        cards.show(holder, ctx != null && ctx.settings().getBool(INTRO_HIDDEN, false) ? "main" : "intro");
        return holder;
    }

    // ---------------------------------------------------------------- main tab

    private JComponent buildMain() {
        model = new InteractionTableModel();
        // An interaction stays in bold until it has been looked at.
        table = new JTable(model) {
            @Override public Component prepareRenderer(javax.swing.table.TableCellRenderer r, int row, int col) {
                Component c = super.prepareRenderer(r, row, col);
                Interaction i = model.at(convertRowIndexToModel(row));
                c.setFont(i != null && !viewed.contains(i) ? Ui.BOLD : Ui.PLAIN);
                return c;
            }
        };
        Ui.styleTable(table);
        sorter = new osertsuite.ui.NumberSorter<>(model);
        table.setRowSorter(sorter);
        Ui.newestFirst(table, 0);
        Ui.distributeWidths(table, 40, 150, 70, 380, 160, 160);
        osertsuite.ui.RowSelection.watch(table, model::at, this::showSelected);
        installRowMenu();

        // Detail area as tabs, rebuilt per interaction so the set matches its
        // protocol: a DNS lookup shows the query, an HTTP request shows both the
        // request and the response the server sent.
        detailTabs = new JTabbedPane();
        // A narrow pane scrolls its tabs; it never stacks them over several rows.
        detailTabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        detailTabs.setFont(Ui.PLAIN);

        // Empty state over the table until the first interaction arrives.
        final CardLayout tableCards = new CardLayout();
        final JPanel tableArea = new JPanel(tableCards);
        tableArea.setOpaque(false);
        JButton learn = Ui.button(I18n.t("Learn more"));
        learn.addActionListener(e -> osertsuite.ui.Unbuilt.openProject(table));
        // The shared empty state: the picture, the title and the sentence centred, then the button.
        JPanel empty = osertsuite.ui.EmptyState.of(osertsuite.ui.Glyphs.search(64, osertsuite.ui.Theme.BORDER), 10,
                I18n.t("Your interactions will appear here"),
                I18n.t("\"Copy to clipboard\" makes Collaborator payloads for you to use in your testing"),
                280, Theme.BG, learn);
        tableArea.add(empty, "empty");
        tableArea.add(Ui.scroll(table), "table");
        tableCards.show(tableArea, "empty");
        model.addTableModelListener(e -> tableCards.show(tableArea, model.getRowCount() == 0 ? "empty" : "table"));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                tableArea, detailTabs);
        split.setResizeWeight(0.5);
        split.setBorder(null);
        // Give the detail pane half the height once the tab is laid out, rather
        // than leaving it a thin strip under a mostly empty table.
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            private boolean set = false;
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                if (!set && split.getHeight() > 0) { set = true; split.setDividerLocation(0.5); }
            }
        });

        // Toolbar: one button mints a fresh payload and copies it, then the
        // polling controls and the session status.
        statusLabel = Ui.label(I18n.t("not started"));
        JButton copy = Ui.primaryButton(I18n.t("Copy to clipboard"),
                I18n.t("Generate a new payload hostname and copy it to the clipboard"));
        copyButton = copy;
        copyNote = Ui.label("");
        JButton pollNow = Ui.button(I18n.t("Poll now"), I18n.t("Poll the server for new interactions"));
        JCheckBox auto = Ui.check(I18n.t("Polling automatically"), false);
        auto.setToolTipText(I18n.t("Register with the collaborator server and poll it periodically"));

        payloadField = Ui.field("");
        payloadField.setEditable(false);
        payloadField.setFont(Ui.MONO);

        final JTextField count = Ui.shortField("1");
        count.setToolTipText(I18n.t("Number of payloads generated by Copy to clipboard"));
        final JCheckBox includeLocation = Ui.check(I18n.t("Include Collaborator server location"), true);
        includeLocation.setToolTipText(I18n.t("Copy the full hostname rather than only the unique prefix"));

        final Runnable[] mint = new Runnable[1];
        copy.addActionListener(e -> {
            if (collab.isRunning()) { mint[0].run(); return; }
            // The first click has a server to register with before there is a payload to copy. The button says so
            // for as long as that takes, at the width it had, and the copy follows by itself.
            Dimension size = copy.getPreferredSize();
            copy.setText(I18n.t("Registering..."));
            copy.setPreferredSize(size);
            note(I18n.t("Registering with the Collaborator server. Nothing is copied yet."), Theme.MUTED, false);
            Runnable back = () -> { copy.setText(I18n.t("Copy to clipboard")); copy.setPreferredSize(null); };
            register(new JComponent[] {copy, auto, pollNow},
                    () -> { back.run(); auto.setSelected(true); mint[0].run(); },
                    () -> { back.run(); note(I18n.t("Not copied: registration failed."), Ui.SEV_HIGH, false); });
        });
        mint[0] = () -> {
            int n;
            try { n = Integer.parseInt(count.getText().trim()); }
            catch (NumberFormatException nfe) { n = 1; }
            n = Math.max(1, Math.min(100, n));

            // Each call mints a fresh nonce, so asking for several gives several
            // distinct payloads rather than the same one repeated.
            java.util.List<String> minted = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String h = collab.payloadHost();
                if (h == null) break;
                minted.add(includeLocation.isSelected() ? h : uniquePrefix(h));
            }
            if (minted.isEmpty()) {
                note(I18n.t("Not copied: no payload could be generated."), Ui.SEV_HIGH, false);
                JOptionPane.showMessageDialog(ctx.frame(), I18n.t("Could not generate a payload."),
                        I18n.t("Collaborator"), JOptionPane.WARNING_MESSAGE);
                return;
            }
            String joined = String.join("\n", minted);
            payloadField.setText(minted.size() == 1 ? minted.get(0)
                    : minted.get(0) + "   (+" + (minted.size() - 1) + " more on the clipboard)");
            payloadField.setCaretPosition(0);
            SystemClipboard.copy(joined);
            note(minted.size() == 1 ? I18n.t("Copied to clipboard")
                    : I18n.t("Copied {0} payloads to clipboard", minted.size()), Theme.OK, true);
            ctx.alert("collaborator", minted.size() == 1
                    ? "copied collaborator payload " + minted.get(0)
                    : "copied " + minted.size() + " collaborator payloads");
            refreshStatus();
        };
        pollNow.addActionListener(e -> {
            if (collab.isRunning()) collab.pollNow();
            else JOptionPane.showMessageDialog(ctx.frame(),
                    I18n.t("Enable \"Polling automatically\" or copy a payload first."),
                    I18n.t("Collaborator"), JOptionPane.INFORMATION_MESSAGE);
        });
        auto.addActionListener(e -> {
            if (auto.isSelected()) {
                register(new JComponent[] {copy, auto, pollNow}, () -> { }, () -> auto.setSelected(false));
                return;
            } else {
                collab.stop();
            }
            refreshStatus();
        });

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        bar.setOpaque(false);
        bar.add(Ui.label(I18n.t("Payloads to generate:")));
        bar.add(count);
        bar.add(copy);
        bar.add(includeLocation);
        bar.add(new JSeparator(SwingConstants.VERTICAL) {{ setPreferredSize(new Dimension(1, Ui.tall(22))); }});
        bar.add(pollNow);
        bar.add(auto);
        statusLabel.setForeground(Theme.MUTED);
        auto.addPropertyChangeListener("text", e -> {});
        bar.add(Box.createHorizontalStrut(12));
        bar.add(statusLabel);
        statusLabel.setVisible(false);
        bar.add(copyNote);

        // The payload row stretches the field to the full width so the whole
        // hostname is always visible, never clipped.
        JPanel payloadRow = new JPanel(new BorderLayout(6, 0));
        payloadRow.setOpaque(false);
        payloadRow.setBorder(Ui.pad(0, 8, 4, 8));
        payloadRow.add(Ui.label(I18n.t("Payload:")), BorderLayout.WEST);
        payloadRow.add(payloadField, BorderLayout.CENTER);

        // Filter row: protocol toggles and a search box.
        JToggleButton fHttp = filterToggle("HTTP"), fDns = filterToggle("DNS"), fSmtp = filterToggle("SMTP");
        JTextField search = Ui.searchField(18);
        search.setToolTipText(I18n.t("Show only interactions containing this text"));
        Runnable applyFilter = () -> {
            final String q = search.getText().trim().toLowerCase(java.util.Locale.ROOT);
            // No chip pressed means no filter: every protocol shows.
            boolean any = fHttp.isSelected() || fDns.isSelected() || fSmtp.isSelected();
            final boolean http = !any || fHttp.isSelected(), dns = !any || fDns.isSelected(), smtp = !any || fSmtp.isSelected();
            sorter.setRowFilter(new RowFilter<InteractionTableModel, Integer>() {
                @Override public boolean include(Entry<? extends InteractionTableModel, ? extends Integer> en) {
                    String type = en.getStringValue(2);
                    boolean typeOk = ("HTTP".equals(type) && http) || ("DNS".equals(type) && dns)
                            || ("SMTP".equals(type) && smtp)
                            || !("HTTP".equals(type) || "DNS".equals(type) || "SMTP".equals(type));
                    if (!typeOk) return false;
                    if (q.isEmpty()) return true;
                    for (int c = 0; c < en.getValueCount(); c++) {
                        if (en.getStringValue(c).toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
                    }
                    return false;
                }
            });
        };
        for (JToggleButton t : new JToggleButton[]{fHttp, fDns, fSmtp}) t.addActionListener(e -> applyFilter.run());
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e)  { applyFilter.run(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e)  { applyFilter.run(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilter.run(); }
        });
        JButton clear = Ui.button(I18n.t("Clear"), I18n.t("Remove the collected interactions"));
        clear.addActionListener(e -> { collab.clear(); model.clearAll(); detailTabs.removeAll(); });

        JPanel filterLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        filterLeft.setOpaque(false);
        filterLeft.add(new JLabel(osertsuite.ui.Glyphs.funnel(16, Theme.ICON)));
        filterLeft.add(Ui.label(I18n.t("Filter")));
        filterLeft.add(fHttp); filterLeft.add(fDns); filterLeft.add(fSmtp);
        JPanel filterRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        filterRight.setOpaque(false);
        filterRight.add(search);
        filterRight.add(osertsuite.ui.Glyphs.button(osertsuite.ui.Glyphs.help(), I18n.t("About Collaborator"), () -> JOptionPane.showMessageDialog(ctx.frame(),
                I18n.t("Copy a payload, place it where the target may issue an out-of-band request, then monitor this tab for interactions."),
                I18n.t("Collaborator"), JOptionPane.INFORMATION_MESSAGE)));
        filterRight.add(osertsuite.ui.Glyphs.menuButton(I18n.t("More"), () -> {
            JPopupMenu m = new JPopupMenu();
            JMenuItem c = new JMenuItem(I18n.t("Clear interaction history"));
            c.setFont(Ui.PLAIN);
            c.addActionListener(e -> clear.doClick());
            m.add(c);
            JMenuItem st = new JMenuItem(collab.status());
            st.setEnabled(false);
            m.add(st);
            return m;
        }));
        JPanel filterRow = new JPanel(new BorderLayout());
        filterRow.setOpaque(false);
        filterRow.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Ui.GRID), Ui.pad(2, 4, 2, 4)));
        filterRow.add(filterLeft, BorderLayout.WEST);
        filterRow.add(filterRight, BorderLayout.EAST);

        payloadRow.setVisible(false);
        JPanel top = Ui.vbox(bar, payloadRow, filterRow);
        top.setBorder(Ui.pad(2, 2, 0, 2));

        JPanel root = new JPanel(new BorderLayout());
        root.add(top, BorderLayout.NORTH);
        root.add(split, BorderLayout.CENTER);
        refreshStatus();
        return root;
    }

    /** A small on/off chip for the protocol filter, off by default. */
    private static JToggleButton filterToggle(String text) {
        return Ui.chip(text);
    }

    private static JComponent textTab(String content, boolean wrap) {
        JTextArea a = new JTextArea(content);
        a.setEditable(false);
        a.setFont(Ui.MONO);
        a.setLineWrap(wrap);
        a.setWrapStyleWord(wrap);
        a.setCaretPosition(0);
        return Ui.scroll(a);
    }

    /** List interactions that have arrived. */
    void addInteractions(List<Interaction> added) { model.add(added); }

    /** The interactions table, for the tests. */
    JTable table() { return table; }

    /** A right-click on a row offers to export one SMTP interaction's email. */
    private void installRowMenu() {
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e)  { maybe(e); }
            @Override public void mouseReleased(java.awt.event.MouseEvent e) { maybe(e); }
            private void maybe(java.awt.event.MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int row = table.rowAtPoint(e.getPoint());
                if (row >= 0 && !table.isRowSelected(row)) table.setRowSelectionInterval(row, row);
                rowMenu().show(table, e.getX(), e.getY());
            }
        });
    }

    /** The row menu: Export as .eml, open only when exactly one interaction carrying an email is selected. */
    JPopupMenu rowMenu() {
        JPopupMenu m = new JPopupMenu();
        Interaction one = table.getSelectedRowCount() == 1 ? model.at(table.convertRowIndexToModel(table.getSelectedRow())) : null;
        JMenuItem eml = new JMenuItem(I18n.t("Export as .eml"));
        eml.setFont(Ui.PLAIN);
        eml.setEnabled(one != null && one.email() != null);
        eml.addActionListener(e -> saveEmail(one));
        m.add(eml);
        return m;
    }

    /** Write the email an SMTP interaction carried to a .eml file the user chooses. */
    private void saveEmail(Interaction i) {
        String mail = i == null ? null : i.email();
        if (mail == null) return;
        JFileChooser fc = new osertsuite.ui.FileChooser();
        fc.setDialogTitle("Export as .eml");
        fc.setSelectedFile(new java.io.File("collaborator-" + i.fullId().replaceAll("[^A-Za-z0-9._-]", "_") + ".eml"));
        if (fc.showSaveDialog(table) != JFileChooser.APPROVE_OPTION) return;
        try {
            java.nio.file.Files.write(fc.getSelectedFile().toPath(), mail.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException ex) {
            JOptionPane.showMessageDialog(table, I18n.t("Could not write the file: {0}", ex.getMessage()), I18n.t("Export as .eml"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Put the number of interactions not yet looked at on the tool's tab, so one that arrives is seen from any tool. */
    private void showUnread() {
        if (ctx != null && model != null) ctx.setToolCount(name(), model.unread());
    }

    private void showSelected() {
        int keep = detailTabs.getSelectedIndex();
        detailTabs.removeAll();
        int row = table.getSelectedRow();
        if (row < 0) return;
        Interaction i = model.at(table.convertRowIndexToModel(row));
        if (i == null) return;
        if (viewed.add(i)) { table.repaint(); showUnread(); }

        // Description: what the server received, from which address and when,
        // naming the query type for a DNS lookup.
        StringBuilder d = new StringBuilder();
        if (i.isDns()) {
            String qt = i.queryType().isBlank() ? "" : " of type " + i.queryType();
            d.append("The collaborator server received a DNS lookup").append(qt)
             .append(" for the domain name ").append(i.fullId()).append(".\n\n");
            d.append("The lookup was received from IP address ").append(i.remoteAddress());
        } else if (i.isHttp()) {
            d.append("The collaborator server received an HTTP request.\n\n");
            d.append("The request was received from IP address ").append(i.remoteAddress());
        } else if (i.isSmtp()) {
            d.append("The collaborator server received an SMTP connection.\n\n");
            d.append("The connection was received from IP address ").append(i.remoteAddress());
        } else {
            d.append("The collaborator server received a ").append(i.protocol().toUpperCase(java.util.Locale.ROOT))
             .append(" interaction.\n\n");
            d.append("It was received from IP address ").append(i.remoteAddress());
        }
        d.append(" at ").append(i.timestamp()).append(".");
        detailTabs.addTab(I18n.t("description"), textTab(d.toString(), true));

        // One tab for each part the protocol carries.
        if (i.isDns()) {
            detailTabs.addTab(I18n.t("DNS query"), textTab(orNone(i.rawRequest(), "query"), false));
        } else if (i.isHttp()) {
            detailTabs.addTab(I18n.t("Request to Collaborator"), textTab(orNone(i.rawRequest(), "request"), false));
            detailTabs.addTab(I18n.t("Response from Collaborator"), textTab(orNone(i.rawResponse(), "response"), false));
        } else {
            detailTabs.addTab(I18n.t("Interaction"), textTab(orNone(i.rawRequest(), "data"), false));
            if (!i.rawResponse().isBlank())
                detailTabs.addTab(I18n.t("Response"), textTab(i.rawResponse(), false));
        }

        // Keep the same tab selected across rows where it still exists, so a
        // tester watching the request tab is not bounced back to description.
        if (keep >= 0 && keep < detailTabs.getTabCount()) detailTabs.setSelectedIndex(keep);
    }

    private static String orNone(String s, String what) {
        return s == null || s.isBlank() ? "(no raw " + what + " recorded for this interaction)" : s;
    }

    /**
     * Register with the Collaborator server away from the window's own thread,
     * since a server that does not answer takes seconds to give up on and the
     * window must not stand still meanwhile. The controls given are greyed
     * until it is settled; then one of the two follow-ups runs.
     */
    private void register(JComponent[] busy, Runnable then, Runnable failed) {
        for (JComponent c : busy) c.setEnabled(false);
        if (statusLabel != null) {
            statusLabel.setText(I18n.t("registering with the Collaborator server..."));
            statusLabel.setForeground(osertsuite.ui.Theme.MUTED);
        }
        Thread t = new Thread(() -> {
            String err = collab.start();
            SwingUtilities.invokeLater(() -> {
                for (JComponent c : busy) c.setEnabled(true);
                refreshStatus();
                if (err == null) { then.run(); return; }
                failed.run();
                JOptionPane.showMessageDialog(ctx.frame(), err, I18n.t("Collaborator"), JOptionPane.WARNING_MESSAGE);
            });
        }, "collaborator-register");
        t.setDaemon(true);
        t.start();
    }

    /** Say beside the controls what the last click of Copy to clipboard did; a copy's line goes by itself after a while. */
    private void note(String text, Color colour, boolean passing) {
        if (copyNote == null) return;
        if (copyNoteTimer != null) copyNoteTimer.stop();
        copyNote.setText(text);
        copyNote.setForeground(colour);
        if (!passing) return;
        copyNoteTimer = new javax.swing.Timer(NOTE_MILLIS, e -> copyNote.setText(""));
        copyNoteTimer.setRepeats(false);
        copyNoteTimer.start();
    }

    private void refreshStatus() {
        if (statusLabel == null) return;
        statusLabel.setText(I18n.t(collab.status()));
        statusLabel.setForeground(collab.isRunning() ? osertsuite.ui.Theme.OK : osertsuite.ui.Theme.MUTED);
    }

    // ------------------------------------------------------------- options tab

    private JComponent buildOptions() {
        OptionsPage page = new OptionsPage();

        JTextArea intro = Ui.note(
            I18n.t("The collaborator captures out-of-band interactions: a DNS, HTTP or SMTP callback that "
            + "a target makes to a hostname injected by the scanner. This is how blind vulnerabilities "
            + "such as server-side request forgery, blind cross-site scripting and Log4Shell are "
            + "confirmed: the evidence is the target contacting a host that only the scanner "
            + "knew about."));
        page.section("about", intro);

        JTextField server = Ui.field(collab.serverUrl());
        JTextField tokenField = Ui.field(
                ctx.settings().get(Collaborator.TOKEN_KEY, ""), 34);
        JButton apply = Ui.button(I18n.t("apply and restart"),
                I18n.t("Save the server and restart the collaborator session"));
        apply.addActionListener(e -> {
            ctx.settings().set(Collaborator.SERVER_KEY, server.getText().trim());
            ctx.settings().set(Collaborator.TOKEN_KEY, tokenField.getText().trim());
            register(new JComponent[] {apply}, () -> { }, () -> { });
        });
        JTextArea serverNote = Ui.note(
            I18n.t("Use the public default for convenience, or a self-hosted interactsh server when an "
            + "engagement forbids any target interaction from transiting a third party. The "
            + "interaction contents are encrypted to this client either way, but a self-hosted "
            + "server keeps everything, including the callbacks themselves, under your control. An "
            + "authentication token is only needed if your server requires one."));
        page.section("collaborator server",
                OptionsPage.fieldRow("server URL", server, ""),
                OptionsPage.fieldRow("auth token", tokenField, "(optional)"),
                apply, serverNote);

        return page;
    }

    // ------------------------------------------------------------ table model

    private final class InteractionTableModel extends AbstractTableModel {
        private final String[] cols = {"#", "Time", "Type", "Payload", "Source IP address", "Comment"};
        private final List<Interaction> rows = new ArrayList<>();
        private final SimpleDateFormat fmt = utc();
        private static SimpleDateFormat utc() {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MMM-dd HH:mm:ss.SSS 'UTC'", java.util.Locale.ENGLISH);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return f;
        }

        void add(List<Interaction> added) {
            if (added.isEmpty()) return;
            int from = rows.size();
            rows.addAll(added);
            fireTableRowsInserted(from, rows.size() - 1);
            showUnread();
        }

        void clearAll() { rows.clear(); viewed.clear(); fireTableDataChanged(); showUnread(); }

        /** The interactions that have not been selected yet. */
        int unread() {
            int n = 0;
            for (Interaction i : rows) if (!viewed.contains(i)) n++;
            return n;
        }

        Interaction at(int row) { return (row >= 0 && row < rows.size()) ? rows.get(row) : null; }

        @Override public int getRowCount()    { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Integer.class : String.class; }

        @Override public Object getValueAt(int r, int c) {
            Interaction i = rows.get(r);
            return switch (c) {
                case 0 -> r + 1;
                case 1 -> i.receivedAt() > 0 ? fmt.format(new Date(i.receivedAt())) : i.timestamp();
                case 2 -> i.protocol().toUpperCase(java.util.Locale.ROOT);
                case 3 -> i.fullId();
                case 4 -> i.remoteAddress();
                default -> "";
            };
        }
    }
}
