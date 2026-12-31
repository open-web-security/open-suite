package osertsuite.dashboard;


import osertsuite.i18n.I18n;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.ui.CustomScopePanel;
import osertsuite.ui.Glyphs;
import osertsuite.ui.ResourcePoolPanel;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/**
 * "New live task" and "Edit live audit task": a three-step dialog (Scan
 * details, Scan configuration, Resource pool) with a left icon rail. A live
 * task watches traffic from the chosen tools and either audits it (live
 * audit) or adds what it sees to the site map (live passive crawl), within
 * Everything, the suite scope or a custom scope.
 */
public final class LiveTaskDialog extends JDialog {

    /** What the dialog collected. */
    public record Result(boolean passiveCrawl, boolean proxy, boolean repeater, boolean intruder,
                         String scopeMode, osertsuite.core.Scope customScope, boolean dedupe,
                         osertsuite.engine.ScanConfig config, String configName, String passiveSummary,
                         osertsuite.core.ResourcePool pool) {
        public String title() {
            String tools = (proxy ? "Proxy" : "") + (repeater ? (proxy ? ", " : "") + "Repeater" : "")
                    + (intruder ? ((proxy || repeater) ? ", " : "") + "Intruder" : "");
            if (tools.isEmpty()) tools = "no tools";
            String where = switch (scopeMode) { case "suite" -> "in-scope traffic"; case "custom" -> "custom scope"; default -> "all traffic"; };
            return (passiveCrawl ? "Live passive crawl from " : "Live audit from ") + tools + " (" + where + ")";
        }
        public String configuration() {
            return passiveCrawl ? "Live passive crawl" : "Audit checks - " + (configName.equals("Custom") ? "custom" : configName.toLowerCase(java.util.Locale.ROOT));
        }
    }

    private static final String[] STEPS = {"Scan details", "Scan configuration", "Resource pool"};
    private static final String[] ICONS = {"details", "config", "pool"};

    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final JToggleButton[] rail = new JToggleButton[STEPS.length];
    private int step;
    private boolean saved;

    private final JRadioButton typeAudit = Ui.radio(I18n.t("Live audit"), true);
    private final JRadioButton typeCrawl = Ui.radio(I18n.t("Live passive crawl"), false);
    private final JComboBox<String> predefined = Ui.combo(new String[]{"Choose predefined task...",
            "Live audit from Proxy (all traffic)", "Live audit from Proxy (in-scope)", "Live passive crawl from Proxy (all traffic)",
            "Live passive crawl from Proxy (in-scope)"});
    private final JCheckBox toolProxy = Ui.check("Proxy", false);
    private final JCheckBox toolRepeater = Ui.check("Repeater", false);
    private final JCheckBox toolIntruder = Ui.check("Intruder", false);
    private final JRadioButton scopeEverything = Ui.radio(I18n.t("Everything"), true);
    private final JRadioButton scopeSuite = Ui.radio(I18n.t("Suite scope"), false);
    private final JRadioButton scopeCustom = Ui.radio(I18n.t("Custom scope"), false);
    private final CustomScopePanel customScope = new CustomScopePanel("");
    private final JCheckBox dedupe = Ui.check(I18n.t("Ignore duplicate items based on URL and parameter names"), false);
    private final ScanConfigPanel auditConfig = new ScanConfigPanel(ScanConfigPanel.Mode.AUDIT);
    private final ScanConfigPanel crawlConfig = new ScanConfigPanel(ScanConfigPanel.Mode.PASSIVE_CRAWL);
    private final CardLayout configCards = new CardLayout();
    private final JPanel configBody = new JPanel(configCards);
    private final ResourcePoolPanel pool = new ResourcePoolPanel();
    private JButton prevButton, nextButton;

    /** @param editing an existing task to edit, or null for a new one */
    public LiveTaskDialog(SuiteContext ctx, Frame owner, ScanTask editing) {
        super(owner, editing == null ? "New live task" : (editing.type() == ScanTask.Type.LIVE_PASSIVE ? "Edit live audit task" : "Edit live task"), true);

        content.add(buildDetails(editing), STEPS[0]);
        content.add(buildConfig(), STEPS[1]);
        // A new live audit starts with no configuration chosen, as a new scan does: none is assumed.
        if (editing == null) auditConfig.requireChoice();
        content.add(stepPanel("Resource pool", "Specify the resources the task may use.", pool), STEPS[2]);

        setLayout(new BorderLayout());
        add(buildRail(), BorderLayout.WEST);
        add(content, BorderLayout.CENTER);
        add(buildButtons(editing), BorderLayout.SOUTH);
        selectStep(0);
        setSize(980, 700);
        setLocationRelativeTo(owner);

        if (editing != null) {
            // An existing task's type cannot change; its tool scope reads from its title.
            typeAudit.setEnabled(false); typeCrawl.setEnabled(false);
            toolProxy.setSelected(editing.title().contains("Proxy"));
            toolRepeater.setSelected(editing.title().contains("Repeater"));
            toolIntruder.setSelected(editing.title().contains("Intruder"));
            if (editing.title().contains("in-scope")) scopeSuite.setSelected(true);
            dedupe.setSelected(true);
        }
    }

