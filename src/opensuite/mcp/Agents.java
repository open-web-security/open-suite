package opensuite.mcp;

import opensuite.core.Json;
import opensuite.core.Settings;
import opensuite.core.JsonValue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The agents that may use Open Suite through its MCP server: one for each client, such as Claude Code or Codex, each with its own
 * token, a switch that pauses it, the tools it may call, and a record of the calls it made. A token is shown once, when it is made,
 * and only its hash is kept. The agents are a user setting; a settings or project file can never carry them (see StateIO).
 */
public final class Agents {
    /** The user setting the agents are kept in, as JSON. */
    public static final String KEY = "mcp.agents";
    /** The user setting that pauses every agent at once. */
    public static final String ALL_PAUSED = "mcp.allPaused";
    /** The most calls kept in an agent's record; older ones are let go. */
    static final int MOST_CALLS = 500;

    /** One call an agent made: when, which tool, and what became of it. */
    public record Call(long time, String tool, String outcome) {}

    /** One agent. Its name, switch and tools are changed through {@link Agents}, so that they are kept. */
    public static final class Agent {
        final int id;
        volatile String name;
        volatile String tokenHash;
        volatile boolean paused;
        final Set<String> tools;
        final String created;
        private final Deque<Call> calls = new ArrayDeque<>();

        Agent(int id, String name, String tokenHash, boolean paused, Set<String> tools, String created) {
            this.id = id; this.name = name; this.tokenHash = tokenHash; this.paused = paused;
            this.tools = java.util.Collections.synchronizedSet(new LinkedHashSet<>(tools)); this.created = created;
        }

        public int id() { return id; }
        public String name() { return name; }
        public boolean paused() { return paused; }
        public String created() { return created; }
        /** Whether this agent may call the tool. */
        public boolean mayUse(String tool) { return tools.contains(tool); }
        /** The calls on record, newest last. */
        public List<Call> calls() { synchronized (calls) { return List.copyOf(calls); } }
    }

    private final Settings settings;
    private final List<Agent> agents = new CopyOnWriteArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> callListeners = new CopyOnWriteArrayList<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    public Agents(Settings settings) {
        this.settings = settings;
        load();
    }

    /** Told when an agent is added, removed or changed, or every agent is paused or resumed. */
    public void addListener(Runnable r) { listeners.add(r); }
    /** Told when an agent makes a call. */
    public void addCallListener(Runnable r) { callListeners.add(r); }

    public List<Agent> all() { return List.copyOf(agents); }
    public boolean isEmpty() { return agents.isEmpty(); }

    /** Whether every agent is paused at once. */
    public boolean allPaused() { return settings.getBool(ALL_PAUSED, false); }

    public void setAllPaused(boolean paused) {
        settings.setBool(ALL_PAUSED, paused);
        fire();
    }

    /** Whether the agent's calls are refused now: it is paused, or every agent is. */
    public boolean refused(Agent a) { return a.paused || allPaused(); }

    /**
     * A new agent that may use every tool.
     *
     * @return its token, which is shown once and not kept
     */
    public String add(String name) {
        String token = newToken();
        int id = agents.stream().mapToInt(a -> a.id).max().orElse(0) + 1;
        String created = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date());
        agents.add(new Agent(id, clean(name, "Agent " + id), hash(token), false, new LinkedHashSet<>(McpServer.toolNames()), created));
        save();
        return token;
    }

    /** A new token for the agent; the old one stops working at once. Returns the new one, which is shown once. */
    public String renewToken(Agent a) {
        String token = newToken();
        a.tokenHash = hash(token);
        save();
        return token;
    }

    public void remove(Agent a) {
        agents.remove(a);
        save();
    }

    public void rename(Agent a, String name) {
        a.name = clean(name, a.name);
        save();
    }

    public void setPaused(Agent a, boolean paused) {
        a.paused = paused;
        save();
    }

    public void setTool(Agent a, String tool, boolean allowed) {
        if (allowed) a.tools.add(tool); else a.tools.remove(tool);
        save();
    }

    /** The agent this token belongs to, or null. The hashes are compared in a time that does not depend on how much of one matches. */
    public Agent byToken(String token) {
        if (token == null || token.isEmpty()) return null;
        byte[] given = hash(token).getBytes(StandardCharsets.US_ASCII);
        Agent found = null;
        for (Agent a : agents) if (MessageDigest.isEqual(given, a.tokenHash.getBytes(StandardCharsets.US_ASCII))) found = a;
        return found;
    }

    /** Put a call on the agent's record. */
    void record(Agent a, String tool, String outcome) {
        synchronized (a.calls) {
            a.calls.addLast(new Call(System.currentTimeMillis(), tool, outcome));
            while (a.calls.size() > MOST_CALLS) a.calls.removeFirst();
        }
        for (Runnable r : callListeners) r.run();
    }

    static String newToken() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String clean(String name, String fallback) {
        String n = name == null ? "" : name.strip().replaceAll("\\p{Cntrl}", "");
        if (n.length() > 80) n = n.substring(0, 80);
        return n.isEmpty() ? fallback : n;
    }

    private void fire() { for (Runnable r : listeners) r.run(); }

    // ---- kept as JSON in the user settings ----

    private void save() {
        StringBuilder b = new StringBuilder("[");
        for (Agent a : agents) {
            if (b.length() > 1) b.append(',');
            List<String> tools;
            synchronized (a.tools) { tools = new ArrayList<>(a.tools); }
            b.append("{\"id\":").append(a.id)
             .append(",\"name\":").append(Json.quote(a.name))
             .append(",\"hash\":").append(Json.quote(a.tokenHash))
             .append(",\"paused\":").append(a.paused)
             .append(",\"created\":").append(Json.quote(a.created))
             .append(",\"tools\":[").append(String.join(",", tools.stream().map(Json::quote).toList())).append("]}");
        }
        settings.set(KEY, b.append(']').toString());
        fire();
    }

    private void load() {
        String text = settings.get(KEY, "");
        if (text == null || text.isBlank()) return;
        JsonValue list;
        try { list = JsonValue.parse(text); } catch (RuntimeException e) { return; }
        if (!list.isArray()) return;
        Set<String> known = new LinkedHashSet<>(McpServer.toolNames());
        for (JsonValue v : list.asArray()) {
            if (!v.isObject()) continue;
            JsonValue id = v.get("id"), name = v.get("name"), hash = v.get("hash"), paused = v.get("paused"), created = v.get("created"), tools = v.get("tools");
            if (id == null || !id.isNumber() || hash == null || hash.asString() == null || !hash.asString().matches("[0-9a-f]{64}")) continue;
            Set<String> allowed = new LinkedHashSet<>();
            if (tools != null && tools.isArray()) for (JsonValue t : tools.asArray()) if (t.asString() != null && known.contains(t.asString())) allowed.add(t.asString());
            agents.add(new Agent(id.asInt(), clean(name == null ? null : name.asString(), "Agent " + id.asInt()), hash.asString(),
                    paused != null && paused.isBoolean() && paused.asBoolean(), allowed, created == null || created.asString() == null ? "" : created.asString()));
        }
    }
}
