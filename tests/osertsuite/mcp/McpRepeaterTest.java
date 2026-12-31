package osertsuite.mcp;

import osertsuite.core.Json;
import osertsuite.core.JsonValue;
import osertsuite.core.SuiteContext;
import osertsuite.repeater.RepeaterTool;
import osertsuite.testkit.Expect;
import osertsuite.testkit.FakeOrigin;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * An agent working Repeater's tabs: opened, read, sent, changed, cancelled and closed; every send and change asked about first with the
 * request it is about, and nothing done to a tab that is no longer as the person was shown it.
 */
public final class McpRepeaterTest {

    /** A server with one agent, and what was asked about its calls. */
    private static final class Bench implements AutoCloseable {
        final SuiteContext ctx;
        final Agents agents;
        final Agents.Agent agent;
        final String token;
        final McpServer server;
        final HttpClient client = HttpClient.newHttpClient();
        final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile boolean yes = true;
        /** Done while a question is open, once. */
        volatile Runnable meanwhile;

        Bench() throws Exception {
            McpAgentsTest.clearAgents();
            ctx = new SuiteContext();
            agents = new Agents(ctx.settings());
            token = agents.add("Worker");
            agent = agents.all().get(0);
            server = new McpServer(ctx, 0, agents);
            server.setToolCallAuthorizer((who, tool, detail) -> {
                asked.add(tool + "|" + detail);
                Runnable now = meanwhile;
                meanwhile = null;
                if (now != null) now.run();
                return yes;
            });
            edt(() -> { RepeaterTool tool = new RepeaterTool(); tool.init(ctx); tool.tabs(); });
        }

        /** The last question asked. */
        String question() { return asked.get(asked.size() - 1); }

