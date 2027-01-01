# OSERT Suite module contract

Source root `src` in the repository root. Compile check, from the repository
root: `javac -d build -cp "lib/*:build" $(find src -name '*.java')`

Java 25, the version `tools/versions` pins. Swing. No external deps beyond the
BouncyCastle and Brotli jars vendored under `lib/`.

## Implement this

```java
package osertsuite.core;
public interface ToolModule {
    String name();                       // lower-case tab caption; read once when an extension loads
    ToolModule.Tab[] tabs();             // one entry = no inner tab bar
    default JMenu[] menus() { return null; }
    default boolean alwaysTabbed() { return false; }
    default String placeAfter() { return null; }     // the tool this one's tab follows when the strip first meets it; null: the end
    default SuiteContext.MessageSink sink() { return null; }   // "send to <name>" for an extension; see below
    default void init(SuiteContext ctx) {}
    default void shutdown() {}
    default java.io.Serializable saveState() { return null; }   // saved with the project, under name()
    default void restoreState(java.io.Serializable state) {}
    record Tab(String title, javax.swing.JComponent component) {}
}
```

## osertsuite.core.SuiteContext  (passed to init)

```java
MessageStore store();        Scope scope();       Settings settings();
Frame frame();               void setFrame(Frame f);
void registerSink(String toolName, MessageSink sink);   // enables "send to <toolName>"
void unregisterSink(String toolName);
List<String> sinkNames();    boolean hasSink(String n);
void sendTo(String tool, HttpService svc, HttpMessage req, HttpMessage resp, String caption);
LogEntry record(String tool, HttpService svc, HttpMessage req);  // adds to history
void siteMapChanged(LogEntry e);   void addSiteMapListener(SiteMapListener l);   void removeSiteMapListener(SiteMapListener l);
void alert(String tool, String message);   List<Alert> alerts();
void scopeChanged();         void addScopeListener(ScopeListener l);   void removeScopeListener(ScopeListener l);

interface MessageSink { void receive(HttpService svc, HttpMessage req, HttpMessage resp, String caption);
                        /** True for a tool that takes one item per send (the comparer). */ default boolean singleItem() { return false; } }
interface SiteMapListener { void siteMapChanged(LogEntry e); }
interface ScopeListener { void scopeChanged(); }
```

### A browser of the extension's own (osertsuite.core.BrowserSession)

```java
BrowserSession openBrowser(java.nio.file.Path profile, String startUrl) throws java.io.IOException;   // on SuiteContext
BrowserSession openBrowser(java.nio.file.Path profile, String startUrl, boolean window) throws java.io.IOException;

interface BrowserSession { String debugAddress();  java.nio.file.Path profile();  boolean running();  void close(); }
```

`openBrowser` starts the suite's testing browser on the profile folder given, so its cookies, storage and
cache are shared with no other browser, and returns once the browser is up. Its traffic goes through the
proxy. With `window` false the browser has no window: it is seen and used only through its DevTools protocol.
`debugAddress()` is the browser's DevTools protocol address, a `ws://127.0.0.1:...` address the
browser picks itself; it accepts a program there, not a web page. The folder is the extension's to keep or
delete; `close()` and the suite's exit end the browser. The call takes a few seconds: never make it on the
event thread.

### Hooks into the suite's own screens and traffic (osertsuite.core.ExtensionHooks)

Registered in `init`, each with an `unregister...` beside it, and taken away
when an extension is removed:

```java
void registerEditorTab(ExtensionHooks.EditorTabFactory f);      // a tab in every message editor, after Pretty, Raw and Hex
void registerMenuItems(ExtensionHooks.MenuItemsProvider p);     // items under Extensions > <name> in the right-click menus
void registerTrafficHandler(ExtensionHooks.TrafficHandler h);   // sees and may change every request and response, any tool

interface EditorTabFactory { EditorTab create(boolean request, boolean editable); }   // null: no tab in that editor
interface EditorTab {
    String caption();  javax.swing.JComponent component();        // read once, when the tab is made
    boolean enabledFor(HttpService svc, HttpMessage m);           // shown for this message?
    void setMessage(HttpService svc, HttpMessage m);              // each time the tab is chosen
    HttpMessage edited();                                         // the changed message, or null; editable editors only
}
interface MenuItemsProvider { List<MenuItem> menuItems(MenuContext c); }
record MenuItem(String label, Runnable action);
record MenuContext(String tool, List<LogEntry> selected, HttpService service, HttpMessage message, int selectionStart, int selectionEnd);
interface TrafficHandler {                                        // null from either leaves the message unchanged
    default HttpMessage request(String tool, HttpService svc, HttpMessage request) { return null; }
    default HttpMessage response(String tool, HttpService svc, HttpMessage request, HttpMessage response) { return null; }
}
```

