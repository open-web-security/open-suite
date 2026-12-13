package opensuite.script;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;

import opensuite.core.Bytes;

/**
 * Compiles a script body in memory with the JDK's compiler. The body is
 * wrapped in a generated class with the script API imported, errors are given
 * at the script's own lines, and results are cached by the source's SHA-256.
 * Each script is loaded by a class loader of its own, so a replaced one can
 * be collected.
 */
public final class ScriptCompiler {

    private static final String PACKAGE = "opensuite.script.gen";
    /** The generated class around a script of a kind: the one method it is the body of, in a class of the kind's interface. */
    private static String header(ScriptKind kind) {
        return "package " + PACKAGE + ";\n"
                + "import opensuite.script.api.*;\n"
                + "import " + kind.function.getName() + ";\n"
                + "import java.util.*;\n"
                + "import java.nio.charset.*;\n"
                + "public final class %s implements " + kind.function.getSimpleName() + " {\n"
                + "public " + kind.signature + " throws Exception {\n";
    }

    /** Lines the generated class has before the script's first line; the same for every kind. */
    static final int HEADER_LINES = (int) header(ScriptKind.CUSTOM_ACTION).chars().filter(c -> c == '\n').count();

    /** The parameter scan checks were given after they were first made, which an older script's own variable may clash with. */
    private static final String HTTP_PARAMETER = "Http http";
    private static final int CACHE_SIZE = 32;
    static final String EXIT_MESSAGE = "a script may not exit Open Suite (System.exit / Runtime.halt)";
    static final String STRUCTURE_MESSAGE = "a script is the body of one method: it cannot add fields, methods or initialisers";
    static final String NO_COMPILER = "no Java compiler is available in this runtime";

