package osertsuite.mcp;


import osertsuite.i18n.I18n;
import osertsuite.ui.SystemClipboard;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.ui.EmptyState;
import osertsuite.ui.Glyphs;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Agents: the AI tools on this computer that use OSERT Suite through its MCP server. Each agent is a card with a switch that pauses
 * it and a menu to rename it, give it a new token or delete it; the chosen agent's calls and the tools it may use are beside the
 * cards. "All agents" pauses every one at once.
 */
public final class AgentsTool implements ToolModule {
    private SuiteContext ctx;

    @Override public String name() { return "agents"; }
    @Override public void init(SuiteContext ctx) { this.ctx = ctx; }
    @Override public Tab[] tabs() { return new Tab[]{ new Tab("Agents", new AgentsPanel(ctx.mcp())) }; }

    /** The tab: an empty state until the first agent, then the cards and the chosen agent. */
    static final class AgentsPanel extends JPanel {
        static final String CONNECT = "Connect MCP agent";
        private final McpService service;
        private final Agents agents;
        private final CardLayout cards = new CardLayout();
        private final JPanel cardList = new JPanel();
        final JCheckBox all = Ui.switchBox(I18n.t("All agents"), true);
        final JLabel server = Ui.label(" ");
        final JLabel title = Ui.heading(" ");
        final CallsModel calls = new CallsModel();
        final JTable callTable = new JTable(calls);
        final JPanel toolList = new JPanel();
        private Agents.Agent chosen;
        private boolean refreshing;

