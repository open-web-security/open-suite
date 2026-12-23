import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicInteger;

/** A small HTTPS/1.1 server with keep-alive that serves a {@link Site} and counts the connections and requests it takes. */
final class Origin implements AutoCloseable {
    private final SSLServerSocket server;
    private final AtomicInteger connections = new AtomicInteger(), requests = new AtomicInteger();
    private volatile Site site = new Site();

    Origin() throws Exception {
        server = (SSLServerSocket) context().getServerSocketFactory().createServerSocket(0, 256, InetAddress.getLoopbackAddress());
        Thread.ofPlatform().daemon().name("bench-origin").start(this::acceptLoop);
    }

    void serve(Site s) { site = s; }

    int port() { return server.getLocalPort(); }

    void resetCounters() { connections.set(0); requests.set(0); }

    int connections() { return connections.get(); }

    int requests() { return requests.get(); }

    private static SSLContext context() throws Exception {
        Path ks = Files.createTempDirectory("bench-origin").resolve("origin.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "o", "-keyalg", "RSA", "-keysize", "2048", "-validity", "3",
                "-dname", "CN=127.0.0.1", "-ext", "san=ip:127.0.0.1", "-storetype", "PKCS12", "-keystore", ks.toString(), "-storepass", "changeit")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (p.waitFor() != 0) throw new IllegalStateException("keytool failed");
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(ks)) { store.load(in, "changeit".toCharArray()); }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                connections.incrementAndGet();
                Thread.ofVirtual().start(() -> handle(s));
            } catch (Exception e) { return; }
        }
    }

    private void handle(Socket s) {
        try (s) {
            s.setTcpNoDelay(true);
            s.setSoTimeout(15_000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            while (true) {
                String head = readHead(in);
                if (head == null) return;
                requests.incrementAndGet();
                String[] line = head.substring(0, head.indexOf('\r')).split(" ");
                String lower = head.toLowerCase(java.util.Locale.ROOT);
                int len = 0;
                int at = lower.indexOf("content-length:");
                if (at >= 0) len = Integer.parseInt(lower.substring(at + 15, lower.indexOf('\r', at)).trim());
                in.readNBytes(len);
                boolean closeAfter = lower.contains("connection: close");
                Site.Resource r = site.resources.get(line[1]);
                if (line[0].equals("POST") && site.acceptsPosts) r = new Site.Resource("{\"ok\":true}".getBytes(StandardCharsets.US_ASCII), "application/json", 5);
                if (r != null && r.delayMs() > 0) Thread.sleep(r.delayMs());
                if (r == null) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                } else {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + r.type() + "\r\nContent-Length: " + r.body().length
                            + "\r\nCache-Control: no-store\r\nConnection: " + (closeAfter ? "close" : "keep-alive") + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.write(r.body());
                }
                out.flush();
                if (closeAfter) return;
            }
        } catch (Exception ignored) { /* a closed connection ends the loop */ }
    }

    private static String readHead(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while ((c = in.read()) >= 0) {
            b.write(c);
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1 : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) return b.toString(StandardCharsets.ISO_8859_1);
            if (b.size() > 65536) return null;
        }
        return null;
    }

    @Override public void close() throws Exception { server.close(); }
}
