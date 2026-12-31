package osertsuite.proxy;

import javax.net.ssl.SSLContext;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An HTTPS server for tests that need a server the proxy reaches over TLS. It answers by path:
 * /big (200000 bytes), /chunked ("hello world" in two chunks), /empty (204), /head (a length and no body,
 * which a HEAD asks for), and anything else with the request it was sent: head, blank line and body.
 */
final class TlsOrigin implements AutoCloseable {
    final ServerSocket server;
    final List<String> heads = new CopyOnWriteArrayList<>();

    TlsOrigin(SSLContext tls) throws Exception {
        server = tls.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    Thread.startVirtualThread(() -> serve(s));
                } catch (Exception e) { return; }
            }
        }, "tls-origin");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    int port() { return server.getLocalPort(); }

    private void serve(Socket s) {
        try (s) {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String head;
            while ((head = head(in)) != null) {
                heads.add(head);
                int length = 0;
                for (String line : head.split("\r\n")) {
                    if (line.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
                }
                byte[] body = in.readNBytes(length);
                String path = head.substring(head.indexOf(' ') + 1, head.indexOf(' ', head.indexOf(' ') + 1));
                answer(out, head.startsWith("HEAD "), path, head, body);
            }
        } catch (Exception ignored) { }
    }

    private static void answer(OutputStream out, boolean headRequest, String path, String head, byte[] body) throws Exception {
        if (path.startsWith("/huge-chunked")) {
            // 3 MB in 64 KB chunks, past a small body limit.
            out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            byte[] piece = new byte[65536];
            java.util.Arrays.fill(piece, (byte) 'h');
            for (int i = 0; i < 48; i++) {
                out.write(("10000\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.write(piece);
                out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
            }
            out.write("0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        } else if (path.startsWith("/huge")) {
            byte[] huge = new byte[3_000_000];
            java.util.Arrays.fill(huge, (byte) 'h');
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: " + huge.length + "\r\n\r\n", huge);
        } else if (path.startsWith("/big")) {
            byte[] big = new byte[200_000];
            java.util.Arrays.fill(big, (byte) 'b');
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: " + big.length + "\r\n\r\n", big);
        } else if (path.startsWith("/chunked")) {
            write(out, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n6\r\nhello \r\n5\r\nworld\r\n0\r\n\r\n", new byte[0]);
        } else if (path.startsWith("/empty")) {
            write(out, "HTTP/1.1 204 No Content\r\n\r\n", new byte[0]);
        } else if (path.startsWith("/head") || headRequest) {
            write(out, "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n", new byte[0]);
        } else {
            ByteArrayOutputStream echo = new ByteArrayOutputStream();
            echo.writeBytes(head.getBytes(StandardCharsets.ISO_8859_1));
            echo.writeBytes(body);
            write(out, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nSet-Cookie: a=1\r\nSet-Cookie: b=2\r\nContent-Length: " + echo.size() + "\r\n\r\n", echo.toByteArray());
        }
    }

    private static void write(OutputStream out, String head, byte[] body) throws Exception {
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String head(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.substring(sb.length() - 4).equals("\r\n\r\n")) return sb.toString();
        }
        return null;
    }

    @Override public void close() throws Exception { server.close(); }
}