`MenuContext.selected` holds the history or site map items right-clicked,
empty in a message editor; there `message` is the editor's message and the
selection is in the view shown. A traffic handler is told the tool that sent
the message: `proxy`, `repeater`, `intruder`, `sequencer` and so on. It sees
the request after session handling rules have run, and the response before
they and the tool do.

Every `add...Listener` (`addIssueListener`, `addTaskListener`, `addAlertListener`,
`addSendListener`, and `MessageStore.addListener`, `WebSocketStore.addListener`,
`Settings.addListener`) has a `remove...Listener` beside it.

## Loaded at run time

A jar added under Extensions > Installed runs the same contract, with one more
rule: none of its methods is called on the event thread. It gets a thread of
its own, `osertsuite-ext-<name>`, and every call into it, and every event the
suite raises for it, is made there, one at a time.

- The entry point is the one class that implements `ToolModule` with a public
  constructor with no arguments; of several, `META-INF/services/osertsuite.core.ToolModule`
  names the one to run. Its package is outside `osertsuite`.
- `tabs()` and `menus()` build their components before anything is on screen.
  Anything that has to happen on the event thread is posted there with
  `SwingUtilities.invokeLater`.
- `sink()` is read once, on the extension's thread, and registered under
  `name()`. A tool built into the suite calls `ctx.registerSink` in `init`
  instead.
- A listener the extension registers is never called on the thread that raised
  the event: a stand-in offers each event to the extension's thread from a
  queue of 256, and returns at once. A full queue drops the event and says so
  in the event log. A listener that runs for more than five seconds has the
  extension marked unresponsive and new events paused, until it is removed or
  resumed.
- `init` and `restoreState` may take ten seconds, `saveState` two, `shutdown`
  five. Past them the extension is disabled, the state is left out, or the
  wait simply ends.
- The suite waits for the hooks in `ExtensionHooks`, so each call into one
  runs on the extension's thread within a limit: two seconds for an editor
  tab, one for menu items, five for a traffic handler. A call that is late
  or throws counts as nothing to add: the tab is left out, the menu has no
  items from it, the message goes on unchanged, and the extension's Errors
  say so. A menu item's action runs on the extension's thread when chosen.
- `saveState()` may hold only the JDK's value and collection types and the
  suite's own classes. It is checked when it is saved, and one that holds a
  class of the extension's own is left out.
- The extension has a class loader of its own, which tries its own jar and the
  library folder before the suite; `java.*` and `osertsuite.*` always come from
  the suite.
- Remove unregisters what the extension registered, interrupts its thread,
  waits five seconds and closes its loader. A thread that will not stop is
  left running, with its loader kept, until the suite restarts; its row stays
  to say so until the thread has ended.
- The list of extensions is `~/.osertsuite/extensions.tsv`; they load again at
  startup when "Automatically reload extensions on startup" and the row's
  Auto-reload box are both ticked.

## osertsuite.core.HttpMessage

Always retains raw bytes; parsing is advisory.
```java
new HttpMessage(byte[]);  byte[] raw();  void setRaw(byte[]);  int length();  HttpMessage copy();
int bodyOffset();  byte[] body();  void setBody(byte[]);  String bodyText();
String headerText();  List<String> headerLines();  String startLine();
String header(String name);  boolean hasHeader(String);  void setHeader(String,String);  void removeHeader(String);
void updateContentLength();   boolean isRequest();
String method();  void setMethod(String);  String requestTarget();  void setRequestTarget(String);
String path();  String query();  String fileExtension();
int statusCode();  String statusText();  String contentType();  String mimeType();  String htmlTitle();
List<Param> parameters();  boolean hasParameters();
```

`osertsuite.core.Param`: `String name(); String value(); Param.Type type(); int nameStart(); int nameEnd(); int valueStart(); int valueEnd(); String typeLabel();`
`Param.Type` = URL, BODY, COOKIE, MULTIPART, XML, JSON, HEADER.

## osertsuite.core.HttpService
`new HttpService(String host,int port,boolean secure)`; `host() port() secure() protocol() url()`; `HttpService.parse(String url)`.

## osertsuite.core.HttpClient
```java
HttpClient.Options o = new HttpClient.Options();
  // connectTimeoutMs readTimeoutMs updateContentLength unpackGzip followRedirects maxRedirects
HttpClient.Result r = new HttpClient().send(svc, requestMessage, o);
  // r.ok() r.response (HttpMessage) r.error (String) r.millis r.remoteIp r.redirectsFollowed
```