    public boolean saved() { return saved; }

    public Result result() {
        return new Result(typeCrawl.isSelected(), toolProxy.isSelected(), toolRepeater.isSelected(), toolIntruder.isSelected(),
                scopeEverything.isSelected() ? "everything" : scopeSuite.isSelected() ? "suite" : "custom",
                scopeCustom.isSelected() ? customScope.scope() : null, dedupe.isSelected(),
                auditConfig.config(), auditConfig.presetName(), crawlConfig.passiveCrawlSummary(), pool.selected());
    }

    private JComponent buildDetails(ScanTask editing) {
        ButtonGroup types = new ButtonGroup();
        types.add(typeAudit); types.add(typeCrawl);
        ButtonGroup scopes = new ButtonGroup();
        scopes.add(scopeEverything); scopes.add(scopeSuite); scopes.add(scopeCustom);

        predefined.addActionListener(e -> {
            String p = String.valueOf(predefined.getSelectedItem());
            if (p.startsWith("Choose")) return;
            typeCrawl.setSelected(p.startsWith("Live passive crawl"));
            typeAudit.setSelected(!typeCrawl.isSelected());
            toolProxy.setSelected(true);
            (p.contains("in-scope") ? scopeSuite : scopeEverything).setSelected(true);
            syncType();
        });
        typeAudit.addItemListener(e -> syncType());

        // Task type: the two kinds stacked, the predefined tasks at the right of the first line.
        JPanel kinds = osertsuite.ui.Sections.column(6, typeAudit, typeCrawl);
        JPanel typeRow = new JPanel(new BorderLayout(20, 0));
        typeRow.setOpaque(false);
        typeRow.add(kinds, BorderLayout.WEST);
        JPanel chooser = new JPanel(new BorderLayout());
        chooser.setOpaque(false);
        predefined.setPreferredSize(new Dimension(Ui.em(308), predefined.getPreferredSize().height));
        chooser.add(predefined, BorderLayout.NORTH);
        typeRow.add(chooser, BorderLayout.EAST);

        customScope.setVisible(false);
        scopeCustom.addItemListener(e -> { customScope.setVisible(scopeCustom.isSelected()); content.revalidate(); });

        // Each section: its heading, a line saying what it is for, then its choices; nothing stretches to fill the height.
        JPanel body = osertsuite.ui.Sections.column(0,
                section("Task type", null, typeRow),
                section("Tools scope", "The tools whose traffic the live task looks at.",
                        Ui.row(toolProxy, Box.createHorizontalStrut(24), toolRepeater, Box.createHorizontalStrut(24), toolIntruder)),
                section("URL scope", "Which of those items the live task takes, by their URL.",
                        osertsuite.ui.Sections.column(6, scopeEverything, scopeSuite, scopeCustom, customScope)),
                section("Deduplication", "Take an item only once, judged by its URL and parameter names, so the same item is not processed again.",
                        dedupe));
        body.setBorder(Ui.pad(4, 0, 0, 0));
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(body, BorderLayout.NORTH);
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(Theme.BG);
        p.setBorder(Ui.pad(16, 20, 16, 20));
        p.add(Ui.scroll(top), BorderLayout.CENTER);
        return p;
    }

    /** A section of the Scan details page: a heading, a sentence when there is one, and the controls under them. */
    private static JComponent section(String title, String sentence, JComponent controls) {
        JLabel heading = Ui.heading(I18n.t(title));
        JComponent words = sentence == null ? null : Ui.note(I18n.t(sentence));
        if (words instanceof JTextArea ta) Ui.sizeNote(ta, 660);
        JPanel s = osertsuite.ui.Sections.column(10, heading, words, controls);
        s.setBorder(Ui.pad(0, 0, 26, 0));
        return s;
    }

    private void syncType() {
        configCards.show(configBody, typeCrawl.isSelected() ? "crawl" : "audit");
    }

    private JComponent buildConfig() {
        configBody.setOpaque(false);
        configBody.add(auditConfig, "audit");
        configBody.add(crawlConfig, "crawl");
        return stepPanel("Scan configuration", "Select the configuration the live task runs with.", configBody);
    }

