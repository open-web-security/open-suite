package opensuite.ui.settings;

import opensuite.core.Settings;
import opensuite.core.SuiteContext;
import opensuite.ui.OptionsPage;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/** Settings > Suite pages: REST API, Updates, Performance, Temporary files location, Startup behavior, Shutdown behavior. */
public final class SuitePages {
    private SuitePages() {}


    public static SettingsPage restApi(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        String def = opensuite.core.RestApi.DEFAULT_URL;
        JLabel url = opensuite.ui.Sections.caption("Service URL: " + s.get("rest.url", def));
        JButton change = Ui.button("Change...");
        JCheckBox running = SettingsPage.check(s, "rest.running", false, "Service running");
        JLabel state = opensuite.ui.Sections.caption("");
        state.setForeground(opensuite.ui.Theme.ACCENT);
        // The service follows the box; if it could not start, the reason is shown and the box says so.
        Runnable show = () -> SwingUtilities.invokeLater(() -> {
            String problem = ctx.restApi().problem();
            state.setText(problem.isEmpty() ? "" : "Could not start: " + problem);
        });
        running.addActionListener(e -> show.run());
        change.addActionListener(e -> {
            String v = JOptionPane.showInputDialog(change, "Service URL (the address and port the REST API listens on):", s.get("rest.url", def));
            if (v == null || v.isBlank()) return;
            try {
                java.net.URI u = java.net.URI.create(v.strip());
                if (u.getHost() == null || !"http".equalsIgnoreCase(u.getScheme())) throw new IllegalArgumentException();
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(change, "Enter the service URL as http://address:port, for example " + def, "Service URL", JOptionPane.ERROR_MESSAGE);
                return;
            }
            s.set("rest.url", v.strip());
            url.setText("Service URL: " + v.strip());
            show.run();
        });
        KeyedTable keys = new KeyedTable(s, "rest.keys", new String[]{"Enabled", "Name", "Created", "Key"}, 150, "Add", "Edit", "Remove")
                .labels("New", "Edit", "Delete").hide("Key").lock("Created", "Key")
                .size(378, 150).buttons(79, 29, 5).widths(46, 180, 150);
        keys.adder(() -> {
            String name = JOptionPane.showInputDialog(keys, "Name for the new API key:", "New API key", JOptionPane.PLAIN_MESSAGE);
            if (name == null || name.isBlank()) return null;
            String key = opensuite.core.RestApi.newKey();
            JTextField shown = Ui.field(key);
            shown.setEditable(false);
            shown.setColumns(30);
            JButton copy = Ui.button("Copy to clipboard");
            copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(key), null));
            JPanel box = Ui.vbox(Ui.label("The key is displayed only once. Copy it now. It is included in the path of each request:"),
                    Ui.row(shown, copy), Ui.label(s.get("rest.url", def) + "/" + key + "/v0.1/"));
            box.setBorder(Ui.pad(10, 10, 10, 10));
            JOptionPane.showMessageDialog(keys, box, "New API key", JOptionPane.PLAIN_MESSAGE);
            return new String[] { "true", name.strip(), new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date()), opensuite.core.RestApi.hash(key) };
        });
        JLabel heading = Ui.heading("API Keys");
        JComponent configure = (JComponent) opensuite.ui.Sections.text("The keys that clients of the REST API sign in with.");
        configure.setBorder(Ui.pad(1, 0, 0, 0));
        // The heading row is 4px taller here, as if it carried a button.
        JPanel block = p.block("REST API", SettingsPage.Kind.USER,
                "Other tools can work with Open Suite through its REST API. The API gives access to sensitive functions and data, so keep it on the loopback address and require an API key unless you have a reason not to. Scripts must call the exact address in Service URL (for example http://127.0.0.1:1337) and send POST bodies with Content-Type: application/json. Requests from web pages are blocked.",
                () -> { SettingsPage.clearPrefix(s, "rest."); running.setSelected(false); },
                configure,
                opensuite.ui.Sections.gap(6),
                opensuite.ui.Sections.text("When this is set up, the endpoints are listed at: [Service URL]/[API key]/v0.1/"),
                opensuite.ui.Sections.gap(5),
                SettingsPage.line(22, url, 20, change, 10, state),
                running,
                SettingsPage.check(s, "rest.noKey", false, "Allow access without API key (using this option is not secure)"),
                opensuite.ui.Sections.gap(10), heading, opensuite.ui.Sections.gap(0), keys);
        block.setBorder(BorderFactory.createCompoundBorder(Ui.pad(4, 0, 0, 0), block.getBorder()));
        return p;
    }

    public static SettingsPage updates(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JButton check = Ui.primaryButton("Check for updates", "open the project's releases page");
        check.addActionListener(e -> {
            // Stable looks at the latest full release; early adopters see every release, pre-releases too.
            String page = "Stable".equals(s.get("updates.channel", "Stable")) ? "/releases/latest" : "/releases";
            opensuite.ui.AboutDialog.open(opensuite.ui.Unbuilt.PROJECT_URL + page);
        });
        JComboBox<String> channel = SettingsPage.combo(s, "updates.channel", new String[]{"Stable", "Early Adopter"}, "Stable");
        Ui.sized(channel, 106);
        JLabel channelLabel = opensuite.ui.Sections.caption("Channel:");
        channelLabel.setPreferredSize(new Dimension(61, 18));
        // There is no installer build that updates itself, so the box is off.
        JCheckBox auto = Ui.check("Enable auto-updates (requires restart)", false);
        auto.setEnabled(false);
        p.block("Updates [installer version only]", SettingsPage.Kind.USER,
                "The update channel Open Suite takes its updates from.",
                () -> SettingsPage.clearPrefix(s, "updates."),
                auto,
                opensuite.ui.Sections.gap(6), OptionsPage.indent(SettingsPage.line(22, channelLabel, channel), 10), opensuite.ui.Sections.gap(11),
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
        JButton copy = Ui.button("Copy");
        Ui.sized(copy, 73);
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(debugId.getText()), null));
        JButton email = Ui.button("Email support to report a bug");
        email.addActionListener(e -> opensuite.ui.Unbuilt.openProject(email));
        Ui.sized(debugId, 264);
        JComponent[] logDir = SettingsPage.path(s, "perf.logDir", System.getProperty("user.home") + "/.opensuite/logs", true, "Choose folder ...", 315);
        // Open Suite has nowhere to send feedback to and never sends any: the box is there, and stays off.
        JCheckBox submit = Ui.check("Automatically submit feedback about Open Suite's performance", false);
        submit.setEnabled(false);
        submit.setToolTipText("Open Suite has no feedback service and sends no data. Use the local log below instead.");
        p.block("Performance feedback", SettingsPage.Kind.USER,
                "Feedback about performance helps to improve Open Suite. It contains technical information about how Open Suite is working internally.",
                () -> s.setBool("perf.logLocal", false),
                OptionsPage.indent(submit, 15),
                opensuite.ui.Sections.gap(8),
                opensuite.ui.Sections.text("Performance problems can also be reported on the project's issue tracker. Include your debug ID with a problem particular to your installation: it identifies the session where the problem happened."),
                opensuite.ui.Sections.gap(5),
                SettingsPage.line(22, opensuite.ui.Sections.caption("Debug ID:"), 5, debugId, 5, copy),
                opensuite.ui.Sections.gap(14), email, opensuite.ui.Sections.gap(15),
                opensuite.ui.Sections.text("Performance data can be logged to a local directory. Attach the file it produces to your report to help find the cause."),
                opensuite.ui.Sections.gap(5),
                OptionsPage.indent(SettingsPage.line(22, SettingsPage.check(s, "perf.logLocal", false, "Log performance data to a local directory:"), 5, logDir[0], 5, logDir[1]), 17), opensuite.ui.Sections.gap(0));
        long maxMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        int half = opensuite.core.Launch.halfOfSystemMemoryMb();
        JRadioButton[] r = SettingsPage.radios(s, "perf.memory.mode", "half", new String[]{"half", "custom"}, "Set to half of system memory", "Set custom value:");
        JTextField custom = SettingsPage.number(s, "perf.memory.mb", half, 8);
        Ui.sized(custom, 93);
        Runnable show = () -> custom.setEnabled(r[1].isSelected());
        for (JRadioButton b : r) b.addItemListener(e -> show.run());
        show.run();
        p.restoreMark().block("Maximum memory usage", SettingsPage.Kind.USER,
                "The most system memory Open Suite may use. A change applies at the next start. The limit for this session is " + maxMb + " MB.",
                () -> { r[0].setSelected(true); s.set("perf.memory.mode", "half"); custom.setText(String.valueOf(half)); },
                opensuite.ui.Sections.text("A higher limit improves performance for large projects and long audits, at the expense of other processes on the system.", 1 + Ui.fontGrowth()),
                opensuite.ui.Sections.gap(6 + Ui.fontGrowth()),
                opensuite.ui.Sections.text("Set this limit to suit your system:\n"
                        + "    \u2022  Lower it if Open Suite's memory use is slowing your system down.\n"
                        + "    \u2022  Raise it to make Open Suite faster on large projects, or if you have RAM to spare."),
                opensuite.ui.Sections.gap(21 + Ui.fontGrowth()),
                r[0], SettingsPage.line(22, r[1], 9, custom, 5, opensuite.ui.Sections.caption("MB")));
        ProjectExtras.memory(p, ctx);
        return p;
    }

    public static SettingsPage tempFiles(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JRadioButton[] r = SettingsPage.radios(s, "temp.mode", "default", new String[]{"default", "custom"}, "Use default system temp directory", "Use custom location:");
        JComponent[] dir = SettingsPage.path(s, "temp.dir", "", true, "Choose folder ...", 214);
        p.block("Temporary files location", SettingsPage.Kind.USER,
                "The folder where Open Suite keeps its temporary files. A change takes effect at the next start.",
                () -> { s.set("temp.mode", "default"); s.set("temp.dir", ""); },
                r[0], SettingsPage.line(22, r[1], 7, dir[0], 5, dir[1]));
        return p;
    }

    public static SettingsPage startup(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        JCheckBox pause = SettingsPage.check(s, "startup.pauseTasks", true, "<html>Select <b>Pause automated tasks</b> by default</html>");
        p.block("Automated tasks on startup", SettingsPage.Kind.USER,
                "Whether the \"Pause automated tasks\" box is already ticked when you open a project at startup.",
                () -> s.setBool("startup.pauseTasks", true),
                pause);
        p.restoreMark().block("Unrecognized project files", SettingsPage.Kind.USER,
                "Whether a project file from another installation of Open Suite is trusted automatically.\nA project that is not trusted is opened with any settings that could do harm removed.",
                () -> s.setBool(opensuite.ui.StateIO.ALWAYS_TRUST, true),
                SettingsPage.check(s, opensuite.ui.StateIO.ALWAYS_TRUST, true, "Always trust project files"));
        return p;
    }

    public static SettingsPage shutdown(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        p.block("Open Suite's closing behavior", SettingsPage.Kind.USER,
                "Whether Open Suite asks you to confirm before it closes.",
                () -> s.setBool("suite.noConfirmClose", false),
                SettingsPage.check(s, "suite.noConfirmClose", false, "Don't confirm before closing Open Suite"));
        return p;
    }
}
