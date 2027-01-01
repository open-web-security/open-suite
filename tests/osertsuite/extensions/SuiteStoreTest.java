package osertsuite.extensions;

import com.sun.net.httpserver.HttpServer;
import hello.HelloExtension;
import osertsuite.core.SuiteContext;
import osertsuite.ui.ToolHost;
import osertsuite.core.ToolModule;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** The project's extension store: nothing of a catalogue is believed before its signature holds, and no jar is kept unless it is the one named. */
public final class SuiteStoreTest {

    private static final String FILES = "https://store.test/releases/download/";

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static byte[] sign(PrivateKey key, byte[] text) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(key);
        s.update(text);
        return bytes(Base64.getEncoder().encodeToString(s.sign()) + "\n");
    }

    private static String entry(String id, String version, String url, String sha, long size) {
        return "{\"id\":\"" + id + "\",\"name\":\"Name of " + id + "\",\"authors\":\"OSERT\",\"description\":\"What " + id + " does.\","
                + "\"version\":\"" + version + "\",\"licence\":\"AGPL-3.0\",\"updated\":\"2027-01-01\",\"url\":\"" + url + "\","
                + "\"sha256\":\"" + sha + "\",\"size\":" + size + ",\"source\":\"https://store.test/tree/main/extensions/" + id + "\"}";
    }

    private static byte[] catalogue(long serial, String... entries) {
        return bytes("{\"store\":\"osert-extensions\",\"serial\":" + serial + ",\"extensions\":[" + String.join(",", entries) + "]}\n");
    }

    private static final String SUM = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static String refused(Runnable r) {
        try { r.run(); return ""; } catch (IllegalArgumentException e) { return String.valueOf(e.getMessage()); }
    }

    /** A jar that holds the hello extension, as bytes. */
    private static byte[] helloJar() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(bytes)) {
            for (Class<?> c : new Class<?>[] { HelloExtension.class, hello.Idle.class }) {
                String entry = c.getName().replace('.', '/') + ".class";
                try (InputStream in = c.getClassLoader().getResourceAsStream(entry)) {
                    out.putNextEntry(new JarEntry(entry));
                    in.transferTo(out);
                    out.closeEntry();
                }
            }
        }
        return bytes.toByteArray();
    }

    private static void await(String what, java.util.function.BooleanSupplier done) {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("gave up waiting for " + what);
            try { Thread.sleep(20); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
    }

    private static JTable table(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof JTable t) return t;
            if (k instanceof Container cc) { JTable t = table(cc); if (t != null) return t; }
        }
        return null;
    }

    public void run() {
        Harness.suite("extension store");

        Harness.test("a signed catalogue gives its extensions", () -> {
            try {
                KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                byte[] text = catalogue(3, entry("test-tab", "1.0.0", FILES + "test-tab-1.0.0/test-tab-1.0.0.jar", SUM, 1234),
                        entry("test-menu", "2.1", FILES + "test-menu-2.1/test-menu-2.1.jar", SUM.replace('0', 'a'), 99));
                SuiteStore.Listing l = SuiteStore.read(text, sign(k.getPrivate(), text), k.getPublic(), 0, FILES);
                Expect.equal(l.serial(), 3L, "the serial number");
                Expect.equal(l.items().size(), 2, "two extensions");
                SuiteStore.Item tab = l.items().get(0);
                Expect.equal(tab.id() + " " + tab.version() + " " + tab.size(), "test-tab 1.0.0 1234", "the first entry");
                Expect.equal(tab.fileName(), "test-tab-1.0.0.jar", "the name its jar is kept under");
                Expect.equal(tab.licence(), "AGPL-3.0", "its licence");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a catalogue that was changed, or signed by another key, is refused before anything in it is read", () -> {
            try {
                KeyPair ours = KeyPairGenerator.getInstance("Ed25519").generateKeyPair(), theirs = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                byte[] text = catalogue(3, entry("test-tab", "1.0.0", FILES + "a/a.jar", SUM, 10));
                byte[] sig = sign(ours.getPrivate(), text);
                byte[] changed = catalogue(3, entry("test-tab", "1.0.0", FILES + "a/a.jar", SUM.replace('0', '1'), 10));
                Expect.isTrue(refused(() -> SuiteStore.read(changed, sig, ours.getPublic(), 0, FILES)).contains("not the project's"), "a checksum changed");
                byte[] theirSig = sign(theirs.getPrivate(), text);
                Expect.isTrue(refused(() -> SuiteStore.read(text, theirSig, ours.getPublic(), 0, FILES)).contains("not the project's"), "another key's signature");
                Expect.isTrue(refused(() -> SuiteStore.read(text, bytes("not base64 !!"), ours.getPublic(), 0, FILES)).contains("Base64"), "a signature that is not one");
                Expect.isTrue(refused(() -> SuiteStore.read(text, null, ours.getPublic(), 0, FILES)).contains("missing"), "no signature at all");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an older catalogue offered again is refused; the same one is read again", () -> {
            try {
                KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                byte[] old = catalogue(4, entry("test-tab", "1.0.0", FILES + "a/a.jar", SUM, 10));
                byte[] sig = sign(k.getPrivate(), old);
                Expect.isTrue(refused(() -> SuiteStore.read(old, sig, k.getPublic(), 5, FILES)).contains("older"), "serial 4 after 5 was seen");
                Expect.equal(SuiteStore.read(old, sig, k.getPublic(), 4, FILES).serial(), 4L, "serial 4 after 4 was seen");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a signed catalogue is still held to the store's rules: where a file is, its checksum, its size, one entry for each id", () -> {
            try {
                KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                String[][] bad = {
                        { entry("x", "1.0", "https://elsewhere.test/x.jar", SUM, 10), "not a file of the store" },
                        { entry("x", "1.0", FILES + "a/../../x.jar", SUM, 10), "not a file of the store" },
                        { entry("x", "1.0", FILES + "a/b/x.jar", SUM, 10), "not a file of the store" },
                        { entry("x", "1.0", FILES + "a/x.jar", "abc", 10), "no checksum" },
                        { entry("x", "1.0", FILES + "a/x.jar", SUM, 0), "no usable size" },
                        { entry("x", "1.0", FILES + "a/x.jar", SUM, (64L << 20) + 1), "no usable size" },
                        { entry("x", "one", FILES + "a/x.jar", SUM, 10), "no usable version" },
                        { entry("../x", "1.0", FILES + "a/x.jar", SUM, 10), "no usable id" },
                };
                for (String[] b : bad) {
                    byte[] text = catalogue(1, b[0]);
                    byte[] sig = sign(k.getPrivate(), text);
                    Expect.isTrue(refused(() -> SuiteStore.read(text, sig, k.getPublic(), 0, FILES)).contains(b[1]), b[1] + ": " + b[0]);
                }
                byte[] twice = catalogue(1, entry("x", "1.0", FILES + "a/x.jar", SUM, 10), entry("x", "1.1", FILES + "b/x.jar", SUM, 10));
                byte[] sig = sign(k.getPrivate(), twice);
                Expect.isTrue(refused(() -> SuiteStore.read(twice, sig, k.getPublic(), 0, FILES)).contains("twice"), "one id listed twice");
                byte[] other = bytes("{\"store\":\"something-else\",\"serial\":1,\"extensions\":[]}");
                byte[] otherSig = sign(k.getPrivate(), other);
                Expect.isTrue(refused(() -> SuiteStore.read(other, otherSig, k.getPublic(), 0, FILES)).contains("not the store's"), "a signed file that is not a catalogue");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a jar is kept only when its size and its checksum are the ones named, and a refused one leaves nothing", () -> {
            try {
                Path folder = Files.createTempDirectory("osertsuite-store");
                byte[] jar = helloJar();
                SuiteStore.Item item = new SuiteStore.Item("hello", "1.0.0", "", "", "1.0.0", "", "", FILES + "a/a.jar", SuiteStore.sha256(jar), jar.length, "");
                File kept = SuiteStore.keep(item, jar, folder);
                Expect.equal(kept.getName(), "hello-1.0.0.jar", "kept under its id and version");
                Expect.equal(Files.size(kept.toPath()), (long) jar.length, "whole");
                Expect.equal(String.join(" ", SuiteStore.kept(kept, folder)), "hello 1.0.0", "the id and version its name gives");
                Expect.isTrue(SuiteStore.kept(new File("/tmp/hello-1.0.0.jar"), folder) == null, "a jar elsewhere is not the store's");

                byte[] swapped = jar.clone();
                swapped[swapped.length - 1] ^= 1;
                SuiteStore.Item two = new SuiteStore.Item("hello", "", "", "", "2.0.0", "", "", FILES + "a/a.jar", SuiteStore.sha256(jar), jar.length, "");
                String why = "";
                try { SuiteStore.keep(two, swapped, folder); } catch (java.io.IOException e) { why = e.getMessage(); }
                Expect.isTrue(why.contains("not the one"), "one bit changed: " + why);
                byte[] longer = java.util.Arrays.copyOf(jar, jar.length + 1);
                why = "";
                try { SuiteStore.keep(two, longer, folder); } catch (java.io.IOException e) { why = e.getMessage(); }
                Expect.isTrue(why.contains("not the size"), "one byte longer: " + why);
                Expect.equal(String.join(",", new java.util.TreeSet<>(List.of(folder.toFile().list()))), "hello-1.0.0.jar", "nothing of the refused ones is left");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("versions compare part by part", () -> {
            Expect.isTrue(SuiteStore.later("1.10", "1.9") && SuiteStore.later("2", "1.9.9") && SuiteStore.later("1.0.1", "1.0"), "later ones");
            Expect.isTrue(!SuiteStore.later("1.0", "1.0.0") && !SuiteStore.later("1.9", "1.10"), "equal and earlier ones");
        });

        Harness.test("the catalogue and a jar come from the store's site, and a jar that is not the one named is refused", () -> {
            HttpServer server = null;
            try {
                KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                Map<String, byte[]> site = new ConcurrentHashMap<>();
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                server.createContext("/", x -> {
                    byte[] body = site.get(x.getRequestURI().getPath());
                    if (body == null) { x.sendResponseHeaders(404, -1); x.close(); return; }
                    x.sendResponseHeaders(200, body.length);
                    try (var out = x.getResponseBody()) { out.write(body); }
                });
                server.start();
                String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/", files = base + "releases/download/";
                byte[] jar = helloJar();
                byte[] text = catalogue(7, entry("hello", "1.0.0", files + "hello-1.0.0/hello-1.0.0.jar", SuiteStore.sha256(jar), jar.length));
                site.put("/catalogue.json", text);
                site.put("/catalogue.json.sig", sign(k.getPrivate(), text));
                site.put("/releases/download/hello-1.0.0/hello-1.0.0.jar", jar);
                SuiteStore.Listing l = SuiteStore.fetch(base, files, k.getPublic(), 0);
                Expect.equal(l.items().size(), 1, "one extension read from the site");
                Path folder = Files.createTempDirectory("osertsuite-store");
                File kept = SuiteStore.download(l.items().get(0), folder);
                Expect.equal(SuiteStore.sha256(Files.readAllBytes(kept.toPath())), SuiteStore.sha256(jar), "the jar as the site has it");

                byte[] other = jar.clone();
                other[10] ^= 1;
                site.put("/releases/download/hello-1.0.0/hello-1.0.0.jar", other);
                Files.delete(kept.toPath());
                String why = "";
                try { SuiteStore.download(l.items().get(0), folder); } catch (java.io.IOException e) { why = e.getMessage(); }
                Expect.isTrue(why.contains("not the one"), "the site now serves another jar: " + why);
                Expect.equal(folder.toFile().list().length, 0, "and it is not kept");

                site.put("/catalogue.json.sig", bytes("AAAA\n"));
                String base2 = base;
                Expect.isTrue(refused(() -> SuiteStore.fetch(base2, files, k.getPublic(), 0)).contains("not the project's"), "the site's catalogue with a wrong signature");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { if (server != null) server.stop(0); }
        });

        Harness.test("an extension that comes with the suite is installed once, updated by a later build, and stays removed once removed", () -> {
            ExtensionLoader loader = null;
            try {
                Path folder = Files.createTempDirectory("osertsuite-bundled");
                byte[] jar = helloJar();
                String sha = SuiteStore.sha256(jar);
                SuiteStore.folderForTests = folder;
                SuiteContext ctx = new SuiteContext();
                ToolHost host = new ToolHost() {
                    @Override public void toolAdded(ToolModule m) { ctx.registerTool(m); }
                    @Override public void toolRemoved(ToolModule m) { ctx.unregisterTool(m); }
                };
                Path listFile = Files.createTempFile("osertsuite-ext-list", ".tsv");
                ExtensionLoader l = loader = new ExtensionLoader(ctx, host, listFile);
                File first = Bundled.install(l, ctx.settings(), folder, "hello", "1.0.0", sha, jar);
                Expect.notNull(first, "a new installation is given it");
                await("it to load", () -> l.items().size() == 1 && l.items().get(0).done);
                Expect.isTrue(l.items().get(0).loaded, "it is loaded: " + l.items().get(0).status);
                Expect.isNull(Bundled.install(l, ctx.settings(), folder, "hello", "1.0.0", sha, jar), "the same build gives it once only");
                boolean refused = false;
                try { Bundled.install(l, ctx.settings(), folder, "hello", "1.1.0", "0".repeat(64), jar); } catch (java.io.IOException e) { refused = true; }
                Expect.isTrue(refused && l.items().get(0).file.equals(first), "a file that is not the one the build names is not installed");
                File second = Bundled.install(l, ctx.settings(), folder, "hello", "1.1.0", sha, jar);
                Expect.notNull(second, "a later build brings its later version");
                await("the later version to take its place", () -> l.items().size() == 1 && l.items().get(0).file.equals(second) && l.items().get(0).done);
                Expect.isTrue(!first.exists(), "the earlier version's file is gone");
                LoadedExtension row = l.items().get(0);
                l.remove(row);
                await("the removal", () -> l.items().isEmpty());
                Expect.isNull(Bundled.install(l, ctx.settings(), folder, "hello", "1.2.0", sha, jar), "one the person removed is not given again, by any later build");
                Expect.isTrue(l.items().isEmpty(), "and the list stays as the person left it");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                SuiteStore.folderForTests = null;
                if (loader != null) for (LoadedExtension x : loader.items()) loader.remove(x);
            }
        });

        Harness.test("the Store lists the project's extensions; installing loads one, and a newer version takes the older one's place", () -> {
            java.util.function.LongFunction<SuiteStore.Listing> before = StorePanel.defaultSource;
            ExtensionLoader loader = null;
            List<File> made = new ArrayList<>();
            try {
                Path folder = Files.createTempDirectory("osertsuite-store");
                byte[] jar = helloJar();
                SuiteStore.Item one = new SuiteStore.Item("hello", "Hello", "OSERT", "Says hello.", "1.0.0", "AGPL-3.0", "2027-01-01", FILES + "a/a.jar", SuiteStore.sha256(jar), jar.length, "https://store.test/x");
                SuiteStore.Item two = new SuiteStore.Item("hello", "Hello", "OSERT", "Says hello.", "1.1.0", "AGPL-3.0", "2027-01-02", FILES + "b/b.jar", SuiteStore.sha256(jar), jar.length, "https://store.test/x");
                StorePanel.defaultSource = least -> { throw new IllegalArgumentException("no site in this test"); };
                SuiteStore.folderForTests = folder;
                SuiteContext ctx = new SuiteContext();
                ToolHost host = new ToolHost() {
                    @Override public void toolAdded(ToolModule m) { ctx.registerTool(m); }
                    @Override public void toolRemoved(ToolModule m) { ctx.unregisterTool(m); }
                };
                Path listFile = Files.createTempFile("osertsuite-ext-list", ".tsv");
                made.add(listFile.toFile());
                ExtensionLoader l = loader = new ExtensionLoader(ctx, host, listFile);
                StorePanel[] panel = new StorePanel[1];
                SwingUtilities.invokeAndWait(() -> {
                    panel[0] = new StorePanel(l, null);
                    panel[0].setSize(1100, 700);
                    panel[0].shownListing(new SuiteStore.Listing(1, List.of(one)), "");
                });
                JTable table = table(panel[0]);
                Expect.notNull(table, "the list");
                String[] first = new String[2];
                SwingUtilities.invokeAndWait(() -> {
                    first[0] = String.valueOf(table.getModel().getValueAt(0, 0));
                    first[1] = String.valueOf(table.getModel().getValueAt(0, 2));
                    panel[0].doLayout();
                    BufferedImage img = new BufferedImage(1100, 700, BufferedImage.TYPE_INT_RGB);
                    panel[0].printAll(img.getGraphics());
                });
                Expect.equal(first[0], "Hello", "the project's extension is listed first");
                Expect.equal(first[1], "false", "not installed yet");

                File v1 = SuiteStore.keep(one, jar, folder);
                SwingUtilities.invokeAndWait(() -> panel[0].loaded(one, v1));
                await("the first version to load", () -> l.items().size() == 1 && l.items().get(0).done);
                Expect.isTrue(l.items().get(0).loaded, "the extension is loaded: " + l.items().get(0).status + " " + l.items().get(0).note);

                File v2 = SuiteStore.keep(two, jar, folder);
                SwingUtilities.invokeAndWait(() -> panel[0].loaded(two, v2));
                await("the newer version to take its place", () -> l.items().size() == 1 && l.items().get(0).file.equals(v2) && l.items().get(0).done);
                Expect.isTrue(l.items().get(0).loaded, "the newer version is loaded");
                Expect.isTrue(!v1.exists(), "the older version's file is gone");
                Expect.isTrue(StorePanel.outcome(l.items().get(0)).startsWith("Installed."), "an extension that loaded is called installed");

                // A jar that is the one named but holds no extension: kept and listed, and not called installed.
                java.io.ByteArrayOutputStream none = new java.io.ByteArrayOutputStream();
                try (JarOutputStream out = new JarOutputStream(none)) { out.putNextEntry(new JarEntry("readme.txt")); out.write(1); out.closeEntry(); }
                byte[] empty = none.toByteArray();
                SuiteStore.Item hollow = new SuiteStore.Item("hollow", "Hollow", "OSERT", "", "1.0.0", "", "", FILES + "c/c.jar", SuiteStore.sha256(empty), empty.length, "");
                File h = SuiteStore.keep(hollow, empty, folder);
                LoadedExtension[] row = new LoadedExtension[1];
                SwingUtilities.invokeAndWait(() -> row[0] = panel[0].loaded(hollow, h));
                await("the hollow jar to be tried", () -> row[0].done);
                Expect.isTrue(StorePanel.outcome(row[0]).contains("did not load"), "what the card says of it: " + StorePanel.outcome(row[0]));

                // Removed on the Installed list, a store extension's jar goes with its row; while it is listed, its jar stays.
                Expect.isTrue(v2.exists(), "a listed extension keeps its jar, whatever else happens");
                LoadedExtension kept2 = null;
                for (LoadedExtension x : l.items()) if (x.file.equals(v2)) kept2 = x;
                l.remove(kept2);
                await("the removed extension's row to go", () -> l.items().stream().noneMatch(x -> x.file.equals(v2)));
                await("its jar to go with it", () -> !v2.exists());
                // A jar the user loaded by hand from somewhere else is never deleted by a removal.
                File own = Files.createTempFile("osertsuite-own-", ".jar").toFile();
                made.add(own);
                Files.write(own.toPath(), jar);
                LoadedExtension mine = l.add("Java", own, true);
                await("the user's own jar to load", () -> mine.done);
                l.remove(mine);
                await("its row to go", () -> !l.items().contains(mine));
                Expect.isTrue(own.exists(), "the user's own file is still there");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally {
                StorePanel.defaultSource = before;
                SuiteStore.folderForTests = null;
                if (loader != null) loader.close();
                for (File f : made) f.delete();
            }
        });
    }
}
