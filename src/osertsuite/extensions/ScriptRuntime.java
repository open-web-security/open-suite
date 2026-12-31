package osertsuite.extensions;

import osertsuite.core.Settings;
import osertsuite.core.ToolModule;

import javax.script.Invocable;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The interpreters for extensions that are not written in Java. Each is a jar
 * the user downloads and points to in the settings. It is loaded by the
 * extension's own class loader, so it counts as the extension's code.
 */
enum ScriptRuntime {

    PYTHON("Python", "Jython", "the Jython standalone JAR", "ext.jython", "python", "extension"),
    RUBY("Ruby", "JRuby", "the JRuby complete JAR", "ext.jruby", "jruby", "$extension");

    /** Settings > Extensions > Python environment: a folder of modules Python extensions may import. */
    static final String PYTHON_MODULES = "ext.pythonModules";

    /** The extension type, as the Load extension dialog names it. */
    final String type;
    private final String product, jar, setting, engine;
    /** The variable the extension's file leaves its tool in. */
    final String variable;

    ScriptRuntime(String type, String product, String jar, String setting, String engine, String variable) {
        this.type = type;
        this.product = product;
        this.jar = jar;
        this.setting = setting;
        this.engine = engine;
        this.variable = variable;
    }

    /** The runtime for an extension type, or null for Java. */
    static ScriptRuntime of(String type) {
        for (ScriptRuntime r : values()) if (r.type.equals(type)) return r;
        return null;
    }

    /** The jar set in the settings. */
    File jar(Settings settings) throws IOException {
        String set = settings.get(setting, "").strip();
        if (set.isEmpty()) throw new IOException(type + " extensions need " + jar + ". Download it and set its location under Settings > Extensions.");
        File f = new File(set);
        if (!f.isFile()) throw new IOException("There is no " + product + " at " + f + ". Set its location under Settings > Extensions.");
        return f;
    }

    /** Run the extension's file and return the tool it makes. Called on the extension's thread. */
    Object load(LoadedExtension x, ClassLoader loader, Settings settings) throws Exception {
        // Jython would otherwise write a cache folder beside its jar.
        if (this == PYTHON && System.getProperty("python.cachedir.skip") == null) System.setProperty("python.cachedir.skip", "true");
        ScriptEngine e = new ScriptEngineManager(loader).getEngineByName(engine);
        if (e == null) throw new IOException("The file set as " + product + " under Settings > Extensions is not " + jar + ".");
        e.getContext().setWriter(new Lines(x::say));
        e.getContext().setErrorWriter(new Lines(x.errors::line));
        e.getContext().setAttribute(ScriptEngine.FILENAME, x.file.getName(), ScriptContext.ENGINE_SCOPE);

        File own = x.file.getAbsoluteFile().getParentFile();
        if (own != null) addPath(e, own.getPath());
        String modules = settings.get(PYTHON_MODULES, "").strip();
        if (this == PYTHON && !modules.isEmpty()) addPath(e, modules);

        e.eval(source(Files.readString(x.file.toPath(), StandardCharsets.UTF_8)));
        Object made = this == PYTHON ? e.get(variable) : e.eval(variable);
        if (made == null) throw new IllegalStateException("It does not set " + variable + " to its tool, as in: " + variable + " = MyTool" + (this == PYTHON ? "()" : ".new"));
        if (made instanceof ToolModule) return made;
        Object tool = e instanceof Invocable i ? i.getInterface(made, ToolModule.class) : null;
        return tool == null ? made : tool;
    }

    private void addPath(ScriptEngine e, String path) throws Exception {
        if (this == PYTHON) {
            e.put("_suite_path", path);
            e.eval("import sys\nsys.path.append(_suite_path)\ndel _suite_path\n");
        } else {
            e.put("$suite_path", path);
            e.eval("$LOAD_PATH.unshift($suite_path.to_s)");
        }
    }

    /** The text to run. It is already decoded, and Python refuses an encoding line in decoded text; the line is kept, blank, so that errors name the right line. */
    String source(String text) {
        if (text.startsWith("﻿")) text = text.substring(1);
        if (this != PYTHON) return text;
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < Math.min(2, lines.length); i++) {
            if (lines[i].matches("\\s*#.*coding[:=]\\s*[-\\w.]+.*\\s*")) lines[i] = "#";
        }
        return String.join("\n", lines);
    }

    /**
     * A saved state in Java's own types. Text, lists, maps and numbers of the
     * extension's language are classes of its interpreter, which a project
     * file may not hold.
     */
    static Serializable plain(Object value) { return plain(value, 0); }

    private static Serializable plain(Object value, int depth) {
        if (depth > 50) throw new IllegalArgumentException("its saved state is nested too deeply, or holds itself");
        if (value == null) return null;
        if (value instanceof CharSequence) return value.toString();
        if (value instanceof Map<?, ?> m) {
            LinkedHashMap<Serializable, Serializable> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(plain(e.getKey(), depth + 1), plain(e.getValue(), depth + 1));
            return out;
        }
        if (value instanceof Collection<?> c) {
            ArrayList<Serializable> out = new ArrayList<>(c.size());
            for (Object o : c) out.add(plain(o, depth + 1));
            return out;
        }
        // Each interpreter's values say what they are in Java: Ruby's by one name, Python's by the other.
        for (String name : new String[] { "toJava", "__tojava__" }) {
            try {
                Object java = value.getClass().getMethod(name, Class.class).invoke(value, Object.class);
                // One that is nothing in Java, as a Ruby symbol, is kept as its text.
                return java == value ? value.toString() : plain(java, depth + 1);
            } catch (ReflectiveOperationException notOne) { /* not a value of that language */ }
        }
        return value instanceof Serializable s ? s : value.toString();
    }

    /** Passes on what is written, a line at a time. */
    static final class Lines extends Writer {
        private final Consumer<String> to;
        private final StringBuilder line = new StringBuilder();

        Lines(Consumer<String> to) { this.to = to; }

        @Override public synchronized void write(char[] c, int off, int len) {
            for (int i = off; i < off + len; i++) {
                if (c[i] == '\n') send();
                else if (c[i] != '\r') line.append(c[i]);
            }
        }

        private void send() {
            to.accept(line.toString());
            line.setLength(0);
        }

        @Override public void flush() { }

        @Override public synchronized void close() { if (line.length() > 0) send(); }
    }
}
