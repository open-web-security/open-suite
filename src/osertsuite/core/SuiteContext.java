package osertsuite.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import osertsuite.proxy.WebSocketConnection;

/**
 * Shared services every tool reaches for: history, scope, alerts, settings,
 * and the routes that move a message from one tool to another.
 */
public class SuiteContext {

    public interface MessageSink {
        /** Receive a message sent from another tool. */
        void receive(HttpService service, HttpMessage request, HttpMessage response, String caption);

        /** Receive a message with an optional requested transport mode. */
        default void receive(HttpService service, HttpMessage request, HttpMessage response, String caption, HttpMode mode) {
            receive(service, request, response, caption);
        }

        /**
         * Receive a message with the time its response took, in milliseconds, or -1 when that is not known. A tool that has no use
         * for the time takes the send as any other.
         */
        default void receive(HttpService service, HttpMessage request, HttpMessage response, String caption, long responseMillis) {
            receive(service, request, response, caption);
        }

        /**
         * Receive a WebSocket frame sent from another tool's view, carrying the
         * connection the frame rode, so a tool that edits frames can load it.
         * The default takes the send through the connection's handshake, as any
         * other send would.
         */
        default void receiveFrame(WebSocketMessage frame, WebSocketConnection conn) {
            receive(conn == null ? null : conn.service, conn == null ? null : conn.handshakeRequest(), null, null);
        }

        /**
         * True when the tool stores one blob per send rather than a
         * request/response pair, so the sender must pick exactly one of the two
         * and leave the other null. The comparer is the only such tool: it
         * compares two items the user chose, so handing it both halves of one
         * exchange loads two items from a single click and makes a pair the user
         * never asked for.
         */
        default boolean singleItem() { return false; }
    }

    public interface AlertListener { void alertRaised(Alert a); }

    public interface ScopeListener { void scopeChanged(); }

    public interface SiteMapListener {
        void siteMapChanged(LogEntry e);
        /** A request that was seen to be wanted and was not made: listed in the map as unrequested. */
        default void siteMapSeen(LogEntry e) {}
        /** The whole history was replaced (a project was restored): rebuild once from {@code all}. */
        default void siteMapReloaded(List<LogEntry> all) {}
    }

    public interface IssueListener {
        void issueAdded(Issue i);
        /** An existing finding gained another affected location (de-dup hit). */
        default void issueUpdated(Issue i) {}
        /** All issues were replaced at once (a project was restored): refresh once. */
        default void issuesReloaded() {}
    }

    public interface TaskListener { void taskChanged(ScanTask t); }

    private final MessageStore store = new MessageStore();

    // Bumped on every change worth saving, so the autosave can skip a write
    // when nothing has happened since the last one.
    private final java.util.concurrent.atomic.AtomicLong changes = new java.util.concurrent.atomic.AtomicLong();
    { store.addListener(new MessageStore.Listener() {
        @Override public void entryAdded(LogEntry e)   { changes.incrementAndGet(); }
        @Override public void entryUpdated(LogEntry e) { changes.incrementAndGet(); }
        @Override public void joined(List<LogEntry> more) { changes.incrementAndGet(); }
    }); }

    /** A counter that moves whenever the session changes in a way a project file records. */
    public long changeStamp() { return changes.get(); }
    public void touch() { changes.incrementAndGet(); }
    private final WebSocketStore wsStore = new WebSocketStore();
    private final Scope scope = new Scope();
    private final Settings settings = new Settings();
    // The out-of-band collaborator session, shared by the scanner's blind checks
    // and the collaborator tab so one registration and one poll loop serve both.
    private final osertsuite.oast.Collaborator collaborator = new osertsuite.oast.Collaborator(settings);
    private final osertsuite.script.ScriptEngine scripts = new osertsuite.script.ScriptEngine();
    // The custom scan checks: scripts of the library that run on scan, live and history messages.
    private final osertsuite.script.ScanChecks scanChecks = new osertsuite.script.ScanChecks(
            scripts.compiler(), new osertsuite.script.ScriptLibrary(osertsuite.script.ScriptKind.SCAN_CHECK.dir(osertsuite.script.ScriptKind.root())),
            new osertsuite.script.EnabledScripts(settings, osertsuite.script.ScriptKind.SCAN_CHECK),
            new osertsuite.script.ScanChecks.Findings(this::addIssue, this::countIssuesWhere, this::removeIssuesWhere),
            m -> alert("scanner", m), (svc, path) -> scope.isEmpty() || scope.isInScope(svc, path), store, 2000, 1000, 1000,
            new osertsuite.script.ScanChecks.Sending(this::sendForCheck, CHECK_SENDING_MILLIS));
    // A project that is opened replaces the history; work queued for the old one is dropped.
    { store.addListener(new MessageStore.Listener() {
        @Override public void entryAdded(LogEntry e) { }
        @Override public void entryUpdated(LogEntry e) { }
        @Override public void reloaded(List<LogEntry> all) { scanChecks.generationChanged(); }
    }); }
    // Session handling: the cookie jar, macros and rules, shared by every tool
    // that sends through the HttpClient session hook.
    private final osertsuite.session.SessionManager sessions = new osertsuite.session.SessionManager(this);
    // Upstream proxy chaining: installed as the HttpClient's proxy provider so
    // every tool's outbound traffic can be routed through an HTTP or SOCKS proxy.
    private final UpstreamProxyManager upstreamProxies = new UpstreamProxyManager(settings);
    { HttpClient.setProxyProvider(upstreamProxies); NetworkConfig.bind(settings); PlatformAuth.bind(settings); }

