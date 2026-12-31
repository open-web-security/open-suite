package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The allowlist for project files: that it keeps up with the code, and reads files from before the rename. */
public final class ProjectObjectFilterTest {

    /** Every class of ours that can be reached from {@code roots} through fields that are saved. */
    private static Set<Class<?>> reachable(Class<?>... roots) {
        Set<Class<?>> seen = new LinkedHashSet<>();
        Deque<Type> todo = new ArrayDeque<>(List.of(roots));
        while (!todo.isEmpty()) {
            Type t = todo.pop();
            if (t instanceof ParameterizedType p) {
                todo.push(p.getRawType());
                for (Type a : p.getActualTypeArguments()) todo.push(a);
                continue;
            }
            if (!(t instanceof Class<?> c)) continue;
            while (c.isArray()) c = c.getComponentType();
            if (!c.getName().startsWith("osertsuite.") || !seen.add(c)) continue;
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (Modifier.isStatic(m) || Modifier.isTransient(m)) continue;
                    todo.push(f.getGenericType());
                }
            }
        }
        return seen;
    }

    /** The same stream as it would have been written before the rename: every class of ours under the old package. */
    static byte[] asBeforeRename(byte[] stream) {
        byte[] now = "osertsuite.".getBytes(StandardCharsets.UTF_8);
        byte[] old = "opentrap.".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        while (i < stream.length) {
            // A class descriptor: 0x72, a two-byte length, then the name.
            if (stream[i] == 0x72 && i + 3 < stream.length) {
                int len = ((stream[i + 1] & 0xFF) << 8) | (stream[i + 2] & 0xFF);
                int start = i + 3;
                if (len > 0 && start + len <= stream.length) {
                    String name = new String(stream, start, len, StandardCharsets.UTF_8);
                    String bare = name.replaceFirst("^\\[+L", "");
                    if (bare.startsWith("osertsuite.")) {
                        byte[] renamed = name.replace("osertsuite.", "opentrap.").getBytes(StandardCharsets.UTF_8);
                        out.write(0x72);
                        out.write(renamed.length >> 8);
                        out.write(renamed.length);
                        out.write(renamed, 0, renamed.length);
                        i = start + len;
                        continue;
                    }
                }
            }
            out.write(stream[i++]);
        }
        Expect.isTrue(now.length != old.length, "the two names differ in length, so lengths were rewritten");
        return out.toByteArray();
    }

    private static byte[] bytes(Object o) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(b)) { oos.writeObject(o); }
        return b.toByteArray();
    }

    public void run() {
        Harness.suite("project file allowlist");

        Harness.test("a class named in a stream that cannot be loaded is a class not found, never an error that ends the opening", () -> {
            boolean notFound = false;
            try {
                ProjectObjectFilter.loading("osertsuiTe.core.WebSocketMessage", () -> { throw new NoClassDefFoundError("osertsuiTe/core/WebSocketMessage (wrong name: osertsuite/core/WebSocketMessage)"); });
            } catch (ClassNotFoundException e) {
                notFound = e.getMessage().contains("osertsuiTe.core.WebSocketMessage");
            } catch (Exception e) { throw new RuntimeException(e); }
            Expect.isTrue(notFound, "the wrong-case name is a class not found");
            try {
                Expect.equal(ProjectObjectFilter.loading("java.lang.String", () -> String.class), String.class, "a class that loads is given back");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("every class a project's settings block can hold is on the list", () -> {
            Class<?> repeaterTab;
            try { repeaterTab = Class.forName("osertsuite.repeater.RepeaterTool$TabState"); }
            catch (ClassNotFoundException e) { throw new RuntimeException(e); }
            Class<?> proxyState;
            try { proxyState = Class.forName("osertsuite.proxy.ProxyTool$ProxyState"); }
            catch (ClassNotFoundException e) { throw new RuntimeException(e); }
            Set<Class<?>> all = reachable(proxyState, Scope.class, osertsuite.session.SessionManager.State.class,
                    osertsuite.organizer.OrganizerItem.class, osertsuite.locator.WatchState.class, Issue.class, ScanTask.Snapshot.class,
                    osertsuite.proxy.HistoryFilter.class, repeaterTab);
            List<String> missing = new ArrayList<>();
            for (Class<?> c : all) if (!ProjectObjectFilter.snapshotAllows(c.getName())) missing.add(c.getName());
            Expect.isTrue(missing.isEmpty(), "not on the list: " + missing);
            Expect.isTrue(all.size() > 10, "the walk found the classes: " + all.size());
        });

        Harness.test("a record cannot make the opener build a long array of references out of a few bytes", () -> {
            try {
                // A list that holds nothing, with the count in its block of data made a very large number: the list makes
                // room for that many references before it reads one, so a few hundred bytes cost tens of megabytes.
                byte[] stream = bytes(new java.util.concurrent.CopyOnWriteArrayList<String>());
                byte[] marker = {0x77, 0x04, 0, 0, 0, 0};
                int at = -1;
                for (int i = 0; i + marker.length <= stream.length && at < 0; i++) {
                    boolean same = true;
                    for (int k = 0; k < marker.length; k++) if (stream[i + k] != marker[k]) { same = false; break; }
                    if (same) at = i;
                }
                Expect.isTrue(at >= 0, "found the count of the list");
                stream[at + 3] = (byte) 0xc3; stream[at + 4] = 0x03; stream[at + 5] = 0x00;   // 12,780,288
                long before = osertsuite.testkit.Fuzz.allocatedBytes();
                boolean refused = false;
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(stream))) { in.readObject(); }
                catch (IOException expected) { refused = true; }
                long used = osertsuite.testkit.Fuzz.allocatedBytes() - before;
                Expect.isTrue(refused, "refused");
                Expect.isTrue(used < 4L << 20, "took " + used + " bytes of memory to refuse it");
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });

        Harness.test("an array of references longer than four times the references a snapshot may hold is refused, one of them is not", () -> {
            try {
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(bytes(new Object[8_000_000])))) {
                    Expect.equal(((Object[]) in.readObject()).length, 8_000_000, "four times the references: allowed");
                }
                boolean refused = false;
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(bytes(new Object[8_000_001])))) { in.readObject(); }
                catch (IOException expected) { refused = true; }
                Expect.isTrue(refused, "one more is refused");
                refused = false;
                try (ObjectInputStream in = ProjectObjectFilter.forEntryIndex(new ByteArrayInputStream(bytes(new String[4097])))) { in.readObject(); }
                catch (IOException expected) { refused = true; }
                Expect.isTrue(refused, "and a history record is held to its own, smaller, number");
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });

        Harness.test("a long list and a long byte array that really are in the file still open", () -> {
            try {
                ArrayList<String> many = new ArrayList<>();
                for (int i = 0; i < 100_000; i++) many.add("item " + i);
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(bytes(many)))) {
                    Expect.equal(((List<?>) in.readObject()).size(), 100_000, "a list of 100,000");
                }
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(bytes(new byte[8 << 20])))) {
                    Expect.equal(((byte[]) in.readObject()).length, 8 << 20, "8 MB of bytes");
                }
                // The table of a set is a power of two over its count: 800,000 numbers make one of 2,097,152, past the 2,000,000
                // references a snapshot may hold, and the set has to open all the same.
                java.util.HashSet<Integer> set = new java.util.HashSet<>();
                for (int i = 0; i < 800_000; i++) set.add(i);
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(bytes(set)))) {
                    Expect.equal(((java.util.Set<?>) in.readObject()).size(), 800_000, "a set of 800,000");
                }
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });

        Harness.test("a history record saved before the rename still opens", () -> {
            try {
                LogEntry e = new LogEntry("proxy", new HttpService("example.com", 443, true),
                        new HttpMessage(Bytes.bytes("GET /old HTTP/1.1\r\nHost: example.com\r\n\r\n")));
                byte[] old = asBeforeRename(e.indexBytes());
                String text = new String(old, StandardCharsets.ISO_8859_1);
                Expect.isTrue(text.contains("opentrap.core.LogEntry") && !text.contains("osertsuite.core.LogEntry"),
                        "the record names the old package");
                LogEntry back = LogEntry.fromIndex(old, null);
                Expect.equal(back.service().host(), "example.com", "host");
                Expect.equal(back.number(), e.number(), "number");
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });

        Harness.test("a settings block saved before the rename still opens, enums and nested classes too", () -> {
            try {
                Scope scope = new Scope();
                scope.include().add(new Scope.Rule("https", "example\\.com", "443", "^/.*"));
                Issue issue = new Issue("Old issue", Issue.Severity.HIGH, Issue.Confidence.FIRM,
                        new HttpService("example.com", 443, true), "/", "", "d", "", "", null, null);
                ArrayList<Object> block = new ArrayList<>(List.of(scope, issue));
                byte[] old = asBeforeRename(bytes(block));
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(old))) {
                    List<?> back = (List<?>) in.readObject();
                    Expect.equal(((Scope) back.get(0)).include().size(), 1, "scope rule");
                    Expect.equal(((Issue) back.get(1)).severity(), Issue.Severity.HIGH, "enum");
                }
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });

        Harness.test("an old package name does not get a class past the list", () -> {
            try {
                byte[] old = asBeforeRename(bytes(ResourcePool.defaultPool()));
                boolean refused = false;
                try (ObjectInputStream in = ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(old))) {
                    in.readObject();
                } catch (java.io.InvalidClassException expected) { refused = true; }
                Expect.isTrue(refused, "refused under its old name as under its new one");
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });

        Harness.test("a tool's saved state is copied as the file would hold it, and one the file could not hold is refused", () -> {
            try {
                Expect.isNull(ProjectObjectFilter.copyForSnapshot(null), "nothing for null");
                Expect.equal(ProjectObjectFilter.copyForSnapshot("plain"), "plain", "a string");
                ArrayList<String> list = new ArrayList<>(List.of("a", "b"));
                List<?> copy = (List<?>) ProjectObjectFilter.copyForSnapshot(list);
                Expect.isTrue(copy != list && copy.equals(list), "a copy, not the original");
                Expect.isTrue(java.util.Arrays.equals(new String[] { "x" }, (String[]) ProjectObjectFilter.copyForSnapshot(new String[] { "x" })),
                        "an array of strings");
                Expect.isTrue(java.util.Arrays.equals(new byte[] { 1, 2, 3 }, (byte[]) ProjectObjectFilter.copyForSnapshot(new byte[] { 1, 2, 3 })),
                        "an array of bytes");

                boolean refused = false;
                String named = "";
                try { ProjectObjectFilter.copyForSnapshot(new Foreign("of the tool's own")); }
                catch (java.io.InvalidClassException e) { refused = true; named = e.classname; }
                Expect.isTrue(refused, "a class of the tool's own is refused");
                Expect.equal(named, Foreign.class.getName(), "and the refusal names it");

                Object deep = "bottom";
                for (int i = 0; i < 40; i++) deep = new ArrayList<>(List.of(deep));
                boolean tooDeep = false;
                try { ProjectObjectFilter.copyForSnapshot((Serializable) deep); }
                catch (java.io.IOException e) { tooDeep = true; }
                Expect.isTrue(tooDeep, "a state nested deeper than the file allows is refused");

                boolean tooBig = false;
                try { ProjectObjectFilter.copyForSnapshot(new byte[(int) ProjectObjectFilter.TOOL_STATE_MAX_BYTES + 1]); }
                catch (java.io.IOException e) { tooBig = true; }
                Expect.isTrue(tooBig, "a state over the limit is refused");
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });
    }

    /** A class of the test's own, standing for a class of an extension's. */
    static final class Foreign implements Serializable {
        private static final long serialVersionUID = 1L;
        final String what;
        Foreign(String what) { this.what = what; }
    }
}
