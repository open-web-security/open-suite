package osertsuite.script;

import osertsuite.core.HttpMessage;
import osertsuite.script.api.Http;
import osertsuite.script.api.HttpRequest;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.Issue;
import osertsuite.script.api.Utilities;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;
import javax.tools.ToolProvider;

/**
 * A script body is compiled in memory, its errors are given at the script's
 * own lines, the same source is compiled once, and a script that would close
 * OSERT Suite is refused.
 */
public final class ScriptCompilerTest {

    private static ScriptCompiler compiler() { return new ScriptCompiler(ToolProvider.getSystemJavaCompiler()); }

    private static HttpRequestResponse empty() {
        return new HttpRequestResponse(HttpRequest.of(null, new HttpMessage(new byte[0])), null);
    }

    private static int lineOf(String error) {
        Expect.isTrue(error.startsWith("line "), "an error with a line: " + error);
        return Integer.parseInt(error.substring(5, error.indexOf(':')));
    }

    public void run() {
        Harness.suite("script compiler");

        Harness.test("compiles and runs a body", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("utilities.log(\"hi\");");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            Utilities u = new Utilities(s -> { });
            try { c.fn().action(empty(), u); } catch (Exception e) { throw new AssertionError(e); }
            Expect.equal(u.logLines(), List.of("hi"), "log");
        });

