package opensuite.engine;

import com.sun.net.httpserver.HttpServer;
import opensuite.core.ScanTask;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The leaves of JSON in parameters as insertion points: how a configuration asks for them, what the engine is told, and what is
 * said when the engine's add-on cannot do it.
 */
public final class NestedInsertionPointsTest {

    private static ScanConfig configWith(int mask) {
        return new ScanConfig("t", 1, 1, true, true, 0, 10, 0, "MEDIUM", "MEDIUM", mask, ScanConfig.RPC_ALL, 0, 0);
    }

    private static ScanTask taskFor() { return new ScanTask(ScanTask.Type.LIVE_ACTIVE, "audit", ""); }

    public void run() {
        Harness.suite("nested values as insertion points");

        Harness.test("the nested values are not one of the engine's kinds, are in no preset, and are left out of what the engine is told", () -> {
            Expect.equal(ScanConfig.INJECT_NESTED & ScanConfig.INJECT_ALL, 0, "not among the engine's own kinds");
            for (String preset : new String[]{"Fast", "Balanced", "Deep", "Thorough"}) {
                try { Expect.equal(ScanConfig.preset(preset).injectableMask() & ScanConfig.INJECT_NESTED, 0, preset + " does not use them"); }
                catch (RuntimeException e) { /* a preset this build does not have */ }
            }
            try (Engine e = new Engine()) {
                e.api().setInjectableParams(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NESTED);
                Expect.equal(e.injectable.get(), "Integer=" + ScanConfig.INJECT_ALL, "the engine is not given a bit it does not know");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("the add-on is asked to use the nested values when the configuration says so, and to stop when it does not", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = taskFor();
                ZapScanner scanner = new ZapScanner(new SuiteContext(), e.api());
                scanner.applyNestedInsertionPoints(configWith(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NESTED), task);
                Expect.equal(e.nested.get(), "query=true&form=true", "asked to use them");
                Expect.isTrue(String.join("\n", task.logLines()).contains("leaves of JSON in query and form parameters are used"), String.join("\n", task.logLines()));
                Expect.equal(task.caution(), "", "no caution");
                scanner.applyNestedInsertionPoints(configWith(ScanConfig.INJECT_ALL), taskFor());
                Expect.equal(e.nested.get(), "query=false&form=false", "and asked to stop when the next scan does not want them");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("the nested values follow the ticks of the places they are in", () -> {
            try (Engine e = new Engine()) {
                ZapScanner scanner = new ZapScanner(new SuiteContext(), e.api());
                scanner.applyNestedInsertionPoints(configWith(ScanConfig.INJECT_QUERY | ScanConfig.INJECT_NESTED), taskFor());
                Expect.equal(e.nested.get(), "query=true&form=false", "nested values in the query only, for the query alone is ticked");
                scanner.applyNestedInsertionPoints(configWith(ScanConfig.INJECT_BODY | ScanConfig.INJECT_NESTED), taskFor());
                Expect.equal(e.nested.get(), "query=false&form=true", "nested values in the form only");
                ScanTask none = taskFor();
                scanner.applyNestedInsertionPoints(configWith(ScanConfig.INJECT_NESTED | ScanConfig.INJECT_HEADERS), none);
                Expect.equal(e.nested.get(), "query=false&form=false", "neither place ticked: no nested values");
                Expect.equal(none.logLines().size(), 0, "and nothing said of nested values in use");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an old add-on is said to be one when the nested values are asked for, and is not troubled when they are not", () -> {
            try (Engine e = new Engine()) {
                e.gate = ZapApi.NESTED_NEEDS_GATE - 1;
                ScanTask asked = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNestedInsertionPoints(configWith(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NESTED), asked);
                String log = String.join("\n", asked.logLines());
                Expect.isTrue(log.contains("Not using the leaves of JSON in parameters") && log.contains("older than version " + ZapApi.NESTED_NEEDS_GATE) && log.contains("whole values only"), log);
                Expect.isTrue(asked.caution().contains("not using nested values"), "the card says so: " + asked.caution());
                ScanTask quiet = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNestedInsertionPoints(configWith(ScanConfig.INJECT_ALL), quiet);
                Expect.equal(quiet.logLines().size(), 0, "nothing said");
                Expect.isNull(e.nested.get(), "nothing asked of it");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on that fails is said when the nested values are asked for, and in the log when they are not", () -> {
            try (Engine e = new Engine()) {
                e.failing = true;
                ScanTask asked = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNestedInsertionPoints(configWith(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NESTED), asked);
                Expect.isTrue(asked.caution().contains("not using nested values"), "the card says so: " + asked.caution());
                ScanTask not = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNestedInsertionPoints(configWith(ScanConfig.INJECT_ALL), not);
                Expect.isTrue(String.join("\n", not.logLines()).contains("could not be taken out"), String.join("\n", not.logLines()));
                Expect.isTrue(not.caution().contains("may be in use"), "the card says nested values may still be on: " + not.caution());
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on that answers with something else is not taken as having done it", () -> {
            try (Engine e = new Engine()) {
                e.echo = "unexpected";
                boolean failed = false;
                try { e.api().setNestedInsertionPoints(true, false); } catch (java.io.IOException x) { failed = true; }
                Expect.isTrue(failed, "an answer that is not the setting is an error");
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    /** Stands in for the engine: an add-on at the version asked for, which takes the setting, or fails. */
    private static final class Engine implements AutoCloseable {
        final AtomicReference<String> nested = new AtomicReference<>(), injectable = new AtomicReference<>();
        volatile int gate = ZapApi.NESTED_NEEDS_GATE;
        volatile boolean failing;
        volatile String echo;
        final HttpServer server;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String query = x.getRequestURI().getRawQuery() == null ? "" : x.getRequestURI().getRawQuery().replaceAll("apikey=[^&]*&?", "").replaceAll("&$", "");
                String body = "{\"Result\":\"OK\"}";
                int code = 200;
                if (path.contains("/autoupdate/view/installedAddons")) body = "{\"installedAddons\":[{\"id\":\"opensuitegate\",\"version\":\"" + gate + "\"}]}";
                else if (path.contains("/ascan/action/setOptionTargetParamsInjectable")) injectable.set(query);
                else if (path.contains("/opensuitegate/action/nestedPoints")) {
                    nested.set(query);
                    if (failing) { code = 400; body = "{\"code\":\"illegal_parameter\",\"message\":\"boom\"}"; }
                    else body = "{\"nested\":\"" + (echo != null ? echo : query.replace("&", ",")) + "\"}";
                }
                byte[] out = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(code, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), ""); }

        @Override public void close() { server.stop(0); }
    }
}
