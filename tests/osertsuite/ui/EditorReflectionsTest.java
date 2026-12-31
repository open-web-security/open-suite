package osertsuite.ui;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.util.concurrent.Callable;

/** "Show reflections" in the response editor: off until chosen, remembered, and following each response shown. */
public final class EditorReflectionsTest {

    private static final HttpService SVC = new HttpService("a.test", 443, true);
    private static final HttpMessage REQ = new HttpMessage(Bytes.bytes("GET /s?q=needle&n=1 HTTP/1.1\r\nHost: a.test\r\n\r\n"));
    private static final HttpMessage RESP = new HttpMessage(Bytes.bytes(
            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 29\r\n\r\nfound needle and more needle."));

    private static <T> T edt(Callable<T> c) {
        Object[] out = new Object[1];
        try { SwingUtilities.invokeAndWait(() -> { try { out[0] = c.call(); } catch (Exception e) { throw new RuntimeException(e); } }); }
        catch (java.lang.reflect.InvocationTargetException e) {   // a failed expectation inside is reported as itself
            Throwable t = e.getCause();
            while (t.getCause() != null && t instanceof RuntimeException && !(t instanceof AssertionError)) t = t.getCause();
            if (t instanceof Error err) throw err;
            throw new RuntimeException(t);
        }
        catch (InterruptedException e) { throw new RuntimeException(e); }
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    private static SuiteContext ctx(boolean on) {
        SuiteContext c = new SuiteContext();
        c.settings().setBool("editor.showReflections", on);
        return c;
    }

    private static JToggleButton toggle(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof JToggleButton t && MessageEditor.REFLECT_TIP.equals(t.getToolTipText())) return t;
            if (k instanceof java.awt.Container cc) { JToggleButton t = toggle(cc); if (t != null) return t; }
        }
        return null;
    }

    public void run() {
        Harness.suite("editor reflections");

        Harness.test("off until chosen: the same response shows no reflections", () -> {
            edt(() -> {
                MessageEditor ed = new MessageEditor(ctx(false), MessageEditor.RESPONSE, false);
                ed.setReflectionsOffered(true);
                ed.setMessage(SVC, RESP, REQ);
                Expect.isTrue(ed.reflectedValues().isEmpty(), "nothing looked for while off");
                Expect.equal(ed.reflectionMarkCount(), 0, "nothing marked");
                return null;
            });
        });

        Harness.test("on: the values of the request found in the response are marked wherever they are printed", () -> {
            edt(() -> {
                MessageEditor ed = new MessageEditor(ctx(true), MessageEditor.RESPONSE, false);
                ed.setReflectionsOffered(true);
                ed.setMessage(SVC, RESP, REQ);
                Expect.equal(ed.reflectedValues(), java.util.List.of("needle"), "'needle' only: 'n=1' is too short");
                Expect.equal(ed.reflectionMarkCount(), 2, "both places it is printed");
                return null;
            });
        });

        Harness.test("not offered, nothing is marked even when the setting is on; and a request editor never marks", () -> {
            edt(() -> {
                MessageEditor plain = new MessageEditor(ctx(true), MessageEditor.RESPONSE, false);
                plain.setMessage(SVC, RESP, REQ);
                Expect.equal(plain.reflectionMarkCount(), 0, "a response editor that was not offered it");
                Expect.isTrue(toggle(plain) == null || !toggle(plain).isVisible(), "and shows no reflections button");
                MessageEditor req = new MessageEditor(ctx(true), MessageEditor.REQUEST, true);
                req.setReflectionsOffered(true);
                req.setMessage(SVC, REQ, RESP);
                Expect.equal(req.reflectionMarkCount(), 0, "a request is not marked");
                Expect.isTrue(toggle(req) == null || !toggle(req).isVisible(), "and shows no reflections button");
                return null;
            });
        });

        Harness.test("a response shown without its request has no reflections, and the next response is read afresh", () -> {
            edt(() -> {
                MessageEditor ed = new MessageEditor(ctx(true), MessageEditor.RESPONSE, false);
                ed.setReflectionsOffered(true);
                ed.setMessage(SVC, RESP);
                Expect.equal(ed.reflectionMarkCount(), 0, "no request to compare with");
                ed.setMessage(SVC, RESP, REQ);
                Expect.equal(ed.reflectionMarkCount(), 2, "marked once the request is known");
                ed.setMessage(SVC, new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nnone")), REQ);
                Expect.equal(ed.reflectionMarkCount(), 0, "a response that prints nothing back has no marks left over");
                ed.setMessage(SVC, new HttpMessage(new byte[0]), REQ);
                Expect.equal(ed.reflectionMarkCount(), 0, "an empty response");
                return null;
            });
        });

        Harness.test("the toolbar button shows the setting, and pressing it marks at once and is kept", () -> {
            SuiteContext c = ctx(false);
            edt(() -> {
                MessageEditor ed = new MessageEditor(c, MessageEditor.RESPONSE, false);
                ed.setReflectionsOffered(true);
                ed.setMessage(SVC, RESP, REQ);
                JToggleButton it = toggle(ed);
                Expect.isTrue(it != null && it.isVisible() && !it.isSelected(), "offered, off");
                it.doClick();
                Expect.isTrue(c.settings().getBool("editor.showReflections", false), "the choice is kept");
                Expect.equal(ed.reflectionMarkCount(), 2, "marked as soon as chosen");
                Expect.isTrue(it.isSelected(), "the button shows it on");
                it.doClick();
                Expect.equal(ed.reflectionMarkCount(), 0, "and clears when unticked");
                MessageEditor other = new MessageEditor(c, MessageEditor.RESPONSE, false);
                other.setReflectionsOffered(true);
                c.settings().setBool("editor.showReflections", true);
                other.setMessage(SVC, RESP, REQ);
                Expect.equal(other.reflectionMarkCount(), 2, "another editor follows the same choice");
                return null;
            });
        });

        Harness.test("text selected in the request is marked where the response prints it", () -> {
            edt(() -> {
                MessageEditor ed = new MessageEditor(ctx(true), MessageEditor.RESPONSE, false);
                ed.setReflectionsOffered(true);
                String[] selected = { null };
                ed.setReflectionSelection(() -> selected[0]);
                ed.setMessage(SVC, RESP, REQ);
                Expect.equal(ed.reflectionMarkCount(), 2, "the parameter alone at first");
                selected[0] = "more";
                ed.refreshReflections();
                Expect.equal(ed.reflectionMarkCount(), 3, "and the selected text once chosen");
                selected[0] = "zz";
                ed.refreshReflections();
                Expect.equal(ed.reflectionMarkCount(), 2, "a selection under three characters is not looked for");
                return null;
            });
        });

        Harness.test("the count beside the search counts the reflections as highlights when nothing is searched", () -> {
            edt(() -> {
                MessageEditor ed = new MessageEditor(ctx(true), MessageEditor.RESPONSE, false);
                ed.setReflectionsOffered(true);
                ed.setMessage(SVC, RESP, REQ);
                Expect.equal(ed.matchText(), "2 highlights", "two places it is printed");
                ed.setMessage(SVC, new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nnone")), REQ);
                Expect.equal(ed.matchText(), "0 highlights", "none");
                return null;
            });
        });
    }
}
