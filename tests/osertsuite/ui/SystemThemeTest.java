package osertsuite.ui;

import osertsuite.core.Os;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.prefs.Preferences;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;

/** The System choice of theme: what each desktop's answer means, and what choosing it does. */
public final class SystemThemeTest {
    public void run() {
        Harness.suite("system theme");

        Harness.test("Windows: 0 is dark, 1 is light, and so is a value that was never written", () -> {
            String head = "\r\nHKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize\r\n    AppsUseLightTheme    REG_DWORD    ";
            Expect.equal(SystemTheme.windows(head + "0x0\r\n\r\n"), Boolean.TRUE, "dark");
            Expect.equal(SystemTheme.windows(head + "0x1\r\n\r\n"), Boolean.FALSE, "light");
            Expect.equal(SystemTheme.windows(""), Boolean.FALSE, "never written, which the command ends in an error for: light");
            Expect.isTrue(SystemTheme.windows(null) == null, "no answer at all");
        });

        if (Os.WINDOWS) Harness.test("Windows: the registry command is the system's own, by its full path", () -> {
            java.nio.file.Path reg = java.nio.file.Path.of(SystemTheme.reg());
            Expect.isTrue(reg.isAbsolute() && java.nio.file.Files.isRegularFile(reg), "there, and not looked for by name: " + reg);
            Expect.isTrue(SystemTheme.ask(SystemTheme.reg(), "query", "HKCU\\Software").contains("HKEY_CURRENT_USER"), "and it answers");
            Expect.equal(SystemTheme.ask(SystemTheme.reg(), "query", "HKCU\\Software", "/v", "osertsuite-no-such-value"), "", "a value that is not there ends in an error, with nothing said");
        });

        Harness.test("macOS: Dark is dark, and the setting is absent for light", () -> {
            Expect.equal(SystemTheme.mac("Dark\n"), Boolean.TRUE, "dark");
            Expect.equal(SystemTheme.mac(""), Boolean.FALSE, "absent, which the command ends in an error for: light");
            Expect.isTrue(SystemTheme.mac(null) == null, "no answer at all");
        });

        Harness.test("Linux: the portal, GNOME's setting and the GTK theme's name", () -> {
            Expect.equal(SystemTheme.portal("(<<uint32 1>>,)\n"), Boolean.TRUE, "portal: dark");
            Expect.equal(SystemTheme.portal("(<<uint32 2>>,)\n"), Boolean.FALSE, "portal: light");
            Expect.isTrue(SystemTheme.portal("(<<uint32 0>>,)\n") == null && SystemTheme.portal(null) == null, "portal: no preference, or no portal");
            Expect.equal(SystemTheme.gnome("'prefer-dark'\n"), Boolean.TRUE, "GNOME: dark");
            Expect.equal(SystemTheme.gnome("'prefer-light'\n"), Boolean.FALSE, "GNOME: light");
            Expect.isTrue(SystemTheme.gnome("'default'\n") == null, "GNOME: no preference");
            Expect.equal(SystemTheme.gtk("'Adwaita-dark'\n"), Boolean.TRUE, "a dark theme");
            Expect.equal(SystemTheme.gtk("'Mint-Y-Dark-Aqua'\n"), Boolean.TRUE, "a dark theme with a colour after it");
            Expect.equal(SystemTheme.gtk("'Adwaita'\n"), Boolean.FALSE, "a light theme");
            Expect.equal(SystemTheme.gtk("'Darkish'\n"), Boolean.FALSE, "a name that only begins like it");
        });

        Harness.test("Xfce: the theme in use decides, not the default GNOME's setting answers with", () -> {
            Expect.equal(SystemTheme.named("Greybird-dark", () -> "'Adwaita'\n"), Boolean.TRUE, "dark in use, a light default");
            Expect.equal(SystemTheme.named("Greybird", () -> "'Adwaita-dark'\n"), Boolean.FALSE, "light in use, a dark default");
            Expect.equal(SystemTheme.named(null, () -> "'Adwaita-dark'\n"), Boolean.TRUE, "no name given out: GNOME's setting");
            Expect.isTrue(SystemTheme.named(null, () -> null) == null, "neither");
        });

        Harness.test("a command that is not there says nothing", () ->
                Expect.isTrue(SystemTheme.ask("osertsuite-no-such-command") == null, "no answer, and no exception"));

        Harness.test("a command that ends in an error is told from one that is not there", () ->
                Expect.equal(SystemTheme.ask(java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString(), "--no-such-option"), "", "it ran, and had nothing to say"));

        Harness.test("a desktop that does not say is taken as dark", () -> {
            Expect.isTrue(SystemTheme.orDark(null), "not said: dark");
            Expect.isTrue(SystemTheme.orDark(Boolean.TRUE) && !SystemTheme.orDark(Boolean.FALSE), "said: as it is");
        });

        Harness.test("a saved choice is light, dark or system, and system when it is none of them", () -> {
            Expect.equal(Theme.theme("system"), "system", "system");
            Expect.equal(Theme.theme("DARK"), "dark", "dark, in any case");
            Expect.equal(Theme.theme("light"), "light", "light");
            Expect.equal(Theme.theme("mauve"), "system", "anything else");
            Expect.equal(Theme.theme(null), "system", "nothing saved");
            Expect.isTrue(Theme.isDark("dark") && !Theme.isDark("light"), "the two that ask nobody");
        });

        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        Harness.test("System is what is chosen at first, a choice is kept, and nothing restarts when the look stays the same", () -> {
            Preferences prefs = Preferences.userRoot().node("osertsuite.v1");
            String before = prefs.get("ui.theme", null);
            boolean wasDark = Theme.dark;
            String pinned = System.clearProperty("osertsuite.theme");   // the test run's own, which would win over what is saved
            try {
                SwingUtilities.invokeAndWait(() -> {
                    prefs.remove("ui.theme");
                    SuiteContext ctx = new SuiteContext();
                    osertsuite.ui.settings.SettingsPage page = osertsuite.ui.settings.InterfacePages.display(ctx, new javax.swing.JPanel());
                    JRadioButton system = radio(page, "System"), light = radio(page, "Light");
                    Expect.isTrue(system != null && system.isSelected(), "chosen when nothing was saved");
                    Theme.dark = false;   // as though the light look were showing
                    light.setSelected(true);
                    Expect.equal(prefs.get("ui.theme", ""), "light", "another choice is kept");
                    Theme.dark = SystemTheme.dark();   // as though the desktop's own look were showing
                    system.setSelected(true);
                    Expect.equal(prefs.get("ui.theme", ""), "system", "kept for the next start");
                    Expect.equal(ctx.settings().get("ui.theme", ""), "system", "and in the settings");
                    Expect.isTrue(radio(osertsuite.ui.settings.InterfacePages.display(ctx, new javax.swing.JPanel()), "System").isSelected(), "shown as chosen when the page is opened again");
                });
            } catch (Exception e) { throw new RuntimeException(String.valueOf(e.getCause() == null ? e : e.getCause()), e); }
            finally {
                Theme.dark = wasDark;
                if (pinned != null) System.setProperty("osertsuite.theme", pinned);
                if (before == null) { prefs.remove("ui.theme"); new Settings().remove("ui.theme"); } else { prefs.put("ui.theme", before); new Settings().set("ui.theme", before); }
            }
        });
    }

    private static JRadioButton radio(java.awt.Container in, String text) {
        for (java.awt.Component c : in.getComponents()) {
            if (c instanceof JRadioButton r && text.equals(r.getText())) return r;
            if (c instanceof java.awt.Container k) { JRadioButton r = radio(k, text); if (r != null) return r; }
        }
        return null;
    }
}
