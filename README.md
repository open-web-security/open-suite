<div align="center">

<img src="icon/wordmark.svg" alt="Open Suite" height="56">

<p>Free and open-source web security testing, built on the trusted ZAP engine.</p>

<p>
<a href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-x86_64.appimage"><img src="https://img.shields.io/badge/Download-AppImage%20for%20Linux-26639C?style=for-the-badge&labelColor=414143&logo=linux&logoColor=white" alt="Download the latest AppImage for Linux"></a>
&nbsp;
<a href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-macos-arm64.dmg"><img src="https://img.shields.io/badge/Download-Mac%20(Apple%20Silicon)-26639C?style=for-the-badge&labelColor=414143&logo=apple&logoColor=white" alt="Download the latest disk image for Apple Silicon Macs"></a>
&nbsp;
<a href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-macos-x64.dmg"><img src="https://img.shields.io/badge/Download-Mac%20(Intel)-26639C?style=for-the-badge&labelColor=414143&logo=apple&logoColor=white" alt="Download the latest disk image for Intel Macs"></a>
&nbsp;
<a href="https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-windows-x64.zip"><img src="https://img.shields.io/badge/Download-Windows-26639C?style=for-the-badge&labelColor=414143&logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCIgZmlsbD0id2hpdGUiPjxwYXRoIGQ9Ik0xIDFoMTAuNXYxMC41SDF6TTEyLjUgMUgyM3YxMC41SDEyLjV6TTEgMTIuNWgxMC41VjIzSDF6TTEyLjUgMTIuNUgyM1YyM0gxMi41eiIvPjwvc3ZnPg%3D%3D" alt="Download the latest zip for 64-bit Windows"></a>
&nbsp;
<a href="https://github.com/open-web-security/open-suite/releases/latest"><img src="https://img.shields.io/badge/All%20releases-414143?style=for-the-badge&logo=github&logoColor=white" alt="All releases"></a>
&nbsp;
<a href="https://github.com/open-web-security/open-suite/stargazers"><img src="https://img.shields.io/github/stars/open-web-security/open-suite?style=for-the-badge&logo=github&logoColor=white&label=Star&labelColor=414143&color=26639C" alt="Star on GitHub"></a>
&nbsp;
<a href="LICENSE"><img src="https://img.shields.io/badge/Licence-AGPL--3.0-414143?style=for-the-badge" alt="Licence: GNU AGPL v3.0"></a>
</p>

</div>

Download and run it:

```sh
f=opensuite-x86_64.appimage \
  && wget https://github.com/open-web-security/open-suite/releases/latest/download/$f \
  && chmod +x $f \
  && ./$f
```

<div align="center">

<a href="docs/images/dashboard.png"><img src="docs/images/dashboard.png" width="100%" alt="Open Suite dashboard with a crawl and audit finished, its card showing issues by severity, and the live table of the most serious vulnerabilities found"></a>

<p><sub>The Dashboard after a scan: the crawl's locations and requests, the audit's findings by severity, and the most serious vulnerabilities as they were confirmed.</sub></p>

</div>

---

## Free and open source

Open Suite is free and open source software, released under the GNU AGPL v3.0 with
no licence gate on anything. We stand with the organisations that make free and
open source software possible - if Open Suite is useful to you, consider supporting them.

<p align="center">
<a href="https://www.fsf.org/"><img src="docs/images/orgs/fsf.png" height="32" alt="Free Software Foundation"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://opensource.org/"><img src="docs/images/orgs/osi.svg" height="44" alt="Open Source Initiative"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://sfconservancy.org/"><img src="docs/images/orgs/sfc.svg" height="40" alt="Software Freedom Conservancy"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://fsfe.org/"><img src="docs/images/orgs/fsfe.svg" height="44" alt="Free Software Foundation Europe"></a>
&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
<a href="https://www.eff.org/"><img src="docs/images/orgs/eff.svg" height="32" alt="Electronic Frontier Foundation"></a>
</p>

---

## Why we built it

