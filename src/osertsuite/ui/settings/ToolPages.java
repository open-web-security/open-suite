package osertsuite.ui.settings;


import osertsuite.i18n.I18n;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.ui.OptionsPage;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.Dimension;

/** Settings > Tools pages that no tool owns: Comparer, and the browser's data / running / logging blocks. */
public final class ToolPages {
    private ToolPages() {}

    public static final String COMPARER_SYNC = "comparer.syncViews";

    public static SettingsPage comparer(SuiteContext ctx) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        p.block(I18n.t("Sync Comparer results view"), SettingsPage.Kind.USER,
                I18n.t("Whether the two panes of a new Comparer results window scroll together."),
                () -> s.setBool(COMPARER_SYNC, false),
                SettingsPage.check(s, COMPARER_SYNC, false, I18n.t("Sync views in new Comparer results windows")));
        return p;
    }

    public static SettingsPage browser(SuiteContext ctx, JComponent existing) {
        Settings s = ctx.settings();
        SettingsPage p = new SettingsPage();
        String def = osertsuite.proxy.BrowserFlags.defaultDataFolder(), logDef = osertsuite.proxy.BrowserFlags.defaultLogFolder();
        JComponent[] data = SettingsPage.path(s, "browser.dataFolder", def, true, I18n.t("Select folder ..."), 364);
        JComponent[] log = SettingsPage.path(s, "browser.logFolder", logDef, true, I18n.t("Select folder ..."), 364);
        for (JComponent[] row : new JComponent[][]{data, log}) Ui.sized(row[1], 124);
        JButton clear = clearButton(s);
        Ui.sized(clear, 87);
        p.block(I18n.t("Browser data"), SettingsPage.Kind.USER,
                I18n.t("Whether the settings and history of OSERT Suite's browser are stored. With this off nothing new is stored, but what was stored before is kept."),
                () -> { s.setBool("browser.storeData", true); s.set("browser.dataFolder", def); ((JTextField) data[0]).setText(def); },
                SettingsPage.check(s, "browser.storeData", true, I18n.t("Store browser data")),
                osertsuite.ui.Sections.gap(5),
                osertsuite.ui.Sections.caption(I18n.t("Browser data folder (we recommend using a dedicated folder)")),
                SettingsPage.line(22, data[0], 5, data[1]),
                osertsuite.ui.Sections.gap(15),
                osertsuite.ui.Sections.text(I18n.t("Delete every file in the folder given, including files OSERT Suite did not create.")),
                osertsuite.ui.Sections.gap(5),
                clear);
        JLabel note = osertsuite.ui.Sections.caption(I18n.t("Note: Without the sandbox, scanning a hostile website puts your local system at greater risk of compromise"));
        p.block(I18n.t("Browser running"), SettingsPage.Kind.PROJECT,
                I18n.t("Whether OSERT Suite's browser may run without a sandbox, and whether it may use the GPU."),
                () -> { s.setBool("browser.noSandbox", false); s.setBool("browser.gpu", true); },
                SettingsPage.check(s, "browser.noSandbox", false, I18n.t("Allow OSERT Suite's browser to run without a sandbox")),
                OptionsPage.indent(note, 17),
                osertsuite.ui.Sections.gap(5),
                SettingsPage.check(s, "browser.gpu", true, I18n.t("Use the GPU")));
        p.block(I18n.t("Browser logging"), SettingsPage.Kind.PROJECT,
                I18n.t("With this on, the exchanges between OSERT Suite and its browser are written to log files in the folder given. Each launch of the browser starts a new pair of files."),
                () -> { s.setBool("browser.log", false); s.set("browser.logFolder", logDef); ((JTextField) log[0]).setText(logDef); },
                SettingsPage.check(s, "browser.log", false, I18n.t("Log browser communication")),
                osertsuite.ui.Sections.gap(5),
                osertsuite.ui.Sections.caption(I18n.t("Log folder")),
                SettingsPage.line(22, log[0], 5, log[1]));
        // OSERT Suite's own browser settings.
        if (existing != null) p.addSection(existing);
        return p;
    }

    private static JButton clearButton(Settings s) {
        JButton b = Ui.button(I18n.t("Clear all"), I18n.t("delete the browser data folder's contents"));
        b.addActionListener(e -> {
            java.io.File dir = new java.io.File(s.get("browser.dataFolder", System.getProperty("user.home") + "/.osertsuite/browser"));
            if (!dir.isDirectory()) { JOptionPane.showMessageDialog(b, I18n.t("The browser data folder does not exist."), I18n.t("Clear all"), JOptionPane.INFORMATION_MESSAGE); return; }
            if (JOptionPane.showConfirmDialog(b, I18n.t("Delete all contents of {0}?", dir), I18n.t("Clear all"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            try (var walk = java.nio.file.Files.walk(dir.toPath())) {
                walk.sorted(java.util.Comparator.reverseOrder()).filter(pth -> !pth.equals(dir.toPath())).forEach(pth -> pth.toFile().delete());
            } catch (java.io.IOException ex) { JOptionPane.showMessageDialog(b, I18n.t("Could not clear: {0}", ex.getMessage())); }
        });
        return b;
    }
}
