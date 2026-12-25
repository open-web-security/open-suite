---
layout: default
title: Tools and reference
description: A reference to every Open Suite tool, project management, settings, extensions and local data storage.
nav_order: 3
lead: One window, one shared context, and a tool for every part of a web application test.
---

# Tools and reference

Open Suite is a shell that hosts independent tools around one shared context. Traffic captured by the proxy goes into one message store; the site map, Logger and Dashboard update from it. All detection comes from the ZAP engine, which Open Suite drives headless over ZAP's local API. As [CONTRIBUTING.md](https://github.com/open-web-security/open-suite/blob/main/CONTRIBUTING.md) puts it: "All detection is ZAP's; Open Suite keeps none of its own." A small add-on of our own runs inside the engine for the things its API does not offer, such as holding a paused scan's requests and reporting how far an audit has got on each address.

## The toolset

| Tool | What it does |
|------|--------------|
| **Dashboard** | Live tasks, issues and an event log. Starts a scan from a guided wizard, with a configuration from Lightweight to Deep or a Custom one. |
| **Target** | Site map tree with a padlock per host, a full filter and the suite-wide scope (URL prefixes or regex rules) that governs every tool and binds the scan engine. |
| **Proxy** | Intercept, filtered HTTP history, WebSocket capture, HTTP and WebSocket match and replace, and a local certificate authority that signs a certificate per host as visited. |
| **Scanner** | Crawl and audit a target, or audit a single request from any history. Scan checks are configured under **Settings > Tools > Scanner** rather than on the top tab strip. Scans stay logged in with your browser's session or a login of their own, watched with session checks you verify against the application. A live view shows the crawl and the rules run on each address; active and passive engine rules can be enabled, disabled or given a threshold. |
| **Logger** | A complete record of every request Open Suite and the engine make, newest first and tagged by the tool that sent it. |
| **Intruder** | Four attack types with payload sets and processing. |
| **Repeater** | Edit and reissue a request in numbered tabs; group tabs and send a group in sequence or in parallel to test race conditions. |
| **Collaborator** | Out-of-band interaction capture for blind vulnerabilities. |
| **Organizer** | Stash and annotate interesting requests for later. |
| **Agents** | Let AI tools on this computer, such as Claude Code and Codex, use Open Suite through MCP. Each is an agent with its own token, a switch that pauses it and a record of every call it makes; a call that changes something is asked about first. The server is set up under Settings > AI. |
| **Locator** | Search the project's traffic for text, or for the comments, scripts, references and parameters in it. |
| **Sequencer** | Token randomness analysis with entropy tests. |
| **Decoder** | Chained encode, decode and hash transforms. |
| **Comparer** | Word and byte diffs between requests, responses or arbitrary items. |
| **Extensions** | Load a Java extension from a jar and run it as a tool, browse the engine's add-on catalogue, read the module API, and keep a library of scripts and custom scan checks. Running saved scripts from the tools is on the roadmap. |
| **Discover** | A getting-started guide and the live roadmap. |

Right-click any request or response to send it between tools. Settings for every tool live in one Settings dialog (the gear in the top bar), including session handling rules, the testing browser and the scan configuration library.

Scan configurations come in tiers from Lightweight through Fast, Balanced and Deep, plus a Custom configuration with its own screen for crawl depth, attack strength and the input points tested. The tiers test the same ground and differ only in how far the crawl reaches and how hard the audit probes; they never differ in what gets checked. Save a configuration you like to the configuration library for next time.

**Suspicious input transformation.** Besides the engine's own checks, the audit looks for input that comes back changed. For each input point whose value the page gives back, it sends the value with a random word, a character written as an escape, and another random word, and looks for the words with the character itself between them. The escapes are a hex escape (`\x41`), a unicode escape (`\u0042`), a second URL encoding (`%43`) and an HTML entity (`&#68;`), and a probe is left out where the value's own format already reads it (a JSON body reads `\u0042`, and many frameworks decode a cookie once). It is reported as "Suspicious input transformation" at information level and tentative confidence: it is not a vulnerability by itself, but what is decoded late is often decoded after it was checked. A value that the page does not give back costs two requests, one that it does costs at most six.

## Project management

A project holds the crawl's pages, the traffic you captured by hand, and every finding with its full request and response. Audit probe responses are written as headers only by default, which keeps scan-heavy projects small. The Logger still lists every probe while the session is open.

- Open or create a project at launch, before the main window is built.
- Save your project wherever you like; Open Suite does not keep projects for you in a hidden folder.
- **Project > Project size** shows where the bytes in a project go.
- **Project > Save copy** writes a smaller copy, with in-scope items only or with fewer tools' data.
- **Settings > Project > Logging** can keep audit probe response bodies and cap large response bodies; **Settings > Project > Scope** can stop the proxy recording out-of-scope traffic.