    // Settings > Project > Scope, "Drop all out-of-scope requests": no tool sends
    // a request outside the scope chosen there, the suite's or a custom one.
    public static final String DROP_OUT_OF_SCOPE = "scope.dropOutOfScope", DROP_MODE = "scope.outOfScope.mode",
            DROP_CUSTOM = "scope.outOfScope.custom";
    private final StoredScope dropScope = new StoredScope(settings, DROP_CUSTOM);
    /** The URLs whose responses never end (Settings > Network > HTTP > Streaming responses). */
    private final StoredScope streaming = new StoredScope(settings, "http.streaming.scope");

    /** The custom scope of "Drop all out-of-scope requests". */
    public Scope dropScope() { return dropScope.scope(); }
    public Scope streamingScope() { return streaming.scope(); }

    /** Keep the scopes held in the settings as they now are; called when any scope is edited. */
    public void saveDropScope() { dropScope.save(); streaming.save(); }

    /** Why a request to this place is dropped, or null when it may be sent. */
    public String dropReason(HttpService svc, HttpMessage request) {
        if (!settings.getBool(DROP_OUT_OF_SCOPE, false)) return null;
        Scope sc = "custom".equals(settings.get(DROP_MODE, "suite")) ? dropScope.scope() : scope;
        String path = "/";
        try { if (request != null && request.path() != null) path = request.path(); } catch (RuntimeException ignored) { }
        boolean in;
        try { in = sc.isInScope(svc, path); } catch (RuntimeException e) { in = true; }
        return in ? null : "dropped: out of scope (Settings > Project > Scope)";
    }

    {
        HttpClient.setGate(this::dropReason);
        NetworkConfig.setStreamTest((svc, path) -> !streaming.scope().isEmpty() && streaming.scope().isInScope(svc, path));
    }
    // The Organizer's shelf of saved items, persisted with the project.
    private final osertsuite.organizer.OrganizerStore organizer = new osertsuite.organizer.OrganizerStore();
    private final List<Alert> alerts = new ArrayList<>();
    private final List<Issue> issues = new ArrayList<>();
    private final java.util.concurrent.ConcurrentHashMap<String, Issue> issueByKey =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final List<ScanTask> tasks = new ArrayList<>();

    // Read from the thread that saves a project while the window thread may be
    // changing it, so access is synchronized and sinkNames() copies.
    private final Map<String, MessageSink> sinks = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
    private final List<AlertListener> alertListeners = new CopyOnWriteArrayList<>();
    private final List<ScopeListener> scopeListeners = new CopyOnWriteArrayList<>();
    private final List<SiteMapListener> siteMapListeners = new CopyOnWriteArrayList<>();
    private final List<IssueListener> issueListeners = new CopyOnWriteArrayList<>();
    private final List<TaskListener> taskListeners = new CopyOnWriteArrayList<>();
    // The autosave and restore threads walk this list while a tool loaded at run
    // time may be registered or removed from another thread.
    private final List<ToolModule> tools = new CopyOnWriteArrayList<>();
    // State saved for a tool that was not registered when its project was opened
    // (an extension that loads later), by tool name, until the tool registers.
    private final java.util.concurrent.ConcurrentHashMap<String, java.io.Serializable> heldToolStates =
            new java.util.concurrent.ConcurrentHashMap<>();

    // Live passive scanning: the proxy hands this a copy of each exchange it makes,
    // for the scan engine's passive checks. Null = no live scanning.
    private volatile LiveCopies liveCopies;

    private java.awt.Frame frame;
    // The project file this session is bound to, chosen at startup. Null for a
    // temporary in-memory project; used as the default target for "save state".
    private volatile java.io.File projectFile;
    private volatile int proxyPort = -1;
    private volatile String caSpki = "";
    private volatile String browserBinary = "";

    public MessageStore store()   { return store; }
    public WebSocketStore wsStore() { return wsStore; }
    public Scope scope()          { return scope; }
    public Settings settings()    { return settings; }

    private final TrafficLog trafficLog = new TrafficLog(settings);
    { store.addListener(trafficLog); }
    private final RestApi restApi = new RestApi(this);
    /** The service of Settings > Suite > REST API. */
    public RestApi restApi() { return restApi; }

    private final osertsuite.mcp.McpService mcp = new osertsuite.mcp.McpService(this);
    /** The MCP server for agents, run as Settings > AI and the Agents tool say. */
    public osertsuite.mcp.McpService mcp() { return mcp; }

