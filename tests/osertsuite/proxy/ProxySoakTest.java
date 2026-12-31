package osertsuite.proxy;

import osertsuite.core.HttpClient;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A soak: many browsers at once send a random mix of every kind of exchange (plain, chunked, read to the close, no body, a body big
 * enough to be streamed, one that is cut, one that is reset, a request abandoned half way, long pauses) to a server that ends
 * connections after a count and closes idle ones, through the proxy with every speed-up on. What it says is that nothing is wrong, however
 * many times, and that nothing is left behind: no answer is another's or altered, every exchange that was answered is in the history,
 * nothing hangs, and the threads and sockets come back to where they were.
 *
 * <p>Sized to run in a few seconds with the suite; {@code -Dosertsuite.soak.requests=N} sets the requests for each browser
 * (default 120) and {@code -Dosertsuite.soak.browsers=N} the browsers (default 8), for a long run (see tools/soak.sh).
 */
public final class ProxySoakTest {

    /** The sockets this process has open (Linux): jar files and the like the runtime opens as it goes are not counted. -1 where it cannot be measured. */
    private static int openDescriptors() {
        String[] fds = new File("/proc/self/fd").list();
        if (fds == null) return -1;
        int sockets = 0;
        for (String fd : fds) {
            try { if (java.nio.file.Files.readSymbolicLink(java.nio.file.Path.of("/proc/self/fd", fd)).toString().startsWith("socket:")) sockets++; }
            catch (java.io.IOException gone) { /* closed while we looked */ }
        }
        return sockets;
    }