Project-scoped settings travel inside the project file, so a project you share carries the options that were in force when it was saved. Saved projects from older versions still open.

## Application settings

Every tool's settings are in **one Settings dialog**, opened with the gear in the top bar or from the tool itself. That includes project options, session handling rules, the testing browser and its sandbox option, the scan configuration library, the Java environment used by extensions, and display options such as scaling and how menus are shown on a Mac.

## Configuration management

There are two kinds of saved configuration to keep track of:

- **Scan configurations**: choose a tier in the Dashboard wizard, build a Custom one with full control over crawl depth, attack strength and the inputs tested, and save it to the configuration library for reuse.
- **Saved settings**: project-scoped settings, including options such as keeping audit response bodies and capping large response bodies, are written into the project file and read back when it is opened. Suite-wide preferences live in Java user preferences (`opensuite.v1`), and extension-only preferences (`ext.*`) and non-overridden credential, upstream-proxy and OAST blocks are not written into a project file. The extension list is kept separately in `~/.opensuite/extensions.tsv`.

## Extensions

An extension is a Java jar you add under **Extensions > Installed (Add)**. [CONTRIBUTING.md](https://github.com/open-web-security/open-suite/blob/main/CONTRIBUTING.md) describes the contract:

> "An extension is the same contract in a jar of its own, in a package outside `opensuite`. Put the class in a jar and add the jar under Extensions > Installed (Add). Its entry point is the one class that implements `opensuite.core.ToolModule` and has a public constructor with no arguments; if a jar has several, name the one to run in `META-INF/services/opensuite.core.ToolModule`."

Its tab joins the strip, its menus join the menu bar, and a `sink()` it declares appears in the "send to" menus. It can also add a tab to the message editors, items to the right-click menus (under **Extensions** and its name), and a handler that sees and may change every request and response any tool sends, the proxy included. Extensions run on a thread of their own, not the event thread:

> "It gets a thread of its own, `opensuite-ext-<name>`, and every call into it, and every event the suite raises for it, is made there, one at a time. So `tabs()` and `menus()` build their components before anything is on screen, and anything that has to happen on the event thread is the extension's to post there with `SwingUtilities.invokeLater`."

Listeners use a queue of 256 events; a listener that runs for more than five seconds has the extension marked unresponsive, with new events paused until it is removed or resumed. The suite waits for an editor tab, menu items and a traffic handler, each within a limit (two seconds, one and five); one that is late is left out, and the message goes on unchanged. There is one important restriction on saved state:

> "A saved state (`saveState()`) may hold only the JDK's value and collection types and the suite's own classes. One that holds a class of the extension's own is left out when the project is saved, and the extension's Errors say so."

Extension libraries can go in the jar or in the folder under **Settings > Extensions > Core extension settings** (Java environment), which is on every extension's class path; an extension's own copy of a library wins over the suite's.

> "The list of extensions is kept in `~/.opensuite/extensions.tsv`, and they load again at startup when "Automatically reload extensions on startup" and the row's Auto-reload box are both ticked."

To develop an extension, read `CONTRACT.md` in the repository for the full tool contract, `SuiteContext` and the shared UI helpers. Contributions, including extensions, are welcome through pull requests; see [CONTRIBUTING.md](https://github.com/open-web-security/open-suite/blob/main/CONTRIBUTING.md).

## Data storage and privacy

Local state lives in `~/.opensuite/`:

- `engine`: the scan engine extracted from the release on first use.
- `browser`: the bundled browser's isolated profile, plus a helper's `window-icon.log`.
- `ca`: the locally generated certificate authority.
- `extensions.tsv`: the list of installed extensions.
- `logs`: `errors.log`, and dated session logs when debug logging is enabled.
- recent projects and small launcher state files such as the optional memory limit.

Suite-wide preferences are kept via Java user preferences (`opensuite.v1`), while projects are wherever you saved them. Open Suite does not delete your projects or your `~/.opensuite/` files when you update or remove the application.

The CA is generated locally on first use and is never transmitted anywhere. Anyone who can read it can intercept the machine's proxied TLS traffic, so treat a copy of it as a credential. Open Suite keeps its state local: it does not send your traffic or settings to a third-party service, and there is no telemetry or tracking. There are no AI features by design, because sending traffic to a third-party model is not acceptable in the environments this tool is used in. See the [security page]({{ site.baseurl }}/docs/security/) for the trust boundaries and safe usage.