        AgentsPanel(McpService service) {
            super();
            this.service = service;
            this.agents = service.agents();
            setLayout(cards);
            setOpaque(true);
            setBackground(Theme.BG);

            JButton connectFirst = Ui.primaryButton(I18n.t(CONNECT), I18n.t("Add an agent and see how to connect it"));
            connectFirst.addActionListener(e -> connect());
            add(EmptyState.of(EmptyState.art(), 24, I18n.t("Agents"),
                    I18n.t("Let AI tools on this computer, such as Claude Code and Codex, work with OSERT Suite through MCP. "
                            + "Each one is an agent with its own token, a switch that pauses it, and a record of every call it makes."),
                    420, Theme.BG, connectFirst), "empty");

            // The cards, with All agents above them and Connect below.
            cardList.setLayout(new BoxLayout(cardList, BoxLayout.Y_AXIS));
            cardList.setOpaque(false);
            all.setToolTipText(I18n.t("Pause every agent at once, or let them all run"));
            all.addActionListener(e -> { if (!refreshing) agents.setAllPaused(!all.isSelected()); });
            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            top.setBorder(Ui.pad(12, 14, 8, 14));
            top.add(all, BorderLayout.WEST);
            JButton connect = Ui.primaryButton(I18n.t(CONNECT), I18n.t("Add an agent and see how to connect it"));
            connect.addActionListener(e -> connect());
            JPanel bottom = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 10));
            bottom.setOpaque(false);
            bottom.add(connect);
            JPanel listHolder = new JPanel(new BorderLayout());
            listHolder.setOpaque(false);
            listHolder.add(cardList, BorderLayout.NORTH);
            JScrollPane listScroll = Ui.scroll(listHolder);
            listScroll.setBorder(null);
            JPanel left = new JPanel(new BorderLayout());
            left.setOpaque(true);
            left.setBackground(Theme.BG);
            left.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Theme.BORDER));
            left.add(top, BorderLayout.NORTH);
            left.add(listScroll, BorderLayout.CENTER);
            left.add(bottom, BorderLayout.SOUTH);
            left.setPreferredSize(new Dimension(Ui.em(300), 10));

            // The chosen agent: its calls, and the tools it may use.
            Ui.styleTable(callTable);
            callTable.getColumnModel().getColumn(0).setPreferredWidth(Ui.em(150));
            callTable.getColumnModel().getColumn(1).setPreferredWidth(Ui.em(240));
            callTable.getColumnModel().getColumn(2).setPreferredWidth(Ui.em(200));
            toolList.setLayout(new BoxLayout(toolList, BoxLayout.Y_AXIS));
            toolList.setOpaque(false);
            toolList.setBorder(Ui.pad(8, 10, 8, 10));
            JPanel toolHolder = new JPanel(new BorderLayout());
            toolHolder.setOpaque(false);
            toolHolder.add(toolList, BorderLayout.NORTH);
            JTabbedPane tabs = new JTabbedPane();
            tabs.setFont(Ui.PLAIN);
            tabs.addTab(I18n.t("Activity"), Ui.scroll(callTable));
            tabs.addTab(I18n.t("Tools"), Ui.scroll(toolHolder));
            server.setForeground(Theme.MUTED);
            JPanel head = new JPanel(new BorderLayout(0, 4));
            head.setOpaque(false);
            head.setBorder(Ui.pad(12, 16, 8, 16));
            head.add(title, BorderLayout.NORTH);
            head.add(server, BorderLayout.SOUTH);
            JPanel right = new JPanel(new BorderLayout());
            right.setOpaque(false);
            right.add(head, BorderLayout.NORTH);
            right.add(tabs, BorderLayout.CENTER);

            JPanel main = new JPanel(new BorderLayout());
            main.setOpaque(false);
            main.add(left, BorderLayout.WEST);
            main.add(right, BorderLayout.CENTER);
            add(main, "agents");

            agents.addListener(() -> SwingUtilities.invokeLater(this::refresh));
            agents.addCallListener(() -> SwingUtilities.invokeLater(this::refreshCalls));
            service.addListener(() -> SwingUtilities.invokeLater(this::refreshServer));
            refresh();
        }

        /** The agents as they are now. */
        void refresh() {
            refreshing = true;
            try {
                List<Agents.Agent> list = agents.all();
                cards.show(this, list.isEmpty() ? "empty" : "agents");
                if (chosen != null && !list.contains(chosen)) chosen = null;
                if (chosen == null && !list.isEmpty()) chosen = list.get(0);
                all.setSelected(!agents.allPaused());
                cardList.removeAll();
                for (Agents.Agent a : list) cardList.add(card(a));
                cardList.revalidate();
                cardList.repaint();
                title.setText(chosen == null ? " " : chosen.name());
                refreshTools();
                refreshCalls();
                refreshServer();
            } finally {
                refreshing = false;
            }
        }

        private void refreshServer() {
            server.setText("Server: " + service.endpoint() + "    Status: " + service.status());
        }

        void refreshCalls() {
            calls.set(chosen == null ? List.of() : chosen.calls());
            for (Component c : cardList.getComponents()) if (c instanceof Card k) k.line.setText(lineOf(k.agent));
        }

        private void refreshTools() {
            toolList.removeAll();
            if (chosen != null) {
                Agents.Agent a = chosen;
                for (String tool : McpServer.toolNames()) {
                    JCheckBox box = Ui.check(tool + (McpServer.readOnly(tool) ? "" : "  (changes something, asks first)"), a.mayUse(tool));
                    box.setToolTipText(McpServer.description(tool));
                    box.addActionListener(e -> agents.setTool(a, tool, box.isSelected()));
                    toolList.add(box);
                }
            }
            toolList.revalidate();
            toolList.repaint();
        }

        private String lineOf(Agents.Agent a) {
            if (agents.refused(a)) return "Paused";
            int n = a.calls().size();
            return n == 0 ? "No calls yet" : n + (n == 1 ? " call" : " calls");
        }

        /** One agent's card: its name and state, its switch, and its menu. */
        final class Card extends JPanel {
            final Agents.Agent agent;
            final JLabel line;
            final JCheckBox on;

            Card(Agents.Agent a) {
                super(new BorderLayout(8, 2));
                this.agent = a;
                boolean selected = a == chosen;
                setOpaque(true);
                setBackground(selected ? Theme.CONTROL_TINT : Theme.CARD);
                setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createCompoundBorder(Ui.pad(4, 10, 4, 10),
                                BorderFactory.createMatteBorder(1, selected ? 3 : 1, 1, 1, selected ? Theme.ACCENT : Theme.BORDER)),
                        Ui.pad(8, 10, 8, 8)));
                JLabel name = Ui.bold(a.name());
                line = Ui.label(lineOf(a));
                line.setForeground(Theme.MUTED);
                JPanel text = new JPanel(new GridLayout(2, 1, 0, 2));
                text.setOpaque(false);
                text.add(name);
                text.add(line);
                on = Ui.switchBox("", !a.paused());
                on.setToolTipText(I18n.t("Pause this agent, or let it run"));
                on.addActionListener(e -> agents.setPaused(a, !on.isSelected()));
                JButton menu = Glyphs.button(Glyphs.gear(16, Theme.ICON), I18n.t("Agent settings"), null);
                menu.addActionListener(e -> agentMenu(a).show(menu, 0, menu.getHeight()));
                JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
                controls.setOpaque(false);
                controls.add(on);
                controls.add(menu);
                add(text, BorderLayout.CENTER);
                add(controls, BorderLayout.EAST);
                setMaximumSize(new Dimension(Integer.MAX_VALUE, getPreferredSize().height));
                setAlignmentX(LEFT_ALIGNMENT);
                addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override public void mousePressed(java.awt.event.MouseEvent e) { choose(a); }
                });
            }
        }

        private Card card(Agents.Agent a) { return new Card(a); }

        void choose(Agents.Agent a) {
            chosen = a;
            refresh();
        }

        Agents.Agent chosen() { return chosen; }

        private JPopupMenu agentMenu(Agents.Agent a) {
            JPopupMenu m = new JPopupMenu();
            JMenuItem rename = new JMenuItem(I18n.t("Rename..."));
            rename.setFont(Ui.PLAIN);
            rename.addActionListener(e -> {
                String n = (String) JOptionPane.showInputDialog(this, I18n.t("Name of the agent:"), I18n.t("Rename agent"), JOptionPane.PLAIN_MESSAGE, null, null, a.name());
                if (n != null && !n.isBlank()) agents.rename(a, n);
            });
            JMenuItem token = new JMenuItem(I18n.t("New token..."));
            token.setFont(Ui.PLAIN);
            token.addActionListener(e -> {
                if (JOptionPane.showConfirmDialog(this, I18n.t("The agent's present token stops working at once. Make a new one?"), I18n.t("New token"),
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
                showConnection(a.name(), agents.renewToken(a));
            });
            JMenuItem delete = new JMenuItem(I18n.t("Delete agent"));
            delete.setFont(Ui.PLAIN);
            delete.addActionListener(e -> {
                if (JOptionPane.showConfirmDialog(this, I18n.t("Delete {0}? Its token stops working at once.", a.name()), I18n.t("Delete agent"),
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) agents.remove(a);
            });
            m.add(rename);
            m.add(token);
            m.addSeparator();
            m.add(delete);
            return m;
        }

        /** Connect MCP agent: a name, then how to connect it, with its token shown this once. */
        private void connect() {
            String name = (String) JOptionPane.showInputDialog(this, I18n.t("Name of the agent, such as the tool that will use it:"), CONNECT,
                    JOptionPane.PLAIN_MESSAGE, null, null, "Agent " + (agents.all().size() + 1));
            if (name == null) return;
            String token = agents.add(name);
            Agents.Agent added = agents.all().get(agents.all().size() - 1);
            choose(added);
            showConnection(added.name(), token);
        }

        /** How to connect an agent: the address, its token, and a client configuration to copy. Shown once for each token. */
        void showConnection(String name, String token) {
            JOptionPane.showMessageDialog(this, connectionPanel(service.endpoint(), token), I18n.t("Connect {0}", name), JOptionPane.PLAIN_MESSAGE);
        }

        static JPanel connectionPanel(String endpoint, String token) {
            JTextField address = Ui.field(endpoint);
            address.setEditable(false);
            JTextField tokenField = Ui.field(token);
            tokenField.setEditable(false);
            tokenField.setColumns(44);
            JTextArea config = new JTextArea(configuration(endpoint, token), 8, 50);
            config.setFont(Ui.MONO);
            config.setEditable(false);
            JButton copyToken = Ui.button(I18n.t("Copy token"), I18n.t("Copy the token to the clipboard"));
            copyToken.addActionListener(e -> copy(token));
            JButton copyConfig = Ui.button(I18n.t("Copy configuration"), I18n.t("Copy the configuration to the clipboard"));
            copyConfig.addActionListener(e -> copy(config.getText()));
            JTextArea about = Ui.note(I18n.t("Give the agent this address and token. The token is shown only now: if it is lost, make a new one "
                    + "from the agent's menu. Most MCP clients read a configuration like the one below."));
            Ui.sizeNote(about, Ui.em(520));
            JPanel p = Ui.vbox(about, Box.createVerticalStrut(10), Ui.form(I18n.t("Server:"), address, I18n.t("Token:"), Ui.row(tokenField, copyToken)),
                    Box.createVerticalStrut(10), Ui.scroll(config), Box.createVerticalStrut(6), Ui.row(copyConfig));
            p.setBorder(Ui.pad(4, 4, 4, 4));
            return p;
        }

        static String configuration(String endpoint, String token) {
            return "{\n  \"mcpServers\": {\n    \"osert-suite\": {\n      \"type\": \"http\",\n      \"url\": \"" + endpoint + "\",\n"
                    + "      \"headers\": { \"Authorization\": \"Bearer " + token + "\" }\n    }\n  }\n}";
        }

        private static void copy(String text) {
            try { SystemClipboard.copy(text); }
            catch (IllegalStateException | HeadlessException ignored) { }
        }
    }

    /** The chosen agent's calls, newest first. */
    static final class CallsModel extends AbstractTableModel {
        private List<Agents.Call> rows = List.of();
        private static final String[] COLUMNS = { "Time", "Tool", "Result" };

        void set(List<Agents.Call> calls) {
            java.util.ArrayList<Agents.Call> r = new java.util.ArrayList<>(calls);
            java.util.Collections.reverse(r);
            rows = r;
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int c) { return COLUMNS[c]; }
        @Override public Object getValueAt(int r, int c) {
            Agents.Call call = rows.get(r);
            return switch (c) {
                case 0 -> new SimpleDateFormat("HH:mm:ss d MMM yyyy").format(new Date(call.time()));
                case 1 -> call.tool();
                default -> call.outcome();
            };
        }
    }
}
