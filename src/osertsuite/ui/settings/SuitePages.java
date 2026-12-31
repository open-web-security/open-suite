package osertsuite.ui.settings;


import osertsuite.i18n.I18n;
import osertsuite.ui.SystemClipboard;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.ui.OptionsPage;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/** Settings > Suite pages: REST API, Updates, Performance, Temporary files location, Startup behavior, Shutdown behavior. */
public final class SuitePages {
    private SuitePages() {}


    public static SettingsPage restApi(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        String def = osertsuite.core.RestApi.DEFAULT_URL;
        JLabel url = osertsuite.ui.Sections.caption(I18n.t("Service URL: {0}", s.get("rest.url", def)));
        JButton change = Ui.button(I18n.t("Change..."));
        JCheckBox running = SettingsPage.check(s, "rest.running", false, I18n.t("Service running"));
        JLabel state = osertsuite.ui.Sections.caption("");
        state.setForeground(osertsuite.ui.Theme.ACCENT);
        // The service follows the box; if it could not start, the reason is shown and the box says so.
        Runnable show = () -> SwingUtilities.invokeLater(() -> {
            String problem = ctx.restApi().problem();
            state.setText(problem.isEmpty() ? "" : I18n.t("Could not start: {0}", problem));
        });
        running.addActionListener(e -> show.run());
        change.addActionListener(e -> {
            String v = JOptionPane.showInputDialog(change, I18n.t("Service URL (the address and port the REST API listens on):"), s.get("rest.url", def));
            if (v == null || v.isBlank()) return;
            try {
                java.net.URI u = java.net.URI.create(v.strip());
                if (u.getHost() == null || !"http".equalsIgnoreCase(u.getScheme())) throw new IllegalArgumentException();
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(change, I18n.t("Enter the service URL as http://address:port, for example {0}", def), I18n.t("Service URL"), JOptionPane.ERROR_MESSAGE);
                return;
            }
            s.set("rest.url", v.strip());
            url.setText(I18n.t("Service URL: {0}", v.strip()));
            show.run();
        });
        KeyedTable keys = new KeyedTable(s, "rest.keys", new String[]{"Enabled", "Name", "Created", "Key"}, 150, "Add", "Edit", "Remove")
                .labels("New", "Edit", "Delete").hide("Key").lock("Created", "Key")
                .size(378, 150).buttons(79, 29, 5).widths(46, 180, 150);
        keys.adder(() -> {
            String name = JOptionPane.showInputDialog(keys, I18n.t("Name for the new API key:"), I18n.t("New API key"), JOptionPane.PLAIN_MESSAGE);
            if (name == null || name.isBlank()) return null;
            String key = osertsuite.core.RestApi.newKey();
            JTextField shown = Ui.field(key);
            shown.setEditable(false);
            shown.setColumns(30);
            JButton copy = Ui.button(I18n.t("Copy to clipboard"));
            copy.addActionListener(e -> SystemClipboard.copy(key));
            JPanel box = Ui.vbox(Ui.label(I18n.t("The key is displayed only once. Copy it now. It is included in the path of each request:")),
                    Ui.row(shown, copy), Ui.label(s.get("rest.url", def) + "/" + key + "/v0.1/"));
            box.setBorder(Ui.pad(10, 10, 10, 10));
            JOptionPane.showMessageDialog(keys, box, I18n.t("New API key"), JOptionPane.PLAIN_MESSAGE);
            return new String[] { "true", name.strip(), new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date()), osertsuite.core.RestApi.hash(key) };
        });
        JLabel heading = Ui.heading(I18n.t("API Keys"));
        JComponent configure = (JComponent) osertsuite.ui.Sections.text(I18n.t("The keys that clients of the REST API sign in with."));
        configure.setBorder(Ui.pad(1, 0, 0, 0));
        // The heading row is 4px taller here, as if it carried a button.
        JPanel block = p.block("REST API", SettingsPage.Kind.USER,
                I18n.t("Other tools can work with OSERT Suite through its REST API. The API gives access to sensitive functions and data, so keep it on the loopback address and require an API key unless you have a reason not to. Scripts must call the exact address in Service URL (for example http://127.0.0.1:1337) and send POST bodies with Content-Type: application/json. Requests from web pages are blocked."),
                () -> { SettingsPage.clearPrefix(s, "rest."); running.setSelected(false); },
                configure,
                osertsuite.ui.Sections.gap(6),
                osertsuite.ui.Sections.text(I18n.t("When this is set up, the endpoints are listed at: [Service URL]/[API key]/v0.1/")),
                osertsuite.ui.Sections.gap(5),
                SettingsPage.line(22, url, 20, change, 10, state),
                running,
                SettingsPage.check(s, "rest.noKey", false, I18n.t("Allow access without API key (using this option is not secure)")),
                osertsuite.ui.Sections.gap(10), heading, osertsuite.ui.Sections.gap(0), keys);
        block.setBorder(BorderFactory.createCompoundBorder(Ui.pad(4, 0, 0, 0), block.getBorder()));
        return p;
    }

    public static SettingsPage updates(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JButton check = Ui.primaryButton(I18n.t("Check for updates"), I18n.t("ask whether a newer release is out"));
        check.addActionListener(e -> osertsuite.ui.UpdateNotice.checkNow(check, ctx));
        JCheckBox atStart = SettingsPage.check(s, osertsuite.ui.UpdateNotice.AT_START, true, I18n.t("Check for updates when OSERT Suite starts"));
        JComboBox<String> channel = SettingsPage.combo(s, "updates.channel", new String[]{"Stable", "Early Adopter"}, "Stable");
        Ui.sized(channel, 106);
        JLabel channelLabel = osertsuite.ui.Sections.caption(I18n.t("Channel:"));
        channelLabel.setPreferredSize(new Dimension(61, 18));
        // There is no installer build that updates itself, so the box is off.
        JCheckBox auto = Ui.check(I18n.t("Enable auto-updates (requires restart)"), false);
        auto.setEnabled(false);
        p.block(I18n.t("Updates [installer version only]"), SettingsPage.Kind.USER,
                I18n.t("The update channel OSERT Suite takes its updates from. A check fetches one small signed file from the project's release page and installs nothing."),
                () -> SettingsPage.clearPrefix(s, "updates."),
                auto, osertsuite.ui.Sections.gap(4), atStart,
                osertsuite.ui.Sections.gap(6), OptionsPage.indent(SettingsPage.line(22, channelLabel, channel), 10), osertsuite.ui.Sections.gap(11),
                check);
        return p;
    }

    public static SettingsPage performance(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        String id = s.get("perf.debugId", "");
        if (id.isEmpty()) { id = java.util.UUID.randomUUID().toString(); s.set("perf.debugId", id); }
        JTextField debugId = Ui.field(id);
        debugId.setEditable(false);
        JButton copy = Ui.button(I18n.t("Copy"));
        Ui.sized(copy, 73);
        copy.addActionListener(e -> SystemClipboard.copy(debugId.getText()));
        JButton email = Ui.button(I18n.t("Email support to report a bug"));
        email.addActionListener(e -> osertsuite.ui.Unbuilt.openProject(email));
        Ui.sized(debugId, 264);
        JComponent[] logDir = SettingsPage.path(s, "perf.logDir", System.getProperty("user.home") + "/.osertsuite/logs", true, I18n.t("Choose folder ..."), 315);
        // OSERT Suite has nowhere to send feedback to and never sends any: the box is there, and stays off.
        JCheckBox submit = Ui.check(I18n.t("Automatically submit feedback about OSERT Suite's performance"), false);
        submit.setEnabled(false);
        submit.setToolTipText(I18n.t("OSERT Suite has no feedback service and sends no data. Use the local log below instead."));
        p.block(I18n.t("Performance feedback"), SettingsPage.Kind.USER,
                I18n.t("Feedback about performance helps to improve OSERT Suite. It contains technical information about how OSERT Suite is working internally."),
                () -> s.setBool("perf.logLocal", false),
                OptionsPage.indent(submit, 15),
                osertsuite.ui.Sections.gap(8),
                osertsuite.ui.Sections.text(I18n.t("Performance problems can also be reported on the project's issue tracker. Include your debug ID with a problem particular to your installation: it identifies the session where the problem happened.")),
                osertsuite.ui.Sections.gap(5),
                SettingsPage.line(22, osertsuite.ui.Sections.caption(I18n.t("Debug ID:")), 5, debugId, 5, copy),
                osertsuite.ui.Sections.gap(14), email, osertsuite.ui.Sections.gap(15),
                osertsuite.ui.Sections.text(I18n.t("Performance data can be logged to a local directory. Attach the file it produces to your report to help find the cause.")),
                osertsuite.ui.Sections.gap(5),
                OptionsPage.indent(SettingsPage.line(22, SettingsPage.check(s, "perf.logLocal", false, I18n.t("Log performance data to a local directory:")), 5, logDir[0], 5, logDir[1]), 17), osertsuite.ui.Sections.gap(0));
        long maxMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        int half = osertsuite.core.Launch.halfOfSystemMemoryMb();
        JRadioButton[] r = SettingsPage.radios(s, "perf.memory.mode", "half", new String[]{"half", "custom"}, I18n.t("Set to half of system memory"), I18n.t("Set custom value:"));
        JTextField custom = SettingsPage.number(s, "perf.memory.mb", half, 8);
        Ui.sized(custom, 93);
        Runnable show = () -> custom.setEnabled(r[1].isSelected());
        for (JRadioButton b : r) b.addItemListener(e -> show.run());
        show.run();
        p.restoreMark().block(I18n.t("Maximum memory usage"), SettingsPage.Kind.USER,
                I18n.t("The most system memory OSERT Suite may use. A change applies at the next start. The limit for this session is {0} MB.", maxMb),
                () -> { r[0].setSelected(true); s.set("perf.memory.mode", "half"); custom.setText(String.valueOf(half)); },
                osertsuite.ui.Sections.text(I18n.t("A higher limit improves performance for large projects and long audits, at the expense of other processes on the system."), 1 + Ui.fontGrowth()),
                osertsuite.ui.Sections.gap(6 + Ui.fontGrowth()),
                osertsuite.ui.Sections.text(I18n.t("Set this limit to suit your system:\n"
                        + "    \u2022  Lower it if OSERT Suite's memory use is slowing your system down.\n"
                        + "    \u2022  Raise it to make OSERT Suite faster on large projects, or if you have RAM to spare.")),
                osertsuite.ui.Sections.gap(21 + Ui.fontGrowth()),
                r[0], SettingsPage.line(22, r[1], 9, custom, 5, osertsuite.ui.Sections.caption("MB")));
        ProjectExtras.memory(p, ctx);
        return p;
    }

    public static SettingsPage tempFiles(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JRadioButton[] r = SettingsPage.radios(s, "temp.mode", "default", new String[]{"default", "custom"}, I18n.t("Use default system temp directory"), I18n.t("Use custom location:"));
        JComponent[] dir = SettingsPage.path(s, "temp.dir", "", true, I18n.t("Choose folder ..."), 214);
        p.block(I18n.t("Temporary files location"), SettingsPage.Kind.USER,
                I18n.t("The folder where OSERT Suite keeps its temporary files. A change takes effect at the next start."),
                () -> { s.set("temp.mode", "default"); s.set("temp.dir", ""); },
                r[0], SettingsPage.line(22, r[1], 7, dir[0], 5, dir[1]));
        return p;
    }

    public static SettingsPage startup(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JCheckBox pause = SettingsPage.check(s, "startup.pauseTasks", true, I18n.t("<html>Select <b>Pause automated tasks</b> by default</html>"));
        p.block(I18n.t("Automated tasks on startup"), SettingsPage.Kind.USER,
                I18n.t("Whether the \"Pause automated tasks\" box is already ticked when you open a project at startup."),
                () -> s.setBool("startup.pauseTasks", true),
                pause);
        p.restoreMark().block(I18n.t("Unrecognized project files"), SettingsPage.Kind.USER,
                I18n.t("Whether a project file from another installation of OSERT Suite is trusted automatically.\nA project that is not trusted is opened with any settings that could do harm removed."),
                () -> s.setBool(osertsuite.ui.StateIO.ALWAYS_TRUST, true),
                SettingsPage.check(s, osertsuite.ui.StateIO.ALWAYS_TRUST, true, I18n.t("Always trust project files")));
        return p;
    }

    public static SettingsPage shutdown(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        p.block(I18n.t("OSERT Suite's closing behavior"), SettingsPage.Kind.USER,
                I18n.t("Whether OSERT Suite asks you to confirm before it closes."),
                () -> s.setBool("suite.noConfirmClose", false),
                SettingsPage.check(s, "suite.noConfirmClose", false, I18n.t("Don't confirm before closing OSERT Suite")));
        return p;
    }
}