    private JComponent stepPanel(String title, String subtitle, JComponent body) {
        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setBackground(Theme.BG);
        p.setBorder(Ui.pad(16, 20, 16, 20));
        JPanel titles = new JPanel(new BorderLayout());
        titles.setOpaque(false);
        titles.add(Ui.heading(I18n.t(title)), BorderLayout.NORTH);
        titles.add(Ui.note(I18n.t(subtitle)), BorderLayout.CENTER);
        p.add(titles, BorderLayout.NORTH);
        p.add(body, BorderLayout.CENTER);
        return p;
    }

    private JComponent buildRail() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBackground(Theme.SURFACE);
        p.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Ui.GRID));
        ButtonGroup g = new ButtonGroup();
        for (int i = 0; i < STEPS.length; i++) {
            final int idx = i;
            JToggleButton b = new JToggleButton("<html><div style='text-align:center'>" + I18n.t(STEPS[i]).replace(" ", "<br>") + "</div></html>");
            b.setFont(Ui.PLAIN); b.setFocusable(false); b.setContentAreaFilled(false); b.setOpaque(true);
            b.setBackground(Theme.SURFACE);
            b.setHorizontalTextPosition(SwingConstants.CENTER); b.setVerticalTextPosition(SwingConstants.BOTTOM);
            b.setBorder(Ui.pad(12, 14, 12, 14));
            b.setAlignmentX(Component.CENTER_ALIGNMENT);
            b.setMaximumSize(new Dimension(150, 80));
            b.addActionListener(e -> selectStep(idx));
            g.add(b);
            rail[i] = b;
            p.add(b);
        }
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.add(p, BorderLayout.NORTH);
        wrap.setBackground(Theme.SURFACE);
        wrap.setPreferredSize(new Dimension(152, 10));
        return wrap;
    }

    private void selectStep(int i) {
        step = Math.max(0, Math.min(STEPS.length - 1, i));
        for (int k = 0; k < rail.length; k++) {
            boolean on = k == step;
            rail[k].setSelected(on);
            rail[k].setBackground(on ? Ui.ACCENT : Theme.SURFACE);
            rail[k].setForeground(on ? Color.WHITE : Theme.TEXT);
            rail[k].setIcon(NewScanWizard.railIcon(ICONS[k], on ? Color.WHITE : Theme.MUTED));
        }
        cards.show(content, STEPS[step]);
        prevButton.setEnabled(step > 0);
        nextButton.setEnabled(step < STEPS.length - 1);
    }

    private JComponent buildButtons(ScanTask editing) {
        JButton help = Glyphs.button(Glyphs.help(), I18n.t("About live tasks"), () -> JOptionPane.showMessageDialog(this,
                I18n.t("A live task monitors traffic from the selected tools in real time.\nA live audit runs checks on that traffic; "
              + "a live passive crawl adds discovered items to the site map."), I18n.t("Live task"), JOptionPane.INFORMATION_MESSAGE));
        JButton cancel = Ui.button(I18n.t("Cancel"));
        prevButton = Ui.button(I18n.t("← Previous"));
        nextButton = Ui.button(I18n.t("Next →"));
        JButton save = Ui.primaryButton(I18n.t("Save"), I18n.t(editing == null ? "Create the live task" : "Save the changes"));
        cancel.addActionListener(e -> { saved = false; dispose(); });
        prevButton.addActionListener(e -> selectStep(step - 1));
        nextButton.addActionListener(e -> selectStep(step + 1));
        save.addActionListener(e -> {
            if (!toolProxy.isSelected() && !toolRepeater.isSelected() && !toolIntruder.isSelected()) {
                selectStep(0);
                JOptionPane.showMessageDialog(this, I18n.t("Select at least one tool to monitor."), getTitle(), JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (scopeCustom.isSelected() && customScope.isEmpty()) {
                selectStep(0);
                JOptionPane.showMessageDialog(this, I18n.t("Add at least one URL prefix to the custom scope."), getTitle(), JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (!typeCrawl.isSelected() && !auditConfig.chosen()) {
                selectStep(1);
                JOptionPane.showMessageDialog(this, I18n.t("Select a scan configuration."), getTitle(), JOptionPane.WARNING_MESSAGE);
                return;
            }
            saved = true;
            dispose();
        });
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Ui.GRID));
        JPanel l = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6)); l.add(help);
        JPanel r = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6)); r.add(cancel); r.add(prevButton); r.add(nextButton); r.add(save);
        bar.add(l, BorderLayout.WEST); bar.add(r, BorderLayout.EAST);
        return bar;
    }
}
