package osertsuite.extensions;

import osertsuite.core.Bytes;
import osertsuite.core.HttpClient;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.JsonValue;
import osertsuite.core.PrivateFiles;
import osertsuite.core.ReleaseCheck;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The project's own extension store. Its catalogue is one small file the project signs with its release key;
 * every extension it lists was built by the project from source the project keeps, and is named by the
 * SHA-256 of its jar. Nothing is believed before the signature holds, and no jar is kept unless its bytes
 * are the ones the catalogue names.
 *
 * <p>What this guards against, after the design of The Update Framework: a catalogue or a jar changed on
 * the way or at the site (signature, checksum), an older catalogue offered again (the serial number never
 * goes back), a jar swapped for a larger one (the size is named), and a catalogue that points somewhere
 * else (every file lives under the store's own releases).
 */
public final class SuiteStore {
    private SuiteStore() {}

    /** Where the catalogue and its signature are read from. */
    public static final String HOME = "https://raw.githubusercontent.com/osert-org/osert-extensions/main/";
    /** Every extension's jar is a file of one of the store's own releases. */
    public static final String FILES = "https://github.com/osert-org/osert-extensions/releases/download/";
    /** The store's page, for a link. */
    public static final String PAGE = "https://github.com/osert-org/osert-extensions";

    static final int MOST_CATALOGUE = 1 << 20;
    static final long MOST_JAR = 64L << 20;
    static final int MOST_EXTENSIONS = 2000;

    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,59}");
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,6}(\\.[0-9]{1,6}){0,3}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FILE_PART = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");

    /** One extension of the store. Texts are as the catalogue gives them; a missing one is empty. */
    public record Item(String id, String name, String authors, String description, String version, String licence,
                       String updated, String url, String sha256, long size, String source) {
        /** The name its jar is kept under. */
        public String fileName() { return id + "-" + version + ".jar"; }
    }

    /** A catalogue that held: its serial number, which only ever rises, and its extensions. */
    public record Listing(long serial, List<Item> items) {}

    /**
     * The catalogue a signed file holds. The signature is checked first, over the bytes exactly as they came.
     *
     * @param leastSerial the highest serial number seen before; an older catalogue is refused
     * @param files       the address every jar must be under
     * @throws IllegalArgumentException with the reason
     */
    public static Listing read(byte[] text, byte[] signature, PublicKey key, long leastSerial, String files) {
        if (text == null || signature == null) throw new IllegalArgumentException("a file is missing");
        if (text.length > MOST_CATALOGUE || signature.length > 4096) throw new IllegalArgumentException("a file is larger than a catalogue's");
        byte[] sig;
        try {
            sig = Base64.getDecoder().decode(new String(signature, StandardCharsets.ISO_8859_1).trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("the signature is not Base64");
        }
        boolean holds;
        try {
            Signature check = Signature.getInstance("Ed25519");
            check.initVerify(key);
            check.update(text);
            holds = check.verify(sig);
        } catch (GeneralSecurityException e) {
            holds = false;
        }
        if (!holds) throw new IllegalArgumentException("the signature is not the project's");

        JsonValue root;
        try {
            root = JsonValue.parse(new String(text, StandardCharsets.UTF_8), true);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("the catalogue cannot be read");
        }
        if (root == null || !root.isObject()) throw new IllegalArgumentException("the catalogue cannot be read");
        if (!"osert-extensions".equals(text(root, "store"))) throw new IllegalArgumentException("the file is not the store's catalogue");
        JsonValue serialValue = root.get("serial");
        if (serialValue == null || !serialValue.isNumber()) throw new IllegalArgumentException("the catalogue has no serial number");
        long serial = serialValue.asLong();
        if (serial < 1) throw new IllegalArgumentException("the catalogue has no serial number");
        if (serial < leastSerial) throw new IllegalArgumentException("the catalogue is older than the one seen before");
        JsonValue list = root.get("extensions");
        if (list == null || !list.isArray()) throw new IllegalArgumentException("the catalogue lists no extensions");
        List<JsonValue> entries = list.asArray();
        if (entries.size() > MOST_EXTENSIONS) throw new IllegalArgumentException("the catalogue is longer than a catalogue's");
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonValue e : entries) {
            if (e == null || !e.isObject()) throw new IllegalArgumentException("an entry of the catalogue cannot be read");
            String id = text(e, "id"), version = text(e, "version"), url = text(e, "url"), sha = text(e, "sha256");
            if (!ID.matcher(id).matches()) throw new IllegalArgumentException("an entry has no usable id");
            if (!seen.add(id)) throw new IllegalArgumentException("the catalogue lists " + id + " twice");
            if (!VERSION.matcher(version).matches()) throw new IllegalArgumentException(id + " has no usable version");
            if (!SHA256.matcher(sha).matches()) throw new IllegalArgumentException(id + " has no checksum");
            if (!underFiles(url, files)) throw new IllegalArgumentException(id + " is not a file of the store's own releases");
            JsonValue sizeValue = e.get("size");
            long size = sizeValue != null && sizeValue.isNumber() ? sizeValue.asLong() : -1;
            if (size < 1 || size > MOST_JAR) throw new IllegalArgumentException(id + " has no usable size");
            String name = text(e, "name");
            items.add(new Item(id, name.isBlank() ? id : name, text(e, "authors"), text(e, "description"), version,
                    text(e, "licence"), text(e, "updated"), url, sha, size, text(e, "source")));
        }
        return new Listing(serial, java.util.Collections.unmodifiableList(items));
    }

    /** Whether the address is a file two folders below the store's releases: a release, then a file, and nothing that climbs out. */
    static boolean underFiles(String url, String files) {
        if (url == null || files == null || !url.startsWith(files)) return false;
        String[] parts = url.substring(files.length()).split("/", -1);
        if (parts.length != 2) return false;
        for (String p : parts) if (!FILE_PART.matcher(p).matches() || p.contains("..")) return false;
        return true;
    }

    private static String text(JsonValue object, String key) {
        JsonValue v = object.get(key);
        if (v == null || !v.isString()) return "";
        String s = v.asString();
        return s == null ? "" : s.length() > 4000 ? s.substring(0, 4000) : s;
    }

    /** The store's catalogue as it is now, from the store's own address. */
    public static Listing fetch(long leastSerial) {
        return fetch(HOME, FILES, ReleaseCheck.projectKey(), leastSerial);
    }

    static Listing fetch(String home, String files, PublicKey key, long leastSerial) {
        byte[] text = get(home + "catalogue.json", MOST_CATALOGUE);
        byte[] signature = get(home + "catalogue.json.sig", 4096);
        return read(text, signature, key, leastSerial, files);
    }

    /** Where the store's jars are kept: a folder of the suite's own, apart from jars the user loads by hand. */
    public static Path folder() {
        Path given = folderForTests;
        return given != null ? given : Path.of(System.getProperty("user.home", "."), ".osertsuite", "store-extensions");
    }

    /** A test keeps the store's jars in a folder of its own. */
    static volatile Path folderForTests;

    /**
     * An extension has been taken off the Installed list: if its jar is one the store kept, and no other row
     * of the list uses it, the file goes too. Only ever a file of the store's own folder; a jar the user
     * loaded by hand is never touched.
     */
    static void removed(File file, java.util.Collection<File> stillListed) {
        if (kept(file, folder()) == null) return;
        for (File other : stillListed) if (other.getAbsoluteFile().equals(file.getAbsoluteFile())) return;
        try { Files.deleteIfExists(file.toPath()); } catch (IOException ignore) { /* left where it is, unused */ }
    }

    /**
     * Download an extension's jar and keep it only if it is the one the catalogue names: its size and its
     * SHA-256 are both checked before the file takes its place.
     *
     * @throws IOException with the reason, and nothing is left behind
     */
    public static File download(Item item, Path folder) throws IOException {
        byte[] jar;
        try {
            jar = get(item.url(), item.size());
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage());
        }
        return keep(item, jar, folder);
    }

    /** Check the bytes against the catalogue's entry and put them in place. */
    static File keep(Item item, byte[] jar, Path folder) throws IOException {
        if (jar.length != item.size()) throw new IOException("the file is not the size the catalogue names");
        if (!sha256(jar).equals(item.sha256())) throw new IOException("the file is not the one the catalogue names");
        Files.createDirectories(folder);
        Path part = folder.resolve(item.fileName() + ".part"), place = folder.resolve(item.fileName());
        PrivateFiles.writeBytes(part, jar);
        try {
            Files.move(part, place, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            try { Files.deleteIfExists(part); } catch (IOException ignore) {}
            throw e;
        }
        return place.toFile();
    }

    /** The id and version a kept jar's name gives, or null when the file is not one of the store's. */
    static String[] kept(File file, Path folder) {
        if (file == null) return null;
        Path parent = file.toPath().toAbsolutePath().normalize().getParent();
        if (parent == null || !parent.equals(folder.toAbsolutePath().normalize())) return null;
        String n = file.getName();
        if (!n.endsWith(".jar")) return null;
        n = n.substring(0, n.length() - 4);
        int dash = n.lastIndexOf('-');
        if (dash < 1) return null;
        String id = n.substring(0, dash), version = n.substring(dash + 1);
        return ID.matcher(id).matches() && VERSION.matcher(version).matches() ? new String[] { id, version } : null;
    }

    /** Whether the first version is later than the second, part by part. */
    public static boolean later(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? Long.parseLong(x[i]) : 0, q = i < y.length ? Long.parseLong(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    static String sha256(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One file by GET, following the site's redirects to where it keeps its files, and no larger than named. */
    private static byte[] get(String url, long most) {
        HttpService service = HttpService.parse(url);
        if (service == null) throw new IllegalArgumentException("not an address: " + url);
        java.net.URI at = java.net.URI.create(url);
        String path = at.getRawPath() == null || at.getRawPath().isEmpty() ? "/" : at.getRawPath();
        if (at.getRawQuery() != null) path += "?" + at.getRawQuery();
        boolean usual = service.port() == (service.secure() ? 443 : 80);
        HttpMessage request = new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: " + service.host() + (usual ? "" : ":" + service.port())
                + "\r\nUser-Agent: OSERTSuite\r\nAccept: */*\r\nConnection: close\r\n\r\n"));
        HttpClient.Options options = new HttpClient.Options();
        options.followRedirects = true;
        options.maxRedirects = 5;
        options.handlers = false;       // the suite's own errand, not the tester's traffic
        options.platformAuth = false;   // no saved credentials are offered to it
        options.keepAlive = false;
        options.connectTimeoutMs = 10_000;
        options.readTimeoutMs = 60_000;
        HttpClient.Result result = new HttpClient().send(service, request, options);
        if (result == null || !result.ok()) {
            String why = result == null || result.error.isEmpty() ? "no answer" : result.error;
            throw new IllegalArgumentException("the store could not be reached (" + why + ")");
        }
        int status = result.response.statusCode();
        if (status != 200) throw new IllegalArgumentException("the store answered " + status);
        byte[] body = result.response.body();
        if (body.length > most) throw new IllegalArgumentException("a file is larger than the catalogue names");
        return body;
    }
}
