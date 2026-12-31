package osertsuite.ui;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Settings;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.Set;

/** The headers the Pretty view of a message that is only read leaves out, and the mark above the message that switches it. */
public final class HeaderHidingTest {

    private static final String RESPONSE = "HTTP/1.1 200 OK\nDate: now\nServer: x\nContent-Type: text/plain\nVary: a,\n  b\nSet-Cookie: s=1\n\nbody: not a header\nServer: not one either\n";

    public void run() {
        Harness.suite("hiding headers");

        Harness.test("the headers named are left out of the header block with nothing in their place, and the rest is as it was", () -> {
            Expect.equal(HeaderHiding.collapse(RESPONSE, Set.of("date", "server", "vary")),
                    "HTTP/1.1 200 OK\nContent-Type: text/plain\nSet-Cookie: s=1\n\nbody: not a header\nServer: not one either\n",
                    "three left out, with the folded line of one, the body untouched");
            Expect.equal(HeaderHiding.collapse(RESPONSE, Set.of("server")),
                    "HTTP/1.1 200 OK\nDate: now\nContent-Type: text/plain\nVary: a,\n  b\nSet-Cookie: s=1\n\nbody: not a header\nServer: not one either\n",
                    "one left out; a folded header that is not named keeps its second line");
            Expect.equal(HeaderHiding.collapse("GET / HTTP/1.1\nACCEPT: x\n\n", Set.of("accept")), "GET / HTTP/1.1\n\n", "the header is met in any case");
            Expect.equal(HeaderHiding.collapse("HTTP/1.1 200 OK\r\nDate: now\r\nA: 1\r\n\r\nbody", Set.of("date")), "HTTP/1.1 200 OK\r\nA: 1\r\n\r\nbody", "lines that end in CR LF");
            Expect.equal(HeaderHiding.collapse("GET / HTTP/1.1\nHost: a\nAccept: x", Set.of("accept")), "GET / HTTP/1.1\nHost: a\n", "the last line of a message with no blank line");
        });

        Harness.test("nothing to hide leaves the text as it is: no names, none of them present, no text", () -> {
            Expect.isTrue(HeaderHiding.collapse(RESPONSE, Set.of()) == RESPONSE, "no names");
            Expect.isTrue(HeaderHiding.collapse(RESPONSE, Set.of("x-nope")) == RESPONSE, "none present");
            Expect.isNull(HeaderHiding.collapse(null, Set.of("date")), "no text");
            Expect.equal(HeaderHiding.collapse("", Set.of("date")), "", "empty text");
            Expect.equal(HeaderHiding.collapse("GET / HTTP/1.1\nHost: a\n", Set.of("accept")), "GET / HTTP/1.1\nHost: a\n", "no blank line after the headers");
        });

        Harness.test("a line with no colon and the start line are not taken for headers, and nothing after the blank line is", () -> {
            Expect.equal(HeaderHiding.collapse("GET /a HTTP/1.1\nnot a header\nAccept: x\n\n", Set.of("get /a http/1.1", "not a header")),
                    "GET /a HTTP/1.1\nnot a header\nAccept: x\n\n", "only a line with a name and a colon can be hidden");
            Expect.equal(HeaderHiding.collapse("POST / HTTP/1.1\nHost: a\n\nAccept: in the body\n", Set.of("accept")),
                    "POST / HTTP/1.1\nHost: a\n\nAccept: in the body\n", "the body is not looked at");
        });

        Harness.test("the lines that are left keep their numbers, so a gutter of the message's own lines shows the gap", () -> {
            String text = "HTTP/1.1 200 OK\nDate: now\nServer: x\nA: 1\n\n{\n  \"k\": 1\n}";
            int[] numbers = {1, 2, 3, 4, 5, 6, 0, 0};   // the body was laid out on three lines from one
            HeaderHiding.Shown shown = HeaderHiding.collapse(text, numbers, Set.of("date", "server"));
            Expect.equal(shown.text(), "HTTP/1.1 200 OK\nA: 1\n\n{\n  \"k\": 1\n}", "the two are gone");
            Expect.equal(java.util.Arrays.toString(shown.numbers()), "[1, 4, 5, 6, 0, 0]", "1, then 4: the numbers of what is left");
            Expect.isNull(HeaderHiding.collapse(text, null, Set.of("date")).numbers(), "lines numbered as they stand stay so");
            // A long header broken over lines for display: the pieces after the first carry no number, and go with it.
            HeaderHiding.Shown wrapped = HeaderHiding.collapse("GET / HTTP/1.1\nCookie: aaaa\nbbbb\nHost: a\n\n", new int[]{1, 2, 0, 3, 4, 5}, Set.of("cookie"));
            Expect.equal(wrapped.text(), "GET / HTTP/1.1\nHost: a\n\n", "both pieces of the long header");
            Expect.equal(java.util.Arrays.toString(wrapped.numbers()), "[1, 3, 4, 5]", "and the numbers after it");
            int[] same = {1, 2, 3};
            Expect.isTrue(HeaderHiding.collapse("GET / HTTP/1.1\nHost: a\n", same, Set.of("accept")).numbers() == same, "nothing hidden: the numbers as they were");
        });

        Harness.test("the names come from the settings: none when off, the usual list for one never edited, and the saved list in any case", () -> {
            Settings s = new Settings();
            try {
            Expect.equal(HeaderHiding.namesFor(s, true).size(), 0, "off: none");
            Expect.isFalse(HeaderHiding.on(s, true), "off");
            Expect.equal(HeaderHiding.listFor(s, true), new java.util.LinkedHashSet<>(HeaderHiding.DEFAULT_REQUEST), "the list is there all the same, for the mark above a message");
            s.setBool(HeaderHiding.REQUEST_KEY, true);
            Expect.isTrue(HeaderHiding.on(s, true), "on");
            Expect.equal(HeaderHiding.namesFor(s, true), new java.util.LinkedHashSet<>(HeaderHiding.DEFAULT_REQUEST), "on, never edited: the usual ones");
            Expect.equal(HeaderHiding.namesFor(s, false).size(), 0, "responses have their own switch");
            s.set(HeaderHiding.REQUEST_KEY + HeaderHiding.LIST, "Accept\n\n  X-Custom  \n");
            Expect.equal(HeaderHiding.namesFor(s, true), new java.util.LinkedHashSet<>(java.util.List.of("accept", "x-custom")), "the saved list, trimmed and lower-cased");
            s.setBool(HeaderHiding.RESPONSE_KEY, true);
            Expect.isTrue(HeaderHiding.namesFor(s, false).contains("server"), "the usual list for responses");
            Expect.equal(HeaderHiding.namesFor(null, true).size(), 0, "no settings: none");
            Expect.equal(HeaderHiding.DEFAULT_REQUEST.size(), 22, "the usual request headers");
            Expect.equal(HeaderHiding.DEFAULT_RESPONSE.size(), 27, "the usual response headers");
            } finally { clear(s); }
        });

        Harness.test("a message that is only read shows its Pretty view without the listed headers when the setting is on, and Raw whole; its mark is filled and switches it", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                clear(ctx.settings());
                ctx.settings().setBool(HeaderHiding.RESPONSE_KEY, true);
                ctx.settings().set(HeaderHiding.RESPONSE_KEY + HeaderHiding.LIST, "date\nserver\n");
                HttpService svc = HttpService.parse("http://app.test");
                HttpMessage response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nDate: now\r\nServer: x\r\nContent-Type: text/plain\r\n\r\nhi"));
                MessageEditor read = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
                read.setMessage(svc, response);
                String shown = read.prettyPane().getText();
                Expect.isFalse(shown.contains("Date: now") || shown.contains("Server: x"), "they are not shown: " + shown);
                Expect.isFalse(shown.contains("hidden"), "and no line stands in their place: " + shown);
                Expect.isTrue(shown.contains("Content-Type: text/plain") && shown.contains("hi"), "the rest is");
                Expect.isTrue(new String(response.raw(), java.nio.charset.StandardCharsets.ISO_8859_1).contains("Server: x"), "the message itself is untouched");
                Expect.isTrue(read.hidingHeaders(), "the editor says so");
                Expect.isTrue(read.hideButton().isEnabled(), "its mark is live");
                Expect.equal(read.hideButton().getToolTipText(), MessageEditor.HIDE_TIP, "and named");
                read.hideButton().doClick();
                Expect.isFalse(read.hidingHeaders(), "one click shows them in this editor");
                Expect.isTrue(read.prettyPane().getText().contains("Server: x"), "all of them: " + read.prettyPane().getText());
                read.hideButton().doClick();
                Expect.isFalse(read.prettyPane().getText().contains("Server: x"), "and another leaves them out again");
                // The mark is for the Pretty view: under Raw it is greyed, and the message is whole there.
                javax.swing.JTabbedPane views = tabs(read);
                views.setSelectedIndex(views.indexOfTab("Raw"));
                Expect.isFalse(read.hideButton().isEnabled(), "greyed under Raw");
                views.setSelectedIndex(views.indexOfTab("Pretty"));
                Expect.isTrue(read.hideButton().isEnabled(), "live again under Pretty");
                Expect.isFalse(read.prettyPane().getText().contains("Server: x"), "still left out there");
            } finally { clear(ctx.settings()); ctx.scanChecks().close(); }
        });

        Harness.test("with the setting off nothing is left out until the mark is clicked, and then the list is the one on the settings page", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                clear(ctx.settings());
                HttpService svc = HttpService.parse("http://app.test");
                HttpMessage request = new HttpMessage(Bytes.bytes("GET / HTTP/1.1\r\nHost: app.test\r\nAccept: text/html\r\nAccept-Language: en\r\nX-Custom: 1\r\n\r\n"));
                MessageEditor read = new MessageEditor(ctx, MessageEditor.REQUEST, false);
                read.setMessage(svc, request);
                Expect.isTrue(read.prettyPane().getText().contains("Accept: text/html"), "whole to begin with");
                Expect.isFalse(read.hidingHeaders(), "and the editor says so");
                read.hideButton().doClick();
                String shown = read.prettyPane().getText();
                Expect.isFalse(shown.contains("Accept: text/html") || shown.contains("Accept-Language"), "the usual request headers are left out: " + shown);
                Expect.isTrue(shown.contains("Host: app.test") && shown.contains("X-Custom: 1"), "the others are shown");
            } finally { clear(ctx.settings()); ctx.scanChecks().close(); }
        });

        Harness.test("an editor on screen follows the setting until its own mark is clicked; a message being edited is always whole, with its mark greyed", () -> {
            SuiteContext ctx = new SuiteContext();
            try {
                clear(ctx.settings());
                HttpService svc = HttpService.parse("http://app.test");
                HttpMessage response = new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nDate: now\r\nServer: x\r\n\r\nhi"));
                MessageEditor read = new MessageEditor(ctx, MessageEditor.RESPONSE, false), other = new MessageEditor(ctx, MessageEditor.RESPONSE, false);
                read.setMessage(svc, response);
                other.setMessage(svc, response);
                javax.swing.JFrame frame = new javax.swing.JFrame();
                try {
                    javax.swing.SwingUtilities.invokeAndWait(() -> { frame.setLayout(new java.awt.GridLayout(1, 2)); frame.add(read); frame.add(other); frame.pack(); });
                    javax.swing.SwingUtilities.invokeAndWait(() -> { other.hideButton().doClick(); other.hideButton().doClick(); });   // its own choice now: shown
                    ctx.settings().setBool(HeaderHiding.RESPONSE_KEY, true);
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.isFalse(read.prettyPane().getText().contains("Server: x"), "the one that follows the setting leaves them out at once");
                    Expect.isTrue(other.prettyPane().getText().contains("Server: x"), "the one with a choice of its own keeps it");
                    ctx.settings().set(HeaderHiding.RESPONSE_KEY + HeaderHiding.LIST, "date\n");
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                    Expect.isTrue(read.prettyPane().getText().contains("Server: x") && !read.prettyPane().getText().contains("Date: now"), "and a changed list is taken up: " + read.prettyPane().getText());
                } finally { frame.dispose(); }
                MessageEditor edited = new MessageEditor(ctx, MessageEditor.RESPONSE, true);
                edited.setMessage(svc, response);
                Expect.isTrue(edited.prettyPane().getText().contains("Date: now"), "an editable one is whole whatever the setting");
                Expect.isFalse(edited.hideButton().isEnabled(), "and its mark is greyed");
                Expect.isTrue(edited.hideButton().getToolTipText().contains(Unbuilt.EDITOR_HIDE_EDITING.code()), "with the roadmap's name for it: " + edited.hideButton().getToolTipText());
            } catch (Exception x) { throw new RuntimeException(x); }
            finally { clear(ctx.settings()); ctx.scanChecks().close(); }
        });
    }

    private static javax.swing.JTabbedPane tabs(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.JTabbedPane p && p.indexOfTab("Raw") >= 0) return p;
            if (k instanceof java.awt.Container kc) { javax.swing.JTabbedPane p = tabs(kc); if (p != null) return p; }
        }
        return null;
    }

    /** The test settings are one store for the whole run: nothing is left in it for the next test. */
    private static void clear(Settings s) {
        for (String key : new String[]{HeaderHiding.REQUEST_KEY, HeaderHiding.RESPONSE_KEY, HeaderHiding.REQUEST_KEY + HeaderHiding.LIST, HeaderHiding.RESPONSE_KEY + HeaderHiding.LIST})
            s.remove(key);
    }
}