        Harness.test("a compile error is given at the script's line", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("int a = 1;\nutilities.lg(\"x\");\n");
            Expect.isFalse(c.ok(), "compiled");
            Expect.equal(c.errors().size(), 1, "one error: " + c.errors());
            Expect.equal(lineOf(c.errors().get(0)), 2, "line");
        });

        Harness.test("an unknown name says which name", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("utilities.lg(\"x\");");
            Expect.equal(c.errors(), List.of("line 1: cannot find symbol (method lg(String))"), "errors");
        });

        Harness.test("unbalanced braces stay inside the script's lines", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("if (true) {\nutilities.log(1);\n");
            Expect.isFalse(c.ok(), "compiled");
            for (String e : c.errors()) {
                int n = lineOf(e);
                Expect.isTrue(n >= 1 && n <= 2, "line in 1..2: " + e);
            }
        });

        Harness.test("a return value in the action is an error at its line", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("return 5;");
            Expect.isFalse(c.ok(), "compiled");
            Expect.equal(lineOf(c.errors().get(0)), 1, "line");
        });

        Harness.test("the same source is compiled once", () -> {
            ScriptCompiler sc = compiler();
            Compiled<CustomActionFn> first = sc.compileCustomAction("int a = 1;");
            Expect.isTrue(sc.compileCustomAction("int a = 1;") == first, "the cached result for the same source");
            Expect.isTrue(sc.compileCustomAction("int a = 2;") != first, "a new result for a changed source");
        });

        Harness.test("a runtime error is given at the script's line", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("utilities.log(1);\nObject o = null;\no.toString();");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            try {
                c.fn().action(empty(), new Utilities(s -> { }));
                throw new AssertionError("expected a NullPointerException");
            } catch (NullPointerException e) {
                Expect.equal(ScriptCompiler.scriptLine(c.className(), e.getStackTrace()), 3, "line");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });

        Harness.test("a script that would exit OSERT Suite is refused", () -> {
            ScriptCompiler sc = compiler();
            Compiled<CustomActionFn> c = sc.compileCustomAction("int x = 1;\nSystem.exit(0);");
            Expect.equal(c.errors(), List.of("line 2: a script may not exit OSERT Suite (System.exit / Runtime.halt)"), "errors");
            Expect.isFalse(sc.compileCustomAction("Runtime r = Runtime.getRuntime();\nr.halt(1);").ok(), "halt through a variable");
        });

        Harness.test("exit named in a comment or a string is not a call", () -> {
            Compiled<CustomActionFn> c = compiler().compileCustomAction("// System.exit(0) would close OSERT Suite\nutilities.log(\"System.exit(0)\");");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
        });

        Harness.test("a scan check compiles and returns its findings", () -> {
            Compiled<CheckFn> c = compiler().compileCheck("return List.of(Issue.of(\"t\", Issue.Severity.LOW));");
            Expect.isTrue(c.ok(), "compiled: " + c.errors());
            try {
                List<Issue> found = c.fn().check(empty(), new Utilities(s -> { }), Http.unavailable("test"));
                Expect.equal(found.size(), 1, "one finding");
                Expect.equal(found.get(0).title(), "t", "title");
            } catch (Exception e) { throw new AssertionError(e); }
        });

        Harness.test("a scan check's error is at the script's own line", () -> {
            Compiled<CheckFn> c = compiler().compileCheck("int a = 1;\nreturn List.off();\n");
            Expect.isFalse(c.ok(), "compiled");
            Expect.equal(lineOf(c.errors().get(0)), 2, "line");
        });

        Harness.test("a scan check may not exit OSERT Suite", () -> {
            Compiled<CheckFn> c = compiler().compileCheck("System.exit(0);\nreturn List.of();");
            Expect.isFalse(c.ok(), "refused");
            Expect.equal(lineOf(c.errors().get(0)), 1, "line");
        });

        Harness.test("the same body as an action and as a check does not share a cache entry", () -> {
            ScriptCompiler sc = compiler();
            Compiled<CustomActionFn> a = sc.compileCustomAction("int a = 1;");
            Compiled<CheckFn> k = sc.compileCheck("int a = 1;\nreturn List.of();");
            Compiled<CheckFn> same = sc.compileCheck("int a = 1;\nreturn List.of();");
            Expect.isTrue(a.ok() && k.ok(), "both compile");
            Expect.isTrue(!a.className().equals(k.className()), "different classes");
            Expect.isTrue(k == same, "a check is cached");
            Expect.isTrue(a.fn() instanceof CustomActionFn && k.fn() instanceof CheckFn, "each its own kind");
        });

        Harness.test("a check with the same text as an action gets its own class", () -> {
            ScriptCompiler sc = compiler();
            String body = "int a = 1;\nreturn List.of();";
            Compiled<CustomActionFn> asAction = sc.compileCustomAction(body);
            Expect.isFalse(asAction.ok(), "a value returned from an action is an error");
            Expect.isTrue(sc.compileCheck(body).ok(), "the same text is fine as a check");
        });

        Harness.test("a script cannot add initialisers or members that run when it is loaded", () -> {
            String hit = "scan.check.hit." + System.nanoTime();
            String[] evil = {
                    "return List.of();\n} static { System.setProperty(\"" + hit + "\", \"static\"); }\nvoid z() {",
                    "return List.of();\n} { System.setProperty(\"" + hit + "\", \"instance\"); }\nvoid z() {",
                    "return List.of();\n} int field = Integer.getInteger(\"" + hit + "\", 1);\nvoid z() {",
            };
            for (String body : evil) {
                Compiled<CheckFn> c = compiler().compileCheck(body);
                Expect.isFalse(c.ok(), "refused: " + body);
                Expect.isTrue(c.errors().get(0).startsWith("line ") && c.errors().get(0).contains("body of one method"), "the error: " + c.errors());
                Expect.isNull(System.getProperty(hit), "nothing ran");
            }
            Compiled<CustomActionFn> a = compiler().compileCustomAction("} static { System.setProperty(\"" + hit + "\", \"static\"); }\nvoid z() {");
            Expect.isFalse(a.ok(), "a custom action too");
            Expect.isNull(System.getProperty(hit), "nothing ran");
        });

        Harness.test("lambdas, local classes and anonymous classes are still a script's own", () -> {
            Compiled<CheckFn> c = compiler().compileCheck("Runnable r = () -> utilities.log(\"x\");\nr.run();\n"
                    + "Object o = new Object() { int n = 1; };\nrecord P(int a) { }\nreturn List.of();");
            Expect.isTrue(c.ok(), "compiles: " + c.errors());
        });

        Harness.test("a kind knows its entry method, and every kind is runnable", () -> {
            Expect.equal(ScriptKind.CUSTOM_ACTION.entry(), "action", "action");
            Expect.equal(ScriptKind.SCAN_CHECK.entry(), "check", "check");
            Expect.equal(ScriptKind.TABLE_COLUMN.entry(), "column", "column");
            Expect.isTrue(ScriptKind.SCAN_CHECK.runnable() && ScriptKind.FILTER.runnable()
                    && ScriptKind.TABLE_COLUMN.runnable(), "runnable kinds");
            Compiled<?> filter = compiler().compile(ScriptKind.FILTER, "return requestResponse.request().method().equals(\"GET\");");
            Expect.isTrue(filter.ok() && filter.fn() instanceof FilterFn, "a filter compiles: " + filter.errors());
            Compiled<?> column = compiler().compile(ScriptKind.TABLE_COLUMN, "return 1;");
            Expect.isTrue(column.ok() && column.fn() instanceof TableColumnFn, "a column compiles: " + column.errors());
            Compiled<?> viaKind = compiler().compile(ScriptKind.SCAN_CHECK, "return List.of();");
            Expect.isTrue(viaKind.ok(), "the generic path compiles a check: " + viaKind.errors());
        });

        Harness.test("no compiler is reported", () -> {
            ScriptCompiler sc = new ScriptCompiler(null);
            Expect.isFalse(sc.available(), "available");
            Compiled<CustomActionFn> c = sc.compileCustomAction("int a;");
            Expect.isFalse(c.ok(), "compiled");
            Expect.equal(c.errors(), List.of("no Java compiler is available in this runtime"), "error");
        });
    }
}
