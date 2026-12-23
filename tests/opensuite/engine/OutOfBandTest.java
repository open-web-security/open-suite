package opensuite.engine;

import com.sun.net.httpserver.HttpServer;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The engine's out-of-band checks are given the Collaborator's server before an audit, once to an engine. */
public final class OutOfBandTest {

    /** An engine's out-of-band API: it holds a server, takes a new one, and notes every action asked of it. */
    private static final class Engine implements AutoCloseable {
        final HttpServer server;
        final List<String> actions = Collections.synchronizedList(new ArrayList<>());
        volatile String has;
        volatile boolean refuses;

        Engine(String has) {
            this.has = has;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (Exception e) { throw new RuntimeException(e); }
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String query = x.getRequestURI().getRawQuery() == null ? "" : x.getRequestURI().getRawQuery();
                String out;
                if (path.contains("/oast/view/getInteractshOptions")) {
                    out = "{\"server\":\"" + this.has + "\",\"pollInSecs\":\"60\",\"authToken\":\"\"}";
                } else if (refuses) {
                    out = "{\"code\":\"missing_parameter\",\"message\":\"Missing Parameter\"}";
                } else {
                    StringBuilder said = new StringBuilder(path.replaceFirst(".*/oast/action/", "").replace("/", ""));
                    for (String pair : query.split("&")) {
                        if (pair.isEmpty() || pair.startsWith("apikey=")) continue;
                        said.append(' ').append(URLDecoder.decode(pair, StandardCharsets.UTF_8));
                    }
                    actions.add(said.toString());
                    if (path.contains("setInteractshOptions"))
                        for (String pair : query.split("&")) if (pair.startsWith("server=")) this.has = URLDecoder.decode(pair.substring(7), StandardCharsets.UTF_8);
                    out = "{\"Result\":\"OK\"}";
                }
                byte[] b = out.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
        }

        ZapApi api() { return new ZapApi("http://127.0.0.1:" + server.getAddress().getPort(), "key"); }

        @Override public void close() { server.stop(0); }
    }

    private static OutOfBand.Outcome apply(Engine e, boolean off, String server, String token) {
        try { return OutOfBand.apply(e.api(), off, server, token); } catch (Exception x) { throw new RuntimeException(x); }
    }

    public void run() {
        Harness.suite("Out-of-band checks");

        Harness.test("an engine with no server is given the Collaborator's, and its active rules are told to use it", () -> {
            try (Engine e = new Engine("")) {
                OutOfBand.Outcome done = apply(e, false, "https://oast.example/", "s3cret");
                Expect.equal(e.actions, List.of("setInteractshOptions server=https://oast.example pollInSecs=10 authToken=s3cret",
                        "setActiveScanService name=Interactsh"), "the server without its last slash, then the service");
                Expect.equal(done.log(), "Out-of-band checks use the Collaborator server oast.example.", "said in the task's log");
                Expect.isFalse(done.hasCaution(), "nothing to warn of");
            }
        });

        Harness.test("a server with no token is given a blank one, which the engine takes where it refuses an empty one", () -> {
            try (Engine e = new Engine("")) {
                apply(e, false, "http://localhost:8200", "");
                Expect.equal(e.actions.get(0), "setInteractshOptions server=http://localhost:8200 pollInSecs=10 authToken= ", "one space");
                e.actions.clear();
                e.has = "";
                apply(e, false, "http://localhost:8200", null);
                Expect.equal(e.actions.get(0), "setInteractshOptions server=http://localhost:8200 pollInSecs=10 authToken= ", "no token at all: the same");
            }
        });

        Harness.test("an engine that has the server already is not given it again", () -> {
            try (Engine e = new Engine("https://OAST.example")) {
                OutOfBand.Outcome done = apply(e, false, "https://oast.example", "");
                Expect.equal(e.actions, List.of("setActiveScanService name=Interactsh"), "only the service is chosen: the engine's registration is left alone");
                Expect.isFalse(done.hasCaution(), "nothing to warn of");
            }
        });

        Harness.test("a server changed while the engine runs is given, and the doubt about it is said", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                OutOfBand.Outcome done = apply(e, false, "http://localhost:8200", "");
                Expect.equal(e.actions.size(), 2, "the new server and the service");
                Expect.isTrue(e.actions.get(0).startsWith("setInteractshOptions server=http://localhost:8200 "), "the new server");
                Expect.equal(done.cautionShortly(), "out-of-band server changed", "on the task's card");
                Expect.isTrue(done.caution().contains("from oast.example to localhost:8200") && done.caution().contains("Restart Open Suite"),
                        "which servers, and what to do: " + done.caution());
                // The next scan finds the engine with the server it was given: nothing more to say.
                e.actions.clear();
                Expect.isFalse(apply(e, false, "http://localhost:8200", "").hasCaution(), "said once, by the scan that made the change");
            }
        });

        Harness.test("with the Collaborator turned off the engine's out-of-band checks are turned off too, and no server is given", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                OutOfBand.Outcome done = apply(e, true, "https://oast.example", "");
                Expect.equal(e.actions, List.of("setActiveScanService name=None"), "no service for the active scan");
                Expect.isTrue(done.log().startsWith("Out-of-band checks are off"), "said in the task's log");
            }
        });

        Harness.test("an engine that refuses is not taken to have agreed, and no server at all is an error", () -> {
            try (Engine e = new Engine("")) {
                e.refuses = true;
                String why = null;
                try { OutOfBand.apply(e.api(), false, "https://oast.example", ""); } catch (Exception x) { why = x.getMessage(); }
                Expect.equal(why, "Missing Parameter", "the engine's own words");
                e.refuses = false;
                why = null;
                try { OutOfBand.apply(e.api(), false, " ", ""); } catch (Exception x) { why = x.getMessage(); }
                Expect.equal(why, "no Collaborator server is set", "nothing is asked of the engine");
                Expect.equal(e.actions, List.of(), "no action reached it");
            }
        });

        Harness.test("the server given is the one the Collaborator would use: the tester's own, or the first public one", () -> {
            opensuite.core.Settings s = new opensuite.core.Settings();
            String before = s.get(opensuite.oast.Collaborator.SERVER_KEY, "");
            try {
                opensuite.oast.Collaborator c = new opensuite.oast.Collaborator(s);
                s.set(opensuite.oast.Collaborator.SERVER_KEY, "");
                Expect.equal(c.serverInUse(), opensuite.oast.Collaborator.DEFAULT_SERVER, "none set: the first public server");
                s.set(opensuite.oast.Collaborator.SERVER_KEY, "http://localhost:8200/");
                Expect.equal(c.serverInUse(), "http://localhost:8200", "the tester's own, tidied as a start tidies it");
            } finally {
                s.set(opensuite.oast.Collaborator.SERVER_KEY, before);
            }
        });
    }
}
