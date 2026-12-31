package osertsuite.mcp;

import osertsuite.core.SuiteContext;
import osertsuite.core.JsonValue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Agents of the MCP server: a token for each, refused once it is changed or the agent deleted; a pause for one and for all; the tools
 * each may use; the record of its calls; asking before a change; the service that runs the server; and the Agents tab.
 */
public final class McpAgentsTest {

    /**
     * In tests every context shares one store of settings, so agents saved by one test would come back in the next. This takes
     * them out, before a context is made, so its agents start empty.
     */
    static void clearAgents() {
        SuiteContext any = new SuiteContext();
        try {
            for (String k : new String[] { Agents.KEY, Agents.ALL_PAUSED, McpService.RUN, McpService.PORT }) any.settings().remove(k);
        } finally {
            // This context's MCP service read the agents before they were removed, and removing the run and port
            // settings makes it start its server on 9877. Left open, that server kept a failed run from ever ending.
            any.mcp().close();
        }
    }

    private static SuiteContext fresh() {
        clearAgents();
        return new SuiteContext();
    }

    private static HttpResponse<String> post(HttpClient c, McpServer s, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(s.endpoint())).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream");
        if (token != null) b.header("Authorization", "Bearer " + token);
        return c.send(b.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonValue call(HttpClient c, McpServer s, String token, String tool, String args) throws Exception {
        HttpResponse<String> r = post(c, s, token, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}");
        Expect.equal(r.statusCode(), 200, "answered: " + r.body());
        return JsonValue.parse(r.body()).get("result");
    }

    private static List<String> listed(HttpClient c, McpServer s, String token) throws Exception {
        JsonValue tools = JsonValue.parse(post(c, s, token, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").body()).get("result").get("tools");
        List<String> out = new ArrayList<>();
        for (JsonValue t : tools.asArray()) out.add(t.get("name").asString());
        return out;
    }

    private static String lastOutcome(Agents.Agent a) {
        List<Agents.Call> calls = a.calls();
        return calls.isEmpty() ? "" : calls.get(calls.size() - 1).tool() + " " + calls.get(calls.size() - 1).outcome();
    }

    private static void edt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    private static <T extends Component> List<T> all(Container c, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof Container cc) out.addAll(all(cc, type));
        }
        return out;
    }

    private static boolean paints(JComponent c, int w, int h) {
        c.setSize(w, h);
        layout(c);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.paint(g);
        g.dispose();
        int first = img.getRGB(0, 0);
        for (int y = 0; y < h; y += 3) for (int x = 0; x < w; x += 3) if (img.getRGB(x, y) != first) return true;
        return false;
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container cc) layout(cc);
    }