        HttpResponse<String> post(String body) {
            try {
                return client.send(HttpRequest.newBuilder(URI.create(server.endpoint())).timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream").header("Authorization", "Bearer " + token)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            } catch (java.io.IOException | InterruptedException e) { throw new RuntimeException(e); }
        }

        JsonValue raw(String tool, String args) {
            HttpResponse<String> r = post("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}");
            Expect.equal(r.statusCode(), 200, "answered: " + r.body());
            return JsonValue.parse(r.body()).get("result");
        }

        JsonValue ok(String tool, String args) {
            JsonValue r = raw(tool, args);
            Expect.isTrue(r.get("isError") == null, tool + " works: " + r.raw());
            return r.get("structuredContent");
        }

        /** Why a call was not made. */
        String refused(String tool, String args) {
            JsonValue r = raw(tool, args);
            Expect.isTrue(r.get("isError") != null, tool + " is refused: " + r.raw());
            return r.get("content").at(0).get("text").asString();
        }

        @Override public void close() {
            server.close();
            client.close();
            ctx.mcp().close();
            McpAgentsTest.clearAgents();
        }
    }

    private interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        Harness.test(name, () -> {
            try { body.run(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    private static String draft(int port, String path, String more) {
        return "{\"content\":" + Json.quote("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n") + ",\"targetHostname\":\"127.0.0.1\",\"targetPort\":" + port
                + ",\"usesHttps\":false" + more + "}";
    }

    private static String request(String path) { return Json.quote("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"); }

    public void run() {
        Harness.suite("mcp repeater");

        test("a request is opened in Repeater, sent there and answered in one call, and the tab is sent again with another", () -> {
            try (Bench b = new Bench(); FakeOrigin origin = new FakeOrigin()) {
                JsonValue r = b.ok("create_repeater_tab", draft(origin.port(), "/echo/one", ",\"tabName\":\"One\",\"send\":true"));
                Expect.equal(r.get("status").asInt(), 200, "the response's status");
                Expect.isTrue(r.get("response").get("body").get("text").asString().contains("GET /echo/one"), "and its body");
                Expect.equal(origin.seen.toString(), "[GET /echo/one]", "sent once");
                int id = r.get("tabId").asInt();
                JsonValue tab = b.ok("repeater_list_tabs", "{}").get("tabs").at(0);
                Expect.isTrue(tab.get("tabId").asInt() == id && "One".equals(tab.get("title").asString()) && tab.get("sends").asInt() == 1, tab.raw());
                Expect.equal(b.ctx.store().all().get(0).number(), r.get("historyId").asInt(), "it is in the history, as Repeater's own");

                r = b.ok("repeater_send", "{\"tabId\":" + id + ",\"content\":" + request("/echo/two") + "}");
                Expect.isTrue(r.get("response").get("body").get("text").asString().contains("GET /echo/two"), "the same tab, with a new request");
                Expect.isTrue(b.ok("repeater_get_tab", "{\"tabId\":" + id + "}").get("request").get("headers").asString().startsWith("GET /echo/two"), "which the tab now shows");
                b.ok("create_repeater", "{\"id\":" + r.get("historyId").asInt() + ",\"send\":true}");
                Expect.equal(origin.seen.toString(), "[GET /echo/one, GET /echo/two, GET /echo/two]", "a history entry is sent again");
                Expect.equal(b.asked.size(), 3, "each send was asked about, and reading was not: " + b.asked);
            }
        });

        test("every send and every change is asked about with its request, and a no does nothing", () -> {
            try (Bench b = new Bench(); FakeOrigin origin = new FakeOrigin()) {
                b.yes = false;
                b.refused("create_repeater_tab", draft(origin.port(), "/echo/secret", ",\"send\":true"));
                Expect.isTrue(b.question().contains("GET /echo/secret") && b.question().contains(":" + origin.port()), "opening to send: " + b.question());
                b.yes = true;
                int id = b.ok("create_repeater_tab", draft(origin.port(), "/echo/open", ",\"tabName\":\"Mine\"")).get("tabId").asInt();
                Expect.isTrue(b.question().endsWith("|"), "opening without sending shows no request to send");
                b.yes = false;
                b.refused("repeater_send", "{\"tabId\":" + id + "}");
                Expect.isTrue(b.question().contains("GET /echo/open") && b.question().contains("\"Mine\", is sent"), "what the tab holds: " + b.question());
                b.refused("repeater_send", "{\"tabId\":" + id + ",\"content\":" + request("/echo/other") + "}");
                Expect.isTrue(b.question().contains("GET /echo/other") && !b.question().contains("/echo/open"), "or the request given for it: " + b.question());
                b.refused("repeater_edit_tab", "{\"tabId\":" + id + ",\"content\":" + request("/echo/edit") + ",\"targetHostname\":\"other.test\",\"mode\":\"HTTP_2\",\"tabName\":\"A\\nB\"}");
                Expect.isTrue(b.question().contains("GET /echo/edit") && b.question().contains("http://other.test:" + origin.port()) && b.question().contains("not sent"), "a change: " + b.question());
                Expect.isTrue(b.question().contains("Protocol: HTTP/2") && b.question().contains("Name: \"A\\nB\""), "its protocol, and its name on one line: " + b.question());
                b.refused("repeater_edit_tab", "{\"tabId\":" + id + ",\"tabName\":\"New\"}");
                Expect.isTrue(b.question().contains("GET /echo/open"), "a change of name alone shows the request the tab keeps");
                b.refused("repeater_close_tab", "{\"tabId\":" + id + "}");
                Expect.isTrue(b.question().contains("\"Mine\""), "which tab is closed: " + b.question());
                JsonValue tab = b.ok("repeater_list_tabs", "{}").get("tabs").at(0);
                Expect.isTrue("Mine".equals(tab.get("title").asString()) && tab.get("requestLine").asString().contains("/echo/open") && tab.get("sends").asInt() == 0, "the tab is as it was: " + tab.raw());
                Expect.equal(origin.seen.size(), 0, "nothing was sent");
            }
        });

        test("a tab changed while the question about it is open is not sent or changed on that yes", () -> {
            try (Bench b = new Bench(); FakeOrigin origin = new FakeOrigin()) {
                int id = b.ok("create_repeater_tab", draft(origin.port(), "/echo/shown", "")).get("tabId").asInt();
                b.meanwhile = () -> b.ok("repeater_edit_tab", "{\"tabId\":" + id + ",\"content\":" + request("/echo/swapped") + "}");
                Expect.isTrue(b.refused("repeater_send", "{\"tabId\":" + id + "}").contains("was changed"), "another request in it");
                b.meanwhile = () -> b.ok("repeater_edit_tab", "{\"tabId\":" + id + ",\"targetHostname\":\"localhost\"}");
                Expect.isTrue(b.refused("repeater_send", "{\"tabId\":" + id + ",\"content\":" + request("/echo/mine") + "}").contains("was changed"), "another target");
                b.meanwhile = () -> b.ok("repeater_edit_tab", "{\"tabId\":" + id + ",\"content\":" + request("/echo/again") + "}");
                Expect.isTrue(b.refused("repeater_edit_tab", "{\"tabId\":" + id + ",\"targetPort\":1}").contains("was changed"), "a change on top of another");
                Expect.equal(origin.seen.size(), 0, "nothing was sent");
                b.ok("repeater_send", "{\"tabId\":" + id + "}");
                Expect.equal(origin.seen.toString(), "[GET /echo/again]", "asked again, what is shown is sent");
            }
        });

        test("a call that cannot be made is refused without a question, and a tool switched off sends by no other way", () -> {
            try (Bench b = new Bench(); FakeOrigin origin = new FakeOrigin()) {
                Expect.isTrue(b.refused("repeater_send", "{\"tabId\":99}").contains("No Repeater tab"), "no such tab");
                Expect.isTrue(b.refused("create_repeater", "{\"id\":99,\"send\":true}").contains("No HTTP request"), "no such history entry");
                Expect.isTrue(b.refused("repeater_send", "{\"content\":\"GET / HTTP/1.1\"}").contains("Invalid"), "no tab named");
                int first = b.ok("repeater_list_tabs", "{}").get("tabs").at(0).get("tabId").asInt();
                Expect.isTrue(b.refused("repeater_edit_tab", "{\"tabId\":" + first + ",\"targetPort\":70000}").contains("Invalid"), "no such port");
                b.agents.setTool(b.agent, "repeater_send", false);
                Expect.isTrue(b.refused("repeater_send", "{\"tabId\":" + first + "}").contains("switched off"), "switched off");
                Expect.isTrue(b.refused("create_repeater_tab", draft(origin.port(), "/echo/x", ",\"send\":true")).contains("switched off"), "nor sent by opening a tab");
                Expect.equal(b.asked.size(), 0, "nobody was asked: " + b.asked);
                b.ok("create_repeater_tab", draft(origin.port(), "/echo/x", ""));
                Expect.equal(origin.seen.size(), 0, "a tab is still opened, and not sent");
            }
        });

        test("a tab is changed, a failed send says why and can be repeated, a slow one is left waiting and cancelled, and a tab is closed", () -> {
            try (Bench b = new Bench(); FakeOrigin origin = new FakeOrigin()) {
                int free;
                try (var s = new java.net.ServerSocket(0)) { free = s.getLocalPort(); }
                int id = b.ok("create_repeater_tab", draft(free, "/echo/x", "")).get("tabId").asInt();
                Expect.isTrue(b.refused("repeater_send", "{\"tabId\":" + id + "}").contains("no response"), "nothing listens there");
                JsonValue row = b.ok("repeater_edit_tab", "{\"tabId\":" + id + ",\"targetPort\":" + origin.port() + ",\"tabName\":\"Say \\\"hi\\\"\"}");
                Expect.isTrue(row.get("target").asString().endsWith(":" + origin.port()) && "Say \"hi\"".equals(row.get("title").asString()), row.raw());
                Expect.equal(b.ok("repeater_send", "{\"tabId\":" + id + "}").get("status").asInt(), 200, "now it is answered");
                origin.delayMs = 4000;
                Expect.equal(b.ok("repeater_send", "{\"tabId\":" + id + ",\"timeoutSeconds\":1}").get("status").asString(), "sending", "not answered in time");
                Expect.isTrue(b.refused("repeater_send", "{\"tabId\":" + id + "}").contains("still sending"), "one send at a time");
                b.ok("repeater_cancel", "{\"tabId\":" + id + "}");
                Expect.isTrue(b.refused("repeater_cancel", "{\"tabId\":" + id + "}").contains("Nothing"), "nothing left to cancel");
                Expect.isTrue(b.refused("repeater_close_tab", "{\"tabId\":" + id + "}").contains("last tab"), "the last tab stays");
                int second = b.ok("create_repeater_tab", draft(origin.port(), "/echo/y", "")).get("tabId").asInt();
                b.ok("repeater_close_tab", "{\"tabId\":" + id + "}");
                JsonValue left = b.ok("repeater_list_tabs", "{}").get("tabs");
                Expect.isTrue(left.asArray().size() == 1 && left.at(0).get("tabId").asInt() == second, "the other keeps its number: " + left.raw());
                Expect.isTrue(b.refused("repeater_get_tab", "{\"tabId\":" + id + "}").contains("No Repeater tab"), "the closed one is gone");
            }
        });

        test("an agent's Repeater send is not given the stored platform logins, and the question says what Repeater adds", () -> {
            List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
            try (Bench b = new Bench(); java.net.ServerSocket server = new java.net.ServerSocket(0, 20, java.net.InetAddress.getLoopbackAddress())) {
                Thread t = new Thread(() -> {
                    while (!server.isClosed()) {
                        try (java.net.Socket c = server.accept()) {
                            byte[] buf = new byte[8192];
                            int n = c.getInputStream().read(buf);
                            String req = new String(buf, 0, Math.max(0, n), java.nio.charset.StandardCharsets.ISO_8859_1);
                            boolean creds = req.contains("Authorization:");
                            seen.add(creds ? "with" : "without");
                            String body = creds ? "welcome" : "";
                            c.getOutputStream().write(((creds ? "HTTP/1.1 200 OK\r\n" : "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"\r\n")
                                    + "Connection: close\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                            c.getOutputStream().flush();
                        } catch (Exception ignored) { }
                    }
                });
                t.setDaemon(true);
                t.start();
                try {
                    b.ctx.settings().set(osertsuite.core.PlatformAuth.ON, "true");
                    b.ctx.settings().set(osertsuite.core.PlatformAuth.ROWS, "true\t127.0.0.1\tBasic\tbob\ts3cret\t\t\n");
                    osertsuite.core.PlatformAuth.bind(b.ctx.settings());
                    int port = server.getLocalPort();
                    JsonValue r = b.ok("create_repeater_tab", draft(port, "/private", ",\"send\":true"));
                    Expect.equal(r.get("status").asInt(), 401, "opened and sent: the 401 comes back");
                    String q = b.question();
                    Expect.isTrue(q.contains("not used for an agent's send") && q.contains("No session handling rule covers it"), "the question says so: " + q);
                    Expect.isTrue(McpService.question("Worker", "create_repeater_tab", q.substring(q.indexOf('|') + 1)).contains("which sends a request to a server"),
                            "opening to send is asked as a send");
                    int id = r.get("tabId").asInt();
                    Expect.equal(b.ok("repeater_send", "{\"tabId\":" + id + "}").get("status").asInt(), 401, "sent again from the tab: the 401");
                    Expect.equal(b.ok("create_repeater", "{\"id\":" + r.get("historyId").asInt() + ",\"send\":true}").get("status").asInt(), 401, "a history entry sent: the 401");

                    osertsuite.session.SessionRule rule = new osertsuite.session.SessionRule();
                    rule.name = "Shop login";
                    b.ctx.sessions().rules().add(rule);
                    b.ok("repeater_send", "{\"tabId\":" + id + "}");
                    Expect.isTrue(b.question().contains("\"Shop login\""), "a session handling rule that covers it is named: " + b.question());
                    Expect.equal(seen.toString(), "[without, without, without, without]", "no credentials ever reached the server");
                } finally {
                    b.ctx.settings().remove(osertsuite.core.PlatformAuth.ROWS);
                    osertsuite.core.PlatformAuth.bind(null);
                }
            }
        });

        test("a request with a large body fits, and one over the limit does not", () -> {
            try (Bench b = new Bench(); FakeOrigin origin = new FakeOrigin()) {
                String body = "a".repeat(200_000);
                JsonValue r = b.ok("create_repeater_tab", "{\"content\":" + Json.quote("POST /echo/large HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + body.length() + "\r\n\r\n" + body)
                        + ",\"targetHostname\":\"127.0.0.1\",\"targetPort\":" + origin.port() + ",\"usesHttps\":false,\"send\":true}");
                Expect.equal(r.get("status").asInt(), 200, "sent whole");
                Expect.isTrue(b.question().contains("more characters not shown"), "the question counts what it leaves out");
                Expect.equal(b.post("a".repeat(4 * 1024 * 1024 + 1)).statusCode(), 413, "more than 4 MB");
            }
        });
    }
}