    /** The log files of Settings > Project > Logging. */
    public TrafficLog trafficLog() { return trafficLog; }
    public osertsuite.oast.Collaborator collaborator() { return collaborator; }
    /** Compiles and runs the script library's scripts, one run at a time. */
    public osertsuite.script.ScriptEngine scripts() { return scripts; }
    public osertsuite.script.ScanChecks scanChecks() { return scanChecks; }

    public osertsuite.session.SessionManager sessions() { return sessions; }
    public UpstreamProxyManager upstreamProxies() { return upstreamProxies; }
    public osertsuite.organizer.OrganizerStore organizer() { return organizer; }
    public List<ToolModule> tools(){ return tools; }

    /** The most time the checks of one message are given, together, for waiting on servers. */
    private static final long CHECK_SENDING_MILLIS = 20_000;

    /**
     * Send one request for a custom scan check: through the session handling the scanner's other traffic goes
     * through, and listed in the history as the scanner's own. Gives null when the server did not answer.
     */
    private osertsuite.core.HttpMessage sendForCheck(HttpService target, osertsuite.core.HttpMessage request, HttpClient.Cancel cancel) {
        HttpClient.Options options = new HttpClient.Options();
        options.session = sessions;
        options.sessionTool = "scanner";
        options.cancel = cancel;
        options.handlers = false;   // as the scan engine's own traffic: extensions' handlers have never seen it
        HttpClient.Result result = new HttpClient().send(target, request, options);
        if (result == null) return null;
        LogEntry entry = new LogEntry("scanner", target, request);
        if (result.response != null) entry.setResponse(result.response);
        store.add(entry);
        return result.response;
    }

    public java.awt.Frame frame() { return frame; }
    public void setFrame(java.awt.Frame f) { this.frame = f; }

    /** Whether the settings of the project that is open were taken up. What a tool puts back from a project that is not trusted leaves out settings of its own as well. */
    public boolean projectTrusted() { return projectTrusted; }
    public void setProjectTrusted(boolean on) { this.projectTrusted = on; }
    private volatile boolean projectTrusted = true;

    public java.io.File projectFile() { return projectFile; }
    public void setProjectFile(java.io.File f) {
        this.projectFile = f;
        Runnable r = onProjectFile;
        if (r != null) r.run();
    }
    private volatile Runnable onProjectFile;
    /** Told whenever the session is bound to another project file, or to none. */
    public void onProjectFile(Runnable r) { this.onProjectFile = r; }

    // True while a project is being opened, so a listener can tell a scope
    // that arrived from the file apart from one the user just added.
    private volatile boolean restoring;
    public boolean restoring() { return restoring; }
    public void setRestoring(boolean b) { this.restoring = b; }

    /**
     * Where the proxy hands a copy of each exchange for the live audit's passive checks: the request as it was sent and the
     * response as it came back. The traffic itself goes where the user's settings send it, never through the scan engine.
     */
    public interface LiveCopies {
        void offer(HttpService svc, HttpMessage request, HttpMessage response, long sentMillis, long tookMillis);
    }

    public LiveCopies liveCopies() { return liveCopies; }
    public void setLiveCopies(LiveCopies c) { this.liveCopies = c; }

    public int proxyPort()            { return proxyPort; }
    public void setProxyPort(int p)   { this.proxyPort = p; }
    public String caSpki()            { return caSpki; }
    public void setCaSpki(String s)   { this.caSpki = s == null ? "" : s; }
    public String browserBinary()     { return browserBinary; }
    public void setBrowserBinary(String b) { this.browserBinary = b == null ? "" : b; }

    /** Enter a tool in the suite. A tool entered twice is entered once. */
    public void registerTool(ToolModule t) {
        if (!tools.contains(t)) tools.add(t);
    }

    /** Take a tool away: one loaded at run time, when it is removed. It gets no more saved-state questions and no restore. */
    public void unregisterTool(ToolModule t) {
        while (tools.remove(t)) { }
    }

    /**
     * Keep a tool's saved state until the tool registers, for a tool that was not
     * loaded when its project was opened. Nothing is kept for a null name or state.
     */
    public void holdToolState(String toolName, java.io.Serializable state) {
        if (toolName != null && state != null) heldToolStates.put(toolName, state);
    }

    /** The state held for {@code toolName}, and forget it; null when none is held. */
    public java.io.Serializable takeHeldToolState(String toolName) {
        return toolName == null ? null : heldToolStates.remove(toolName);
    }

    // ---- routing between tools ----

    /**
     * Register a destination for "send to <name>". One registered by an
     * extension is not kept raw: a stand-in is kept that offers each message
     * to the extension's own thread.
     */
    public void registerSink(String toolName, MessageSink sink) {
        ExtensionRunner r = ExtensionCaller.calling();
        if (r == null) {
            sinks.put(toolName, sink);
            return;
        }
        MessageSink standIn = r.sink(sink);
        r.onUnload(() -> { synchronized (sinks) { sinks.remove(toolName, standIn); } });
        sinks.put(toolName, standIn);
    }

    /** Take the destination for "send to <name>" away: it leaves the Send to menus at once, and sends to it do nothing. */
    public void unregisterSink(String toolName) { sinks.remove(toolName); }

