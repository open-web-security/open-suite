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
 * The payload relocation rules: how a configuration asks for them, what the engine is told, and what is said when the engine's
 * add-on cannot do it.
 */
public final class RelocationPointsTest {

    private static ScanConfig configWith(int mask) {
        return new ScanConfig("t", 1, 1, true, true, 0, 10, 0, "MEDIUM", "MEDIUM", mask, ScanConfig.RPC_ALL, 0, 0);
    }

    private static ScanTask taskFor() { return new ScanTask(ScanTask.Type.LIVE_ACTIVE, "audit", ""); }

    public void run() {
        Harness.suite("payload relocation rules");

        Harness.test("the rules are six bits above the engine's kinds, in no preset, and left out of what the engine is told", () -> {
            Expect.equal(ScanConfig.RELOCATE_ALL & ScanConfig.INJECT_ALL, 0, "not among the engine's own kinds");
            Expect.equal(ScanConfig.RELOCATE_ALL & (ScanConfig.INJECT_NAME | ScanConfig.INJECT_NESTED), 0, "nor the other kinds the add-on adds");
            Expect.equal(ScanConfig.RELOCATE_ALL >> ScanConfig.RELOCATION_SHIFT, 63, "six rules");
            Expect.equal(ScanConfig.RELOCATE_FIRST, 1 << ScanConfig.RELOCATION_SHIFT, "the first is the add-on's first bit");
            for (String preset : new String[]{"Fast", "Balanced", "Deep", "Thorough"}) {
                try { Expect.equal(ScanConfig.preset(preset).injectableMask() & ScanConfig.RELOCATE_ALL, 0, preset + " does not use them"); }
                catch (RuntimeException e) { /* a preset this build does not have */ }
            }
            try (Engine e = new Engine()) {
                e.api().setInjectableParams(ScanConfig.INJECT_ALL | ScanConfig.RELOCATE_ALL);
                Expect.equal(e.injectable.get(), "Integer=" + ScanConfig.INJECT_ALL, "the engine is not given a bit it does not know");
            } catch (Exception x) { throw new RuntimeException(x); }
            Expect.equal(ScanConfig.MOST_RELOCATED_PARAMETERS, osertsuite.gate.Relocation.MOST_PAIRS, "the app and the add-on say the same number");
        });

        Harness.test("the add-on is asked for the rules the configuration ticks, and for none when it ticks none", () -> {
            try (Engine e = new Engine()) {
                ScanTask task = taskFor();
                ZapScanner scanner = new ZapScanner(new SuiteContext(), e.api());
                scanner.applyRelocations(configWith(ScanConfig.INJECT_ALL | ScanConfig.RELOCATE_FIRST | (ScanConfig.RELOCATE_FIRST << 3)), task);
                Expect.equal(e.ways.get(), "ways=9", "the first and the fourth, as the add-on's bits");
                Expect.isTrue(String.join("\n", task.logLines()).contains("moved to another place (2 rules)"), String.join("\n", task.logLines()));
                Expect.equal(task.caution(), "", "no caution");
                ScanTask one = taskFor();
                scanner.applyRelocations(configWith(ScanConfig.RELOCATE_FIRST << 5), one);
                Expect.equal(e.ways.get(), "ways=32", "cookie to body");
                Expect.isTrue(String.join("\n", one.logLines()).contains("(1 rule)"), "singular: " + String.join("\n", one.logLines()));
                ScanTask none = taskFor();
                scanner.applyRelocations(configWith(ScanConfig.INJECT_ALL), none);
                Expect.equal(e.ways.get(), "ways=0", "and asked to stop when the next scan does not want them");
                Expect.equal(none.logLines().size(), 0, "nothing said of rules in use");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an old add-on is said to be one when the rules are asked for, and is not troubled when they are not", () -> {
            try (Engine e = new Engine()) {
                e.gate = ZapApi.RELOCATION_NEEDS_GATE - 1;
                ScanTask asked = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyRelocations(configWith(ScanConfig.RELOCATE_FIRST), asked);
                String log = String.join("\n", asked.logLines());
                Expect.isTrue(log.contains("Not moving parameters to other places") && log.contains("older than version " + ZapApi.RELOCATION_NEEDS_GATE), log);
                Expect.isTrue(asked.caution().contains("not relocating"), "the card says so: " + asked.caution());
                ScanTask quiet = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyRelocations(configWith(ScanConfig.INJECT_ALL), quiet);
                Expect.equal(quiet.logLines().size(), 0, "nothing said");
                Expect.isNull(e.ways.get(), "nothing asked of it");
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on that fails is said when the rules are asked for, and in the log when they are not", () -> {
            try (Engine e = new Engine()) {
                e.failing = true;
                ScanTask asked = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyRelocations(configWith(ScanConfig.RELOCATE_FIRST), asked);
                Expect.isTrue(asked.caution().contains("not relocating"), "the card says so: " + asked.caution());
                ScanTask not = taskFor();
                new ZapScanner(new SuiteContext(), e.api()).applyRelocations(configWith(ScanConfig.INJECT_ALL), not);
                Expect.isTrue(String.join("\n", not.logLines()).contains("could not be turned off"), String.join("\n", not.logLines()));
                Expect.isTrue(not.caution().contains("may be in use"), "the card says relocation may still be on: " + not.caution());
            } catch (Exception x) { throw new RuntimeException(x); }
        });

        Harness.test("an add-on that answers with something else is not taken as having done it", () -> {
            try (Engine e = new Engine()) {
                e.echo = "unexpected";
                boolean failed = false;
                try { e.api().setRelocations(5); } catch (java.io.IOException x) { failed = true; }
                Expect.isTrue(failed, "an answer that is not the setting is an error");
            } catch (Exception x) { throw new RuntimeException(x); }
        });
    }

    /** Stands in for the engine: an add-on at the version asked for, which takes the setting, or fails. */
    private static final class Engine implements AutoCloseable {
        final AtomicReference<String> ways = new AtomicReference<>(), injectable = new AtomicReference<>();
        volatile int gate = ZapApi.RELOCATION_NEEDS_GATE;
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
                else if (path.contains("/osertsuitegate/action/relocations")) {
                    ways.set(query);
                    if (failing) { code = 400; body = "{\"code\":\"illegal_parameter\",\"message\":\"boom\"}"; }
                    else body = "{\"ways\":\"" + (echo != null ? echo : query.replace("ways=", "")) + "\"}";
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
