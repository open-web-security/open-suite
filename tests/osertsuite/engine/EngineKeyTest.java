package osertsuite.engine;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The scan engine's API key never appears on a command line, where any account
 * on the machine can read it, and is long enough not to be guessed.
 */
public final class EngineKeyTest {

    public void run() {
        Harness.suite("engine API key");

        Harness.test("the key is 128 bits and new each time", () -> {
            String a = ZapEngine.newApiKey(), b = ZapEngine.newApiKey();
            Expect.isTrue(a.matches("[0-9a-f]{32}"), "32 hex digits: " + a.length());
            Expect.isFalse(a.equals(b), "two keys differ");
        });

        Harness.test("the key file is readable by its owner only, from the moment it exists", () -> {
            try {
                Path home = Files.createTempDirectory("osertsuite-key");
                Path f = ZapEngine.writeKeyFile(home, "00112233445566778899aabbccddeeff");
                Expect.equal(Files.readString(f), "api.key=00112233445566778899aabbccddeeff\n", "content");
                if (f.getFileSystem().supportedFileAttributeViews().contains("posix"))
                    Expect.equal(java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(f)), "rw-------", "permissions");
                Files.delete(f);
                Files.delete(home);
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the watchdog takes the key from its input, never from its arguments", () -> {
            Expect.isFalse(ZapEngine.WATCHDOG.contains("api.key="), "no key in the arguments it reads");
            Expect.isTrue(ZapEngine.WATCHDOG.contains("read -r key"), "reads the key from its input");
            Expect.isTrue(ZapEngine.WATCHDOG.contains("curl -K -"), "hands curl its addresses on curl's input");
        });

        Harness.test("the Windows guardian reads only the first line of its input as the key", () -> {
            try {
                java.io.InputStream in = new java.io.ByteArrayInputStream("abc123\r\nrest".getBytes());
                Expect.equal(EngineGuardian.firstLine(in), "abc123", "first line");
                Expect.equal(new String(in.readAllBytes()), "rest", "the rest is left on the input");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        if (!osertsuite.core.Os.WINDOWS && Files.isExecutable(Path.of("/bin/sh"))) {
            Harness.test("the watchdog shuts the engine down with the key, and no command line shows it", () -> {
                com.sun.net.httpserver.HttpServer server = null;
                Process p = null;
                try {
                    String key = ZapEngine.newApiKey();
                    java.util.List<String> asked = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
                    server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
                    server.createContext("/", x -> {
                        asked.add(x.getRequestURI().toString());
                        x.sendResponseHeaders(200, -1);
                        x.close();
                    });
                    server.start();
                    int port = server.getAddress().getPort();
                    // A stand-in engine that sleeps, launched the way the real one is.
                    p = new ProcessBuilder("/bin/sh", "-c", ZapEngine.WATCHDOG, "osertsuite-engine-watchdog",
                            "/bin/sh", "-c", "sleep 30", "engine", "-port", String.valueOf(port))
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
                    p.getOutputStream().write((key + "\n").getBytes());
                    p.getOutputStream().flush();
                    Thread.sleep(300);
                    for (ProcessHandle h : ProcessHandle.allProcesses().toList()) {
                        String cl = h.info().commandLine().orElse("");
                        Expect.isFalse(cl.contains(key), "no command line holds the key (pid " + h.pid() + ")");
                    }
                    p.getOutputStream().close();   // OSERT Suite is gone
                    Expect.isTrue(p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS), "the watchdog ends");
                    if (java.nio.file.Files.isExecutable(Path.of("/usr/bin/curl")) || java.nio.file.Files.isExecutable(Path.of("/bin/curl"))) {
                        Expect.isTrue(asked.contains("/JSON/core/action/shutdown/?apikey=" + key), "shutdown asked with the key: " + asked);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    if (p != null) p.destroyForcibly();
                    if (server != null) server.stop(0);
                }
            });
        }
    }
}
