package osertsuite.fuzz;

import osertsuite.core.HttpMessage;

import java.util.List;

/** The fuzz seeds and the one way every target looks into a message, for tests in other packages. */
public final class SeedsAccess {
    private SeedsAccess() {}

    public static List<byte[]> requests() { return Seeds.requests(); }
    public static List<byte[]> responses() { return Seeds.responses(); }
    public static List<byte[]> pages() { return Seeds.pages(); }
    public static byte[] bytes(String s) { return Seeds.b(s); }

    /** Everything a tool asks of a message. None of it may throw, whatever the bytes are. */
    public static void lookInto(HttpMessage m) {
        m.startLine(); m.headerText(); m.headerLines(); m.header("Host"); m.header("Content-Type"); m.headers("Cookie"); m.headers("Set-Cookie");
        m.method(); m.requestTarget(); m.path(); m.query(); m.fileExtension(); m.isRequest();
        m.statusCode(); m.statusText(); m.contentType(); m.charsetName(); m.mimeType(); m.htmlTitle();
        m.parameters(); m.hasParameters(); m.bodyText();
        HttpMessage c = m.copy();
        c.setHeader("X-Fuzz", "1"); c.removeHeader("Host"); c.setMethod("POST"); c.setRequestTarget("/a b?c=d");
        c.setBody(new byte[]{1, 2, 3}); c.updateContentLength();
        c.raw();
    }
}