## osertsuite.core.LogEntry
`number() tool() service() request() response() time() url() pathAndQuery() status() responseLen() mimeType() title() error() durationMillis() notes() highlight() edited() remoteIp()`
setters: `setResponse setRequest setError setDurationMillis setNotes setHighlight setEdited setRemoteIp`.
Construct: `new LogEntry(String tool, HttpService svc, HttpMessage request)`.

## osertsuite.core.MessageStore
`add(LogEntry) all() size() get(i) clear() remove(e) replaceAll(list) addListener(MessageStore.Listener)`
`interface Listener { void entryAdded(LogEntry e); void entryUpdated(LogEntry e); }`

## osertsuite.core.WebSocketStore
`add(WebSocketMessage) all() recent(n) size() get(i) clear() replaceAll(list) addListener(WebSocketStore.Listener)`
`interface Listener { void messageAdded(WebSocketMessage m); default messageRemoved(m) reloaded(list) }`

## osertsuite.core.Scope
`boolean isInScope(HttpService svc, String path)`, `isInScope(LogEntry)`, `include()`, `exclude()` (List<Scope.Rule>), `includeUrl(svc,path,wholeHost)`, `excludeUrl(...)`.

## osertsuite.core.Bytes
`indexOf concat slice str(byte[]) bytes(String) lines(String) isPrintableText toHex`
`Bytes.str` / `Bytes.bytes` use ISO-8859-1 so byte round-trips are lossless. Use them, never `new String(b)`.

## osertsuite.ui.Ui  (use these so everything looks consistent)
```java
Ui.PLAIN Ui.BOLD Ui.MONO Ui.HEADING            // fonts
Ui.ACCENT Ui.GRID Ui.ERROR_RED Ui.ZEBRA        // colours
Ui.heading(s) Ui.label(s) Ui.bold(s) Ui.check(s,sel) Ui.radio(s,sel)
Ui.button(s) Ui.button(s,tooltip) Ui.field(s,cols) Ui.combo(T[]) Ui.note(s)
Ui.pad(t,l,b,r) Ui.row(comps...) Ui.vbox(comps...)
Ui.form("label:", field, "label:", field, ...)   // aligned form; see the rules below
Ui.filterBar(JButton, comps...)                  // shared-height filter or search strip
Ui.styleTable(JTable) Ui.setWidths(JTable,int...) Ui.scroll(Component) Ui.truncate(s,max)
```

## osertsuite.ui.MessageEditor
```java
new MessageEditor(ctx, MessageEditor.REQUEST, editable)    // views: raw params headers hex
new MessageEditor(ctx, MessageEditor.RESPONSE, editable)   // views: raw headers hex render
void setMessage(HttpService svc, HttpMessage m)
void setMessage(HttpService svc, HttpMessage m, HttpMessage relatedRequest)
HttpMessage message();  byte[] bytes();  void setChangeListener(Runnable)
void addActionProvider(ActionProvider p);  JPopupMenu buildMenu();  void selectView(String)
```
It already provides the "send to <tool>" menu from `ctx.sinkNames()`.

## osertsuite.ui.OptionsPage
```java
OptionsPage p = new OptionsPage();
p.section("heading", component1, component2, ...);   // stacked, rule between sections
p.addSection(component);
OptionsPage.fieldRow("label", jTextField, "suffix");
OptionsPage.indent(component, px);
```

## osertsuite.ui.ScopeEditor
`new ScopeEditor(ctx, ctx.scope())` or any other Scope instance.

## Scripts (osertsuite.script.api)

Scripts are Java method bodies kept under `~/.osertsuite/scripts/<function>/<name>.java`
and managed in Extensions > Script library. A custom action runs from Repeater's
Custom actions panel with this signature; its body is the whole file:

```java
void action(HttpRequestResponse requestResponse, Utilities utilities)
```

```java
HttpRequestResponse  request()  response() (null when none)  hasResponse()  setRequest(HttpRequest)
HttpRequest          method() path() query() url() header(n) headers() body() bodyText() text() parameters() service()
                     withHeader(n,v) withRemovedHeader(n) withBody(byte[]) withBody(String) withMethod(m) withPath(p)
                                                     // each returns a new request; the original is never changed
HttpResponse         statusCode() header(n) headers() body() bodyText() text() mimeType()
Utilities            log(o) clipboard(s) bytes(s) concat(byte[]...) hex(b) base64Encode/Decode urlEncode/Decode
                     sha256(b) md5(b) hmacSha256(key, data)   // hashes take and return bytes
```

