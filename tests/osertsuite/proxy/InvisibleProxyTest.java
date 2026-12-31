package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Random;

/** "Support invisible proxying" and "Force use of TLS" on a listener: TLS from a client that asked for no tunnel, and plain requests sent on over TLS. */
public final class InvisibleProxyTest {

    private static SSLContext trustAll() throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) { }
            public void checkServerTrusted(X509Certificate[] c, String a) { }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        return ctx;
    }

    /** The first record a TLS client sends, with the server name given or none. */
    private static byte[] clientHello(String name) throws Exception {
        SSLEngine e = name == null ? trustAll().createSSLEngine() : trustAll().createSSLEngine(name, 443);
        e.setUseClientMode(true);
        if (name != null) {
            SSLParameters p = e.getSSLParameters();
            p.setServerNames(List.of(new SNIHostName(name)));
            e.setSSLParameters(p);
        }
        ByteBuffer out = ByteBuffer.allocate(e.getSession().getPacketBufferSize());
        e.wrap(ByteBuffer.allocate(0), out);
        out.flip();
        byte[] b = new byte[out.remaining()];
        out.get(b);
        return b;
    }

    private static TlsOrigin origin() throws Exception {
        Path dir = Files.createTempDirectory("osertsuite-invisible-origin-ca");
        dir.toFile().deleteOnExit();
        return new TlsOrigin(new CertificateAuthority(dir).contextFor("localhost"));
    }

    private static String readAnswer(InputStream in) throws Exception {
        StringBuilder head = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            head.append((char) c);
            if (head.length() >= 4 && head.substring(head.length() - 4).equals("\r\n\r\n")) break;
        }
        int length = 0;
        for (String line : head.toString().split("\r\n")) if (line.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
        return head + new String(in.readNBytes(length), StandardCharsets.ISO_8859_1);
    }

    public void run() {
        Harness.suite("invisible proxying");

        Harness.test("the server name a ClientHello asks for is read, and one that names none gives none", () -> {
            try {
                byte[] named = clientHello("app.example.test");
                Expect.equal(ClientHello.serverName(named), "app.example.test", "named");
                Expect.equal(ClientHello.serverName(clientHello(null)), null, "no name");
                byte[] read = ClientHello.readRecord(new ByteArrayInputStream(named, 1, named.length - 1));
                Expect.equal(read.length, named.length, "the record is read whole, its first byte included");
                Expect.equal(ClientHello.serverName(read), "app.example.test", "and gives the same name");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a broken or hostile ClientHello gives no name and no error, and an impossible record is refused", () -> {
            try {
                byte[] good = clientHello("app.example.test");
                for (int cut = 0; cut < good.length; cut++) {
                    byte[] part = java.util.Arrays.copyOf(good, cut);
                    String n = ClientHello.serverName(part);
                    Expect.isTrue(n == null || n.equals("app.example.test"), "cut at " + cut);
                }
                Random r = new Random(7);
                for (int i = 0; i < 2000; i++) {
                    byte[] bent = good.clone();
                    for (int k = 0; k < 3; k++) bent[r.nextInt(bent.length)] = (byte) r.nextInt(256);
                    String n = ClientHello.serverName(bent);
                    Expect.isTrue(n == null || ClientHello.plainHost(n), "a changed record gives a plain name or none: " + n);
                }
                Expect.equal(ClientHello.serverName(new byte[]{0x16, 3, 1, 0, 1, 1}), null, "a record too short");
                Expect.isFalse(ClientHello.plainHost("evil.test\r\nX: y"), "a name with a line break is not a host");
                Expect.isFalse(ClientHello.plainHost("*.test"), "nor a wildcard");
                boolean refused = false;
                try { ClientHello.readRecord(new ByteArrayInputStream(new byte[]{3, 1, (byte) 0xFF, (byte) 0xFF})); } catch (java.io.IOException e) { refused = true; }
                Expect.isTrue(refused, "a record longer than any TLS record is refused before it is read");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with invisible proxying on, TLS opened straight at the listener is ended with a certificate for the name asked, and its requests go where their Host says", () -> {
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin()) {
                rig.server.listeners().get(0).invisible = true;
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), rig.port), 5000);
                    s.setSoTimeout(15_000);
                    SSLSocket tls = (SSLSocket) trustAll().getSocketFactory().createSocket(s, "localhost", rig.port, true);
                    SSLParameters p = tls.getSSLParameters();
                    p.setServerNames(List.of(new SNIHostName("localhost")));
                    p.setApplicationProtocols(new String[]{"http/1.1"});
                    tls.setSSLParameters(p);
                    tls.startHandshake();
                    String subject = ((X509Certificate) tls.getSession().getPeerCertificates()[0]).getSubjectX500Principal().getName();
                    Expect.isTrue(subject.contains("localhost"), "the certificate is for the name asked: " + subject);
                    tls.getOutputStream().write(("GET /seen HTTP/1.1\r\nHost: localhost:" + o.port() + "\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    tls.getOutputStream().flush();
                    String answer = readAnswer(tls.getInputStream());
                    Expect.isTrue(answer.startsWith("HTTP/1.1 200"), "answered: " + answer.lines().findFirst().orElse(""));
                    Expect.isTrue(o.heads.stream().anyMatch(h -> h.startsWith("GET /seen ")), "the server was reached over TLS: " + o.heads);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("with Force use of TLS on, a plain request goes on over TLS; plain requests still work on an invisible listener", () -> {
            try (ProxyRig rig = new ProxyRig(); TlsOrigin o = origin()) {
                ProxyListener l = rig.server.listeners().get(0);
                l.invisible = true;
                l.forceTls = true;
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), rig.port), 5000);
                    s.setSoTimeout(15_000);
                    s.getOutputStream().write(("GET /forced HTTP/1.1\r\nHost: localhost:" + o.port() + "\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                    String answer = readAnswer(s.getInputStream());
                    Expect.isTrue(answer.startsWith("HTTP/1.1 200"), "answered: " + answer.lines().findFirst().orElse(""));
                    Expect.isTrue(o.heads.stream().anyMatch(h -> h.startsWith("GET /forced ")), "the TLS server got it: " + o.heads);
                }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