    public void run() {
        Harness.suite("proxy soak");

        Harness.test("a random mix of every kind of exchange, from many browsers, with every speed-up on: nothing wrong, nothing hung, nothing left behind", () -> {
            int browsers = Integer.getInteger("osertsuite.soak.browsers", 8), perBrowser = Integer.getInteger("osertsuite.soak.requests", 120);
            long seed = Long.getLong("osertsuite.soak.seed", 20261211L);
            HttpClient.closeIdle();
            System.gc();
            int fdBefore = openDescriptors(), threadsBefore = Thread.getAllStackTraces().size();
            java.util.Set<String> namesBefore = threadNames();
            AtomicInteger wrong = new AtomicInteger(), answered = new AtomicInteger(), cut = new AtomicInteger(), failed = new AtomicInteger(), abandoned = new AtomicInteger();
            List<String> problems = java.util.Collections.synchronizedList(new ArrayList<>());
            try (ProxyRig rig = new ProxyRig(); FakeOrigin o = new FakeOrigin()) {
                o.maxPerConnection = 11;
                o.announceClose = true;     // a server that ends a connection after a count says so
                o.idleCloseMs = 1500;       // and one that closes an idle connection does it without a word, but not within a second
                o.delayMs = 1;
                List<Thread> ts = new ArrayList<>();
                for (int t = 0; t < browsers; t++) {
                    final int id = t;
                    Thread th = new Thread(() -> {
                        Random r = new Random(seed + id);
                        ProxyRig.Browser b = null;
                        try {
                            b = rig.browser();
                            for (int i = 0; i < perBrowser; i++) {
                                String mark = id + "-" + i;
                                int kind = r.nextInt(100);
                                try {
                                    if (kind < 30) {            // GET or POST echoed back
                                        boolean post = r.nextBoolean();
                                        String body = post ? "body-" + mark + "-" + "x".repeat(r.nextInt(3000)) : "";
                                        ProxyRig.Response a = b.send(post ? "POST" : "GET", o.port(), "/echo/" + mark, body);
                                        if (a.status() != 200 || !a.body().contains("/echo/" + mark + " HTTP/1.1") || (post && !a.body().endsWith(body))) bad(problems, wrong, "echo " + mark + " " + a.status());
                                        else answered.incrementAndGet();
                                    } else if (kind < 45) {     // chunked
                                        String body = "chunk-" + mark;
                                        ProxyRig.Response a = b.send("POST", o.port(), "/chunked/" + mark, body);
                                        if (a.status() != 200 || !a.body().endsWith(body)) bad(problems, wrong, "chunked " + mark);
                                        else answered.incrementAndGet();
                                    } else if (kind < 53) {     // up to the close
                                        ProxyRig.Response a = b.send("GET", o.port(), "/close/" + mark, "");
                                        if (a.status() != 200 || !a.body().contains("/close/" + mark)) bad(problems, wrong, "close " + mark);
                                        else answered.incrementAndGet();
                                    } else if (kind < 60) {     // no body
                                        int code = r.nextBoolean() ? 204 : 304;
                                        ProxyRig.Response a = b.send("GET", o.port(), "/" + code, "");
                                        if (a.status() != code) bad(problems, wrong, "status " + code + " got " + a.status());
                                        else answered.incrementAndGet();
                                    } else if (kind < 66) {     // HEAD
                                        ProxyRig.Response a = b.send("HEAD", o.port(), "/echo/" + mark, "");
                                        if (a.status() != 200 || !a.body().isEmpty()) bad(problems, wrong, "head " + mark);
                                        else answered.incrementAndGet();
                                    } else if (kind < 80) {     // a body big enough to be streamed, or just under
                                        int n = r.nextBoolean() ? 400_000 : 20_000;
                                        ProxyRig.Response a = b.send("GET", o.port(), "/gated/" + n, "");
                                        if (a.status() != 200 || a.body().length() != n || !a.body().equals(new String(FakeOrigin.pattern(n), java.nio.charset.StandardCharsets.ISO_8859_1))) bad(problems, wrong, "big " + n + " " + mark);
                                        else answered.incrementAndGet();
                                    } else if (kind < 85) {     // a server that dies in the middle of a body
                                        ProxyRig.Response a = b.send("GET", o.port(), "/gateddie/400000", "");
                                        if (a.status() == 200 && a.body().length() >= 400_000) bad(problems, wrong, "a cut body came whole " + mark);
                                        else cut.incrementAndGet();
                                        b.close();
                                        b = rig.browser();
                                    } else if (kind < 89) {     // a server that resets with no answer
                                        ProxyRig.Response a = b.send("GET", o.port(), "/reset/" + mark, "");
                                        if (a.status() == 200) bad(problems, wrong, "an answer from a reset " + mark);
                                        else failed.incrementAndGet();
                                        b.close();
                                        b = rig.browser();
                                    } else if (kind < 96) {     // a browser that goes before the answer
                                        b.write("GET", o.port(), "/echo/gone-" + mark, "");
                                        b.leave();
                                        abandoned.incrementAndGet();
                                        b = rig.browser();
                                    } else {                    // a pause, so that idle connections are closed behind the proxy's back
                                        Thread.sleep(id < 2 && r.nextInt(8) == 0 ? 1700 : 5);
                                    }
                                } catch (java.io.IOException cutOff) {
                                    // an answer the proxy could not finish (the server went): acceptable only for the kinds that are meant to fail
                                    if (kind < 80) bad(problems, wrong, "an exchange that should be whole broke: " + cutOff + " kind " + kind + " " + mark);
                                    try { b.close(); } catch (Exception ignored) { }
                                    b = rig.browser();
                                }
                            }
                        } catch (Throwable e) {
                            problems.add("browser " + id + " died: " + e);
                            wrong.incrementAndGet();
                        } finally {
                            if (b != null) try { b.close(); } catch (Exception ignored) { }
                        }
                    }, "soak-browser-" + id);
                    th.setDaemon(true);
                    ts.add(th);
                    th.start();
                }
                long end = System.currentTimeMillis() + 180_000;
                for (Thread th : ts) th.join(Math.max(1, end - System.currentTimeMillis()));
                for (Thread th : ts) Expect.isFalse(th.isAlive(), "no browser hangs: " + th.getName());
                Expect.equal(wrong.get(), 0, "no answer wrong or another's; first problems: " + problems.subList(0, Math.min(5, problems.size())));
                Expect.isTrue(answered.get() > browsers * perBrowser / 3, "a good share of the exchanges were answered whole: " + answered.get());
                Thread.sleep(500);
                Expect.isTrue(rig.ctx.store().size() >= answered.get(), "every answered exchange is in the history: " + rig.ctx.store().size() + " for " + answered.get());
            } catch (Exception e) { throw new RuntimeException(e); }
            HttpClient.closeIdle();
            // Nothing left behind: the sockets and threads of a test that is over are gone, give or take what the runtime itself keeps.
            long end = System.currentTimeMillis() + 8000;
            int fd = openDescriptors(), threads = Thread.getAllStackTraces().size();
            while ((fdBefore >= 0 && fd > fdBefore + 8 || !leftBehind(namesBefore).isEmpty()) && System.currentTimeMillis() < end) {
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
                System.gc();
                fd = openDescriptors();
                threads = Thread.getAllStackTraces().size();
            }
            if (fdBefore >= 0) Expect.isTrue(fd <= fdBefore + 8, "no sockets left open: " + fdBefore + " before, " + fd + " after");
            Expect.isTrue(leftBehind(namesBefore).isEmpty(), "no thread of the proxy or the test left running: " + threadsBefore + " threads before, " + threads + " after, new kinds: " + leftBehind(namesBefore));
        });
    }

    /** The kinds of thread there are now and were not before, without the pools the runtime starts for itself on first use (virtual-thread schedulers and pollers). */
    private static java.util.Set<String> leftBehind(java.util.Set<String> before) {
        java.util.Set<String> now = threadNames();
        now.removeAll(before);
        now.removeIf(n -> n.startsWith("ForkJoinPool") || n.contains("Poller") || n.startsWith("VirtualThread") || n.equals("Common-Cleaner") || n.startsWith("Notification Thread"));
        return now;
    }

    private static java.util.Set<String> threadNames() {
        java.util.Set<String> names = new java.util.TreeSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) names.add(t.getName().replaceAll("\\d+", "#"));
        return names;
    }

    private static void bad(List<String> problems, AtomicInteger wrong, String what) {
        problems.add(what);
        wrong.incrementAndGet();
    }
}
