package opensuite.proxy;

import opensuite.core.Debug;
import opensuite.core.Settings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The add-ons that ship with Open Suite's browser. They are files in the jar; the browser loads an add-on from a folder, so each is
 * written out to one (a folder of the add-on's own name, so its identity in the browser does not change from one version to the next,
 * and a changed file is put right) and the browser is started with a flag naming it. Only the browser the tester drives by hand loads them, not the one that crawls.
 */
public final class BrowserAddons {

    private BrowserAddons() {}

    /** One add-on: the folder it is under in the jar, what the user calls it, and every file it is made of. */
    public record Addon(String id, String name, String settingsKey, List<String> files) {
        public Addon { files = List.copyOf(files); }
    }

    /** Shows where text put into a page reaches the places that run it, in a tab of the browser's developer tools. */
    public static final Addon DOM_XSS_TRACER = new Addon("dom-xss-tracer", "DOM XSS tracer", "browser.addon.domXssTracer", List.of(
            "manifest.json", "background.js", "relay.js", "hook.js", "devtools.html", "devtools.js", "panel.html", "panel.js", "panel.css"));

    /** Every add-on, in the order the settings list them. */
    public static final List<Addon> ALL = List.of(DOM_XSS_TRACER);

    /** Where the add-ons are written: beside the browser's other files, apart from its profile, which the user may place anywhere or have thrown away. */
    public static Path defaultFolder() { return Path.of(System.getProperty("user.home", "."), ".opensuite", "browser-addons"); }

    /** Whether the user has this add-on loaded when the browser starts (it is until they say otherwise). */
    public static boolean enabled(Settings s, Addon a) { return s == null || s.getBool(a.settingsKey(), true); }

    /** The flags that load the add-ons the settings have on; one that cannot be written out is left out, and the reason is logged. */
    public static List<String> flags(Settings s) { return flags(s, defaultFolder()); }

    static List<String> flags(Settings s, Path folder) {
        List<String> loaded = new ArrayList<>();
        for (Addon a : ALL) {
            if (!enabled(s, a)) continue;
            try {
                loaded.add(install(a, usable(folder)).toAbsolutePath().toString());
            } catch (IOException e) {
                Debug.log("browser add-on " + a.name() + " not loaded: " + e);
            }
        }
        return loaded.isEmpty() ? List.of() : List.of("--load-extension=" + String.join(",", loaded));
    }

    /**
     * The folder to write add-ons to. The browser's flag takes a comma-separated list, so a path with a comma in it would be
     * split: a home folder named that way has the add-ons written under the temporary folder instead.
     */
    private static Path usable(Path folder) throws IOException {
        if (folder.toAbsolutePath().toString().indexOf(',') < 0) return folder;
        Path fallback = Path.of(System.getProperty("java.io.tmpdir", "."), "opensuite-browser-addons");
        if (fallback.toAbsolutePath().toString().indexOf(',') >= 0) throw new IOException("no folder without a comma in its name to write to");
        return fallback;
    }

    /**
     * Write the add-on's files to its folder under {@code root} and return that folder. The folder has the add-on's own name and no
     * more, so the browser sees one add-on with one identity from one version of Open Suite to the next, and keeps what the add-on
     * stored (whether it is on). Files already there and identical are left; one that differs or is missing is written again, so a
     * folder that was altered is put right; a file that is not the add-on's is removed.
     */
    public static Path install(Addon a, Path root) throws IOException {
        Path folder = root.resolve(a.id());
        Files.createDirectories(folder);
        for (String name : a.files()) {
            byte[] content = read(a, name);
            Path file = folder.resolve(name);
            // A link put where a file belongs would send the write somewhere else.
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.delete(file);
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && java.util.Arrays.equals(Files.readAllBytes(file), content)) continue;
            // Written whole beside it and moved into place, so a browser starting at the same moment never reads half a file.
            Path temp = Files.createTempFile(folder, ".addon", ".tmp");
            try {
                Files.write(temp, content);
                Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        try (var children = Files.newDirectoryStream(folder)) {
            for (Path p : children) {
                if (!a.files().contains(p.getFileName().toString()) && !p.getFileName().toString().startsWith(".addon")) {
                    if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue;   // never reached into
                    Files.delete(p);
                }
            }
        }
        return folder;
    }

    private static byte[] read(Addon a, String name) throws IOException {
        try (InputStream in = BrowserAddons.class.getResourceAsStream("addons/" + a.id() + "/" + name)) {
            if (in == null) throw new IOException("the add-on's file " + name + " is not in the application");
            return in.readAllBytes();
        }
    }
}