The most capable intercepting proxies are commercial and closed, with their most
useful features behind a paid licence. ZAP is a
powerful open engine, but its interface is unfamiliar to the many testers who work
proxy-first. Open Suite brings the two together: a proxy-first workflow on
top of the trusted ZAP detection engine, open and familiar to anyone who has
worked with an intercepting proxy before.

It is a complete testing workspace that anyone can run, inspect and extend, with no
licence gate on its core capabilities, built to be improved by the people who use
it rather than steered by a single vendor's roadmap.

## What it is

A proxy-first workspace for web application testing. Capture, inspect, replay and
tamper with the traffic between a browser and a web application. Map an
application's attack surface, and drive repeatable manual and automated testing
from one window: interception, HTTP history, a target site map and scope, a request
toolset, an out-of-band collaborator, and a complete log of everything that runs.

It is built for penetration testers, bug bounty hunters, AppSec engineers and
students who want a professional intercepting-proxy workflow without a commercial
licence.

## Connect a local MCP client

Open the **MCP** tab and select **Start**. The server listens on loopback.
Copy the access token from the tab.
The tab shows the tools exposed to the client, whether each is read-only or
changes local state, and the name and time of the latest tool call.
The server asks for confirmation before a tool changes local preferences,
replaces the active editor contents, or opens a Repeater draft. Read-only tools do not prompt.

