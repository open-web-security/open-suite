package osertsuite.extensions;


import osertsuite.i18n.I18n;
import osertsuite.core.Settings;
import osertsuite.ui.OptionsPage;
import osertsuite.ui.Sections;
import osertsuite.ui.Ui;

import javax.swing.*;
import java.awt.*;

/**
 * Settings > Extensions > Core extension settings: startup and load behaviour,
 * and where the Java, Python and Ruby runtimes for extensions live.
 */
public final class CoreExtensionSettingsPanel extends OptionsPage {

    public CoreExtensionSettingsPanel(Settings s) {
        JCheckBox reload = bind(s, ExtensionLoader.RELOAD_ON_STARTUP, true, "Automatically reload extensions on startup");
        JCheckBox update = bind(s, "ext.updateOnStartup", true, "Automatically update installed extensions on startup");
        section("Startup behavior",
                Ui.note(I18n.t("What OSERT Suite does with your extensions when it starts.")),
                reload, update);

        JCheckBox hide = bind(s, "ext.hideReloadDialog", true, "Hide dialog on reload");
        section("Load behavior",
                Ui.note(I18n.t("Whether reloading an extension shows the Load extension dialog.")),
                hide, Sections.gap(0));

        // A caption over each path, the field and its button on the line beneath. The page puts 5px between
        // every two parts, so the empty gap that closes a section adds 5px there.
        section("Java environment",
                Ui.note(I18n.t("The environment that extensions written in Java run in.")),
                captioned("Folder for loading library JAR files (optional):", pathRow(s, ExtensionLoader.JAVA_LIBS, true, 709)), Sections.gap(0));

        section("Python environment",
                Ui.note(I18n.t("The environment that extensions written in Python run in. "
                      + "Python extensions need Jython, a Python interpreter written in Java, which you download separately.")),
                captioned("Location of Jython standalone JAR file:", pathRow(s, "ext.jython", false, 363)),
                Sections.gap(10),
                captioned("Folder for loading modules (optional):", pathRow(s, "ext.pythonModules", true, 363)), Sections.gap(0));

        section("Ruby environment",
                Ui.note(I18n.t("The environment that extensions written in Ruby run in. "
                      + "Ruby extensions need JRuby, a Ruby interpreter written in Java, which you download separately.")),
                captioned("Location of JRuby JAR file:", pathRow(s, "ext.jruby", false, 363)), Sections.gap(0));
    }

    private static JCheckBox bind(Settings s, String key, boolean def, String text) {
        JCheckBox c = Ui.check(I18n.t(text), s.getBool(key, def));
        c.addItemListener(e -> s.setBool(key, c.isSelected()));
        return c;
    }

    /** A caption directly above its row, as one part of the page. */
    private static JPanel captioned(String caption, JComponent row) {
        JLabel l = Sections.caption(osertsuite.i18n.I18n.t(caption));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.add(l);
        p.add(Box.createVerticalStrut(5));
                p.add(row);
        return p;
    }

    /** A path field of the given width (at the smallest font) with its chooser button beside it. */
    private static JPanel pathRow(Settings s, String key, boolean folder, int width) {
        JComponent[] parts = osertsuite.ui.settings.SettingsPage.path(s, key, "", folder, folder ? "Select folder ..." : "Select file ...", width);
        return osertsuite.ui.settings.SettingsPage.line(22, parts[0], 5, parts[1]);
    }
}
