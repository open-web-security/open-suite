package osertsuite.locator;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.MessageStore;
import osertsuite.core.SuiteContext;
import osertsuite.locator.LocatorSearch.Hit;
import osertsuite.locator.LocatorSearch.Options;
import osertsuite.locator.LocatorSearch.Type;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.AbstractButton;
import javax.swing.JTable;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Watches and the live search of the Locator: what a watch keeps, the thread that feeds it, saving, and the page. */
public final class LocatorWatchTest {

    private static final HttpService SVC = new HttpService("example.test", 80, false);

    private static LogEntry request(String path) {
        return new LogEntry("proxy", SVC, new HttpMessage(Bytes.bytes("GET " + path + " HTTP/1.1\r\nHost: example.test\r\n\r\n")));
    }

    private static void respond(LogEntry e, String body) {
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + body)));
    }

    private static Options text(String what) { return new Options(Type.TEXT, what, false, false, false, LocatorSearch.Parts.ALL); }

    public void run() {
        Harness.suite("locator watch");

        Harness.test("a watch keeps the items that match, counts the new ones, and holds a changed item once", () -> {
            Watch w = new Watch("secret", text("secret"), false);
            LogEntry a = request("/a"), b = request("/b");
            Expect.isNull(w.consider(a, e -> true), "a request without the text is nothing");
            respond(a, "the Secret is here");
            Hit h = w.consider(a, e -> true);
            Expect.notNull(h, "the response arrived and holds it");
            Expect.equal(h.entry(), a, "the hit is for the item");
            w.consider(a, e -> true);
            respond(b, "nothing");
            Expect.isNull(w.consider(b, e -> true), "another item without it");
            Expect.equal(w.count(), 1, "the item changed twice and is held once");
            Expect.equal(w.unread(), 1, "and is new once");
            w.markRead();
            Expect.equal(w.unread(), 0, "looked at");
            LogEntry c = request("/c"); respond(c, "secret again");
            w.consider(c, e -> true);
            Expect.equal(w.hits().size(), 2, "two hits, in the order found");
            Expect.equal(w.hits().get(1).entry(), c, "…the newer last");
            Expect.equal(w.unread(), 1, "one new since");
        });

        Harness.test("a hit goes when a later change means the item no longer matches, and an inverted watch follows the same rule", () -> {
            Watch not = new Watch("without", new Options(Type.TEXT, "secret", false, false, true, LocatorSearch.Parts.ALL), false);
            LogEntry a = request("/a");
            Expect.notNull(not.consider(a, e -> true), "a request alone does not hold the text: a hit for the inverted search");
            Expect.equal(not.unread(), 1, "new");
            respond(a, "the secret");
            Expect.isNull(not.consider(a, e -> true), "the response holds it: no longer a hit");
            Expect.equal(not.count(), 0, "and it is gone");
            Expect.equal(not.unread(), 0, "its newness with it");
        });

        Harness.test("scope: a watch for the suite scope looks only at what is in it; a paused watch looks at nothing", () -> {
            Watch scoped = new Watch("in scope", text("qqq"), true), all = new Watch("all", text("qqq"), false);
            LogEntry inside = request("/in"), outside = request("/out");
            respond(inside, "qqq"); respond(outside, "qqq");
            java.util.function.Predicate<LogEntry> scope = e -> e == inside;
            Expect.notNull(scoped.consider(inside, scope), "in scope");
            Expect.isNull(scoped.consider(outside, scope), "out of scope");
            Expect.notNull(all.consider(outside, scope), "a watch of everything does not ask");
            all.setEnabled(false);
            Expect.isNull(all.consider(inside, scope), "paused");
            all.setEnabled(true);
            Expect.notNull(all.consider(inside, scope), "and looking again");
        });

        Harness.test("a watch stops keeping hits at the limit and says so, and clearing forgets all", () -> {
            Watch w = new Watch("many", new Options(Type.TEXT, "qqq", false, false, false, LocatorSearch.Parts.ALL), false);
            for (int i = 0; i < LocatorSearch.MAX_HITS + 5; i++) { LogEntry e = request("/" + i); respond(e, "qqq"); w.consider(e, s -> true); }
            Expect.equal(w.count(), LocatorSearch.MAX_HITS, "no more than the limit");
            Expect.isTrue(w.full(), "and it says it is full");
            w.clear();
            Expect.isTrue(w.count() == 0 && w.unread() == 0 && !w.full(), "cleared");
        });

        Harness.test("unread counts items, so a hit that goes does not take a read one's place", () -> {
            Watch w = new Watch("w", text("qqq"), false);
            LogEntry old = request("/old"), fresh = request("/new");
            respond(old, "qqq"); respond(fresh, "qqq");
            w.consider(old, e -> true);
            w.markRead();
            w.consider(fresh, e -> true);
            Expect.equal(w.unread(), 1, "one new");
            respond(old, "gone");
            w.consider(old, e -> true);                           // the read one stops matching
            Expect.equal(w.unread(), 1, "the new one is still new");
            respond(fresh, "gone");
            w.consider(fresh, e -> true);
            Expect.equal(w.unread(), 0, "and now it is not");
        });

        Harness.test("a watch that is slow on item after item pauses itself, and starting it again clears that", () -> {
            Watch w = new Watch("slow", text("qqq"), false);
            w.slowAfter(0);                                       // every item counts as slow
            for (int i = 0; i < Watch.PAUSE_AFTER_SLOW; i++) { LogEntry e = request("/" + i); respond(e, "qqq"); w.consider(e, s -> true); }
            Expect.isFalse(w.enabled(), "paused after " + Watch.PAUSE_AFTER_SLOW + " slow items");
            Expect.isTrue(w.pausedForSpeed(), "and says why");
            LogEntry later = request("/later"); respond(later, "qqq");
            Expect.isNull(w.consider(later, s -> true), "a paused watch looks at nothing");
            w.setEnabled(true);
            Expect.isTrue(w.enabled() && !w.pausedForSpeed(), "started again");
            Watch quick = new Watch("quick", text("qqq"), false);
            for (int i = 0; i < 10; i++) { LogEntry e = request("/q" + i); respond(e, "qqq"); quick.consider(e, s -> true); }
            Expect.isTrue(quick.enabled(), "a watch that is quick is never paused");
        });

        Harness.test("an item the history lets go is dropped by the watches, and a replaced history by the page too", () -> {
            List<LogEntry> told = new ArrayList<>();
            LocatorWatcher watcher = new LocatorWatcher(e -> true, (w, h) -> { }, told::add);
            Watch w = new Watch("w", text("qqq"), false);
            watcher.add(w);
            LogEntry a = request("/a"), b = request("/b");
            respond(a, "qqq"); respond(b, "qqq");
            watcher.process(a); watcher.process(b);
            Expect.equal(w.count(), 2, "two hits");
            watcher.entryRemoved(a);
            Expect.equal(w.count(), 1, "the one the history dropped is not kept");
            Expect.equal(w.unread(), 1, "nor is it counted as new");
            Expect.equal(told, List.of(a), "the page is told which");
            Expect.isFalse(w.forget(a), "forgetting it twice finds nothing");
            watcher.reloaded(List.of());
            Expect.equal(w.count(), 0, "a replaced history empties it");
            Expect.equal(told.size(), 2, "and the page is told");
            Expect.isNull(told.get(1), "that everything went");
        });

        Harness.test("a project's watches replace those of the one before, and are looked after whether they come before or after the tool starts", () -> {
            Watch one = new Watch("one", text("alpha"), true);
            java.util.ArrayList<WatchState> saved = new java.util.ArrayList<>(List.of(WatchState.of(one)));
            LocatorTool early = new LocatorTool();
            early.restoreState(saved);                                       // a project opened before the tool was started
            SuiteContext ctx = new SuiteContext();
            early.init(ctx);
            Expect.equal(early.watches().size(), 1, "kept");
            LogEntry hit = request("/hit"); respond(hit, "ALPHA");
            ctx.scope().include().add(new osertsuite.core.Scope.Rule("http", "example\\.test", "80", "^/.*"));
            ctx.store().add(hit);
            long end = System.currentTimeMillis() + 10_000;
            while (early.watches().get(0).count() == 0 && System.currentTimeMillis() < end) { try { Thread.sleep(10); } catch (InterruptedException e) { throw new RuntimeException(e); } }
            Expect.equal(early.watches().get(0).count(), 1, "the watch restored before the tool started looks at the traffic, in scope");
            early.restoreState(saved);
            early.restoreState(saved);
            Expect.equal(early.watches().size(), 1, "a project opened again does not double them");
            early.restoreState(new java.util.ArrayList<WatchState>());
            Expect.equal(early.watches().size(), 0, "a project with none leaves none");
            early.shutdown();
            early.shutdown();                                                // twice is fine
        });

        Harness.test("the watcher gives each watch the items added and changed, and clears them when the history is replaced", () -> {
            List<String> told = new ArrayList<>();
            LocatorWatcher watcher = new LocatorWatcher(e -> true, (w, h) -> told.add(w.name() + ":" + h.entry().pathAndQuery()), e -> { });
            Watch one = new Watch("one", text("alpha"), false), two = new Watch("two", text("beta"), false);
            watcher.add(one); watcher.add(two);
            LogEntry e = request("/page");
            respond(e, "alpha and beta");
            watcher.process(e);
            Expect.equal(told, List.of("one:/page", "two:/page"), "each watch told, in order");
            Expect.equal(one.count() + two.count(), 2, "both keep it");
            watcher.remove(two);
            LogEntry f = request("/other"); respond(f, "alpha beta");
            watcher.process(f);
            Expect.equal(one.count(), 2, "the one still watching");
            Expect.equal(two.count(), 1, "the removed one no longer");
            watcher.reloaded(List.of());
            Expect.equal(one.count(), 0, "a replaced history takes the hits with it");
        });

        Harness.test("through the store, on the watcher's own thread: items added and updated reach the watch, and the queue is bounded", () -> {
            MessageStore store = new MessageStore();
            CountDownLatch seen = new CountDownLatch(2);
            java.util.Set<String> paths = java.util.concurrent.ConcurrentHashMap.newKeySet();
            // An item can be reported more than once (added, then updated); the latch counts each item once.
            LocatorWatcher watcher = new LocatorWatcher(e -> true, (w, h) -> { if (paths.add(h.entry().pathAndQuery())) seen.countDown(); }, e -> { });
            Watch w = new Watch("w", text("needle"), false);
            watcher.add(w);
            watcher.start(store);
            try {
                LogEntry a = request("/a");
                store.add(a);                                    // no response yet: not a hit
                respond(a, "a needle");
                store.updated(a);                                // the response arrives
                LogEntry b = request("/b"); respond(b, "needle");
                store.add(b);
                Expect.isTrue(seen.await(10, TimeUnit.SECONDS), "both hits were reported");
                Expect.equal(w.count(), 2, "both kept");
            } catch (InterruptedException e) { throw new RuntimeException(e); }
            finally { watcher.stop(store); }

            LocatorWatcher idle = new LocatorWatcher(e -> true, (x, h) -> { }, e -> { });
            idle.entryAdded(request("/nowatch"));
            Expect.equal(idle.waiting(), 0, "with no watch nothing is queued");
            idle.add(new Watch("x", text("y"), false));
            for (int i = 0; i < LocatorWatcher.QUEUE_SIZE + 25; i++) idle.entryAdded(request("/" + i));     // no thread is taking them out
            Expect.equal(idle.waiting(), LocatorWatcher.QUEUE_SIZE, "the queue holds no more than its size");
            Expect.equal(idle.skipped(), 25L, "and says how many it did not take");
        });

        Harness.test("a watch is saved as its search and comes back, and a saved watch that cannot run is left out", () -> {
            Options o = new Options(Type.TEXT, "pass(word)?", true, true, false, new LocatorSearch.Parts(true, false, true, true));
            Watch w = new Watch("password", o, true);
            w.setEnabled(false);
            WatchState saved = WatchState.of(w);
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bytes)) { out.writeObject(new ArrayList<>(List.of(saved))); }
            catch (java.io.IOException e) { throw new RuntimeException(e); }
            WatchState back;
            try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
                back = (WatchState) ((List<?>) in.readObject()).get(0);
            } catch (Exception e) { throw new RuntimeException(e); }
            Watch again = back.toWatch();
            Expect.equal(again.name(), "password", "name");
            Expect.equal(again.options(), o, "the search, whole");
            Expect.isTrue(again.suiteScope() && !again.enabled(), "scope and paused");
            Expect.isNull(new WatchState("x", "NOT_A_TYPE", "a", false, false, false, true, true, true, true, false, true).toWatch(), "a kind of search this version does not know");
            Expect.isNull(new WatchState("x", "TEXT", "(", true, false, false, true, true, true, true, false, true).toWatch(), "a regular expression that is not one");
            Expect.isNull(new WatchState("x", null, null, false, false, false, true, true, true, true, false, true).toWatch(), "nothing in it");
        });

        Harness.test("the page: Watch keeps the search, a hit shows the count and the badge, selecting it shows what it found, Remove ends it", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                SuiteContext ctx = new SuiteContext();
                LocatorTool tool = new LocatorTool();
                tool.init(ctx);
                java.util.Map<String, Integer> counts = new java.util.HashMap<>();
                ctx.addCountListener(counts::put);
                Container[] page = new Container[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> page[0] = (Container) tool.tabs()[0].component());
                javax.swing.JTextField box = find(page[0], javax.swing.JTextField.class, f -> true);
                javax.swing.SwingUtilities.invokeAndWait(() -> box.setText("needle"));
                AbstractButton watch = find(page[0], AbstractButton.class, b -> "Watch".equals(b.getText()));
                Expect.notNull(watch, "the Watch button is there");
                Expect.notNull(find(page[0], AbstractButton.class, b -> "Live".equals(b.getText())), "so is Live");
                javax.swing.SwingUtilities.invokeAndWait(watch::doClick);
                java.io.Serializable saved = tool.saveState();
                Expect.isTrue(saved instanceof List<?> l && l.size() == 1, "the watch is saved with the project");

                LogEntry hit = request("/found"); respond(hit, "a needle");
                ctx.store().add(hit);
                JTable[] tables = new JTable[2];
                long end = System.currentTimeMillis() + 10_000;
                while (!(counts.getOrDefault("locator", 0) == 1) && System.currentTimeMillis() < end) { javax.swing.SwingUtilities.invokeAndWait(() -> { }); Thread.sleep(20); }
                Expect.equal(counts.get("locator"), 1, "the tab is told one new hit");
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    List<JTable> all = new ArrayList<>();
                    collect(page[0], JTable.class, all);
                    for (JTable t : all) if (t.getColumnCount() == 3 && "Watch".equals(t.getColumnName(0))) tables[0] = t; else tables[1] = tables[1] != null ? tables[1] : t;
                    Expect.notNull(tables[0], "the watches are listed");
                    Expect.equal(tables[0].getValueAt(0, 1), "1 (1 new)", "one hit, new");
                    Expect.equal(tables[0].getValueAt(0, 2), "Watching", "state");
                    tables[0].setRowSelectionInterval(0, 0);
                });
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    Expect.equal(tables[1].getRowCount(), 1, "the results show what the watch found");
                    Expect.equal(tables[0].getValueAt(0, 1), "1", "looked at: not new any more");
                });
                Expect.equal(counts.get("locator"), 0, "and the tab's number goes");
                ctx.store().replaceAll(List.of());                           // the history is replaced: what the watch found went with it
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    Expect.equal(tables[1].getRowCount(), 0, "the table shows nothing of it");
                    Expect.equal(tables[0].getValueAt(0, 1), "0", "the watch's count went to 0");
                    Expect.equal(tables[0].getSelectedRow(), 0, "and the watch is still the one shown");
                });
                AbstractButton remove = find(page[0], AbstractButton.class, b -> "Remove".equals(b.getText()));
                javax.swing.SwingUtilities.invokeAndWait(remove::doClick);
                Expect.isNull(tool.saveState(), "removed: nothing to save");
                javax.swing.SwingUtilities.invokeAndWait(() -> Expect.equal(tables[1].getRowCount(), 0, "the results it showed are gone"));
                tool.restoreState(saved);
                javax.swing.SwingUtilities.invokeAndWait(() -> Expect.equal(tables[0].getRowCount(), 1, "a saved watch comes back on opening the project"));
                tool.shutdown();
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("Live: after a search, new traffic that matches is added to the results, and unticking Live stops it", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                SuiteContext ctx = new SuiteContext();
                LocatorTool tool = new LocatorTool();
                tool.init(ctx);
                Container[] page = new Container[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> page[0] = (Container) tool.tabs()[0].component());
                LogEntry before = request("/before"); respond(before, "live-needle one");
                ctx.store().add(before);
                javax.swing.JTextField box = find(page[0], javax.swing.JTextField.class, f -> true);
                javax.swing.JCheckBox live = find(page[0], javax.swing.JCheckBox.class, b -> "Live".equals(b.getText()));
                AbstractButton search = find(page[0], AbstractButton.class, b -> "Search".equals(b.getText()));
                javax.swing.JLabel status = find(page[0], javax.swing.JLabel.class, l -> l.getText() != null && l.getText().startsWith("Choose what"));
                javax.swing.SwingUtilities.invokeAndWait(() -> { box.setText("live-needle"); live.doClick(); search.doClick(); });
                List<JTable> tables = new ArrayList<>();
                collect(page[0], JTable.class, tables);
                JTable results = tables.get(0).getColumnCount() == 3 ? tables.get(1) : tables.get(0);
                until(() -> results.getRowCount() == 1 && status.getText().contains("live"), "the search finished with its one result, and says it is live");

                LogEntry later = request("/later");
                ctx.store().add(later);                                      // no response yet
                respond(later, "live-needle two");
                ctx.store().updated(later);                                  // the response arrives
                until(() -> results.getRowCount() == 2, "the new item is added to the results");
                ctx.store().updated(later);
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                javax.swing.SwingUtilities.invokeAndWait(() -> Expect.equal(results.getRowCount(), 2, "an item that changes again is not added twice"));

                javax.swing.SwingUtilities.invokeAndWait(live::doClick);       // off
                javax.swing.SwingUtilities.invokeAndWait(() -> { box.setText("live-needle"); find(page[0], AbstractButton.class, b -> "Watch".equals(b.getText())).doClick(); });
                LogEntry after = request("/after"); respond(after, "live-needle three");
                ctx.store().add(after);
                Watch watching = null;
                long end = System.currentTimeMillis() + 10_000;
                while (watching == null && System.currentTimeMillis() < end) {
                    for (Watch w : tool.watches()) if (w.count() == 1) watching = w;
                    if (watching == null) Thread.sleep(10);
                }
                Expect.notNull(watching, "the watch, which was added after Live was unticked, saw the new item");
                javax.swing.SwingUtilities.invokeAndWait(() -> { });             // what the watcher told the page has been shown by now
                javax.swing.SwingUtilities.invokeAndWait(() -> Expect.equal(results.getRowCount(), 2, "but the results did not get it: Live is off"));
                ctx.store().replaceAll(List.of());                               // the history is replaced: the results show nothing of the old one
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                javax.swing.SwingUtilities.invokeAndWait(() -> Expect.equal(results.getRowCount(), 0, "the results of a search of a history that is gone are gone"));
                tool.shutdown();
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    /** Runs on the event thread until the condition holds or ten seconds have passed; the page is updated by that thread, so there is nothing else to wait on. */
    private static void until(java.util.function.BooleanSupplier condition, String what) throws Exception {
        long end = System.currentTimeMillis() + 10_000;
        boolean[] ok = new boolean[1];
        while (!ok[0] && System.currentTimeMillis() < end) {
            javax.swing.SwingUtilities.invokeAndWait(() -> ok[0] = condition.getAsBoolean());
            if (!ok[0]) Thread.sleep(10);
        }
        Expect.isTrue(ok[0], what);

        Harness.test("the Watches panel shows its note whole, and Hits and State have room for what they say", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                SuiteContext ctx = new SuiteContext();
                LocatorTool tool = new LocatorTool();
                tool.init(ctx);
                Container[] page = new Container[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> page[0] = (Container) tool.tabs()[0].component());
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    page[0].setSize(new java.awt.Dimension(1280, 640));
                    layoutAll(page[0]);
                    layoutAll(page[0]);
                    javax.swing.JTextArea note = find(page[0], javax.swing.JTextArea.class, a -> a.getText().startsWith("A watch keeps"));
                    Expect.notNull(note, "the note is there");
                    int needs = note.getUI().getPreferredSize(note).height;
                    Expect.isTrue(note.getHeight() >= needs, "the note has " + note.getHeight() + " of the " + needs + " it needs");
                    JTable watches = find(page[0], JTable.class, t -> t.getColumnCount() == 3 && "Watch".equals(t.getColumnName(0)));
                    Expect.notNull(watches, "the watches table is there");
                    java.awt.FontMetrics fm = watches.getFontMetrics(watches.getFont());
                    int hits = watches.getColumnModel().getColumn(1).getWidth(), state = watches.getColumnModel().getColumn(2).getWidth();
                    Expect.isTrue(hits >= fm.stringWidth("12 (3 new)") + 6, "Hits is " + hits + " wide for " + fm.stringWidth("12 (3 new)"));
                    Expect.isTrue(state >= fm.stringWidth("Paused: too slow") + 6, "State is " + state + " wide for " + fm.stringWidth("Paused: too slow"));
                });
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException x) throw x;
                if (e.getCause() instanceof Error x) throw x;
                throw new RuntimeException(e.getCause());
            } catch (InterruptedException e) { throw new RuntimeException(e); }
        });
    }

    private static void layoutAll(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container kc) layoutAll(kc);
    }

    private static <T extends Component> T find(Container c, Class<T> type, java.util.function.Predicate<T> test) {
        List<T> all = new ArrayList<>();
        collect(c, type, all);
        for (T t : all) if (test.test(t)) return t;
        return null;
    }

    private static <T extends Component> void collect(Container c, Class<T> type, List<T> out) {
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container kc) collect(kc, type, out);
        }
    }
}
