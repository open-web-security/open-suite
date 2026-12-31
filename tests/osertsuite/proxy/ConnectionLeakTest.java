package osertsuite.proxy;

import com.sun.management.UnixOperatingSystemMXBean;
import osertsuite.core.Bytes;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Connections that end badly must not stay open.
 *
 * <p>Each kind of messy client below is run many times against a live proxy: a connection that says nothing, a request cut in its head,
 * its body, or its last chunk, a client that resets in the middle of a reply, a keep-alive client, a CONNECT that is dropped. When they
 * are all gone, the process holds no more open file descriptors than before (each leaked connection holds one, and a leaked thread holds
 * the socket it serves). The count needs the operating system to report it, so on Windows the check is skipped.
 */
public final class ConnectionLeakTest {

    private static final int EACH = 30;

    public void run() {
        Harness.suite("connections that end badly");

        Harness.test("after many dropped, cut and reset connections, no descriptor is left open", () -> {
            if (!(ManagementFactory.getOperatingSystemMXBean() instanceof UnixOperatingSystemMXBean)) return;
            try { leaks(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static long open() {
        return ((UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getOpenFileDescriptorCount();
    }

    private static void leaks() throws Exception {
        Path caDir = Files.createTempDirectory("osertsuite-leak-ca");
        caDir.toFile().deleteOnExit();
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = probe.getLocalPort(); }
        ProxyServer server = new ProxyServer(new SuiteContext(), caDir);
        server.listeners().get(0).port = port;
        server.startAll();
        try (ServerSocket origin = new ServerSocket(0, 100, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                while (!origin.isClosed()) {
                    try {
                        Socket c = origin.accept();
                        Thread.startVirtualThread(() -> answer(c));
                    } catch (IOException ignored) { }
                }
            });
            t.setDaemon(true);
            t.start();
            String to = "127.0.0.1:" + origin.getLocalPort();
            String[] kinds = {
                "",                                                                                                           // says nothing
                "GET http://" + to + "/ok HTTP/1.1\r\nHost: " + to + "\r\nX-",                                                // head cut
                "POST http://" + to + "/ok HTTP/1.1\r\nHost: " + to + "\r\nContent-Length: 5000000\r\n\r\nabc",              // body cut
                "POST http://" + to + "/ok HTTP/1.1\r\nHost: " + to + "\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n",  // no last chunk
                "GET http://" + to + "/big HTTP/1.1\r\nHost: " + to + "\r\n\r\n",                                            // reset mid-reply
                "GET http://" + to + "/ok HTTP/1.1\r\nHost: " + to + "\r\nConnection: close\r\n\r\n",                        // asks to close
                "CONNECT " + to + " HTTP/1.1\r\nHost: " + to + "\r\n\r\n",                                                    // tunnel, dropped
            };
            for (String k : kinds) one(port, k);   // first round: lazy start-up costs are not a leak
            Thread.sleep(500);
            long before = open();
            java.util.List<Thread> clients = new java.util.ArrayList<>();
            for (String k : kinds) {
                clients.add(Thread.startVirtualThread(() -> { try { for (int i = 0; i < EACH; i++) one(port, k); } catch (IOException ignored) { } }));
            }
            clients.add(Thread.startVirtualThread(() -> { try { keepAlive(port, to); } catch (IOException ignored) { } }));
            for (Thread c : clients) c.join();
            long after = open();
            for (int i = 0; i < 100 && after > before + 6; i++) { Thread.sleep(100); after = open(); }
            Expect.isTrue(after <= before + 6, "descriptors open before: " + before + ", after " + (EACH * kinds.length) + " messy connections: " + after);
        } finally {
            server.stopAll();
        }
    }

    /** One client of one kind; it reads what comes for a moment and then goes, with a reset when it is cut off mid-reply. */
    private static void one(int port, String request) throws IOException {
        try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
            c.setSoTimeout(100);
            if (request.contains("/big")) c.setSoLinger(true, 0);
            if (!request.isEmpty()) { c.getOutputStream().write(Bytes.bytes(request)); c.getOutputStream().flush(); }
            byte[] b = new byte[4096];
            try { c.getInputStream().read(b); } catch (IOException quiet) { }
        }
    }

    private static void keepAlive(int port, String to) throws IOException {
        for (int i = 0; i < EACH; i++) {
            try (Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
                c.setSoTimeout(2000);
                byte[] b = new byte[512];
                for (int k = 0; k < 5; k++) {
                    c.getOutputStream().write(Bytes.bytes("GET http://" + to + "/ok HTTP/1.1\r\nHost: " + to + "\r\n\r\n"));
                    c.getOutputStream().flush();
                    c.getInputStream().read(b);
                }
            }
        }
    }

    /** An origin that, like a real one, waits for the whole body a request promises before it answers. */
    private static void answer(Socket c) {
        try (c) {
            InputStream in = c.getInputStream();
            OutputStream out = c.getOutputStream();
            while (true) {
                StringBuilder head = new StringBuilder();
                int b;
                while ((b = in.read()) >= 0) { head.append((char) b); if (head.toString().endsWith("\r\n\r\n")) break; }
                if (b < 0) return;
                String h = head.toString();
                String low = h.toLowerCase(java.util.Locale.ROOT);
                int cl = low.indexOf("content-length:");
                if (cl >= 0) {
                    long want = Long.parseLong(low.substring(cl + 15, low.indexOf("\r\n", cl)).trim());
                    for (long got = 0; got < want; got++) if (in.read() < 0) return;
                } else if (low.contains("transfer-encoding: chunked")) {
                    StringBuilder tail = new StringBuilder();
                    while (!tail.toString().endsWith("\r\n0\r\n\r\n") && !tail.toString().equals("0\r\n\r\n")) {
                        int x = in.read();
                        if (x < 0) return;
                        tail.append((char) x);
                    }
                }
                if (h.startsWith("CONNECT")) { out.write(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")); out.flush(); continue; }
                if (h.contains("/big")) {
                    out.write(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 2097152\r\n\r\n"));
                    byte[] piece = new byte[65536];
                    for (int i = 0; i < 32; i++) out.write(piece);
                } else {
                    out.write(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"));
                }
                out.flush();
            }
        } catch (IOException ignored) { }
    }
}
