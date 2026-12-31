package osertsuite.dashboard;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.io.File;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A definition URL or file is somebody else's bytes: the fetch is timed
 * and size-bounded as it streams, and a file too large is refused by
 * size before it is read, off the event thread.
 */
public final class ApiDefinitionFetchTest {

    private static Object field(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    private static void invoke(Object o, String name, Class<?>[] types, Object... args) {
        try {
            Method m = o.getClass().getDeclaredMethod(name, types);
            m.setAccessible(true);
            SwingUtilities.invokeAndWait(() -> {
                try { m.invoke(o, args); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static String status(ApiDefinitionPanel p) {
        return ((JLabel) field(p, "status")).getText();
    }

    private static String awaitStatus(ApiDefinitionPanel p, String fetchingPrefix) throws Exception {
        String[] seen = new String[1];
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            SwingUtilities.invokeAndWait(() -> seen[0] = status(p));
            if (!seen[0].startsWith(fetchingPrefix)) return seen[0];
            Thread.sleep(50);
        }
        return seen[0];
    }

    public void run() {
        Harness.suite("api definition fetch bounds");

        Harness.test("a definition larger than the bound is refused whole, not read into the heap", () -> {
            HttpServer srv;
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                byte[] big = "{\"openapi\":\"3.0.0\",\"paths\":{".getBytes(StandardCharsets.UTF_8);
                byte[] padding = new byte[17 << 20];
                srv.createContext("/big.json", ex -> {
                    try {
                        ex.sendResponseHeaders(200, (long) big.length + padding.length);
                        ex.getResponseBody().write(big);
                        ex.getResponseBody().write(padding);
                    } catch (Exception ignored) { }
                    ex.close();
                });
                srv.start();
            } catch (Exception e) { throw new RuntimeException(e); }
            try {
                ApiDefinitionPanel p = new ApiDefinitionPanel();
                ((JTextField) field(p, "url")).setText("http://127.0.0.1:" + srv.getAddress().getPort() + "/big.json");
                invoke(p, "fetch", new Class<?>[0]);
                String said = awaitStatus(p, "Fetching");
                Expect.isTrue(said.contains("larger"), "the refusal says why: " + said);
                Expect.isTrue(p.endpoints().isEmpty(), "nothing was parsed from the oversize body");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });

        Harness.test("a definition file larger than the bound is refused by size before it is read", () -> {
            try {
                Path f = Files.createTempFile("big-definition-", ".json");
                try (RandomAccessFile raf = new RandomAccessFile(f.toFile(), "rw")) {
                    raf.setLength((17L << 20));
                }
                ApiDefinitionPanel p = new ApiDefinitionPanel();
                invoke(p, "loadFile", new Class<?>[]{File.class}, f.toFile());
                String[] said = new String[1];
                SwingUtilities.invokeAndWait(() -> said[0] = status(p));
                Expect.isTrue(said[0].contains("larger"), "the refusal says why: " + said[0]);
                Expect.isTrue(p.endpoints().isEmpty(), "nothing was parsed");
                Files.deleteIfExists(f);
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an ordinary small definition still fetches and parses", () -> {
            HttpServer srv;
            try {
                srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                byte[] body = "{\"openapi\":\"3.0.0\",\"paths\":{\"/a\":{\"get\":{}}}}".getBytes(StandardCharsets.UTF_8);
                srv.createContext("/api.json", ex -> {
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
                srv.start();
            } catch (Exception e) { throw new RuntimeException(e); }
            try {
                ApiDefinitionPanel p = new ApiDefinitionPanel();
                ((JTextField) field(p, "url")).setText("http://127.0.0.1:" + srv.getAddress().getPort() + "/api.json");
                invoke(p, "fetch", new Class<?>[0]);
                awaitStatus(p, "Fetching");
                Expect.equal(p.endpoints().size(), 1, "the one operation was found");
                Expect.equal(p.endpoints().get(0).path(), "/a", "its path");
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { srv.stop(0); }
        });
    }
}