The server supports MCP revision [2026-07-28](https://modelcontextprotocol.io/specification/2026-07-28)
over Streamable HTTP and stdio. Clients using the older Streamable HTTP
initialization handshake can continue to connect.

- `get_http_traffics` lists HTTP history metadata, including the history ID,
  method, origin, path and response status.
- `get_websocket_traffics` lists frame metadata, including the connection ID,
  direction, opcode and payload length.
- `get_http_traffic` reads one captured exchange by history ID.
- `get_websocket_traffic` reads one captured frame by its current list index.
- `get_organizer_items` lists saved Organizer items. `get_organizer_item`
  reads the request, response and notes by the current list index.
- `get_scanner_issues` lists findings already recorded in the project.
  `get_scanner_issue` reads the description and remediation by list index.
- `generate_collaborator_payload` makes a payload URL from an already running
  Collaborator session. Optional custom data is added to its DNS label, which
  limits it to 29 letters, digits, or internal hyphens.
- `get_collaborator_interactions` returns callback metadata and raw messages,
  optionally filtered by the generated `payloadId` and paginated with `count`.
- `output_project_options` and `output_user_options` read selected storage,
  scope rules, editor and release-channel settings. Project scope output
  includes enabled state, include/exclude rules, URL prefixes, and regex fields.
- `set_project_options` saves allowlisted body-retention, storage and memory
  caps, out-of-scope logging, or the scope editor display mode. `set_user_options`
  saves an installed message editor font family
  and size, or selects the Stable/Early Adopter release channel.
- `set_task_execution_engine_state` pauses or resumes project tasks after the
  in-app confirmation.
- `get_active_editor_contents` reads the most recently focused HTTP message
  editor in the main window. Focus the editor before calling the tool.
- `set_active_editor_contents` replaces the complete contents of the focused
  editable HTTP message editor.
- `create_repeater` takes an HTTP history ID and opens an unsent draft in
  Repeater.
- `create_repeater_tab` opens a supplied HTTP/1.1 request as an unsent Repeater
  draft for the provided host, port, and TLS setting. It does not send it.
- `create_repeater_tab_http2` converts HTTP/2 pseudo-headers and regular headers
  into a Repeater request draft and sets the tab to HTTP/2 mode. The request is
  still unsent until the user presses Send.
- `url_encode`, `url_decode`, `base64_encode`, `base64_decode` and
  `generate_random_string` provide local text utilities.

Listing tools accept optional `offset`, `limit`, and a case-insensitive
`search` over the returned metadata. Set `regex: true` for a regular expression. Use the returned
`nextOffset` until it is null. The lists omit query strings, headers and payloads.
For HTTP history, WebSocket history and Organizer, set `searchContent: true`
to also match stored HTTP headers, text bodies or WebSocket text frames.
Binary WebSocket frame searches match the Base64 payload shown by the detail
tool.
The detail tools return the recorded headers and payloads with their stored
length. HTTP bodies using gzip, deflate or Brotli are decoded to readable text
when possible; `wireBodyBase64` retains the compressed bytes. Other binary bytes
use Base64.

Clients that expect other tool names can call `get_proxy_http_history`,
`get_proxy_websocket_history`, or their `_regex` variants with `count` and
`offset`. Regex variants and `get_organizer_items_regex` also accept a
`regex` string. These tools include the stored messages in each returned row
using the Open Suite structured response format.
`get_organizer_items` and `get_scanner_issues` include details in each row
when called with `count` instead of `limit`.
The text utilities accept a `content` argument as well as `text`, and
`generate_random_string` accepts `characterSet` as well as `characters`.

In a terminal with the copied token in the `OPENSUITE_MCP_TOKEN` environment
variable, register the server with Codex using the URL shown in the tab:

```sh
codex mcp add opensuite --url http://127.0.0.1:9877/mcp --bearer-token-env-var OPENSUITE_MCP_TOKEN
```

Start Codex from the same environment. The token changes when you restart the
server, so update the environment before reconnecting.

For a client that uses stdio, launch the bridge with the same token in its
environment. Keep the server running in the Open Suite window.

```sh
java -cp dist/opensuite.jar opensuite.mcp.McpStdio http://127.0.0.1:9877/mcp
```

## See it in action

<table>
<tr>
<td width="50%" valign="top">
<a href="docs/images/target.png"><img src="docs/images/target.png" alt="Target tab: site map tree, request list, and the issues found with a full advisory for a reflected cross-site scripting finding"></a>
<br><sub><b>Target</b><br>Site map with a padlock per host (open for http, closed for https), out-of-scope hosts greyed, and every issue found with the advisory, request and response beside it.</sub>
</td>
<td width="50%" valign="top">
<a href="docs/images/logger.png"><img src="docs/images/logger.png" alt="Logger tab with a filterable table of every request made by the crawl, with request and response viewers below"></a>
<br><sub><b>Logger</b><br>A complete, filterable record of every request Open Suite and the scan engine make, newest first and tagged by the tool that sent it.</sub>
</td>
</tr>
</table>

More screenshots are on the
[project site](https://open-web-security.github.io/open-suite/#screenshots).

## Help build Open Suite

Open Suite is a community project and contributions are welcome. If you can fix a
bug, patch a rough edge, sharpen the UI, add a feature or improve the docs, your
contribution is wanted. You do not need permission to improve it.

- Every change is reviewed, merged and **credited** to its author.
- One-line fixes are as welcome as whole new features.
- Bug reports and concrete ideas help too.
- Found a security problem in Open Suite itself? [SECURITY.md](SECURITY.md)
  explains how to report it privately.

If Open Suite is useful to you, star the repository (button at the top) and
share it. See [CONTRIBUTING.md](CONTRIBUTING.md) to get started, then open an issue or
a pull request.

## Roadmap

Open Suite is built in the open, and so is its to-do list. Every feature that is
laid out in the interface but not finished behind it yet is in
**[ROADMAP.md](ROADMAP.md)**, each with a stable reference code such as
`OT-EXT-SCRIPTS`. The list is short: the tools themselves are built, and what
remains is mostly in Extensions. The **Discover > Roadmap** tab shows the same
list inside the app.

Pick an item, quote its code in your pull request, and it is merged with full
credit. To discuss a feature or ask for it to be prioritised, open an issue.

There are no AI features on the roadmap, by design. A security tool runs in
environments where sending traffic to a third-party model is not acceptable, so
Open Suite ships none and will not add any.

## Scanning and detection

Point Open Suite at a target and it crawls the application, maps what it finds, and
audits it for real vulnerabilities: injection, cross-site scripting, broken access
control, information disclosure, misconfiguration and more. Findings land in a
clear issue view with the request, response and the matched evidence highlighted,
ready to triage or hand straight to a developer. The detection is built on the
proven ZAP engine, so what Open Suite reports holds up.

Choose how hard a scan digs with a scan configuration: Lightweight, Fast,
Balanced or Deep. Every tier tests the same ground, so they differ only in how
far the crawl reaches and how hard the audit probes, never in what gets checked.
For full control there is a Custom configuration with its own settings screen,
exposing crawl depth, attack strength, the input points tested and more.

Most of an application sits behind its login, so a scan can stay logged in. Use
the session your browser already has, or give the scan a login of its own. To
know when the session has ended, add a session check: pick a request, highlight
text in its real response that is only there while logged in, and verify it. The
scan then treats the session as valid for as long as that text comes back, pauses
the moment it does not, logs in again and carries on. Logout links are left
alone, and every one of these safeguards can be switched off.

A scan is never a black box. The live crawl view shows the page the scan's
browser has open and a running history of its requests. The audit items table
lists every address being audited with how many of the scan's rules have been
run on it, its findings and its requests, and a paused scan sends nothing at all.

Give a scan several sites and it stays one task. Every site is crawled from the
start and listed in the task's summary with its own status, locations, requests and
findings, and the sites are audited side by side. One box narrows every tab to a
single site, a right-click skips a site, an address entered twice is scanned once,
and the report lists the findings site by site.

## Highlights

- **Proxy-first by design** - intercept, replay and edit live traffic, with the whole toolset one click away.
- **Detection that stands up** - crawl and audit with the proven ZAP engine, so the findings hold up.
- **Everything in one window** - repeater, intruder, sequencer, decoder, comparer, collaborator and a full logger.
- **One self-contained file** - every release is one download per system (a Linux AppImage, a Mac disk image, a Windows zip) with its own runtime, the scan engine and the testing browser built in; download it and run it.
- **Open and hackable** - AGPL v3.0: read it, change it, extend it, with no gate on its core capabilities.
- **Guided from the start** - open or create a project at launch, then drive crawl-and-audit scans through a step-by-step wizard.
- **Scans that stay logged in** - scan with your browser's session or a login of the scan's own, and mark text in a real response as the proof of being logged in; when it stops coming back the scan pauses, logs in again and resumes.
- **A scan you can watch** - see the page the crawl has open, the requests it is sending, and for each address under audit how many rules have been run on it.
- **Scan configurations that fit the job** - pick a tier from Lightweight to Deep, build a Custom scan with full control over crawl depth, attack strength and the inputs tested, and save it to the configuration library for next time.
- **Projects that open in seconds** - a saved project with tens of thousands of requests loads in a few seconds without freezing the window.
- **Projects that stay small** - the crawl, your own traffic and every finding are kept in full; the audit's thousands of probe requests are kept as headers only, so a scan-heavy project is a fraction of the size. Save a copy with in-scope items only to shrink it further, and see where the bytes go under Project > Project size.
- **Scope that keeps the noise out** - add a host or a path to scope from the site map, and the proxy offers to stop recording everything else; the site map and history filters hide out-of-scope, not-found and static content the way you would expect, and a scan crawls and attacks only what the scope covers.
- **Newest first, everywhere** - every history in the suite, from the proxy and the Logger to Intruder results and Collaborator interactions, lists the latest entry at the top, so what just happened is always in view.
- **One Settings dialog** - every tool's settings in one place, reachable from the gear in the top bar or from the tool itself.
- **Built to be improved** - shaped by the people who use it, with every contribution credited and a public [roadmap](ROADMAP.md).

## The toolset

| Tool | What it does |
|------|--------------|
| **Dashboard** | Live tasks, issues and event log; start a scan from the guided wizard, choosing a configuration from Lightweight to Deep or a Custom one |
| **Target** | Site map tree with a padlock per host, a full filter, and the suite-wide scope (URL prefixes, or regex rules) that governs every tool and binds the scan engine |
| **Proxy** | Intercept, filtered HTTP history, WebSocket capture, HTTP and WebSocket match and replace, per-host certificate authority |
| **Scanner** | Crawl and audit a target, or audit a single request from any history. Scans stay logged in with your browser's session or a login of their own, sent on the scanner's requests only, and watch the session with checks you verify against the application. A live view shows the crawl as it runs, and the audit items table shows the rules run on each address. Configure the engine's active and passive rules (enable, disable, threshold) |
| **Logger** | A complete record of every request Open Suite and the engine make |
| **Intruder** | Four attack types with payload sets and processing |
| **Repeater** | Edit and reissue a request in numbered tabs; group tabs and send a group in sequence or in parallel to test race conditions |
| **Collaborator** | Out-of-band interaction capture for blind vulnerabilities |
| **Organizer** | Stash and annotate interesting requests for later |
| **Sequencer** | Token randomness analysis with entropy tests |
| **Decoder / Comparer** | Chained encode/decode/hash transforms, and item diffs |
| **Extensions** | Load a Java extension from a jar, or a Python or Ruby one with your own copy of Jython or JRuby, and run it as a tool, browse and install the engine's add-ons, read the module API, and keep a library of scripts and custom scan checks; running scripts is on the roadmap |
| **Discover** | A getting-started guide and the live roadmap |

Right-click any request or response to send it between tools. Settings for every
tool live in one Settings dialog (the gear in the top bar), including session
handling rules, the testing browser and the scan configuration library.

Open or create a project when Open Suite starts, kick off a crawl-and-audit scan
through a step-by-step wizard, and let in-scope proxy traffic be passively
audited as you browse.

## Get started

Download the one file and run it. There is nothing to install: the AppImage
carries its own Java runtime, the scan engine and the testing browser inside it.

**[Download the latest AppImage](https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-x86_64.appimage)** - this link always points at the newest release.

Linux does not let a freshly downloaded file run until you allow it, so the
first time you need to mark it runnable. The quickest way, no terminal needed:

1. Right-click the downloaded **opensuite-x86_64.appimage** and choose **Properties**.
2. On the **Permissions** tab, tick **Allow executing file as a program**.
3. Close, then **double-click** the file to launch Open Suite.

Prefer the terminal? One command does the same:

```sh
f=opensuite-x86_64.appimage \
  && wget https://github.com/open-web-security/open-suite/releases/latest/download/$f \
  && chmod +x $f \
  && ./$f
```

The download is complete: the Java runtime, the scan engine and the testing
browser are inside the file and set themselves up on first use. Every Linux release is
this one AppImage, so nothing ships with parts missing and nothing is fetched
later.

### macOS

**[Download the latest Mac disk image for Apple Silicon](https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-macos-arm64.dmg)**
or **[for Intel Macs](https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-macos-x64.dmg)**
(macOS 12 or later). Open it and drag **Open Suite** to
Applications. Like the AppImage it carries its own Java runtime, the scan
engine and the browser.

The app is signed but not notarised by Apple, so macOS refuses the first start
once. Open **System Settings > Privacy & Security**, click **Open Anyway** beside
the note about Open Suite, and confirm; it starts normally from then on.

On a Mac, Cmd does what Ctrl does in every shortcut, and the menus sit in the
window under the system title bar (Settings > User interface > Display can merge
them into Open Suite's own title bar instead).

The Mac version is new. If something does not work on your Mac, please
[open an issue](https://github.com/open-web-security/open-suite/issues) and say which
Mac and macOS version you have.

### Windows (64-bit)

**[Download the latest Windows zip](https://github.com/open-web-security/open-suite/releases/latest/download/opensuite-windows-x64.zip)**
(Windows 10 or 11, 64-bit). Unpack it anywhere and run **OpenSuite.exe** in the
**OpenSuite** folder. Nothing is installed: like the AppImage it carries its own
Java runtime, the scan engine and the browser, and it runs from wherever the
folder is.

The program is not signed, so Windows SmartScreen asks once before the first
start. Click **More info**, then **Run anyway**; it starts normally from then on.

The Windows version is new. If something does not work on your machine, please
[open an issue](https://github.com/open-web-security/open-suite/issues) and say which
Windows version you have.

The fastest way to test a target is the built-in browser: on the **Proxy** tab
click **open browser**. It launches a bundled Chromium in an isolated profile,
already routed through the proxy and already trusting Open Suite's certificate
authority, so there is nothing to configure and no certificate to install.

## Build from source

```
./build.sh      # compile src/ into a lean dev jar (uses an engine already on disk)
./test.sh       # run the test suite
./run.sh        # launch the dev build
```

`./install-desktop.sh` adds a menu entry for your development build, so it sits
in your applications list beside the AppImage. No root needed; pass `--system`
to install it for all users instead.

Releasing is a maintainer job, described in
[MAINTAINING.md](MAINTAINING.md): `./release.sh` builds the self-contained
release jar, `./package-appimage.sh` packs the AppImage that is published, and
`./package-macos.sh` builds the Mac disk image (on a Mac of the kind it is for, or by
hand with the macOS app workflow), and `./package-windows.sh` builds the Windows
zip (in Git Bash on Windows, or by hand with the Windows app workflow).
On 64-bit ARM Linux, `./package-appimage.sh` builds `dist/opensuite-aarch64.appimage`
with the runtime and the scan engine but no browser, since no Chromium snapshot
is built for ARM64 Linux; it uses the system's Chromium and chromedriver instead.

The only compiled-in dependencies are BouncyCastle (the proxy CA) and a Brotli
decoder. The scan engine, testing browser and a portable JDK are fetched on
demand by `./fetch-zap.sh`, `./fetch-browser.sh` and `./fetch-jdk.sh`; bundled
versions are pinned in `tools/versions`. The portable JDK (Eclipse Temurin, built
on an old glibc) is what lets the AppImage run across distributions rather than
only on the build host. See `DEPENDENCIES.md`.

## FAQ

**What is Open Suite for?**
Yes. Open Suite gives you an intercepting-proxy workflow with Proxy, Repeater,
Intruder, Collaborator, Sequencer, Decoder and Comparer, under the AGPL-3.0 with no
paid tier and no feature gate. Open Suite is an independent, community-built project.

**What is the difference between Open Suite and ZAP?**
Open Suite uses the ZAP engine for crawling and scanning, and puts a proxy-first
interface and workflow on top of it. If you trust ZAP's detection but want
a proxy-first workspace, Open Suite is that front end.

**Does it have Repeater, Intruder and a Collaborator?**
Yes, along with HTTP history, a target site map and scope, a sequencer, a decoder, a
comparer and a full traffic logger, all in one window.

**Which platforms does it run on?**
Linux (one AppImage), Apple Silicon and Intel Macs (a disk image each) and 64-bit Windows (a zip).
Each download needs nothing installed: the Java runtime, the scan engine and the
testing browser are inside it.

**How much memory does it use?**
The figure at the bottom right of the window is the total for everything Open Suite
runs: the application, the scan engine, the browsers it starts and any scan data held
in memory, shown against the memory of the computer. Hover over it for each part.

**How big do project files get?**
A project keeps every page the crawl fetched, everything you did by hand and every
finding with its full request and response. An audit sends thousands of probe
requests per endpoint, and those are kept as headers only, so a scan-heavy project is
roughly a tenth of the size it would otherwise be. The Logger still lists every probe
while the session is open. Settings > Project can keep the probe bodies too, cap
large response bodies, and stop the proxy recording out-of-scope traffic. Project >
Project size shows where the bytes go, and Project > Save copy writes a smaller copy
with in-scope items only or fewer tools.

**Is it really free?**
Yes. Open Suite is released under the GNU AGPL v3.0. Every capability is open, with
nothing reserved for a paid edition.

## Licence

Open Suite is released under the **GNU Affero General Public License v3.0**. You are
free to use, study, modify and share it; if you distribute a modified version or
run one as a network service, you release your changes under the same licence, so
improvements stay open for everyone. The full text is in [LICENSE](LICENSE).

---

<sub>Open Suite is independent open-source software. It bundles third-party
open-source components under their respective licences; see
[CREDITS.md](CREDITS.md).</sub>