    // ---- what extensions add to the suite's own screens and traffic (ExtensionHooks) ----

    private record OwnedMenu(String owner, ExtensionHooks.MenuItemsProvider provider) {}
    private final List<ExtensionHooks.EditorTabFactory> editorTabFactories = new CopyOnWriteArrayList<>();
    private final List<OwnedMenu> menuProviders = new CopyOnWriteArrayList<>();
    /** What was put on a list in place of what an extension registered, so it can be taken off again. */
    private final Map<Object, Object> hookStandIns = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    /**
     * Add a tab to every message editor, beside Pretty, Raw and Hex. An editor
     * that already exists takes it up the next time it is given a message. An extension's factory, and each tab it makes, are called on its
     * own thread within {@link ExtensionHooks#EDITOR_MILLIS}.
     */
    public void registerEditorTab(ExtensionHooks.EditorTabFactory factory) {
        ExtensionRunner r = ExtensionCaller.calling();
        if (r == null) { editorTabFactories.add(factory); return; }
        ExtensionHooks.EditorTabFactory waited = r.waitedOn(ExtensionHooks.EditorTabFactory.class, factory, ExtensionHooks.EDITOR_MILLIS);
        ExtensionHooks.EditorTabFactory standIn = (request, editable) -> {
            ExtensionHooks.EditorTab tab = waited.create(request, editable);
            return tab == null ? null : r.waitedOn(ExtensionHooks.EditorTab.class, new OwnEdit(tab), ExtensionHooks.EDITOR_MILLIS);
        };
        hookStandIns.put(factory, standIn);
        editorTabFactories.add(standIn);
        r.onUnload(() -> editorTabFactories.remove(standIn));
    }

    public void unregisterEditorTab(ExtensionHooks.EditorTabFactory factory) {
        Object standIn = hookStandIns.remove(factory);
        editorTabFactories.remove(standIn != null ? standIn : factory);
    }

    /** The factories of the tabs extensions add to message editors. */
    public List<ExtensionHooks.EditorTabFactory> editorTabFactories() { return List.copyOf(editorTabFactories); }

    /**
     * Add items to the right-click menus of the history, the site map and the
     * message editors, under Extensions and the extension's name. An extension's
     * provider is asked on its own thread within {@link ExtensionHooks#MENU_MILLIS},
     * and an item it gives runs on its thread when it is chosen.
     */
    public void registerMenuItems(ExtensionHooks.MenuItemsProvider provider) {
        ExtensionRunner r = ExtensionCaller.calling();
        if (r == null) { menuProviders.add(new OwnedMenu("", provider)); return; }
        ExtensionHooks.MenuItemsProvider waited = r.waitedOn(ExtensionHooks.MenuItemsProvider.class, provider, ExtensionHooks.MENU_MILLIS);
        ExtensionHooks.MenuItemsProvider offered = context -> {
            List<ExtensionHooks.MenuItem> given = waited.menuItems(context);
            List<ExtensionHooks.MenuItem> out = new ArrayList<>();
            if (given != null) for (ExtensionHooks.MenuItem i : given) {
                if (i == null || i.label() == null || i.action() == null) continue;
                Runnable act = i.action();
                out.add(new ExtensionHooks.MenuItem(i.label(), () -> r.offer(act)));
            }
            return out;
        };
        OwnedMenu owned = new OwnedMenu(r.name(), offered);
        hookStandIns.put(provider, owned);
        menuProviders.add(owned);
        r.onUnload(() -> menuProviders.remove(owned));
    }

    public void unregisterMenuItems(ExtensionHooks.MenuItemsProvider provider) {
        Object owned = hookStandIns.remove(provider);
        if (owned != null) { menuProviders.remove(owned); return; }
        menuProviders.removeIf(m -> m.provider() == provider);
    }

    /** Each extension's items for a menu opened on {@code context}, in the order they registered; none that are empty. */
    public List<ExtensionHooks.MenuGroup> menuItemsFor(ExtensionHooks.MenuContext context) {
        List<ExtensionHooks.MenuGroup> out = new ArrayList<>();
        for (OwnedMenu m : menuProviders) {
            List<ExtensionHooks.MenuItem> items;
            try { items = m.provider().menuItems(context); }
            catch (RuntimeException e) { Debug.error("menu items of " + m.owner() + " failed", e); continue; }
            if (items != null && !items.isEmpty()) out.add(new ExtensionHooks.MenuGroup(m.owner(), List.copyOf(items)));
        }
        return out;
    }

