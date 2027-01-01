package osertsuite.ui;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Importing another project adds to the one that is open: what was in it stays, and the other file is only read. */
public final class ProjectImportTest {

    private static final HttpService SHOP = new HttpService("shop.test", 80, false);

    private interface Body { void run(Path dir) throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            try {
                Path dir = Files.createTempDirectory("ot-import");
                try { body.run(dir); }
                finally { try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); } }
            } catch (RuntimeException | Error e) { throw e; }
            catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static LogEntry entry(String tool, String path) {
        LogEntry e = new LogEntry(tool, SHOP, new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: shop.test\r\n\r\n").getBytes()));
        e.setResponse(new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\nthe answer to " + path).getBytes()));
        return e;
    }

    private static Issue issue(String title, String path, String source) {
        // One finding for the whole site, seen at any number of places.
        Issue i = Issue.builder(title).low().firm().service(SHOP).path(path).param("q").dedupe(Issue.Dedupe.SITE).build();
        i.setSource(source);
        return i;
    }

    /** Put this in a field as a file of another version, or a damaged one, may have it. */
    private static <T> T blank(T of, Class<T> type, String field, Object value) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(field);
            f.setAccessible(true);
            f.set(of, value);
            return of;
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    /** A project on disk with this in it, closed again. */
    private static File project(Path dir, String name, java.util.function.Consumer<SuiteContext> with) throws Exception {
        File f = dir.resolve(name).toFile();
        SuiteContext ctx = new SuiteContext();
        LogEntry.resetCounter();   // each project numbers its history from one
        StateIO.bindNew(ctx, f, null);
        with.accept(ctx);
        StateIO.save(ctx, f);
        ctx.store().closeStore();
        return f;
    }

    private static SuiteContext open(File f) throws Exception {
        SuiteContext ctx = new SuiteContext();
        StateIO.restore(ctx, f);
        ctx.setProjectFile(f);
        return ctx;
    }

    /** Each item of the history: its path, and whether its own answer is with it. */
    private static List<String> history(SuiteContext ctx) {
        List<String> out = new ArrayList<>();
        for (LogEntry e : ctx.store().all()) {
            String path = e.request().path();
            out.add(path + (new String(e.response().raw()).endsWith("the answer to " + path) ? "" : " without its answer"));
        }
        return out;
    }

    public void run() {
        Harness.suite("importing a project");

        test("the other project's history and issues are added to the open one's file, which keeps its own, and the other file is not changed", dir -> {
            File mine = project(dir, "mine.osertsuite", ctx -> {
                ctx.scope().includeSite(new HttpService("mine.test", 80, false));
                ctx.store().add(entry("proxy", "/a1"));
                ctx.store().add(entry("repeater", "/a2"));
                ctx.addIssue(issue("Weak cookie", "/a1", "Scan 1"));
            });
            File other = project(dir, "other.osertsuite", ctx -> {
                ctx.scope().includeSite(new HttpService("other.test", 80, false));
                LogEntry noted = entry("proxy", "/b1");
                noted.setNotes("look here");
                ctx.store().add(noted);
                ctx.store().add(entry("proxy", "/b2"));
                ctx.store().add(entry("audit", "/probe"));
                ctx.addIssue(issue("Weak cookie", "/b1", "Scan 1"));
                ctx.addIssue(issue("SQL injection", "/b2", "Scan 1"));
            });
            byte[] before = Files.readAllBytes(other.toPath());
            SuiteContext ctx = open(mine);
            ctx.store().add(entry("proxy", "/a3"));
            StateIO.Imported in = StateIO.importProject(ctx, other);
            Expect.equal(in, new StateIO.Imported(2, 1, 0), "what was added");
            ctx.store().add(entry("proxy", "/a4"));   // work goes on
            StateIO.save(ctx, ctx.projectFile());
            ctx.store().closeStore();
            Expect.isTrue(Arrays.equals(Files.readAllBytes(other.toPath()), before), "the other project's file is as it was");

            SuiteContext again = open(mine);
            Expect.equal(history(again), List.of("/a1", "/a2", "/a3", "/b1", "/b2", "/a4"), "the history in my project's file");
            Expect.equal(again.store().all().stream().map(LogEntry::number).distinct().count(), 6L, "each under a number of its own");
            Expect.equal(again.store().all().get(3).notes(), "look here", "with the notes made on it");
            Expect.equal(again.issues().stream().map(i -> i.title() + " by " + i.source() + " at " + i.locations()).toList(),
                    List.of("Weak cookie by Scan 1 at [/a1 [q], /b1 [q]]", "SQL injection by Imported at [/b2 [q]]"), "the issues, one known already being seen at the other's place too");
            Expect.isFalse(again.issues().get(1).foundBy("Scan 1"), "another project's scan is not taken for this one's");
            Expect.isTrue(again.scope().isInScope(new HttpService("mine.test", 80, false), "/") && !again.scope().isInScope(new HttpService("other.test", 80, false), "/"), "the scope is mine");
            again.store().closeStore();
        });

        test("nothing is lost to a save that writes the file out afresh while the import runs, nor of what is recorded meanwhile", dir -> {
            File mine = project(dir, "mine.osertsuite", ctx -> { for (int i = 0; i < 50; i++) ctx.store().add(entry("proxy", "/a" + i)); });
            File other = project(dir, "other.osertsuite", ctx -> { for (int i = 0; i < 1500; i++) ctx.store().add(entry("proxy", "/b" + i)); });
            SuiteContext ctx = open(mine);
            java.util.concurrent.atomic.AtomicBoolean over = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicReference<Exception> failed = new java.util.concurrent.atomic.AtomicReference<>();
            Thread saves = new Thread(() -> {
                try { while (!over.get()) { StateIO.bindNew(ctx, mine, null); Thread.sleep(1); } } catch (Exception e) { failed.set(e); }
            });
            saves.setDaemon(true);
            saves.start();
            StateIO.Imported in;
            try { in = StateIO.importProject(ctx, other); }
            finally { over.set(true); saves.join(); }
            if (failed.get() != null) throw failed.get();
            Expect.equal(in.entries(), 1500, "what was added");
            Expect.equal(ctx.store().size(), 1550, "what is in the history");
            StateIO.save(ctx, mine);
            ctx.store().closeStore();
            SuiteContext again = open(mine);
            Expect.equal(again.store().size(), 1550, "what is in the file");
            Expect.equal(history(again).stream().filter(p -> p.endsWith("without its answer")).count(), 0L, "each with its own answer");
            again.store().closeStore();
        });

        test("the listeners are told that history was joined, not that traffic was recorded or the history replaced", dir -> {
            File other = project(dir, "other.osertsuite", ctx -> { ctx.store().add(entry("proxy", "/b1")); ctx.store().add(entry("crawl", "/b2")); });
            SuiteContext ctx = open(project(dir, "mine.osertsuite", c -> c.store().add(entry("proxy", "/a1"))));
            List<String> told = new ArrayList<>();
            ctx.store().addListener(new osertsuite.core.MessageStore.Listener() {
                @Override public void entryAdded(LogEntry e) { told.add("recorded"); }
                @Override public void entryUpdated(LogEntry e) { told.add("updated"); }
                @Override public void reloaded(List<LogEntry> all) { told.add("replaced"); }
                @Override public void joined(List<LogEntry> more) { told.add("joined " + more.size()); }
            });
            long stamp = ctx.changeStamp();
            StateIO.importProject(ctx, other);
            Expect.equal(told, List.of("joined 2"), "what they were told");
            Expect.isTrue(ctx.changeStamp() != stamp, "and the project has something to save");
            ctx.store().closeStore();
        });

        test("a damaged project adds what can be read of its history, or nothing when its issues are damaged", dir -> {
            File half = project(dir, "half.osertsuite", ctx -> ctx.store().add(entry("proxy", "/b1")));
            try (osertsuite.core.ProjectStore elsewhere = new osertsuite.core.ProjectStore(dir.resolve("elsewhere"), 1 << 20);
                 osertsuite.core.ProjectStore into = new osertsuite.core.ProjectStore(half.toPath(), 1 << 20)) {
                into.scan((t, o, d) -> { });
                for (int i = 0; i < 400; i++) elsewhere.append(osertsuite.core.ProjectStore.BODY, new byte[200]);   // so that its place is past the end of the other file
                into.append(osertsuite.core.ProjectStore.ENTRY, entry("proxy", "/lost").writtenTo(elsewhere, false, 0).indexBytes());
            }
            SuiteContext ctx = open(project(dir, "mine.osertsuite", c -> c.store().add(entry("proxy", "/a1"))));
            Expect.equal(StateIO.importProject(ctx, half), new StateIO.Imported(1, 0, 1), "one added, and one that is there by name only");
            Expect.equal(history(ctx), List.of("/a1", "/b1"), "the history");

            File bad = project(dir, "bad.osertsuite", c -> c.store().add(entry("proxy", "/c1")));
            try (osertsuite.core.ProjectStore into = new osertsuite.core.ProjectStore(bad.toPath(), 1 << 20)) {
                into.scan((t, o, d) -> { });
                java.io.ByteArrayOutputStream state = new java.io.ByteArrayOutputStream();
                try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(state)) {
                    SuiteContext empty = new SuiteContext();
                    for (Object o : new Object[]{ empty.scope(), new java.util.LinkedHashMap<String, String>(), empty.sessions().snapshot(), empty.organizer().snapshot(),
                            new ArrayList<Object>(List.of(issue("Fine", "/c1", ""), "no issue")), new java.util.LinkedHashMap<String, java.io.Serializable>(), new ArrayList<Object>() }) out.writeObject(o);
                }
                into.appendSnapshot(state.toByteArray());
            }
            String why = null;
            try { StateIO.importProject(ctx, bad); } catch (Exception e) { why = e.getMessage(); }
            Expect.isTrue(why != null && why.contains("damaged"), "refused: " + why);
            Expect.equal(history(ctx), List.of("/a1", "/b1"), "nothing of it was added");
            Expect.equal(ctx.issues().size(), 0, "no issue either");
            ctx.store().closeStore();
        });

        test("what an older version left unsaid stops nothing half way, and an item without its site is left out", dir -> {
            File other = project(dir, "other.osertsuite", ctx -> {
                ctx.store().add(entry("proxy", "/b1"));
                ctx.store().add(blank(entry("proxy", "/nowhere"), LogEntry.class, "service", null));
                Issue theirs = issue("Weak cookie", "/b1", "Scan 1");
                blank(theirs, Issue.class, "comment", null);
                blank(theirs, Issue.class, "locations", List.of("/b1 [q]"));   // one that cannot be added to
                ctx.addIssue(theirs);
            });
            SuiteContext ctx = open(project(dir, "mine.osertsuite", c -> {
                c.store().add(entry("proxy", "/a1"));
                c.addIssue(blank(issue("Weak cookie", "/a1", "Scan 1"), Issue.class, "comment", null));
            }));
            Expect.equal(StateIO.importProject(ctx, other), new StateIO.Imported(1, 0, 1), "what was added");
            Expect.equal(history(ctx), List.of("/a1", "/b1"), "the history");
            Expect.equal(ctx.issues().get(0).locations(), List.of("/a1 [q]", "/b1 [q]"), "the issue");
            File alone = project(dir, "third.osertsuite", c -> c.addIssue(blank(issue("Alone", "/c1", ""), Issue.class, "locations", List.of("/c1 [q]"))));
            StateIO.importProject(ctx, alone);
            ctx.addIssue(issue("Alone", "/c2", "Scan 2"));   // found again here, later
            Expect.equal(ctx.issues().get(1).locations(), List.of("/c1 [q]", "/c2 [q]"), "an issue that was imported is added to like any other");
            ctx.store().closeStore();
        });

        test("a project that can only be read can be imported, and one that would not fit is not begun", dir -> {
            File other = project(dir, "other.osertsuite", ctx -> ctx.store().add(entry("proxy", "/b1")));
            Expect.isTrue(other.setWritable(false), "read only");
            SuiteContext ctx = open(project(dir, "mine.osertsuite", c -> c.store().add(entry("proxy", "/a1"))));
            Expect.equal(StateIO.importProject(ctx, other).entries(), 1, "it is added");
            ctx.store().closeStore();
            other.setWritable(true);
            long mb = 1024 * 1024;
            Expect.isTrue(StateIO.fits(10 * mb, 100 * mb, 500 * mb) && !StateIO.fits(50 * mb, 100 * mb, 500 * mb), "with room to spare for what is recorded");
            Expect.isFalse(StateIO.fits(1, 0, 500 * mb), "a full disk has no room");
            Expect.isTrue(StateIO.fits(50 * mb, 0, 0), "where the system says nothing of the disk, it is tried");
        });

        test("what cannot be imported changes nothing", dir -> {
            File mine = project(dir, "mine.osertsuite", ctx -> ctx.store().add(entry("proxy", "/a1")));
            File text = Files.writeString(dir.resolve("notes.osertsuite"), "not a project").toFile();
            SuiteContext ctx = open(mine);
            for (File f : new File[]{ mine, text, dir.resolve("gone.osertsuite").toFile() }) {
                String why = null;
                try { StateIO.importProject(ctx, f); } catch (Exception e) { why = e.getMessage(); }
                Expect.isTrue(why != null && !why.isBlank(), f.getName() + " is refused, and says why: " + why);
            }
            Expect.isFalse(dir.resolve("gone.osertsuite").toFile().exists(), "a file that is not there is not made");
            Expect.equal(history(ctx), List.of("/a1"), "the history");
            ctx.store().closeStore();
        });
    }
}
