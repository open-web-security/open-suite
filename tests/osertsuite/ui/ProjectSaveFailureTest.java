package osertsuite.ui;

import osertsuite.core.*;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.File;
import java.io.Serializable;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * A save writes a whole project or none: Save As over a project file that is
 * already there (the overwrite the Save dialog offers) must leave that project
 * as it was when the write fails part way, rather than an empty or half-written
 * file in its place.
 */
public final class ProjectSaveFailureTest {

    private static final HttpService SVC = new HttpService("example.com", 443, true);

    private static LogEntry entry(String path, int bodyLen) {
        LogEntry e = new LogEntry("proxy", SVC,
                new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.com\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes(
                "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n" + "x".repeat(bodyLen))));
        return e;
    }

    private static File tmp() throws Exception {
        File f = Files.createTempFile("osertsuite-savefail", ".osertsuite").toFile();
        f.delete();   // bindNew creates it fresh
        f.deleteOnExit();
        return f;
    }

    /** A tool whose state cannot be written, as one holding something a project file will not take is. */
    private static final class BrokenState implements ToolModule {
        @Override public String name() { return "broken"; }
        @Override public Tab[] tabs() { return new Tab[0]; }
        @Override public Serializable saveState() { throw new IllegalStateException("this tool's state cannot be written"); }
    }

    public void run() {
        Harness.suite("project file: a save that fails part way");

        Harness.test("a failed save onto an existing project leaves the project that was there", () -> {
            try {
                File f = tmp();
                SuiteContext first = new SuiteContext();
                StateIO.bindNew(first, f, StateIO.SaveOptions.fromSettings(first));
                first.store().add(entry("/kept/a", 500));
                first.store().add(entry("/kept/b", 700));
                StateIO.save(first, f);
                first.store().closeStore();
                Expect.isTrue(f.length() > 64, "the project that is there holds records");
                byte[] before = Files.readAllBytes(f.toPath());

                // Save As onto that name, and the write fails part way through.
                SuiteContext second = new SuiteContext();
                second.store().add(entry("/new", 300));
                second.registerTool(new BrokenState());
                boolean failed = false;
                try {
                    StateIO.saveOrBind(second, f, StateIO.SaveOptions.fromSettings(second));
                } catch (Exception expected) {
                    failed = true;
                }
                Expect.isTrue(failed, "the save reports that it failed");
                Expect.isTrue(Arrays.equals(Files.readAllBytes(f.toPath()), before),
                        "the project file is left exactly as it was (" + f.length() + " bytes, was " + before.length + ")");
                Expect.isFalse(new File(f.getParentFile(), f.getName() + ".saving").exists(),
                        "no half-written file is left beside it");

                // And it still opens with what it held.
                SuiteContext back = new SuiteContext();
                Expect.equal(StateIO.restore(back, f), 2, "the project that was there still opens");
                Expect.equal(back.store().all().get(0).pathAndQuery(), "/kept/a", "with its first item");
                Expect.equal(back.store().all().get(1).pathAndQuery(), "/kept/b", "and its second");
                back.store().closeStore();
                f.delete();
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
