package osertsuite.ui;

import osertsuite.core.Debug;
import osertsuite.core.Os;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether the desktop is set to a dark appearance, for the System choice of Settings > User interface > Display > Theme.
 *
 * <p>Java does not say, so each system is asked with the command it comes with: the registry on Windows, the defaults on
 * macOS, and on Linux the desktop portal, then GNOME's own setting, then the name of the theme in use. A command that is
 * missing or does not answer in time says nothing, and a desktop that says nothing is taken as dark.
 */
final class SystemTheme {
    private SystemTheme() {}

    /** How long one command may take: the answer is waited for before the first window. */
    private static final long WAIT_MS = 1500;

    private static final Pattern PORTAL = Pattern.compile("uint32\\s+(\\d+)");
    private static final Pattern REGISTRY = Pattern.compile("AppsUseLightTheme\\s+REG_DWORD\\s+0x([0-9a-fA-F]+)");

    /** Whether the desktop asks for a dark appearance now, or does not say. */
    static boolean dark() {
        Boolean said = Os.WINDOWS ? windows(ask(reg(), "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme"))
                : Os.MAC ? mac(ask("defaults", "read", "-g", "AppleInterfaceStyle"))
                : linux();
        Debug.log("the desktop's appearance: " + (said == null ? "not said" : said ? "dark" : "light"));
        return orDark(said);
    }

    /** What is shown for an answer: dark when there is none. */
    static boolean orDark(Boolean said) { return said == null || said; }

    /** The registry command by its full path: by name alone, Windows would first run a reg.exe lying in the folder the suite was started from. */
    static String reg() { return System.getenv("SystemRoot") + "\\System32\\reg.exe"; }

    private static Boolean linux() {
        Boolean said = portal(ask("gdbus", "call", "--session", "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", "/org/freedesktop/portal/desktop", "--method", "org.freedesktop.portal.Settings.Read",
                "org.freedesktop.appearance", "color-scheme"));
        if (said != null) return said;
        String scheme = ask("gsettings", "get", "org.gnome.desktop.interface", "color-scheme");
        said = gnome(scheme);
        // A gsettings that is missing or did not answer is not asked again: the first window waits for this.
        return said != null ? said : named(shownTheme(), () -> scheme == null ? null : ask("gsettings", "get", "org.gnome.desktop.interface", "gtk-theme"));
    }

    /** The theme's name as the desktop gives it to every X application (XSETTINGS), which Java reads; null when it gives none. */
    private static String shownTheme() {
        try { return java.awt.Toolkit.getDefaultToolkit().getDesktopProperty("gnome.Net/ThemeName") instanceof String s ? s : null; }
        catch (java.awt.AWTError e) { return null; }
    }

    /**
     * By the name of the theme: the one the desktop gives out, and GNOME's setting only when there is none. Xfce and others keep
     * their theme elsewhere, and there GNOME's setting, where it is installed, still answers with a default that is not in use.
     */
    static Boolean named(String shown, java.util.function.Supplier<String> gnomeSetting) {
        Boolean said = gtk(shown);
        return said != null ? said : gtk(gnomeSetting.get());
    }

    // ---- what each answer means: true dark, false light, null when it does not say ----

    /** Windows: the value is 0 when applications are to be dark. Where it was never written the command ends in an error, and Windows shows light. */
    static Boolean windows(String out) {
        if (out == null) return null;
        Matcher m = REGISTRY.matcher(out);
        return m.find() && m.group(1).matches("0+");
    }

    /** macOS: "Dark", or an error and no text when the setting is absent, which is how light is kept: that is an answer too. */
    static Boolean mac(String out) {
        return out == null ? null : out.trim().equalsIgnoreCase("dark");
    }

    /** The desktop portal: 1 asks for dark, 2 for light, and 0 has no preference. */
    static Boolean portal(String out) {
        Matcher m = PORTAL.matcher(out == null ? "" : out);
        if (!m.find()) return null;
        return switch (m.group(1)) { case "1" -> Boolean.TRUE; case "2" -> Boolean.FALSE; default -> null; };
    }

    /** GNOME: 'prefer-dark' or 'prefer-light'; 'default' has no preference. */
    static Boolean gnome(String out) {
        String s = out == null ? "" : out.toLowerCase(Locale.ROOT);
        return s.contains("prefer-dark") ? Boolean.TRUE : s.contains("prefer-light") ? Boolean.FALSE : null;
    }

    /** A desktop older than that setting: a dark GTK theme says so in its name ('Adwaita-dark', 'Mint-Y-Dark-Aqua'). */
    static Boolean gtk(String out) {
        if (out == null || out.isBlank()) return null;
        return Pattern.compile("(?i)(^|[^a-z])dark([^a-z]|$)").matcher(out).find();
    }

    /** What a command prints, "" when it ends in an error, or null when it is missing or takes too long. */
    static String ask(String... command) {
        Process p = null;
        try {
            p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.getOutputStream().close();
            // The answer is one line, far less than a pipe holds, so the command can end before it is read.
            if (!p.waitFor(WAIT_MS, TimeUnit.MILLISECONDS)) return null;
            if (p.exitValue() != 0) return "";
            return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            return null;   // no such command here
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (p != null) p.destroyForcibly();
        }
    }
}
