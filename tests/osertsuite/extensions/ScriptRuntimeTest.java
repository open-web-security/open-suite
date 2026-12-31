package osertsuite.extensions;

import fakeruntime.FakeRuntime;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.ui.ToolHost;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** How Python and Ruby extensions are loaded, with a stand-in for their interpreters. */
public final class ScriptRuntimeTest {

    private interface Body { void run(Path dir, SuiteContext ctx, ExtensionLoader loader) throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            Path dir = null;
            SuiteContext ctx = new SuiteContext();
            ToolHost host = new ToolHost() {
                @Override public void toolAdded(ToolModule m) { ctx.registerTool(m); }
                @Override public void toolRemoved(ToolModule m) { ctx.unregisterTool(m); }
            };
            ExtensionLoader loader = new ExtensionLoader(ctx, host, null);
            try {
                dir = Files.createTempDirectory("osertsuite-runtime");
                Path jar = dir.resolve("runtime.jar");
                try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
                    for (String c : List.of("FakeRuntime", "FakeRuntime$Tool", "FakeRuntime$Engine")) {
                        String entry = "fakeruntime/" + c + ".class";
                        out.putNextEntry(new JarEntry(entry));
                        try (InputStream in = FakeRuntime.class.getClassLoader().getResourceAsStream(entry)) { in.transferTo(out); }
                    }
                    out.putNextEntry(new JarEntry("META-INF/services/javax.script.ScriptEngineFactory"));
                    out.write("fakeruntime.FakeRuntime\n".getBytes());
                }
                ctx.settings().set("ext.jython", jar.toString());
                ctx.settings().set("ext.jruby", jar.toString());
                body.run(dir, ctx, loader);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                loader.close();
                ctx.settings().remove("ext.jython");
                ctx.settings().remove("ext.jruby");
                if (dir != null) for (File f : dir.toFile().listFiles()) f.delete();
                if (dir != null) dir.toFile().delete();
            }
        });
    }

    /** A value that is nothing in Java, as a Ruby symbol is. */
    public static final class SymbolLike implements java.io.Serializable {
        public Object toJava(Class<?> c) { return this; }
        @Override public String toString() { return "sym"; }
    }

    /** A value that says what it is in Java, as an interpreter's do. */
    public static final class RubyLike { public Object toJava(Class<?> c) { return 42L; } }

    private static LoadedExtension add(ExtensionLoader loader, String type, Path file, String text) throws Exception {
        Files.writeString(file, text);
        LoadedExtension x = loader.add(type, file.toFile(), false);
        for (int i = 0; i < 200 && !x.done; i++) Thread.sleep(50);
        Expect.isTrue(x.done, "the load ended");
        return x;
    }

    public void run() {
        Harness.suite("python and ruby extensions");

        for (String type : new String[] { "Python", "Ruby" }) {
            test("a " + type + " extension loads as a tool, on a thread of its own", (dir, ctx, loader) -> {
                LoadedExtension x = add(loader, type, dir.resolve("my.script"), "print hello\ntool mine\n");
                Expect.equal(x.status, "Loaded", x.errors.toString());
                Expect.equal(x.name, "mine", "its name");
                Expect.isTrue(x.output.toString().contains("hello"), "what it prints is its output");
                Expect.isTrue(x.target.getClass().getClassLoader() == x.loader, "its classes are its own loader's");
                Expect.isTrue(String.valueOf(x.module.saveState()).startsWith("osertsuite-ext-"), "its code runs on its own thread");
                Expect.equal(x.thread.registrations(), 1, "a listener it registers is known to be its own");
                loader.setLoaded(x, false);
                for (int i = 0; i < 200 && !"Not loaded".equals(x.status); i++) Thread.sleep(50);
                Expect.isTrue(x.loaderClosed, "unloaded");
            });

            test("a " + type + " extension's mistakes are in its errors", (dir, ctx, loader) -> {
                LoadedExtension x = add(loader, type, dir.resolve("bad.script"), "print a\nfail oh no\n");
                Expect.isTrue(x.status.startsWith("Failed"), x.status);
                Expect.isTrue(x.errors.toString().contains("oh no in bad.script at line number 2"), x.errors.toString());
                LoadedExtension none = add(loader, type, dir.resolve("none.script"), "print a\n");
                Expect.isTrue(none.errors.toString().contains("It does not set "), none.errors.toString());
            });

            test("without its runtime, a " + type + " extension says what is needed", (dir, ctx, loader) -> {
                String key = "Python".equals(type) ? "ext.jython" : "ext.jruby";
                ctx.settings().remove(key);
                LoadedExtension x = add(loader, type, dir.resolve("a.script"), "tool a\n");
                Expect.isTrue(x.status.contains("no " + type + " runtime") && x.note.contains("Settings > Extensions"), x.status + " " + x.note);
                ctx.settings().set(key, dir.resolve("missing.jar").toString());
                LoadedExtension y = add(loader, type, dir.resolve("b.script"), "tool b\n");
                Expect.isTrue(y.note.contains("missing.jar"), y.note);
                Path wrong = dir.resolve("wrong.jar");
                try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(wrong))) { out.putNextEntry(new JarEntry("x")); }
                ctx.settings().set(key, wrong.toString());
                LoadedExtension z = add(loader, type, dir.resolve("c.script"), "tool c\n");
                Expect.isTrue(z.errors.toString().contains("is not the J"), z.errors.toString());
            });
        }

        Harness.test("an encoding line is blanked, and lines keep their numbers", () -> {
            Expect.equal(ScriptRuntime.PYTHON.source("﻿#!/usr/bin/python\n# -*- coding: utf-8 -*-\nx = 1"), "#!/usr/bin/python\n#\nx = 1", "Python");
            Expect.equal(ScriptRuntime.PYTHON.source("a\nb\n# coding: utf-8"), "a\nb\n# coding: utf-8", "only in the first two lines");
            Expect.equal(ScriptRuntime.RUBY.source("# encoding: utf-8\nx"), "# encoding: utf-8\nx", "Ruby");
        });

        Harness.test("a saved state is turned into Java's own types", () -> {
            java.util.Map<Object, Object> m = new java.util.TreeMap<>();
            m.put("a", new StringBuilder("text"));
            m.put("b", java.util.Arrays.asList(1, new RubyLike(), null));
            Expect.equal(String.valueOf(ScriptRuntime.plain(m)), "{a=text, b=[1, 42, null]}", "values");
            Expect.isTrue(((java.util.Map<?, ?>) ScriptRuntime.plain(m)).get("a") instanceof String, "text is a String");
            Expect.isNull(ScriptRuntime.plain(null), "nothing");
            Expect.equal(ScriptRuntime.plain(new SymbolLike()), "sym", "a symbol is its text");
            java.util.List<Object> self = new java.util.ArrayList<>();
            self.add(self);
            try { ScriptRuntime.plain(self); Expect.isTrue(false, "a state that holds itself is refused"); }
            catch (IllegalArgumentException e) { Expect.isTrue(e.getMessage().contains("nested"), e.getMessage()); }
        });

        Harness.test("output is passed on a line at a time", () -> {
            StringBuilder b = new StringBuilder();
            ScriptRuntime.Lines w = new ScriptRuntime.Lines(l -> b.append('[').append(l).append(']'));
            char[] text = "one\r\ntwo\nth".toCharArray();
            w.write(text, 0, text.length);
            w.close();
            Expect.equal(b.toString(), "[one][two][th]", "lines");
        });
    }
}
