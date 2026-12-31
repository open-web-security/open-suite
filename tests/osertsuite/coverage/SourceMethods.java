package osertsuite.coverage;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.EnclosingMethodAttribute;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.LineNumberInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Which method each line of the source is written in, from the line tables of
 * the compiled classes. JaCoCo's report says only where a method begins, which
 * is not enough: a field, or the rest of a method, may follow a class written
 * inside it.
 */
final class SourceMethods implements CoverageReport.Methods {

    /** A class, and where it is written: in a method of another ({@code outer} and {@code in}), in another, or on its own. */
    private record Type(String file, String outer, String in, String name, Map<String, Integer> starts) {}

    private final Map<String, Type> types = new HashMap<>();
    private final Map<String, Map<Integer, CoverageReport.Method>> files = new HashMap<>();

    /** Read every class under a folder. */
    SourceMethods(Path classes) throws IOException {
        List<Path> all;
        try (Stream<Path> found = Files.walk(classes)) { all = found.filter(p -> p.toString().endsWith(".class")).toList(); }
        List<ClassModel> models = new java.util.ArrayList<>();
        for (Path p : all) {
            ClassModel c = ClassFile.of().parse(p);
            if (c.findAttribute(Attributes.sourceFile()).isEmpty()) continue;
            models.add(c);
            types.put(c.thisClass().asInternalName(), type(c));
        }
        for (ClassModel c : models) {
            Map<Integer, CoverageReport.Method> lines = files.computeIfAbsent(type(c).file, f -> new HashMap<>());
            for (MethodModel m : c.methods()) {
                CoverageReport.Method in = writtenIn(c.thisClass().asInternalName(), key(m), firstLine(m));
                // A line two methods share (a method on one line with the lambda in it) is the one's that begins first.
                for (int l : linesOf(m)) lines.merge(l, in, (a, b) -> b.start() < a.start() ? b : a);
            }
        }
    }

    @Override public CoverageReport.Method at(String file, int line) {
        return files.getOrDefault(file, Map.of()).getOrDefault(line, new CoverageReport.Method("", 0));
    }

    /** The method as a reader of the source sees it: a lambda or an unnamed class is part of the method around it. */
    private CoverageReport.Method writtenIn(String cls, String method, int line) {
        Type t = types.get(cls);
        if (t.in != null && types.containsKey(t.outer)) return writtenIn(t.outer, t.in, line);
        String name = method.substring(0, method.indexOf('('));
        int start = t.starts.getOrDefault(method, line);
        if (name.startsWith("lambda$")) {
            String of = name.substring(7, name.lastIndexOf('$'));   // "read", or "new" and "static" for a field's
            name = of;
            start = 0;
            for (Map.Entry<String, Integer> e : t.starts.entrySet()) {   // of two methods with that name, the one it is in
                if (e.getKey().startsWith(of + "(") && e.getValue() <= line) start = Math.max(start, e.getValue());
            }
            if (start == 0) name = "<init>";
        }
        String within = nesting(cls);
        if (name.startsWith("<")) return new CoverageReport.Method(within, 0);   // constructors and fields: the class as a whole
        return new CoverageReport.Method(within.isEmpty() ? name : within + "." + name, start);
    }

    /** "Inner" or "Inner.Deeper" for a class written in another, "" for one on its own. */
    private String nesting(String cls) {
        Type t = types.get(cls);
        if (t == null || t.outer == null) return "";
        String outer = nesting(t.outer);
        return outer.isEmpty() ? t.name : outer + "." + t.name;
    }

    private static Type type(ClassModel c) {
        String self = c.thisClass().asInternalName();
        String file = "src/" + self.substring(0, self.lastIndexOf('/') + 1) + c.findAttribute(Attributes.sourceFile()).get().sourceFile().stringValue();
        String outer = null, in = null, name = "";
        for (InnerClassInfo i : c.findAttribute(Attributes.innerClasses()).map(a -> a.classes()).orElse(List.of())) {
            if (!i.innerClass().asInternalName().equals(self)) continue;
            outer = i.outerClass().map(o -> o.asInternalName()).orElse(null);
            name = i.innerName().map(n -> n.stringValue()).orElse("");
        }
        EnclosingMethodAttribute e = c.findAttribute(Attributes.enclosingMethod()).orElse(null);
        if (e != null) {
            outer = e.enclosingClass().asInternalName();
            in = e.enclosingMethod().map(m -> m.name().stringValue() + m.type().stringValue()).orElse("<init>()");
        }
        Map<String, Integer> starts = new HashMap<>();
        for (MethodModel m : c.methods()) if (firstLine(m) > 0) starts.put(key(m), firstLine(m));
        return new Type(file, outer, in, name, starts);
    }

    private static String key(MethodModel m) { return m.methodName().stringValue() + m.methodType().stringValue(); }

    private static int firstLine(MethodModel m) { return linesOf(m).stream().mapToInt(l -> l).min().orElse(0); }

    private static List<Integer> linesOf(MethodModel m) {
        return m.findAttribute(Attributes.code()).flatMap(code -> code.findAttribute(Attributes.lineNumberTable()))
                .map(t -> t.lineNumbers().stream().map(LineNumberInfo::lineNumber).toList()).orElse(List.of());
    }
}
