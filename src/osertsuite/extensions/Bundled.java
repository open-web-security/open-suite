package osertsuite.extensions;

import osertsuite.core.Debug;
import osertsuite.core.Settings;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The extensions that come with the suite. Each is one of the store's own, built by the project, and is put in place
 * once, as though it had been installed from the Store: it is listed under Installed, it is updated from the Store like
 * any other, and a person who removes it is not given it again.
 */
public final class Bundled {

    private Bundled() {}

    /** The list of what comes with the suite: a line each of id, version, SHA-256 and file name. */
    static final String INDEX = "/osertsuite/extensions/bundled/index.txt";

    /** The setting that says which version of a bundled extension this installation was last given. */
    static String key(String id) {
        return "bundled." + id;
    }

    /** Put in place what comes with this build and the installation has not been given. Called once, as the suite starts. */
    public static void install(ExtensionLoader loader, Settings settings) {
        String index;
        try (InputStream in = Bundled.class.getResourceAsStream(INDEX)) {
            if (in == null) return;   // a build with nothing bundled
            index = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return;
        }
        for (String line : index.split("\n")) {
            String[] part = line.trim().split("\\s+");
            if (part.length != 4 || line.startsWith("#")) continue;
            try (InputStream in = Bundled.class.getResourceAsStream("/osertsuite/extensions/bundled/" + part[3])) {
                if (in == null) continue;
                install(loader, settings, SuiteStore.folder(), part[0], part[1], part[2], in.readAllBytes());
            } catch (IOException | RuntimeException e) {
                Debug.log("bundled extension " + part[0] + " not installed: " + e);
            }
        }
    }

    /**
     * Install one bundled extension, unless this installation has been given this version already, has a later one, or
     * was given an earlier one that the person then removed.
     *
     * @return the file put in place, or null when nothing was installed
     */
    static File install(ExtensionLoader loader, Settings settings, Path folder, String id, String version, String sha256, byte[] jar) throws IOException {
        String given = settings.get(key(id), "");
        if (given.equals(version)) return null;
        LoadedExtension present = null;
        String presentVersion = null;
        for (LoadedExtension x : loader.items()) {
            String[] kept = SuiteStore.kept(x.file, folder);
            if (kept != null && kept[0].equals(id)) { present = x; presentVersion = kept[1]; }
        }
        boolean removed = !given.isEmpty() && present == null;
        boolean upToDate = present != null && !SuiteStore.later(version, presentVersion);
        if (removed || upToDate) {
            settings.set(key(id), version);
            return null;
        }
        if (!SuiteStore.sha256(jar).equals(sha256)) throw new IOException("the file is not the one the build names");
        Files.createDirectories(folder);
        Path place = folder.resolve(id + "-" + version + ".jar"), part = folder.resolve(id + "-" + version + ".jar.part");
        Files.write(part, jar);
        Files.move(part, place, StandardCopyOption.REPLACE_EXISTING);
        if (present != null) loader.remove(present);
        loader.add("Java", place.toFile(), true);
        settings.set(key(id), version);
        return place.toFile();
    }
}