- `body()` is the exact bytes; `bodyText()` and `withBody(String)` use the declared
  charset, or UTF-8 when none is declared. Sign bytes, not text.
- `text()` is the whole message, start line and headers included, one character for each byte.
- A request handed to `setRequest` replaces the one being edited only when the action
  ends without an error, as one change that a single undo takes back. An action never
  sends anything.
- The script API, `java.util.*` and `java.nio.charset.*` are imported. Only
  `osertsuite.script.api` is a supported surface; the suite's other classes can change.
- Runs happen one at a time on a thread of their own, with a 10 second limit; Run turns
  into Stop while one is under way. A script that ignores interruption cannot be ended
  and is left running until OSERT Suite restarts; with three of those, runs are refused.
  A script that calls `System.exit`, `Runtime.exit` or `Runtime.halt` is refused when it is compiled.
- Output is capped at 1,000 lines or 64 KB per run. Errors are reported at the script's
  own line numbers.
- Scripts run with the user's own permissions. There is no sandbox: load only code you trust.

### Filter scripts

A filter script is the body below. It decides which items a history, site map, Logger or
Organizer table shows, in the filter window's Script mode, and returns true for each item to show.

```java
boolean matches(HttpRequestResponse requestResponse, Utilities utilities)
```

- It runs on the window's own thread, on every item, each time the table is filtered: keep it quick.
- A script that throws hides the item. A script that does not compile is not applied, and the window says why.
- **Convert to script** writes the current settings as a script that keeps the same items. Scope, notes and
  highlights are not open to scripts, so those settings become comments.
- The quick search box beside the table still applies in Script mode.

### Scan checks

A scan check is a script of the function below, kept under `~/.osertsuite/scripts/scan-check/`.
It looks at one request and its response and returns what it found. It never sends anything.

```java
List<Issue> check(HttpRequestResponse base, Utilities utilities)
```

```java
Issue                Issue.of(title, severity)           // severity: HIGH MEDIUM LOW INFORMATION
                     confidence(c) detail(s) remediation(s) evidence(s) param(s) dedupe(d)
                                                     // each returns a new Issue; confidence: CERTAIN FIRM TENTATIVE (FIRM)
                                                     // dedupe: SITE PATH PARAM (PATH), how widely a repeat is collapsed
Utilities            find(regex, text)               // the first match or null; ends when the thread is interrupted
```

- A check runs on scans and live traffic only while it is switched on (Enabled in Extensions > Custom scan checks); **run on history** is the one way to run a check that is not. The choice
  is kept for the user, not in a project file, and belongs to the text that was switched on: a script
  that is imported, dropped into the folder or changed outside the editor is off until it is ticked again.
- It runs on the crawl messages and the baseline request of a scan (not the engine's attack requests),
  on in-scope proxy traffic while live audit is on, and on the history when "run on history" is used.
  It sees the response as the server sent it, decoded (gzip, deflate, brotli), up to 2 MB.
- Findings are added to the issue set with the check's name, so a check never merges with a built-in
  alert or another check of the same title. At most 10 findings a message; title 200, detail and
  remediation 4,096, evidence 2,048 characters.
- Each message gives a check 2 seconds. A check that fails 5 messages in a row, or that cannot be
  stopped when its time is up, is switched off, with a line in the event log. The others carry on.
  Checks have a lane of their own: they never wait for, or hold up, a custom action.
- Use `utilities.find` rather than `Pattern` for a pattern that may backtrack, so that it can be stopped.

## Rules
- Package per tool: `osertsuite.decoder`, `osertsuite.comparer`, etc. One public class implementing `ToolModule`.
- No `System.exit`, no static mutable singletons, no printing to stdout.
- Long work goes on a background thread; touch Swing only via `SwingUtilities.invokeLater`.
- Register a sink in `init` if your tool can receive messages: `ctx.registerSink("decoder", (svc,req,resp,cap) -> {...})`.
- Remove in `shutdown()` every listener and sink you registered: `ctx.removeIssueListener(l)`, `ctx.unregisterSink(name)`, and so on. A listener must return promptly; hand long work to a thread of your own.
- British spelling in user-visible text. Lower-case tab and control labels.
- Lay out cleanly and align. Whenever a panel has more than one labelled input, build it with `Ui.form("label:", field, "label:", field, ...)` so the labels are right-aligned in one column and every field shares a left edge. For a filter or search strip use `Ui.filterBar(...)` so the controls share one height. Do not hand-place labelled fields with FlowLayout or padded-string labels; they never line up. Neat alignment is a requirement, not a nicety.
