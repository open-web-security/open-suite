package opensuite.ui;

import opensuite.core.Bytes;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.Settings;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.util.Set;

/** The headers the Pretty view of a message that is only read leaves out. */
public final class HeaderHidingTest {

    private static final String RESPONSE = "HTTP/1.1 200 OK\nDate: now\nServer: x\nContent-Type: text/plain\nVary: a,\n  b\nSet-Cookie: s=1\n\nbody: not a header\nServer: not one either\n";

    public void run() {
        Harness.suite("hiding headers");

        Harness.test("the headers named are left out of the header block, a line says which, and the rest is as it was", () -> {
            Expect.equal(HeaderHiding.collapse(RESPONSE, Set.of("date", "server", "vary")),
                    "HTTP/1.1 200 OK\n(3 headers hidden: date, server, vary. The Raw view shows them.)\nContent-Type: text/plain\nSet-Cookie: s=1\n\nbody: not a header\nServer: not one either\n",
                    "three left out, with the folded line of one, the body untouched");
            Expect.equal(HeaderHiding.collapse(RESPONSE, Set.of("server")),
                    "HTTP/1.1 200 OK\nDate: now\n(1 header hidden: server. The Raw view shows them.)\nContent-Type: text/plain\nVary: a,\n  b\nSet-Cookie: s=1\n\nbody: not a header\nServer: not one either\n",
                    "a single one is said in the singular, and the note stands where it was");
            Expect.equal(HeaderHiding.collapse("GET / HTTP/1.1\nACCEPT: x\n\n", Set.of("accept")),
                    "GET / HTTP/1.1\n(1 header hidden: accept. The Raw view shows them.)\n\n", "the header is met in any case; the names are given in lower case");
        });

        Harness.test("nothing to hide leaves the text as it is: no names, none of them present, no text", () -> {
            Expect.isTrue(HeaderHiding.collapse(RESPONSE, Set.of()) == RESPONSE, "no names");
            Expect.isTrue(HeaderHiding.collapse(RESPONSE, Set.of("x-nope")) == RESPONSE, "none present");
            Expect.isNull(HeaderHiding.collapse(null, Set.of("date")), "no text");
            Expect.equal(HeaderHiding.collapse("", Set.of("date")), "", "empty text");
            Expect.equal(HeaderHiding.collapse("GET / HTTP/1.1\nHost: a\n", Set.of("accept")), "GET / HTTP/1.1\nHost: a\n", "no blank line after the headers");
        });

        Harness.test("a header with no colon, a folded line with nothing before it, and the start line are not taken for headers", () -> {
            Expect.equal(HeaderHiding.collapse("GET /a HTTP/1.1\nnot a header\nAccept: x\n\n", Set.of("get /a http/1.1", "not a header")),
                    "GET /a HTTP/1.1\nnot a header\nAccept: x\n\n", "only a line with a name and a colon can be hidden");
            Expect.equal(HeaderHiding.collapse("GET / HTTP/1.1\r\nAccept: x\r\nHost: a\r\n\r\n".replace("\r\n", "\n"), Set.of("accept")),
                    "GET / HTTP/1.1\n(1 header hidden: accept. The Raw view shows them.)\nHost: a\n\n", "a request");
        });

        Harness.test("the names come from the settings: none when off, the usual list for one never edited, and the saved list in any case", () -> {
            Settings s = new Settings();
            try {
            Expect.equal(HeaderHiding.namesFor(s, true).size(), 0, "off: none");
            s.setBool(HeaderHiding.REQUEST_KEY, true);
            Expect.equal(HeaderHiding.namesFor(s, true), new java.util.LinkedHashSet<>(HeaderHiding.DEFAULT_REQUEST), "on, never edited: the usual ones");
            Expect.equal(HeaderHiding.namesFor(s, false).size(), 0, "responses have their own switch");
            s.set(HeaderHiding.REQUEST_KEY + HeaderHiding.LIST, "Accept\n\n  X-Custom  \n");
            Expect.equal(HeaderHiding.namesFor(s, true), new java.util.LinkedHashSet<>(java.util.List.of("accept", "x-custom")), "the saved list, trimmed and lower-cased");
            s.setBool(HeaderHiding.RESPONSE_KEY, true);
            Expect.isTrue(HeaderHiding.namesFor(s, false).contains("server"), "the usual list for responses");
            Expect.equal(HeaderHiding.namesFor(null, true).size(), 0, "no settings: none");
            } finally { clear(s); }
        });

        Harness.test("a message that is only read shows its Pretty view without the hidden headers, and Raw whole; one being edited is shown whole", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                ctx.settings().setBool(HeaderHiding.RESPONSE_KEY, true);
                ctx.settings().set(HeaderHiding.RESPONSE_KEY + HeaderHiding.LIST, "date\nserver\n");
                HttpService svc = HttpService.parse("http://app.test");
                HttpMessage response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nDate: now\r\nServer: x\r\nContent-Type: text/plain\r\n\r\nhi"));
                MessageEditor read = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
                read.setMessage(svc, response);
                String shown = read.prettyPane().getText();
                Expect.isTrue(shown.contains("(2 headers hidden: date, server."), "a line says so: " + shown);
                Expect.isFalse(shown.contains("Date: now") || shown.contains("Server: x"), "and they are not shown: " + shown);
                Expect.isTrue(shown.contains("Content-Type: text/plain") && shown.contains("hi"), "the rest is");
                Expect.isTrue(new String(response.raw(), java.nio.charset.StandardCharsets.ISO_8859_1).contains("Server: x"), "the message itself is untouched");
                MessageEditor edited = new MessageEditor(ctx, MessageEditor.RESPONSE, true);
                edited.setMessage(svc, response);
                Expect.isTrue(edited.prettyPane().getText().contains("Server: x"), "an editable one is whole");
                ctx.settings().setBool(HeaderHiding.RESPONSE_KEY, false);
                MessageEditor off = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
                off.setMessage(svc, response);
                Expect.isTrue(off.prettyPane().getText().contains("Server: x"), "with the setting off it is whole");
            } finally { clear(ctx.settings()); ctx.scanChecks().close(); }
        });
    }

    /** The test settings are one store for the whole run: nothing is left in it for the next test. */
    private static void clear(Settings s) {
        for (String key : new String[]{HeaderHiding.REQUEST_KEY, HeaderHiding.RESPONSE_KEY, HeaderHiding.REQUEST_KEY + HeaderHiding.LIST, HeaderHiding.RESPONSE_KEY + HeaderHiding.LIST})
            s.remove(key);
    }
}
