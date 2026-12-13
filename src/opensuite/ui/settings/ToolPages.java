package opensuite.ui.settings;

import opensuite.core.Settings;
import opensuite.core.SuiteContext;
import opensuite.ui.OptionsPage;
import opensuite.ui.Ui;

import javax.swing.*;
import java.awt.Dimension;

/** Settings > Tools pages that no tool owns: Comparer, and the browser's data / running / logging blocks. */
public final class ToolPages {
    private ToolPages() {}

    public static final String COMPARER_SYNC = "comparer.syncViews";

    public static SettingsPage comparer(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        p.block("Sync Comparer results view", SettingsPage.Kind.USER,
                "Whether the two panes of a new Comparer results window scroll together.",
                () -> s.setBool(COMPARER_SYNC, false),
                SettingsPage.check(s, COMPARER_SYNC, false, "Sync views in new Comparer results windows"));
        return p;
    }

    public static SettingsPage browser(SuiteContext ctx, JComponent existing) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        String def = opensuite.proxy.BrowserFlags.defaultDataFolder(), logDef = opensuite.proxy.BrowserFlags.defaultLogFolder();
        JComponent[] data = SettingsPage.path(s, "browser.dataFolder", def, true, "Select folder ...", 364);
        JComponent[] log = SettingsPage.path(s, "browser.logFolder", logDef, true, "Select folder ...", 364);
        for (JComponent[] row : new JComponent[][]{data, log}) Ui.sized(row[1], 124);
        JButton clear = clearButton(s);
        Ui.sized(clear, 87);
        p.block("Browser data", SettingsPage.Kind.USER,
                "Whether the settings and history of Open Suite's browser are stored. With this off nothing new is stored, but what was stored before is kept.",
                () -> { s.setBool("browser.storeData", true); s.set("browser.dataFolder", def); ((JTextField) data[0]).setText(def); },
                SettingsPage.check(s, "browser.storeData", true, "Store browser data"),
                opensuite.ui.Sections.gap(5),
                opensuite.ui.Sections.caption("Browser data folder (we recommend using a dedicated folder)"),
                SettingsPage.line(22, data[0], 5, data[1]),
                opensuite.ui.Sections.gap(15),
                opensuite.ui.Sections.text("Delete every file in the folder given, including files Open Suite did not create."),
                opensuite.ui.Sections.gap(5),
                clear);
        JLabel note = opensuite.ui.Sections.caption("Note: Without the sandbox, scanning a hostile website puts your local system at greater risk of compromise");
        p.block("Browser running", SettingsPage.Kind.PROJECT,
                "Whether Open Suite's browser may run without a sandbox, and whether it may use the GPU.",
                () -> { s.setBool("browser.noSandbox", false); s.setBool("browser.gpu", true); },
                SettingsPage.check(s, "browser.noSandbox", false, "Allow Open Suite's browser to run without a sandbox"),
                OptionsPage.indent(note, 17),
                opensuite.ui.Sections.gap(5),
                SettingsPage.check(s, "browser.gpu", true, "Use the GPU"));
        p.block("Browser add-ons", SettingsPage.Kind.USER,
                "Add-ons that come with Open Suite's browser. Each is switched on from its own icon in the browser, and a change here applies the next time the browser starts.",
                () -> { for (opensuite.proxy.BrowserAddons.Addon a : opensuite.proxy.BrowserAddons.ALL) s.setBool(a.settingsKey(), true); },
                SettingsPage.check(s, opensuite.proxy.BrowserAddons.DOM_XSS_TRACER.settingsKey(), true,
                        "Load the " + opensuite.proxy.BrowserAddons.DOM_XSS_TRACER.name() + " add-on (a tab in the browser's developer tools)"));
        p.block("Browser logging", SettingsPage.Kind.PROJECT,
                "With this on, the exchanges between Open Suite and its browser are written to log files in the folder given. Each launch of the browser starts a new pair of files.",
                () -> { s.setBool("browser.log", false); s.set("browser.logFolder", logDef); ((JTextField) log[0]).setText(logDef); },
                SettingsPage.check(s, "browser.log", false, "Log browser communication"),
                opensuite.ui.Sections.gap(5),
                opensuite.ui.Sections.caption("Log folder"),
                SettingsPage.line(22, log[0], 5, log[1]));
        // Open Suite's own browser settings.
        if (existing != null) p.addSection(existing);
        return p;
    }

    private static JButton clearButton(Settings s) {
        JButton b = Ui.button("Clear all", "delete the browser data folder's contents");
        b.addActionListener(e -> {
            java.io.File dir = new java.io.File(s.get("browser.dataFolder", System.getProperty("user.home") + "/.opensuite/browser"));
            if (!dir.isDirectory()) { JOptionPane.showMessageDialog(b, "The browser data folder does not exist.", "Clear all", JOptionPane.INFORMATION_MESSAGE); return; }
            if (JOptionPane.showConfirmDialog(b, "Delete all contents of " + dir + "?", "Clear all", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            try (var walk = java.nio.file.Files.walk(dir.toPath())) {
                walk.sorted(java.util.Comparator.reverseOrder()).filter(pth -> !pth.equals(dir.toPath())).forEach(pth -> pth.toFile().delete());
            } catch (java.io.IOException ex) { JOptionPane.showMessageDialog(b, "Could not clear: " + ex.getMessage()); }
        });
        return b;
    }
}
