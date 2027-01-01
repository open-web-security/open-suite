package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The suite runs with no window ({@code --headless}), so what does the work
 * there must not come to lean on what draws the windows: in {@code core},
 * {@code engine} and {@code proxy}, only the screens named here may use Swing,
 * AWT's windows, the {@code ui} package or another tool's window classes.
 *
 * <p>The compiled classes are read, not the sources, so a type written out in
 * full in the middle of a line counts as much as an imported one. This says
 * who uses what; that the suite does start without a display is
 * {@code HeadlessStartTest}'s to show.
 */
public final class HeadlessBoundaryTest {

    private static final List<String> PACKAGES = List.of("core", "engine", "proxy");

    /** The proxy's own screens, which live beside it. */
    private static final Set<String> SCREENS = Set.of(
            "proxy.BrowserSettingsPanel", "proxy.BrowserSetup", "proxy.CertificateActions", "proxy.FilterDialog",
            "proxy.HistoryContextMenu", "proxy.InterceptRuleDialog", "proxy.InterceptRulesPanel", "proxy.ListenerDialog",
            "proxy.ListenersPanel", "proxy.MatchReplacePanel", "proxy.ProxyTool", "proxy.RuleWindow",
            "proxy.TlsPassThroughPanel", "proxy.UpstreamProxyPanel");

    /** Not screens, and allowed exactly these. */
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            // What a tool or an extension hands the window to show.
            "core.ToolModule", Set.of("javax.swing.JComponent", "javax.swing.JMenu"),
            "core.ExtensionHooks", Set.of("javax.swing.JComponent"),
            // The window, kept for the tools to open dialogs on (none without a display), an extension's editor tab, and
            // the MCP service, which refuses rather than asks when there is no display.
            "core.SuiteContext", Set.of("java.awt.Frame", "javax.swing.JComponent", "osertsuite.mcp.McpService"),
            // Watches the event thread, and is started only once the window is up.
            "core.FreezeWatch", Set.of("java.awt.event.ActionEvent", "java.awt.event.ActionListener", "javax.swing.Timer",
                    "osertsuite.ui.Main"),
            // The version, for the log.
            "core.Debug", Set.of("osertsuite.ui.Main"),
            // Says why the browser did not start; only the window's buttons start it.
            "proxy.EmbeddedBrowser", Set.of("java.awt.Component", "java.awt.KeyboardFocusManager", "java.awt.Window",
                    "javax.swing.JOptionPane"),
            // The address of the documentation, a constant.
            "proxy.StartPage", Set.of("osertsuite.ui.Unbuilt"));

    /**
     * Needs no display: pictures and drawing on them, what a table model is
     * made from, handing work to the event thread, and asking whether there is
     * a display at all.
     */
    private static final Pattern DISPLAY_FREE = Pattern.compile(
            "java\\.awt\\.(image|geom)\\..+"
            + "|java\\.awt\\.(BasicStroke|Color|Font|Graphics|Graphics2D|GraphicsEnvironment|Point|RenderingHints|Shape|Stroke)"
            + "|javax\\.swing\\.(SwingUtilities|table\\.AbstractTableModel)");

    /** A type inside a field's or method's descriptor, which has no class entry of its own. */
    private static final Pattern IN_DESCRIPTOR = Pattern.compile("L([\\w/$]+)[;<]");

    public void run() {
        Harness.suite("headless boundary");

        Harness.test("nothing but the screens uses windows, in core, engine and proxy", () -> {
            Map<String, Set<String>> extra = new TreeMap<>();
            windowUse().forEach((cls, used) -> {
                if (SCREENS.contains(cls)) return;
                Set<String> more = new TreeSet<>(used);
                more.removeAll(ALLOWED.getOrDefault(cls, Set.of()));
                if (!more.isEmpty()) extra.put(cls, more);
            });
            Expect.isTrue(extra.isEmpty(), "no window code outside the screens, but found " + extra
                    + ". The suite also runs with no window: have a screen listen to the class instead of the class opening a window."
                    + " If it is a screen itself, add it to SCREENS in HeadlessBoundaryTest; if the type needs no display, to DISPLAY_FREE");
        });

        // Also what shows that the classes were read at all: were nothing found, every entry would be out of date.
        Harness.test("the exceptions are all still needed", () -> {
            Map<String, Set<String>> use = windowUse();
            Set<String> stale = new TreeSet<>();
            for (String s : SCREENS) if (!use.containsKey(s)) stale.add(s);
            ALLOWED.forEach((cls, types) -> {
                for (String t : types) if (!use.getOrDefault(cls, Set.of()).contains(t)) stale.add(cls + " -> " + t);
            });
            Expect.isTrue(stale.isEmpty(), "every exception to be in use; take these off the list: " + stale);
        });
    }

    /** Each class of the three packages that uses window code ("proxy.ProxyTool"), with the types it uses. */
    private static Map<String, Set<String>> windowUse() {
        Map<String, Set<String>> named = typesNamed();
        Set<String> windows = new TreeSet<>();   // the suite's own classes that count as window code
        named.forEach((cls, types) -> {
            boolean window = ours(cls) ? SCREENS.contains(cls)
                    : cls.startsWith("ui.") || types.stream().anyMatch(HeadlessBoundaryTest::isToolkitWindow);
            if (window) windows.add("osertsuite." + cls);
        });
        Map<String, Set<String>> use = new TreeMap<>();
        named.forEach((cls, types) -> {
            if (!ours(cls)) return;
            Set<String> used = new TreeSet<>(types);
            used.remove("osertsuite." + cls);
            used.removeIf(t -> !windows.contains(t) && !isToolkitWindow(t));
            if (!used.isEmpty()) use.put(cls, used);
        });
        return use;
    }

    private static boolean ours(String cls) {
        return PACKAGES.contains(cls.substring(0, Math.max(0, cls.indexOf('.'))));
    }

    private static boolean isToolkitWindow(String type) {
        return (type.startsWith("java.awt.") || type.startsWith("javax.swing.")) && !DISPLAY_FREE.matcher(type).matches();
    }

    /** Every compiled class of the suite, by its outermost class and without the leading "osertsuite.", with the types it names. */
    private static Map<String, Set<String>> typesNamed() {
        Map<String, Set<String>> named = new TreeMap<>();
        try {
            Path root = Path.of(SuiteContext.class.getProtectionDomain().getCodeSource().getLocation().toURI()).resolve("osertsuite");
            List<Path> classes;
            try (Stream<Path> all = Files.walk(root)) {
                classes = all.filter(p -> p.toString().endsWith(".class")).toList();
            }
            for (Path p : classes) {
                String cls = outermost(root.relativize(p).toString().replace(".class", "").replace('\\', '/').replace('/', '.'));
                named.computeIfAbsent(cls, c -> new TreeSet<>()).addAll(typesIn(p));
            }
        } catch (IOException | java.net.URISyntaxException e) {
            throw new IllegalStateException("the compiled classes could not be read", e);
        }
        return named;
    }

    /** Every type a class file names, each by its outermost class. */
    private static Set<String> typesIn(Path classFile) throws IOException {
        Set<String> types = new TreeSet<>();
        for (PoolEntry e : ClassFile.of().parse(classFile).constantPool()) {
            if (e instanceof ClassEntry c) {
                types.add(outermost(c.asInternalName().replace('/', '.')));
            } else if (e instanceof Utf8Entry u) {
                Matcher m = IN_DESCRIPTOR.matcher(u.stringValue());
                while (m.find()) types.add(outermost(m.group(1).replace('/', '.')));
            }
        }
        return types;
    }

    private static String outermost(String name) {
        int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }
}