    /**
     * See and change every request the suite sends and every response it gets,
     * from any tool, the proxy included. An extension's handler is called on
     * its own thread within {@link ExtensionHooks#TRAFFIC_MILLIS}; one that is
     * late leaves the message unchanged.
     */
    public void registerTrafficHandler(ExtensionHooks.TrafficHandler handler) {
        ExtensionRunner r = ExtensionCaller.calling();
        if (r == null) { HttpClient.addTrafficHandler(handler); return; }
        ExtensionHooks.TrafficHandler own = new ExtensionHooks.TrafficHandler() {
            @Override public HttpMessage request(String tool, HttpService svc, HttpMessage request) {
                return ownCopy(handler.request(tool, svc, request));
            }
            @Override public HttpMessage response(String tool, HttpService svc, HttpMessage request, HttpMessage response) {
                return ownCopy(handler.response(tool, svc, request, response));
            }
        };
        ExtensionHooks.TrafficHandler standIn = r.waitedOn(ExtensionHooks.TrafficHandler.class, own, ExtensionHooks.TRAFFIC_MILLIS);
        hookStandIns.put(handler, standIn);
        HttpClient.addTrafficHandler(standIn);
        r.onUnload(() -> HttpClient.removeTrafficHandler(standIn));
    }

    /**
     * A message an extension hands back, as the suite's own: a plain message on
     * a copy of its bytes. Asked on the extension's thread, within the time
     * limit, so a message of the extension's own class (whose accessors are
     * the extension's code) is read there and never on a thread of the suite's,
     * and an extension that goes on writing to the buffer it built the message
     * on cannot change what the suite is sending or showing.
     */
    private static HttpMessage ownCopy(HttpMessage m) {
        return m == null ? null : new HttpMessage(m.raw().clone());
    }

    /** An extension's editor tab, with the message it hands back as the suite's own. */
    private record OwnEdit(ExtensionHooks.EditorTab tab) implements ExtensionHooks.EditorTab {
        @Override public String caption() { return tab.caption(); }
        @Override public javax.swing.JComponent component() { return tab.component(); }
        @Override public boolean enabledFor(HttpService service, HttpMessage message) { return tab.enabledFor(service, message); }
        @Override public void setMessage(HttpService service, HttpMessage message) { tab.setMessage(service, message); }
        @Override public HttpMessage edited() { return ownCopy(tab.edited()); }
    }

    public void unregisterTrafficHandler(ExtensionHooks.TrafficHandler handler) {
        Object standIn = hookStandIns.remove(handler);
        HttpClient.removeTrafficHandler(standIn instanceof ExtensionHooks.TrafficHandler h ? h : handler);
    }

    public boolean hasSink(String toolName) { return sinks.containsKey(toolName); }

    /** See {@link MessageSink#singleItem()}. False for an unknown tool. */
    public boolean sinkTakesSingleItem(String toolName) {
        MessageSink s = sinks.get(toolName);
        return s != null && s.singleItem();
    }

    /**
     * The tools a message can be sent to from a "Send to" menu. The scanner is
     * left out: it is reached through the menus' own Scan entries.
     */
    public List<String> sinkNames() {
        List<String> out;
        synchronized (sinks) { out = new ArrayList<>(sinks.keySet()); }
        out.remove("scanner");
        return out;
    }

    public void sendTo(String toolName, HttpService svc, HttpMessage req, HttpMessage resp, String caption) {
        sendTo(toolName, svc, req, resp, caption, -1);
    }

    /** As {@link #sendTo(String, HttpService, HttpMessage, HttpMessage, String)}, saying how long the response took in milliseconds, or -1 when that is not known. */
    public void sendTo(String toolName, HttpService svc, HttpMessage req, HttpMessage resp, String caption, long responseMillis) {
        MessageSink s = sinks.get(toolName);
        if (s != null) s.receive(svc, req, resp, caption, responseMillis);
        for (java.util.function.Consumer<String> l : sendListeners) l.accept(toolName);
    }

    /** Send a message with an optional transport preference, such as an HTTP/2 Repeater draft. */
    public void sendTo(String toolName, HttpService svc, HttpMessage req, HttpMessage resp, String caption, HttpMode mode) {
        MessageSink s = sinks.get(toolName);
        if (s != null) s.receive(svc, req, resp, caption, mode);
        for (java.util.function.Consumer<String> l : sendListeners) l.accept(toolName);
    }

    /**
     * Send a WebSocket frame to a tool that owns frames, such as the Repeater's
     * WebSocket tab. The send badges the tool's tab like any other send; the sink
     * decides what to do with the frame.
     */
    public void sendFrame(String toolName, WebSocketMessage frame, WebSocketConnection conn) {
        MessageSink s = sinks.get(toolName);
        if (s != null) s.receiveFrame(frame, conn);
        for (java.util.function.Consumer<String> l : sendListeners) l.accept(toolName);
    }

    /** Something was put in a tool without its sink, as an agent opening a Repeater tab does: its tab is badged like any other send. */
    public void arrived(String toolName) {
        for (java.util.function.Consumer<String> l : sendListeners) l.accept(toolName);
    }

    private final List<java.util.function.Consumer<String>> sendListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Be told the tool name whenever something is sent to a tool, so the shell can badge its tab. */
    public void addSendListener(java.util.function.Consumer<String> l) {
        sendListeners.add(ExtensionCaller.admit(sendListeners, java.util.function.Consumer.class, l));
    }
    /** Stop being told what is sent; a tool that leaves takes its listener with it. */
    public void removeSendListener(java.util.function.Consumer<String> l) { ExtensionCaller.withdraw(sendListeners, l); }

