package osertsuite.engine;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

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
        /** The version of OSERT Suite's add-on the engine says it has; why its client cannot register, or empty; why it cannot ask its server, or empty. */
        volatile int gate = ZapApi.OUT_OF_BAND_NEEDS_GATE;
        volatile String cannotRegister = "", cannotPoll = "";

        Engine(String has) {
            this.has = has;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (Exception e) { throw new RuntimeException(e); }
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String query = x.getRequestURI().getRawQuery() == null ? "" : x.getRequestURI().getRawQuery();
                String out;
                if (path.contains("/autoupdate/view/installedAddons")) {
                    out = "{\"installedAddons\":[{\"id\":\"osertsuitegate\",\"version\":\"" + gate + "\"}]}";
                } else if (path.contains("/osertsuitegate/action/outOfBandRegister")) {
                    actions.add("register" + (query.contains("fresh=1") ? " fresh" : ""));
                    out = "{\"failed\":\"" + cannotRegister + "\"}";
                } else if (path.contains("/osertsuitegate/action/outOfBandPoll")) {
                    actions.add("poll");
                    out = "{\"failed\":\"" + cannotPoll + "\"}";
                } else if (path.contains("/oast/view/getInteractshOptions")) {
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

        Harness.test("silences of the server during the audit are told with their times; none, nothing is said", () -> {
            Expect.isTrue(OutOfBand.gaps(java.util.List.of()) == null, "none");
            java.time.ZonedDateTime t = java.time.ZonedDateTime.of(2026, 12, 27, 11, 2, 10, 0, java.time.ZoneId.systemDefault());
            long a = t.toInstant().toEpochMilli();
            String said = OutOfBand.gaps(java.util.List.of(new osertsuite.proxy.EngineRelay.Outage(a, a + 24_000)));
            Expect.isTrue(said.contains("from 11:02:10 until 11:02:34, when it answered again"), "from when to when: " + said);
            Expect.isTrue(said.contains("may be missing"), "and that findings may be missing");
            String two = OutOfBand.gaps(java.util.List.of(new osertsuite.proxy.EngineRelay.Outage(a, a + 1000), new osertsuite.proxy.EngineRelay.Outage(a + 60_000, a + 70_000)));
            Expect.isTrue(two.contains("11:02:10 until 11:02:11 and from 11:03:10 until 11:03:20"), "each silence: " + two);
        });

        Harness.test("an engine with no server is given the Collaborator's, registers, and only then are its active rules told to use it", () -> {
            try (Engine e = new Engine("")) {
                OutOfBand.Outcome done = apply(e, false, "https://oast.example/", "s3cret");
                Expect.equal(e.actions, List.of("setInteractshOptions server=https://oast.example pollInSecs=10 authToken=s3cret", "register",
                        "setActiveScanService name=Interactsh"), "the server without its last slash, the registration, then the service");
                Expect.equal(done.log(), "Out-of-band checks use the Collaborator server oast.example.", "said in the task's log");
                Expect.isTrue(done.inUse(), "in use");
                Expect.isFalse(done.hasCaution(), "nothing to warn of");
            }
        });

        Harness.test("an engine that cannot register is not said to use the server: the checks are turned off and the task says why", () -> {
            try (Engine e = new Engine("")) {
                e.cannotRegister = "dropped: out of scope";
                OutOfBand.Outcome done = apply(e, false, "https://oast.example", "");
                Expect.equal(e.actions.get(e.actions.size() - 1), "setActiveScanService name=None", "no service for the active scan");
                Expect.isFalse(done.inUse(), "not in use");
                Expect.isFalse(done.log().contains("checks use"), "the log does not say they are: " + done.log());
                Expect.isTrue(done.log().contains("not in use") && done.log().contains("oast.example") && done.log().contains("dropped: out of scope"), "it says why: " + done.log());
                Expect.equal(done.cautionShortly(), "no out-of-band checks", "on the task's card");
                // The next scan asks again: a server that now takes the registration is used.
                e.actions.clear();
                e.cannotRegister = "";
                Expect.isTrue(apply(e, false, "https://oast.example", "").inUse(), "in use once it registers");
                Expect.equal(e.actions, List.of("register", "setActiveScanService name=Interactsh"), "asked to register again, the server not given twice");
            }
        });

        Harness.test("an older add-on cannot say whether the engine is registered: the checks are not in use, and it is said", () -> {
            try (Engine e = new Engine("")) {
                e.gate = ZapApi.OUT_OF_BAND_NEEDS_GATE - 1;
                OutOfBand.Outcome done = apply(e, false, "https://oast.example", "");
                Expect.equal(e.actions, List.of("setActiveScanService name=None"), "nothing else is asked of it");
                Expect.isTrue(!done.inUse() && done.log().contains("older than version " + ZapApi.OUT_OF_BAND_NEEDS_GATE), done.log());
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
                Expect.equal(e.actions, List.of("register", "setActiveScanService name=Interactsh"), "the registration is seen to, and the service chosen");
                Expect.isFalse(done.hasCaution(), "nothing to warn of");
            }
        });

        Harness.test("a server changed while the engine runs is given, and the engine's client starts afresh with it", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                OutOfBand.Outcome done = apply(e, false, "http://localhost:8200", "");
                Expect.equal(e.actions.size(), 3, "the new server, the registration and the service");
                Expect.isTrue(e.actions.get(0).startsWith("setInteractshOptions server=http://localhost:8200 "), "the new server");
                Expect.equal(e.actions.get(1), "register fresh", "what the client kept for the earlier server is dropped");
                Expect.isTrue(done.inUse() && !done.hasCaution(), "in use, nothing to warn of");
                Expect.equal(done.log(), "Out-of-band checks use the Collaborator server localhost:8200.", "the new server is the one said");
            }
        });

        Harness.test("with the Collaborator turned off the engine's out-of-band checks are turned off too, and no server is given", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                OutOfBand.Outcome done = apply(e, true, "https://oast.example", "");
                Expect.equal(e.actions, List.of("setActiveScanService name=None"), "no service for the active scan");
                Expect.isTrue(done.log().startsWith("Out-of-band checks are off"), "said in the task's log");
                Expect.isFalse(done.inUse(), "not in use");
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

        Harness.test("when an audit ends the server is asked what called, and again after the wait; an answer means nothing to warn of", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                long[] answers = {7};
                long t0 = System.nanoTime();
                String missed;
                try { missed = OutOfBand.settle(e.api(), () -> e.actions.isEmpty() ? answers[0] : answers[0] + e.actions.size(), () -> "", () -> false, 300); }
                catch (Exception x) { throw new RuntimeException(x); }
                Expect.equal(e.actions, List.of("poll", "poll"), "asked twice");
                Expect.isTrue((System.nanoTime() - t0) / 1_000_000 >= 300, "with the wait between");
                Expect.isNull(missed, "the server answered");
            }
        });

        Harness.test("a server that did not answer when the audit ended is said: the findings may be missing", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                String missed;
                try { missed = OutOfBand.settle(e.api(), () -> 7, () -> "dropped: out of scope", () -> false, 0); } catch (Exception x) { throw new RuntimeException(x); }
                Expect.isTrue(missed != null && missed.contains("dropped: out of scope") && missed.contains("may be missing"), String.valueOf(missed));
                try { missed = OutOfBand.settle(e.api(), () -> 7, () -> "", () -> false, 0); } catch (Exception x) { throw new RuntimeException(x); }
                Expect.isTrue(missed != null && missed.contains("the server did not answer"), "with no reason known, that much: " + missed);
                e.actions.clear();
                e.cannotPoll = "not registered with the server";
                try { missed = OutOfBand.settle(e.api(), () -> 7, () -> "", () -> false, 5_000); } catch (Exception x) { throw new RuntimeException(x); }
                Expect.isTrue(missed != null && missed.contains("not registered with the server"), "the engine's own reason: " + missed);
                Expect.equal(e.actions, List.of("poll"), "and no wait for a second try");
            }
        });

        Harness.test("a scan that was stopped does not wait", () -> {
            try (Engine e = new Engine("https://oast.example")) {
                long t0 = System.nanoTime();
                try { OutOfBand.settle(e.api(), () -> 7, () -> "", () -> true, 60_000); } catch (Exception x) { throw new RuntimeException(x); }
                Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 5_000, "no minute's wait");
                Expect.equal(e.actions, List.of("poll"), "asked once");
            }
        });

        Harness.test("what the engine sends its out-of-band server is known from what it sends anywhere else", () -> {
            osertsuite.core.HttpService oob = osertsuite.core.HttpService.parse("https://oast.example"), other = osertsuite.core.HttpService.parse("https://shop.example");
            try {
                osertsuite.proxy.EngineRelayOutOfBand.server(oob);
                Expect.isTrue(osertsuite.proxy.EngineRelayOutOfBand.is(oob, "GET /poll?id=a&secret=b HTTP/1.1"), "its poll");
                Expect.isTrue(osertsuite.proxy.EngineRelayOutOfBand.is(oob, "POST /register HTTP/1.1"), "its registration");
                Expect.isTrue(osertsuite.proxy.EngineRelayOutOfBand.is(osertsuite.core.HttpService.parse("https://OAST.example:443"), "POST /deregister HTTP/1.1"), "whatever the case of the name");
                Expect.isFalse(osertsuite.proxy.EngineRelayOutOfBand.is(oob, "GET /admin HTTP/1.1"), "another address on that server is judged as ever");
                Expect.isFalse(osertsuite.proxy.EngineRelayOutOfBand.is(other, "GET /poll HTTP/1.1"), "another server");
                Expect.isFalse(osertsuite.proxy.EngineRelayOutOfBand.is(osertsuite.core.HttpService.parse("http://oast.example"), "GET /poll HTTP/1.1"), "the same name without TLS");
                osertsuite.proxy.EngineRelayOutOfBand.server(null);
                Expect.isFalse(osertsuite.proxy.EngineRelayOutOfBand.is(oob, "GET /poll HTTP/1.1"), "with none set, nothing is");
            } finally {
                osertsuite.proxy.EngineRelayOutOfBand.server(null);
            }
        });

        Harness.test("the server given is the one the Collaborator would use: the tester's own, or the first public one", () -> {
            osertsuite.core.Settings s = new osertsuite.core.Settings();
            String before = s.get(osertsuite.oast.Collaborator.SERVER_KEY, "");
            try {
                osertsuite.oast.Collaborator c = new osertsuite.oast.Collaborator(s);
                s.set(osertsuite.oast.Collaborator.SERVER_KEY, "");
                Expect.equal(c.serverInUse(), osertsuite.oast.Collaborator.DEFAULT_SERVER, "none set: the first public server");
                s.set(osertsuite.oast.Collaborator.SERVER_KEY, "http://localhost:8200/");
                Expect.equal(c.serverInUse(), "http://localhost:8200", "the tester's own, tidied as a start tidies it");
            } finally {
                s.set(osertsuite.oast.Collaborator.SERVER_KEY, before);
            }
        });
    }
}
