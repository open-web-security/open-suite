package osertsuite.gate;

import org.apache.commons.httpclient.URI;
import org.parosproxy.paros.Constant;
import org.parosproxy.paros.control.Control;
import org.parosproxy.paros.extension.history.ExtensionHistory;
import org.parosproxy.paros.extension.history.ProxyListenerLog;
import org.parosproxy.paros.extension.option.DatabaseParam;
import org.parosproxy.paros.model.Model;
import org.parosproxy.paros.network.HttpMessage;
import org.parosproxy.paros.network.HttpRequestHeader;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;

/**
 * Copies of the traffic OSERT Suite's proxy sent and received, taken in for the
 * passive checks. OSERT Suite sends its traffic itself, so that everything the
 * user set for the network holds for it, and hands the engine a copy of each
 * request and its response. A copy is recorded by the engine's own recorder
 * for traffic through its proxy, so it is kept, shown in the site tree and
 * passively checked exactly as such traffic would be.
 *
 * <p>A copy comes as a file in a folder of the engine's own home, named by
 * OSERT Suite at random, rather than in the call itself: a call's parameters are
 * read as text, which for a body of some megabytes takes many seconds, and the
 * copies behind it would wait. Only a name of that form, in that folder, is
 * read; the file is removed once read.
 */
final class Copies {

    private Copies() { }

    /** The form of a copy's file: a marker, the address, when it was sent and how long it took, then the request and the response. */
    static final int MARK = 0x4f534331;   // "OSC1"

    private static ProxyListenerLog recorder;
    private static Path folder;

    private static synchronized ProxyListenerLog recorder() {
        if (recorder == null) {
            ExtensionHistory history = Control.getSingleton().getExtensionLoader().getExtension(ExtensionHistory.class);
            recorder = new ProxyListenerLog(Model.getSingleton(), null, history);
        }
        return recorder;
    }

    /** The folder copies are put in, made for the engine's user alone; copies a stopped engine left there are cleared the first time. */
    static synchronized Path folder() throws IOException {
        if (folder == null) {
            Path f = Path.of(Constant.getZapHome(), "osertsuite-copies").toAbsolutePath().normalize();
            Files.createDirectories(f);
            try { Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rwx------")); } catch (UnsupportedOperationException ignored) { }
            try (DirectoryStream<Path> old = Files.newDirectoryStream(f, "*.copy")) {
                for (Path p : old) Files.deleteIfExists(p);
            }
            folder = f;
        }
        return folder;
    }

    /** The most of a request's body and of a response's body the engine keeps; a larger one is not recorded, as for traffic through its proxy. */
    static int requestLimit() { return database().getRequestBodySize(); }

    static int responseLimit() { return database().getResponseBodySize(); }

    private static DatabaseParam database() { return Model.getSingleton().getOptionsParam().getDatabaseParam(); }

    /** Record the copy in the file of this name in the folder; false when it was larger than the engine keeps. The file is removed. */
    static boolean recordFile(String name) throws Exception {
        if (name == null || !name.matches("[0-9a-f]{32}\\.copy")) throw new IllegalArgumentException("file");
        Path file = folder().resolve(name);
        try (InputStream raw = Files.newInputStream(file); DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(raw, 1 << 16))) {
            if (in.readInt() != MARK) throw new IllegalArgumentException("file");
            String url = new String(in.readNBytes(in.readInt()), StandardCharsets.UTF_8);
            long sent = in.readLong(), took = in.readLong();
            int requestLength = in.readInt(), responseLength = in.readInt();
            if (requestLength < 0 || responseLength < 0) throw new IllegalArgumentException("file");
            byte[] request = in.readNBytes(requestLength);
            int rq = headEnd(request);
            if (rq >= 0 && request.length - rq > requestLimit()) return false;
            byte[] response = in.readNBytes(responseLength);
            int rs = headEnd(response);
            if (rs >= 0 && response.length - rs > responseLimit()) return false;
            record(url, request, response, sent, took);
            return true;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** Record one exchange: {@code request} and {@code response} as they went over the wire, for the address {@code url}. */
    static void record(String url, byte[] request, byte[] response, long sentMillis, long tookMillis) throws Exception {
        int rq = headEnd(request), rs = headEnd(response);
        if (rq < 0 || rs < 0) throw new IllegalArgumentException("a request and a response, each with its head");
        URI uri = new URI(url, true);
        HttpRequestHeader head = new HttpRequestHeader(new String(request, 0, rq, StandardCharsets.ISO_8859_1),
                "https".equalsIgnoreCase(uri.getScheme()));
        head.setURI(uri);
        HttpMessage msg = new HttpMessage();
        msg.setRequestHeader(head);
        msg.setRequestBody(Arrays.copyOfRange(request, rq, request.length));
        msg.setResponseHeader(new String(response, 0, rs, StandardCharsets.ISO_8859_1));
        msg.setResponseBody(Arrays.copyOfRange(response, rs, response.length));
        // A packed body is read as the engine reads one that arrives: through its encodings.
        HttpMessage.setContentEncodings(msg.getRequestHeader(), msg.getRequestBody());
        HttpMessage.setContentEncodings(msg.getResponseHeader(), msg.getResponseBody());
        msg.setTimeSentMillis(sentMillis);
        msg.setTimeElapsedMillis((int) Math.max(0, Math.min(Integer.MAX_VALUE, tookMillis)));
        // The response is the server's own, as OSERT Suite received it: the passive checks pass over one the engine made up.
        msg.setResponseFromTargetHost(true);
        recorder().onHttpResponseReceive(msg);
    }

    /** Where the head ends and the body begins, past the blank line; -1 when there is none. */
    static int headEnd(byte[] b) {
        for (int i = 0; i + 3 < b.length; i++) {
            if (b[i] == '\r' && b[i + 1] == '\n' && b[i + 2] == '\r' && b[i + 3] == '\n') return i + 4;
        }
        return -1;
    }
}