    private final List<java.util.function.BiConsumer<String, Boolean>> waitingListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Be told when a tool has something waiting for the user, such as a message held in Intercept, and when it no longer has. */
    public void addWaitingListener(java.util.function.BiConsumer<String, Boolean> l) { waitingListeners.add(l); }
    /** Say whether a tool has something waiting for the user; its tab is marked for as long as it has. */
    public void setToolWaiting(String toolName, boolean waiting) {
        for (java.util.function.BiConsumer<String, Boolean> l : waitingListeners) l.accept(toolName, waiting);
    }

    private final List<java.util.function.BiConsumer<String, Integer>> countListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Be told a tool's count of things not yet looked at, so the shell can show it on the tool's tab. */
    public void addCountListener(java.util.function.BiConsumer<String, Integer> l) { countListeners.add(l); }
    /** Say how many things in a tool have not been looked at yet. Nought takes the count off its tab. */
    public void setToolCount(String toolName, int count) {
        for (java.util.function.BiConsumer<String, Integer> l : countListeners) l.accept(toolName, Math.max(0, count));
    }

    // ---- scan launcher ----
    // Starting a scan lives in the dashboard; a right-click in the site map or
    // history starts one through here without those tools depending on each other.

    /** Starts a crawl (and, when {@code audit}, an audit) of a URL. */
    public interface ScanLauncher {
        void launch(String url, boolean audit);
        /**
         * The same with a named scan configuration and a username and password to log in with; either may be
         * null or empty. A launcher that knows neither starts the plain scan.
         */
        default void launch(String url, boolean audit, String configuration, String username, String password) { launch(url, audit); }
        /** Whether a scan configuration of this name can be run. A launcher that takes no names knows none to refuse. */
        default boolean knows(String configuration) { return true; }
    }

    private volatile ScanLauncher scanLauncher;

    public void setScanLauncher(ScanLauncher l) { this.scanLauncher = l; }

    private volatile Runnable pauseAll;
    /** The task owner (the dashboard) says how every running task is paused. */
    public void setPauseAll(Runnable r) { this.pauseAll = r; }

    /** Pause every running task; returns false when nothing owns the tasks yet. */
    public boolean pauseAllTasks() {
        Runnable r = pauseAll;
        if (r == null) return false;
        r.run();
        return true;
    }

    private volatile Runnable resumeAll;
    /** The task owner says how every paused task is set running again. */
    public void setResumeAll(Runnable r) { this.resumeAll = r; }

    /** Resume every paused task; returns false when nothing owns the tasks yet. */
    public boolean resumeAllTasks() {
        Runnable r = resumeAll;
        if (r == null) return false;
        r.run();
        return true;
    }

    private volatile java.util.function.BooleanSupplier interceptState;
    /** The Proxy tool says how to read whether interception is on. */
    public void setInterceptState(java.util.function.BooleanSupplier s) { this.interceptState = s; }
    /** Whether Proxy interception is on, or null when the Proxy tool is not there to say. */
    public Boolean interceptOn() {
        java.util.function.BooleanSupplier s = interceptState;
        return s == null ? null : s.getAsBoolean();
    }

    private volatile java.util.function.UnaryOperator<Boolean> interceptSwitch;
    /** The Proxy tool says how interception is switched: given the wanted state, it sets it and returns the state it ended in. */
    public void setInterceptSwitch(java.util.function.UnaryOperator<Boolean> s) { this.interceptSwitch = s; }

    /**
     * Switch Proxy interception on or off as its own toggle does, and return the
     * state it is in afterwards, or null when the Proxy tool is not there to do it.
     */
    public Boolean switchIntercept(boolean on) {
        java.util.function.UnaryOperator<Boolean> s = interceptSwitch;
        return s == null ? null : s.apply(on);
    }

    private volatile BrowserSession.Opener browserOpener;
    /** The Proxy tool says how a testing browser with a profile of its own is opened. */
    public void setBrowserOpener(BrowserSession.Opener o) { this.browserOpener = o; }

    /**
     * Open a testing browser on a profile folder of its own, pointed at the proxy, and return it once its DevTools
     * address is known. The folder is created when it is not there, and is the caller's to keep or delete.
     *
     * @throws java.io.IOException with the reason, when no browser is installed, no proxy listener runs or it did not start
     */
    public BrowserSession openBrowser(java.nio.file.Path profile, String startUrl) throws java.io.IOException {
        return openBrowser(profile, startUrl, true);
    }

    /** {@link #openBrowser(java.nio.file.Path, String)}, with a window of its own or with none. */
    public BrowserSession openBrowser(java.nio.file.Path profile, String startUrl, boolean window) throws java.io.IOException {
        BrowserSession.Opener o = browserOpener;
        if (o == null) throw new java.io.IOException("The Proxy tool is not there to open a browser.");
        return o.open(profile, startUrl, window);
    }