    public void run() {
        Harness.suite("mcp agents");

        Harness.test("each agent has its own token; a new token or a deleted agent shuts the old one out", () -> {
            SuiteContext ctx = fresh();
            Agents agents = new Agents(ctx.settings());
            String one = agents.add("One"), two = agents.add("Two");
            try (McpServer s = new McpServer(ctx, 0, agents); HttpClient c = HttpClient.newHttpClient()) {
                String ping = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
                Expect.equal(post(c, s, null, ping).statusCode(), 401, "no token");
                // Nearly right: the first character is changed. It is changed to something else than it is, whatever the token
                // (a random one starts with an "x" now and then, and "x" + the rest would then be the token itself).
                String nearly = (one.charAt(0) == 'x' ? 'y' : 'x') + one.substring(1);
                Expect.isFalse(nearly.equals(one), "the token the test sends is not the right one");
                Expect.equal(post(c, s, nearly, ping).statusCode(), 401, "a token that is nearly right");
                Expect.equal(post(c, s, one, ping).statusCode(), 200, "the first agent's token");
                Expect.equal(post(c, s, two, ping).statusCode(), 200, "the second agent's token");
                Agents.Agent first = agents.all().get(0);
                String renewed = agents.renewToken(first);
                Expect.equal(post(c, s, one, ping).statusCode(), 401, "the old token after a new one is made");
                Expect.equal(post(c, s, renewed, ping).statusCode(), 200, "the new token");
                agents.remove(agents.all().get(1));
                Expect.equal(post(c, s, two, ping).statusCode(), 401, "a deleted agent's token");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a paused agent is refused, as is every agent while all are paused, and each refusal is on its record", () -> {
            SuiteContext ctx = fresh();
            Agents agents = new Agents(ctx.settings());
            String token = agents.add("Paused one");
            Agents.Agent a = agents.all().get(0);
            try (McpServer s = new McpServer(ctx, 0, agents); HttpClient c = HttpClient.newHttpClient()) {
                Expect.isFalse(call(c, s, token, "url_encode", "{\"text\":\"a b\"}").get("isError") != null, "running: the call is made");
                Expect.equal(lastOutcome(a), "url_encode Done", "and recorded");
                agents.setPaused(a, true);
                JsonValue refused = call(c, s, token, "url_encode", "{\"text\":\"a b\"}");
                Expect.isTrue(refused.get("isError").asBoolean() && refused.raw().contains("paused"), "paused: refused, and says why");
                Expect.equal(lastOutcome(a), "url_encode Refused: paused", "recorded as refused");
                Expect.isFalse(listed(c, s, token).isEmpty(), "a paused agent can still see its tools");
                agents.setPaused(a, false);
                agents.setAllPaused(true);
                Expect.isTrue(call(c, s, token, "url_encode", "{\"text\":\"a\"}").get("isError").asBoolean(), "all paused: refused");
                agents.setAllPaused(false);
                Expect.isTrue(call(c, s, token, "url_encode", "{\"text\":\"a\"}").get("isError") == null, "all resumed: made");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an agent sees and calls only the tools it may use", () -> {
            SuiteContext ctx = fresh();
            Agents agents = new Agents(ctx.settings());
            String token = agents.add("Narrow");
            Agents.Agent a = agents.all().get(0);
            Expect.equal(McpServer.toolNames().size(), listedCount(ctx, agents, token), "a new agent may use every tool");
            agents.setTool(a, "get_http_traffics", false);
            try (McpServer s = new McpServer(ctx, 0, agents); HttpClient c = HttpClient.newHttpClient()) {
                Expect.isFalse(listed(c, s, token).contains("get_http_traffics"), "not listed");
                JsonValue r = call(c, s, token, "get_http_traffics", "{}");
                Expect.isTrue(r.get("isError").asBoolean() && r.raw().contains("switched off"), "refused, and says why");
                Expect.equal(lastOutcome(a), "get_http_traffics Refused: tool switched off", "recorded");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a change is asked about first, with the agent's name, and is refused when no one says yes", () -> {
            SuiteContext ctx = fresh();
            Agents agents = new Agents(ctx.settings());
            String token = agents.add("Asker");
            Agents.Agent a = agents.all().get(0);
            List<String> asked = new ArrayList<>();
            try (McpServer s = new McpServer(ctx, 0, agents); HttpClient c = HttpClient.newHttpClient()) {
                JsonValue r = call(c, s, token, "set_project_options", "{\"advancedScopeEditor\":true}");
                Expect.isTrue(r.get("isError").asBoolean(), "with no one to ask: refused");
                Expect.isFalse(ctx.settings().getBool(osertsuite.core.ProjectOptions.SCOPE_ADVANCED, false), "and nothing changed");
                Expect.equal(lastOutcome(a), "set_project_options Denied", "recorded as denied");
                s.setToolCallAuthorizer((who, tool) -> { asked.add(who + " " + tool); return true; });
                Expect.isTrue(call(c, s, token, "set_project_options", "{\"advancedScopeEditor\":true}").get("isError") == null, "allowed: made");
                Expect.isTrue(ctx.settings().getBool(osertsuite.core.ProjectOptions.SCOPE_ADVANCED, false), "the change is there");
                Expect.equal(asked.toString(), "[Asker set_project_options]", "asked with the agent's name and the tool");
                call(c, s, token, "url_encode", "{\"text\":\"a\"}");
                Expect.equal(asked.size(), 1, "a call that only reads is not asked about");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("agents are kept with only their token's hash, and come back as they were", () -> {
            SuiteContext ctx = fresh();
            Agents agents = new Agents(ctx.settings());
            String token = agents.add("Kept");
            Agents.Agent a = agents.all().get(0);
            agents.setPaused(a, true);
            agents.setTool(a, "url_decode", false);
            String saved = ctx.settings().get(Agents.KEY, "");
            Expect.isFalse(saved.contains(token), "the token itself is not kept");
            Agents again = new Agents(ctx.settings());
            Agents.Agent b = again.all().get(0);
            Expect.equal(b.name(), "Kept", "its name");
            Expect.isTrue(b.paused(), "its switch");
            Expect.isFalse(b.mayUse("url_decode"), "its tools");
            Expect.isTrue(again.byToken(token) == b, "its token still works");
            Expect.isTrue(again.byToken(token + "x") == null, "and only that token");
        });

        Harness.test("no settings or project file can carry the agents, the switch or the port", () -> {
            for (String key : new String[] { Agents.KEY, Agents.ALL_PAUSED, McpService.RUN, McpService.PORT })
                Expect.isFalse(osertsuite.ui.StateIO.fromAFile(key), key);
        });

        Harness.test("the server runs only while it is switched on and there is an agent, on the chosen port", () -> {
            SuiteContext ctx = fresh();
            McpService service = ctx.mcp();
            try {
                ctx.settings().setInt(McpService.PORT, 0);
                service.sync();
                Expect.isFalse(service.running(), "no agent: nothing listens");
                Expect.equal(service.status(), "Stopped", "and the status says so");
                String token = service.agents().add("First");
                Expect.isTrue(service.running(), "the first agent starts it");
                ctx.settings().setBool(McpService.RUN, false);
                Expect.isFalse(service.running(), "switched off: stopped");
                ctx.settings().setBool(McpService.RUN, true);
                Expect.isTrue(service.running(), "switched on again: running");
                Expect.isTrue(service.endpoint().startsWith("http://127.0.0.1:") && service.endpoint().endsWith("/mcp"), service.endpoint());
                service.agents().remove(service.agents().all().get(0));
                Expect.isFalse(service.running(), "the last agent deleted: stopped");
                Expect.isTrue(token.length() == 43, "a token of 32 random bytes");
            } finally {
                service.close();
            }
        });

        Harness.test("the Agents tab: an empty state, then cards that pause, a switch for all, and each agent's tools", () -> {
            SuiteContext ctx = fresh();
            ctx.settings().setBool(McpService.RUN, false);
            McpService service = ctx.mcp();
            AgentsTool.AgentsPanel[] p = new AgentsTool.AgentsPanel[1];
            edt(() -> {
                p[0] = new AgentsTool.AgentsPanel(service);
                Expect.isTrue(paints(p[0], 900, 500), "the empty state paints");
                Expect.isTrue(all(p[0], JButton.class).stream().anyMatch(b -> AgentsTool.AgentsPanel.CONNECT.equals(b.getText())), "it offers Connect MCP agent");
                service.agents().add("Claude Code");
                service.agents().add("Codex");
                p[0].refresh();
                Expect.isTrue(paints(p[0], 900, 500), "the cards paint");
                List<AgentsTool.AgentsPanel.Card> cards = all(p[0], AgentsTool.AgentsPanel.Card.class);
                Expect.equal(cards.size(), 2, "a card for each agent");
                cards.get(1).on.doClick();
            });
            edt(() -> {
                Agents.Agent codex = service.agents().all().get(1);
                Expect.isTrue(codex.paused(), "its switch pauses an agent");
                p[0].all.doClick();
            });
            edt(() -> {
                Expect.isTrue(service.agents().allPaused(), "All agents pauses them all");
                p[0].choose(service.agents().all().get(0));
                Expect.equal(p[0].title.getText(), "Claude Code", "the chosen agent's name heads its side");
                JCheckBox first = all(p[0].toolList, JCheckBox.class).get(0);
                first.doClick();
                Expect.isFalse(service.agents().all().get(0).mayUse(McpServer.toolNames().get(0)), "a tool switched off for it");
                JPanel howTo = AgentsTool.AgentsPanel.connectionPanel("http://127.0.0.1:9877/mcp", "abc");
                Expect.isTrue(paints(howTo, 600, 360), "the connection details paint");
                Expect.isTrue(AgentsTool.AgentsPanel.configuration("http://127.0.0.1:9877/mcp", "abc").contains("\"Authorization\": \"Bearer abc\""), "with the token in the configuration");
            });
            service.close();
        });
        clearAgents();
    }

    private static int listedCount(SuiteContext ctx, Agents agents, String token) {
        try (McpServer s = new McpServer(ctx, 0, agents); HttpClient c = HttpClient.newHttpClient()) {
            return listed(c, s, token).size();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