    private final JavaCompiler compiler;
    private StandardJavaFileManager files;   // one for every compile, under the compiler's lock
    private final Map<String, Compiled<?>> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Compiled<?>> eldest) { return size() > CACHE_SIZE; }
    };

    /** @param compiler the JDK compiler, or null when the runtime has none */
    public ScriptCompiler(JavaCompiler compiler) { this.compiler = compiler; }

    public boolean available() { return compiler != null; }

    /** Compile a custom action, or take it from the cache. */
    @SuppressWarnings("unchecked")
    public Compiled<CustomActionFn> compileCustomAction(String source) { return (Compiled<CustomActionFn>) compile(ScriptKind.CUSTOM_ACTION, source); }

    /** Compile a scan check, or take it from the cache. */
    @SuppressWarnings("unchecked")
    public Compiled<CheckFn> compileCheck(String source) { return (Compiled<CheckFn>) compile(ScriptKind.SCAN_CHECK, source); }

    /** Compile a filter script, or take it from the cache. */
    @SuppressWarnings("unchecked")
    public Compiled<FilterFn> compileFilter(String source) { return (Compiled<FilterFn>) compile(ScriptKind.FILTER, source); }

    /** Compile a custom column, or take it from the cache. */
    @SuppressWarnings("unchecked")
    public Compiled<TableColumnFn> compileColumn(String source) { return (Compiled<TableColumnFn>) compile(ScriptKind.TABLE_COLUMN, source); }

    private static volatile ScriptCompiler shared;

    /** One compiler for the filter windows, which have no project context of their own to ask. */
    public static ScriptCompiler shared() {
        ScriptCompiler c = shared;
        if (c == null) {
            synchronized (ScriptCompiler.class) {
                if (shared == null) shared = new ScriptCompiler(javax.tools.ToolProvider.getSystemJavaCompiler());
                c = shared;
            }
        }
        return c;
    }

    /**
     * Compile a script of a kind, or take it from the cache. The typed methods above are the entry points
     * for the kinds there are, and give the function its type; this is the one path they all take, and the one
     * a new kind joins. Its result holds the function of the kind's interface, which {@link ScriptKind} names.
     *
     * @throws IllegalArgumentException for a kind that cannot be run yet
     */
    public Compiled<?> compile(ScriptKind kind, String source) {
        if (!kind.runnable()) throw new IllegalArgumentException(kind.label + " scripts cannot be run yet");
        String key = kind.prefix + sha256(source);
        synchronized (cache) {
            Compiled<?> hit = cache.get(key);
            if (hit != null) return hit;
        }
        Compiled<?> c = build(kind, source, sha256(source), false);
        if (!c.ok() && kind.signature.contains(HTTP_PARAMETER) && c.errors().stream().anyMatch(e -> e.contains("http"))) {
            // A script saved before checks could send may name a variable of its own "http", which the new parameter
            // would clash with: it is given the parameter under another name, and runs as it always did.
            Compiled<?> old = build(kind, source, sha256(source), true);
            if (old.ok()) c = old;
        }
        synchronized (cache) { cache.put(key, c); }
        return c;
    }

    /** The line of the script that a line of the generated class is, kept within the script. */
    private static long userLine(long generated, int scriptLines) { return Math.max(1, Math.min(scriptLines, generated - HEADER_LINES)); }

    /** The script line of the first frame of {@code className} in a stack trace, or -1. */
    static int scriptLine(String className, StackTraceElement[] trace) {
        if (className == null) return -1;
        for (StackTraceElement e : trace) {
            String c = e.getClassName();
            if ((c.equals(className) || c.startsWith(className + "$")) && e.getLineNumber() > 0) {
                return Math.max(1, e.getLineNumber() - HEADER_LINES);
            }
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private <T> Compiled<T> build(ScriptKind kind, String source, String hash, boolean httpUnderOtherName) {
        if (compiler == null) return new Compiled<>(null, null, List.of(NO_COMPILER));
        String className = PACKAGE + "." + kind.prefix + hash.substring(0, 16);
        String head = String.format(header(kind), className.substring(PACKAGE.length() + 1));
        if (httpUnderOtherName) head = head.replace(HTTP_PARAMETER, "Http unusedHttp");
        String full = head + source + "\n}}\n";
        int scriptLines = Math.max(1, (int) source.lines().count());

        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Map<String, ByteArrayOutputStream> classes = new HashMap<>();
        boolean ok;
        synchronized (compiler) {
            if (files == null) files = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
            List<String> options = List.of("-g", "-proc:none", "-classpath", System.getProperty("java.class.path", ""));
            ok = compiler.getTask(new StringWriter(), new MemoryFiles(files, classes), diagnostics, options, null,
                    List.of(new Source(className, full))).call();
        }
        if (!ok) {
            Set<String> errors = new LinkedHashSet<>();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                if (d.getKind() != Diagnostic.Kind.ERROR) continue;
                errors.add("line " + userLine(d.getLineNumber(), scriptLines) + ": " + summary(d.getMessage(Locale.ROOT)));
            }
            if (errors.isEmpty()) errors.add("line 1: the script did not compile");
            return new Compiled<>(null, null, List.copyOf(errors));
        }
        int extraAt = extraMember(classes.get(className), kind.entry());
        if (extraAt > 0) return new Compiled<>(null, null, List.of("line " + userLine(extraAt, scriptLines) + ": " + STRUCTURE_MESSAGE));
        int exitAt = exitCall(classes.values());
        if (exitAt > 0) return new Compiled<>(null, null, List.of("line " + userLine(exitAt, scriptLines) + ": " + EXIT_MESSAGE));
        try {
            ClassLoader loader = new MemoryLoader(classes, ScriptCompiler.class.getClassLoader());
            T fn = (T) kind.function.cast(loader.loadClass(className).getDeclaredConstructor().newInstance());
            return new Compiled<>(fn, className, List.of());
        } catch (ReflectiveOperationException | LinkageError e) {
            return new Compiled<>(null, null, List.of("line 1: the script could not be loaded: " + e));
        }
    }

    /**
     * The generated line of the first thing in the script's class beyond the one method it is the body of, or 0.
     * Anything of that kind (a static or instance initialiser, a field, another method) would run when the class
     * is loaded, which a check does when the user only asks to compile it. Lambdas are the script's own.
     */
    private static int extraMember(ByteArrayOutputStream main, String entry) {
        if (main == null) return 0;
        ClassModel model = ClassFile.of().parse(main.toByteArray());
        if (!model.fields().isEmpty()) return 1;
        for (MethodModel m : model.methods()) {
            String name = m.methodName().stringValue();
            if (name.equals(entry) || name.startsWith("lambda$")) continue;
            int instructions = 0, line = 0;
            if (m.code().isPresent()) {
                for (CodeElement e : m.code().get()) {
                    if (e instanceof LineNumber ln && line == 0) line = ln.line();
                    if (e instanceof Instruction) instructions++;
                }
            }
            // The constructor the compiler makes is three instructions: it only calls the superclass.
            if (name.equals("<init>") && instructions <= 3) continue;
            return Math.max(1, line);
        }
        return 0;
    }

    /**
     * The generated line of a call that would end the whole program
     * (System.exit, Runtime.exit or Runtime.halt), or 0. Read from the
     * compiled code, so a comment or a string that names them does not count.
     */
    private static int exitCall(Iterable<ByteArrayOutputStream> classes) {
        for (ByteArrayOutputStream b : classes) {
            for (MethodModel m : ClassFile.of().parse(b.toByteArray()).methods()) {
                if (m.code().isEmpty()) continue;
                int line = 0;
                for (CodeElement e : m.code().get()) {
                    if (e instanceof LineNumber ln) line = ln.line();
                    if (e instanceof InvokeInstruction call) {
                        String owner = call.owner().asInternalName(), name = call.name().stringValue();
                        if (owner.equals("java/lang/System") && name.equals("exit")
                                || owner.equals("java/lang/Runtime") && (name.equals("exit") || name.equals("halt"))) {
                            return Math.max(1, line);
                        }
                    }
                }
            }
        }
        return 0;
    }

    /** javac's first line, with the name it could not find when it gives one. */
    private static String summary(String message) {
        List<String> lines = message.lines().toList();
        String first = lines.isEmpty() ? "error" : lines.get(0).strip();
        for (String l : lines) {
            String t = l.strip();
            if (t.startsWith("symbol:")) return first + " (" + t.substring(7).strip().replace("java.lang.", "") + ")";
        }
        return first;
    }

    public static String sha256(String s) {
        try {
            return Bytes.toHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The generated source, held in memory. */
    private static final class Source extends SimpleJavaFileObject {
        private final String code;
        Source(String className, String code) {
            super(URI.create("string:///" + className.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.code = code;
        }
        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return code; }
    }

    /** Class files written to memory instead of disk. */
    private static final class MemoryFiles extends ForwardingJavaFileManager<JavaFileManager> {
        private final Map<String, ByteArrayOutputStream> classes;
        MemoryFiles(JavaFileManager standard, Map<String, ByteArrayOutputStream> classes) {
            super(standard);
            this.classes = classes;
        }
        @Override public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind, FileObject sibling) {
            return new SimpleJavaFileObject(URI.create("mem:///" + className.replace('.', '/') + kind.extension), kind) {
                @Override public OutputStream openOutputStream() {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    classes.put(className, out);
                    return out;
                }
            };
        }
        // The standard manager is shared by every compile; this wrapper must not close it.
        @Override public void close() { }
    }

    /** Loads one script's classes; everything else comes from the suite. */
    private static final class MemoryLoader extends ClassLoader {
        private final Map<String, ByteArrayOutputStream> classes;
        MemoryLoader(Map<String, ByteArrayOutputStream> classes, ClassLoader parent) {
            super(parent);
            this.classes = classes;
        }
        @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
            ByteArrayOutputStream b = classes.get(name);
            if (b == null) throw new ClassNotFoundException(name);
            byte[] bytes = b.toByteArray();
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
