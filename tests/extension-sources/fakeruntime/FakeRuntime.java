package fakeruntime;

import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;

import javax.script.AbstractScriptEngine;
import javax.script.Bindings;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineFactory;
import javax.script.ScriptException;
import javax.script.SimpleBindings;
import javax.swing.JPanel;
import java.io.IOException;
import java.io.Reader;
import java.util.List;

/**
 * Stands in for Jython and JRuby, so that loading a script extension can be
 * tested without either. Its language has three commands, one a line: "tool
 * NAME" makes the tool, "print TEXT" prints, and "fail TEXT" fails.
 */
public final class FakeRuntime implements ScriptEngineFactory {

    /** The tool a script makes. */
    public static final class Tool implements ToolModule {
        private final String name;
        Tool(String name) { this.name = name; }
        @Override public String name() { return name; }
        @Override public void init(SuiteContext ctx) { ctx.settings().addListener(key -> { }); }
        @Override public Tab[] tabs() { return new Tab[] { new Tab(name, new JPanel()) }; }
        @Override public java.io.Serializable saveState() { return Thread.currentThread().getName(); }
    }

    private static final class Engine extends AbstractScriptEngine {
        private Object tool;

        @Override public Object eval(String script, ScriptContext c) throws ScriptException {
            if (script.equals("$extension")) return tool;
            int n = 0;
            for (String line : script.split("\n")) {
                n++;
                try {
                    if (line.startsWith("tool ")) { tool = new Tool(line.substring(5).strip()); put("extension", tool); }
                    if (line.startsWith("print ")) c.getWriter().write(line.substring(6) + "\n");
                } catch (IOException e) { throw new ScriptException(e); }
                if (line.startsWith("fail ")) throw new ScriptException(line.substring(5), String.valueOf(c.getAttribute(ScriptEngine.FILENAME)), n);
            }
            return null;
        }
        @Override public Object eval(Reader r, ScriptContext c) { throw new UnsupportedOperationException(); }
        @Override public Bindings createBindings() { return new SimpleBindings(); }
        @Override public ScriptEngineFactory getFactory() { return new FakeRuntime(); }
    }

    @Override public ScriptEngine getScriptEngine() { return new Engine(); }
    @Override public List<String> getNames() { return List.of("python", "jruby"); }
    @Override public String getEngineName() { return "fake"; }
    @Override public String getEngineVersion() { return "1"; }
    @Override public List<String> getExtensions() { return List.of(); }
    @Override public List<String> getMimeTypes() { return List.of(); }
    @Override public String getLanguageName() { return "fake"; }
    @Override public String getLanguageVersion() { return "1"; }
    @Override public Object getParameter(String key) { return null; }
    @Override public String getMethodCallSyntax(String obj, String m, String... args) { return ""; }
    @Override public String getOutputStatement(String text) { return ""; }
    @Override public String getProgram(String... statements) { return ""; }
}