    private volatile RepeaterControl repeaterControl;
    /** The Repeater tool says how its tabs are listed, changed and sent. */
    public void setRepeaterControl(RepeaterControl c) { this.repeaterControl = c; }
    /** Repeater's tabs, or null when the Repeater tool is not there. */
    public RepeaterControl repeaterControl() { return repeaterControl; }

    private volatile java.util.function.Consumer<String> scanWindow;
    /** The scan owner says how the new scan window is opened on an address. */
    public void setScanWindow(java.util.function.Consumer<String> w) { this.scanWindow = w; }

    /** Open the new scan window with {@code url} filled in; nothing starts until the user says so. */
    public void openScan(String url) {
        java.util.function.Consumer<String> w = scanWindow;
        if (w != null) w.accept(url);
    }

    /** True once a scan engine owner (the dashboard) has registered a launcher. */
    public boolean canScan() { return scanLauncher != null; }

    /** Start a scan of {@code url}; crawl and audit when {@code audit}, crawl only otherwise. */
    public void launchScan(String url, boolean audit) {
        ScanLauncher l = scanLauncher;
        if (l != null && url != null && !url.isBlank()) l.launch(url, audit);
    }

    /** Start a scan of {@code url} with a named configuration and a login; either may be null or empty. */
    public void launchScan(String url, boolean audit, String configuration, String username, String password) {
        ScanLauncher l = scanLauncher;
        if (l != null && url != null && !url.isBlank()) l.launch(url, audit, configuration, username, password);
    }

    /** Whether a scan can be started with the configuration of this name. */
    public boolean knowsScanConfiguration(String configuration) {
        ScanLauncher l = scanLauncher;
        return l != null && configuration != null && l.knows(configuration);
    }

    // ---- history ----

    public LogEntry record(String tool, HttpService svc, HttpMessage req) {
        LogEntry e = new LogEntry(tool, svc, req);
        store.add(e);
        return e;
    }

    public void siteMapChanged(LogEntry e) {
        for (SiteMapListener l : siteMapListeners) l.siteMapChanged(e);
    }

    /** List in the site map a request that was seen to be wanted (a link, a call a page tried to make) and was not made. */
    public void siteMapSeen(LogEntry e) {
        for (SiteMapListener l : siteMapListeners) l.siteMapSeen(e);
    }

    /** Tell the site map listeners the history was replaced wholesale. */
    public void siteMapReloaded(List<LogEntry> all) {
        for (SiteMapListener l : siteMapListeners) l.siteMapReloaded(all);
    }

    public void addSiteMapListener(SiteMapListener l) { siteMapListeners.add(ExtensionCaller.admit(siteMapListeners, SiteMapListener.class, l)); }
    /** Stop being told of site map changes; a tool that leaves takes its listener with it. */
    public void removeSiteMapListener(SiteMapListener l) { ExtensionCaller.withdraw(siteMapListeners, l); }

    // ---- issues ----

    /**
     * Add a scanner issue, de-duplicated. Returns true if newly added. When the
     * same finding is seen again (a de-dup hit), its new location is recorded on
     * the existing issue rather than dropped, so a site-wide finding keeps every
     * affected path without being stored once per URL.
     */
    public boolean addIssue(Issue i) {
        if (i == null) return false;
        Issue existing = issueByKey.putIfAbsent(i.dedupeKey(), i);
        if (existing != null) {
            // Same finding seen again: record this scan as a finder and the new
            // location, so each task's view shows the issues it found even though
            // the issue itself is stored once.
            boolean changed = existing.addLocation(i.path(), i.param());
            changed |= existing.addFoundBy(i.source());
            if (changed) {
                touch();
                for (IssueListener l : issueListeners) l.issueUpdated(existing);
            }
            return false;
        }
        synchronized (issues) { issues.add(i); }
        touch();
        for (IssueListener l : issueListeners) l.issueAdded(i);
        return true;
    }

    /** The issue already held for the same finding as {@code i}, or null. */
    public Issue existingIssue(Issue i) {
        return i == null ? null : issueByKey.get(i.dedupeKey());
    }

    /** How many issues match {@code p}; the set is not copied. */
    public int countIssuesWhere(java.util.function.Predicate<Issue> p) {
        int n = 0;
        synchronized (issues) { for (Issue i : issues) if (p.test(i)) n++; }
        return n;
    }

    /** Remove the issues matching {@code p}; returns how many were removed. */
    public int removeIssuesWhere(java.util.function.Predicate<Issue> p) {
        java.util.List<Issue> removed = new ArrayList<>();
        synchronized (issues) {
            issues.removeIf(i -> {
                if (p.test(i)) { issueByKey.remove(i.dedupeKey()); removed.add(i); return true; }
                return false;
            });
        }
        if (!removed.isEmpty()) {
            touch();
            for (IssueListener l : issueListeners) l.issuesReloaded();
        }
        return removed.size();
    }

    /** Issues were edited in place (not added): refresh the views once. */
    public void issuesChanged() {
        for (IssueListener l : issueListeners) l.issuesReloaded();
    }

    public List<Issue> issues() {
        synchronized (issues) { return new ArrayList<>(issues); }
    }

