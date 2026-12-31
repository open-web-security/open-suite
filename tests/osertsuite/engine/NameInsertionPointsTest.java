package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.ScanTask;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The names of parameters as insertion points: how a configuration asks for them, what the engine is told, and what is
 * said when the engine's add-on cannot do it.
 */
public final class NameInsertionPointsTest {

    private static ScanConfig configWith(int mask) {
        return new ScanConfig("t", 1, 1, true, true, 0, 10, 0, "MEDIUM", "MEDIUM", mask, ScanConfig.RPC_ALL, 0, 0);
    }

    private static ScanTask taskFor() { return new ScanTask(ScanTask.Type.LIVE_ACTIVE, "audit", ""); }

    public void run() {
        Harness.suite("parameter names as insertion points");

        Harness.test("the names are not one of the engine's kinds, are in the fuller scan types only, and are left out of what the engine is told", () -> {
            Expect.equal(ScanConfig.INJECT_NAME & ScanConfig.INJECT_ALL, 0, "not among the engine's own kinds");
            for (String preset : new String[]{"Lightweight", "Fast"})
                Expect.equal(ScanConfig.preset(preset).injectableMask() & ScanConfig.INJECT_NAME, 0, preset + " does not use them");
            for (String preset : new String[]{"Balanced", "Deep"})
                Expect.isTrue((ScanConfig.preset(preset).injectableMask() & ScanConfig.INJECT_NAME) != 0, preset + " uses them");
            try (Engine e = new Engine()) {
                e.api().setInjectableParams(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NAME);
                Expect.equal(e.injectable.get(), "Integer=" + ScanConfig.INJECT_ALL, "the engine is not given a bit it does not know");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("the add-on is asked to use the names when the configuration says so, and to stop when it does not", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = taskFor();
                ZapScanner scanner = new ZapScanner(new SuiteContext(), e.api());
                scanner.applyNameInsertionPoints(configWith(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NAME), task);
                Expect.equal(e.names.get(), "query=true&form=true", "asked to use them");
                Expect.isTrue(String.join("\n", task.logLines()).contains("names of parameters are used"), String.join("\n", task.logLines()));
                Expect.equal(task.caution(), "", "no caution");
                scanner.applyNameInsertionPoints(configWith(ScanConfig.INJECT_ALL), taskFor());
                Expect.equal(e.names.get(), "query=false&form=false", "and asked to stop when the next scan does not want them");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("the names follow the ticks of the places they are in", () -> {
            try (Engine e = new Engine()) {
                ZapScanner scanner = new ZapScanner(new SuiteContext(), e.api());
                scanner.applyNameInsertionPoints(configWith(ScanConfig.INJECT_QUERY | ScanConfig.INJECT_NAME), taskFor());
                Expect.equal(e.names.get(), "query=true&form=false", "names in the query only, for the query alone is ticked");
                scanner.applyNameInsertionPoints(configWith(ScanConfig.INJECT_BODY | ScanConfig.INJECT_NAME), taskFor());
                Expect.equal(e.names.get(), "query=false&form=true", "names in the form only");
                ScanTask none = taskFor();
                scanner.applyNameInsertionPoints(configWith(ScanConfig.INJECT_NAME | ScanConfig.INJECT_HEADERS), none);
                Expect.equal(e.names.get(), "query=false&form=false", "neither place ticked: no names");
                Expect.equal(none.logLines().size(), 0, "and nothing said of names in use");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an old add-on is said to be one when the names are asked for, and is not troubled when they are not", () -> {
            try (Engine e = new Engine()) {
                e.gate = ZapApi.NAMES_NEED_GATE - 1;
                ScanTask asked = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNameInsertionPoints(configWith(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NAME), asked);
                String log = String.join("\n", asked.logLines());
                Expect.isTrue(log.contains("Not using the names of parameters") && log.contains("older than version " + ZapApi.NAMES_NEED_GATE) && log.contains("values only"), log);
                Expect.isTrue(asked.caution().contains("not using parameter names"), "the card says so: " + asked.caution());
                ScanTask quiet = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNameInsertionPoints(configWith(ScanConfig.INJECT_ALL), quiet);
                Expect.equal(quiet.logLines().size(), 0, "nothing said");
                Expect.isNull(e.names.get(), "nothing asked of it");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on that fails is said when the names are asked for, and in the log when they are not", () -> {
            try (Engine e = new Engine()) {
                e.failing = true;
                ScanTask asked = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNameInsertionPoints(configWith(ScanConfig.INJECT_ALL | ScanConfig.INJECT_NAME), asked);
                Expect.isTrue(asked.caution().contains("not using parameter names"), "the card says so: " + asked.caution());
                ScanTask not = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyNameInsertionPoints(configWith(ScanConfig.INJECT_ALL), not);
                Expect.isTrue(String.join("\n", not.logLines()).contains("could not be taken out"), String.join("\n", not.logLines()));
                Expect.isTrue(not.caution().contains("may be in use"), "the card says names may still be on: " + not.caution());
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on that answers with something else is not taken as having done it", () -> {
            try (Engine e = new Engine()) {
                e.echo = "unexpected";
                boolean failed = false;
                try { e.api().setNameInsertionPoints(true, false); } catch (java.io.IOException x) { failed = true; }
                Expect.isTrue(failed, "an answer that is not the setting is an error");
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    /** Stands in for the engine: an add-on at the version asked for, which takes the setting, or fails. */
    private static final class Engine implements AutoCloseable {
        final AtomicReference<String> names = new AtomicReference<>(), injectable = new AtomicReference<>();
        volatile int gate = ZapApi.NAMES_NEED_GATE;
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
                if (path.contains("/autoupdate/view/installedAddons")) body = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"" + gate + "\"}]}";
                else if (path.contains("/ascan/action/setOptionTargetParamsInjectable")) injectable.set(query);
                else if (path.contains("/osertsuitegate/action/pointKinds")) {
                    names.set(query);
                    if (failing) { code = 400; body = "{\"code\":\"illegal_parameter\",\"message\":\"boom\"}"; }
                    else body = "{\"names\":\"" + (echo != null ? echo : query.replace("&", ",")) + "\"}";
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
