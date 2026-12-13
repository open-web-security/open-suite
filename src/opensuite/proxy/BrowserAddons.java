package opensuite.proxy;

import opensuite.core.Debug;
import opensuite.core.Settings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The add-ons that ship with Open Suite's browser. They are files in the jar; the browser loads an add-on from a folder, so each is
 * written out to one (a folder named for its content, so an older version is never used and a changed file is put right) and the
 * browser is started with a flag naming it. Only the browser the tester drives by hand loads them, not the one that crawls.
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
                String path = install(a, folder).toAbsolutePath().toString();
                // The flag takes a comma-separated list: a comma in the path would split it.
                if (path.indexOf(',') >= 0) throw new IOException("the folder " + path + " has a comma in its name");
                loaded.add(path);
            } catch (IOException e) {
                Debug.log("browser add-on " + a.name() + " not loaded: " + e);
            }
        }
        return loaded.isEmpty() ? List.of() : List.of("--load-extension=" + String.join(",", loaded));
    }

    /**
     * Write the add-on's files under {@code root}, in a folder named for its content, and return that folder. Files already there
     * and identical are left; one that differs, or is missing, is written again, so a folder that was altered is put right. Folders of
     * earlier versions of the add-on are removed.
     */
    public static Path install(Addon a, Path root) throws IOException {
        Map<String, byte[]> content = new TreeMap<>();
        for (String name : a.files()) content.put(name, read(a, name));
        Path folder = root.resolve(a.id() + "-" + fingerprint(content));
        Files.createDirectories(folder);
        for (Map.Entry<String, byte[]> e : content.entrySet()) {
            Path file = folder.resolve(e.getKey());
            // A link put where a file belongs would send the write somewhere else.
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.delete(file);
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && java.util.Arrays.equals(Files.readAllBytes(file), e.getValue())) continue;
            Path temp = Files.createTempFile(folder, ".addon", ".tmp");
            try {
                Files.write(temp, e.getValue());
                Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        removeOlder(a, root, folder);
        return folder;
    }

    private static byte[] read(Addon a, String name) throws IOException {
        try (InputStream in = BrowserAddons.class.getResourceAsStream("addons/" + a.id() + "/" + name)) {
            if (in == null) throw new IOException("the add-on's file " + name + " is not in the application");
            return in.readAllBytes();
        }
    }

    /** A short name for the whole content: the same files always give the same one. */
    private static String fingerprint(Map<String, byte[]> content) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Map.Entry<String, byte[]> e : content.entrySet()) {
                sha.update(e.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                sha.update((byte) 0);
                sha.update(e.getValue());
                sha.update((byte) 0);
            }
            return HexFormat.of().formatHex(sha.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);   // every JDK has SHA-256
        }
    }

    private static void removeOlder(Addon a, Path root, Path keep) {
        try (var children = Files.newDirectoryStream(root, a.id() + "-*")) {
            for (Path p : children) {
                if (p.equals(keep) || Files.isSymbolicLink(p)) continue;
                try (var walk = Files.walk(p)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
                }
            }
        } catch (IOException e) {
            Debug.log("old versions of browser add-on " + a.name() + " not removed: " + e);   // harmless: they are not loaded
        }
    }
}
