package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Regression tests for message framing edge cases: bare-LF and mixed
 * line endings in the head, and case-insensitive absolute-form targets.
 */
public final class MessageFramingRegressionTest {

    private static HttpMessage msg(String raw) {
        return new HttpMessage(Bytes.bytes(raw));
    }

    public void run() {
        Harness.suite("message framing regressions");

        Harness.test("a bare-LF head ends at its blank line, even when the body holds CRLF blank lines", () -> {
            HttpMessage m = msg("POST /x HTTP/1.1\nHost: t\nContent-Type: text/plain\n\npara1\r\n\r\npara2");
            Expect.equal(m.bodyText(), "para1\r\n\r\npara2", "the body after a bare-LF head");
            m.setHeader("X-New", "1");
            Expect.equal(m.bodyText(), "para1\r\n\r\npara2", "setHeader keeps the whole body");
            Expect.equal(m.header("X-New"), "1", "the new header is set");
        });

        Harness.test("a head whose blank line mixes LF and CRLF still ends the headers", () -> {
            HttpMessage m = msg("POST /x HTTP/1.1\nHost: t\nContent-Type: text/plain\n\r\nBODYDATA");
            Expect.equal(m.bodyText(), "BODYDATA", "the body after a mixed blank line");
            m.setHeader("X-New", "1");
            Expect.equal(m.bodyText(), "BODYDATA", "setHeader does not delete the body");
        });

        Harness.test("an absolute-form target with an uppercase scheme still yields its path", () -> {
            HttpMessage m = msg("GET HTTP://example.com/admin HTTP/1.1\r\nHost: example.com\r\n\r\n");
            Expect.equal(m.path(), "/admin", "path of an uppercase-scheme absolute target");
            HttpMessage mixed = msg("GET HtTpS://example.com/a/b?x=1 HTTP/1.1\r\nHost: example.com\r\n\r\n");
            Expect.equal(mixed.path(), "/a/b", "path of a mixed-case absolute target");
        });

        Harness.test("an uppercase absolute-form target does not slip past a file exclusion", () -> {
            Scope s = new Scope();
            s.include().add(new Scope.Rule("any", "example\\.com", "", ""));
            s.exclude().add(new Scope.Rule("any", "", "", "^/admin"));
            HttpService site = new HttpService("example.com", 80, false);
            HttpMessage upper = msg("GET HTTP://example.com/admin HTTP/1.1\r\nHost: example.com\r\n\r\n");
            Expect.isFalse(s.isInScope(site, upper.path()), "the excluded path stays excluded");
            HttpMessage lower = msg("GET http://example.com/admin HTTP/1.1\r\nHost: example.com\r\n\r\n");
            Expect.isFalse(s.isInScope(site, lower.path()), "the lowercase form is excluded too");
        });

        Harness.test("a record claiming more than the file holds is refused before it is allocated", () -> {
          try {
            Path p = Files.createTempFile("bodystore-test-", ".store");
            p.toFile().deleteOnExit();
            Files.delete(p);
            ProjectStore s = new ProjectStore(p, 1024 * 1024);
            long off = s.append(ProjectStore.BODY, Bytes.bytes("alpha"));
            s.close();
            // Claim a near-maximum payload at the first record: the file is a
            // few bytes long, so the claim cannot be met.
            try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) {
                raf.seek(off);
                raf.writeInt((512 << 20) - 1);
            }
            ProjectStore r = new ProjectStore(p, 1024 * 1024);
            boolean refused = false;
            var mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long before = mx.getCurrentThreadAllocatedBytes();
            try {
                r.readBody(off, 5);
            } catch (java.io.IOException expected) {
                refused = true;
            }
            long allocated = mx.getCurrentThreadAllocatedBytes() - before;
            Expect.isTrue(refused, "an over-claiming record length is an IOException, not a huge allocation");
            Expect.isTrue(allocated < (32L << 20), "refusing it allocates no huge buffer (allocated " + allocated + " bytes)");
            r.close();
          } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