    /**
     * Replace all issues (used when restoring a saved project). Listeners get
     * one {@code issuesReloaded} rather than an event per issue.
     */
    public void restoreIssues(List<Issue> saved) {
        synchronized (issues) {
            issues.clear();
            issueByKey.clear();
            if (saved != null) {
                for (Issue i : saved) {
                    if (i != null && issueByKey.putIfAbsent(i.dedupeKey(), i) == null) issues.add(i);
                }
            }
        }
        for (IssueListener l : issueListeners) l.issuesReloaded();
    }

    public void addIssueListener(IssueListener l) { issueListeners.add(ExtensionCaller.admit(issueListeners, IssueListener.class, l)); }
    /** Stop being told of issues; a tool that leaves takes its listener with it. */
    public void removeIssueListener(IssueListener l) { ExtensionCaller.withdraw(issueListeners, l); }

    // ---- scan tasks ----

    public void addTask(ScanTask t) {
        synchronized (tasks) { tasks.add(t); }
        taskChanged(t);
    }

    /** What Settings > Tasks > New task auto-start holds when tasks are made paused. */
    public static final String AUTOSTART_PAUSED = "pause";

    /**
     * Add a scan the user has asked for. As Settings > Tasks > New task auto-start says, it starts at once or is made paused, to be
     * resumed from the Dashboard: a scan made paused sends nothing until then ({@link ScanTask#awaitRunning}).
     */
    public void addScan(ScanTask t) {
        boolean paused = AUTOSTART_PAUSED.equals(settings.get("tasks.autostart", "start"));
        if (paused) {
            t.setState(ScanTask.State.PAUSED);
            t.log("Created paused, as set under Settings > Tasks. Resume it from the Dashboard to start it.");
        }
        addTask(t);
    }

    public void removeTask(ScanTask t) {
        synchronized (tasks) { tasks.remove(t); }
        taskChanged(t);
    }

    public List<ScanTask> tasks() {
        synchronized (tasks) { return new ArrayList<>(tasks); }
    }

    /** The scans worth saving: everything but the always-present live passive audit. */
    public List<ScanTask.Snapshot> taskSnapshots() {
        List<ScanTask.Snapshot> out = new ArrayList<>();
        for (ScanTask t : tasks()) {
            if (t.type() != ScanTask.Type.LIVE_PASSIVE) out.add(t.snapshot());
        }
        return out;
    }

    /**
     * Put a project's saved scans back on the dashboard, replacing any scans of
     * this session; the live passive audit stays. Each comes back finished.
     */
    public void restoreTasks(List<ScanTask.Snapshot> saved) {
        List<ScanTask> restored = new ArrayList<>();
        if (saved != null) for (ScanTask.Snapshot s : saved) if (s != null) restored.add(ScanTask.fromSnapshot(s));
        synchronized (tasks) {
            tasks.removeIf(t -> t.type() != ScanTask.Type.LIVE_PASSIVE);
            tasks.addAll(restored);
        }
        for (ScanTask t : restored) taskChanged(t);
    }

    public void taskChanged(ScanTask t) {
        touch();
        for (TaskListener l : taskListeners) l.taskChanged(t);
    }

    public void addTaskListener(TaskListener l) { taskListeners.add(ExtensionCaller.admit(taskListeners, TaskListener.class, l)); }
    /** Stop being told of scan tasks; a tool that leaves takes its listener with it. */
    public void removeTaskListener(TaskListener l) { ExtensionCaller.withdraw(taskListeners, l); }

    // ---- alerts ----

    // An expression the suite gave up on is among the alerts: what it was to find or change goes undone meanwhile.
    { GuardedPattern.setNotice(message -> alert("expressions", message)); }

    public synchronized void alert(String tool, String message) {
        if (!alerts.isEmpty()) {
            Alert last = alerts.get(alerts.size() - 1);
            if (last.tool.equals(tool == null ? "suite" : tool) && last.message.equals(message)) {
                last.repeats++;
                for (AlertListener l : alertListeners) l.alertRaised(last);
                return;
            }
        }
        Alert a = new Alert(tool, message);
        alerts.add(a);
        for (AlertListener l : alertListeners) l.alertRaised(a);
    }

    public synchronized List<Alert> alerts() { return new ArrayList<>(alerts); }
    public synchronized void clearAlerts()   { alerts.clear(); }
    public void addAlertListener(AlertListener l) { alertListeners.add(ExtensionCaller.admit(alertListeners, AlertListener.class, l)); }
    /** Stop being told of events; a tool that leaves takes its listener with it. */
    public void removeAlertListener(AlertListener l) { ExtensionCaller.withdraw(alertListeners, l); }

    // ---- scope ----

    public void scopeChanged() { touch(); for (ScopeListener l : scopeListeners) l.scopeChanged(); }
    public void addScopeListener(ScopeListener l) { scopeListeners.add(ExtensionCaller.admit(scopeListeners, ScopeListener.class, l)); }
    /** Stop being told of scope changes; a tool that leaves takes its listener with it. */
    public void removeScopeListener(ScopeListener l) { ExtensionCaller.withdraw(scopeListeners, l); }
}
